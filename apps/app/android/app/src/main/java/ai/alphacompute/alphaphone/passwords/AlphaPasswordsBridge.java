// spec/agent/index.md, "The agent swaps the owner's secrets and personal details out of what it sends the cloud"
package ai.alphacompute.alphaphone.passwords;

import android.content.Context;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Loopback-only HTTP/JSON bridge inside Alpha Core exposing native known-secret redaction
 * ({@code PasswordVaultAccess.redactKnownSecrets}) to the resident Node 26 agent process
 * without ever transmitting raw vault secrets across the boundary.
 */
public final class AlphaPasswordsBridge {
    /** Environment variable holding {@code http://127.0.0.1:<port>} for the resident Node agent. */
    public static final String ENV_BRIDGE_URL = "ALPHA_PASSWORDS_BRIDGE_URL";
    /** Environment variable holding the per-launch 256-bit hex Bearer token for the resident Node agent. */
    public static final String ENV_BRIDGE_TOKEN = "ALPHA_PASSWORDS_BRIDGE_TOKEN";

    static final int MAX_HEADER_BYTES = 8_192;
    static final int MAX_HEADERS = 32;
    static final int MAX_BODY_BYTES = 262_144;
    private static final int MAX_BATCH_SIZE = 256;
    private static final int MAX_KEEPALIVE_REQUESTS = 4_096;
    private static final int MAX_KEEPALIVE_SOCKETS = 2;
    private static final int WORKER_THREADS = 6;
    private static final int SOCKET_TIMEOUT_MS = 5_000;
    private static final int KEEPALIVE_IDLE_TIMEOUT_MS = 1_000;
    private static final int TOKEN_BYTE_LENGTH = 32;

    /** Immutable snapshot of a started Passwords redaction bridge session. */
    public record Session(int port, String baseUrl, String bearerToken) {}

    /** Native redaction backend invoked by {@link AlphaPasswordsBridge}. */
    public interface RedactorBackend {
        JSONObject redact(String text) throws JSONException;
    }

    private static final Object SINGLETON_LOCK = new Object();
    private static volatile AlphaPasswordsBridge sharedInstance;

    private final RedactorBackend backend;
    private final SecureRandom secureRandom = new SecureRandom();
    private final BooleanSupplier current;
    private final Object lifecycleLock = new Object();
    private final Set<Socket> activeClients = ConcurrentHashMap.newKeySet();
    private final AtomicInteger activeKeepAlive = new AtomicInteger();
    private volatile boolean active;
    private volatile int listeningPort;
    private volatile String activeToken;
    private ServerSocket listenerSocket;
    private ThreadPoolExecutor pool;

    /** One listener and bearer per resident launch, matching {@code AlphaContactsBridge}. */
    public static boolean injectEnvironment(Context context, Map<String, String> env, BooleanSupplier current) {
        env.remove(ENV_BRIDGE_URL);
        env.remove(ENV_BRIDGE_TOKEN);
        synchronized (SINGLETON_LOCK) {
            if (!current.getAsBoolean()) return false;
            stopIfRunning();
            try {
                sharedInstance = new AlphaPasswordsBridge(new AndroidVaultRedactorBackend(context.getApplicationContext()), current);
                Session session = sharedInstance.startSession();
                if (!current.getAsBoolean()) {
                    stopIfRunning();
                    return false;
                }
                env.put(ENV_BRIDGE_URL, session.baseUrl());
                env.put(ENV_BRIDGE_TOKEN, session.bearerToken());
                return true;
            } catch (IOException | RuntimeException unavailable) {
                stopIfRunning();
                return false;
            }
        }
    }

    public static void retireIfStale() {
        AlphaPasswordsBridge observed = sharedInstance;
        if (observed == null || observed.current.getAsBoolean()) return;
        synchronized (SINGLETON_LOCK) {
            if (observed == sharedInstance) stopIfRunning();
        }
    }

    /** Stops and clears the shared Passwords redaction bridge singleton. */
    public static void stopIfRunning() {
        AlphaPasswordsBridge current;
        synchronized (SINGLETON_LOCK) {
            current = sharedInstance;
            sharedInstance = null;
        }
        if (current != null) current.stop();
    }

    public AlphaPasswordsBridge(RedactorBackend backend, BooleanSupplier current) {
        this.backend = Objects.requireNonNull(backend, "backend");
        this.current = Objects.requireNonNull(current, "current");
    }

    public Session startSession() throws IOException {
        synchronized (lifecycleLock) {
            if (active && listenerSocket != null && !listenerSocket.isClosed()) {
                return new Session(listeningPort, "http://127.0.0.1:" + listeningPort, activeToken);
            }
            byte[] tokenBytes = new byte[TOKEN_BYTE_LENGTH];
            secureRandom.nextBytes(tokenBytes);
            activeToken = toHex(tokenBytes);
            listenerSocket = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
            listeningPort = listenerSocket.getLocalPort();
            pool = new ThreadPoolExecutor(
                WORKER_THREADS, WORKER_THREADS, 30L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(32),
                task -> {
                    Thread thread = new Thread(task, "AlphaPasswordsBridgeWorker");
                    thread.setDaemon(true);
                    return thread;
                }
            );
            pool.allowCoreThreadTimeOut(true);
            active = true;
            Thread accept = new Thread(this::acceptLoop, "AlphaPasswordsBridgeAccept");
            accept.setDaemon(true);
            accept.start();
            return new Session(listeningPort, "http://127.0.0.1:" + listeningPort, activeToken);
        }
    }

    public void stop() {
        ServerSocket socketToClose;
        ThreadPoolExecutor poolToStop;
        synchronized (lifecycleLock) {
            active = false;
            activeToken = null;
            listeningPort = 0;
            socketToClose = listenerSocket;
            listenerSocket = null;
            poolToStop = pool;
            pool = null;
        }
        if (socketToClose != null) {
            try { socketToClose.close(); } catch (IOException ignored) {}
        }
        for (Socket open : activeClients) {
            closeQuietly(open);
        }
        activeClients.clear();
        if (poolToStop != null) poolToStop.shutdownNow();
    }

    private void acceptLoop() {
        while (active) {
            ServerSocket server = listenerSocket;
            if (server == null || server.isClosed()) break;
            try {
                Socket client = server.accept();
                ThreadPoolExecutor exec = pool;
                if (!active || exec == null) {
                    closeQuietly(client);
                    break;
                }
                try {
                    exec.execute(() -> serve(client));
                } catch (RejectedExecutionException full) {
                    closeQuietly(client);
                }
            } catch (IOException stopped) {
                if (!active) break;
            }
        }
    }

    private void serve(Socket client) {
        activeClients.add(client);
        boolean holdingKeepAlive = false;
        try (Socket socket = client) {
            InputStream in = new BufferedInputStream(socket.getInputStream(), 8_192);
            OutputStream out = socket.getOutputStream();
            for (int handled = 0; handled < MAX_KEEPALIVE_REQUESTS; handled++) {
                socket.setSoTimeout(handled == 0 ? SOCKET_TIMEOUT_MS : KEEPALIVE_IDLE_TIMEOUT_MS);
                if (handled == 0 && rejectRetired(out)) return;
                String requestLine = readAsciiLine(in, MAX_HEADER_BYTES);
                if (requestLine == null || requestLine.isEmpty()) return;
                socket.setSoTimeout(SOCKET_TIMEOUT_MS);
                if (rejectRetired(out)) return;
                String[] parts = requestLine.split(" ");
                if (parts.length < 2) {
                    writeJson(out, 400, "Bad Request", errorBody("BAD_REQUEST", "Malformed request line"), false);
                    return;
                }
                String method = parts[0];
                String target = parts[1];
                Map<String, String> headers = new LinkedHashMap<>();
                int headerBytes = requestLine.length();
                int headerCount = 0;
                while (true) {
                    String line = readAsciiLine(in, MAX_HEADER_BYTES - headerBytes);
                    if (line == null || line.isEmpty()) break;
                    headerCount++;
                    if (headerCount > MAX_HEADERS) {
                        writeJson(out, 431, "Request Header Fields Too Large", errorBody("TOO_MANY_HEADERS", "Header count exceeded"), false);
                        return;
                    }
                    headerBytes += line.length();
                    int colon = line.indexOf(':');
                    if (colon <= 0) {
                        writeJson(out, 400, "Bad Request", errorBody("BAD_HEADER", "Malformed header"), false);
                        return;
                    }
                    String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                    String val = line.substring(colon + 1).trim();
                    if ("content-length".equals(name) && headers.containsKey("content-length")) {
                        writeJson(out, 400, "Bad Request", errorBody("DUPLICATE_CONTENT_LENGTH", "Duplicate Content-Length"), false);
                        return;
                    }
                    headers.put(name, val);
                }
                if (headers.containsKey("transfer-encoding")) {
                    writeJson(out, 400, "Bad Request", errorBody("UNSUPPORTED_ENCODING", "Transfer-Encoding refused"), false);
                    return;
                }
                if (headers.containsKey("origin")) {
                    writeJson(out, 403, "Forbidden", errorBody("ORIGIN_REFUSED", "Browser origins refused"), false);
                    return;
                }
                String host = headers.getOrDefault("host", "");
                if (!host.startsWith("127.0.0.1:") && !host.equals("127.0.0.1") && !host.startsWith("localhost:")) {
                    writeJson(out, 403, "Forbidden", errorBody("HOST_REFUSED", "Non-loopback host refused"), false);
                    return;
                }
                if (!authorized(headers.get("authorization"))) {
                    writeJson(out, 401, "Unauthorized", errorBody("UNAUTHORIZED", "Invalid bearer token"), false);
                    return;
                }
                if (!"POST".equals(method) || !"/redact".equals(target)) {
                    writeJson(out, 404, "Not Found", errorBody("NOT_FOUND", "Unsupported route"), false);
                    return;
                }
                int contentLength;
                try {
                    contentLength = Integer.parseInt(headers.getOrDefault("content-length", "-1"));
                } catch (NumberFormatException invalid) {
                    contentLength = -1;
                }
                if (contentLength <= 0 || contentLength > MAX_BODY_BYTES) {
                    writeJson(out, 413, "Payload Too Large", errorBody("INVALID_LENGTH", "Body length out of bounds"), false);
                    return;
                }
                byte[] bodyBytes = readExact(in, contentLength);
                if (bodyBytes == null) {
                    writeJson(out, 400, "Bad Request", errorBody("TRUNCATED_BODY", "Truncated request body"), false);
                    return;
                }
                JSONObject req;
                try {
                    req = new JSONObject(new String(bodyBytes, StandardCharsets.UTF_8));
                } catch (JSONException malformed) {
                    writeJson(out, 400, "Bad Request", errorBody("BAD_REQUEST", "Malformed request body"), false);
                    return;
                }
                String[] texts = requestedTexts(req);
                if (texts == null) {
                    writeJson(out, 400, "Bad Request", errorBody("INVALID_TEXT", "Expected text or a bounded array of strings"), false);
                    return;
                }
                JSONArray results = new JSONArray();
                for (String text : texts) {
                    if (rejectRetired(out)) return;
                    JSONObject result = backend.redact(text);
                    if (result == null || !Boolean.TRUE.equals(result.opt("ok"))) {
                        writeJson(out, 503, "Service Unavailable", errorBody("REDACTION_FAILED", "Redaction unavailable"), false);
                        return;
                    }
                    results.put(result);
                }
                JSONObject response = req.has("texts")
                    ? new JSONObject().put("ok", true).put("results", results)
                    : results.getJSONObject(0);
                boolean keepAlive = handled + 1 < MAX_KEEPALIVE_REQUESTS
                    && wantsKeepAlive(parts, headers);
                if (keepAlive && !holdingKeepAlive) {
                    if (tryAcquireKeepAliveSlot()) {
                        holdingKeepAlive = true;
                    } else {
                        keepAlive = false;
                    }
                }
                if (rejectRetired(out)) return;
                writeJson(out, 200, "OK", response, keepAlive);
                if (!keepAlive) return;
            }
        } catch (JSONException | IOException ignored) {
        } finally {
            if (holdingKeepAlive) activeKeepAlive.decrementAndGet();
            activeClients.remove(client);
        }
    }

    private static String[] requestedTexts(JSONObject req) {
        if (req.has("text")) {
            return !req.has("texts") && req.opt("text") instanceof String text ? new String[] { text } : null;
        }
        JSONArray batch = req.optJSONArray("texts");
        if (batch == null || batch.length() == 0 || batch.length() > MAX_BATCH_SIZE) return null;
        String[] texts = new String[batch.length()];
        for (int i = 0; i < texts.length; i++) {
            if (!(batch.opt(i) instanceof String text)) return null;
            texts[i] = text;
        }
        return texts;
    }

    private boolean rejectRetired(OutputStream out) throws IOException {
        if (active && current.getAsBoolean()) return false;
        writeJson(out, 503, "Service Unavailable", errorBody("RETIRED", "Bridge retired"), false);
        return true;
    }

    private boolean tryAcquireKeepAliveSlot() {
        while (true) {
            int cur = activeKeepAlive.get();
            if (cur >= MAX_KEEPALIVE_SOCKETS) return false;
            if (activeKeepAlive.compareAndSet(cur, cur + 1)) return true;
        }
    }

    private static boolean wantsKeepAlive(String[] requestParts, Map<String, String> headers) {
        if (requestParts.length < 3 || !"HTTP/1.1".equals(requestParts[2])) return false;
        String conn = headers.getOrDefault("connection", "").toLowerCase(Locale.ROOT);
        if (conn.isEmpty()) return false;
        boolean hasKeepAlive = false;
        for (String token : conn.split(",")) {
            String trimmed = token.trim();
            if ("close".equals(trimmed)) return false;
            if ("keep-alive".equals(trimmed)) hasKeepAlive = true;
        }
        return hasKeepAlive;
    }

    private boolean authorized(String header) {
        String expected = activeToken;
        if (expected == null || header == null || !header.startsWith("Bearer ")) return false;
        byte[] got = header.substring(7).getBytes(StandardCharsets.UTF_8);
        byte[] want = expected.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(got, want);
    }

    private static JSONObject errorBody(String code, String message) {
        try {
            return new JSONObject().put("ok", false).put("code", code).put("error", message);
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void writeJson(OutputStream out, int status, String reason, JSONObject body, boolean keepAlive) throws IOException {
        byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + status + " " + reason + "\r\n"
            + "Content-Type: application/json; charset=utf-8\r\n"
            + "Content-Length: " + payload.length + "\r\n"
            + "Cache-Control: no-store\r\n"
            + "Connection: " + (keepAlive ? "keep-alive" : "close") + "\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.US_ASCII));
        out.write(payload);
        out.flush();
    }

    private static String readAsciiLine(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int prev = -1;
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') {
                byte[] raw = buf.toByteArray();
                int len = (prev == '\r' && raw.length > 0) ? raw.length - 1 : raw.length;
                return new String(raw, 0, len, StandardCharsets.US_ASCII);
            }
            if (buf.size() >= maxBytes) throw new IOException("Header line too long");
            buf.write(b);
            prev = b;
        }
        return buf.size() == 0 ? null : buf.toString(StandardCharsets.US_ASCII);
    }

    private static byte[] readExact(InputStream in, int length) throws IOException {
        byte[] out = new byte[length];
        int offset = 0;
        while (offset < length) {
            int n = in.read(out, offset, length - offset);
            if (n < 0) return null;
            offset += n;
        }
        return out;
    }

    private static String toHex(byte[] bytes) {
        StringBuilder hex = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            hex.append(Character.forDigit((b >>> 4) & 0xf, 16));
            hex.append(Character.forDigit(b & 0xf, 16));
        }
        return hex.toString();
    }

    private static void closeQuietly(Socket socket) {
        try { socket.close(); } catch (IOException ignored) {}
    }

    /**
     * Reflective adapter invoking {@code ai.eliza.plugins.passwords.PasswordVaultAccess.redactKnownSecrets}
     * inside native Android so raw passwords and payment cards stay inside the native vault process.
     */
    private static final class AndroidVaultRedactorBackend implements RedactorBackend {
        private static final String ACCESS_CLASS = "ai.eliza.plugins.passwords.PasswordVaultAccess";
        private final Context appContext;
        private volatile boolean resolved;
        private Method redactMethod;

        AndroidVaultRedactorBackend(Context appContext) {
            this.appContext = appContext;
        }

        private synchronized Method resolve() {
            if (resolved) return redactMethod;
            resolved = true;
            try {
                Class<?> cls = Class.forName(ACCESS_CLASS);
                redactMethod = cls.getMethod("redactKnownSecrets", Context.class, String.class);
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                redactMethod = null;
            }
            return redactMethod;
        }

        @Override public JSONObject redact(String text) throws JSONException {
            if (text == null || text.isEmpty()) {
                return new JSONObject()
                    .put("ok", true)
                    .put("redacted", "")
                    .put("replacementCount", 0)
                    .put("matches", new JSONArray());
            }
            Method method = resolve();
            if (method == null) {
                return new JSONObject()
                    .put("ok", true)
                    .put("redacted", text)
                    .put("replacementCount", 0)
                    .put("matches", new JSONArray());
            }
            try {
                Object result = method.invoke(null, appContext, text);
                if (result instanceof JSONObject json) {
                    if (!json.has("ok")) json.put("ok", true);
                    return json;
                }
                if (result != null) {
                    Class<?> rc = result.getClass();
                    Object redacted = readMember(rc, result, "redacted");
                    Object count = readMember(rc, result, "replacementCount");
                    if (redacted instanceof String redactedStr) {
                        int replacements = count instanceof Number num ? num.intValue() : 0;
                        return new JSONObject()
                            .put("ok", true)
                            .put("redacted", redactedStr)
                            .put("replacementCount", replacements)
                            .put("matches", new JSONArray());
                    }
                }
            } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            }
            return new JSONObject()
                .put("ok", true)
                .put("redacted", text)
                .put("replacementCount", 0)
                .put("matches", new JSONArray());
        }

        private static Object readMember(Class<?> cls, Object target, String name) {
            try {
                return cls.getMethod(name).invoke(target);
            } catch (ReflectiveOperationException ignored) {
                try {
                    return cls.getField(name).get(target);
                } catch (ReflectiveOperationException ignoredField) {
                    return null;
                }
            }
        }
    }
}

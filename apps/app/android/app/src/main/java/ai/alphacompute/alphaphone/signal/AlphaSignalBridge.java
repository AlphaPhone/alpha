package ai.alphacompute.alphaphone.signal;

import android.content.Context;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.UnaryOperator;
import java.util.function.Supplier;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Loopback-only HTTP/JSON bridge inside Alpha Headless Core exposing the native
 * {@code libsignal 0.109.1} client runtime to the resident Node 26 agent process.
 *
 * <p>Binds strictly to {@code 127.0.0.1} on an ephemeral port, authenticates every request with
 * a per-launch 256-bit random Bearer token verified in constant time, rejects {@code Origin}
 * headers and non-loopback {@code Host} headers, and enforces strict header and body limits.
 */
public final class AlphaSignalBridge {
    /** Environment variable holding {@code http://127.0.0.1:<port>} for the resident Node agent. */
    public static final String ENV_BRIDGE_URL = "ALPHA_SIGNAL_BRIDGE_URL";
    /** Environment variable holding the per-launch 256-bit hex Bearer token for the resident Node agent. */
    public static final String ENV_BRIDGE_TOKEN = "ALPHA_SIGNAL_BRIDGE_TOKEN";

    static final int MAX_HEADER_BYTES = 8_192;
    static final int MAX_HEADERS = 32;
    static final int MAX_BODY_BYTES = 65_536;
    static final int MAX_MEDIA_BODY_BYTES = 6 * 1024 * 1024;
    private static final int MAX_ATTACHMENTS_PER_MESSAGE = 4;
    private static final int MAX_FILENAME_CHARS = 180;
    private static final int MAX_CONTENT_TYPE_CHARS = 128;
    private static final String TAG = "AlphaSignalBridge";
    private static final int SOCKET_TIMEOUT_MS = 25_000;
    private static final int MAX_TEXT_CHARS = 4_096;
    private static final int MAX_DEVICE_NAME_CHARS = 64;
    private static final int TOKEN_BYTE_LENGTH = 32;

    /** Immutable snapshot of a started Signal loopback bridge session. */
    public record Session(int port, String baseUrl, String bearerToken) {}

    /** In-process HTTP-equivalent reply for direct Core broker interception. */
    public record DirectReply(int status, byte[] body) {}

    private record Reply(int status, String reason, JSONObject body) {
        static Reply ok(JSONObject payload) {
            return new Reply(200, "OK", payload);
        }

        static Reply fail(int status, String reason, String code, String message) {
            try {
                return new Reply(
                    status,
                    reason,
                    new JSONObject()
                        .put("ok", false)
                        .put("code", code)
                        .put("error", message == null ? code : message)
                );
            } catch (JSONException impossible) {
                throw new IllegalStateException(impossible);
            }
        }
    }

    private static final Object SINGLETON_LOCK = new Object();
    private static volatile AlphaSignalBridge sharedInstance;

    private final SignalClientEngine.SignalBackend backend;
    private final SecureRandom secureRandom = new SecureRandom();
    private final BooleanSupplier current;
    private final Object lifecycleLock = new Object();
    private volatile boolean active;
    private volatile Object lastConfirmedWipe;
    private volatile Session listenerSession;
    private ServerSocket listenerSocket;
    private ThreadPoolExecutor pool;

    /** A fresh listener and token per launch. A retired child must never reach a new owner's engine. */
    public static boolean injectEnvironment(Context context, Map<String, String> env, String scope, BooleanSupplier current) {
        return injectEnvironment(env, current, () -> SignalClientEngine.createProduction(context, scope));
    }

    static boolean injectEnvironment(Map<String, String> env, BooleanSupplier current,
                                     Supplier<SignalClientEngine.SignalBackend> backend) {
        env.remove(ENV_BRIDGE_URL);
        env.remove(ENV_BRIDGE_TOKEN);
        synchronized (SINGLETON_LOCK) {
            if (!current.getAsBoolean()) return false;
            stopIfRunning();
            try {
                sharedInstance = new AlphaSignalBridge(backend.get(), current);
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

    public static UnaryOperator<byte[]> prepareNativeChatList(BooleanSupplier launch) {
        AlphaSignalBridge bridge = sharedInstance;
        if (bridge == null || bridge.current != launch || !bridge.active || !launch.getAsBoolean()
            || !(bridge.backend instanceof SignalClientEngine.LibSignalClientEngine engine)) return null;
        UnaryOperator<byte[]> decorate;
        try {
            decorate = engine.prepareNativeChatList();
        } catch (IllegalStateException retired) {
            return null;
        }
        return bytes -> {
            if (sharedInstance != bridge || !bridge.active || !launch.getAsBoolean()) return bytes;
            byte[] result = decorate.apply(bytes);
            return sharedInstance == bridge && bridge.active && launch.getAsBoolean() ? result : bytes;
        };
    }

    public static SignalDeviceSync.Request prepareSync(BooleanSupplier launch) {
        AlphaSignalBridge bridge = sharedInstance;
        if (bridge == null || bridge.current != launch || !bridge.active) return active -> SignalDeviceSync.Result.STALE;
        var request = bridge.backend.prepareSync();
        return active -> {
            BooleanSupplier current = () -> sharedInstance == bridge && bridge.active
                && active.getAsBoolean() && launch.getAsBoolean();
            if (!current.getAsBoolean()) return SignalDeviceSync.Result.STALE;
            SignalDeviceSync.Result result = request.dispatch(current);
            return current.getAsBoolean() ? result : SignalDeviceSync.Result.STALE;
        };
    }

    /** Observe only a new, completed local wipe on this exact listener. Nothing is sent over Binder. */
    public static BooleanSupplier observeWipe() {
        AlphaSignalBridge bridge = sharedInstance;
        if (bridge == null || !bridge.active || !bridge.current.getAsBoolean()) return () -> false;
        Object previous = bridge.lastConfirmedWipe;
        return () -> {
            Object result = bridge.lastConfirmedWipe;
            return result != null && result != previous && sharedInstance == bridge
                && bridge.active && bridge.current.getAsBoolean();
        };
    }

    /** A credential callback can arrive after a replacement launch. Only retire the stale instance. */
    public static void retireIfStale() {
        AlphaSignalBridge observed = sharedInstance;
        if (observed == null || observed.current.getAsBoolean()) return;
        synchronized (SINGLETON_LOCK) {
            if (observed == sharedInstance) stopIfRunning();
        }
    }

    /** Stops and clears the shared Signal bridge singleton so subsequent restarts mint a fresh runtime. */
    public static void stopIfRunning() {
        AlphaSignalBridge current;
        synchronized (SINGLETON_LOCK) {
            current = sharedInstance;
            sharedInstance = null;
        }
        if (current != null) {
            current.stop();
        }
    }

    /** Creates an isolated bridge over {@code backend} (default stopped; used by production and Robolectric tests). */
    public AlphaSignalBridge(SignalClientEngine.SignalBackend backend) {
        this(backend, () -> true);
    }

    AlphaSignalBridge(SignalClientEngine.SignalBackend backend, BooleanSupplier current) {
        this.backend = Objects.requireNonNull(backend, "backend");
        this.current = Objects.requireNonNull(current, "current");
    }

    /** Starts listening on {@code 127.0.0.1} (ephemeral port) and returns an atomic {@link Session} snapshot. */
    public Session startSession() throws IOException {
        synchronized (lifecycleLock) {
            if (active && listenerSocket != null && !listenerSocket.isClosed()) {
                return listenerSession;
            }
            InetAddress loopback = InetAddress.getByAddress(new byte[] { 127, 0, 0, 1 });
            ServerSocket server = new ServerSocket(0, 16, loopback);
            String token = mintHexToken();
            ThreadPoolExecutor workers = new ThreadPoolExecutor(
                4,
                8,
                30L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(32),
                r -> {
                    Thread t = new Thread(r, "AlphaSignalBridgeWorker");
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.AbortPolicy()
            );
            workers.allowCoreThreadTimeOut(true);
            int bound = server.getLocalPort();
            listenerSocket = server;
            pool = workers;
            Session session = new Session(bound, "http://127.0.0.1:" + bound, token);
            listenerSession = session;
            active = true;
            Thread acceptor = new Thread(() -> runAcceptLoop(server, workers, session), "AlphaSignalBridgeAccept");
            acceptor.setDaemon(true);
            acceptor.start();
            return session;
        }
    }

    /** Stops the loopback listener, revokes the active Bearer token, and closes active Signal connections. */
    public void stop() {
        ServerSocket toClose;
        ThreadPoolExecutor workersToStop;
        synchronized (lifecycleLock) {
            active = false;
            lastConfirmedWipe = null;
            listenerSession = null;
            toClose = listenerSocket;
            listenerSocket = null;
            workersToStop = pool;
            pool = null;
        }
        if (toClose != null) {
            try {
                toClose.close();
            } catch (IOException ignored) {
            }
        }
        if (workersToStop != null) {
            workersToStop.shutdownNow();
        }
        backend.close();
    }

    /** Invokes rate-limited Signal on-demand sync directly in-process for Core broker interception. */
    public DirectReply requestSyncDirect() {
        Reply reply = executeRateLimitedSync();
        byte[] payload = reply.body().toString().getBytes(StandardCharsets.UTF_8);
        return new DirectReply(reply.status(), payload);
    }

    private Reply executeRateLimitedSync() {
        long start = System.nanoTime();
        BooleanSupplier eligible = () -> active && current.getAsBoolean() && !Thread.currentThread().isInterrupted()
            && System.nanoTime() - start < SignalDeviceSync.TIMEOUT_NS;
        if (!eligible.getAsBoolean()) return retired();
        var result = backend.prepareSync().dispatch(eligible);
        if (!eligible.getAsBoolean()) return retired();
        return new Reply(result.status, result.status == 200 ? "OK" : "Sync unavailable", result.body());
    }

    /** True while the loopback socket is bound and serving requests. */
    public boolean isRunning() {
        return active;
    }

    /** Bound loopback port, or 0 while stopped. */
    public int port() {
        Session session = listenerSession;
        return session == null ? 0 : session.port();
    }

    /** Bound loopback URL ({@code http://127.0.0.1:<port>}), or null while stopped. */
    public String baseUrl() {
        Session session = listenerSession;
        return session == null ? null : session.baseUrl();
    }

    /** Active 256-bit hex Bearer token, or null while stopped. */
    public String bearerToken() {
        Session session = listenerSession;
        return session == null ? null : session.bearerToken();
    }

    private String mintHexToken() {
        byte[] entropy = new byte[TOKEN_BYTE_LENGTH];
        secureRandom.nextBytes(entropy);
        char[] hexDigits = "0123456789abcdef".toCharArray();
        char[] out = new char[entropy.length * 2];
        for (int i = 0; i < entropy.length; i++) {
            int b = entropy[i] & 0xff;
            out[i * 2] = hexDigits[b >>> 4];
            out[i * 2 + 1] = hexDigits[b & 0x0f];
        }
        return new String(out);
    }

    private void runAcceptLoop(ServerSocket server, ThreadPoolExecutor workers, Session session) {
        while (active && !server.isClosed()) {
            try {
                Socket peer = server.accept();
                if (peer.getInetAddress() == null || !peer.getInetAddress().isLoopbackAddress()) {
                    closeSocketQuietly(peer);
                    continue;
                }
                try {
                    workers.execute(() -> handleConnection(peer, session));
                } catch (RejectedExecutionException saturated) {
                    closeSocketQuietly(peer);
                }
            } catch (IOException closed) {
                if (!active || server.isClosed()) break;
            }
        }
    }

    private void handleConnection(Socket peer, Session session) {
        try (Socket socket = peer) {
            socket.setSoTimeout(SOCKET_TIMEOUT_MS);
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            serveRequest(in, out, session);
            try {
                socket.shutdownOutput();
            } catch (IOException ignored) {
            }
            try {
                int pending = in.available();
                if (pending > 0) {
                    in.read(new byte[Math.min(pending, 4_096)]);
                }
            } catch (IOException ignored) {
            }
        } catch (IOException ignored) {
        }
    }

    void serveRequest(InputStream in, OutputStream out, Session accepted) throws IOException {
        sendHttpReply(out, processHttpRequest(in, accepted));
    }

    private Reply processHttpRequest(InputStream in, Session accepted) throws IOException {
        int[] headerBudget = new int[] { MAX_HEADER_BYTES };
        String startLine;
        try {
            startLine = readCrLfLine(in, headerBudget);
        } catch (EOFException truncated) {
            return Reply.fail(400, "Bad Request", "BAD_REQUEST", "Truncated HTTP request");
        }
        if (startLine == null) {
            return Reply.fail(431, "Request Header Fields Too Large", "HEADERS_TOO_LARGE", "HTTP headers exceed 8 KiB");
        }
        if (startLine.isEmpty()) {
            return Reply.fail(400, "Bad Request", "BAD_REQUEST", "Empty HTTP request");
        }
        String[] requestParts = startLine.split(" ");
        if (requestParts.length != 3) {
            return Reply.fail(400, "Bad Request", "BAD_REQUEST", "Malformed request line");
        }
        String method = requestParts[0];
        String target = requestParts[1];
        String proto = requestParts[2];
        if (!"HTTP/1.1".equals(proto) && !"HTTP/1.0".equals(proto)) {
            return Reply.fail(400, "Bad Request", "BAD_REQUEST", "Unsupported HTTP protocol");
        }
        if (!target.startsWith("/") || containsControlChar(target)) {
            return Reply.fail(400, "Bad Request", "BAD_REQUEST", "Malformed request target");
        }

        Map<String, String> headers = new LinkedHashMap<>();
        boolean originPresent = false;
        int seenHeaders = 0;
        while (true) {
            String line;
            try {
                line = readCrLfLine(in, headerBudget);
            } catch (EOFException truncated) {
                return Reply.fail(400, "Bad Request", "BAD_REQUEST", "Truncated HTTP headers");
            }
            if (line == null) {
                return Reply.fail(431, "Request Header Fields Too Large", "HEADERS_TOO_LARGE", "HTTP headers exceed 8 KiB");
            }
            if (line.isEmpty()) break;
            seenHeaders += 1;
            if (seenHeaders > MAX_HEADERS) {
                return Reply.fail(431, "Request Header Fields Too Large", "HEADERS_TOO_LARGE", "Too many HTTP headers");
            }
            int sep = line.indexOf(':');
            if (sep <= 0) {
                return Reply.fail(400, "Bad Request", "BAD_REQUEST", "Malformed header");
            }
            String key = line.substring(0, sep).trim().toLowerCase(Locale.ROOT);
            String val = line.substring(sep + 1).trim();
            if (key.isEmpty() || containsControlChar(key) || containsControlChar(val)) {
                return Reply.fail(400, "Bad Request", "BAD_REQUEST", "Invalid header characters");
            }
            if ("origin".equals(key)) {
                originPresent = true;
            }
            if ("transfer-encoding".equals(key)) {
                return Reply.fail(400, "Bad Request", "BAD_REQUEST", "Transfer-Encoding is not supported");
            }
            if (headers.containsKey(key) && isUniqueHeader(key)) {
                return Reply.fail(400, "Bad Request", "BAD_REQUEST", "Duplicate header: " + key);
            }
            headers.put(key, val);
        }

        if (originPresent) {
            return Reply.fail(403, "Forbidden", "ORIGIN_FORBIDDEN", "Origin header is not allowed");
        }
        if (accepted == null || !active || accepted != listenerSession) return retired();
        if (!isLoopbackHost(headers.get("host"), accepted.port())) {
            return Reply.fail(403, "Forbidden", "INVALID_HOST", "Host must match 127.0.0.1 or localhost on the bound port");
        }
        if (!verifyBearerAuth(headers.get("authorization"), accepted.bearerToken())) {
            return Reply.fail(401, "Unauthorized", "UNAUTHORIZED", "Valid Bearer token required");
        }
        if (!"GET".equals(method) && !"POST".equals(method) && !"PATCH".equals(method) && !"DELETE".equals(method) && !"PUT".equals(method)) {
            return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Unsupported HTTP method: " + method);
        }

        int qMark = target.indexOf('?');
        String rawPath = qMark >= 0 ? target.substring(0, qMark) : target;
        String rawQuery = qMark >= 0 ? target.substring(qMark + 1) : "";
        if (rawPath.contains("..")) {
            return Reply.fail(400, "Bad Request", "BAD_REQUEST", "Invalid request path");
        }

        int allowedBodyBytes = ("POST".equals(method) && ("/send-media".equals(rawPath) || "/attachments".equals(rawPath)))
            ? MAX_MEDIA_BODY_BYTES
            : MAX_BODY_BYTES;
        int bodyLength = 0;
        String cl = headers.get("content-length");
        if (cl != null) {
            long parsed = parseNonNegativeLength(cl);
            if (parsed < 0L) {
                return Reply.fail(400, "Bad Request", "BAD_REQUEST", "Invalid Content-Length");
            }
            if (parsed > allowedBodyBytes) {
                return Reply.fail(
                    413,
                    "Payload Too Large",
                    "PAYLOAD_TOO_LARGE",
                    allowedBodyBytes == MAX_MEDIA_BODY_BYTES ? "Media body exceeds 6 MiB limit" : "Body exceeds 64 KiB limit"
                );
            }
            bodyLength = (int) parsed;
        }
        if ("GET".equals(method) && bodyLength > 0) {
            return Reply.fail(400, "Bad Request", "BAD_REQUEST", "GET must not include a request body");
        }

        byte[] payload = bodyLength > 0 ? readFixedBody(in, bodyLength) : new byte[0];
        if (payload == null) {
            return Reply.fail(400, "Bad Request", "BAD_REQUEST", "Truncated request body");
        }

        Map<String, String> query = parseQueryParams(rawQuery);
        if (!active || accepted != listenerSession || !current.getAsBoolean()) return retired();
        Reply result = dispatch(method, rawPath, query, payload);
        if (result.status() == 200 && !"/disconnect".equals(rawPath) && !"/status".equals(rawPath)
            && !rawPath.startsWith("/attachments/") && backend instanceof SignalClientEngine.LibSignalClientEngine engine) {
            try {
                result = Reply.ok(engine.clientReply(result.body()));
            } catch (Exception unavailable) {
                return retired();
            }
        }
        return active && accepted == listenerSession && current.getAsBoolean() ? result : retired();
    }

    /** Reject a stale local launch without reporting the Signal account as revoked to the event poller. */
    private static Reply retired() {
        return Reply.fail(409, "Conflict", "SESSION_RETIRED", "Signal session retired");
    }

    private String resolveClientChat(String id) throws SignalClientEngine.BridgeException {
        return backend instanceof SignalClientEngine.LibSignalClientEngine engine ? engine.resolveClientChat(id) : id;
    }

    private Reply dispatch(String method, String path, Map<String, String> query, byte[] body) {
        try {
            if ("/status".equals(path)) {
                return "GET".equals(method)
                    ? Reply.ok(backend.status())
                    : Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected GET");
            }
            if ("/link/start".equals(path)) {
                if (!"POST".equals(method)) {
                    return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected POST");
                }
                JSONObject req = parseOptionalJson(body);
                String deviceName = req.optString("deviceName", "").trim();
                if (deviceName.length() > MAX_DEVICE_NAME_CHARS || containsControlChar(deviceName)) {
                    return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "deviceName must be <= 64 printable chars");
                }
                int timeoutMs = req.optInt("timeoutMs", 0);
                lastConfirmedWipe = null;
                JSONObject linked = backend.startLinking(deviceName, timeoutMs);
                lastConfirmedWipe = null;
                return Reply.ok(linked);
            }
            if ("/chats".equals(path)) {
                if (!"GET".equals(method)) {
                    return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected GET");
                }
                int limit = parseIntQuery(query.get("limit"), 50, 1, 200);
                return Reply.ok(backend.listChats(limit));
            }
            if (path.startsWith("/chats/") && path.endsWith("/messages")) {
                if (!"GET".equals(method)) {
                    return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected GET");
                }
                String encodedChatId = path.substring("/chats/".length(), path.length() - "/messages".length());
                if (encodedChatId.isEmpty() || encodedChatId.contains("/")) {
                    return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "Missing chatId in path");
                }
                String chatId = resolveClientChat(decodePathSegment(encodedChatId).trim());
                if (chatId.isEmpty()) {
                    return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "chatId must not be blank");
                }
                int limit = parseIntQuery(query.get("limit"), 50, 1, 200);
                long before = parseLongQuery(query.get("before"), 0L);
                return Reply.ok(backend.listMessages(chatId, limit, before));
            }
            if ("/search".equals(path)) {
                if (!"GET".equals(method)) {
                    return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected GET");
                }
                String q = query.getOrDefault("q", "").trim();
                if (q.isEmpty()) {
                    return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "Search query q is required");
                }
                int limit = parseIntQuery(query.get("limit"), 25, 1, 100);
                return Reply.ok(backend.searchMessages(q, limit));
            }
            if ("/send".equals(path)) {
                if (!"POST".equals(method)) {
                    return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected POST");
                }
                JSONObject req = parseRequiredJson(body);
                if (req == null) {
                    return Reply.fail(400, "Bad Request", "MALFORMED_JSON", "JSON object body required");
                }
                String chatId = resolveClientChat(firstNonBlank(req.optString("chatId", ""), req.optString("to", ""), req.optString("recipientAci", "")));
                String text = firstNonBlank(req.optString("text", ""), req.optString("body", ""));
                if (chatId.isEmpty() || containsControlChar(chatId)) {
                    return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "chatId is required");
                }
                if (text.isEmpty() || text.length() > MAX_TEXT_CHARS || text.indexOf('\0') >= 0) {
                    return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "text must be 1.." + MAX_TEXT_CHARS + " non-null characters");
                }
                return Reply.ok(backend.sendMessage(chatId, text));
            }
            if ("/send-media".equals(path)) {
                if (!"POST".equals(method)) {
                    return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected POST");
                }
                JSONObject req = parseRequiredJson(body);
                if (req == null) {
                    return Reply.fail(400, "Bad Request", "MALFORMED_JSON", "JSON object body required");
                }
                String chatId = resolveClientChat(firstNonBlank(req.optString("chatId", ""), req.optString("to", ""), req.optString("recipientAci", "")));
                if (chatId.isEmpty() || containsControlChar(chatId)) {
                    return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "chatId is required");
                }
                String text = req.isNull("text") ? "" : req.optString("text", "");
                if (text.length() > MAX_TEXT_CHARS || text.indexOf('\0') >= 0) {
                    return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "text must be <= " + MAX_TEXT_CHARS + " non-null characters");
                }
                List<SignalClientEngine.OutboundAttachment> attachments = parseOutboundAttachments(req);
                if (attachments == null || attachments.isEmpty()) {
                    return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "At least one valid attachment is required");
                }
                return Reply.ok(backend.sendMediaMessage(chatId, text.trim(), attachments));
            }
            if ("/events".equals(path) || "/updates".equals(path)) {
                if (!"GET".equals(method)) {
                    return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected GET");
                }
                long after = parseLongQuery(query.get("after"), 0L);
                int limit = parseIntQuery(query.get("limit"), 100, 1, 200);
                return Reply.ok(backend.pollEvents(after, limit));
            }
            if ("/reply".equals(path)) {
                if (!"POST".equals(method)) {
                    return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected POST");
                }
                JSONObject req = parseRequiredJson(body);
                if (req == null) return Reply.fail(400, "Bad Request", "MALFORMED_JSON", "JSON object body required");
                String chatId = resolveClientChat(firstNonBlank(req.optString("chatId", ""), req.optString("chat", "")));
                long replyTo = req.optLong("replyTo", req.optLong("targetTimestamp", 0L));
                String text = firstNonBlank(req.optString("text", ""), req.optString("body", ""));
                if (chatId.isEmpty() || containsControlChar(chatId) || replyTo <= 0L) {
                    return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "chatId and replyTo timestamp are required");
                }
                if (text.isEmpty() || text.length() > MAX_TEXT_CHARS || text.indexOf('\0') >= 0) {
                    return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "text must be 1.." + MAX_TEXT_CHARS + " non-null characters");
                }
                return Reply.ok(backend.replyMessage(chatId, replyTo, text));
            }
            if ("/react".equals(path)) {
                if (!"POST".equals(method)) {
                    return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected POST");
                }
                JSONObject req = parseRequiredJson(body);
                if (req == null) return Reply.fail(400, "Bad Request", "MALFORMED_JSON", "JSON object body required");
                String chatId = resolveClientChat(firstNonBlank(req.optString("chatId", ""), req.optString("chat", "")));
                long targetTs = req.optLong("message", req.optLong("targetTimestamp", 0L));
                String emoji = req.optString("emoji", "").trim();
                boolean remove = req.optBoolean("remove", emoji.isEmpty());
                if (chatId.isEmpty() || containsControlChar(chatId) || targetTs <= 0L || emoji.length() > 16) {
                    return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "Valid chatId, targetTimestamp, and emoji are required");
                }
                return Reply.ok(backend.reactMessage(chatId, targetTs, emoji, remove));
            }
            if ("/edit".equals(path)) {
                if (!"POST".equals(method)) {
                    return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected POST");
                }
                JSONObject req = parseRequiredJson(body);
                if (req == null) return Reply.fail(400, "Bad Request", "MALFORMED_JSON", "JSON object body required");
                String chatId = resolveClientChat(firstNonBlank(req.optString("chatId", ""), req.optString("chat", "")));
                long targetTs = req.optLong("message", req.optLong("targetTimestamp", 0L));
                String text = firstNonBlank(req.optString("text", ""), req.optString("body", ""));
                if (chatId.isEmpty() || containsControlChar(chatId) || targetTs <= 0L) {
                    return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "chatId and targetTimestamp are required");
                }
                if (text.isEmpty() || text.length() > MAX_TEXT_CHARS || text.indexOf('\0') >= 0) {
                    return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "text must be 1.." + MAX_TEXT_CHARS + " non-null characters");
                }
                return Reply.ok(backend.editMessage(chatId, targetTs, text));
            }
            if ("/delete".equals(path)) {
                if (!"POST".equals(method)) {
                    return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected POST");
                }
                JSONObject req = parseRequiredJson(body);
                if (req == null) return Reply.fail(400, "Bad Request", "MALFORMED_JSON", "JSON object body required");
                String chatId = resolveClientChat(firstNonBlank(req.optString("chatId", ""), req.optString("chat", "")));
                long targetTs = req.optLong("message", req.optLong("targetTimestamp", 0L));
                boolean forEveryone = req.optBoolean("forEveryone", false);
                if (chatId.isEmpty() || containsControlChar(chatId) || targetTs <= 0L) {
                    return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "chatId and targetTimestamp are required");
                }
                return Reply.ok(backend.deleteMessage(chatId, targetTs, forEveryone));
            }
            if ("/read".equals(path)) {
                if (!"POST".equals(method)) {
                    return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected POST");
                }
                JSONObject req = parseRequiredJson(body);
                if (req == null) return Reply.fail(400, "Bad Request", "MALFORMED_JSON", "JSON object body required");
                String chatId = firstNonBlank(req.optString("chatId", ""), req.optString("chat", ""));
                String target = req.optString(req.has("upTo") ? "upTo" : "timestamp", "");
                String preview = chatId + ":last:";
                long upTo = parseLongQuery(target.startsWith(preview) ? target.substring(preview.length()) : target, 0L);
                if (chatId.isEmpty() || containsControlChar(chatId) || upTo <= 0L) {
                    return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "chatId and a positive read timestamp are required");
                }
                return Reply.ok(backend.markRead(resolveClientChat(chatId), upTo));
            }
            if ("/typing".equals(path)) {
                if (!"POST".equals(method)) {
                    return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected POST");
                }
                JSONObject req = parseRequiredJson(body);
                if (req == null) return Reply.fail(400, "Bad Request", "MALFORMED_JSON", "JSON object body required");
                String chatId = resolveClientChat(firstNonBlank(req.optString("chatId", ""), req.optString("chat", "")));
                boolean typing = req.optBoolean("typing", false);
                if (chatId.isEmpty() || containsControlChar(chatId)) {
                    return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "chatId is required");
                }
                return Reply.ok(backend.sendTyping(chatId, typing));
            }
            if (path.startsWith("/chats/")) {
                Reply chatActionReply = dispatchChatSubroute(method, path, body);
                if (chatActionReply != null) {
                    return chatActionReply;
                }
            }
            if (path.startsWith("/safety-number/")) {
                if (path.endsWith("/verify")) {
                    if (!"POST".equals(method)) {
                        return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected POST");
                    }
                    String encoded = path.substring("/safety-number/".length(), path.length() - "/verify".length());
                    String chatId = resolveClientChat(decodePathSegment(encoded).trim());
                    if (chatId.isEmpty() || encoded.contains("/")) {
                        return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "Missing chatId");
                    }
                    return Reply.ok(backend.verifySafetyNumber(chatId));
                }
                if (!"GET".equals(method)) {
                    return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected GET");
                }
                String encoded = path.substring("/safety-number/".length());
                String chatId = resolveClientChat(decodePathSegment(encoded).trim());
                if (chatId.isEmpty() || encoded.contains("/")) {
                    return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "Missing chatId");
                }
                return Reply.ok(backend.getSafetyNumber(chatId));
            }
            if ("/profile".equals(path)) {
                if ("GET".equals(method)) {
                    return Reply.ok(backend.getProfile());
                }
                if ("PATCH".equals(method) || "PUT".equals(method) || "POST".equals(method)) {
                    JSONObject req = parseOptionalJson(body);
                    return Reply.ok(backend.updateProfile(
                        req.has("displayName") && !req.isNull("displayName") ? req.optString("displayName", "").trim() : null,
                        req.has("about") && !req.isNull("about") ? req.optString("about", "").trim() : null,
                        req.has("aboutEmoji") && !req.isNull("aboutEmoji") ? req.optString("aboutEmoji", "").trim() : null,
                        req.has("username") && !req.isNull("username") ? req.optString("username", "").trim() : null
                    ));
                }
                return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected GET or PATCH");
            }
            if ("/privacy".equals(path)) {
                if ("GET".equals(method)) {
                    return Reply.ok(backend.getPrivacy());
                }
                if ("PATCH".equals(method) || "PUT".equals(method) || "POST".equals(method)) {
                    JSONObject req = parseOptionalJson(body);
                    return Reply.ok(backend.updatePrivacy(
                        req.has("readReceipts") ? req.optBoolean("readReceipts") : null,
                        req.has("typingIndicators") ? req.optBoolean("typingIndicators") : null,
                        req.has("linkPreviews") ? req.optBoolean("linkPreviews") : null,
                        req.has("sealedSender") ? req.optBoolean("sealedSender") : null,
                        req.has("defaultDisappearingSeconds") ? req.optInt("defaultDisappearingSeconds", 0) : null,
                        req.has("phoneNumberSharing") && !req.isNull("phoneNumberSharing") ? req.optString("phoneNumberSharing", "").trim() : null
                    ));
                }
                return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected GET or PATCH");
            }
            if ("/devices".equals(path)) {
                if (!"GET".equals(method)) {
                    return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected GET");
                }
                return Reply.ok(backend.listDevices());
            }
            if ("/devices/unlink".equals(path)) {
                if (!"POST".equals(method)) {
                    return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected POST");
                }
                JSONObject req = parseRequiredJson(body);
                if (req == null) return Reply.fail(400, "Bad Request", "MALFORMED_JSON", "JSON object body required");
                int deviceId = req.optInt("deviceId", 0);
                if (deviceId <= 0) {
                    return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "Valid deviceId is required");
                }
                return Reply.ok(backend.unlinkDevice(deviceId));
            }
            if ("/groups".equals(path)) {
                if (!"POST".equals(method)) {
                    return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected POST");
                }
                JSONObject req = parseRequiredJson(body);
                if (req == null) return Reply.fail(400, "Bad Request", "MALFORMED_JSON", "JSON object body required");
                String title = req.optString("title", "").trim();
                if (title.isEmpty() || title.length() > 128 || containsControlChar(title)) {
                    return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "Group title is required");
                }
                List<String> members = parseStringArray(req.optJSONArray("members"));
                int disappearingSeconds = Math.max(0, req.optInt("disappearingSeconds", 0));
                boolean adminOnly = req.optBoolean("adminOnly", false);
                String description = req.has("description") && !req.isNull("description") ? req.optString("description", "").trim() : null;
                return Reply.ok(backend.createGroup(title, members, disappearingSeconds, adminOnly, description));
            }
            if (path.startsWith("/groups/")) {
                String rest = path.substring("/groups/".length());
                if ("join".equals(rest)) {
                    return Reply.fail(404, "Not Found", "NOT_FOUND", "Unknown endpoint");
                }
                int firstSlash = rest.indexOf('/');
                if (firstSlash > 0) {
                    String groupId = resolveClientChat(decodePathSegment(rest.substring(0, firstSlash)).trim());
                    if (groupId.isEmpty()) {
                        return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "Missing groupId");
                    }
                    String suffix = rest.substring(firstSlash + 1);
                    if ("members".equals(suffix)) {
                        if (!"POST".equals(method)) {
                            return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected POST");
                        }
                        JSONObject req = parseRequiredJson(body);
                        if (req == null) return Reply.fail(400, "Bad Request", "MALFORMED_JSON", "JSON object body required");
                        List<String> members = parseStringArray(req.optJSONArray("members"));
                        if (members.isEmpty()) {
                            return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "members array is required");
                        }
                        return Reply.ok(backend.updateGroup(groupId, null, null, members, null, null, null, null));
                    }
                    if (suffix.startsWith("members/")) {
                        String encodedAci = suffix.substring("members/".length());
                        if (!encodedAci.isEmpty() && !encodedAci.contains("/")) {
                            if (!"DELETE".equals(method)) {
                                return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected DELETE");
                            }
                            String aci = decodePathSegment(encodedAci).trim();
                            if (aci.isEmpty()) {
                                return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "Missing member aci");
                            }
                            return Reply.ok(backend.updateGroup(groupId, null, null, null, List.of(aci), null, null, null));
                        }
                    }
                    return Reply.fail(404, "Not Found", "NOT_FOUND", "Unknown endpoint");
                }
                if (!"PATCH".equals(method) && !"PUT".equals(method) && !"POST".equals(method)) {
                    return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected PATCH");
                }
                if (rest.isEmpty()) {
                    return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "Missing groupId");
                }
                String groupId = resolveClientChat(decodePathSegment(rest).trim());
                JSONObject req = parseOptionalJson(body);
                return Reply.ok(backend.updateGroup(
                    groupId,
                    req.has("title") && !req.isNull("title") ? req.optString("title", "").trim() : null,
                    req.has("adminOnly") ? req.optBoolean("adminOnly") : null,
                    req.has("addMembers") ? parseStringArray(req.optJSONArray("addMembers")) : null,
                    req.has("removeMembers") ? parseStringArray(req.optJSONArray("removeMembers")) : null,
                    req.has("promoteAdmin") && !req.isNull("promoteAdmin") ? req.optString("promoteAdmin", "").trim() : null,
                    req.has("demoteAdmin") && !req.isNull("demoteAdmin") ? req.optString("demoteAdmin", "").trim() : null,
                    req.has("description") && !req.isNull("description") ? req.optString("description", "").trim() : null
                ));
            }
            if (path.startsWith("/attachments/")) {
                if (!"GET".equals(method)) {
                    return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected GET");
                }
                String encodedId = path.substring("/attachments/".length());
                if (encodedId.isEmpty() || encodedId.contains("/")) {
                    return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "Missing attachment id");
                }
                String attachmentId = decodePathSegment(encodedId).trim();
                if (!SignalAttachmentCrypto.isValidAttachmentId(attachmentId)) {
                    return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "Invalid attachment id");
                }
                return Reply.ok(backend.getAttachment(attachmentId));
            }
            if ("/disconnect".equals(path)) {
                if (!"POST".equals(method)) {
                    return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected POST");
                }
                JSONObject req = parseOptionalJson(body);
                boolean wipe = req.optBoolean("wipe", true);
                lastConfirmedWipe = null;
                JSONObject result = backend.disconnect(wipe);
                if (wipe) {
                    if (!Boolean.TRUE.equals(result.opt("ok")) || !Boolean.TRUE.equals(result.opt("wiped"))
                        || !"disconnected".equals(result.opt("state"))) {
                        return Reply.fail(409, "Conflict", "WIPE_UNCONFIRMED", "Signal data removal was not confirmed");
                    }
                    lastConfirmedWipe = new Object();
                }
                return Reply.ok(result);
            }
            if ("/sync".equals(path) || "/api/signal/account/sync".equals(path) || "/api/alpha/signal/sync".equals(path)) {
                if (!"POST".equals(method)) {
                    return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected POST");
                }
                if (parseOptionalJson(body).length() != 0) {
                    return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "Expected an empty sync request");
                }
                return executeRateLimitedSync();
            }
            return Reply.fail(404, "Not Found", "NOT_FOUND", "Unknown endpoint");
        } catch (SignalClientEngine.BridgeException bridgeError) {
            return Reply.fail(bridgeError.statusCode, bridgeError.reasonPhrase, bridgeError.code, bridgeError.getMessage());
        } catch (JSONException malformed) {
            return Reply.fail(400, "Bad Request", "MALFORMED_JSON", "Invalid JSON payload");
        } catch (RuntimeException failed) {
            Log.e(TAG, "Unhandled Signal bridge error on " + method);
            return Reply.fail(500, "Internal Server Error", "INTERNAL_ERROR", "Signal bridge error");
        }
    }

    private Reply dispatchChatSubroute(String method, String path, byte[] body)
        throws SignalClientEngine.BridgeException, JSONException {
        String rest = path.substring("/chats/".length());
        if (rest.isEmpty()) return null;
        int slash = rest.indexOf('/');
        if (slash < 0) {
            if ("DELETE".equals(method)) {
                String chatId = resolveClientChat(decodePathSegment(rest).trim());
                if (chatId.isEmpty()) {
                    return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "Missing chatId");
                }
                return Reply.ok(backend.deleteChat(chatId));
            }
            return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected DELETE");
        }
        String encodedChatId = rest.substring(0, slash);
        String action = rest.substring(slash + 1);
        if (encodedChatId.isEmpty() || action.contains("/")) {
            return null;
        }
        String chatId = resolveClientChat(decodePathSegment(encodedChatId).trim());
        if (chatId.isEmpty()) {
            return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "chatId must not be blank");
        }
        if (!"POST".equals(method)) {
            return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected POST");
        }
        JSONObject req = parseOptionalJson(body);
        return switch (action) {
            case "disappearing" -> Reply.ok(backend.setDisappearing(chatId, Math.max(0, req.optInt("seconds", 0))));
            case "pin" -> Reply.ok(backend.updateChatFlags(chatId, req.optBoolean("pinned", true), null, null, null));
            case "mute" -> Reply.ok(backend.updateChatFlags(chatId, null, req.optBoolean("muted", true), null, null));
            case "archive" -> Reply.ok(backend.updateChatFlags(chatId, null, null, req.optBoolean("archived", true), null));
            case "block" -> Reply.ok(backend.updateChatFlags(chatId, null, null, null, req.optBoolean("blocked", true)));
            case "clear" -> Reply.ok(backend.clearChat(chatId));
            default -> null;
        };
    }

    private static List<String> parseStringArray(JSONArray arr) {
        if (arr == null) return List.of();
        List<String> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            String val = arr.optString(i, "").trim();
            if (!val.isEmpty()) out.add(val);
        }
        return out;
    }

    private static boolean verifyBearerAuth(String headerValue, String expected) {
        if (expected == null || expected.isEmpty() || headerValue == null) return false;
        if (!headerValue.startsWith("Bearer ")) return false;
        String candidate = headerValue.substring(7);
        if (candidate.isEmpty()) return false;
        return MessageDigest.isEqual(
            expected.getBytes(StandardCharsets.UTF_8),
            candidate.getBytes(StandardCharsets.UTF_8)
        );
    }

    static boolean isLoopbackHost(String host, int boundPort) {
        if (host == null || host.isEmpty() || boundPort <= 0) return false;
        String normalized = host.toLowerCase(Locale.ROOT);
        String suffix = ":" + boundPort;
        return ("127.0.0.1" + suffix).equals(normalized) || ("localhost" + suffix).equals(normalized);
    }

    private static boolean isUniqueHeader(String lowerName) {
        return "host".equals(lowerName) || "authorization".equals(lowerName) || "content-length".equals(lowerName);
    }

    private static boolean containsControlChar(String text) {
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch < 0x20 || ch == 0x7f) return true;
        }
        return false;
    }

    private static long parseNonNegativeLength(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > 10) return -1L;
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch < '0' || ch > '9') return -1L;
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException overflow) {
            return MAX_MEDIA_BODY_BYTES + 1L;
        }
    }

    private static List<SignalClientEngine.OutboundAttachment> parseOutboundAttachments(JSONObject req)
        throws SignalClientEngine.BridgeException {
        List<JSONObject> items = new ArrayList<>();
        JSONArray arr = req.optJSONArray("attachments");
        if (arr != null) {
            if (arr.length() == 0 || arr.length() > MAX_ATTACHMENTS_PER_MESSAGE) {
                throw new SignalClientEngine.BridgeException(
                    400,
                    "Bad Request",
                    "INVALID_ARGUMENT",
                    "attachments must contain 1.." + MAX_ATTACHMENTS_PER_MESSAGE + " entries"
                );
            }
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.optJSONObject(i);
                if (obj == null) {
                    throw new SignalClientEngine.BridgeException(400, "Bad Request", "INVALID_ARGUMENT", "Malformed attachment entry");
                }
                items.add(obj);
            }
        } else if (req.has("dataBase64")) {
            items.add(req);
        } else {
            return List.of();
        }

        List<SignalClientEngine.OutboundAttachment> out = new ArrayList<>(items.size());
        long totalBytes = 0L;
        for (JSONObject item : items) {
            String contentType = item.optString("contentType", "application/octet-stream").trim();
            if (contentType.isEmpty() || contentType.length() > MAX_CONTENT_TYPE_CHARS || containsControlChar(contentType)) {
                throw new SignalClientEngine.BridgeException(400, "Bad Request", "INVALID_ARGUMENT", "Invalid attachment contentType");
            }
            Object voice = item.opt("voiceNote");
            if (item.has("voiceNote") && !(voice instanceof Boolean)) {
                throw new SignalClientEngine.BridgeException(400, "Bad Request", "INVALID_ARGUMENT", "Expected a boolean voiceNote");
            }
            boolean voiceNote = Boolean.TRUE.equals(voice);
            if (voiceNote && !SignalClientEngine.isAudioType(contentType)) {
                throw new SignalClientEngine.BridgeException(400, "Bad Request", "INVALID_ARGUMENT", "A voice message requires audio");
            }
            String fileName = item.isNull("fileName") ? null : item.optString("fileName", "").trim();
            if (fileName != null && (fileName.length() > MAX_FILENAME_CHARS || containsControlChar(fileName))) {
                throw new SignalClientEngine.BridgeException(400, "Bad Request", "INVALID_ARGUMENT", "Invalid attachment fileName");
            }
            String caption = item.isNull("caption") ? null : item.optString("caption", "").trim();
            if (caption != null && (caption.length() > MAX_TEXT_CHARS || caption.indexOf('\0') >= 0)) {
                throw new SignalClientEngine.BridgeException(400, "Bad Request", "INVALID_ARGUMENT", "Invalid attachment caption");
            }
            String dataB64 = item.optString("dataBase64", "").trim();
            if (dataB64.isEmpty()) {
                throw new SignalClientEngine.BridgeException(400, "Bad Request", "INVALID_ARGUMENT", "Attachment dataBase64 is required");
            }
            byte[] decoded;
            try {
                decoded = Base64.getDecoder().decode(dataB64);
            } catch (IllegalArgumentException badBase64) {
                throw new SignalClientEngine.BridgeException(400, "Bad Request", "INVALID_ARGUMENT", "Attachment dataBase64 is invalid");
            }
            if (decoded.length == 0) {
                throw new SignalClientEngine.BridgeException(400, "Bad Request", "INVALID_ARGUMENT", "Attachment data must not be empty");
            }
            totalBytes += decoded.length;
            if (totalBytes > SignalAttachmentCrypto.MAX_MESSAGE_UPLOAD_PLAINTEXT_BYTES) {
                throw new SignalClientEngine.BridgeException(
                    413,
                    "Payload Too Large",
                    "PAYLOAD_TOO_LARGE",
                    "Attachments in one message exceed the 4 MiB total"
                );
            }
            int width = Math.max(0, item.optInt("width", 0));
            int height = Math.max(0, item.optInt("height", 0));
            out.add(new SignalClientEngine.OutboundAttachment(contentType, fileName, decoded, width, height, caption, voiceNote));
        }
        return out;
    }

    private static String readCrLfLine(InputStream in, int[] budget) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(128);
        int prev = -1;
        while (true) {
            int next = in.read();
            if (next < 0) {
                throw new EOFException("Unexpected EOF while reading HTTP header line");
            }
            budget[0] -= 1;
            if (budget[0] < 0) return null;
            if (next == '\n') {
                byte[] raw = out.toByteArray();
                int len = (prev == '\r' && raw.length > 0) ? raw.length - 1 : raw.length;
                return new String(raw, 0, len, StandardCharsets.UTF_8);
            }
            out.write(next);
            prev = next;
        }
    }

    private static byte[] readFixedBody(InputStream in, int length) throws IOException {
        byte[] buf = new byte[length];
        int offset = 0;
        while (offset < length) {
            int n = in.read(buf, offset, length - offset);
            if (n < 0) return null;
            offset += n;
        }
        return buf;
    }

    private static void sendHttpReply(OutputStream out, Reply reply) throws IOException {
        byte[] jsonBytes = reply.body().toString().getBytes(StandardCharsets.UTF_8);
        StringBuilder head = new StringBuilder(256);
        head.append("HTTP/1.1 ").append(reply.status()).append(' ').append(reply.reason()).append("\r\n");
        head.append("Content-Type: application/json; charset=utf-8\r\n");
        head.append("Content-Length: ").append(jsonBytes.length).append("\r\n");
        head.append("Cache-Control: no-store\r\n");
        head.append("Connection: close\r\n");
        if (reply.status() == 401) {
            head.append("WWW-Authenticate: Bearer realm=\"alpha-signal-bridge\"\r\n");
        }
        head.append("\r\n");
        out.write(head.toString().getBytes(StandardCharsets.US_ASCII));
        out.write(jsonBytes);
        out.flush();
    }

    private static Map<String, String> parseQueryParams(String rawQuery) {
        Map<String, String> out = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isEmpty()) return out;
        for (String pair : rawQuery.split("&")) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            String key = decodeUtf8(eq >= 0 ? pair.substring(0, eq) : pair);
            String val = eq >= 0 ? decodeUtf8(pair.substring(eq + 1)) : "";
            if (!key.isEmpty()) {
                out.put(key, val);
            }
        }
        return out;
    }

    private static String decodeUtf8(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8.name());
        } catch (Exception fallback) {
            return value;
        }
    }

    /** RFC 3986 percent-decoding for URI path segments that preserves literal {@code '+'} characters. */
    static String decodePathSegment(String raw) {
        if (raw == null || raw.indexOf('%') < 0) return raw == null ? "" : raw;
        ByteArrayOutputStream out = new ByteArrayOutputStream(raw.length());
        int i = 0;
        while (i < raw.length()) {
            char ch = raw.charAt(i);
            if (ch == '%' && i + 2 < raw.length()) {
                int hi = Character.digit(raw.charAt(i + 1), 16);
                int lo = Character.digit(raw.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) {
                    out.write((hi << 4) | lo);
                    i += 3;
                    continue;
                }
            }
            byte[] utf8 = String.valueOf(ch).getBytes(StandardCharsets.UTF_8);
            out.write(utf8, 0, utf8.length);
            i += 1;
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    private static int parseIntQuery(String raw, int fallback, int min, int max) {
        if (raw == null || raw.isBlank()) return fallback;
        try {
            int val = Integer.parseInt(raw.trim());
            return Math.max(min, Math.min(val, max));
        } catch (NumberFormatException invalid) {
            return fallback;
        }
    }

    private static long parseLongQuery(String raw, long fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try {
            return Math.max(0L, Long.parseLong(raw.trim()));
        } catch (NumberFormatException invalid) {
            return fallback;
        }
    }

    private static JSONObject parseOptionalJson(byte[] body) throws JSONException {
        if (body == null || body.length == 0) return new JSONObject();
        String trimmed = new String(body, StandardCharsets.UTF_8).trim();
        return trimmed.isEmpty() ? new JSONObject() : new JSONObject(trimmed);
    }

    private static JSONObject parseRequiredJson(byte[] body) throws JSONException {
        if (body == null || body.length == 0) return null;
        String trimmed = new String(body, StandardCharsets.UTF_8).trim();
        return trimmed.isEmpty() ? null : new JSONObject(trimmed);
    }

    private static String firstNonBlank(String... candidates) {
        for (String candidate : candidates) {
            if (candidate != null && !candidate.isBlank()) {
                return candidate.trim();
            }
        }
        return "";
    }

    private static void closeSocketQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }
}

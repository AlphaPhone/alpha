package ai.alphacompute.alphaphone.linux;

import ai.alphacompute.alphaphone.AlphaCorePluginDispatch;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.R;
import ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService;
import ai.alphacompute.control.AlphaAccessibilityService;
import ai.alphacompute.control.AlphaControlPolicy;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.eliza.plugins.system.SystemFacts;
import android.Manifest;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.UserManager;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Opt-in loopback-only HTTP/JSON bridge exposing selected non-interactive Alpha Core capabilities
 * to the AVF Debian Linux guest ({@code com.android.virtualization.terminal}).
 *
 * <p>Default OFF: no socket is bound until {@link #start()} is explicitly invoked. Every request
 * must target {@code 127.0.0.1} or {@code localhost}, omit {@code Origin}, stay within strict
 * header and body bounds, and authenticate with a constant-time 256-bit rotatable bearer token.
 */
public final class AlphaLinuxLoopbackBridge {
    /** API version reported by {@code GET /v1/version}. */
    public static final String API_VERSION = "v1";
    /** Bundled POSIX CLI asset packaged inside {@code alpha-control} assets. */
    public static final String CLI_ASSET_NAME = "alpha-cli.sh";
    /** Notification channel id used by {@code POST /v1/notify}. */
    public static final String NOTIFY_CHANNEL_ID = "alpha-linux-cli";
    /** Maximum accepted HTTP request line plus header section size in bytes. */
    public static final int MAX_HEADER_BYTES = 8_192;
    /** Maximum accepted HTTP header count per request. */
    public static final int MAX_HEADERS = 32;
    /** Maximum accepted HTTP request body size in bytes. */
    public static final int MAX_BODY_BYTES = 65_536;
    /** Per-connection socket read timeout in milliseconds. */
    public static final int SOCKET_READ_TIMEOUT_MS = 5_000;
    private static final int TOKEN_BYTES = 32;
    private static final int MAX_TITLE_CHARS = 200;
    private static final int MAX_NOTIFY_BODY_CHARS = 4_096;
    private static final int MAX_TAG_CHARS = 64;
    private static final int MAX_WORKERS = 8;
    private static final int WORKER_QUEUE_CAPACITY = 16;

    /** Immutable snapshot of a started loopback bridge session. */
    public record BridgeSession(int port, String baseUrl, String bearerToken) {}

    /** Immutable HTTP JSON response returned by capability handlers. */
    public record HttpResponse(int statusCode, String reasonPhrase, JSONObject body) {
        /** Returns a 200 OK response carrying {@code body}. */
        public static HttpResponse ok(JSONObject body) {
            return new HttpResponse(200, "OK", body);
        }

        /** Returns an error JSON response with {@code statusCode}, {@code code}, and {@code message}. */
        public static HttpResponse error(int statusCode, String reason, String code, String message) {
            try {
                JSONObject payload = new JSONObject()
                    .put("ok", false)
                    .put("code", code)
                    .put("error", message == null ? code : message);
                return new HttpResponse(statusCode, reason, payload);
            } catch (JSONException impossible) {
                throw new IllegalStateException(impossible);
            }
        }
    }

    /** Host capability seam mapping bridge endpoints onto existing Alpha Core primitives. */
    public interface HostCapabilities {
        /** Returns version and build metadata. */
        HttpResponse version(int boundPort) throws JSONException;
        /** Returns live battery and power facts. */
        HttpResponse battery() throws JSONException;
        /** Posts a local notification when notification permission is already granted. */
        HttpResponse notify(String title, String body, String tag) throws JSONException;
        /** Opens the Android share sheet for bounded text when the device is unlocked. */
        HttpResponse share(String text, String title) throws JSONException;
        /** Returns a read-only summary of current foreground screen and control state. */
        HttpResponse screen() throws JSONException;
    }

    private static final Object SINGLETON_LOCK = new Object();
    private static AlphaLinuxLoopbackBridge sharedInstance;

    private final HostCapabilities capabilities;
    private final SecureRandom secureRandom;
    private final Object stateLock = new Object();
    private volatile String bearerToken;
    private volatile int boundPort;
    private volatile boolean running;
    private ServerSocket serverSocket;
    private ThreadPoolExecutor workers;

    /** Returns the process-wide bridge instance without starting or binding any socket. */
    public static AlphaLinuxLoopbackBridge shared(Context context) {
        Objects.requireNonNull(context, "context");
        synchronized (SINGLETON_LOCK) {
            if (sharedInstance == null) {
                Context appContext = context.getApplicationContext();
                sharedInstance = new AlphaLinuxLoopbackBridge(androidCapabilities(appContext), new SecureRandom());
            }
            return sharedInstance;
        }
    }

    /** Stops the shared loopback bridge if it was previously instantiated and started. */
    public static void stopIfRunning() {
        AlphaLinuxLoopbackBridge active;
        synchronized (SINGLETON_LOCK) {
            active = sharedInstance;
        }
        if (active != null) {
            active.stop();
        }
    }

    /** Creates an opt-in loopback bridge backed by {@code capabilities} (initially stopped). */
    public AlphaLinuxLoopbackBridge(HostCapabilities capabilities) {
        this(capabilities, new SecureRandom());
    }

    AlphaLinuxLoopbackBridge(HostCapabilities capabilities, SecureRandom secureRandom) {
        this.capabilities = Objects.requireNonNull(capabilities, "capabilities");
        this.secureRandom = Objects.requireNonNull(secureRandom, "secureRandom");
    }

    /** Binds strictly to {@code 127.0.0.1} on an ephemeral port and returns an atomic session snapshot. */
    public BridgeSession startSession() throws IOException {
        synchronized (stateLock) {
            int activePort = start(0);
            return new BridgeSession(activePort, "http://127.0.0.1:" + activePort, bearerToken);
        }
    }

    /** Binds strictly to {@code 127.0.0.1} on an ephemeral loopback port and returns the port. */
    public int start() throws IOException {
        return start(0);
    }

    /** Binds strictly to {@code 127.0.0.1} on {@code preferredPort} (0 for ephemeral) and returns the bound port. */
    public int start(int preferredPort) throws IOException {
        if (preferredPort < 0 || preferredPort > 65_535) {
            throw new IllegalArgumentException("Port must be in 0..65535");
        }
        synchronized (stateLock) {
            if (running && serverSocket != null && !serverSocket.isClosed()) {
                return boundPort;
            }
            InetAddress loopback = InetAddress.getByAddress(new byte[] { 127, 0, 0, 1 });
            ServerSocket server = new ServerSocket(preferredPort, 16, loopback);
            String token = generateHexToken();
            ThreadPoolExecutor pool = new ThreadPoolExecutor(
                1,
                MAX_WORKERS,
                30L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(WORKER_QUEUE_CAPACITY),
                task -> {
                    Thread thread = new Thread(task, "AlphaLinuxBridgeConn");
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.AbortPolicy()
            );
            pool.allowCoreThreadTimeOut(true);
            serverSocket = server;
            workers = pool;
            bearerToken = token;
            final int activePort = server.getLocalPort();
            boundPort = activePort;
            running = true;
            Thread acceptThread = new Thread(() -> acceptLoop(server, pool, activePort), "AlphaLinuxBridgeAccept");
            acceptThread.setDaemon(true);
            acceptThread.start();
            return activePort;
        }
    }

    /** Stops listening, revokes the active bearer token, and shuts down connection workers. */
    public void stop() {
        ServerSocket toClose;
        ThreadPoolExecutor poolToStop;
        synchronized (stateLock) {
            running = false;
            bearerToken = null;
            boundPort = 0;
            toClose = serverSocket;
            serverSocket = null;
            poolToStop = workers;
            workers = null;
        }
        if (toClose != null) {
            try {
                toClose.close();
            } catch (IOException ignored) {
            }
        }
        if (poolToStop != null) {
            poolToStop.shutdownNow();
        }
    }

    /** Reports whether the loopback HTTP server is currently bound and accepting connections. */
    public boolean isRunning() {
        return running;
    }

    /** Returns the active loopback port, or 0 when stopped. */
    public int port() {
        return boundPort;
    }

    /** Returns the active loopback base URL ({@code http://127.0.0.1:<port>}), or null when stopped. */
    public String baseUrl() {
        int activePort = boundPort;
        return running && activePort > 0 ? "http://127.0.0.1:" + activePort : null;
    }

    /** Returns the active 256-bit hex bearer token, or null when stopped. */
    public String bearerToken() {
        return bearerToken;
    }

    /** Replaces the active 256-bit bearer token immediately while keeping the socket bound. */
    public String rotateToken() {
        return rotateSession().bearerToken();
    }

    /** Replaces the active 256-bit bearer token atomically and returns the updated session snapshot. */
    public BridgeSession rotateSession() {
        synchronized (stateLock) {
            if (!running) {
                throw new IllegalStateException("Bridge is not running");
            }
            String next = generateHexToken();
            bearerToken = next;
            int activePort = boundPort;
            return new BridgeSession(activePort, "http://127.0.0.1:" + activePort, next);
        }
    }

    /** Functional seam for opening bundled APK assets (defaults to {@link Context#getAssets()}). */
    @FunctionalInterface
    public interface AssetOpener {
        InputStream open(String assetName) throws IOException;
    }

    /** Reads the bundled zero-dependency POSIX {@code alpha-cli.sh} asset from {@code AssetManager}. */
    public static String readBundledCliScript(Context context) throws IOException {
        Objects.requireNonNull(context, "context");
        Context appContext = context.getApplicationContext();
        return readBundledCliScript(name -> appContext.getAssets().open(name));
    }

    /** Reads the bundled zero-dependency POSIX {@code alpha-cli.sh} asset via {@code assets}. */
    public static String readBundledCliScript(AssetOpener assets) throws IOException {
        Objects.requireNonNull(assets, "assets");
        try (InputStream in = assets.open(CLI_ASSET_NAME)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(4_096);
            byte[] buf = new byte[4_096];
            int total = 0;
            int read;
            while ((read = in.read(buf)) != -1) {
                total += read;
                if (total > MAX_BODY_BYTES) {
                    throw new IOException("Bundled CLI asset exceeds 64 KiB limit");
                }
                out.write(buf, 0, read);
            }
            return out.toString(StandardCharsets.UTF_8);
        }
    }

    /** Returns non-secret operational status JSON (never exposes the bearer token). */
    public JSONObject statusJson(Context context) throws JSONException {
        AssetOpener opener = context == null
            ? null
            : name -> context.getApplicationContext().getAssets().open(name);
        return statusJson(opener);
    }

    /** Returns non-secret operational status JSON using {@code assets} to probe CLI availability. */
    public JSONObject statusJson(AssetOpener assets) throws JSONException {
        boolean active;
        int activePort;
        String url;
        synchronized (stateLock) {
            active = running;
            activePort = active ? boundPort : 0;
            url = active && activePort > 0 ? "http://127.0.0.1:" + activePort : null;
        }
        boolean cliAvailable = false;
        if (assets != null) {
            try (InputStream ignored = assets.open(CLI_ASSET_NAME)) {
                cliAvailable = true;
            } catch (IOException | RuntimeException unavailable) {
                cliAvailable = false;
            }
        }
        return new JSONObject()
            .put("ok", true)
            .put("running", active)
            .put("port", activePort)
            .put("baseUrl", url == null ? JSONObject.NULL : url)
            .put("cliAsset", CLI_ASSET_NAME)
            .put("cliAvailable", cliAvailable);
    }

    private String generateHexToken() {
        byte[] raw = new byte[TOKEN_BYTES];
        secureRandom.nextBytes(raw);
        StringBuilder hex = new StringBuilder(TOKEN_BYTES * 2);
        for (byte b : raw) {
            hex.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        }
        return hex.toString();
    }

    private void acceptLoop(ServerSocket server, ThreadPoolExecutor pool, int activePort) {
        while (running && !server.isClosed()) {
            try {
                Socket client = server.accept();
                if (client.getInetAddress() == null || !client.getInetAddress().isLoopbackAddress()) {
                    closeQuietly(client);
                    continue;
                }
                try {
                    pool.execute(() -> serveClient(client, activePort));
                } catch (RejectedExecutionException overloaded) {
                    closeQuietly(client);
                }
            } catch (IOException stopped) {
                if (!running || server.isClosed()) break;
            }
        }
    }

    private void serveClient(Socket client, int activePort) {
        try (Socket socket = client) {
            socket.setSoTimeout(SOCKET_READ_TIMEOUT_MS);
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            HttpResponse response = handleSingleRequest(in, activePort);
            boolean unauthorized = response.statusCode() == 401;
            writeResponse(out, response, unauthorized);
            try {
                socket.shutdownOutput();
            } catch (IOException ignored) {
            }
            try {
                int buffered = in.available();
                if (buffered > 0) {
                    byte[] drain = new byte[Math.min(buffered, 4_096)];
                    in.read(drain);
                }
            } catch (IOException ignored) {
            }
        } catch (SocketException ignored) {
        } catch (IOException ignored) {
        }
    }

    private HttpResponse handleSingleRequest(InputStream in, int activePort) throws IOException {
        HeaderBudget budget = new HeaderBudget(MAX_HEADER_BYTES);
        String requestLine;
        try {
            requestLine = readLineBounded(in, budget);
        } catch (RequestParseException parseError) {
            return parseError.response;
        }
        if (requestLine == null || requestLine.isEmpty()) {
            return HttpResponse.error(400, "Bad Request", "BAD_REQUEST", "Empty HTTP request");
        }
        String[] parts = requestLine.split(" ");
        if (parts.length != 3) {
            return HttpResponse.error(400, "Bad Request", "BAD_REQUEST", "Malformed HTTP request line");
        }
        String method = parts[0];
        String rawTarget = parts[1];
        String version = parts[2];
        if (!"HTTP/1.1".equals(version) && !"HTTP/1.0".equals(version)) {
            return HttpResponse.error(400, "Bad Request", "BAD_REQUEST", "Unsupported HTTP version");
        }
        if (rawTarget.isEmpty() || !rawTarget.startsWith("/") || hasControlChars(rawTarget)) {
            return HttpResponse.error(400, "Bad Request", "BAD_REQUEST", "Malformed request target");
        }

        Map<String, String> headers = new LinkedHashMap<>();
        boolean hasOrigin = false;
        int headerCount = 0;
        while (true) {
            String line;
            try {
                line = readLineBounded(in, budget);
            } catch (RequestParseException parseError) {
                return parseError.response;
            }
            if (line == null) {
                return HttpResponse.error(400, "Bad Request", "BAD_REQUEST", "Incomplete HTTP headers");
            }
            if (line.isEmpty()) break;
            headerCount++;
            if (headerCount > MAX_HEADERS) {
                return HttpResponse.error(431, "Request Header Fields Too Large", "HEADERS_TOO_LARGE", "Too many HTTP headers");
            }
            int colon = line.indexOf(':');
            if (colon <= 0) {
                return HttpResponse.error(400, "Bad Request", "BAD_REQUEST", "Malformed HTTP header");
            }
            String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(colon + 1).trim();
            if (name.isEmpty() || hasControlChars(name) || hasControlChars(value)) {
                return HttpResponse.error(400, "Bad Request", "BAD_REQUEST", "Invalid characters in HTTP header");
            }
            if ("origin".equals(name)) {
                hasOrigin = true;
            }
            if ("transfer-encoding".equals(name)) {
                return HttpResponse.error(400, "Bad Request", "BAD_REQUEST", "Transfer-Encoding is not supported");
            }
            if (headers.containsKey(name)
                && ("host".equals(name) || "authorization".equals(name) || "content-length".equals(name))) {
                return HttpResponse.error(400, "Bad Request", "BAD_REQUEST", "Duplicate critical HTTP header: " + name);
            }
            headers.put(name, value);
        }

        if (hasOrigin) {
            return HttpResponse.error(403, "Forbidden", "ORIGIN_FORBIDDEN", "Cross-origin requests are forbidden");
        }
        String host = headers.get("host");
        if (!isValidLoopbackHost(host, activePort)) {
            return HttpResponse.error(403, "Forbidden", "INVALID_HOST", "Host must be 127.0.0.1 or localhost");
        }
        if (!isAuthorized(headers.get("authorization"))) {
            return HttpResponse.error(401, "Unauthorized", "UNAUTHORIZED", "Valid bearer token required");
        }

        if (!"GET".equals(method) && !"POST".equals(method)) {
            return HttpResponse.error(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Only GET and POST are supported");
        }

        int contentLength = 0;
        String clHeader = headers.get("content-length");
        if (clHeader != null) {
            if (!isAsciiDigits(clHeader)) {
                return HttpResponse.error(400, "Bad Request", "BAD_REQUEST", "Malformed Content-Length");
            }
            long parsedLength;
            try {
                parsedLength = Long.parseLong(clHeader);
            } catch (NumberFormatException overflow) {
                return HttpResponse.error(413, "Payload Too Large", "PAYLOAD_TOO_LARGE", "Request body exceeds 64 KiB limit");
            }
            if (parsedLength > MAX_BODY_BYTES) {
                return HttpResponse.error(413, "Payload Too Large", "PAYLOAD_TOO_LARGE", "Request body exceeds 64 KiB limit");
            }
            contentLength = (int) parsedLength;
        }
        if ("GET".equals(method) && contentLength > 0) {
            return HttpResponse.error(400, "Bad Request", "BAD_REQUEST", "GET requests must not include a body");
        }

        byte[] bodyBytes = new byte[0];
        if (contentLength > 0) {
            try {
                bodyBytes = readExactBytes(in, contentLength);
            } catch (EOFException truncated) {
                return HttpResponse.error(400, "Bad Request", "BAD_REQUEST", "Truncated request body");
            }
        }

        int queryIndex = rawTarget.indexOf('?');
        String path = queryIndex >= 0 ? rawTarget.substring(0, queryIndex) : rawTarget;
        if (path.contains("..")) {
            return HttpResponse.error(400, "Bad Request", "BAD_REQUEST", "Invalid path");
        }
        // Body reads and Android capability calls can outlive the grant.
        if (!isAuthorized(headers.get("authorization"))) return retired();
        HttpResponse result = route(method, path, bodyBytes, activePort);
        return isAuthorized(headers.get("authorization")) ? result : retired();
    }

    private static HttpResponse retired() {
        return HttpResponse.error(401, "Unauthorized", "UNAUTHORIZED", "Linux bridge grant ended");
    }

    private HttpResponse route(String method, String path, byte[] bodyBytes, int activePort) {
        try {
            return switch (path) {
                case "/v1/version" -> "GET".equals(method)
                    ? capabilities.version(activePort)
                    : methodNotAllowed("GET");
                case "/v1/battery" -> "GET".equals(method)
                    ? capabilities.battery()
                    : methodNotAllowed("GET");
                case "/v1/screen" -> "GET".equals(method)
                    ? capabilities.screen()
                    : methodNotAllowed("GET");
                case "/v1/notify" -> "POST".equals(method)
                    ? dispatchNotify(bodyBytes)
                    : methodNotAllowed("POST");
                case "/v1/share" -> "POST".equals(method)
                    ? dispatchShare(bodyBytes)
                    : methodNotAllowed("POST");
                default -> HttpResponse.error(404, "Not Found", "NOT_FOUND", "Unknown endpoint: " + path);
            };
        } catch (JSONException malformed) {
            return HttpResponse.error(400, "Bad Request", "MALFORMED_JSON", "Invalid JSON payload");
        } catch (RuntimeException failed) {
            return HttpResponse.error(500, "Internal Server Error", "INTERNAL_ERROR", "Capability execution failed");
        }
    }

    private HttpResponse dispatchNotify(byte[] bodyBytes) throws JSONException {
        JSONObject payload = parseJsonObject(bodyBytes);
        if (payload == null) {
            return HttpResponse.error(400, "Bad Request", "MALFORMED_JSON", "JSON object body required");
        }
        String title = payload.optString("title", "");
        String body = payload.optString("body", "");
        String tag = payload.optString("tag", "");
        if (title.isBlank() || title.length() > MAX_TITLE_CHARS || hasControlChars(title)) {
            return HttpResponse.error(400, "Bad Request", "INVALID_ARGUMENT", "title must be 1..200 printable characters");
        }
        if (body.isBlank() || body.length() > MAX_NOTIFY_BODY_CHARS || body.indexOf('\0') >= 0) {
            return HttpResponse.error(400, "Bad Request", "INVALID_ARGUMENT", "body must be 1..4096 characters");
        }
        if (!tag.isEmpty() && (tag.length() > MAX_TAG_CHARS || !isSafeTag(tag))) {
            return HttpResponse.error(400, "Bad Request", "INVALID_ARGUMENT", "tag must be 1..64 safe ASCII characters");
        }
        return capabilities.notify(title, body, tag.isEmpty() ? null : tag);
    }

    private HttpResponse dispatchShare(byte[] bodyBytes) throws JSONException {
        JSONObject payload = parseJsonObject(bodyBytes);
        if (payload == null) {
            return HttpResponse.error(400, "Bad Request", "MALFORMED_JSON", "JSON object body required");
        }
        String text = payload.optString("text", "");
        String title = payload.optString("title", "");
        if (text.isBlank() || text.indexOf('\0') >= 0 || text.getBytes(StandardCharsets.UTF_8).length > MAX_BODY_BYTES) {
            return HttpResponse.error(400, "Bad Request", "INVALID_ARGUMENT", "text must be non-empty UTF-8 up to 64 KiB");
        }
        if (title.length() > MAX_TITLE_CHARS || hasControlChars(title)) {
            return HttpResponse.error(400, "Bad Request", "INVALID_ARGUMENT", "title must be at most 200 printable characters");
        }
        return capabilities.share(text, title);
    }

    private static HttpResponse methodNotAllowed(String allowed) {
        return HttpResponse.error(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Expected HTTP " + allowed);
    }

    private static JSONObject parseJsonObject(byte[] bodyBytes) throws JSONException {
        if (bodyBytes == null || bodyBytes.length == 0) return null;
        String raw = new String(bodyBytes, StandardCharsets.UTF_8).trim();
        if (raw.isEmpty()) return null;
        return new JSONObject(raw);
    }

    private boolean isAuthorized(String authHeader) {
        String expected = bearerToken;
        if (expected == null || expected.isEmpty() || authHeader == null) return false;
        if (!authHeader.startsWith("Bearer ")) return false;
        String provided = authHeader.substring("Bearer ".length());
        if (provided.isEmpty()) return false;
        return MessageDigest.isEqual(
            expected.getBytes(StandardCharsets.UTF_8),
            provided.getBytes(StandardCharsets.UTF_8)
        );
    }

    /** Validates that {@code hostHeader} names strictly {@code 127.0.0.1:<activePort>} or {@code localhost:<activePort>} (portless allowed only for port 80). */
    static boolean isValidLoopbackHost(String hostHeader, int activePort) {
        if (hostHeader == null || hostHeader.isEmpty() || activePort <= 0) return false;
        String lower = hostHeader.toLowerCase(Locale.ROOT);
        if (activePort == 80 && ("127.0.0.1".equals(lower) || "localhost".equals(lower))) {
            return true;
        }
        String portSuffix = ":" + activePort;
        return ("127.0.0.1" + portSuffix).equals(lower) || ("localhost" + portSuffix).equals(lower);
    }

    private static boolean hasControlChars(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7f) return true;
        }
        return false;
    }

    private static boolean isAsciiDigits(String value) {
        if (value == null || value.isEmpty() || value.length() > 10) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    private static boolean isSafeTag(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9')
                || c == '-' || c == '_' || c == '.' || c == ':';
            if (!ok) return false;
        }
        return true;
    }

    private static final class HeaderBudget {
        int remaining;

        HeaderBudget(int maxBytes) {
            this.remaining = maxBytes;
        }
    }

    private static final class RequestParseException extends Exception {
        private static final long serialVersionUID = 1L;
        final HttpResponse response;

        RequestParseException(HttpResponse response) {
            this.response = response;
        }
    }

    private static String readLineBounded(InputStream in, HeaderBudget budget) throws IOException, RequestParseException {
        ByteArrayOutputStream line = new ByteArrayOutputStream(128);
        boolean sawByte = false;
        while (true) {
            int b = in.read();
            if (b == -1) {
                if (!sawByte) return null;
                break;
            }
            sawByte = true;
            budget.remaining--;
            if (budget.remaining < 0) {
                throw new RequestParseException(
                    HttpResponse.error(431, "Request Header Fields Too Large", "HEADERS_TOO_LARGE", "HTTP header section exceeds 8 KiB")
                );
            }
            if (b == '\n') break;
            if (b != '\r') {
                line.write(b);
            }
        }
        return line.toString(StandardCharsets.UTF_8);
    }

    private static byte[] readExactBytes(InputStream in, int length) throws IOException {
        byte[] buffer = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = in.read(buffer, offset, length - offset);
            if (read == -1) {
                throw new EOFException("Unexpected EOF");
            }
            offset += read;
        }
        return buffer;
    }

    private static void writeResponse(OutputStream out, HttpResponse response, boolean includeWwwAuthenticate)
        throws IOException {
        byte[] jsonBytes = response.body().toString().getBytes(StandardCharsets.UTF_8);
        StringBuilder head = new StringBuilder(256);
        head.append("HTTP/1.1 ")
            .append(response.statusCode())
            .append(' ')
            .append(response.reasonPhrase())
            .append("\r\n");
        head.append("Content-Type: application/json; charset=utf-8\r\n");
        head.append("Cache-Control: no-store\r\n");
        head.append("X-Content-Type-Options: nosniff\r\n");
        if (includeWwwAuthenticate) {
            head.append("WWW-Authenticate: Bearer\r\n");
        }
        head.append("Content-Length: ").append(jsonBytes.length).append("\r\n");
        head.append("Connection: close\r\n\r\n");
        out.write(head.toString().getBytes(StandardCharsets.US_ASCII));
        out.write(jsonBytes);
        out.flush();
    }

    private static void closeQuietly(Socket socket) {
        if (socket == null) return;
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    /** Creates the default Android Core capability adapter reusing existing Alpha Core primitives. */
    public static HostCapabilities androidCapabilities(Context context) {
        Context appContext = context.getApplicationContext();
        AtomicInteger notificationIds = new AtomicInteger(41_000);
        return new HostCapabilities() {
            @Override public HttpResponse version(int activePort) throws JSONException {
                return HttpResponse.ok(new JSONObject()
                    .put("ok", true)
                    .put("apiVersion", API_VERSION)
                    .put("appVersion", BuildConfig.VERSION_NAME)
                    .put("versionCode", BuildConfig.VERSION_CODE)
                    .put("androidSdk", Build.VERSION.SDK_INT)
                    .put("bridgePort", activePort));
            }

            @Override public HttpResponse battery() throws JSONException {
                Map<String, Object> facts = SystemFacts.read(appContext);
                JSONObject out = new JSONObject().put("ok", true);
                boolean hasAny = false;
                Object percent = facts.get("batteryPercent");
                if (percent instanceof Number number) {
                    out.put("batteryPercent", number.intValue());
                    hasAny = true;
                }
                Object charging = facts.get("charging");
                if (charging instanceof Boolean bool) {
                    out.put("charging", bool);
                    hasAny = true;
                }
                Object plugged = facts.get("plugged");
                if (plugged instanceof Boolean bool) {
                    out.put("plugged", bool);
                    hasAny = true;
                }
                Object powerSave = facts.get("powerSave");
                if (powerSave instanceof Boolean bool) {
                    out.put("powerSave", bool);
                }
                if (!hasAny) {
                    try {
                        BatteryManager manager = appContext.getSystemService(BatteryManager.class);
                        if (manager != null) {
                            int capacity = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                            if (capacity >= 0 && capacity <= 100) {
                                out.put("batteryPercent", capacity);
                                hasAny = true;
                            }
                            out.put("charging", manager.isCharging());
                        }
                    } catch (RuntimeException unavailable) {
                    }
                }
                out.put("available", hasAny);
                return HttpResponse.ok(out);
            }

            @Override public HttpResponse notify(String title, String body, String tag) throws JSONException {
                if (!hasNotificationPermission(appContext)) {
                    return HttpResponse.error(
                        403,
                        "Forbidden",
                        "PERMISSION_DENIED",
                        "Notification permission is not granted"
                    );
                }
                NotificationManager manager = appContext.getSystemService(NotificationManager.class);
                if (manager == null) {
                    return HttpResponse.error(503, "Service Unavailable", "UNAVAILABLE", "NotificationManager unavailable");
                }
                NotificationChannel channel = new NotificationChannel(
                    NOTIFY_CHANNEL_ID,
                    "Linux Terminal",
                    NotificationManager.IMPORTANCE_DEFAULT
                );
                channel.setDescription("Notifications posted from the local Linux Terminal CLI bridge");
                manager.createNotificationChannel(channel);
                int id = notificationIds.incrementAndGet();
                Notification notification = new Notification.Builder(appContext, NOTIFY_CHANNEL_ID)
                    .setSmallIcon(R.drawable.notification_icon)
                    .setContentTitle(title)
                    .setContentText(body)
                    .setStyle(new Notification.BigTextStyle().bigText(body))
                    .setAutoCancel(true)
                    .setLocalOnly(true)
                    .setVisibility(Notification.VISIBILITY_PRIVATE)
                    .build();
                if (tag != null) {
                    manager.notify(tag, id, notification);
                } else {
                    manager.notify(id, notification);
                }
                JSONObject out = new JSONObject()
                    .put("ok", true)
                    .put("posted", true)
                    .put("id", id)
                    .put("channel", NOTIFY_CHANNEL_ID);
                if (tag != null) {
                    out.put("tag", tag);
                }
                return HttpResponse.ok(out);
            }

            @Override public HttpResponse share(String text, String title) throws JSONException {
                if (isDeviceLockedOrUserLocked(appContext)) {
                    return HttpResponse.error(403, "Forbidden", "DEVICE_LOCKED", "Unlock the phone before sharing");
                }
                JSONObject request = new JSONObject()
                    .put("text", text)
                    .put("title", title == null ? "" : title);
                String raw = AlphaCorePluginDispatch.invokeSyncJson(
                    appContext,
                    AlphaSuitePolicy.defaults(),
                    "AlphaDevice",
                    "shareText",
                    request.toString()
                );
                JSONObject reply = new JSONObject(raw);
                if (reply.optBoolean("ok", false)) {
                    JSONObject data = reply.optJSONObject("result");
                    return HttpResponse.ok(new JSONObject()
                        .put("ok", true)
                        .put("status", data == null ? "opened" : data.optString("status", "opened")));
                }
                String code = reply.optString("error", "UNAVAILABLE");
                String message = reply.optString("message", "Android sharing is unavailable");
                int status = "INVALID".equals(code) ? 400 : 503;
                String reason = status == 400 ? "Bad Request" : "Service Unavailable";
                return HttpResponse.error(status, reason, code, message);
            }

            @Override public HttpResponse screen() throws JSONException {
                if (isDeviceLockedOrUserLocked(appContext)) {
                    return HttpResponse.error(403, "Forbidden", "DEVICE_LOCKED", "Screen summary unavailable while device is locked");
                }
                AlphaAccessibilityService accessibility = AlphaAccessibilityService.live();
                String activeContextRaw = AlphaContextRegistryService.currentActiveContextJson();
                if (accessibility == null && (activeContextRaw == null || activeContextRaw.isBlank())) {
                    return HttpResponse.error(
                        403,
                        "Forbidden",
                        "PERMISSION_DENIED",
                        "Screen observation is unavailable without accessibility or active app context"
                    );
                }
                JSONObject out = new JSONObject()
                    .put("ok", true)
                    .put("available", true)
                    .put("accessibilityConnected", accessibility != null)
                    .put("protectedScreen", false);
                boolean blockedForeground = false;
                if (accessibility != null) {
                    String fgPkg = accessibility.currentForegroundPackage();
                    String fgAct = accessibility.currentForegroundActivity();
                    blockedForeground = AlphaControlPolicy.isBlockedTarget(fgPkg, fgAct);
                    out.put("protectedScreen", blockedForeground);
                    out.put("foregroundPackage", blockedForeground ? JSONObject.NULL : (fgPkg == null ? "" : fgPkg));
                    out.put("foregroundActivity", blockedForeground ? JSONObject.NULL : (fgAct == null ? "" : fgAct));
                }
                if (activeContextRaw != null && !activeContextRaw.isBlank()) {
                    JSONObject ctx = new JSONObject(activeContextRaw);
                    String ctxPkg = ctx.optString("packageName", "");
                    String ctxView = ctx.optString("view", "");
                    String ctxRoute = ctx.optString("route", "");
                    boolean blockedContext = AlphaControlPolicy.isBlockedTarget(ctxPkg, ctxView)
                        || AlphaControlPolicy.isBlockedTarget(ctxPkg, ctxRoute);
                    if (blockedForeground || blockedContext) {
                        out.put("protectedScreen", true);
                    } else {
                        boolean sensitive = ctx.optBoolean("sensitive", false);
                        JSONObject summary = new JSONObject()
                            .put("packageName", ctxPkg)
                            .put("view", ctxView)
                            .put("sensitive", sensitive)
                            .put("updatedAt", ctx.optLong("updatedAt", 0L));
                        if (!sensitive) {
                            summary.put("route", ctxRoute);
                            if (ctx.has("snapshot")) {
                                summary.put("snapshot", ctx.get("snapshot"));
                            }
                        }
                        out.put("activeContext", summary);
                    }
                }
                return HttpResponse.ok(out);
            }
        };
    }

    private static boolean hasNotificationPermission(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null || !manager.areNotificationsEnabled()) {
            return false;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    private static boolean isDeviceLockedOrUserLocked(Context context) {
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        if (keyguard != null && keyguard.isDeviceLocked()) {
            return true;
        }
        UserManager users = context.getSystemService(UserManager.class);
        return users != null && !users.isUserUnlocked();
    }
}

package ai.alphacompute.alphaphone.contacts;

import android.Manifest;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.provider.ContactsContract;
import java.io.ByteArrayOutputStream;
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
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Loopback-only read-only HTTP/JSON bridge inside Alpha Headless Core exposing Android
 * {@link ContactsContract} search to the resident Node 26 agent process.
 *
 * <p>Binds strictly to {@code 127.0.0.1} on an ephemeral port, authenticates every request with
 * a per-launch 256-bit random Bearer token verified in constant time, rejects {@code Origin}
 * headers and non-loopback {@code Host} headers, allows only {@code GET}, and fails closed when
 * {@code READ_CONTACTS} is not granted.
 */
public final class AlphaContactsBridge {
    /** Environment variable holding {@code http://127.0.0.1:<port>} for the resident Node agent. */
    public static final String ENV_BRIDGE_URL = "ALPHA_CONTACTS_BRIDGE_URL";
    /** Environment variable holding the per-launch 256-bit hex Bearer token for the resident Node agent. */
    public static final String ENV_BRIDGE_TOKEN = "ALPHA_CONTACTS_BRIDGE_TOKEN";

    static final int MAX_HEADER_BYTES = 8_192;
    static final int MAX_HEADERS = 32;
    static final int MAX_QUERY_CHARS = 256;
    static final int MAX_SEARCH_LIMIT = 50;
    static final int DEFAULT_SEARCH_LIMIT = 25;
    static final int MAX_SCANNED_CONTACTS = 2_000;
    private static final int SOCKET_TIMEOUT_MS = 15_000;
    private static final int TOKEN_BYTE_LENGTH = 32;
    private static final Pattern WORD_TOKEN_PATTERN = Pattern.compile("[\\p{L}\\p{N}]+");
    private static final Pattern LETTER_OR_AT = Pattern.compile("[\\p{L}@]");

    /** Immutable snapshot of a started Contacts loopback bridge session. */
    public record Session(int port, String baseUrl, String bearerToken) {}

    /** Checked bridge error carrying HTTP status and stable machine code. */
    public static final class BridgeException extends Exception {
        public final int statusCode;
        public final String reasonPhrase;
        public final String code;

        public BridgeException(int statusCode, String reasonPhrase, String code, String message) {
            super(message);
            this.statusCode = statusCode;
            this.reasonPhrase = reasonPhrase;
            this.code = code;
        }
    }

    /** Read-only backend queried by {@link AlphaContactsBridge}. */
    public interface ContactsBackend {
        JSONObject status() throws JSONException;
        JSONObject search(String query, int limit) throws BridgeException, JSONException;
    }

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
    private static volatile AlphaContactsBridge sharedInstance;

    private final ContactsBackend backend;
    private final SecureRandom secureRandom = new SecureRandom();
    private final BooleanSupplier current;
    private final Object lifecycleLock = new Object();
    private volatile boolean active;
    private volatile int listeningPort;
    private volatile String activeToken;
    private ServerSocket listenerSocket;
    private ThreadPoolExecutor pool;

    /** One listener and bearer per resident launch, including recovery of the same owner. */
    public static boolean injectEnvironment(Context context, Map<String, String> env, BooleanSupplier current) {
        env.remove(ENV_BRIDGE_URL);
        env.remove(ENV_BRIDGE_TOKEN);
        synchronized (SINGLETON_LOCK) {
            if (!current.getAsBoolean()) return false;
            stopIfRunning();
            try {
                sharedInstance = new AlphaContactsBridge(new AndroidContactsBackend(context.getApplicationContext()), current);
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
        AlphaContactsBridge observed = sharedInstance;
        if (observed == null || observed.current.getAsBoolean()) return;
        synchronized (SINGLETON_LOCK) {
            if (observed == sharedInstance) stopIfRunning();
        }
    }

    /** Stops and clears the shared Contacts bridge singleton so subsequent restarts mint a fresh token. */
    public static void stopIfRunning() {
        AlphaContactsBridge current;
        synchronized (SINGLETON_LOCK) {
            current = sharedInstance;
            sharedInstance = null;
        }
        if (current != null) {
            current.stop();
        }
    }

    /** Creates an isolated bridge over {@code backend} (default stopped). */
    public AlphaContactsBridge(ContactsBackend backend) {
        this(backend, () -> true);
    }

    AlphaContactsBridge(ContactsBackend backend, BooleanSupplier current) {
        this.backend = Objects.requireNonNull(backend, "backend");
        this.current = Objects.requireNonNull(current, "current");
    }

    /** Starts listening on {@code 127.0.0.1} (ephemeral port) and returns an atomic {@link Session}. */
    public Session startSession() throws IOException {
        synchronized (lifecycleLock) {
            if (active && listenerSocket != null && !listenerSocket.isClosed()) {
                return new Session(listeningPort, "http://127.0.0.1:" + listeningPort, activeToken);
            }
            InetAddress loopback = InetAddress.getByAddress(new byte[] { 127, 0, 0, 1 });
            ServerSocket server = new ServerSocket(0, 16, loopback);
            String token = mintHexToken();
            ThreadPoolExecutor workers = new ThreadPoolExecutor(
                1,
                4,
                30L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(16),
                r -> {
                    Thread t = new Thread(r, "AlphaContactsBridgeWorker");
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.AbortPolicy()
            );
            workers.allowCoreThreadTimeOut(true);
            int bound = server.getLocalPort();
            listenerSocket = server;
            pool = workers;
            listeningPort = bound;
            activeToken = token;
            active = true;
            Thread acceptor = new Thread(() -> runAcceptLoop(server, workers, bound), "AlphaContactsBridgeAccept");
            acceptor.setDaemon(true);
            acceptor.start();
            return new Session(bound, "http://127.0.0.1:" + bound, token);
        }
    }

    /** Stops the loopback listener and revokes the active Bearer token. */
    public void stop() {
        ServerSocket toClose;
        ThreadPoolExecutor workersToStop;
        synchronized (lifecycleLock) {
            active = false;
            listeningPort = 0;
            activeToken = null;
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
    }

    public boolean isRunning() {
        return active;
    }

    public int port() {
        return listeningPort;
    }

    public String baseUrl() {
        int p = listeningPort;
        return active && p > 0 ? "http://127.0.0.1:" + p : null;
    }

    public String bearerToken() {
        return activeToken;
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

    private void runAcceptLoop(ServerSocket server, ThreadPoolExecutor workers, int boundPort) {
        while (active && !server.isClosed()) {
            try {
                Socket peer = server.accept();
                if (peer.getInetAddress() == null || !peer.getInetAddress().isLoopbackAddress()) {
                    closeSocketQuietly(peer);
                    continue;
                }
                try {
                    workers.execute(() -> handleConnection(peer, boundPort));
                } catch (RejectedExecutionException saturated) {
                    closeSocketQuietly(peer);
                }
            } catch (IOException closed) {
                if (!active || server.isClosed()) break;
            }
        }
    }

    private void handleConnection(Socket peer, int boundPort) {
        try (Socket socket = peer) {
            socket.setSoTimeout(SOCKET_TIMEOUT_MS);
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            Reply reply = processHttpRequest(in, boundPort);
            sendHttpReply(out, reply);
            try {
                socket.shutdownOutput();
            } catch (IOException ignored) {
            }
        } catch (IOException ignored) {
        }
    }

    private Reply processHttpRequest(InputStream in, int boundPort) throws IOException {
        int[] headerBudget = new int[] { MAX_HEADER_BYTES };
        String startLine = readCrLfLine(in, headerBudget);
        if (startLine == null) {
            return Reply.fail(431, "Request Header Fields Too Large", "HEADERS_TOO_LARGE", "HTTP headers exceed 8 KiB");
        }
        if (startLine.isEmpty()) {
            return Reply.fail(400, "Bad Request", "BAD_REQUEST", "Empty HTTP request");
        }
        String[] parts = startLine.split(" ");
        if (parts.length != 3) {
            return Reply.fail(400, "Bad Request", "BAD_REQUEST", "Malformed request line");
        }
        String method = parts[0];
        String target = parts[1];
        String proto = parts[2];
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
            String line = readCrLfLine(in, headerBudget);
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
        if (!isLoopbackHost(headers.get("host"), boundPort)) {
            return Reply.fail(403, "Forbidden", "INVALID_HOST", "Host must match 127.0.0.1 or localhost on the bound port");
        }
        if (!verifyBearerAuth(headers.get("authorization"))) {
            return Reply.fail(401, "Unauthorized", "UNAUTHORIZED", "Valid Bearer token required");
        }
        if (!"GET".equals(method)) {
            return Reply.fail(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Only GET is supported");
        }

        String cl = headers.get("content-length");
        if (cl != null && !"0".equals(cl)) {
            return Reply.fail(400, "Bad Request", "BAD_REQUEST", "GET must not include a request body");
        }

        int qMark = target.indexOf('?');
        String rawPath = qMark >= 0 ? target.substring(0, qMark) : target;
        String rawQuery = qMark >= 0 ? target.substring(qMark + 1) : "";
        if (rawPath.contains("..")) {
            return Reply.fail(400, "Bad Request", "BAD_REQUEST", "Invalid request path");
        }
        Map<String, String> query = parseQueryParams(rawQuery);
        if (!active || !current.getAsBoolean()) return retired();
        Reply result = dispatch(rawPath, query);
        return active && current.getAsBoolean() ? result : retired();
    }

    private static Reply retired() {
        return Reply.fail(401, "Unauthorized", "SESSION_RETIRED", "Contacts session retired");
    }

    private Reply dispatch(String path, Map<String, String> query) {
        try {
            if ("/status".equals(path)) {
                return Reply.ok(backend.status());
            }
            if ("/search".equals(path)) {
                String q = query.getOrDefault("q", "").trim();
                if (q.isEmpty()) {
                    return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "Search query q is required");
                }
                if (q.length() > MAX_QUERY_CHARS || containsControlChar(q)) {
                    return Reply.fail(400, "Bad Request", "INVALID_ARGUMENT", "Search query q must be 1..256 printable chars");
                }
                int limit = parseIntQuery(query.get("limit"), DEFAULT_SEARCH_LIMIT, 1, MAX_SEARCH_LIMIT);
                return Reply.ok(backend.search(q, limit));
            }
            return Reply.fail(404, "Not Found", "NOT_FOUND", "Unknown endpoint: " + path);
        } catch (BridgeException bridgeError) {
            return Reply.fail(bridgeError.statusCode, bridgeError.reasonPhrase, bridgeError.code, bridgeError.getMessage());
        } catch (JSONException malformed) {
            return Reply.fail(500, "Internal Server Error", "INTERNAL_ERROR", "Contacts serialization failed");
        } catch (RuntimeException failed) {
            return Reply.fail(500, "Internal Server Error", "INTERNAL_ERROR", "Contacts bridge error");
        }
    }

    private boolean verifyBearerAuth(String headerValue) {
        String expected = activeToken;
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

    private static String readCrLfLine(InputStream in, int[] budget) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(128);
        int prev = -1;
        while (true) {
            int next = in.read();
            if (next < 0) break;
            budget[0] -= 1;
            if (budget[0] < 0) return null;
            if (next == '\n') {
                byte[] raw = buf.toByteArray();
                int len = (prev == '\r' && raw.length > 0) ? raw.length - 1 : raw.length;
                return new String(raw, 0, len, StandardCharsets.UTF_8);
            }
            buf.write(next);
            prev = next;
        }
        byte[] raw = buf.toByteArray();
        return raw.length == 0 ? "" : new String(raw, StandardCharsets.UTF_8);
    }

    private static Map<String, String> parseQueryParams(String rawQuery) {
        Map<String, String> out = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isEmpty()) return out;
        String[] pairs = rawQuery.split("&");
        for (String pair : pairs) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            String rawKey = eq >= 0 ? pair.substring(0, eq) : pair;
            String rawVal = eq >= 0 ? pair.substring(eq + 1) : "";
            String key = decodeUrlComponent(rawKey);
            String val = decodeUrlComponent(rawVal);
            if (!key.isEmpty() && !out.containsKey(key)) {
                out.put(key, val);
            }
        }
        return out;
    }

    private static String decodeUrlComponent(String raw) {
        try {
            return URLDecoder.decode(raw, StandardCharsets.UTF_8.name());
        } catch (Exception fallback) {
            return raw;
        }
    }

    private static int parseIntQuery(String raw, int fallback, int min, int max) {
        if (raw == null || raw.isEmpty()) return fallback;
        try {
            int parsed = Integer.parseInt(raw.trim());
            if (parsed < min) return min;
            if (parsed > max) return max;
            return parsed;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static void sendHttpReply(OutputStream out, Reply reply) throws IOException {
        byte[] jsonBytes = reply.body.toString().getBytes(StandardCharsets.UTF_8);
        String header =
            "HTTP/1.1 " + reply.status + " " + reply.reason + "\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: " + jsonBytes.length + "\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.US_ASCII));
        out.write(jsonBytes);
        out.flush();
    }

    private static void closeSocketQuietly(Socket socket) {
        if (socket == null) return;
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    /** Real Android {@link ContactsContract} read-only backend gated on {@code READ_CONTACTS}. */
    static final class AndroidContactsBackend implements ContactsBackend {
        private record PhoneItem(String number, String label) {}
        private record EmailItem(String address, String label) {}
        private record OrgItem(String company, String jobTitle) {}
        private record ContactItem(
            String id,
            String displayName,
            List<PhoneItem> phones,
            List<EmailItem> emails,
            String company,
            String jobTitle,
            boolean isFavorite,
            int matchRank
        ) {}

        private final Context appContext;

        AndroidContactsBackend(Context appContext) {
            this.appContext = appContext.getApplicationContext();
        }

        private boolean hasReadContactsPermission() {
            return appContext.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;
        }

        @Override
        public JSONObject status() throws JSONException {
            boolean granted = hasReadContactsPermission();
            return new JSONObject()
                .put("ok", true)
                .put("available", true)
                .put("permissionGranted", granted);
        }

        @Override
        public JSONObject search(String query, int limit) throws BridgeException, JSONException {
            if (!hasReadContactsPermission()) {
                throw new BridgeException(
                    403,
                    "Forbidden",
                    "PERMISSION_DENIED",
                    "READ_CONTACTS permission is not granted."
                );
            }
            ContentResolver resolver = appContext.getContentResolver();
            Map<String, List<PhoneItem>> phonesByContact = readPhones(resolver);
            Map<String, List<EmailItem>> emailsByContact = readEmails(resolver);
            Map<String, OrgItem> orgByContact = readOrganizations(resolver);

            String normalizedQuery = normalizeText(query);
            List<String> queryTokens = wordTokens(normalizedQuery);
            String queryDigits = LETTER_OR_AT.matcher(query).find() ? "" : canonicalDigits(query);

            List<ContactItem> matched = new ArrayList<>();
            int scanned = 0;
            String[] projection = new String[] {
                ContactsContract.Contacts._ID,
                ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
                ContactsContract.Contacts.STARRED,
            };
            try (Cursor cursor = resolver.query(
                ContactsContract.Contacts.CONTENT_URI,
                projection,
                null,
                null,
                ContactsContract.Contacts.DISPLAY_NAME_PRIMARY + " COLLATE NOCASE ASC"
            )) {
                if (cursor != null) {
                    int idCol = cursor.getColumnIndex(ContactsContract.Contacts._ID);
                    int nameCol = cursor.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY);
                    int starredCol = cursor.getColumnIndex(ContactsContract.Contacts.STARRED);
                    while (cursor.moveToNext() && scanned < MAX_SCANNED_CONTACTS) {
                        scanned += 1;
                        String id = idCol >= 0 ? safeTrim(cursor.getString(idCol)) : "";
                        if (id.isEmpty()) continue;
                        List<PhoneItem> phones = phonesByContact.getOrDefault(id, List.of());
                        List<EmailItem> emails = emailsByContact.getOrDefault(id, List.of());
                        OrgItem org = orgByContact.get(id);
                        String rawName = nameCol >= 0 ? safeTrim(cursor.getString(nameCol)) : "";
                        String displayName = !rawName.isEmpty()
                            ? rawName
                            : (!phones.isEmpty() ? phones.get(0).number() : (!emails.isEmpty() ? emails.get(0).address() : ""));
                        if (displayName.isEmpty()) continue;
                        String company = org == null ? "" : org.company();
                        String jobTitle = org == null ? "" : org.jobTitle();
                        boolean isFavorite = starredCol >= 0 && cursor.getInt(starredCol) == 1;

                        int rank = scoreMatch(
                            id,
                            displayName,
                            phones,
                            emails,
                            company,
                            jobTitle,
                            query.trim(),
                            normalizedQuery,
                            queryTokens,
                            queryDigits
                        );
                        if (rank > 0) {
                            matched.add(new ContactItem(
                                "sys-" + id,
                                displayName,
                                phones,
                                emails,
                                company,
                                jobTitle,
                                isFavorite,
                                rank
                            ));
                        }
                    }
                }
            } catch (SecurityException denied) {
                throw new BridgeException(
                    403,
                    "Forbidden",
                    "PERMISSION_DENIED",
                    "READ_CONTACTS permission is not granted."
                );
            }

            matched.sort(
                Comparator.comparingInt(ContactItem::matchRank)
                    .thenComparing(c -> c.displayName().toLowerCase(Locale.ROOT))
            );
            int capped = Math.min(limit, matched.size());
            JSONArray outArray = new JSONArray();
            for (int i = 0; i < capped; i++) {
                ContactItem item = matched.get(i);
                JSONArray phoneArray = new JSONArray();
                for (PhoneItem p : item.phones()) {
                    phoneArray.put(new JSONObject().put("number", p.number()).put("label", p.label()));
                }
                JSONArray emailArray = new JSONArray();
                for (EmailItem e : item.emails()) {
                    emailArray.put(new JSONObject().put("address", e.address()).put("label", e.label()));
                }
                outArray.put(
                    new JSONObject()
                        .put("id", item.id())
                        .put("displayName", item.displayName())
                        .put("phones", phoneArray)
                        .put("emails", emailArray)
                        .put("company", item.company())
                        .put("jobTitle", item.jobTitle())
                        .put("isFavorite", item.isFavorite())
                );
            }

            return new JSONObject()
                .put("ok", true)
                .put("query", query)
                .put("totalScanned", scanned)
                .put("contacts", outArray);
        }

        private static int scoreMatch(
            String rawId,
            String displayName,
            List<PhoneItem> phones,
            List<EmailItem> emails,
            String company,
            String jobTitle,
            String trimmedQuery,
            String normalizedQuery,
            List<String> queryTokens,
            String queryDigits
        ) {
            String normName = normalizeText(displayName);
            if (rawId.equals(trimmedQuery) || ("sys-" + rawId).equals(trimmedQuery) || normName.equals(normalizedQuery)) {
                return 1;
            }
            for (EmailItem email : emails) {
                if (email.address().toLowerCase(Locale.ROOT).equals(normalizedQuery)) {
                    return 1;
                }
            }
            if (queryDigits.length() >= 4) {
                for (PhoneItem phone : phones) {
                    if (canonicalDigits(phone.number()).equals(queryDigits)) {
                        return 1;
                    }
                }
            }
            if (!queryTokens.isEmpty()) {
                List<String> nameTokens = wordTokens(normName);
                boolean allWordsMatch = true;
                for (String qt : queryTokens) {
                    if (!nameTokens.contains(qt)) {
                        allWordsMatch = false;
                        break;
                    }
                }
                if (allWordsMatch) {
                    return 2;
                }
            }
            String normCompany = normalizeText(company);
            String normTitle = normalizeText(jobTitle);
            if (normName.contains(normalizedQuery) || normCompany.contains(normalizedQuery) || normTitle.contains(normalizedQuery)) {
                return 3;
            }
            for (EmailItem email : emails) {
                if (email.address().toLowerCase(Locale.ROOT).contains(normalizedQuery)) {
                    return 3;
                }
            }
            if (!queryDigits.isEmpty()) {
                for (PhoneItem phone : phones) {
                    if (canonicalDigits(phone.number()).contains(queryDigits)) {
                        return 3;
                    }
                }
            }
            if (queryTokens.size() > 1) {
                StringBuilder combined = new StringBuilder(normName).append(' ').append(normCompany).append(' ').append(normTitle);
                for (EmailItem email : emails) {
                    combined.append(' ').append(email.address().toLowerCase(Locale.ROOT));
                }
                String hay = combined.toString();
                boolean allPresent = true;
                for (String qt : queryTokens) {
                    if (!hay.contains(qt)) {
                        allPresent = false;
                        break;
                    }
                }
                if (allPresent) {
                    return 3;
                }
            }
            return 0;
        }

        private static Map<String, List<PhoneItem>> readPhones(ContentResolver resolver) {
            Map<String, List<PhoneItem>> out = new HashMap<>();
            Map<String, Set<String>> seenPerContact = new HashMap<>();
            String[] projection = new String[] {
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.TYPE,
                ContactsContract.CommonDataKinds.Phone.LABEL,
            };
            try (Cursor cursor = resolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, projection, null, null, null)) {
                if (cursor == null) return out;
                int idCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID);
                int numCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER);
                int typeCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.TYPE);
                int labelCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.LABEL);
                while (cursor.moveToNext()) {
                    String contactId = idCol >= 0 ? safeTrim(cursor.getString(idCol)) : "";
                    String number = numCol >= 0 ? safeTrim(cursor.getString(numCol)) : "";
                    if (contactId.isEmpty() || number.isEmpty()) continue;
                    String canonical = canonicalDigits(number);
                    String dedupKey = canonical.isEmpty() ? number.toLowerCase(Locale.ROOT) : canonical;
                    Set<String> seen = seenPerContact.computeIfAbsent(contactId, ignored -> new LinkedHashSet<>());
                    if (!seen.add(dedupKey)) continue;
                    int type = typeCol >= 0 ? cursor.getInt(typeCol) : ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE;
                    String customLabel = labelCol >= 0 ? safeTrim(cursor.getString(labelCol)) : "";
                    out.computeIfAbsent(contactId, ignored -> new ArrayList<>())
                        .add(new PhoneItem(number, mapPhoneLabel(type, customLabel)));
                }
            } catch (RuntimeException ignored) {
            }
            return out;
        }

        private static Map<String, List<EmailItem>> readEmails(ContentResolver resolver) {
            Map<String, List<EmailItem>> out = new HashMap<>();
            Map<String, Set<String>> seenPerContact = new HashMap<>();
            String[] projection = new String[] {
                ContactsContract.CommonDataKinds.Email.CONTACT_ID,
                ContactsContract.CommonDataKinds.Email.ADDRESS,
                ContactsContract.CommonDataKinds.Email.TYPE,
                ContactsContract.CommonDataKinds.Email.LABEL,
            };
            try (Cursor cursor = resolver.query(ContactsContract.CommonDataKinds.Email.CONTENT_URI, projection, null, null, null)) {
                if (cursor == null) return out;
                int idCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Email.CONTACT_ID);
                int addrCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Email.ADDRESS);
                int typeCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Email.TYPE);
                int labelCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Email.LABEL);
                while (cursor.moveToNext()) {
                    String contactId = idCol >= 0 ? safeTrim(cursor.getString(idCol)) : "";
                    String address = addrCol >= 0 ? safeTrim(cursor.getString(addrCol)) : "";
                    if (contactId.isEmpty() || address.isEmpty()) continue;
                    Set<String> seen = seenPerContact.computeIfAbsent(contactId, ignored -> new LinkedHashSet<>());
                    if (!seen.add(address.toLowerCase(Locale.ROOT))) continue;
                    int type = typeCol >= 0 ? cursor.getInt(typeCol) : ContactsContract.CommonDataKinds.Email.TYPE_HOME;
                    String customLabel = labelCol >= 0 ? safeTrim(cursor.getString(labelCol)) : "";
                    out.computeIfAbsent(contactId, ignored -> new ArrayList<>())
                        .add(new EmailItem(address, mapEmailLabel(type, customLabel)));
                }
            } catch (RuntimeException ignored) {
            }
            return out;
        }

        private static Map<String, OrgItem> readOrganizations(ContentResolver resolver) {
            Map<String, OrgItem> out = new HashMap<>();
            String[] projection = new String[] {
                ContactsContract.Data.CONTACT_ID,
                ContactsContract.CommonDataKinds.Organization.COMPANY,
                ContactsContract.CommonDataKinds.Organization.TITLE,
            };
            try (Cursor cursor = resolver.query(
                ContactsContract.Data.CONTENT_URI,
                projection,
                ContactsContract.Data.MIMETYPE + "=?",
                new String[] { ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE },
                null
            )) {
                if (cursor == null) return out;
                int idCol = cursor.getColumnIndex(ContactsContract.Data.CONTACT_ID);
                int companyCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Organization.COMPANY);
                int titleCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Organization.TITLE);
                while (cursor.moveToNext()) {
                    String contactId = idCol >= 0 ? safeTrim(cursor.getString(idCol)) : "";
                    if (contactId.isEmpty() || out.containsKey(contactId)) continue;
                    String company = companyCol >= 0 ? safeTrim(cursor.getString(companyCol)) : "";
                    String title = titleCol >= 0 ? safeTrim(cursor.getString(titleCol)) : "";
                    if (!company.isEmpty() || !title.isEmpty()) {
                        out.put(contactId, new OrgItem(company, title));
                    }
                }
            } catch (RuntimeException ignored) {
            }
            return out;
        }

        private static String mapPhoneLabel(int type, String customLabel) {
            if (!customLabel.isEmpty()) return customLabel;
            return switch (type) {
                case ContactsContract.CommonDataKinds.Phone.TYPE_HOME -> "Home";
                case ContactsContract.CommonDataKinds.Phone.TYPE_WORK -> "Work";
                case ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE -> "Mobile";
                default -> "Other";
            };
        }

        private static String mapEmailLabel(int type, String customLabel) {
            if (!customLabel.isEmpty()) return customLabel;
            return switch (type) {
                case ContactsContract.CommonDataKinds.Email.TYPE_HOME -> "Personal";
                case ContactsContract.CommonDataKinds.Email.TYPE_WORK -> "Work";
                default -> "Other";
            };
        }

        private static String safeTrim(String raw) {
            return raw == null ? "" : raw.trim();
        }

        private static String normalizeText(String raw) {
            if (raw == null) return "";
            return Normalizer.normalize(raw, Normalizer.Form.NFKC).trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        }

        private static List<String> wordTokens(String normalized) {
            List<String> tokens = new ArrayList<>();
            Matcher matcher = WORD_TOKEN_PATTERN.matcher(normalized);
            while (matcher.find()) {
                tokens.add(matcher.group());
            }
            return tokens;
        }

        private static String canonicalDigits(String raw) {
            if (raw == null) return "";
            StringBuilder digits = new StringBuilder(raw.length());
            for (int i = 0; i < raw.length(); i++) {
                char ch = raw.charAt(i);
                if (ch >= '0' && ch <= '9') digits.append(ch);
            }
            String out = digits.toString();
            if (out.length() == 11 && out.startsWith("1")) {
                return out.substring(1);
            }
            return out;
        }
    }
}

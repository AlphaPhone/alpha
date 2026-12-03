package ai.alphacompute.notifications;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Local agent bridge client for {@code POST /api/alpha/notifications/summarize} with fail-closed
 * privacy enforcement, loopback-only transport, strict latency timeout, and deterministic offline fallback.
 */
public final class NotificationSummaryClient {
    /** Resident agent HTTP route for notification summarization and bundle classification. */
    public static final String SUMMARIZE_PATH = "/api/alpha/notifications/summarize";

    /** Resident agent HTTP route for reading and updating notification policy. */
    public static final String POLICY_PATH = "/api/alpha/notifications/policy";

    /** Resident agent HTTP route for checking router and digest status. */
    public static final String STATUS_PATH = "/api/alpha/notifications/status";

    /** Default per-request latency budget in milliseconds. */
    public static final long DEFAULT_TIMEOUT_MS = 1_200L;

    /** Maximum response payload accepted from the local agent. */
    private static final int MAX_RESPONSE_BYTES = 32_768;

    /** Pluggable HTTP/IPC transport to Alpha's resident agent. */
    public interface AgentTransport {
        /** Sends an HTTP/IPC request to the resident agent asynchronously. */
        CompletableFuture<TransportResponse> send(String method, String path, byte[] body, long timeoutMs);
    }

    /** Raw status and UTF-8 body returned by {@link AgentTransport}. */
    public static final class TransportResponse {
        public final int statusCode;
        public final byte[] body;

        public TransportResponse(int statusCode, byte[] body) {
            this.statusCode = statusCode;
            this.body = body == null ? new byte[0] : body;
        }
    }

    /** Outcome of a notification summarization request. */
    public static final class SummaryResult {
        public final boolean redacted;
        public final NotificationPrivacyFilter.Sensitivity sensitivity;
        public final NotificationThreadGrouper.BundleType bundleType;
        public final String summary;
        public final String source;
        public final boolean fellBack;

        public SummaryResult(
                boolean redacted,
                NotificationPrivacyFilter.Sensitivity sensitivity,
                NotificationThreadGrouper.BundleType bundleType,
                String summary,
                String source,
                boolean fellBack) {
            this.redacted = redacted;
            this.sensitivity = sensitivity;
            this.bundleType = bundleType;
            this.summary = summary;
            this.source = source;
            this.fellBack = fellBack;
        }

        /** Builds a fail-closed redacted decision. */
        public static SummaryResult redacted(NotificationPrivacyFilter.Sensitivity sensitivity) {
            return new SummaryResult(
                    true,
                    sensitivity,
                    NotificationThreadGrouper.BundleType.OTHER,
                    "",
                    "redacted",
                    false);
        }

        /** Serializes this result into the compact JSON payload returned over Binder IPC. */
        public JSONObject toJson() throws JSONException {
            return new JSONObject()
                    .put("redacted", redacted)
                    .put("sensitivity", sensitivity.name().toLowerCase(java.util.Locale.ROOT))
                    .put("bundleType", bundleType.adjustmentType())
                    .put("bundle", bundleType.wireName())
                    .put("summary", summary)
                    .put("source", source)
                    .put("fellBack", fellBack);
        }
    }

    private final AgentTransport transport;
    private final long timeoutMs;

    public NotificationSummaryClient(AgentTransport transport) {
        this(transport, DEFAULT_TIMEOUT_MS);
    }

    public NotificationSummaryClient(AgentTransport transport, long timeoutMs) {
        this.transport = transport;
        this.timeoutMs = Math.max(50L, timeoutMs);
    }

    /** Creates a loopback-only HTTP client targeting the local resident agent base URL. */
    public static NotificationSummaryClient forLoopbackUrl(String baseUrl, long timeoutMs) {
        if (!isLoopbackUrl(baseUrl)) {
            throw new IllegalArgumentException("Notification summary client permits loopback URLs only");
        }
        final String normalized = baseUrl.replaceAll("/+$", "");
        return new NotificationSummaryClient(new LoopbackHttpTransport(normalized), timeoutMs);
    }

    /** Verifies that {@code rawUrl} strictly resolves to a local loopback interface. */
    public static boolean isLoopbackUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) {
            return false;
        }
        try {
            final URI uri = URI.create(rawUrl.trim());
            final String scheme = uri.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                return false;
            }
            final String host = uri.getHost();
            return "127.0.0.1".equals(host)
                    || "localhost".equalsIgnoreCase(host)
                    || "::1".equals(host)
                    || "[::1]".equals(host);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    /**
     * Screens {@code input} fail-closed and summarizes {@code batch} via the resident agent,
     * falling back deterministically on timeout, transport error, or rate limit.
     */
    public SummaryResult summarize(
            NotificationPrivacyFilter.NotificationInput input,
            NotificationThreadGrouper.ThreadBatch batch,
            Set<String> optedOutPackages) {
        final NotificationPrivacyFilter.FilterDecision decision =
                NotificationPrivacyFilter.evaluate(input, optedOutPackages);
        if (!decision.allowed) {
            return SummaryResult.redacted(decision.sensitivity);
        }
        if (batch == null) {
            return new SummaryResult(
                    false,
                    NotificationPrivacyFilter.Sensitivity.CLEAR,
                    NotificationThreadGrouper.BundleType.OTHER,
                    "",
                    "deterministic",
                    true);
        }
        for (String line : batch.messages) {
            final NotificationPrivacyFilter.Sensitivity msgSensitivity =
                    NotificationPrivacyFilter.classifyText(line);
            if (msgSensitivity != NotificationPrivacyFilter.Sensitivity.CLEAR) {
                return SummaryResult.redacted(msgSensitivity);
            }
        }

        final String fallbackSummary = NotificationThreadGrouper.buildDeterministicSummary(batch);
        if (transport == null || !batch.warrantsSummary || batch.rateLimited) {
            return new SummaryResult(
                    false,
                    NotificationPrivacyFilter.Sensitivity.CLEAR,
                    batch.bundleType,
                    batch.warrantsSummary ? fallbackSummary : "",
                    "deterministic",
                    transport != null && batch.warrantsSummary);
        }

        try {
            final JSONObject payload = new JSONObject();
            payload.put("packageName", input.packageName);
            payload.put("threadKey", batch.threadKey);
            payload.put("title", batch.title);
            payload.put("category", input.category);
            payload.put("isConversation", batch.conversation);
            payload.put("fallbackBundle", batch.bundleType.wireName());
            payload.put("maxSummaryChars", NotificationThreadGrouper.MAX_SUMMARY_CHARS);
            final JSONArray messagesJson = new JSONArray();
            for (String msg : batch.messages) {
                messagesJson.put(msg);
            }
            payload.put("messages", messagesJson);

            final byte[] bodyBytes = payload.toString().getBytes(StandardCharsets.UTF_8);
            final TransportResponse response = transport
                    .send("POST", SUMMARIZE_PATH, bodyBytes, timeoutMs)
                    .get(timeoutMs, TimeUnit.MILLISECONDS);
            if (response == null || response.statusCode < 200 || response.statusCode >= 300) {
                return deterministicFallback(batch, fallbackSummary);
            }
            final JSONObject decoded = new JSONObject(
                    new String(response.body, StandardCharsets.UTF_8));
            if (decoded.optBoolean("redacted", false)) {
                return SummaryResult.redacted(NotificationPrivacyFilter.Sensitivity.OPTED_OUT);
            }
            final String cleanSummary = NotificationThreadGrouper.sanitizeSummary(
                    decoded.optString("summary", ""));
            if (cleanSummary.isEmpty() || NotificationPrivacyFilter.isSensitiveText(cleanSummary)) {
                return deterministicFallback(batch, fallbackSummary);
            }
            final NotificationThreadGrouper.BundleType resolvedBundle = decoded.has("bundleType")
                    ? NotificationThreadGrouper.BundleType.fromAdjustmentType(
                            decoded.optInt("bundleType", batch.bundleType.adjustmentType()))
                    : decoded.has("bundle")
                            ? NotificationThreadGrouper.BundleType.fromWireName(
                                    decoded.optString("bundle", batch.bundleType.wireName()))
                            : batch.bundleType;
            final String source = decoded.optString("source", "local");
            return new SummaryResult(
                    false,
                    NotificationPrivacyFilter.Sensitivity.CLEAR,
                    resolvedBundle,
                    cleanSummary,
                    source.isEmpty() ? "local" : source,
                    false);
        } catch (TimeoutException | InterruptedException | ExecutionException | JSONException | RuntimeException failed) {
            if (failed instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return deterministicFallback(batch, fallbackSummary);
        }
    }

    /**
     * Handles a raw Binder JSON request originating from {@code AlphaNotificationAssistantService}.
     */
    public JSONObject handleBridgeRequestJson(String requestJson, Set<String> optedOutPackages) throws JSONException {
        if (requestJson == null || requestJson.trim().isEmpty()) {
            return SummaryResult.redacted(NotificationPrivacyFilter.Sensitivity.LOCKSCREEN_PRIVATE).toJson();
        }
        final JSONObject req = new JSONObject(requestJson);
        final String packageName = req.optString("packageName", "");
        final String title = req.optString("title", "");
        final boolean isConversation = req.optBoolean("isConversation", false);
        final int fallbackType = req.optInt("fallbackBundleType", 0);
        final JSONArray rawMessages = req.optJSONArray("messages");
        final List<String> messages = new java.util.ArrayList<>();
        final StringBuilder joined = new StringBuilder();
        if (rawMessages != null) {
            for (int i = 0; i < rawMessages.length(); i++) {
                final String item = rawMessages.optString(i, "").trim();
                if (!item.isEmpty()) {
                    messages.add(item);
                    if (joined.length() > 0) {
                        joined.append(' ');
                    }
                    joined.append(item);
                }
            }
        }
        final NotificationPrivacyFilter.NotificationInput input =
                new NotificationPrivacyFilter.NotificationInput(
                        packageName,
                        title,
                        joined.toString(),
                        "",
                        isConversation ? "msg" : "",
                        NotificationPrivacyFilter.VISIBILITY_PUBLIC,
                        false,
                        true);
        final NotificationThreadGrouper.ThreadBatch batch =
                new NotificationThreadGrouper.ThreadBatch(
                        NotificationThreadGrouper.buildThreadKey(packageName, title, null),
                        packageName,
                        title,
                        NotificationThreadGrouper.BundleType.fromAdjustmentType(fallbackType),
                        isConversation,
                        messages,
                        false,
                        false,
                        !messages.isEmpty());
        return summarize(input, batch, optedOutPackages == null ? Collections.emptySet() : optedOutPackages).toJson();
    }

    private static SummaryResult deterministicFallback(
            NotificationThreadGrouper.ThreadBatch batch, String fallbackSummary) {
        return new SummaryResult(
                false,
                NotificationPrivacyFilter.Sensitivity.CLEAR,
                batch.bundleType,
                fallbackSummary,
                "deterministic",
                true);
    }

    private static final class LoopbackHttpTransport implements AgentTransport {
        private final String baseUrl;

        LoopbackHttpTransport(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        @Override
        public CompletableFuture<TransportResponse> send(
                String method, String path, byte[] body, long timeoutMs) {
            return CompletableFuture.supplyAsync(() -> {
                HttpURLConnection conn = null;
                try {
                    final URL url = URI.create(baseUrl + path).toURL();
                    conn = (HttpURLConnection) url.openConnection();
                    final int timeout = (int) Math.min(Integer.MAX_VALUE, Math.max(50L, timeoutMs));
                    conn.setConnectTimeout(timeout);
                    conn.setReadTimeout(timeout);
                    conn.setRequestMethod(method);
                    conn.setRequestProperty("Accept", "application/json");
                    if (body != null && body.length > 0) {
                        conn.setDoOutput(true);
                        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                        try (OutputStream out = conn.getOutputStream()) {
                            out.write(body);
                        }
                    }
                    final int code = conn.getResponseCode();
                    final InputStream stream = code >= 200 && code < 400
                            ? conn.getInputStream()
                            : conn.getErrorStream();
                    if (stream == null) {
                        return new TransportResponse(code, new byte[0]);
                    }
                    try (InputStream in = stream;
                         ByteArrayOutputStream buffer = new ByteArrayOutputStream()) {
                        final byte[] chunk = new byte[4096];
                        int read;
                        int total = 0;
                        while ((read = in.read(chunk)) >= 0) {
                            total += read;
                            if (total > MAX_RESPONSE_BYTES) {
                                return new TransportResponse(502, new byte[0]);
                            }
                            buffer.write(chunk, 0, read);
                        }
                        return new TransportResponse(code, buffer.toByteArray());
                    }
                } catch (IOException failed) {
                    return new TransportResponse(503, new byte[0]);
                } finally {
                    if (conn != null) {
                        conn.disconnect();
                    }
                }
            });
        }
    }
}

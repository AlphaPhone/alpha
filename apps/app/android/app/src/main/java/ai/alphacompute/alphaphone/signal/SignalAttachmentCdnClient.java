package ai.alphacompute.alphaphone.signal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.json.JSONObject;

/**
 * Signal CDN2/CDN3 attachment upload and download transport seam.
 *
 * <p>Enforces an explicit HTTPS host allowlist for Signal CDNs, disables cross-host redirects,
 * and enforces streaming byte bounds on every download so untrusted servers cannot exhaust memory.
 */
public interface SignalAttachmentCdnClient {
    /** Parsed Signal CDN upload authorization form returned by Signal's chat service. */
    record UploadForm(
        int cdnNumber,
        String cdnKey,
        long cdnId,
        String signedUploadLocation,
        Map<String, String> headers,
        Map<String, String> formFields
    ) {}

    /** Result of uploading an encrypted attachment blob to Signal CDN. */
    record UploadResult(
        int cdnNumber,
        String cdnKey,
        long cdnId,
        long uploadTimestamp
    ) {}

    /** Uploads an encrypted attachment blob to Signal CDN using an authorized {@link UploadForm}. */
    UploadResult upload(UploadForm form, byte[] ciphertext) throws IOException;

    /** Downloads an encrypted attachment blob from Signal CDN, failing if it exceeds {@code maxBytes}. */
    byte[] download(int cdnNumber, String cdnKey, long cdnId, int maxBytes) throws IOException;

    /** Parses a Signal {@code /v4/attachments/form/upload} or {@code /v3/attachments/form/upload} JSON payload. */
    static UploadForm parseUploadForm(int defaultCdnNumber, JSONObject json) throws IOException {
        if (json == null) {
            throw new IOException("Attachment upload form is empty");
        }
        int cdnNumber = json.has("cdn") ? json.optInt("cdn", defaultCdnNumber) : defaultCdnNumber;
        String cdnKey = optNonBlank(json, "key");
        long cdnId = json.optLong("cdnId", json.optLong("id", 0L));
        String signedUploadLocation = optNonBlank(json, "signedUploadLocation");

        Map<String, String> headers = new LinkedHashMap<>();
        JSONObject headersObj = json.optJSONObject("headers");
        if (headersObj != null) {
            for (Iterator<String> it = headersObj.keys(); it.hasNext(); ) {
                String k = it.next();
                String v = headersObj.optString(k, null);
                if (v != null) {
                    headers.put(k, v);
                }
            }
        }

        Map<String, String> formFields = new LinkedHashMap<>();
        for (String field : new String[] { "key", "credential", "acl", "algorithm", "date", "policy", "signature" }) {
            String v = optNonBlank(json, field);
            if (v != null) {
                formFields.put(field, v);
            }
        }

        if (signedUploadLocation == null && formFields.isEmpty()) {
            throw new IOException("Attachment upload form missing upload target");
        }
        if (cdnKey == null && cdnId <= 0L) {
            throw new IOException("Attachment upload form missing attachment key");
        }
        return new UploadForm(cdnNumber, cdnKey, cdnId, signedUploadLocation, headers, formFields);
    }

    private static String optNonBlank(JSONObject json, String key) {
        if (json == null || json.isNull(key)) return null;
        String value = json.optString(key, "").trim();
        return value.isEmpty() ? null : value;
    }

    /** Production HTTPS CDN2/CDN3 implementation backed by {@link HttpURLConnection}. */
    final class HttpSignalAttachmentCdnClient implements SignalAttachmentCdnClient {
        private static final String USER_AGENT = "Signal-Android/8.37.3 AlphaPhone/1.0";
        private static final int CONNECT_TIMEOUT_MS = 15_000;
        private static final int READ_TIMEOUT_MS = 30_000;
        private static final Set<String> ALLOWED_CDN_HOSTS = Set.of(
            "cdn.signal.org",
            "cdn2.signal.org",
            "cdn3.signal.org"
        );

        @Override
        public UploadResult upload(UploadForm form, byte[] ciphertext) throws IOException {
            if (form == null) {
                throw new IOException("Upload form is required");
            }
            if (ciphertext == null || ciphertext.length == 0) {
                throw new IOException("Attachment ciphertext is empty");
            }
            if (form.signedUploadLocation() != null && !form.signedUploadLocation().isBlank()) {
                return uploadTusOrPut(form, ciphertext);
            }
            return uploadMultipartCdn2(form, ciphertext);
        }

        @Override
        public byte[] download(int cdnNumber, String cdnKey, long cdnId, int maxBytes) throws IOException {
            if (maxBytes <= 0 || maxBytes > SignalAttachmentCrypto.MAX_CIPHERTEXT_BYTES) {
                throw new IOException("Invalid attachment download byte cap");
            }
            String urlString = buildDownloadUrl(cdnNumber, cdnKey, cdnId);
            validateAllowedCdnUrl(urlString);

            HttpURLConnection conn = openConnection(urlString, "GET");
            try {
                int status = conn.getResponseCode();
                if (status < 200 || status >= 300) {
                    throw new IOException("Signal CDN download failed with HTTP " + status);
                }
                long declaredLen = conn.getContentLengthLong();
                if (declaredLen > maxBytes) {
                    throw new IOException("Signal CDN attachment exceeds size cap (" + declaredLen + " bytes)");
                }
                try (InputStream in = conn.getInputStream()) {
                    return readBounded(in, maxBytes);
                }
            } finally {
                conn.disconnect();
            }
        }

        static String buildDownloadUrl(int cdnNumber, String cdnKey, long cdnId) throws IOException {
            String host = switch (cdnNumber) {
                case 3 -> "cdn3.signal.org";
                case 2 -> "cdn2.signal.org";
                case 0 -> "cdn.signal.org";
                default -> throw new IOException("Unsupported Signal CDN number: " + cdnNumber);
            };
            String objectSegment;
            if (cdnKey != null && !cdnKey.isBlank()) {
                String trimmed = cdnKey.trim();
                if (trimmed.contains("..") || trimmed.contains("/") || trimmed.contains("\\") || hasControlChars(trimmed)) {
                    throw new IOException("Invalid Signal CDN attachment key");
                }
                objectSegment = URLEncoder.encode(trimmed, StandardCharsets.UTF_8);
            } else if (cdnId > 0L) {
                objectSegment = String.valueOf(cdnId);
            } else {
                throw new IOException("Attachment pointer missing cdnKey and cdnId");
            }
            return "https://" + host + "/attachments/" + objectSegment;
        }

        static void validateAllowedCdnUrl(String rawUrl) throws IOException {
            URI uri;
            try {
                uri = URI.create(rawUrl);
            } catch (IllegalArgumentException invalid) {
                throw new IOException("Malformed Signal CDN URL", invalid);
            }
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            if (!"https".equals(scheme) || !ALLOWED_CDN_HOSTS.contains(host)) {
                throw new IOException("Signal CDN URL host is not allowlisted");
            }
            if (uri.getUserInfo() != null) {
                throw new IOException("Signal CDN URL must not contain user info");
            }
        }

        private UploadResult uploadTusOrPut(UploadForm form, byte[] ciphertext) throws IOException {
            String targetUrl = form.signedUploadLocation();
            validateAllowedCdnUrl(targetUrl);

            HttpURLConnection conn = openConnection(targetUrl, "PATCH");
            conn.setDoOutput(true);
            conn.setRequestProperty("Tus-Resumable", "1.0.0");
            conn.setRequestProperty("Upload-Offset", "0");
            conn.setRequestProperty("Content-Type", "application/offset+octet-stream");
            conn.setFixedLengthStreamingMode(ciphertext.length);
            for (Map.Entry<String, String> entry : form.headers().entrySet()) {
                String headerKey = entry.getKey();
                if (headerKey == null || headerKey.isBlank()) continue;
                String lower = headerKey.toLowerCase(Locale.ROOT);
                if ("host".equals(lower) || "content-length".equals(lower)) continue;
                conn.setRequestProperty(headerKey, entry.getValue());
            }
            try {
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(ciphertext);
                    out.flush();
                }
                int status = conn.getResponseCode();
                if (status < 200 || status >= 300) {
                    throw new IOException("Signal CDN upload failed with HTTP " + status);
                }
                return new UploadResult(form.cdnNumber(), form.cdnKey(), form.cdnId(), System.currentTimeMillis());
            } finally {
                conn.disconnect();
            }
        }

        private UploadResult uploadMultipartCdn2(UploadForm form, byte[] ciphertext) throws IOException {
            String host = form.cdnNumber() == 3 ? "cdn3.signal.org" : "cdn2.signal.org";
            String targetUrl = "https://" + host + "/";
            validateAllowedCdnUrl(targetUrl);

            String boundary = "----AlphaSignalBoundary" + UUID.randomUUID().toString().replace("-", "");
            ByteArrayOutputStream body = new ByteArrayOutputStream(ciphertext.length + 1024);
            for (Map.Entry<String, String> field : form.formFields().entrySet()) {
                writeMultipartField(body, boundary, field.getKey(), field.getValue());
            }
            body.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.US_ASCII));
            body.write("Content-Disposition: form-data; name=\"file\"; filename=\"attachment\"\r\n".getBytes(StandardCharsets.US_ASCII));
            body.write("Content-Type: application/octet-stream\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            body.write(ciphertext);
            body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII));
            byte[] payload = body.toByteArray();

            HttpURLConnection conn = openConnection(targetUrl, "POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
            conn.setFixedLengthStreamingMode(payload.length);
            try {
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(payload);
                    out.flush();
                }
                int status = conn.getResponseCode();
                if (status < 200 || status >= 300) {
                    throw new IOException("Signal CDN2 multipart upload failed with HTTP " + status);
                }
                return new UploadResult(form.cdnNumber(), form.cdnKey(), form.cdnId(), System.currentTimeMillis());
            } finally {
                conn.disconnect();
            }
        }

        private static void writeMultipartField(ByteArrayOutputStream out, String boundary, String name, String value)
            throws IOException {
            out.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.US_ASCII));
            out.write(("Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            out.write(value.getBytes(StandardCharsets.UTF_8));
            out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
        }

        private static HttpURLConnection openConnection(String rawUrl, String method) throws IOException {
            HttpURLConnection conn = (HttpURLConnection) new URL(rawUrl).openConnection();
            conn.setRequestMethod(method);
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            return conn;
        }

        static byte[] readBounded(InputStream in, int maxBytes) throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(maxBytes, 32_768));
            byte[] buf = new byte[8_192];
            int total = 0;
            int read;
            while ((read = in.read(buf)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new IOException("Signal CDN download exceeded byte limit of " + maxBytes);
                }
                out.write(buf, 0, read);
            }
            return out.toByteArray();
        }

        private static boolean hasControlChars(String value) {
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (c < 0x20 || c == 0x7f) return true;
            }
            return false;
        }
    }
}

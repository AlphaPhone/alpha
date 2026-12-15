package ai.alphacompute.alphaphone.signal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.ProtocolException;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONObject;

/**
 * Signal CDN2/CDN3 attachment upload and download transport seam.
 *
 * <p>An upload is resumable on both CDNs: a POST to the form's {@code signedUploadLocation}
 * creates the upload and answers with its {@code Location}; the ciphertext then goes there as a
 * TUS {@code PATCH} (CDN3) or a Google Cloud Storage resumable {@code PUT} (CDN2).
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
        Map<String, String> headers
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

    /**
     * Downloads an encrypted Signal profile or group avatar from a strictly allowlisted Signal CDN URL
     * ({@code https://cdn.signal.org/...}, {@code cdn2.signal.org}, or {@code cdn3.signal.org}), failing
     * closed on SSRF attempts or responses exceeding {@code maxBytes}.
     */
    default byte[] downloadAvatar(String avatarUrl, int maxBytes) throws IOException {
        throw new IOException("Signal avatar download is not supported by this CDN client");
    }

    /** Parses a Signal {@code /v4/attachments/form/upload} or {@code /v3/attachments/form/upload} JSON payload. */
    static UploadForm parseUploadForm(int defaultCdnNumber, JSONObject json) throws IOException {
        if (json == null) {
            throw new IOException("Attachment upload form is empty");
        }
        int cdnNumber = json.has("cdn") ? json.optInt("cdn", defaultCdnNumber) : defaultCdnNumber;
        if (cdnNumber != 2 && cdnNumber != 3) {
            throw new IOException("Unsupported Signal upload CDN: " + cdnNumber);
        }
        String cdnKey = optNonBlank(json, "key");
        String signedUploadLocation = optNonBlank(json, "signedUploadLocation");
        if (signedUploadLocation == null) {
            throw new IOException("Attachment upload form missing signedUploadLocation");
        }
        if (cdnKey == null) {
            throw new IOException("Attachment upload form missing attachment key");
        }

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
        return new UploadForm(cdnNumber, cdnKey, 0L, signedUploadLocation, headers);
    }

    private static String optNonBlank(JSONObject json, String key) {
        if (json == null || json.isNull(key)) return null;
        String value = json.optString(key, "").trim();
        return value.isEmpty() ? null : value;
    }

    /** Production HTTPS CDN2/CDN3 implementation backed by {@link HttpURLConnection}. */
    final class HttpSignalAttachmentCdnClient implements SignalAttachmentCdnClient {
        private static final String USER_AGENT = "Signal-Android/8.37.3 AlphaPhone/1.0";
        static final class InvalidPointer extends IOException {
            InvalidPointer(String message) { super(message); }
        }

        static final class DownloadLimit extends IOException {
            DownloadLimit(String message) { super(message); }
        }

        static final class DownloadStatus extends IOException {
            final int status;
            DownloadStatus(int status) {
                super("Signal CDN download failed with HTTP " + status);
                this.status = status;
            }
        }

        private static final int CONNECT_TIMEOUT_MS = 15_000;
        private static final int READ_TIMEOUT_MS = 30_000;
        private static final Set<String> ALLOWED_CDN_HOSTS = Set.of(
            "cdn.signal.org",
            "cdn2.signal.org",
            "cdn3.signal.org"
        );
        private static final Set<String> ALLOWED_UPLOAD_HOSTS = Set.of(
            "cdn2.signal.org",
            "cdn3.signal.org",
            "storage.googleapis.com"
        );

        /** Opens the connection for one request; the production opener is {@link URL#openConnection()}. */
        @FunctionalInterface
        interface ConnectionOpener {
            HttpURLConnection open(URL url) throws IOException;
        }

        private final ConnectionOpener opener;

        public HttpSignalAttachmentCdnClient() {
            this(url -> (HttpURLConnection) url.openConnection());
        }

        HttpSignalAttachmentCdnClient(ConnectionOpener opener) {
            this.opener = opener;
        }

        @Override
        public UploadResult upload(UploadForm form, byte[] ciphertext) throws IOException {
            if (form == null) {
                throw new IOException("Upload form is required");
            }
            if (ciphertext == null || ciphertext.length == 0) {
                throw new IOException("Attachment ciphertext is empty");
            }
            String uploadLocation = createResumableUpload(form, ciphertext.length);
            if (form.cdnNumber() == 3) {
                sendTusPatch(form, uploadLocation, ciphertext);
            } else {
                sendGcsPut(uploadLocation, ciphertext);
            }
            return new UploadResult(form.cdnNumber(), form.cdnKey(), form.cdnId(), System.currentTimeMillis());
        }

        private static final int MAX_ALLOWLISTED_REDIRECTS = 3;

        @Override
        public byte[] download(int cdnNumber, String cdnKey, long cdnId, int maxBytes) throws IOException {
            if (maxBytes <= 0 || maxBytes > SignalAttachmentCrypto.MAX_CIPHERTEXT_BYTES) {
                throw new IOException("Invalid attachment download byte cap");
            }
            String urlString = buildDownloadUrl(cdnNumber, cdnKey, cdnId);
            return downloadFromAllowedCdnUrl(urlString, maxBytes, false);
        }

        @Override
        public byte[] downloadAvatar(String avatarUrl, int maxBytes) throws IOException {
            if (maxBytes <= 0 || maxBytes > SignalAttachmentCrypto.MAX_PROFILE_AVATAR_CIPHERTEXT_BYTES) {
                throw new IOException("Invalid avatar download byte cap");
            }
            String normalized = normalizeAndValidateAvatarUrl(avatarUrl);
            return downloadFromAllowedCdnUrl(normalized, maxBytes, true);
        }

        private byte[] downloadFromAllowedCdnUrl(String initialUrl, int maxBytes, boolean strictAvatarPath) throws IOException {
            String urlString = initialUrl;
            if (strictAvatarPath) {
                urlString = normalizeAndValidateAvatarUrl(urlString);
            } else {
                validateAllowedCdnUrl(urlString);
            }

            for (int hop = 0; hop <= MAX_ALLOWLISTED_REDIRECTS; hop++) {
                HttpURLConnection conn = openConnection(urlString, "GET");
                try {
                    int status = conn.getResponseCode();
                    if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                        if (hop == MAX_ALLOWLISTED_REDIRECTS) {
                            throw new IOException("Signal CDN download exceeded maximum redirects");
                        }
                        String location = conn.getHeaderField("Location");
                        if (location == null || location.isBlank()) {
                            throw new IOException("Signal CDN redirect missing Location header");
                        }
                        try {
                            urlString = URI.create(urlString).resolve(location.trim()).toString();
                        } catch (IllegalArgumentException invalid) {
                            throw new IOException("Malformed Signal CDN redirect Location", invalid);
                        }
                        if (strictAvatarPath) {
                            urlString = normalizeAndValidateAvatarUrl(urlString);
                        } else {
                            validateAllowedCdnUrl(urlString);
                        }
                        continue;
                    }
                    if (status < 200 || status >= 300) {
                        throw new DownloadStatus(status);
                    }
                    long declaredLen = conn.getContentLengthLong();
                    if (declaredLen > maxBytes) {
                        throw new DownloadLimit("Signal CDN attachment exceeds size cap (" + declaredLen + " bytes)");
                    }
                    try (InputStream in = conn.getInputStream()) {
                        return readBounded(in, maxBytes);
                    }
                } finally {
                    conn.disconnect();
                }
            }
            throw new IOException("Signal CDN download failed");
        }

        /**
         * Normalizes and strictly validates a Signal profile/group avatar URL against Signal's official CDN
         * host allowlist ({@code cdn.signal.org}, {@code cdn2.signal.org}, {@code cdn3.signal.org}), rejecting
         * non-HTTPS schemes, non-default ports, credentials, query/fragment parameters, and traversal paths.
         */
        static String normalizeAndValidateAvatarUrl(String rawUrl) throws IOException {
            if (rawUrl == null) {
                throw new InvalidPointer("Avatar URL is missing");
            }
            String trimmed = rawUrl.trim();
            if (trimmed.isEmpty() || trimmed.length() > 1024 || hasControlChars(trimmed)
                || trimmed.contains("\\") || trimmed.contains("..") || containsWhitespace(trimmed)) {
                throw new InvalidPointer("Malformed Signal avatar URL");
            }
            String lower = trimmed.toLowerCase(Locale.ROOT);
            if (lower.contains("%2e") || lower.contains("%2f") || lower.contains("%5c")) {
                throw new InvalidPointer("Encoded path traversal is not permitted in Signal avatar URL");
            }
            String candidate = trimmed;
            if (!trimmed.contains("://")) {
                if (trimmed.startsWith("/") || !(trimmed.startsWith("profiles/") || trimmed.startsWith("groups/") || trimmed.startsWith("avatars/"))) {
                    throw new InvalidPointer("Relative avatar path must start with profiles/, groups/, or avatars/");
                }
                candidate = "https://cdn.signal.org/" + trimmed;
            }
            URI uri;
            try {
                uri = URI.create(candidate);
            } catch (IllegalArgumentException invalid) {
                throw new InvalidPointer("Malformed Signal avatar URL");
            }
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            if (!"https".equals(scheme) || !ALLOWED_CDN_HOSTS.contains(host)) {
                throw new InvalidPointer("Signal avatar URL host is not allowlisted");
            }
            if (uri.getUserInfo() != null) {
                throw new InvalidPointer("Signal avatar URL must not contain user info");
            }
            int port = uri.getPort();
            if (port != -1 && port != 443) {
                throw new InvalidPointer("Signal avatar URL must use default HTTPS port");
            }
            if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
                throw new InvalidPointer("Signal avatar URL must not contain query or fragment");
            }
            String path = uri.getRawPath();
            if (path == null || path.length() <= 1 || !path.startsWith("/") || path.contains("//") || path.contains("..")) {
                throw new InvalidPointer("Invalid Signal avatar URL path");
            }
            return candidate;
        }

        private static boolean containsWhitespace(String value) {
            for (int i = 0; i < value.length(); i++) {
                if (Character.isWhitespace(value.charAt(i))) return true;
            }
            return false;
        }

        static String buildDownloadUrl(int cdnNumber, String cdnKey, long cdnId) throws IOException {
            String host = switch (cdnNumber) {
                case 3 -> "cdn3.signal.org";
                case 2 -> "cdn2.signal.org";
                case 0 -> "cdn.signal.org";
                default -> throw new InvalidPointer("Unsupported Signal CDN number: " + cdnNumber);
            };
            String objectSegment;
            if (cdnKey != null && !cdnKey.isBlank()) {
                String trimmed = cdnKey.trim();
                if (trimmed.contains("..") || trimmed.contains("/") || trimmed.contains("\\") || hasControlChars(trimmed)) {
                    throw new InvalidPointer("Invalid Signal CDN attachment key");
                }
                objectSegment = encodePathSegment(trimmed);
            } else if (cdnId > 0L) {
                objectSegment = String.valueOf(cdnId);
            } else {
                throw new InvalidPointer("Attachment pointer missing cdnKey and cdnId");
            }
            return "https://" + host + "/attachments/" + objectSegment;
        }

        static void validateAllowedCdnUrl(String rawUrl) throws IOException {
            validateHttpsHost(rawUrl, ALLOWED_CDN_HOSTS);
        }

        static void validateAllowedUploadUrl(String rawUrl) throws IOException {
            validateHttpsHost(rawUrl, ALLOWED_UPLOAD_HOSTS);
        }

        private static void validateHttpsHost(String rawUrl, Set<String> allowedHosts) throws IOException {
            URI uri;
            try {
                uri = URI.create(rawUrl);
            } catch (IllegalArgumentException invalid) {
                throw new IOException("Malformed Signal CDN URL", invalid);
            }
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            if (!"https".equals(scheme) || !allowedHosts.contains(host)) {
                throw new IOException("Signal CDN URL host is not allowlisted");
            }
            if (uri.getUserInfo() != null) {
                throw new IOException("Signal CDN URL must not contain user info");
            }
        }

        private String createResumableUpload(UploadForm form, int length) throws IOException {
            String signedLocation = form.signedUploadLocation();
            validateAllowedUploadUrl(signedLocation);
            HttpURLConnection conn = openConnection(signedLocation, "POST");
            conn.setDoOutput(true);
            applyFormHeaders(conn, form);
            if (form.cdnNumber() == 3) {
                conn.setRequestProperty("Tus-Resumable", "1.0.0");
                conn.setRequestProperty("Upload-Length", String.valueOf(length));
                conn.setRequestProperty(
                    "Upload-Metadata",
                    "filename " + Base64.getEncoder().encodeToString(form.cdnKey().getBytes(StandardCharsets.UTF_8))
                );
            } else {
                conn.setRequestProperty("Content-Type", "application/octet-stream");
            }
            conn.setFixedLengthStreamingMode(0);
            try {
                conn.getOutputStream().close();
                int status = conn.getResponseCode();
                if (status < 200 || status >= 300) {
                    throw new IOException("Signal CDN" + form.cdnNumber() + " upload creation failed with HTTP " + status);
                }
                String location = conn.getHeaderField("Location");
                if (location == null || location.isBlank()) {
                    throw new IOException("Signal CDN" + form.cdnNumber() + " upload creation returned no Location");
                }
                String resolved;
                try {
                    resolved = URI.create(signedLocation).resolve(location.trim()).toString();
                } catch (IllegalArgumentException invalid) {
                    throw new IOException("Malformed Signal CDN upload Location", invalid);
                }
                validateAllowedUploadUrl(resolved);
                return resolved;
            } finally {
                conn.disconnect();
            }
        }

        private void sendTusPatch(UploadForm form, String uploadLocation, byte[] ciphertext) throws IOException {
            HttpURLConnection conn = openConnection(uploadLocation, "PATCH");
            applyFormHeaders(conn, form);
            conn.setRequestProperty("Tus-Resumable", "1.0.0");
            conn.setRequestProperty("Upload-Offset", "0");
            conn.setRequestProperty("Content-Type", "application/offset+octet-stream");
            sendBody(conn, ciphertext, "Signal CDN3 upload");
        }

        private void sendGcsPut(String uploadLocation, byte[] ciphertext) throws IOException {
            HttpURLConnection conn = openConnection(uploadLocation, "PUT");
            conn.setRequestProperty("Content-Range", "bytes 0-" + (ciphertext.length - 1) + "/" + ciphertext.length);
            sendBody(conn, ciphertext, "Signal CDN2 upload");
        }

        private static void sendBody(HttpURLConnection conn, byte[] body, String what) throws IOException {
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(body.length);
            try {
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(body);
                }
                int status = conn.getResponseCode();
                if (status < 200 || status >= 300) {
                    throw new IOException(what + " failed with HTTP " + status);
                }
            } finally {
                conn.disconnect();
            }
        }

        private static void applyFormHeaders(HttpURLConnection conn, UploadForm form) {
            for (Map.Entry<String, String> entry : form.headers().entrySet()) {
                String headerKey = entry.getKey();
                if (headerKey == null || headerKey.isBlank()) continue;
                String lower = headerKey.toLowerCase(Locale.ROOT);
                if ("host".equals(lower) || "content-length".equals(lower)) continue;
                conn.setRequestProperty(headerKey, entry.getValue());
            }
        }

        private HttpURLConnection openConnection(String rawUrl, String method) throws IOException {
            HttpURLConnection conn = opener.open(new URL(rawUrl));
            try {
                conn.setRequestMethod(method);
            } catch (ProtocolException unsupportedMethod) {
                if ("PATCH".equalsIgnoreCase(method)) {
                    conn.setRequestMethod("POST");
                    conn.setRequestProperty("X-HTTP-Method-Override", "PATCH");
                } else {
                    throw unsupportedMethod;
                }
            }
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            return conn;
        }

        /** RFC 3986 path-segment percent encoding (never encodes space as '+'). */
        static String encodePathSegment(String raw) {
            byte[] utf8 = raw.getBytes(StandardCharsets.UTF_8);
            StringBuilder out = new StringBuilder(utf8.length + 8);
            for (byte b : utf8) {
                int code = b & 0xff;
                boolean unreserved = (code >= 'A' && code <= 'Z')
                    || (code >= 'a' && code <= 'z')
                    || (code >= '0' && code <= '9')
                    || code == '-' || code == '.' || code == '_' || code == '~';
                if (unreserved) {
                    out.append((char) code);
                } else {
                    out.append('%');
                    out.append(String.format(Locale.ROOT, "%02X", code));
                }
            }
            return out.toString();
        }

        static byte[] readBounded(InputStream in, int maxBytes) throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(maxBytes, 32_768));
            byte[] buf = new byte[8_192];
            int total = 0;
            int read;
            while ((read = in.read(buf)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new DownloadLimit("Signal CDN download exceeded byte limit of " + maxBytes);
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

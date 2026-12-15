// spec/app/account/provider.md, "Story: Use my own key"
package ai.alphacompute.ipc;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

public final class ProviderKeyProbe {
    private ProviderKeyProbe() {}

    public static final String CEREBRAS = "https://api.cerebras.ai/v1";
    public static final String CARTESIA = "https://api.cartesia.ai/voices";
    public static final String TEXT_MODEL = "qwen-3.8-27b";
    public static final String VOICE_MODEL = "sonic-3.5";
    public static final String VOICE_ID = "db6b0ed5-d5d3-463d-ae85-518a07d3c2b4";
    public static final int TIMEOUT_MS = 8_000;

    public enum Auth { BEARER, ANTHROPIC, CARTESIA }

    static boolean catalogue(String raw) {
        try {
            var reader = new JSONTokener(raw);
            if (!(reader.nextValue() instanceof JSONObject root) || reader.nextClean() != 0 ||
                !root.isNull("error") || Boolean.FALSE.equals(root.opt("success"))) return false;
            var items = root.optJSONArray("data");
            if (items == null || items.length() == 0) return false;
            for (int i = 0; i < items.length(); i++) {
                var row = items.optJSONObject(i);
                if (row == null || !(row.opt("id") instanceof String id) || id.isBlank()) return false;
            }
            return true;
        } catch (JSONException invalid) {
            return false;
        }
    }

    public static int request(String endpoint, Auth auth, String key, int timeoutMs) throws IOException {
        URL url = new URL(endpoint);
        if (!"https".equalsIgnoreCase(url.getProtocol()) || !(url.openConnection() instanceof HttpsURLConnection connection)) {
            throw new IOException("Only HTTPS endpoints are allowed.");
        }
        try {
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(timeoutMs);
            connection.setReadTimeout(timeoutMs);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestProperty("Accept", "application/json");
            switch (auth) {
                case BEARER -> connection.setRequestProperty("Authorization", "Bearer " + key);
                case ANTHROPIC -> {
                    connection.setRequestProperty("x-api-key", key);
                    connection.setRequestProperty("anthropic-version", "2023-06-01");
                }
                case CARTESIA -> {
                    connection.setRequestProperty("X-API-Key", key);
                    connection.setRequestProperty("Cartesia-Version", "2025-04-16");
                }
            }
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300 || !(CARTESIA.equals(endpoint) || (CEREBRAS + "/models").equals(endpoint))) return code;
            if (code != 200) return -1;
            try (var input = connection.getInputStream()) {
                var body = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                for (int bytes; (bytes = input.read(buffer)) != -1;) {
                    if (body.size() + bytes > 512 * 1024) return -1;
                    body.write(buffer, 0, bytes);
                }
                return catalogue(new String(body.toByteArray(), StandardCharsets.UTF_8)) ? code : -1;
            }
        } finally {
            connection.disconnect();
        }
    }
}

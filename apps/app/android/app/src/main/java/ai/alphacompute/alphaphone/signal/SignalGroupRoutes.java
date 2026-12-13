package ai.alphacompute.alphaphone.signal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Stable per-link transport handles. Only the encrypted store and engine use private group keys. */
final class SignalGroupRoutes {
    private static final Pattern INTERNAL = Pattern.compile("group:[A-Za-z0-9_-]{43}");
    private static final Pattern HANDLE = Pattern.compile("group:ref_[A-Za-z0-9_-]{43}");

    static boolean internal(String id) {
        return id != null && INTERNAL.matcher(id).matches();
    }

    static boolean handle(String id) {
        return id != null && HANDLE.matcher(id).matches();
    }

    static String publicId(SignalEncryptedStore.AccountState account, String id) {
        if (!internal(id)) return id;
        if (account == null || !account.isLinked()) throw new IllegalStateException("No linked account");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String scope = "alpha.signal.group.v1/" + account.aci() + "/" + account.deviceId() + "/"
                + account.aciRegistrationId() + "/";
            digest.update(scope.getBytes(StandardCharsets.UTF_8));
            return "group:ref_" + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(digest.digest(id.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("Group handles unavailable");
        }
    }

    /** Copy public envelopes, including history, event and search results. Never rewrite message text. */
    static JSONObject forClient(SignalEncryptedStore.AccountState account, JSONObject original) throws JSONException {
        JSONObject copy = new JSONObject();
        for (var keys = original.keys(); keys.hasNext();) {
            String field = keys.next();
            Object value = original.get(field);
            if (value instanceof String text && internal(text)) {
                value = switch (field) {
                    case "id", "chat", "chatId", "groupId" -> publicId(account, text);
                    case "title", "chatTitle" -> "Signal Group";
                    default -> text;
                };
            } else if (value instanceof JSONObject object) {
                value = forClient(account, object);
            } else if (value instanceof JSONArray array) {
                var rows = new JSONArray();
                for (int i = 0; i < array.length(); i++) {
                    Object item = array.get(i);
                    rows.put(item instanceof JSONObject row ? forClient(account, row) : item);
                }
                value = rows;
            }
            copy.put(field, value);
        }
        return copy;
    }
}

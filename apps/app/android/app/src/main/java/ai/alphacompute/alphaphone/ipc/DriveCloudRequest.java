package ai.alphacompute.alphaphone.ipc;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.eliza.os.agent.AgentDirectories;
import ai.eliza.plugins.signin.CloudRequestPolicy;
import ai.eliza.plugins.signin.CredentialPolicy;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** The Drive activity shares the Files UID. Limit it to owner reads and reviewed, reversible edits. */
final class DriveCloudRequest {
    static final String CALLER = "ai.alphacompute.native.files";
    private static final String GOOGLE = "/api/v1/eliza/google/";
    private static final String DRIVE = GOOGLE + "drive/";
    private static final String FILES = DRIVE + "files";
    private static final Pattern ID = Pattern.compile("[a-zA-Z0-9_-]{1,256}");
    private static final Set<String> LIST_KEYS = Set.of("pageSize", "pageToken", "parentId", "corpora",
        "driveId", "orderBy", "trashed", "excludeFolders", "starred", "sharedWithMe", "fullTextContains",
        "mimeType", "ownerEmail", "modifiedAfter", "modifiedBefore");

    private DriveCloudRequest() {}

    // Only Core's broker consumes these routes. The direct web plugin keeps its original read-only table.
    static String brokerRoutes(JSONArray shared, JSONObject nativeDrive) throws JSONException {
        JSONArray changes = nativeDrive == null ? null : nativeDrive.optJSONArray("changes");
        if (changes == null || changes.length() != 2) return shared.toString();
        JSONObject create = changes.optJSONObject(0);
        JSONObject edit = changes.optJSONObject(1);
        if (!matches(create, "POST", FILES) || !matches(edit, "PATCH", FILES + "/{fileId}")) return shared.toString();
        JSONArray groups = new JSONArray(shared.toString());
        for (int i = 0; i < groups.length(); i++) {
            JSONObject group = groups.getJSONObject(i);
            JSONArray prefixes = group.optJSONArray("prefixes");
            if (prefixes != null && prefixes.length() == 1 && (GOOGLE + "drive").equals(prefixes.opt(0))) {
                group.getJSONArray("routes").put(create).put(edit);
                return groups.toString();
            }
        }
        return shared.toString();
    }

    private static boolean matches(JSONObject route, String method, String path) {
        return route != null && route.length() == 2 && method.equals(route.opt("method")) && path.equals(route.opt("path"));
    }

    static String credential(AlphaAgentService.Session session, String reference, CredentialPolicy.Custody owner) {
        if (session == null || session.epoch() <= 0
            || !("resident:" + session.epoch() + ":" + session.ownerScope()).equals(reference)
            || !(owner instanceof CredentialPolicy.Custody.Active active)
            || !active.account().complete()
            || !AgentDirectories.accountDigest(active.account().userId(), active.account().organizationId())
                .equals(session.ownerScope())
            || active.credentialId() == null || active.credentialId().isBlank()) {
            throw new SecurityException("Drive account changed");
        }
        return active.credentialId();
    }

    static AlphaPlatformBrokerService.CloudBinding binding(String method, CloudRequestPolicy.Auth auth, String id) {
        boolean read = "GET".equals(method) && auth == CloudRequestPolicy.Auth.MAIL;
        boolean write = ("POST".equals(method) || "PATCH".equals(method)) && auth == CloudRequestPolicy.Auth.SESSION;
        if (id == null || id.isBlank() || !(read || write)) throw new SecurityException("Invalid Drive authentication");
        return new AlphaPlatformBrokerService.CloudBinding(null, false);
    }

    static byte[] checkedBody(String verb, String path, String queryJson, String headersJson, byte[] body) {
        try {
            JSONObject query = new JSONObject(queryJson);
            JSONObject headers = new JSONObject(headersJson);
            if ("GET".equals(verb) && body == null && headers.length() == 0 && canRead(path, query)) return null;
            if (query.length() == 0 && headers.length() == 1 && "application/json".equals(headers.opt("content-type"))
                && body != null && body.length > 0 && body.length <= 16384) {
                JSONObject edit = new JSONObject(new String(body, StandardCharsets.UTF_8));
                if (canEdit(verb, path, edit)) return edit.toString().getBytes(StandardCharsets.UTF_8);
            }
        } catch (JSONException | NullPointerException malformed) {
            throw new SecurityException("Invalid Drive request", malformed);
        }
        throw new SecurityException("Unsupported Drive request");
    }

    private static boolean canRead(String path, JSONObject query) throws JSONException {
        if (!"owner".equals(query.remove("side"))) return false;
        if ((GOOGLE + "accounts").equals(path)) return query.length() == 0;
        if (!text(query.remove("grantId"), 512)) return false;
        if ((GOOGLE + "status").equals(path)) return query.length() == 0;
        if (!text(query.remove("expectedAccountId"), 512)) return false;
        if ((DRIVE + "about").equals(path)) return query.length() == 0;
        if ((DRIVE + "drives").equals(path) || FILES.equals(path)) {
            Set<String> keys = FILES.equals(path) ? LIST_KEYS : Set.of("pageSize", "pageToken");
            for (var it = query.keys(); it.hasNext();) {
                String key = it.next();
                if (!keys.contains(key) || !text(query.get(key), "pageToken".equals(key) ? 8192 : 512)) return false;
            }
            return true;
        }
        if (!path.startsWith(FILES + "/")) return false;
        String[] route = path.substring(FILES.length() + 1).split("/", -1);
        if (!ID.matcher(route[0]).matches()) return false;
        if (route.length == 1) return query.length() == 0;
        if (route.length != 2) return false;
        return switch (route[1]) {
            case "content" -> query.length() == 1 && query.opt("previewKind") instanceof String kind
                && Set.of("text", "html", "image", "pdf").contains(kind);
            case "export" -> query.length() == 2 && "application/pdf".equals(query.opt("mimeType"))
                && text(query.opt("sourceMimeType"), 255);
            default -> false;
        };
    }

    private static boolean canEdit(String verb, String path, JSONObject edit) {
        if (!"owner".equals(edit.opt("side")) || !text(edit.opt("grantId"), 512)
            || !text(edit.opt("expectedAccountId"), 512)) return false;
        if ("POST".equals(verb) && FILES.equals(path) && edit.length() == 6) {
            JSONArray parents = edit.optJSONArray("parents");
            return text(edit.opt("name"), 255) && "application/vnd.google-apps.folder".equals(edit.opt("mimeType"))
                && parents != null && parents.length() == 1 && parents.opt(0) instanceof String id && ID.matcher(id).matches();
        }
        return "PATCH".equals(verb) && path.startsWith(FILES + "/") && ID.matcher(path.substring(FILES.length() + 1)).matches()
            && edit.length() == 4 && (text(edit.opt("name"), 255)
                || edit.opt("starred") instanceof Boolean || edit.opt("trashed") instanceof Boolean);
    }

    private static boolean text(Object value, int max) {
        return value instanceof String s && !s.isBlank() && s.length() <= max && s.equals(s.trim())
            && s.chars().noneMatch(Character::isISOControl);
    }
}

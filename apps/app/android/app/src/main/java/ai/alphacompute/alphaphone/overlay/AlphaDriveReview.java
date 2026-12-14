package ai.alphacompute.alphaphone.overlay;

import ai.eliza.os.agent.AgentChannel;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** One phone-only review bound to a live streaming turn. It never enters the voice decision list. */
final class AlphaDriveReview implements AutoCloseable {
    private static final String PATH = "/api/alpha-runtime/drive-review";
    private static final Set<String> HIGH_RISK = Set.of(
        "SHARE_FILE", "UPDATE_PERMISSION", "REVOKE_PERMISSION", "RESOLVE_ACCESS_PROPOSAL",
        "DELETE_PERMANENTLY", "EMPTY_TRASH"
    );
    private final String turn;
    private final String room;
    private final BooleanSupplier current;
    private final AlphaHeadlessReviewCoordinator.Rpc rpc;
    private final AlphaHeadlessReviewCoordinator.ReviewPresenter presenter;
    private boolean started;
    private boolean closed;
    private String id;

    AlphaDriveReview(String turn, String room, BooleanSupplier current, AlphaHeadlessReviewCoordinator.Rpc rpc,
                     AlphaHeadlessReviewCoordinator.ReviewPresenter presenter) {
        this.turn = turn;
        this.room = room;
        this.current = current;
        this.rpc = rpc;
        this.presenter = presenter;
    }

    void onProgress(JSONObject event) {
        if ("tool".equals(event.optString("type"))) begin(event.optString("name"));
        if (!"steps".equals(event.optString("type"))) return;
        JSONArray steps = event.optJSONArray("steps");
        if (steps == null) return;
        for (int i = 0; i < steps.length(); i++) {
            JSONObject step = steps.optJSONObject(i);
            if (step != null && "running".equals(step.optString("status"))) begin(step.optString("name"));
        }
    }

    private JSONObject request(String phase, String action) throws JSONException {
        return new JSONObject().put("phase", phase).put("action", action).put("turn", turn).put("room", room);
    }

    private void begin(String action) {
        if (!action.startsWith("DRIVE_") || action.length() > 64 || !current.getAsBoolean()) return;
        synchronized (this) {
            if (closed || started) return;
            started = true;
        }
        try {
            byte[] body = request("prepare", action).toString().getBytes(StandardCharsets.UTF_8);
            rpc.request("POST", PATH, body).thenAccept(reply -> present(action, reply));
        } catch (JSONException | RuntimeException unavailable) {
            close();
        }
    }

    private void present(String action, AgentChannel.Response response) {
        if (response == null || response.status() != 200 || response.body() == null || response.body().length > 20_000) return;
        try {
            JSONObject reply = new JSONObject(new String(response.body(), StandardCharsets.UTF_8));
            String raw = reply.getString("card");
            String digest = reply.getString("digest");
            if (raw.getBytes(StandardCharsets.UTF_8).length > 8192 || !AlphaHeadlessDeviceActionClient.sha256Hex(raw).equals(digest)) return;
            JSONObject card = new JSONObject(raw);
            if (!turn.equals(card.opt("turn")) || !room.equals(card.opt("room")) || !action.equals(card.opt("action"))) return;
            long expires = card.getLong("expiresAt");
            long remaining = expires - System.currentTimeMillis();
            if (remaining <= 0 || remaining > 60_000) return;
            String reviewId = "drive:" + UUID.fromString(card.getString("id"));
            String op = action.substring("DRIVE_".length());
            JSONObject params = card.getJSONObject("parameters");
            if (!complete(op, params) || !(card.opt("account") instanceof String account)) return;
            boolean sharedTrash = "EMPTY_TRASH".equals(op) && params.has("driveId");
            if (sharedTrash ? card.length() != 8 || !Boolean.TRUE.equals(card.opt("canDeleteChildren")) : card.length() != 7) return;
            boolean show = "SHOW_DRIVE".equals(op);
            if (show ? !account.isEmpty() : account.isBlank() || !text(params, "accountId")) return;
            String title = show ? "Open Drive?" : (HIGH_RISK.contains(op) ? "High risk · " : "") + "Drive · "
                + op.toLowerCase(Locale.ROOT).replace('_', ' ');
            String detail = show ? "Open the Drive home screen." : describe(account, op, params);
            if (!current.getAsBoolean()) return;
            synchronized (this) {
                if (closed) return;
                id = reviewId;
                presenter.showReview(reviewId, "drive", title, detail, "Approve", "Decline",
                    choice -> decide(action, digest, expires, Boolean.TRUE.equals(choice)));
            }
        } catch (JSONException | RuntimeException malformed) {
            close();
        }
    }

    private static boolean text(JSONObject parameters, String key) {
        return parameters.opt(key) instanceof String value && !value.isBlank();
    }

    private static boolean complete(String op, JSONObject p) {
        if (p.has("acknowledgeAbuse") || p.has("confirmed") || p.has("ownerApproval") || p.has("hostApproval")) return false;
        if (!bounded(p, "limit", 1, 50) || !bounded(p, "maxBytes", 256, 65536)) return false;
        boolean file = text(p, "fileId");
        return switch (op) {
            case "SHOW_DRIVE" -> p.length() == 0;
            case "LIST_FILES", "STORAGE_QUOTA" -> true;
            case "SEARCH_FILES" -> text(p, "query");
            case "READ_FILE", "GET_FILE_METADATA", "LIST_COMMENTS", "LIST_PERMISSIONS",
                "LIST_ACCESS_PROPOSALS", "TRASH_FILE", "RESTORE_FILE", "DELETE_PERMANENTLY", "COPY_FILE" -> file;
            case "CREATE_DOC", "CREATE_SHEET", "CREATE_SLIDE" -> text(p, "title");
            case "CREATE_FOLDER" -> text(p, "name");
            case "UPLOAD_FILE" -> text(p, "name") && text(p, "mimeType") && text(p, "contentBase64");
            case "ADD_COMMENT" -> file && text(p, "content");
            case "EDIT_DOC", "EDIT_SLIDE" -> file && text(p, "requiredRevisionId") && text(p, "operationsJson");
            case "EDIT_SHEET" -> file && text(p, "range") && text(p, "valuesJson");
            case "RENAME_FILE" -> file && text(p, "name");
            case "MOVE_FILE" -> file && text(p, "addParentId") && text(p, "removeParentId");
            case "STAR_FILE" -> file && p.opt("starred") instanceof Boolean;
            case "SHARE_FILE" -> file && text(p, "role") && switch (p.optString("permType")) {
                case "user", "group" -> text(p, "emailAddress");
                case "domain" -> text(p, "domain");
                case "anyone" -> true;
                default -> false;
            };
            case "UPDATE_PERMISSION", "REVOKE_PERMISSION" -> file && text(p, "permissionId")
                && text(p, "targetLabel") && text(p, "role");
            case "RESOLVE_ACCESS_PROPOSAL" -> file && text(p, "proposalId") && text(p, "targetLabel")
                && p.opt("accept") instanceof Boolean && (!p.optBoolean("accept") || text(p, "role"));
            case "EMPTY_TRASH" -> !p.has("driveId") || text(p, "driveId");
            default -> false;
        };
    }

    private static boolean bounded(JSONObject params, String key, int min, int max) {
        return !params.has(key) || (params.opt(key) instanceof Integer value && value >= min && value <= max);
    }

    private static String describe(String account, String op, JSONObject params) {
        StringBuilder result = new StringBuilder("Google account ").append(JSONObject.quote(account));
        if ("anyone".equals(params.optString("permType")) || Boolean.TRUE.equals(params.opt("publicBadge"))) {
            result.append("\nPublic link · anyone with the link");
        } else if ("SHARE_FILE".equals(op) || Boolean.TRUE.equals(params.opt("externalRecipient"))) {
            result.append("\nSharing may give access outside your organization.");
        }
        if ("EMPTY_TRASH".equals(op) || "DELETE_PERMANENTLY".equals(op)) result.append("\nPermanent deletion cannot be undone.");
        if ("COPY_FILE".equals(op) && "application/vnd.google-apps.shortcut".equals(params.optString("targetMimeType"))) {
            result.append("\nThis creates a shortcut.");
        }
        Iterator<String> keys = params.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            Object value = params.opt(key);
            result.append('\n').append(key).append(" = ").append(value instanceof String string ? JSONObject.quote(string) : value);
        }
        return result.toString();
    }

    private void decide(String action, String digest, long expires, boolean approved) {
        synchronized (this) {
            if (closed || id == null) return;
            id = null;
            closed = true;
        }
        if (!current.getAsBoolean() || System.currentTimeMillis() >= expires) return;
        try {
            byte[] body = request("decide", action).put("approved", approved).put("digest", digest)
                .toString().getBytes(StandardCharsets.UTF_8);
            rpc.request("POST", PATH, body);
        } catch (JSONException | RuntimeException unavailable) {
            return;
        }
    }

    @Override public synchronized void close() {
        closed = true;
        if (id != null) presenter.dismissReview(id);
        id = null;
    }
}

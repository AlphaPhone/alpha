package ai.alphacompute.alphaphone.overlay;

import ai.eliza.os.agent.AgentChannel;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Phone-only sequential Drive reviews bound to a live streaming turn. They never enter the voice decision list. */
final class AlphaDriveReview implements AutoCloseable {
    private static final String PATH = "/api/alpha-runtime/drive-review";
    private static final int MAX_REVIEWS_PER_TURN = 6;
    private static final Set<String> HIGH_RISK = Set.of(
        "SHARE_FILE", "UPDATE_PERMISSION", "REVOKE_PERMISSION", "RESOLVE_ACCESS_PROPOSAL",
        "DELETE_PERMANENTLY", "EMPTY_TRASH"
    );
    private final String turn;
    private final String room;
    private final BooleanSupplier current;
    private final AlphaHeadlessReviewCoordinator.Rpc rpc;
    private final AlphaHeadlessReviewCoordinator.ReviewPresenter presenter;
    private final Map<String, Integer> doneStepCounts = new HashMap<>();
    private boolean preparing;
    private boolean closed;
    private int offers;
    private String id;
    private String activeAction;
    private int activeStepIndex = -1;
    private int activePriorDone;
    private String awaitingCompletionAction;
    private int settledStepIndex = -1;
    private int settledPriorDone;

    AlphaDriveReview(String turn, String room, BooleanSupplier current, AlphaHeadlessReviewCoordinator.Rpc rpc,
                     AlphaHeadlessReviewCoordinator.ReviewPresenter presenter) {
        this.turn = turn;
        this.room = room;
        this.current = current;
        this.rpc = rpc;
        this.presenter = presenter;
    }

    private static boolean isDriveAction(String action) {
        return action != null && action.startsWith("DRIVE_") && action.length() <= 64;
    }

    private static int findRunningStepIndex(JSONArray steps, String action) {
        for (int i = 0; i < steps.length(); i++) {
            JSONObject step = steps.optJSONObject(i);
            if (step != null && "running".equals(step.optString("status")) && action.equals(step.optString("name"))) {
                return i;
            }
        }
        return -1;
    }

    private void clearAwaitingLocked() {
        awaitingCompletionAction = null;
        settledStepIndex = -1;
        settledPriorDone = 0;
    }

    void onProgress(JSONObject event) {
        if (event == null) return;
        String type = event.optString("type");
        if ("tool".equals(type)) {
            String action = event.optString("name");
            if (!isDriveAction(action)) return;
            int priorDone;
            synchronized (this) {
                if (closed || preparing || id != null) return;
                if (awaitingCompletionAction != null) {
                    if (awaitingCompletionAction.equals(action)) return;
                    clearAwaitingLocked();
                }
                priorDone = doneStepCounts.getOrDefault(action, 0);
            }
            begin(action, -1, priorDone);
            return;
        }
        if (!"steps".equals(type)) return;
        JSONArray steps = event.optJSONArray("steps");
        if (steps == null) return;

        Map<String, Integer> currentDoneCounts = new HashMap<>();
        for (int i = 0; i < steps.length(); i++) {
            JSONObject step = steps.optJSONObject(i);
            if (step == null) continue;
            String name = step.optString("name");
            if (!isDriveAction(name)) continue;
            if (!"running".equals(step.optString("status"))) {
                currentDoneCounts.merge(name, 1, Integer::sum);
            }
        }

        String nextAction = null;
        int nextStepIndex = -1;
        int nextPriorDone = 0;
        synchronized (this) {
            if (closed) return;
            doneStepCounts.clear();
            doneStepCounts.putAll(currentDoneCounts);

            if ((preparing || id != null) && activeStepIndex < 0 && activeAction != null) {
                int runningIdx = findRunningStepIndex(steps, activeAction);
                if (runningIdx >= 0) activeStepIndex = runningIdx;
                return;
            }
            if (preparing || id != null) return;

            if (awaitingCompletionAction != null) {
                if (settledStepIndex >= 0) {
                    JSONObject settled = settledStepIndex < steps.length() ? steps.optJSONObject(settledStepIndex) : null;
                    boolean stillRunning = settled != null
                        && awaitingCompletionAction.equals(settled.optString("name"))
                        && "running".equals(settled.optString("status"));
                    if (!stillRunning) {
                        clearAwaitingLocked();
                    }
                } else {
                    int doneNow = currentDoneCounts.getOrDefault(awaitingCompletionAction, 0);
                    if (doneNow > settledPriorDone) {
                        clearAwaitingLocked();
                    } else {
                        int runningIdx = findRunningStepIndex(steps, awaitingCompletionAction);
                        if (runningIdx >= 0) {
                            settledStepIndex = runningIdx;
                        } else {
                            clearAwaitingLocked();
                        }
                    }
                }
            }

            for (int i = 0; i < steps.length(); i++) {
                JSONObject step = steps.optJSONObject(i);
                if (step == null || !"running".equals(step.optString("status"))) continue;
                String name = step.optString("name");
                if (!isDriveAction(name)) continue;
                if (awaitingCompletionAction != null && i == settledStepIndex) continue;
                nextAction = name;
                nextStepIndex = i;
                nextPriorDone = currentDoneCounts.getOrDefault(name, 0);
                break;
            }
        }
        if (nextAction != null) {
            begin(nextAction, nextStepIndex, nextPriorDone);
        }
    }

    private JSONObject request(String phase, String action) throws JSONException {
        return new JSONObject().put("phase", phase).put("action", action).put("turn", turn).put("room", room);
    }

    private void begin(String action, int stepIndex, int priorDone) {
        if (!isDriveAction(action) || !current.getAsBoolean()) return;
        synchronized (this) {
            if (closed || preparing || id != null || offers >= MAX_REVIEWS_PER_TURN) return;
            preparing = true;
            offers++;
            activeAction = action;
            activeStepIndex = stepIndex;
            activePriorDone = priorDone;
        }
        try {
            byte[] body = request("prepare", action).toString().getBytes(StandardCharsets.UTF_8);
            rpc.request("POST", PATH, body).whenComplete((reply, err) -> {
                if (err != null) {
                    close();
                } else {
                    present(action, stepIndex, priorDone, reply);
                }
            });
        } catch (JSONException | RuntimeException unavailable) {
            close();
        }
    }

    private void present(String action, int stepIndex, int priorDone, AgentChannel.Response response) {
        if (response != null && response.status() == 409) {
            synchronized (this) {
                if (closed) return;
                preparing = false;
                int boundIndex = activeStepIndex >= 0 ? activeStepIndex : stepIndex;
                activeAction = null;
                activeStepIndex = -1;
                activePriorDone = 0;
                awaitingCompletionAction = action;
                settledStepIndex = boundIndex;
                settledPriorDone = priorDone;
            }
            return;
        }
        if (response == null || response.status() != 200 || response.body() == null || response.body().length > 20_000) {
            close();
            return;
        }
        try {
            JSONObject reply = new JSONObject(new String(response.body(), StandardCharsets.UTF_8));
            String raw = reply.getString("card");
            String digest = reply.getString("digest");
            if (raw.getBytes(StandardCharsets.UTF_8).length > 8192 || !AlphaHeadlessDeviceActionClient.sha256Hex(raw).equals(digest)) {
                close();
                return;
            }
            JSONObject card = new JSONObject(raw);
            if (!turn.equals(card.opt("turn")) || !room.equals(card.opt("room")) || !action.equals(card.opt("action"))) {
                close();
                return;
            }
            long expires = card.getLong("expiresAt");
            long remaining = expires - System.currentTimeMillis();
            if (remaining <= 0 || remaining > 60_000) {
                close();
                return;
            }
            String reviewId = "drive:" + UUID.fromString(card.getString("id"));
            String op = action.substring("DRIVE_".length());
            JSONObject params = card.getJSONObject("parameters");
            if (!complete(op, params) || !(card.opt("account") instanceof String account)) {
                close();
                return;
            }
            boolean sharedTrash = "EMPTY_TRASH".equals(op) && params.has("driveId");
            if (sharedTrash ? card.length() != 8 || !Boolean.TRUE.equals(card.opt("canDeleteChildren")) : card.length() != 7) {
                close();
                return;
            }
            boolean show = "SHOW_DRIVE".equals(op);
            if (show ? !account.isEmpty() : account.isBlank() || !text(params, "accountId")) {
                close();
                return;
            }
            String title = show ? "Open Drive?" : titleFor(op, params);
            String detail = show ? "Open the Drive home screen." : describe(account, op, params);
            if (!current.getAsBoolean()) {
                close();
                return;
            }
            synchronized (this) {
                if (closed) return;
                preparing = false;
                id = reviewId;
                presenter.showReview(reviewId, "drive", title, detail, "Approve", "Decline",
                    choice -> decide(reviewId, action, digest, expires, Boolean.TRUE.equals(choice)));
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

    private static String titleFor(String op, JSONObject params) {
        String label = switch (op) {
            case "LIST_FILES" -> "List Drive files";
            case "SEARCH_FILES" -> "Search Drive";
            case "READ_FILE" -> "Read Drive file";
            case "GET_FILE_METADATA" -> "Check Drive file details";
            case "LIST_COMMENTS" -> "List Drive comments";
            case "LIST_PERMISSIONS" -> "Check Drive sharing";
            case "LIST_ACCESS_PROPOSALS" -> "Check Drive access requests";
            case "STORAGE_QUOTA" -> "Check Drive storage";
            case "CREATE_DOC" -> "Create Google Doc";
            case "CREATE_SHEET" -> "Create Google Sheet";
            case "CREATE_SLIDE" -> "Create Google Slides";
            case "CREATE_FOLDER" -> "Create Drive folder";
            case "UPLOAD_FILE" -> "Upload to Drive";
            case "ADD_COMMENT" -> "Add Drive comment";
            case "EDIT_DOC" -> "Edit Google Doc";
            case "EDIT_SLIDE" -> "Edit Google Slides";
            case "EDIT_SHEET" -> "Edit Google Sheet";
            case "RENAME_FILE" -> "Rename Drive file";
            case "MOVE_FILE" -> "Move Drive file";
            case "STAR_FILE" -> Boolean.FALSE.equals(params.opt("starred")) ? "Unstar Drive file" : "Star Drive file";
            case "COPY_FILE" -> "Copy Drive file";
            case "TRASH_FILE" -> "Move Drive file to Trash";
            case "RESTORE_FILE" -> "Restore Drive file";
            case "SHARE_FILE" -> "Share Drive file";
            case "UPDATE_PERMISSION" -> "Change Drive sharing";
            case "REVOKE_PERMISSION" -> "Remove Drive access";
            case "RESOLVE_ACCESS_PROPOSAL" -> "Respond to Drive access request";
            case "DELETE_PERMANENTLY" -> "Delete Drive file permanently";
            case "EMPTY_TRASH" -> "Empty Drive Trash";
            default -> "Drive · " + op.toLowerCase(Locale.ROOT).replace('_', ' ');
        };
        return HIGH_RISK.contains(op) ? "High risk · " + label : label;
    }

    private static String describe(String account, String op, JSONObject params) {
        StringBuilder result = new StringBuilder("Account: ").append(sanitizeInline(account));
        boolean publicLink = "anyone".equals(params.optString("permType")) || Boolean.TRUE.equals(params.opt("publicBadge"));
        if (publicLink) {
            result.append("\nPublic link · anyone with the link");
        } else if ("SHARE_FILE".equals(op) || Boolean.TRUE.equals(params.opt("externalRecipient"))) {
            result.append("\nSharing may give access outside your organization.");
        }
        if ("EMPTY_TRASH".equals(op) || "DELETE_PERMANENTLY".equals(op)) {
            result.append("\nPermanent deletion cannot be undone.");
        }
        boolean createsShortcut = "COPY_FILE".equals(op)
            && "application/vnd.google-apps.shortcut".equals(params.optString("targetMimeType"));
        if (createsShortcut) {
            result.append("\nThis creates a shortcut.");
        }
        Iterator<String> keys = params.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            Object value = params.opt(key);
            if (value == null || JSONObject.NULL.equals(value)) continue;
            if ("accountId".equals(key) || "action".equals(key) || "publicBadge".equals(key)
                || "externalRecipient".equals(key)) continue;
            if ("permType".equals(key) && publicLink) continue;
            if ("targetMimeType".equals(key) && createsShortcut) continue;
            String line = formatParameter(key, value);
            if (!line.isEmpty()) result.append('\n').append(line);
        }
        return result.toString();
    }

    private static String formatParameter(String key, Object value) {
        return switch (key) {
            case "query" -> "Search: " + sanitizeInline(value);
            case "limit" -> value instanceof Number n ? "Limit: up to " + n.intValue() + " items"
                : "Limit: " + sanitizeInline(value);
            case "maxBytes" -> formatByteLimit(value);
            case "title" -> "Title: " + sanitizeInline(value);
            case "name" -> "Name: " + sanitizeInline(value);
            case "fileId" -> "File: " + sanitizeInline(value);
            case "folderId", "parentId" -> "Folder: " + sanitizeInline(value);
            case "driveId" -> "Shared Drive: " + sanitizeInline(value);
            case "targetLabel", "emailAddress" -> "Recipient: " + sanitizeInline(value);
            case "domain" -> "Domain: " + sanitizeInline(value);
            case "permType" -> "Access: " + sanitizeInline(value);
            case "role" -> "Role: " + sanitizeInline(value);
            case "permissionId" -> "Permission: " + sanitizeInline(value);
            case "proposalId" -> "Request: " + sanitizeInline(value);
            case "accept" -> Boolean.TRUE.equals(value) ? "Decision: Approve request" : "Decision: Decline request";
            case "starred" -> Boolean.TRUE.equals(value) ? "Action: Add star" : "Action: Remove star";
            case "range" -> "Range: " + sanitizeInline(value);
            case "content" -> "Comment: " + sanitizeInline(value);
            case "mimeType" -> "Type: " + sanitizeInline(value);
            case "contentBase64" -> value instanceof String s
                ? "Content: ~" + Math.max(0, (s.length() * 3) / 4) + " bytes"
                : "Content: attached";
            case "addParentId" -> "Move to folder: " + sanitizeInline(value);
            case "removeParentId" -> "Remove from folder: " + sanitizeInline(value);
            case "requiredRevisionId" -> "Revision: " + sanitizeInline(value);
            case "operationsJson" -> "Edits: " + sanitizeInline(value);
            case "valuesJson" -> "Values: " + sanitizeInline(value);
            default -> humanizeKey(key) + ": " + sanitizeInline(value);
        };
    }

    private static String formatByteLimit(Object value) {
        if (value instanceof Number n) {
            int bytes = n.intValue();
            if (bytes >= 1024 && bytes % 1024 == 0) return "Read limit: up to " + (bytes / 1024) + " KB";
            return "Read limit: up to " + bytes + " bytes";
        }
        return "Read limit: " + sanitizeInline(value);
    }

    private static String humanizeKey(String key) {
        if (key == null || key.isEmpty()) return "Detail";
        StringBuilder out = new StringBuilder(key.length() + 4);
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c == '_' || c == '-') {
                out.append(' ');
            } else if (i > 0 && Character.isUpperCase(c) && Character.isLowerCase(key.charAt(i - 1))) {
                out.append(' ').append(Character.toLowerCase(c));
            } else {
                out.append(i == 0 ? Character.toUpperCase(c) : c);
            }
        }
        return out.toString().trim();
    }

    private static String sanitizeInline(Object value) {
        String text = String.valueOf(value);
        return text.replace('\r', ' ').replace('\n', ' ').trim();
    }

    private void decide(String expectedId, String action, String digest, long expires, boolean approved) {
        boolean stillValid = current.getAsBoolean() && System.currentTimeMillis() < expires;
        synchronized (this) {
            if (closed || id == null || !id.equals(expectedId)) return;
            id = null;
            if (approved && stillValid) {
                awaitingCompletionAction = activeAction != null ? activeAction : action;
                settledStepIndex = activeStepIndex;
                settledPriorDone = activePriorDone;
            } else {
                closed = true;
                clearAwaitingLocked();
            }
            activeAction = null;
            activeStepIndex = -1;
            activePriorDone = 0;
        }
        if (!stillValid) return;
        try {
            byte[] body = request("decide", action).put("approved", approved).put("digest", digest)
                .toString().getBytes(StandardCharsets.UTF_8);
            rpc.request("POST", PATH, body);
        } catch (JSONException | RuntimeException unavailable) {
            close();
        }
    }

    @Override public synchronized void close() {
        closed = true;
        preparing = false;
        activeAction = null;
        activeStepIndex = -1;
        activePriorDone = 0;
        clearAwaitingLocked();
        if (id != null) presenter.dismissReview(id);
        id = null;
    }
}

package ai.alphacompute.alphaphone.overlay;

import static ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.*;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.AlphaAgentService.Session;
import ai.alphacompute.alphaphone.AlphaMediaEnrollmentPlugin;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.IAlphaControlUpgradeVisit;
import ai.eliza.os.agent.AgentService;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Core-owned Agent Activity / phone-action journal helper for signed Alpha Settings
 * ({@code spec/app/settings/activity.md}). Keeps device-key custody and exact proposal
 * bindings inside Core, exposing only sanitized rows and opaque one-shot references.
 */
public final class AlphaControlActivity {
    static final String ACTION_DECLINE = "decline";
    static final String ACTION_HAPPENED = "happened";
    static final String ACTION_DID_NOT_HAPPEN = "did-not-happen";

    private static final String HASH = "[a-f0-9]{64}";
    private static final long SNAPSHOT_TTL_MS = 60_000L;
    private static final int MAX_ROWS = 64;
    private static final AtomicReference<Snapshot> pending = new AtomicReference<>();

    interface Visit {
        boolean current() throws Exception;
    }

    private record DeviceIdentity(
        String agentId,
        String subjectId,
        String enrollmentId,
        String key,
        List<String> proposalCapabilities
    ) {
        Map<String, Object> proposalHeaders() {
            return Map.of(
                HEADER_DEVICE_ID, agentId,
                HEADER_DEVICE_KEY, key,
                HEADER_DEVICE_CAPABILITIES, String.join(",", proposalCapabilities)
            );
        }
    }

    private record RowBinding(
        String id,
        String digest,
        String state,
        String attemptId,
        String expiresAt,
        boolean declinable,
        boolean unsettled
    ) {}

    private record Snapshot(
        Object visit,
        Session owner,
        String enrollmentId,
        long expiresAtElapsedMs,
        Map<String, RowBinding> rows
    ) {}

    record ActivityRow(
        String ref,
        String title,
        String detail,
        String outcome,
        boolean declinable,
        boolean unsettled
    ) {
        JSONObject toJson() throws Exception {
            return new JSONObject()
                .put("ref", ref)
                .put("title", title)
                .put("detail", detail)
                .put("outcome", outcome)
                .put("declinable", declinable)
                .put("unsettled", unsettled);
        }
    }

    record DecisionResult(boolean confirmed, List<ActivityRow> rows) {}

    private final Rpc rpc;
    private final KeyProvider existing;
    private final LongSupplier clock;
    private final Supplier<Instant> wallClock;
    private final Visit visit;
    private final Session owner;
    private final Runnable onSettled;

    AlphaControlActivity(
        Rpc rpc,
        KeyProvider existing,
        LongSupplier clock,
        Supplier<Instant> wallClock,
        Visit visit,
        Session owner,
        Runnable onSettled
    ) {
        this.rpc = rpc;
        this.existing = existing;
        this.clock = clock;
        this.wallClock = wallClock;
        this.visit = visit;
        this.owner = owner;
        this.onSettled = onSettled;
    }

    private static AlphaHeadlessDeviceActionClient idle() throws Exception {
        FutureTask<AlphaHeadlessDeviceActionClient> read = new FutureTask<>(AlphaFloatingOverlayController::idleControls);
        if (!new Handler(Looper.getMainLooper()).post(read)) return null;
        try {
            return read.get(1, TimeUnit.SECONDS);
        } finally {
            read.cancel(false);
        }
    }

    public static Bundle request(Context context, String method, Bundle args) {
        boolean isRead = AlphaIpcContract.CONTROL_ACTIVITY_READ.equals(method);
        if (!BuildConfig.ALPHA_CORE_HEADLESS || Looper.myLooper() == Looper.getMainLooper() || args == null
            || (!isRead && !AlphaIpcContract.CONTROL_ACTIVITY_DECIDE.equals(method))) return null;
        try {
            Set<String> expectedKeys = isRead ? Set.of("visit") : Set.of("visit", "ref", "action");
            if (!args.keySet().equals(expectedKeys)) return null;
            var binder = args.getBinder("visit");
            var callback = IAlphaControlUpgradeVisit.Stub.asInterface(binder);
            if (callback == null || !AlphaIpcContract.isInteractiveAndUnlocked(context)) return null;
            var owner = AlphaAgentService.servingSession(context);
            if (owner == null || owner.epoch() <= 0) return null;
            var client = idle();
            if (client == null) return null;
            Visit visit = () -> binder.isBinderAlive()
                && AlphaIpcContract.isInteractiveAndUnlocked(context)
                && AlphaAgentService.hasCloudCredentials(context)
                && client == idle()
                && owner.equals(AlphaAgentService.servingSession(context))
                && callback.current(owner.epoch());
            Rpc rpc = (verb, path, body, headers) -> AlphaAgentService.requestChecked(
                AgentService.channel(), owner.epoch(), CallerKind.RENDERER, verb, path, body, headers);
            var activity = new AlphaControlActivity(
                rpc,
                slot -> AlphaMediaEnrollmentPlugin.existingKeyForSlot(context, slot),
                SystemClock::elapsedRealtime,
                Instant::now,
                visit,
                owner,
                () -> client.invalidateEnrollmentForEpoch(owner.epoch())
            );
            Bundle result = new Bundle();
            if (isRead) {
                List<ActivityRow> rows = activity.read(binder);
                if (rows == null) return null;
                Snapshot activeSnapshot = pending.get();
                if (activeSnapshot != null && activeSnapshot.visit() == binder) {
                    new Handler(Looper.getMainLooper()).postDelayed(() -> pending.compareAndSet(activeSnapshot, null), SNAPSHOT_TTL_MS);
                }
                result.putBoolean(AlphaIpcContract.PREF_RESULT_OK, true);
                result.putString(AlphaIpcContract.PREF_RESULT_PROPOSALS, encodeRows(rows));
                return result;
            }
            DecisionResult decided = activity.decide(binder, args.getString("ref"), args.getString("action"));
            if (decided == null) return null;
            Snapshot refreshedSnapshot = pending.get();
            if (refreshedSnapshot != null && refreshedSnapshot.visit() == binder) {
                new Handler(Looper.getMainLooper()).postDelayed(() -> pending.compareAndSet(refreshedSnapshot, null), SNAPSHOT_TTL_MS);
            }
            result.putBoolean(AlphaIpcContract.PREF_RESULT_OK, decided.confirmed());
            if (decided.rows() != null) {
                result.putString(AlphaIpcContract.PREF_RESULT_PROPOSALS, encodeRows(decided.rows()));
            }
            return result;
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception unavailable) {
            return null;
        }
    }

    List<ActivityRow> read(Object binder) throws Exception {
        if (!visit.current()) return null;
        DeviceIdentity identity = inspectIdentity();
        if (identity == null || !visit.current()) return null;
        JSONObject body = callJson("GET", ROUTE_PROPOSALS, identity.proposalHeaders(), null);
        if (body == null || !visit.current()) return null;
        JSONArray proposals = body.optJSONArray("proposals");
        if (proposals == null) return null;

        Instant now = wallClock.get();
        List<ActivityRow> unsettledRows = new ArrayList<>();
        List<ActivityRow> pendingRows = new ArrayList<>();
        List<ActivityRow> historyRows = new ArrayList<>();
        Map<String, RowBinding> allBindings = new LinkedHashMap<>();
        Set<String> seenIds = new HashSet<>();

        for (int i = 0; i < proposals.length(); i++) {
            JSONObject item = proposals.optJSONObject(i);
            if (item == null) continue;
            String id = item.optString("id", "").trim();
            if (id.isEmpty() || !seenIds.add(id)) return null;
            JSONObject payload = item.optJSONObject("payload");
            if (payload == null) continue;
            if (payload.has("workflow") && !payload.isNull("workflow")) continue;
            if (!matchesEnrollment(item, payload, identity)) continue;

            String state = item.optString("state", "").trim();
            String digest = item.optString("digest", "").trim();
            String expiresAt = item.optString("expiresAt", "").trim();
            JSONObject execution = item.optJSONObject("execution");
            String attemptId = execution == null ? "" : execution.optString("attemptId", "").trim();

            String outcome = formatOutcome(state, execution);
            if (outcome == null) continue;

            boolean declinable = "pending".equals(state) && digest.matches(HASH) && isUnexpired(expiresAt, now);
            boolean unsettled = ("reconciliation_required".equals(state) || "executing".equals(state))
                && digest.matches(HASH) && !attemptId.isEmpty();

            JSONObject operation = payload.optJSONObject("operation");
            String title = formatTitle(operation);
            String detail = formatDetail(operation);
            String ref = "row-" + UUID.randomUUID();
            if (declinable || unsettled) {
                allBindings.put(ref, new RowBinding(id, digest, state, attemptId, expiresAt, declinable, unsettled));
            }
            ActivityRow row = new ActivityRow(ref, title, detail, outcome, declinable, unsettled);
            if (unsettled) {
                unsettledRows.add(row);
            } else if (declinable) {
                pendingRows.add(row);
            } else {
                historyRows.add(row);
            }
        }
        List<ActivityRow> rows = new ArrayList<>(Math.min(MAX_ROWS, unsettledRows.size() + pendingRows.size() + historyRows.size()));
        Map<String, RowBinding> bindings = new ConcurrentHashMap<>();
        for (List<ActivityRow> bucket : List.of(unsettledRows, pendingRows, historyRows)) {
            for (ActivityRow row : bucket) {
                if (rows.size() >= MAX_ROWS) break;
                rows.add(row);
                RowBinding binding = allBindings.get(row.ref());
                if (binding != null) bindings.put(row.ref(), binding);
            }
            if (rows.size() >= MAX_ROWS) break;
        }
        if (!visit.current()) return null;
        pending.set(new Snapshot(binder, owner, identity.enrollmentId(), clock.getAsLong() + SNAPSHOT_TTL_MS, bindings));
        return List.copyOf(rows);
    }

    DecisionResult decide(Object binder, String ref, String action) throws Exception {
        if (ref == null || ref.isBlank() || action == null) return null;
        boolean isDecline = ACTION_DECLINE.equals(action);
        boolean isHappened = ACTION_HAPPENED.equals(action);
        boolean isDidNotHappen = ACTION_DID_NOT_HAPPEN.equals(action);
        if (!isDecline && !isHappened && !isDidNotHappen) return null;
        if (!visit.current()) return null;

        Snapshot snapshot = pending.get();
        if (snapshot == null || snapshot.visit() != binder || !owner.equals(snapshot.owner())
            || clock.getAsLong() >= snapshot.expiresAtElapsedMs()) {
            return new DecisionResult(false, readQuietly(binder));
        }
        RowBinding binding = snapshot.rows().get(ref);
        if (binding == null || (isDecline && !binding.declinable()) || (!isDecline && !binding.unsettled())) {
            return new DecisionResult(false, readQuietly(binder));
        }

        DeviceIdentity identity = inspectIdentity();
        if (identity == null || !identity.enrollmentId().equals(snapshot.enrollmentId()) || !visit.current()) {
            return new DecisionResult(false, readQuietly(binder));
        }

        JSONObject listed = callJson("GET", ROUTE_PROPOSALS, identity.proposalHeaders(), null);
        JSONArray proposals = listed == null ? null : listed.optJSONArray("proposals");
        JSONObject matched = findExactMatch(proposals, binding, identity);
        if (matched == null || !visit.current() || pending.get() != snapshot) {
            return new DecisionResult(false, readQuietly(binder));
        }
        if (snapshot.rows().remove(ref) == null) {
            return new DecisionResult(false, readQuietly(binder));
        }

        boolean confirmed;
        String encodedId = URLEncoder.encode(binding.id(), StandardCharsets.UTF_8).replace("+", "%20");
        if (isDecline) {
            if (!isUnexpired(binding.expiresAt(), wallClock.get())) {
                confirmed = false;
            } else {
                byte[] body = new JSONObject()
                    .put("digest", binding.digest())
                    .put("decision", "reject")
                    .toString().getBytes(StandardCharsets.UTF_8);
                JSONObject answer = callJson("POST", ROUTE_PROPOSALS + "/" + encodedId + "/decision",
                    identity.proposalHeaders(), body);
                confirmed = answer != null
                    && binding.digest().equals(answer.optString("digest", "").trim())
                    && "rejected".equals(proposalState(answer));
            }
        } else {
            boolean readyForReconciliation = "reconciliation_required".equals(binding.state());
            if ("executing".equals(binding.state())) {
                byte[] receiptBody = new JSONObject()
                    .put("digest", binding.digest())
                    .put("attemptId", binding.attemptId())
                    .put("receipt", new JSONObject()
                        .put("outcome", "unknown")
                        .put("operationId", binding.id())
                        .put("code", "owner_review"))
                    .toString().getBytes(StandardCharsets.UTF_8);
                JSONObject receiptAnswer = callJson("POST", ROUTE_PROPOSALS + "/" + encodedId + "/receipt",
                    identity.proposalHeaders(), receiptBody);
                readyForReconciliation = receiptAnswer != null
                    && binding.digest().equals(receiptAnswer.optString("digest", "").trim())
                    && "reconciliation_required".equals(proposalState(receiptAnswer));
            }
            if (!readyForReconciliation || !visit.current()) {
                confirmed = false;
            } else {
                String review = isHappened ? "applied" : "not_applied";
                byte[] reconcileBody = new JSONObject()
                    .put("digest", binding.digest())
                    .put("attemptId", binding.attemptId())
                    .put("review", review)
                    .toString().getBytes(StandardCharsets.UTF_8);
                JSONObject answer = callJson("POST", ROUTE_PROPOSALS + "/" + encodedId + "/reconciliation",
                    identity.proposalHeaders(), reconcileBody);
                confirmed = answer != null
                    && binding.digest().equals(answer.optString("digest", "").trim())
                    && "done".equals(proposalState(answer))
                    && review.equals(reconciliationReview(answer));
            }
        }

        if (confirmed && onSettled != null) {
            onSettled.run();
        }
        return new DecisionResult(confirmed, readQuietly(binder));
    }

    private List<ActivityRow> readQuietly(Object binder) {
        try {
            return read(binder);
        } catch (Exception ignored) {
            return null;
        }
    }

    private DeviceIdentity inspectIdentity() throws Exception {
        JSONObject offeredJson = callJson("GET", ROUTE_CAPABILITIES, Map.of(), null);
        if (offeredJson == null || !Integer.valueOf(1).equals(offeredJson.opt("protocol"))
            || !(offeredJson.opt("agentId") instanceof String agentId) || agentId.isBlank()
            || !(offeredJson.opt("identityId") instanceof String subjectId) || subjectId.isBlank()
            || !(offeredJson.opt("deviceActions") instanceof JSONObject actions)
            || !Integer.valueOf(1).equals(actions.opt("protocol"))) return null;
        List<String> offered = parseDistinctNames(actions.optJSONArray("capabilities"));
        if (offered == null || offered.isEmpty()) return null;
        List<String> proposalCapabilities = admittedProposalCapabilities(offered);
        if (proposalCapabilities.isEmpty()) return null;
        String key = existing.keyForSlot(slotForDevice(agentId));
        if (key == null || !key.matches(HASH)) return null;
        JSONObject context = callJson("GET", ROUTE_CONTEXT,
            Map.of(HEADER_DEVICE_ID, agentId, HEADER_DEVICE_KEY, key), null);
        if (context == null || !agentId.equals(context.opt("agentId"))
            || !agentId.equals(context.opt("installationId"))
            || !subjectId.equals(context.opt("subjectUserId"))
            || !(context.opt("enrollmentId") instanceof String enrollmentId)
            || !enrollmentId.matches(HASH)) return null;
        return new DeviceIdentity(agentId, subjectId, enrollmentId, key, proposalCapabilities);
    }

    private static JSONObject findExactMatch(JSONArray proposals, RowBinding binding, DeviceIdentity identity) {
        if (proposals == null) return null;
        JSONObject matched = null;
        for (int i = 0; i < proposals.length(); i++) {
            JSONObject item = proposals.optJSONObject(i);
            if (item == null) continue;
            if (!binding.id().equals(item.optString("id", "").trim())) continue;
            if (matched != null) return null;
            matched = item;
        }
        if (matched == null) return null;
        JSONObject payload = matched.optJSONObject("payload");
        if (payload == null || (payload.has("workflow") && !payload.isNull("workflow"))) return null;
        if (!matchesEnrollment(matched, payload, identity)) return null;
        if (!binding.digest().equals(matched.optString("digest", "").trim())) return null;
        if (!binding.state().equals(matched.optString("state", "").trim())) return null;
        if (!binding.expiresAt().equals(matched.optString("expiresAt", "").trim())) return null;
        JSONObject execution = matched.optJSONObject("execution");
        String attemptId = execution == null ? "" : execution.optString("attemptId", "").trim();
        if (!binding.attemptId().equals(attemptId)) return null;
        return matched;
    }

    private static boolean matchesEnrollment(JSONObject item, JSONObject payload, DeviceIdentity identity) {
        return identity.agentId().equals(item.optString("agentId", "").trim())
            && identity.agentId().equals(payload.optString("installationId", "").trim())
            && identity.enrollmentId().equals(payload.optString("enrollmentId", "").trim());
    }

    private static boolean isUnexpired(String expiresAt, Instant now) {
        if (expiresAt == null || expiresAt.isBlank() || now == null) return false;
        try {
            return Instant.parse(expiresAt).isAfter(now);
        } catch (Exception invalid) {
            return false;
        }
    }

    private static String proposalState(JSONObject answer) {
        JSONObject proposal = answer == null ? null : answer.optJSONObject("proposal");
        return proposal == null ? "" : proposal.optString("state", "").trim();
    }

    private static String reconciliationReview(JSONObject answer) {
        JSONObject proposal = answer == null ? null : answer.optJSONObject("proposal");
        JSONObject execution = proposal == null ? null : proposal.optJSONObject("execution");
        JSONObject reconciliation = execution == null ? null : execution.optJSONObject("reconciliation");
        return reconciliation == null ? "" : reconciliation.optString("review", "").trim();
    }

    private static String formatOutcome(String state, JSONObject execution) {
        return switch (state) {
            case "pending" -> "Waiting for approval";
            case "approved" -> "Approved";
            case "rejected" -> "Declined";
            case "expired" -> "Expired";
            case "executing" -> "Outcome still pending";
            case "reconciliation_required" -> "Needs confirmation";
            case "done" -> {
                JSONObject reconciliation = execution == null ? null : execution.optJSONObject("reconciliation");
                String review = reconciliation == null ? "" : reconciliation.optString("review", "").trim();
                if ("applied".equals(review)) yield "Confirmed happened";
                if ("not_applied".equals(review)) yield "Confirmed didn’t happen";
                if ("unresolved".equals(review)) yield "Unresolved";
                JSONObject receipt = execution == null ? null : execution.optJSONObject("providerReceipt");
                String outcome = receipt == null ? "" : receipt.optString("outcome", "").trim();
                yield "failed".equals(outcome) ? "Did not run" : "Finished";
            }
            default -> null;
        };
    }

    private static String formatTitle(JSONObject operation) {
        if (operation == null) return "Phone action";
        String type = operation.optString("type", "").trim().toLowerCase(Locale.ROOT);
        return switch (type) {
            case "system_appearance" -> "Change appearance";
            case "system_text_size" -> "Change text size";
            case "system_volume" -> "Adjust volume";
            case "notes_folder_create" -> "Create Notes folder";
            case "files_open" -> "Open file";
            case "files_folder_create" -> "Create Files folder";
            case "files_filter" -> "Filter files";
            case "screen_press" -> "Tap screen control";
            case "screen_fill" -> "Fill screen field";
            case "sms_compose", "sms_send" -> "Message";
            case "phone_call", "phone_dial" -> "Phone call";
            case "contact_show" -> "Show contact";
            case "contact_create" -> "Create contact";
            case "contact_update" -> "Update contact";
            case "contact_delete" -> "Delete contact";
            case "calendar_create_local", "calendar_edit_local", "calendar_delete_local" -> "Calendar change";
            case "camera_capture_photo" -> "Take photo";
            case "photos_open", "photos_filter" -> "Photos";
            case "browser_navigate", "browser_search", "browser_tab_new", "browser_tab_switch",
                "browser_tab_close", "browser_tabs_show", "browser_history", "browser_find" -> "Browser action";
            default -> "Phone action";
        };
    }

    private static String formatDetail(JSONObject operation) {
        if (operation == null) return "";
        for (String key : new String[] { "label", "name", "title", "theme", "stream", "change", "appearance", "mode", "query" }) {
            Object raw = operation.opt(key);
            if (!(raw instanceof String value)) continue;
            String trimmed = value.trim();
            if (!trimmed.isEmpty()) {
                String clean = trimmed.replaceAll("[\\p{Cc}\\p{Zl}\\p{Zp}]+", " ").trim();
                return clean.length() > 80 ? clean.substring(0, 79) + "…" : clean;
            }
        }
        return "";
    }

    private static List<String> parseDistinctNames(JSONArray array) {
        if (array == null) return null;
        List<String> names = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) {
            if (!(array.opt(i) instanceof String name) || name.isBlank() || names.contains(name)) return null;
            names.add(name);
        }
        return List.copyOf(names);
    }

    private static String encodeRows(List<ActivityRow> rows) throws Exception {
        JSONArray array = new JSONArray();
        for (ActivityRow row : rows) {
            array.put(row.toJson());
        }
        return array.toString();
    }

    private JSONObject callJson(String method, String route, Map<String, Object> headers, byte[] body) throws Exception {
        var response = rpc.request(method, route, body, headers);
        try {
            var reply = response.get(4, TimeUnit.SECONDS);
            return reply != null && reply.status() == 200 && reply.body() != null
                ? new JSONObject(new String(reply.body(), StandardCharsets.UTF_8)) : null;
        } finally {
            response.cancel(false);
        }
    }
}

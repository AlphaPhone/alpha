package ai.alphacompute.alphaphone.overlay;

import static ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.*;
import static org.junit.Assert.*;

import ai.alphacompute.alphaphone.AlphaAgentService.Session;
import ai.eliza.os.agent.AgentChannel;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public final class AlphaControlActivityTest implements AlphaControlActivity.Visit {
    private static final String KEY = "a".repeat(64);
    private static final String ENROLLMENT = "b".repeat(64);
    private static final String DIGEST_1 = "1".repeat(64);
    private static final String DIGEST_2 = "2".repeat(64);
    private static final String DIGEST_3 = "3".repeat(64);
    private static final Instant NOW = Instant.parse("2026-12-15T10:00:00Z");

    private final Object binder = new Object();
    private final List<String> calls = new ArrayList<>();
    private final List<String> bodies = new ArrayList<>();
    private final List<Map<String, Object>> sentHeaders = new ArrayList<>();
    private final AtomicInteger settledCallbacks = new AtomicInteger();

    private List<String> offered = List.of(CAP_SYSTEM_CONTROLS_V1, CAP_NOTES_ORGANIZE_V1, CAP_FILES_BROWSER_V1);
    private List<JSONObject> proposals = new ArrayList<>();
    private long elapsedMs = 1_000L;
    private Instant wallNow = NOW;
    private boolean current = true;

    @Override public boolean current() { return current; }

    private AlphaControlActivity activity(long epoch) {
        return new AlphaControlActivity(
            this::serve,
            slot -> {
                assertEquals(slotForDevice("agent"), slot);
                return KEY;
            },
            () -> elapsedMs,
            () -> wallNow,
            this,
            new Session(epoch, "owner"),
            settledCallbacks::incrementAndGet
        );
    }

    private JSONObject proposal(
        String id,
        String digest,
        String state,
        String attemptId,
        String expiresAt,
        String enrollmentId,
        JSONObject operation,
        boolean workflow
    ) throws Exception {
        JSONObject payload = new JSONObject()
            .put("action", "device_action")
            .put("version", 1)
            .put("installationId", "agent")
            .put("enrollmentId", enrollmentId)
            .put("operation", operation);
        if (workflow) payload.put("workflow", new JSONObject().put("id", "wf-1"));
        JSONObject row = new JSONObject()
            .put("id", id)
            .put("agentId", "agent")
            .put("digest", digest)
            .put("state", state)
            .put("expiresAt", expiresAt)
            .put("payload", payload);
        if (attemptId != null) {
            row.put("execution", new JSONObject().put("attemptId", attemptId));
        }
        return row;
    }

    private CompletableFuture<AgentChannel.Response> serve(
        String method, String path, byte[] bytes, Map<String, Object> headers
    ) {
        try {
            calls.add(method + " " + path);
            sentHeaders.add(headers);
            String bodyText = bytes == null ? "" : new String(bytes, StandardCharsets.UTF_8);
            bodies.add(bodyText);
            if ("GET".equals(method) && ROUTE_CAPABILITIES.equals(path)) {
                JSONObject out = new JSONObject()
                    .put("protocol", 1)
                    .put("agentId", "agent")
                    .put("identityId", "subject-1")
                    .put("deviceActions", new JSONObject().put("protocol", 1).put("capabilities", new JSONArray(offered)));
                return ok(out);
            }
            if ("GET".equals(method) && ROUTE_CONTEXT.equals(path)) {
                JSONObject out = new JSONObject()
                    .put("agentId", "agent")
                    .put("installationId", "agent")
                    .put("subjectUserId", "subject-1")
                    .put("enrollmentId", ENROLLMENT);
                return ok(out);
            }
            if ("GET".equals(method) && ROUTE_PROPOSALS.equals(path)) {
                String capHeader = String.valueOf(headers.get(HEADER_DEVICE_CAPABILITIES));
                List<String> caps = List.of(capHeader.split(","));
                if (caps.contains("reminders.local-record.v1") && caps.contains("reminders.local-record.v2")) {
                    return ok(new JSONObject().put("proposals", new JSONArray()));
                }
                List<String> expectedCaps = offered.stream()
                    .filter(c -> !(offered.contains("reminders.local-record.v2") && "reminders.local-record.v1".equals(c)))
                    .toList();
                assertEquals(String.join(",", expectedCaps), capHeader);
                JSONArray array = new JSONArray();
                for (JSONObject item : proposals) array.put(new JSONObject(item.toString()));
                return ok(new JSONObject().put("proposals", array));
            }
            if ("POST".equals(method) && path.endsWith("/decision")) {
                String capHeader = String.valueOf(headers.get(HEADER_DEVICE_CAPABILITIES));
                List<String> caps = List.of(capHeader.split(","));
                if (caps.contains("reminders.local-record.v1") && caps.contains("reminders.local-record.v2")) {
                    return status(409, new JSONObject().put("error", "proposal_scope_refused"));
                }
                JSONObject req = new JSONObject(bodyText);
                String id = path.substring((ROUTE_PROPOSALS + "/").length(), path.length() - "/decision".length());
                JSONObject row = findRow(id);
                if (row == null || !req.getString("digest").equals(row.getString("digest"))
                    || !"reject".equals(req.getString("decision"))) {
                    return status(409, new JSONObject().put("error", "decision_refused"));
                }
                row.put("state", "rejected");
                return ok(new JSONObject().put("digest", row.getString("digest")).put("proposal", new JSONObject(row.toString())));
            }
            if ("POST".equals(method) && path.endsWith("/receipt")) {
                String capHeader = String.valueOf(headers.get(HEADER_DEVICE_CAPABILITIES));
                List<String> caps = List.of(capHeader.split(","));
                if (caps.contains("reminders.local-record.v1") && caps.contains("reminders.local-record.v2")) {
                    return status(409, new JSONObject().put("error", "proposal_scope_refused"));
                }
                JSONObject req = new JSONObject(bodyText);
                String id = path.substring((ROUTE_PROPOSALS + "/").length(), path.length() - "/receipt".length());
                JSONObject row = findRow(id);
                if (row == null || !req.getString("digest").equals(row.getString("digest"))
                    || !"executing".equals(row.getString("state"))) {
                    return status(409, new JSONObject().put("error", "receipt_refused"));
                }
                JSONObject receipt = req.getJSONObject("receipt");
                assertEquals("unknown", receipt.getString("outcome"));
                assertEquals(id, receipt.getString("operationId"));
                assertEquals("owner_review", receipt.getString("code"));
                row.put("state", "reconciliation_required");
                row.getJSONObject("execution").put("providerReceipt", receipt);
                return ok(new JSONObject().put("digest", row.getString("digest")).put("proposal", new JSONObject(row.toString())));
            }
            if ("POST".equals(method) && path.endsWith("/reconciliation")) {
                String capHeader = String.valueOf(headers.get(HEADER_DEVICE_CAPABILITIES));
                List<String> caps = List.of(capHeader.split(","));
                if (caps.contains("reminders.local-record.v1") && caps.contains("reminders.local-record.v2")) {
                    return status(409, new JSONObject().put("error", "proposal_scope_refused"));
                }
                JSONObject req = new JSONObject(bodyText);
                String id = path.substring((ROUTE_PROPOSALS + "/").length(), path.length() - "/reconciliation".length());
                JSONObject row = findRow(id);
                if (row == null || !req.getString("digest").equals(row.getString("digest"))
                    || !"reconciliation_required".equals(row.getString("state"))) {
                    return status(409, new JSONObject().put("error", "reconciliation_refused"));
                }
                String review = req.getString("review");
                row.put("state", "done");
                row.getJSONObject("execution").put("reconciliation", new JSONObject().put("review", review));
                return ok(new JSONObject().put("digest", row.getString("digest")).put("proposal", new JSONObject(row.toString())));
            }
            return status(404, new JSONObject().put("error", "not_found"));
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
    }

    private JSONObject findRow(String id) {
        for (JSONObject row : proposals) {
            if (id.equals(row.optString("id"))) return row;
        }
        return null;
    }

    private static CompletableFuture<AgentChannel.Response> ok(JSONObject json) {
        return status(200, json);
    }

    private static CompletableFuture<AgentChannel.Response> status(int code, JSONObject json) {
        return CompletableFuture.completedFuture(
            new AgentChannel.Response(code, json.toString().getBytes(StandardCharsets.UTF_8))
        );
    }

    @Test public void readsProposalsPrioritizingUnsettledAndFilteringWorkflowsAndOtherEnrollments() throws Exception {
        for (int i = 0; i < 70; i++) {
            proposals.add(proposal("done-" + i, DIGEST_1, "done", "att-" + i,
                "2026-12-15T10:05:00Z", ENROLLMENT, new JSONObject().put("type", "system_appearance").put("theme", "dark"), false));
        }
        proposals.add(proposal("wf-row", DIGEST_2, "reconciliation_required", "att-wf",
            "2026-12-15T10:05:00Z", ENROLLMENT, new JSONObject().put("type", "system_appearance"), true));
        proposals.add(proposal("other-enroll", DIGEST_2, "reconciliation_required", "att-other",
            "2026-12-15T10:05:00Z", "f".repeat(64), new JSONObject().put("type", "system_appearance"), false));
        proposals.add(proposal("stuck-1", DIGEST_3, "reconciliation_required", "att-stuck",
            "2026-12-15T10:05:00Z", ENROLLMENT, new JSONObject().put("type", "system_appearance").put("theme", "light"), false));

        var rows = activity(1L).read(binder);
        assertNotNull(rows);
        assertEquals(64, rows.size());
        assertTrue(rows.get(0).unsettled());
        assertEquals("Change appearance", rows.get(0).title());
        assertEquals("light", rows.get(0).detail());
        assertEquals("Needs confirmation", rows.get(0).outcome());
        for (var row : rows) {
            assertFalse(row.ref().contains("stuck-1"));
        }
    }

    @Test public void declinesPendingAndReconcilesReconciliationRequiredAndExecutingRows() throws Exception {
        proposals.add(proposal("p-pending", DIGEST_1, "pending", null,
            "2026-12-15T10:15:00Z", ENROLLMENT, new JSONObject().put("type", "notes_folder_create").put("name", "Taxes"), false));
        proposals.add(proposal("p-recon", DIGEST_2, "reconciliation_required", "att-2",
            "2026-12-15T10:15:00Z", ENROLLMENT, new JSONObject().put("type", "system_volume").put("stream", "media"), false));
        proposals.add(proposal("p-exec", DIGEST_3, "executing", "att-3",
            "2026-12-15T10:15:00Z", ENROLLMENT, new JSONObject().put("type", "system_text_size").put("change", "larger"), false));

        var act = activity(7L);
        var rows = act.read(binder);
        assertNotNull(rows);
        assertEquals(3, rows.size());
        assertTrue(rows.get(0).unsettled());
        assertTrue(rows.get(1).unsettled());
        assertTrue(rows.get(2).declinable());

        // Reconcile reconciliation_required -> did-not-happen
        var res1 = act.decide(binder, rows.get(0).ref(), AlphaControlActivity.ACTION_DID_NOT_HAPPEN);
        assertNotNull(res1);
        assertTrue(res1.confirmed());
        assertEquals(1, settledCallbacks.get());
        assertEquals("done", findRow("p-recon").getString("state"));
        assertEquals("not_applied", findRow("p-recon").getJSONObject("execution").getJSONObject("reconciliation").getString("review"));

        // Reconcile executing -> posts receipt(unknown, owner_review) then reconciliation(applied)
        var execRow = res1.rows().stream().filter(AlphaControlActivity.ActivityRow::unsettled).findFirst().orElseThrow();
        var res2 = act.decide(binder, execRow.ref(), AlphaControlActivity.ACTION_HAPPENED);
        assertNotNull(res2);
        assertTrue(res2.confirmed());
        assertEquals(2, settledCallbacks.get());
        assertTrue(calls.contains("POST " + ROUTE_PROPOSALS + "/p-exec/receipt"));
        assertTrue(calls.contains("POST " + ROUTE_PROPOSALS + "/p-exec/reconciliation"));
        assertEquals("done", findRow("p-exec").getString("state"));
        assertEquals("applied", findRow("p-exec").getJSONObject("execution").getJSONObject("reconciliation").getString("review"));

        // Decline pending
        var pendingRow = res2.rows().stream().filter(AlphaControlActivity.ActivityRow::declinable).findFirst().orElseThrow();
        var res3 = act.decide(binder, pendingRow.ref(), AlphaControlActivity.ACTION_DECLINE);
        assertNotNull(res3);
        assertTrue(res3.confirmed());
        assertEquals(3, settledCallbacks.get());
        assertEquals("rejected", findRow("p-pending").getString("state"));
        assertTrue(res3.rows().stream().noneMatch(r -> r.declinable() || r.unsettled()));
    }

    @Test public void toctouDigestChangeExpiredSnapshotWrongBinderAndReplayAreRefused() throws Exception {
        proposals.add(proposal("p-recon", DIGEST_1, "reconciliation_required", "att-1",
            "2026-12-15T10:15:00Z", ENROLLMENT, new JSONObject().put("type", "system_appearance").put("theme", "dark"), false));

        var act = activity(5L);
        var rows = act.read(binder);
        String ref = rows.get(0).ref();

        // Wrong binder
        var wrongBinder = act.decide(new Object(), ref, AlphaControlActivity.ACTION_DID_NOT_HAPPEN);
        assertNotNull(wrongBinder);
        assertFalse(wrongBinder.confirmed());

        // Digest changed before confirm
        rows = act.read(binder);
        ref = rows.get(0).ref();
        findRow("p-recon").put("digest", DIGEST_2);
        var changed = act.decide(binder, ref, AlphaControlActivity.ACTION_DID_NOT_HAPPEN);
        assertNotNull(changed);
        assertFalse(changed.confirmed());
        assertEquals("reconciliation_required", findRow("p-recon").getString("state"));

        // Snapshot expired (60s TTL)
        rows = act.read(binder);
        ref = rows.get(0).ref();
        elapsedMs += 60_000L;
        var expired = act.decide(binder, ref, AlphaControlActivity.ACTION_DID_NOT_HAPPEN);
        assertNotNull(expired);
        assertFalse(expired.confirmed());
        assertEquals(0, settledCallbacks.get());
    }

    @Test public void duplicateProposalIdsFailClosed() throws Exception {
        proposals.add(proposal("dup-1", DIGEST_1, "done", "att-1",
            "2026-12-15T10:05:00Z", ENROLLMENT, new JSONObject().put("type", "system_appearance"), false));
        proposals.add(proposal("dup-1", DIGEST_2, "done", "att-2",
            "2026-12-15T10:05:00Z", ENROLLMENT, new JSONObject().put("type", "system_appearance"), false));
        assertNull(activity(1L).read(binder));
    }

    @Test public void proposalHeaderOmitsOlderReminderVersionWhenBothAreOfferedByCapabilities() throws Exception {
        offered = List.of(
            "reminders.local-record.v1",
            "reminders.local-record.v2",
            "contacts.show.v1",
            "contacts.write.v1",
            "contacts.write.v2",
            CAP_SYSTEM_CONTROLS_V1,
            CAP_NOTES_ORGANIZE_V1
        );
        proposals.add(proposal("p-contact-upd", DIGEST_1, "reconciliation_required", "att-upd",
            "2026-12-15T10:15:00Z", ENROLLMENT, new JSONObject().put("type", "contact_update").put("query", "Test User"), false));
        proposals.add(proposal("p-contact-show", DIGEST_2, "executing", "att-show",
            "2026-12-15T10:15:00Z", ENROLLMENT, new JSONObject().put("type", "contact_show").put("query", "Test User"), false));

        var act = activity(11L);
        var rows = act.read(binder);
        assertNotNull(rows);
        assertEquals("Phone actions must not silently return empty when server offers both reminder versions", 2, rows.size());
        assertEquals("Update contact", rows.get(0).title());
        assertEquals("Show contact", rows.get(1).title());

        String sentCaps = String.valueOf(sentHeaders.get(sentHeaders.size() - 1).get(HEADER_DEVICE_CAPABILITIES));
        List<String> sentList = List.of(sentCaps.split(","));
        assertTrue(sentList.contains("reminders.local-record.v2"));
        assertFalse("Must satisfy spec oneReminderVersion by omitting v1 when v2 is offered", sentList.contains("reminders.local-record.v1"));

        var res1 = act.decide(binder, rows.get(0).ref(), AlphaControlActivity.ACTION_DID_NOT_HAPPEN);
        assertNotNull(res1);
        assertTrue(res1.confirmed());
        assertEquals("done", findRow("p-contact-upd").getString("state"));

        var secondRow = res1.rows().stream().filter(AlphaControlActivity.ActivityRow::unsettled).findFirst().orElseThrow();
        var res2 = act.decide(binder, secondRow.ref(), AlphaControlActivity.ACTION_DID_NOT_HAPPEN);
        assertNotNull(res2);
        assertTrue(res2.confirmed());
        assertEquals("done", findRow("p-contact-show").getString("state"));

        // When only reminders.local-record.v1 is offered (without v2), retain v1.
        offered = List.of("reminders.local-record.v1", CAP_SYSTEM_CONTROLS_V1);
        var v1OnlyRows = act.read(binder);
        assertNotNull(v1OnlyRows);
        String v1Caps = String.valueOf(sentHeaders.get(sentHeaders.size() - 1).get(HEADER_DEVICE_CAPABILITIES));
        assertTrue(List.of(v1Caps.split(",")).contains("reminders.local-record.v1"));
    }
}

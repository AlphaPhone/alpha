package ai.alphacompute.alphaphone.overlay;

import static ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.*;
import static org.junit.Assert.*;

import ai.alphacompute.alphaphone.AlphaAgentService.Session;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.eliza.os.agent.AgentChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public final class AlphaControlUpgradeTest implements AlphaControlUpgrade.Visit {
    private static final String NOTES = CAP_NOTES_ORGANIZE_V1;
    private static final String SYSTEM = CAP_SYSTEM_CONTROLS_V1;
    private static final String ENROLLMENT = "b".repeat(64);
    private static final String BEFORE = "c".repeat(64);
    private static final String AFTER = "d".repeat(64);
    private final Object binder = new Object();
    private final List<String> paths = new ArrayList<>();
    private String key = "a".repeat(64);
    private List<String> held = List.of(CAP_CALENDAR_DRAFT_V1);
    private List<String> offered = List.of(NOTES, SYSTEM, CAP_SCREEN_CONTROL_V1);
    private String revision = BEFORE;
    private String subject = "fixture";
    private String scope = "e".repeat(64);
    private long now = 100;
    private boolean current = true;
    private boolean allow = true;
    private boolean leaveOnClaim;
    private boolean skipReadback;
    private boolean loseResponse;
    private boolean busy;
    private String conflictError;
    private boolean leaveOnConflict;
    private AlphaHeadlessDeviceActionClient client;
    private boolean installed = true;
    private boolean supported = true;
    private int claims;
    private JSONObject posted;
    private Map<String, Object> sent;
    private boolean reviewedNotes;
    private boolean reviewedSystem;

    @Override public boolean current() { return current; }
    @Override public boolean claim(boolean notes, boolean system) {
        claims++;
        reviewedNotes = notes;
        reviewedSystem = system;
        if (leaveOnClaim) current = false;
        return allow;
    }

    private JSONObject context() throws Exception {
        return new JSONObject().put("agentId", "agent").put("installationId", "agent")
            .put("subjectUserId", subject).put("enrollmentId", ENROLLMENT).put("scope", scope)
            .put("registrationRevision", revision).put("registeredCapabilities", new JSONArray(held));
    }

    private CompletableFuture<AgentChannel.Response> request(String method, String path, byte[] bytes, Map<String, Object> headers) {
        try {
            return serve(method, path, bytes, headers);
        } catch (Exception malformed) {
            throw new AssertionError(malformed);
        }
    }

    private CompletableFuture<AgentChannel.Response> serve(String method, String path, byte[] bytes,
        Map<String, Object> headers) throws Exception {
        paths.add(path);
        JSONObject reply;
        if (path.equals(ROUTE_CAPABILITIES)) {
            assertTrue(headers.isEmpty());
            reply = new JSONObject().put("agentId", "agent").put("identityId", "fixture").put("protocol", 1)
                .put("deviceActions", new JSONObject().put("protocol", 1).put("capabilities", new JSONArray(offered)));
        } else if (path.equals(ROUTE_CONTEXT)) {
            assertEquals(Map.of(HEADER_DEVICE_ID, "agent", HEADER_DEVICE_KEY, key,
                "x-eliza-device-context", "registered-capabilities-v1"), headers);
            reply = context();
        } else {
            assertEquals(AlphaIpcContract.CONTROL_UPGRADE_ROUTE, path);
            assertEquals("POST", method);
            assertEquals(1, claims);
            assertNull(posted);
            posted = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
            sent = headers;
            if (busy) {
                if (leaveOnConflict) current = false;
                byte[] replyBytes = conflictError == null
                    ? null
                    : new JSONObject().put("error", conflictError).toString().getBytes(StandardCharsets.UTF_8);
                return CompletableFuture.completedFuture(new AgentChannel.Response(409, replyBytes));
            }
            var previous = held;
            held = new ArrayList<>(held);
            var names = posted.getJSONArray("addedCapabilities");
            for (int i = 0; i < names.length(); i++) held.add(names.getString(i));
            revision = AFTER;
            reply = context();
            if (skipReadback) held = previous;
            if (loseResponse) return CompletableFuture.completedFuture(null);
            return response(reply);
        }
        assertEquals("GET", method);
        assertNull(bytes);
        return response(reply);
    }

    private CompletableFuture<AgentChannel.Response> response(JSONObject response) {
        return CompletableFuture.completedFuture(new AgentChannel.Response(200, response.toString().getBytes(StandardCharsets.UTF_8)));
    }

    private AlphaControlUpgrade flow(long epoch) {
        var actions = new DeviceActionExecutor() {
            @Override public boolean isAppInstalled(String app) { return installed && "notes".equals(app); }
            @Override public boolean supportsSystemControls() { return supported; }
            @Override public boolean openComposeDraft(String phone, String name, String body) { throw new AssertionError(); }
        };
        client = new AlphaHeadlessDeviceActionClient(slot -> key, ignored -> null, actions, null);
        return new AlphaControlUpgrade(this::request, slot -> {
            assertEquals(slotForDevice("agent"), slot);
            return key;
        }, names -> client.reviewableControlAdditions(epoch, names), () -> now, this, new Session(epoch, "owner"));
    }

    @Test public void reviewingAnExistingPhonePreservesTheEnrollmentUsedByOtherReads() throws Exception {
        var review = flow(7);
        var active = client.ensureEnrolled((method, path, body, headers) -> {
            if (ROUTE_CONTEXT.equals(path)) {
                try { return response(context()); } catch (Exception e) { throw new AssertionError(e); }
            }
            return request(method, path, body, headers);
        }, 7L);
        assertNotNull(active);
        assertTrue(active.capabilities().containsAll(List.of(NOTES, SYSTEM)));
        var ticket = review.prepare(binder);
        assertNotNull(ticket);
        assertTrue(ticket.notes() && ticket.system());
        assertEquals(ENROLLMENT, review.confirm(binder, ticket.token()));
        var after = client.ensureEnrolled((method, path, body, headers) -> {
            throw new AssertionError("The same enrollment must not be replaced.");
        }, 7L);
        assertSame(active, after);
        assertEquals(List.of(CAP_CALENDAR_DRAFT_V1, NOTES, SYSTEM), held);
    }

    @Test public void aNewlyInstalledAppWaitsUntilThePhoneNegotiatesSupport() throws Exception {
        installed = false;
        var review = flow(7);
        var active = client.ensureEnrolled((method, path, body, headers) -> {
            if (ROUTE_CONTEXT.equals(path)) {
                try { return response(context()); } catch (Exception e) { throw new AssertionError(e); }
            }
            return request(method, path, body, headers);
        }, 7L);
        assertNotNull(active);
        assertFalse(active.capabilities().contains(NOTES));
        installed = true;
        var ticket = review.prepare(binder);
        assertNotNull(ticket);
        assertFalse(ticket.notes());
        assertTrue(ticket.system());
        assertEquals(ENROLLMENT, review.confirm(binder, ticket.token()));
        assertFalse(held.contains(NOTES));
    }

    @Test public void genericBridgesKeepOrdinaryContextButNeverThePrivateSelectorOrWrite() throws Exception {
        JSONObject request = new JSONObject().put("path", ROUTE_CONTEXT);
        var headers = new JSONObject().put(HEADER_DEVICE_ID, "fixture");
        request.put("headers", headers);
        assertFalse(AlphaControlUpgrade.reserved(request));
        headers.put("X-eLiza-Device-ConText", "registered-capabilities-v1");
        assertTrue(AlphaControlUpgrade.reserved(request));
        assertTrue(AlphaControlUpgrade.reserved(new JSONObject().put("path", AlphaIpcContract.CONTROL_UPGRADE_ROUTE)));
    }

    @Test public void healthyUnavailableOrUnprovenRegistrationsNeverShowAnOfferOrEnroll() throws Exception {
        var review = flow(7);
        key = null;
        assertNull(review.prepare(binder));
        assertEquals(List.of(ROUTE_CAPABILITIES), paths);
        key = "a".repeat(64);
        revision = null;
        assertNull(review.prepare(binder));
        revision = "invalid";
        assertNull(review.prepare(binder));
        revision = BEFORE;
        subject = "another";
        assertNull(review.prepare(binder));
        subject = "fixture";
        held = List.of(NOTES, NOTES);
        assertNull(review.prepare(binder));
        held = List.of(SYSTEM, NOTES);
        assertNull(review.prepare(binder));
        held = List.of();
        installed = supported = false;
        assertNull(review.prepare(binder));
        installed = supported = true;
        offered = List.of(CAP_SCREEN_CONTROL_V1);
        assertNull(review.prepare(binder));
        assertNull(posted);
    }

    @Test public void onlyTheMissingLocallySupportedSubsetIsSentAndReadBack() throws Exception {
        held = List.of(NOTES);
        var review = flow(7);
        var ticket = review.prepare(binder);
        assertFalse(ticket.notes());
        assertTrue(ticket.system());
        assertNull(review.confirm(new Object(), ticket.token()));
        assertNull(review.confirm(binder, "wrong"));
        assertEquals(ENROLLMENT, review.confirm(binder, ticket.token()));
        assertFalse(reviewedNotes);
        assertTrue(reviewedSystem);
        assertEquals(Map.of(HEADER_DEVICE_ID, "agent", HEADER_DEVICE_KEY, key, HEADER_DEVICE_CAPABILITIES, SYSTEM), sent);
        assertEquals(3, posted.length());
        assertEquals(BEFORE, posted.getString("registrationRevision"));
        assertEquals(1, posted.getJSONArray("addedCapabilities").length());
        assertEquals(SYSTEM, posted.getJSONArray("addedCapabilities").getString(0));
        assertTrue(posted.getBoolean("ownerConfirmed"));
        assertNull(review.confirm(binder, ticket.token()));
        assertEquals(List.of(ROUTE_CAPABILITIES, ROUTE_CONTEXT, ROUTE_CAPABILITIES, ROUTE_CONTEXT,
            AlphaIpcContract.CONTROL_UPGRADE_ROUTE, ROUTE_CONTEXT), paths);
    }

    @Test public void changedOwnerVisitEnrollmentOrSupportInvalidatesReview() throws Exception {
        var review = flow(7);
        var ticket = review.prepare(binder);
        assertNull(flow(8).confirm(binder, ticket.token()));
        ticket = review.prepare(binder);
        revision = AFTER;
        assertNull(review.confirm(binder, ticket.token()));
        ticket = review.prepare(binder);
        scope = "f".repeat(64);
        assertNull(review.confirm(binder, ticket.token()));
        ticket = review.prepare(binder);
        installed = false;
        assertNull(review.confirm(binder, ticket.token()));
        ticket = review.prepare(binder);
        now += 60_000;
        assertNull(review.confirm(binder, ticket.token()));
        ticket = review.prepare(binder);
        var next = review.prepare(binder);
        assertNull(review.confirm(binder, ticket.token()));
        current = false;
        assertNull(review.confirm(binder, next.token()));
        assertEquals(0, claims);
        assertNull(posted);
    }

    @Test public void cancellationOrLeavingDuringClaimPreventsSubmission() throws Exception {
        var review = flow(7);
        allow = false;
        var ticket = review.prepare(binder);
        assertNull(review.confirm(binder, ticket.token()));
        allow = true;
        assertNull(review.confirm(binder, ticket.token()));
        ticket = review.prepare(binder);
        leaveOnClaim = true;
        assertNull(review.confirm(binder, ticket.token()));
        assertTrue(reviewedNotes && reviewedSystem);
        assertNull(posted);
    }

    private void assertUnverifiedAndConsumed() throws Exception {
        var review = flow(7);
        var ticket = review.prepare(binder);
        assertNull(review.confirm(binder, ticket.token()));
        assertNotNull(posted);
        assertTrue(reviewedNotes && reviewedSystem);
        assertNull(review.confirm(binder, ticket.token()));
        assertEquals(1, claims);
    }

    @Test public void conflictDoesNotRetry() throws Exception {
        busy = true;
        assertUnverifiedAndConsumed();
    }

    @Test public void structuredConflictErrorsPreserveNoRetryAndDistinguishBusyAndChangedRegistration() throws Exception {
        busy = true;
        conflictError = AlphaControlUpgrade.ERROR_DEVICE_BUSY;
        var review = flow(7);
        var ticket = review.prepare(binder);
        var outcome = review.confirmWithOutcome(binder, ticket.token());
        assertNull(outcome.enrollmentId());
        assertEquals(AlphaControlUpgrade.ERROR_DEVICE_BUSY, outcome.error());
        assertEquals(1, claims);
        var retry = review.confirmWithOutcome(binder, ticket.token());
        assertNull(retry.enrollmentId());
        assertNull(retry.error());

        posted = null;
        claims = 0;
        conflictError = AlphaControlUpgrade.ERROR_REGISTRATION_CHANGED;
        var review2 = flow(7);
        var ticket2 = review2.prepare(binder);
        var outcome2 = review2.confirmWithOutcome(binder, ticket2.token());
        assertNull(outcome2.enrollmentId());
        assertEquals(AlphaControlUpgrade.ERROR_REGISTRATION_CHANGED, outcome2.error());

        posted = null;
        claims = 0;
        conflictError = null;
        var review3 = flow(7);
        var ticket3 = review3.prepare(binder);
        var outcome3 = review3.confirmWithOutcome(binder, ticket3.token());
        assertNull(outcome3.enrollmentId());
        assertEquals(AlphaControlUpgrade.ERROR_CONFLICT, outcome3.error());

        posted = null;
        claims = 0;
        conflictError = AlphaControlUpgrade.ERROR_DEVICE_BUSY;
        leaveOnConflict = true;
        var review4 = flow(7);
        var ticket4 = review4.prepare(binder);
        var outcome4 = review4.confirmWithOutcome(binder, ticket4.token());
        assertNull(outcome4.enrollmentId());
        assertNull(outcome4.error());
    }

    @Test public void lostResponseDoesNotRetry() throws Exception {
        loseResponse = true;
        assertUnverifiedAndConsumed();
    }

    @Test public void receiptWithoutMatchingReadbackIsNotSuccess() throws Exception {
        skipReadback = true;
        assertUnverifiedAndConsumed();
    }
}

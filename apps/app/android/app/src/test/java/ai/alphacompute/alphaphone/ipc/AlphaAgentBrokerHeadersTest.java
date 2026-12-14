package ai.alphacompute.alphaphone.ipc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler;
import ai.alphacompute.alphaphone.headless.AlphaHeadlessWidgetSync.Agenda;
import ai.alphacompute.alphaphone.widget.AlphaCommsWidgetProvider.Source;
import ai.alphacompute.ipc.IAlphaRequestCallback;
import ai.eliza.os.agent.ChannelPolicy;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import ai.eliza.os.agent.ChannelPolicy.Step;
import android.os.ParcelFileDescriptor;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaAgentBrokerHeadersTest {
    @Test public void calendarReplyOptInIsOwnerBoundAndNeverForwarded() throws Exception {
        var session = new ai.alphacompute.alphaphone.AlphaAgentService.Session(7L, "b".repeat(64));
        var headers = new JSONObject().put("X-Alpha-Owner-Scope", session.ownerScope()).put("X-Alpha-Owner-Epoch", "7");
        String assistant = "ai.alphacompute.native.assistant", overlay = "ai.alphacompute.os.overlay";
        var original = AlphaAgentBrokerService.parseRequestHeaders(headers.toString(), session, false);
        assertEquals(null, original.calendarPackage(assistant));
        String optIn = "X-Alpha-Calendar-Completion";
        var parsed = AlphaAgentBrokerService.parseRequestHeaders(headers.put(optIn, "1").toString(), session, false);
        assertEquals(assistant, parsed.calendarPackage(assistant));
        assertEquals(overlay, parsed.calendarPackage(overlay));
        assertEquals(null, parsed.calendarPackage("ai.alphacompute.native.calendar"));
        assertTrue(parsed.headers().isEmpty());
        assertFalse(parsed.calendarOwner(assistant));
        assertFalse(parsed.calendarOwner(overlay));
        var direct = new JSONObject(headers.toString()).put("X-Alpha-Calendar-Owner", "1");
        var owned = AlphaAgentBrokerService.parseRequestHeaders(direct.toString(), session, false);
        assertTrue(owned.calendarOwner(overlay));
        assertTrue(owned.calendarOwner(assistant));
        assertFalse(owned.calendarOwner("ai.alphacompute.native.calendar"));
        assertTrue(owned.headers().isEmpty());
        assertEquals(null, AlphaAgentBrokerService.parseHeaders(direct.put("x-alpha-calendar-owner", "1").toString(), session));
        direct.remove("x-alpha-calendar-owner");
        assertEquals(null, AlphaAgentBrokerService.parseHeaders(direct.put("X-Alpha-Calendar-Owner", true).toString(), session));
        direct.remove(optIn);
        assertEquals(null, AlphaAgentBrokerService.parseHeaders(direct.put("X-Alpha-Calendar-Owner", "1").toString(), session));
        assertEquals(null, AlphaAgentBrokerService.parseHeaders(headers.put("x-alpha-calendar-completion", "1").toString(), session));
        headers.remove("x-alpha-calendar-completion");
        assertEquals(null, AlphaAgentBrokerService.parseHeaders(headers.put(optIn, 1).toString(), session));
        assertEquals(null, AlphaAgentBrokerService.parseHeaders(headers.put(optIn, "1").put("X-Alpha-Owner-Epoch", "6").toString(), session));
        assertEquals(null, AlphaAgentBrokerService.parseHeaders(new JSONObject().put(optIn, "1").toString(), session));
    }

    private static final String VALID_ENROLLMENT_KEY =
        "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    // spec/agent/index.md, "Day, Brief and Comms show only current results and distinguish incomplete reads from an empty list"
    @Test
    public void agendaRefreshTargetsOnlyTheAffectedWidgetsAfterWrites() {
        String events = "/api/lifeops/calendar/events";
        String item = "/api/alpha/reminders/items";
        assertEquals(Agenda.DAY, AlphaAgentBrokerService.changedAgenda("POST", events));
        assertEquals(Agenda.DAY, AlphaAgentBrokerService.changedAgenda("PATCH", events + "/e1/"));
        assertEquals(Agenda.DAY, AlphaAgentBrokerService.changedAgenda("DELETE", events + "/e1?version=v1"));
        assertEquals(Agenda.BRIEF, AlphaAgentBrokerService.changedAgenda("POST", "/api/notes/interact"));
        assertEquals(Agenda.BOTH, AlphaAgentBrokerService.changedAgenda("POST", item));
        assertEquals(Agenda.BOTH, AlphaAgentBrokerService.changedAgenda("PATCH", item + "/r1"));
        assertEquals(Agenda.BOTH, AlphaAgentBrokerService.changedAgenda("DELETE", item + "/r1?idempotencyKey=a"));
        assertEquals(Agenda.BOTH, AlphaAgentBrokerService.changedAgenda("DELETE", "/api/alpha/reminders/lists/l1?mode=cascade"));
        assertEquals(Agenda.BOTH, AlphaAgentBrokerService.changedAgenda("POST", "/api/alpha/calendar/reopen-reminder"));
        for (String action : List.of("complete", "reopen", "restore", "snooze")) {
            assertEquals(Agenda.BOTH, AlphaAgentBrokerService.changedAgenda("POST", item + "/r%3A1/" + action));
        }
        assertEquals(null, AlphaAgentBrokerService.changedAgenda("GET", "/api/alpha/reminders"));
        assertEquals(null, AlphaAgentBrokerService.changedAgenda("GET", "/api/notes/state"));
        assertEquals(null, AlphaAgentBrokerService.changedAgenda("POST", "/api/notes/trash/erase"));
        assertEquals(null, AlphaAgentBrokerService.changedAgenda("DELETE", events + "/e1/other"));
        assertEquals(null, AlphaAgentBrokerService.changedAgenda("POST", item + "/r1/complete/extra"));
        assertEquals(null, AlphaAgentBrokerService.changedAgenda("PATCH", item + "/r1/complete"));
    }

    // spec/app/home/cards.md, "Story: Open my day from a card"
    @Test
    public void commsRefreshUsesTheMutatedProviderAndSkipsReadsAndUnrelatedRoutes() {
        String signal = "/api/signal/account/";
        assertEquals(Source.SIGNAL, AlphaAgentBrokerService.changedComms("POST", signal + "sign%2Dout/"));
        assertEquals(Source.SIGNAL, AlphaAgentBrokerService.changedComms("POST", signal + "read"));
        assertEquals(Source.SIGNAL, AlphaAgentBrokerService.changedComms("POST", signal + "chats/a%3Ab/archive"));
        assertEquals(Source.SIGNAL, AlphaAgentBrokerService.changedComms("DELETE", signal + "chats/a"));
        assertEquals(Source.TELEGRAM, AlphaAgentBrokerService.changedComms("POST", "/api/telegram/account/delete"));
        assertEquals(Source.TELEGRAM, AlphaAgentBrokerService.changedComms("POST", "/api/telegram/account/sign-out"));
        String slack = "/api/slack/accounts/T1/";
        assertEquals(Source.SLACK, AlphaAgentBrokerService.changedComms("POST", slack + "sign-out"));
        assertEquals(Source.SLACK, AlphaAgentBrokerService.changedComms("POST", slack + "conversations/C2/mark?ts=1"));
        assertEquals(null, AlphaAgentBrokerService.changedComms("GET", signal + "chats?limit=20"));
        assertEquals(null, AlphaAgentBrokerService.changedComms("POST", signal + "front"));
        assertEquals(null, AlphaAgentBrokerService.changedComms("POST", slack + "conversations/C2/mark/extra"));
        assertEquals(null, AlphaAgentBrokerService.changedComms("DELETE", signal + "chats/a/mute"));
    }

    // spec/app/home/cards.md, "Story: See my running timer first"
    @Test
    public void timerRefreshFollowsClockWritesAndIgnoresReadsAndOtherResources() {
        String clock = "/api/alpha/clock";
        assertTrue(AlphaAgentBrokerService.changesTimers("PUT", clock));
        assertTrue(AlphaAgentBrokerService.changesTimers("POST", clock + "/timers/"));
        assertTrue(AlphaAgentBrokerService.changesTimers("PATCH", clock + "/timers/tea?from=clock"));
        assertTrue(AlphaAgentBrokerService.changesTimers("DELETE", clock + "/timers/tea"));
        assertFalse(AlphaAgentBrokerService.changesTimers("GET", clock));
        assertFalse(AlphaAgentBrokerService.changesTimers("GET", clock + "/timers/tea"));
        assertFalse(AlphaAgentBrokerService.changesTimers("PATCH", clock + "/alarms/tea"));
        assertFalse(AlphaAgentBrokerService.changesTimers("PATCH", clock + "/timers/tea/other"));
        assertFalse(AlphaAgentBrokerService.changesTimers("POST", clock + "/timers-old"));
    }

    @Test
    public void signalSignOutWithholdsUnconfirmedSuccessAndLeavesOtherProvidersAndFailuresAlone() throws Exception {
        String path = "/api/signal/account/sign-out";
        assertTrue(AlphaAgentBrokerService.isSignalSignOut("POST", path));
        assertTrue(AlphaAgentBrokerService.isSignalSignOut("POST", path + "?source=settings"));
        assertTrue(AlphaAgentBrokerService.isSignalSignOut("POST", "/api/signal/account/sign%2Dout/"));
        assertFalse(AlphaAgentBrokerService.isSignalSignOut("GET", path));
        assertFalse(AlphaAgentBrokerService.isSignalSignOut("POST", path + "/other"));
        var responses = new java.util.ArrayList<String>();
        var callback = new IAlphaRequestCallback.Stub() {
            @Override public void onResponse(String id, int status, byte[] body, ParcelFileDescriptor fd) {
                assertEquals("sign-out", id);
                assertEquals(409, status);
                assertEquals(null, fd);
                responses.add(new String(body, StandardCharsets.UTF_8));
            }
            @Override public void onError(String id, String code, String message) {
                throw new AssertionError("Expected an actionable HTTP response");
            }
        };
        assertFalse(AlphaAgentBrokerService.rejectUnconfirmedWipe(callback, "sign-out", 200, null));
        assertFalse(AlphaAgentBrokerService.rejectUnconfirmedWipe(callback, "sign-out", 200, () -> true));
        assertFalse(AlphaAgentBrokerService.rejectUnconfirmedWipe(callback, "sign-out", 503, () -> false));
        assertTrue(responses.isEmpty());
        assertTrue(AlphaAgentBrokerService.rejectUnconfirmedWipe(callback, "sign-out", 200, () -> false));
        JSONObject error = new JSONObject(responses.get(0));
        assertEquals(2, error.length());
        assertEquals("SIGNAL_UNLINK_UNCONFIRMED", error.getString("code"));
        assertTrue(error.getString("message").contains("primary phone"));
    }

    @Test
    public void privateRegistrationHeaderCannotCrossTheAppBroker() {
        assertEquals(null, AlphaAgentBrokerService.parseHeaders("{\"X-ELIZA-Device-context\":\"registered-capabilities-v1\"}"));
    }

    @Test
    public void parseHeadersStripsTransportAndDisallowedHeadersAndNormalizesAllowedOnes() {
        String raw = "{"
            + "\"Content-Type\":\"application/json\","
            + "\"Accept\":\"application/json\","
            + "\"X-Alpha-Client\":\"alpha-overlay\","
            + "\"Authorization\":\"Bearer should-not-cross\","
            + "\"X-ElizaOS-Client-Id\":\"alpha-overlay\","
            + "\"X-Eliza-Device-Model\":\"Alpha Phone\","
            + "\"x-eliza-device-os-version\":\"16\","
            + "\"x-eliza-device-key\":\"" + VALID_ENROLLMENT_KEY + "\","
            + "\"x-eliza-device-secret\":\"nope\","
            + "\"x-eliza-device-token\":\"nope\","
            + "\"x-eliza-device-password\":\"nope\","
            + "\"x-eliza-device-signature\":\"nope\""
            + "}";

        Map<String, Object> parsed = AlphaAgentBrokerService.parseHeaders(raw);

        assertEquals(4, parsed.size());
        assertEquals("alpha-overlay", parsed.get("x-elizaos-client-id"));
        assertEquals("Alpha Phone", parsed.get("x-eliza-device-model"));
        assertEquals("16", parsed.get("x-eliza-device-os-version"));
        assertEquals(VALID_ENROLLMENT_KEY, parsed.get("x-eliza-device-key"));
        assertFalse(parsed.containsKey("content-type"));
        assertFalse(parsed.containsKey("accept"));
        assertFalse(parsed.containsKey("x-alpha-client"));
        assertFalse(parsed.containsKey("authorization"));
        assertFalse(parsed.containsKey("x-eliza-device-secret"));
        assertFalse(parsed.containsKey("x-eliza-device-token"));
        assertFalse(parsed.containsKey("x-eliza-device-password"));
        assertFalse(parsed.containsKey("x-eliza-device-signature"));
    }

    @Test
    public void parseHeadersDropsInvalidEnrollmentKeyNonStringAndNonPrintableValues() {
        String raw = "{"
            + "\"x-eliza-device-key\":\"not-64-hex\","
            + "\"x-elizaos-client-id\":\"bad\\r\\nvalue\","
            + "\"x-eliza-device-count\":42,"
            + "\"x-eliza-device-flag\":true,"
            + "\"x-eliza-device-nested\":{\"a\":1},"
            + "\"x-eliza-device-region\":\"us-west\""
            + "}";

        Map<String, Object> parsed = AlphaAgentBrokerService.parseHeaders(raw);

        assertEquals(1, parsed.size());
        assertEquals("us-west", parsed.get("x-eliza-device-region"));
    }

    @Test
    public void parseHeadersOutputAlwaysPassesChannelPolicyHeaderGate() {
        ChannelPolicy policy = new ChannelPolicy();
        assertTrue(policy.loadRouteTable(
            CallerKind.RENDERER,
            "[{\"method\":\"GET\",\"path\":\"/api/slack/accounts\"}]"
        ));
        assertTrue(policy.open(1L, "token-1").allowed());

        String nativeLegacyHeaders = "{"
            + "\"content-type\":\"application/json\","
            + "\"X-Alpha-Client\":\"alpha-overlay\","
            + "\"X-ElizaOS-Client-Id\":\"alpha-overlay\","
            + "\"x-elizaos-client-id\":\"alpha-overlay\","
            + "\"X-Eliza-Device-Model\":\"Pixel 10a\""
            + "}";
        Map<String, Object> parsed = AlphaAgentBrokerService.parseHeaders(nativeLegacyHeaders);
        byte[] normalizedEmptyBody = AlphaAgentBrokerService.normalizeRequestBody(new byte[0]);
        assertEquals(null, normalizedEmptyBody);

        Step step = policy.ask(
            CallerKind.RENDERER,
            "ipc-ai.alphacompute.native.slack-100",
            "call-1",
            "GET",
            "/api/slack/accounts",
            false,
            normalizedEmptyBody,
            ChannelPolicy.headers(parsed)
        );
        assertTrue(step.allowed());
        assertEquals(1, step.out().size());
        assertTrue(step.out().get(0) instanceof ChannelPolicy.Accepted);

        byte[] jsonBody = "{\"ok\":true}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(jsonBody, AlphaAgentBrokerService.normalizeRequestBody(jsonBody));
        assertEquals(null, AlphaAgentBrokerService.normalizeRequestBody(null));
    }

    @Test
    public void parseHeadersHandlesEmptyBlankAndMalformedJson() {
        assertTrue(AlphaAgentBrokerService.parseHeaders(null).isEmpty());
        assertTrue(AlphaAgentBrokerService.parseHeaders("").isEmpty());
        assertTrue(AlphaAgentBrokerService.parseHeaders("   ").isEmpty());
        assertTrue(AlphaAgentBrokerService.parseHeaders("{}").isEmpty());
        assertTrue(AlphaAgentBrokerService.parseHeaders("{not-json").isEmpty());
    }

    @Test
    public void alignClientIdHeaderReplacesCallerClientIdWithHeadlessViewClientId() {
        String raw = "{"
            + "\"X-ElizaOS-Client-Id\":\"alpha-overlay\","
            + "\"X-Eliza-Device-Model\":\"Pixel 10a\","
            + "\"x-eliza-device-key\":\"" + VALID_ENROLLMENT_KEY + "\""
            + "}";
        Map<String, Object> parsed = AlphaAgentBrokerService.parseHeaders(raw);

        Map<String, Object> aligned = AlphaAgentBrokerService.alignClientIdHeader(
            parsed,
            "alpha-headless-turn-1"
        );

        assertEquals("alpha-overlay", parsed.get("x-elizaos-client-id"));
        assertEquals(3, aligned.size());
        assertEquals("alpha-headless-turn-1", aligned.get("x-elizaos-client-id"));
        assertEquals("Pixel 10a", aligned.get("x-eliza-device-model"));
        assertEquals(VALID_ENROLLMENT_KEY, aligned.get("x-eliza-device-key"));

        ChannelPolicy policy = new ChannelPolicy();
        assertTrue(policy.loadRouteTable(
            CallerKind.RENDERER,
            "[{\"method\":\"POST\",\"path\":\"/api/conversations/{id}/messages/stream\",\"stream\":true}]"
        ));
        assertTrue(policy.open(1L, "token-1").allowed());
        Step step = policy.ask(
            CallerKind.RENDERER,
            "ipc-ai.alphacompute.os.overlay-200",
            "call-stream-1",
            "POST",
            "/api/conversations/conv-1/messages/stream",
            true,
            "{\"text\":\"Open Slack\"}".getBytes(StandardCharsets.UTF_8),
            ChannelPolicy.headers(aligned)
        );
        assertTrue(step.allowed());
        assertEquals(1, step.out().size());
        assertTrue(step.out().get(0) instanceof ChannelPolicy.Accepted);
    }

    @Test
    public void alignClientIdHeaderMatchesEnrichedTurnBodyVoiceUiClientId() throws Exception {
        byte[] rawBody = "{\"text\":\"Open Slack\"}".getBytes(StandardCharsets.UTF_8);
        AlphaHeadlessViewOpenHandler.EnrichedTurnBody enriched =
            AlphaHeadlessViewOpenHandler.enrichTurnBodyBytes(
                "POST",
                "/api/conversations/conv-1/messages/stream",
                rawBody,
                "alpha-headless-e2e-1",
                List.of("slack", "notes"),
                "America/Los_Angeles"
            );
        Map<String, Object> callerHeaders = AlphaAgentBrokerService.parseHeaders(
            "{\"x-elizaos-client-id\":\"alpha-overlay\",\"X-Eliza-Device-Model\":\"Pixel 10a\"}"
        );

        Map<String, Object> aligned = AlphaAgentBrokerService.alignClientIdHeader(
            callerHeaders,
            enriched.clientId()
        );

        JSONObject bodyJson = new JSONObject(new String(enriched.body(), StandardCharsets.UTF_8));
        JSONObject metadata = bodyJson.getJSONObject("metadata");
        String bodyUiClientId = metadata.getJSONObject("voiceUi").getString("uiClientId");
        assertEquals("alpha-headless-e2e-1", enriched.clientId());
        assertEquals(bodyUiClientId, aligned.get("x-elizaos-client-id"));
        assertEquals(metadata.getString("viewClientId"), aligned.get("x-elizaos-client-id"));
        assertEquals("Pixel 10a", aligned.get("x-eliza-device-model"));
    }

    @Test
    public void alignClientIdHeaderAddsClientIdWhenCallerOmittedHeader() {
        Map<String, Object> emptyParsed = AlphaAgentBrokerService.parseHeaders("{}");
        Map<String, Object> alignedEmpty = AlphaAgentBrokerService.alignClientIdHeader(
            emptyParsed,
            "alpha-headless-turn-2"
        );
        assertTrue(emptyParsed.isEmpty());
        assertEquals(1, alignedEmpty.size());
        assertEquals("alpha-headless-turn-2", alignedEmpty.get("x-elizaos-client-id"));

        Map<String, Object> deviceOnly = AlphaAgentBrokerService.parseHeaders(
            "{\"X-Eliza-Device-Model\":\"Pixel 10a\"}"
        );
        Map<String, Object> alignedDevice = AlphaAgentBrokerService.alignClientIdHeader(
            deviceOnly,
            "alpha-headless-turn-2b"
        );
        assertEquals(2, alignedDevice.size());
        assertEquals("Pixel 10a", alignedDevice.get("x-eliza-device-model"));
        assertEquals("alpha-headless-turn-2b", alignedDevice.get("x-elizaos-client-id"));
    }

    @Test
    public void alignClientIdHeaderPreservesHeadersWhenHeadlessClientIdAbsentOrInvalid() {
        Map<String, Object> parsed = AlphaAgentBrokerService.parseHeaders(
            "{\"x-elizaos-client-id\":\"alpha-overlay\",\"x-eliza-device-region\":\"us-west\"}"
        );

        Map<String, Object> withNull = AlphaAgentBrokerService.alignClientIdHeader(parsed, null);
        Map<String, Object> withEmpty = AlphaAgentBrokerService.alignClientIdHeader(parsed, "");
        Map<String, Object> withBlank = AlphaAgentBrokerService.alignClientIdHeader(parsed, "   ");
        Map<String, Object> withInvalid = AlphaAgentBrokerService.alignClientIdHeader(parsed, "bad\r\nid");

        assertEquals(parsed, withNull);
        assertEquals(parsed, withEmpty);
        assertEquals(parsed, withBlank);
        assertEquals(parsed, withInvalid);
        assertEquals("alpha-overlay", withNull.get("x-elizaos-client-id"));

        Map<String, Object> withoutClientId = AlphaAgentBrokerService.parseHeaders(
            "{\"x-eliza-device-region\":\"us-west\"}"
        );
        Map<String, Object> untouched = AlphaAgentBrokerService.alignClientIdHeader(withoutClientId, null);
        assertEquals(1, untouched.size());
        assertFalse(untouched.containsKey("x-elizaos-client-id"));
    }

    @Test
    public void alignClientIdHeaderReplacesMixedCaseKeyAndHandlesNullMap() {
        Map<String, Object> mixed = Map.of(
            "X-ElizaOS-Client-Id", "alpha-overlay",
            "x-eliza-device-region", "us-west"
        );
        Map<String, Object> aligned = AlphaAgentBrokerService.alignClientIdHeader(
            mixed,
            " alpha-headless-turn-3 "
        );

        assertEquals(2, aligned.size());
        assertFalse(aligned.containsKey("X-ElizaOS-Client-Id"));
        assertEquals("alpha-headless-turn-3", aligned.get("x-elizaos-client-id"));
        assertEquals("us-west", aligned.get("x-eliza-device-region"));

        Map<String, Object> fromNull = AlphaAgentBrokerService.alignClientIdHeader(
            null,
            "alpha-headless-turn-4"
        );
        assertEquals(1, fromNull.size());
        assertEquals("alpha-headless-turn-4", fromNull.get("x-elizaos-client-id"));
        assertTrue(AlphaAgentBrokerService.alignClientIdHeader(null, null).isEmpty());
    }
}

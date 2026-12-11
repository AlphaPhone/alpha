package ai.alphacompute.alphaphone.ipc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler;
import ai.eliza.os.agent.ChannelPolicy;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import ai.eliza.os.agent.ChannelPolicy.Step;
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
    private static final String VALID_ENROLLMENT_KEY =
        "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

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

package ai.alphacompute.alphaphone.ipc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import ai.eliza.os.agent.ChannelPolicy;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import ai.eliza.os.agent.ChannelPolicy.Step;
import java.util.Map;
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
}

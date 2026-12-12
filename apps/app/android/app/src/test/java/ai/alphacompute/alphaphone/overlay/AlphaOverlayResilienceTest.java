package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

public final class AlphaOverlayResilienceTest {
    @Test
    public void ensureResidentAgentStartedRevivesFailedCloudAndLocalAgentsWhenConfigured() {
        assertFalse(AlphaVoiceInteractionService.shouldRestartOnEnsure("stopped", false, false));
        assertTrue(AlphaVoiceInteractionService.shouldRestartOnEnsure("stopped", false, true));
        assertTrue(AlphaVoiceInteractionService.shouldRestartOnEnsure("stopped", true, false));
        assertTrue(AlphaVoiceInteractionService.shouldRestartOnEnsure("failed", false, true));
        assertTrue(AlphaVoiceInteractionService.shouldRestartOnEnsure("failed", true, false));
        assertTrue(AlphaVoiceInteractionService.shouldRestartOnEnsure("", false, true));
        assertFalse(AlphaVoiceInteractionService.shouldRestartOnEnsure("failed", false, false));
        assertFalse(AlphaVoiceInteractionService.shouldRestartOnEnsure("running", false, true));
        assertFalse(AlphaVoiceInteractionService.shouldRestartOnEnsure("starting", true, true));
    }

    @Test
    public void errorClassificationCoversOfflineQuotaInvalidKeyAndSanitizesRawTechnicalPayloads() throws Exception {
        assertEquals(
            AlphaOverlayChatClient.OFFLINE_NETWORK_ERROR,
            AlphaOverlayChatClient.formatTurnFailureMessage(
                new JSONObject().put("failureKind", "provider_issue").put("message", "getaddrinfo ENOTFOUND api.openai.com")
            )
        );
        assertEquals(
            AlphaOverlayChatClient.OFFLINE_NETWORK_ERROR,
            AlphaOverlayChatClient.formatTurnFailureMessage(
                new JSONObject().put("message", "java.net.UnknownHostException: Unable to resolve host")
            )
        );
        assertEquals(
            AlphaOverlayChatClient.AUTH_REQUIRED_ERROR,
            AlphaOverlayChatClient.formatHttpStatusError(401, null)
        );
        assertEquals(
            AlphaOverlayChatClient.AUTH_REQUIRED_ERROR,
            AlphaOverlayChatClient.formatHttpStatusError(403, null)
        );
        assertEquals(
            AlphaOverlayChatClient.AUTH_REQUIRED_ERROR,
            AlphaOverlayChatClient.formatTurnFailureMessage(
                new JSONObject().put("code", "authentication_error").put("message", "Incorrect API key provided")
            )
        );
        assertEquals(
            AlphaOverlayChatClient.OUT_OF_CREDITS_ERROR,
            AlphaOverlayChatClient.formatHttpStatusError(402, null)
        );
        assertEquals(
            AlphaOverlayChatClient.OUT_OF_CREDITS_ERROR,
            AlphaOverlayChatClient.formatTurnFailureMessage(
                new JSONObject().put("code", "insufficient_quota").put("message", "You exceeded your current quota")
            )
        );
        assertEquals(
            AlphaOverlayChatClient.RATE_LIMIT_ERROR,
            AlphaOverlayChatClient.formatHttpStatusError(429, null)
        );
        assertEquals(
            AlphaOverlayChatClient.TURN_TIMEOUT_ERROR,
            AlphaOverlayChatClient.formatTurnFailureMessage(
                new JSONObject().put("failureKind", "timeout")
            )
        );

        String sanitizedJson = AlphaOverlayChatClient.formatTurnFailureMessage(
            new JSONObject().put("message", "{\"error\":{\"type\":\"server_error\",\"param\":null}}")
        );
        assertFalse(sanitizedJson.startsWith("{"));
        String sanitizedTrace = AlphaOverlayChatClient.formatTurnFailureMessage(
            new JSONObject().put("message", "TypeError: Cannot read properties of undefined\n\tat runTurn (agent.js:42)")
        );
        assertFalse(sanitizedTrace.contains("TypeError"));

        AlphaOverlayChatClient.TurnError authError =
            AlphaOverlayChatClient.classifyErrorMessage(AlphaOverlayChatClient.AUTH_REQUIRED_ERROR);
        assertEquals(AlphaOverlayChatClient.ErrorAction.OPEN_SETTINGS_ACCOUNT, authError.action());
        assertTrue(authError.retryable());

        AlphaOverlayChatClient.TurnError noProvider =
            AlphaOverlayChatClient.classifyErrorMessage(AlphaOverlayChatClient.NO_AI_PROVIDER_ERROR);
        assertEquals(AlphaOverlayChatClient.ErrorAction.OPEN_SETTINGS_AI, noProvider.action());
    }

    @Test
    public void acknowledgmentCueDoesNotBlockTransientRetryUntilToolOrOutputOccurs() {
        AlphaOverlayChatClient.StreamedReply reply = new AlphaOverlayChatClient.StreamedReply("Open Camera");
        assertFalse(reply.hasActivityOrOutput());

        reply.acknowledged = true;
        reply.progressLabel = "Opening Camera.";
        assertFalse(reply.hasActivityOrOutput());

        AlphaOverlayChatClient.StreamedReply withTool = new AlphaOverlayChatClient.StreamedReply("Open Camera");
        withTool.acknowledged = true;
        withTool.ranTool = true;
        assertTrue(withTool.hasActivityOrOutput());

        AlphaOverlayChatClient.StreamedReply withStep = new AlphaOverlayChatClient.StreamedReply("Open Camera");
        withStep.stepCount = 1;
        assertTrue(withStep.hasActivityOrOutput());

        AlphaOverlayChatClient.StreamedReply withWords = new AlphaOverlayChatClient.StreamedReply("Open Camera");
        withWords.words.append("Opened");
        assertTrue(withWords.hasActivityOrOutput());
    }
}

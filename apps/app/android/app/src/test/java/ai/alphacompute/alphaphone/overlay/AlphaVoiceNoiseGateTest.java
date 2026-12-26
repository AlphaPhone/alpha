package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.control.AlphaAccessibilityService;
import ai.alphacompute.control.AlphaControlPolicy;
import android.app.Application;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaVoiceNoiseGateTest {
    private Application app;

    private static final class RecordingListener implements AlphaOverlayChatClient.Listener {
        final List<Boolean> playbackStates = new ArrayList<>();
        final List<Float> levels = new ArrayList<>();

        @Override public void onAssistantDelta(String accumulatedText) {}
        @Override public void onAssistantDone(String finalText, boolean spoken) {}
        @Override public void onAssistantError(String message) {}
        @Override public void onVoiceState(boolean listening, String statusText) {}
        @Override public void onVoicePlaybackState(boolean speaking) {
            playbackStates.add(speaking);
        }
        @Override public void onVoiceLevelChanged(float normalizedLevel) {
            levels.add(normalizedLevel);
        }
        @Override public void onVoiceTranscript(String transcript) {}
        @Override public void onLeaseRequested(String packageName, String appLabel) {}
        @Override public void onControlState(boolean active, String packageName, String label, int usedOps, int maxOps) {}
    }

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
    }

    @Test
    public void pcmGateRejectsSustainedLoudRoomNoiseAndLowFrequencyRumble() {
        AlphaVoiceNoiseGate.PcmSpeechGate gate = new AlphaVoiceNoiseGate.PcmSpeechGate();
        short[] rumbleFrame = sineFrame(1024, 90.0, 0.18);
        for (int i = 0; i < 20; i++) {
            AlphaVoiceNoiseGate.PcmSpeechGate.FrameDecision d = gate.processFrame(rumbleFrame, rumbleFrame.length, true);
            assertFalse(d.bargeInTriggered());
            assertFalse(d.speechActive());
        }

        gate.reset();
        short[] steadyCafeFrame = sineFrame(1024, 800.0, 0.09);
        for (int i = 0; i < 25; i++) {
            AlphaVoiceNoiseGate.PcmSpeechGate.FrameDecision d = gate.processFrame(steadyCafeFrame, steadyCafeFrame.length, true);
            assertFalse(d.bargeInTriggered());
        }
        assertTrue(gate.noiseFloorRms() > 0.03f);
    }

    @Test
    public void pcmGateRejectsBriefTransientAndTriggersOnSustainedSpeechBandVoice() {
        AlphaVoiceNoiseGate.PcmSpeechGate gate = new AlphaVoiceNoiseGate.PcmSpeechGate();
        short[] quietRoom = sineFrame(1024, 600.0, 0.015);
        for (int i = 0; i < 8; i++) {
            assertFalse(gate.processFrame(quietRoom, quietRoom.length, false).speechActive());
        }

        short[] speechBurst = sineFrame(1024, 950.0, 0.25);
        assertFalse(gate.processFrame(speechBurst, speechBurst.length, false).speechActive());
        assertFalse(gate.processFrame(speechBurst, speechBurst.length, false).speechActive());
        assertFalse(gate.processFrame(quietRoom, quietRoom.length, false).speechActive());

        boolean started = false;
        for (int i = 0; i < 4; i++) {
            if (gate.processFrame(speechBurst, speechBurst.length, false).speechJustStarted()) {
                started = true;
            }
        }
        assertTrue(started);
        assertTrue(gate.isSpeechActive());

        gate.reset();
        for (int i = 0; i < 8; i++) {
            assertFalse(gate.processFrame(quietRoom, quietRoom.length, true).bargeInTriggered());
        }
        boolean bargedIn = false;
        for (int i = 0; i < 5; i++) {
            if (gate.processFrame(speechBurst, speechBurst.length, true).bargeInTriggered()) {
                bargedIn = true;
            }
        }
        assertTrue(bargedIn);
    }

    // spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"
    @Test
    public void levelGuardPreventsLoudRoomMidSentenceCutoffWhilePreservingDeliberateBargeIn() throws JSONException {
        List<String> calls = new ArrayList<>();
        RecordingListener listener = new RecordingListener();
        AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, listener, (plugin, method, callId, options, resolve, reject) -> {
            if (AlphaOverlayChatClientVoiceTest.answerDeviceDecoder(method, resolve)) return true;
            calls.add(method);
            try {
                if ("synthesizeLocal".equals(method)) {
                    resolve.accept(new JSONObject().put("playbackId", "play-loud-room"));
                } else if ("stopPlayback".equals(method)) {
                    resolve.accept(new JSONObject());
                } else if ("startRecording".equals(method)) {
                    resolve.accept(new JSONObject().put("recordingId", "rec-barge").put("status", "recording"));
                } else if ("stopPlayback".equals(method) || "cancelRecording".equals(method)) {
                    resolve.accept(new JSONObject());
                }
            } catch (JSONException impossible) {
                throw new AssertionError(impossible);
            }
            return true;
        });

        try {
            client.toggleVoiceInput();
            assertTrue(client.recorderStarted());
            client.speakText("Here is the full weather breakdown for the week.");
            assertTrue(client.isVoiceActivityActive());
            assertFalse(calls.contains("stopPlayback"));

            long now = 1_000L;
            for (int i = 0; i < 25; i++) {
                now += 80L;
                client.handleSpeechEvent("level", new JSONObject().put("level", 0.52), now);
            }
            assertFalse(calls.contains("stopPlayback"));
            assertTrue(client.isVoiceActivityActive());

            client.handleSpeechEvent("level", new JSONObject().put("level", 0.90), now + 80L);
            client.handleSpeechEvent("level", new JSONObject().put("level", 0.90), now + 160L);
            client.handleSpeechEvent("level", new JSONObject().put("level", 0.50), now + 240L);
            assertFalse(calls.contains("stopPlayback"));

            client.handleSpeechEvent("heardSoFar", new JSONObject().put("text", "uh"), now + 300L);
            assertFalse(calls.contains("stopPlayback"));

            long speechStart = now + 400L;
            for (int i = 0; i < 6; i++) {
                client.handleSpeechEvent("level", new JSONObject().put("level", 0.92), speechStart + i * 90L);
            }
            assertTrue(calls.contains("stopPlayback"));
            assertEquals(1, java.util.Collections.frequency(calls, "startRecording"));
            assertTrue(client.recorderStarted());
            client.stopActiveVoiceSession();
            client.speakText("A separate reply");
            for (int i = 0; i < 16; i++) {
                client.handleSpeechEvent("level", new JSONObject().put("level", 0.92), speechStart + 1000L + i * 90L);
            }
            assertTrue(client.isVoicePlaybackActive());
            assertEquals(1, java.util.Collections.frequency(calls, "startRecording"));
        } finally {
            client.close();
        }
    }

    // spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"
    @Test
    public void transcriptBargeInAcceptsQuietInterruptWordsAndRejectsSpokenEchoLeaks() {
        AlphaVoiceNoiseGate.LevelBargeInGuard guard = new AlphaVoiceNoiseGate.LevelBargeInGuard();
        guard.recordSpokenText("Here is the full weather breakdown for the week.");

        for (String command : List.of("No", "No.", "Stop", "Stop!", "Wait", "Pause", "Quiet", "Cancel", "Hold", "Alpha", "Hey")) {
            assertTrue("Expected quiet interrupt command accepted: " + command,
                guard.shouldAcceptTranscriptBargeIn(command, 0.0f));
        }

        assertFalse(guard.shouldAcceptTranscriptBargeIn("uh", 0.0f));
        assertFalse(guard.shouldAcceptTranscriptBargeIn("um", 0.45f));
        assertFalse(guard.shouldAcceptTranscriptBargeIn("ok", 0.0f));

        assertFalse("Expected 2-word spoken echo rejected at quiet level",
            guard.shouldAcceptTranscriptBargeIn("weather breakdown", 0.0f));
        assertFalse("Expected 2-word spoken echo rejected even at higher level",
            guard.shouldAcceptTranscriptBargeIn("full weather", 0.35f));
        assertFalse("Expected fuzzy 2-word spoken echo rejected",
            guard.shouldAcceptTranscriptBargeIn("weather breakdowns", 0.0f));
        assertFalse("Expected 3-word spoken echo rejected",
            guard.shouldAcceptTranscriptBargeIn("the full weather breakdown", 0.0f));

        assertTrue("Expected non-echo user phrase accepted at quiet AEC level",
            guard.shouldAcceptTranscriptBargeIn("actually wait", 0.0f));
        assertTrue("Expected non-echo user question accepted at quiet AEC level",
            guard.shouldAcceptTranscriptBargeIn("check my calendar tomorrow", 0.0f));

        guard.clearSpokenText();
        assertTrue("Expected phrase accepted once spoken reference cleared",
            guard.shouldAcceptTranscriptBargeIn("weather breakdown", 0.0f));
    }

    // spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"
    @Test
    public void levelGuardTriggersOnRealisticAecSpeechAfterWarmupWhileRejectingOnsetAndEcho() {
        AlphaVoiceNoiseGate.LevelBargeInGuard guard = new AlphaVoiceNoiseGate.LevelBargeInGuard();
        for (int i = 0; i < 6; i++) {
            guard.onLevelSample(0.02f, i * 60L, false);
        }
        guard.onPlaybackStarted();

        long t = 1_000L;
        for (int i = 0; i < 3; i++) {
            assertFalse("Expected playback onset warmup to suppress barge-in",
                guard.onLevelSample(0.16f, t + i * 50L, true).shouldBargeIn());
        }
        for (int i = 0; i < 10; i++) {
            assertFalse("Expected quiet AEC residual echo not to trigger barge-in",
                guard.onLevelSample(0.03f, t + 200L + i * 60L, true).shouldBargeIn());
        }
        boolean triggered = false;
        long speechStart = t + 1_000L;
        for (int i = 0; i < 6; i++) {
            if (guard.onLevelSample(0.11f, speechStart + i * 70L, true).shouldBargeIn()) {
                triggered = true;
            }
        }
        assertTrue("Expected realistic AEC speech peak (0.11) after warmup to trigger barge-in", triggered);
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    public void screenAttachmentRequiresTheSameClearWindowThroughoutCapture() throws JSONException {
        var captured = new java.util.concurrent.atomic.AtomicInteger();
        var window = new java.util.concurrent.atomic.AtomicInteger(8);
        var source = new AlphaOverlayChatClient.ScreenSnapshot("sample.browser", "Browser", null, false, false, "", 1, 7);
        var client = new AlphaOverlayChatClient(app, new RecordingListener(), null,
            () -> new AlphaAccessibilityService.CapturedObservation(1, source.packageName, "", null,
                AlphaControlPolicy.ScreenProtection.ScreenClear, 1, window.get(), List.of()),
            (packageName, windowId) -> {
                captured.incrementAndGet();
                assertEquals(source.packageName, packageName);
                assertEquals(source.primaryWindowId, windowId);
                if (captured.get() == 1) window.incrementAndGet();
                return new byte[] { 1, 2, 3, 4 };
            });
        try {
            assertFalse(client.canCaptureScreenshotNow(null, true, 0));
            assertFalse(client.canCaptureScreenshotNow(source, false, 0));
            assertTrue(client.canCaptureScreenshotNow(source, true, 0));
            assertNull(client.existingTurnPayload("What's on screen?", source, true).optJSONArray("images"));
            assertEquals(0, captured.get());
            window.set(7);
            assertNull(client.existingTurnPayload("What's on screen?", source, true).optJSONArray("images"));
            assertEquals(1, captured.get());
            window.set(7);
            for (String prompt : List.of("Summarize this page", "What's this article about?", "Describe this",
                "Save a screenshot later", "What is a screenshot?", "Explain how to take a screenshot")) {
                assertFalse(client.existingTurnPayload(prompt, source, true).has("images"));
            }
            String question = "What color is the banner on my screen?";
            var image = new AlphaOverlayAttachments.AttachmentItem("chosen", "screenshot.jpg", "image/jpeg", "YWJj", true);
            var chosen = client.existingTurnPayload(question, source, true, List.of(image), "");
            assertEquals(1, chosen.getJSONArray("images").length());
            assertEquals("YWJj", chosen.getJSONArray("images").getJSONObject(0).getString("data"));
            assertEquals(1, captured.get());
            var visual = client.existingTurnPayload(question, source, true);
            assertEquals(1, visual.getJSONArray("images").length());
            assertEquals("AQIDBA==", visual.getJSONArray("images").getJSONObject(0).getString("data"));
            assertEquals(2, captured.get());
        } finally {
            client.close();
        }
    }

    @Test
    public void nativeBrowserRequiresAnApprovedPageAndNeverAddsAnAutomaticScreenshot() throws JSONException {
        RecordingListener listener = new RecordingListener();
        AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, listener, null,
            () -> new AlphaAccessibilityService.CapturedObservation(1, "ai.alphacompute.native.browser", "", null,
                AlphaControlPolicy.ScreenProtection.ScreenClear, 1, 1, List.of()),
            (packageName, windowId) -> { throw new AssertionError("No implicit capture for an owned app"); });
        try {
            String browserContext = new JSONObject()
                .put("packageName", "ai.alphacompute.native.browser")
                .put("view", "browser")
                .put("route", "/browser/tab/1")
                .put("sensitive", false)
                .put("snapshot", new JSONObject()
                    .put("summary", "Hacker News (news.ycombinator.com)")
                    .put("sensitive", false)
                    .put("meta", new JSONObject().put("url", "https://news.ycombinator.com/item?id=42")))
                .toString();

            AlphaOverlayChatClient.ScreenSnapshot base = new AlphaOverlayChatClient.ScreenSnapshot(
                "ai.alphacompute.native.browser",
                "Browser",
                null,
                false,
                false,
                "App: Browser (ai.alphacompute.native.browser)",
                0,
                1
            );
            var urlOnly = AlphaOverlayChatClient.applyActiveContext(base, browserContext);
            assertNull(urlOnly.webUri);
            assertFalse(urlOnly.canShare());
            assertFalse(AlphaOverlayChatClient.shouldAttachScreenVisual("What's on screen?", urlOnly));
            JSONObject withheld = client.existingTurnPayload("What's on screen?", urlOnly, true);
            assertFalse(withheld.has("images"));
            assertFalse(withheld.has("metadata"));

            var authorized = new JSONObject(browserContext).put("browserPublication", 17L);
            authorized.getJSONObject("snapshot").put("screen", "page").put("focusedEntityId", "1").put("browserPage", new JSONObject()
                .put("tabId", "1").put("revision", "2").put("url", "https://news.ycombinator.com/item")
                .put("title", "Hacker News").put("text", "Article").put("capturedAt", 1_765_300_000_123L));
            AlphaOverlayChatClient.ScreenSnapshot enriched = AlphaOverlayChatClient.applyActiveContext(base, authorized.toString());
            assertTrue(enriched.canShare());
            assertEquals("https://news.ycombinator.com/item", enriched.webUri);
            assertTrue(enriched.summary.contains("Hacker News"));
            assertTrue(enriched.summary.contains("https://news.ycombinator.com/item"));

            assertTrue(AlphaOverlayChatClient.shouldAttachScreenVisual("What's on screen?", enriched));
            assertTrue(AlphaOverlayChatClient.shouldAttachScreenVisual("Whats on screen", enriched));
            assertTrue(AlphaOverlayChatClient.shouldAttachScreenVisual("Summarize this page", enriched));
            assertFalse(AlphaOverlayChatClient.shouldAttachScreenVisual("Find Eaton on this page", enriched));
            assertFalse(AlphaOverlayChatClient.shouldAttachScreenVisual("Please find felines on the page.", enriched));
            assertFalse(AlphaOverlayChatClient.shouldAttachScreenVisual("Can you find cats on this webpage?", enriched));
            assertFalse(AlphaOverlayChatClient.shouldAttachScreenVisual("Set an alarm for 7am", enriched));

            JSONObject payload = client.existingTurnPayload("What's on screen?", enriched, true);
            assertTrue(payload.getString("text").contains("https://news.ycombinator.com/item"));
            JSONObject overlayCtx = payload.getJSONObject("metadata").getJSONObject("overlayContext");
            assertEquals("ai.alphacompute.native.browser", overlayCtx.getString("packageName"));
            assertEquals("https://news.ycombinator.com/item", overlayCtx.getString("webUri"));
            assertNull(payload.optJSONArray("images"));
            assertEquals("Article", payload.getJSONObject("metadata").getJSONObject("browserPage").getString("text"));

            String privateBrowserContext = new JSONObject()
                .put("packageName", "ai.alphacompute.native.browser")
                .put("view", "browser")
                .put("sensitive", true)
                .put("snapshot", new JSONObject()
                    .put("summary", "Private browsing active")
                    .put("sensitive", true)
                    .put("metadata", new JSONObject().put("private", "true")))
                .toString();
            AlphaOverlayChatClient.ScreenSnapshot privateSnapshot =
                AlphaOverlayChatClient.applyActiveContext(base, privateBrowserContext);
            assertFalse(privateSnapshot.canShare());
            assertTrue(privateSnapshot.protectedScreen);
            assertNull(privateSnapshot.webUri);
            assertFalse(AlphaOverlayChatClient.shouldAttachScreenVisual("What's on screen?", privateSnapshot));
            JSONObject privatePayload = client.existingTurnPayload("What's on screen?", privateSnapshot, true);
            assertNull(privatePayload.optJSONArray("images"));
            assertEquals("What's on screen?", privatePayload.getString("text"));

            AlphaOverlayChatClient.ScreenSnapshot blockedBankingBase = new AlphaOverlayChatClient.ScreenSnapshot(
                "com.android.packageinstaller",
                "Package Installer",
                null,
                false,
                true,
                "",
                0
            );
            AlphaOverlayChatClient.ScreenSnapshot blockedResult =
                AlphaOverlayChatClient.applyActiveContext(blockedBankingBase, browserContext);
            assertFalse(blockedResult.canShare());
            assertTrue(blockedResult.blockedTarget);
            assertNull(blockedResult.webUri);

            AlphaOverlayChatClient.ScreenSnapshot differentAppBase = new AlphaOverlayChatClient.ScreenSnapshot(
                "com.example.bank",
                "Bank",
                null,
                false,
                false,
                "App: Bank (com.example.bank)",
                0
            );
            AlphaOverlayChatClient.ScreenSnapshot mismatchResult =
                AlphaOverlayChatClient.applyActiveContext(differentAppBase, browserContext);
            assertEquals("com.example.bank", mismatchResult.packageName);
            assertNull(mismatchResult.webUri);
            assertFalse(mismatchResult.summary.contains("news.ycombinator.com"));

            assertTrue(AlphaOverlayChatClient.canCaptureForegroundScreen(enriched, "ai.alphacompute.native.browser"));
            assertFalse(AlphaOverlayChatClient.canCaptureForegroundScreen(enriched, "com.example.bank"));
            assertFalse(AlphaOverlayChatClient.canCaptureForegroundScreen(enriched, "com.android.packageinstaller"));
            assertFalse(AlphaOverlayChatClient.canCaptureForegroundScreen(enriched, "ai.alphacompute.os.settings"));
        } finally {
            client.close();
        }
    }

    private static short[] sineFrame(int count, double frequencyHz, double amplitude) {
        short[] frame = new short[count];
        for (int i = 0; i < count; i++) {
            double value = Math.sin(2.0 * Math.PI * frequencyHz * i / 16_000.0) * amplitude;
            frame[i] = (short) Math.max(-32767, Math.min(32767, Math.round(value * 32767.0)));
        }
        return frame;
    }
}

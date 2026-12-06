// spec/app/voice/dictation.md, "Story: Dictate instead of typing"; spec/app/voice/dictation.md, "Stopping keeps the clip and transcribes it"; spec/app/voice/dictation.md, "Closing the recorder abandons what it was doing, and a late answer to it is refused"; spec/app/voice/route.md, "Story: Choose where speech is processed"
package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.AlphaCloudSpeechPlugin;
import ai.alphacompute.alphaphone.AlphaLocalSpeechPlugin;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.ipc.AlphaPreferencesProvider;
import ai.alphacompute.ipc.AlphaIpcContract;
import android.app.Application;
import android.app.KeyguardManager;
import android.graphics.Rect;
import android.view.WindowManager;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.json.JSONException;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowKeyguardManager;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowSettings;

/**
 * Verifies native floating overlay voice capture, collapse cancellation, recordingId resolution,
 * and local TTS length capping in {@link AlphaOverlayChatClient}.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaOverlayChatClientVoiceTest {
    private Application app;

    private static final class RecordingListener implements AlphaOverlayChatClient.Listener {
        final List<Boolean> listeningStates = new ArrayList<>();
        final List<String> statusTexts = new ArrayList<>();
        final List<String> transcripts = new ArrayList<>();

        final List<String> assistantUpdates = new ArrayList<>();
        @Override public void onAssistantDelta(String accumulatedText) { assistantUpdates.add(accumulatedText); }
        @Override public void onAssistantDone(String finalText, boolean spoken) {}
        @Override public void onAssistantError(String message) {}
        @Override public void onVoiceState(boolean listening, String statusText) {
            listeningStates.add(listening);
            statusTexts.add(statusText);
        }
        @Override public void onVoiceTranscript(String transcript) {
            transcripts.add(transcript);
        }
        @Override public void onLeaseRequested(String packageName, String appLabel) {}
        @Override public void onControlState(boolean active, String packageName, String label, int usedOps, int maxOps) {}
    }

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_VOICE_MODE, "cloud");
        AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_AI_MODE, "cloud");
    }

    @After
    public void tearDown() {
        AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_VOICE_MODE, "cloud");
        AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_AI_MODE, "cloud");
    }

    @Test
    public void displaysProgressWithoutAddingItToTheStreamedReply() throws Exception {
        RecordingListener listener = new RecordingListener();
        try (AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, listener)) {
            AlphaOverlayChatClient.StreamedReply reply = new AlphaOverlayChatClient.StreamedReply("Open Maps");
            JSONObject cue = new JSONObject().put("type", "acknowledgment").put("text", "Sure.");
            client.consumeEventObject(cue, reply, null, false);
            client.consumeEventObject(cue, reply, null, false);
            JSONObject parallel = steps("running", "running");
            client.consumeEventObject(parallel, reply, null, false);
            client.consumeEventObject(steps("done", "running"), reply, null, false);
            JSONObject failed = steps("done", "not_done", "running");
            client.consumeEventObject(failed, reply, null, false);
            client.consumeEventObject(failed, reply, null, false);
            client.consumeEventObject(steps("done", "not_done", "proposed", "running"), reply, null, false);
            client.consumeEventObject(steps("done", "not_done", "proposed", "proposed", "running"), reply, null, false);
            client.consumeEventObject(steps("done", "not_done", "proposed", "proposed", "done", "running"), reply, null, false);
            client.consumeEventObject(new JSONObject().put("type", "token").put("text", "draft").put("provisional", true), reply, null, false);
            assertEquals("", reply.words.toString());
            client.consumeEventObject(new JSONObject().put("type", "token").put("text", "Ready."), reply, null, false);
            assertEquals("Ready.", reply.words.toString());
            client.consumeEventObject(new JSONObject().put("type", "done").put("fullText", ""), reply, null, false);
            client.consumeEventObject(steps("done", "done", "done", "done", "done", "done", "running"), reply, null, false);
            AlphaOverlayChatClient.StreamedReply quiet = new AlphaOverlayChatClient.StreamedReply("Check Maps without commentary");
            client.consumeEventObject(cue, quiet, null, false);
            client.consumeEventObject(failed, quiet, null, false);
            assertEquals(List.of("Sure.", "That step didn’t finish. Next I’ll open Maps.",
                "The view is ready to open. Next I’ll work in Notes.", "I’ve prepared that action. Next I’ll work in Notes.",
                "I’ve finished that step. Next I’ll work in Notes.", "Ready.", ""), listener.assistantUpdates);
            assertEquals("", reply.words.toString());
        }
    }

    private static JSONObject steps(String... statuses) throws Exception {
        JSONArray steps = new JSONArray();
        for (String status : statuses) {
            boolean view = steps.length() == 2;
            steps.put(new JSONObject().put("name", view ? "VIEWS" : "NOTES_CREATE")
                .put("label", view ? "Using Maps" : "Using Notes").put("status", status));
        }
        return new JSONObject().put("type", "steps").put("steps", steps);
    }

    @Test
    public void voiceCaptureTargetsSupportedAlphaVoiceCloudPluginMethods() {
        Set<String> localMethods = pluginMethodNames(AlphaLocalSpeechPlugin.class);
        assertTrue(localMethods.contains("startRecording"));
        assertTrue(localMethods.contains("stopRecording"));
        assertTrue(localMethods.contains("cancelRecording"));
        assertTrue(localMethods.contains("transcribeLocalRecording"));
        assertTrue(localMethods.contains("synthesizeLocal"));
        assertTrue(localMethods.contains("play"));

        Set<String> cloudMethods = pluginMethodNames(AlphaCloudSpeechPlugin.class);
        assertFalse(cloudMethods.contains("startRecording"));
        assertFalse(cloudMethods.contains("stopRecording"));
        assertFalse(cloudMethods.contains("transcribeRecording"));
    }

    @Test
    public void cloudVoiceModeUsesAlphaVoiceCloudAndStopResultRecordingId() throws Exception {
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_VOICE_MODE, "cloud"));
        List<String> calls = new ArrayList<>();
        AtomicReference<Consumer<JSONObject>> deferredStartResolve = new AtomicReference<>();
        AtomicReference<String> transcribedRecordingId = new AtomicReference<>("");
        RecordingListener listener = new RecordingListener();

        AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, listener, (plugin, method, callId, options, resolve, reject) -> {
            calls.add(plugin + "." + method);
            if ("startRecording".equals(method)) {
                deferredStartResolve.set(resolve);
                return true;
            }
            if ("stopRecording".equals(method)) {
                try {
                    resolve.accept(new JSONObject().put("recordingId", "rec-from-stop"));
                } catch (JSONException impossible) {
                    throw new AssertionError(impossible);
                }
                return true;
            }
            if ("transcribeLocalRecording".equals(method)) {
                transcribedRecordingId.set(options.optString("recordingId", ""));
                try {
                    resolve.accept(new JSONObject().put("text", "Hello from Alpha"));
                } catch (JSONException impossible) {
                    throw new AssertionError(impossible);
                }
                return true;
            }
            return true;
        });

        try {
            client.toggleVoiceInput();
            client.toggleVoiceInput();

            assertEquals(
                List.of(
                    "AlphaVoiceCloud.startRecording",
                    "AlphaVoiceCloud.stopRecording",
                    "AlphaVoiceCloud.transcribeLocalRecording"
                ),
                calls
            );
            assertEquals("rec-from-stop", transcribedRecordingId.get());
            assertEquals(List.of("Hello from Alpha"), listener.transcripts);
            assertFalse(listener.listeningStates.get(listener.listeningStates.size() - 1));

            int statesBeforeStaleStart = listener.listeningStates.size();
            deferredStartResolve.get().accept(new JSONObject().put("recordingId", "stale-start-id"));
            assertEquals(
                "Late startRecording resolve after stop must not flip UI back to listening",
                statesBeforeStaleStart,
                listener.listeningStates.size()
            );
        } finally {
            client.close();
        }
    }

    @Test
    public void overlayVoiceNormalizesSplitSpokenDomainsAndPreservesProse() {
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_VOICE_MODE, "cloud"));
        RecordingListener listener = new RecordingListener();
        AtomicReference<String> nextTranscript = new AtomicReference<>("Can you open alphacompute. AI in the browser, please?");

        AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, listener, (plugin, method, callId, options, resolve, reject) -> {
            if ("startRecording".equals(method)) {
                try {
                    resolve.accept(new JSONObject().put("recordingId", "rec-1"));
                } catch (JSONException impossible) {
                    throw new AssertionError(impossible);
                }
                return true;
            }
            if ("stopRecording".equals(method)) {
                try {
                    resolve.accept(new JSONObject().put("recordingId", "rec-1"));
                } catch (JSONException impossible) {
                    throw new AssertionError(impossible);
                }
                return true;
            }
            if ("transcribeLocalRecording".equals(method)) {
                try {
                    resolve.accept(new JSONObject().put("text", nextTranscript.get()));
                } catch (JSONException impossible) {
                    throw new AssertionError(impossible);
                }
                return true;
            }
            return true;
        });

        try {
            client.toggleVoiceInput();
            client.toggleVoiceInput();
            nextTranscript.set("Good morning. AI is changing everything.");
            client.toggleVoiceInput();
            client.toggleVoiceInput();

            assertEquals(
                List.of(
                    "Can you open alphacompute.ai in the browser, please?",
                    "Good morning. AI is changing everything."
                ),
                listener.transcripts
            );
        } finally {
            client.close();
        }
    }

    @Test
    public void sheetCollapseCancelsActiveRecordingWithoutTranscribing() {
        List<String> calls = new ArrayList<>();
        RecordingListener listener = new RecordingListener();
        AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, listener, (plugin, method, callId, options, resolve, reject) -> {
            calls.add(plugin + "." + method);
            if ("startRecording".equals(method)) {
                try {
                    resolve.accept(new JSONObject().put("recordingId", "rec-1"));
                } catch (JSONException impossible) {
                    throw new AssertionError(impossible);
                }
            }
            return true;
        });

        try {
            client.toggleVoiceInput();
            client.onSheetCollapsed();

            assertEquals(
                List.of("AlphaVoiceCloud.startRecording", "AlphaVoiceCloud.cancelRecording"),
                calls
            );
            assertTrue(listener.transcripts.isEmpty());
            assertFalse(listener.listeningStates.get(listener.listeningStates.size() - 1));
            assertEquals("", listener.statusTexts.get(listener.statusTexts.size() - 1));
        } finally {
            client.close();
        }
    }

    @Test
    public void supersededNarrationCannotPlayAfterTheFinalReply() throws Exception {
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_VOICE_MODE, "local"));
        List<java.util.function.Consumer<JSONObject>> synthesis = new ArrayList<>();
        List<String> played = new ArrayList<>();
        List<String> cancelled = new ArrayList<>();
        try (AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, new RecordingListener(), (plugin, method, callId, options, resolve, reject) -> {
            if ("synthesizeLocal".equals(method)) synthesis.add(resolve);
            if ("play".equals(method)) played.add(options.optString("playbackId"));
            if ("cancel".equals(method)) cancelled.add(options.optString("requestId"));
            return true;
        })) {
            client.speakText("Sure.");
            client.speakText("Opened Maps.");
            synthesis.get(1).accept(new JSONObject().put("playbackId", "final"));
            synthesis.get(0).accept(new JSONObject().put("playbackId", "late-cue"));
            assertEquals(List.of("final"), played);
            assertEquals(1, cancelled.size());
        }
    }

    @Test
    public void speakTextTruncatesWithinLocalBridgeMaxLength() {
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_VOICE_MODE, "local"));
        AtomicReference<String> spokenText = new AtomicReference<>("");
        RecordingListener listener = new RecordingListener();
        AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, listener, (plugin, method, callId, options, resolve, reject) -> {
            if ("synthesizeLocal".equals(method)) {
                spokenText.set(options.optString("text", ""));
                resolve.accept(new JSONObject());
            }
            return true;
        });

        try {
            client.speakText("x".repeat(750));
            assertEquals(500, spokenText.get().length());
        } finally {
            client.close();
        }
    }

    @Test
    public void resolveRecordingIdPrefersStopResultAndFallsBack() throws Exception {
        assertEquals(
            "from-stop",
            AlphaOverlayChatClient.resolveRecordingId(new JSONObject().put("recordingId", "from-stop"), "from-start")
        );
        assertEquals(
            "from-start",
            AlphaOverlayChatClient.resolveRecordingId(new JSONObject().put("recordingId", " "), "from-start")
        );
        assertEquals(
            "from-start",
            AlphaOverlayChatClient.resolveRecordingId(null, "from-start")
        );
        assertEquals("", AlphaOverlayChatClient.resolveRecordingId(null, null));
    }

    @Test
    public void resolveAppLabelMapsStandardHomeLaunchersAndCapitalizesHiddenFallbacks() {
        try (AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, new RecordingListener())) {
            assertEquals("Home", client.resolveAppLabel("com.google.android.apps.nexuslauncher"));
            assertEquals("Home", client.resolveAppLabel("com.android.launcher3"));
            assertEquals("Home", client.resolveAppLabel("com.android.launcher"));
            assertEquals("Home", client.resolveAppLabel("  com.sec.android.app.launcher  "));
            assertEquals("Hiddenapp", client.resolveAppLabel("com.example.hiddenapp"));
            assertEquals("", client.resolveAppLabel(""));
            assertEquals("", client.resolveAppLabel(null));
        }
    }

    @Test
    public void headlessOverlayQueuesPendingAssistExpandUntilAttachOrExpiry() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.expandFromAssist("widget", "Check weather", false);
            ShadowLooper.shadowMainLooper().idle();
            assertTrue(controller.hasPendingExpand());
            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(AlphaFloatingOverlayController.PENDING_EXPAND_TTL_MS));
            assertFalse("A queued assist expand must expire when the overlay never attaches", controller.hasPendingExpand());

            controller.expandFromAssist("widget", "Check weather", false);
            ShadowLooper.shadowMainLooper().idle();
            assertTrue("Assist expand before window attach should queue pending expand", controller.hasPendingExpand());
            assertFalse(controller.isSheetExpanded());

            controller.attachFallbackService(app);
            ShadowLooper.shadowMainLooper().idle();
            assertFalse("Queued assist expand should flush immediately on overlay attach", controller.hasPendingExpand());
            assertTrue("Overlay sheet should expand after flushing queued assist request", controller.isSheetExpanded());
        } finally {
            controller.detachFallbackService(app);
            ShadowLooper.shadowMainLooper().idle();
            ShadowSettings.setCanDrawOverlays(false);
        }
    }

    @Test
    public void floatingOverlayHidesOverNativeAssistantAndPhoneUseHud() {
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.onForegroundWindowChanged("com.google.android.deskclock", "DeskClock", false, false);
            ShadowLooper.shadowMainLooper().idle();
            assertFalse(controller.isSensitiveHidden());

            for (String nativePackage : List.of(
                "ai.alphacompute.os.overlay",
                "ai.alphacompute.os.settings",
                "ai.alphacompute.native.assistant",
                "ai.alphacompute.native.phone",
                "ai.alphacompute.native.messages",
                "ai.alphacompute.native.notes"
            )) {
                controller.onForegroundWindowChanged(nativePackage, "MainActivity", false, false);
                ShadowLooper.shadowMainLooper().idle();
                assertTrue("Expected overlay hidden over " + nativePackage, controller.isSensitiveHidden());
            }

            controller.onForegroundWindowChanged("com.google.android.deskclock", "DeskClock", false, false);
            ShadowLooper.shadowMainLooper().idle();
            assertFalse(controller.isSensitiveHidden());
        } finally {
            controller.onForegroundWindowChanged("com.google.android.deskclock", "DeskClock", false, false);
            ShadowLooper.shadowMainLooper().idle();
        }
    }

    @Test
    public void floatingOverlaySuppressesRestingPillWhenNativeOverlayInstalledOrAccessibilityDisconnected() {
        assertTrue(AlphaFloatingOverlayController.shouldHideAmbientPill(
            true, true, true, false, false, AlphaFloatingOverlayController.Mode.PILL
        ));
        assertTrue(AlphaFloatingOverlayController.shouldHideAmbientPill(
            false, false, true, false, false, AlphaFloatingOverlayController.Mode.PILL
        ));
        assertTrue(AlphaFloatingOverlayController.shouldHideAmbientPill(
            false, true, false, false, false, AlphaFloatingOverlayController.Mode.PILL
        ));
        assertFalse(AlphaFloatingOverlayController.shouldHideAmbientPill(
            false, true, true, false, false, AlphaFloatingOverlayController.Mode.PILL
        ));
        assertTrue(AlphaFloatingOverlayController.shouldHideAmbientPill(
            false, true, true, true, false, AlphaFloatingOverlayController.Mode.PILL
        ));
        assertFalse(AlphaFloatingOverlayController.shouldHideAmbientPill(
            true, false, false, false, false, AlphaFloatingOverlayController.Mode.SHEET
        ));
        assertFalse(AlphaFloatingOverlayController.shouldHideAmbientPill(
            true, false, false, false, true, AlphaFloatingOverlayController.Mode.CONTROL_ACTIVE
        ));
        assertTrue(AlphaFloatingOverlayController.shouldHideAmbientPill(
            false, true, true, false, false, AlphaFloatingOverlayController.Mode.HIDDEN
        ));

        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.attachFallbackService(app);
            ShadowLooper.shadowMainLooper().idle();
            assertFalse(controller.isSheetExpanded());
            assertFalse(controller.isRootVisible());

            controller.expandFromAssist("widget", "Check status", false);
            ShadowLooper.shadowMainLooper().idle();
            assertTrue(controller.isSheetExpanded());
            assertTrue(controller.isRootVisible());

            controller.collapseToPill();
            ShadowLooper.shadowMainLooper().idle();
            assertFalse(controller.isSheetExpanded());
            assertFalse(controller.isRootVisible());
        } finally {
            controller.detachFallbackService(app);
            ShadowLooper.shadowMainLooper().idle();
            ShadowSettings.setCanDrawOverlays(false);
        }
    }

    @Test
    public void floatingOverlayResolvePaletteRespectsAlphaThemeAndSystemDarkMode() {
        AlphaFloatingOverlayController.OverlayPalette tokyoNight =
            AlphaFloatingOverlayController.resolvePalette("tokyo-night", false);
        assertTrue(tokyoNight.isDark());
        assertEquals(0xFF1C2131, tokyoNight.surface());

        for (String darkTheme : List.of("ink-dark", "gruvbox", "catppuccin", "everforest")) {
            AlphaFloatingOverlayController.OverlayPalette palette =
                AlphaFloatingOverlayController.resolvePalette(darkTheme, false);
            assertTrue("Expected dark palette for " + darkTheme, palette.isDark());
        }

        AlphaFloatingOverlayController.OverlayPalette crispLight =
            AlphaFloatingOverlayController.resolvePalette("crisp-light", true);
        assertFalse(crispLight.isDark());
        assertEquals(0xFFFFFFFF, crispLight.surface());

        assertTrue(AlphaFloatingOverlayController.resolvePalette("material-you", true).isDark());
        assertFalse(AlphaFloatingOverlayController.resolvePalette("material-you", false).isDark());
        assertTrue(AlphaFloatingOverlayController.resolvePalette(null, true).isDark());
        assertFalse(AlphaFloatingOverlayController.resolvePalette(null, false).isDark());
    }

    @Test
    public void floatingOverlayCollapsesSheetOnSensitiveOrKeyguardAndMarksInvisibleWindowNotTouchable() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        KeyguardManager keyguard = app.getSystemService(KeyguardManager.class);
        ShadowKeyguardManager shadowKeyguard = Shadows.shadowOf(keyguard);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.attachFallbackService(app);
            drainOverlayFrame();

            controller.expandFromAssist("widget", "Check status", false);
            drainOverlayFrame();
            assertTrue(controller.isSheetExpanded());
            assertTrue(controller.isRootVisible());
            assertEquals(0, controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);

            controller.onForegroundWindowChanged("com.x8bit.bitwarden", "VaultActivity", false, false);
            drainOverlayFrame();
            assertFalse(controller.isSheetExpanded());
            assertFalse(controller.isRootVisible());
            assertEquals(0, controller.currentWindowFlags());

            controller.onForegroundWindowChanged("com.google.android.deskclock", "DeskClock", false, false);
            drainOverlayFrame();
            controller.expandFromAssist("widget", "Check status", false);
            drainOverlayFrame();
            assertTrue(controller.isSheetExpanded());
            assertTrue(controller.isRootVisible());

            shadowKeyguard.setKeyguardLocked(true);
            controller.onForegroundWindowChanged("com.google.android.deskclock", "DeskClock", false, false);
            drainOverlayFrame();
            assertFalse(controller.isSheetExpanded());
            assertFalse(controller.isRootVisible());
            assertEquals(0, controller.currentWindowFlags());
            shadowKeyguard.setKeyguardLocked(false);

            controller.onControlStep("com.google.android.deskclock", "tap", true);
            drainOverlayFrame();
            assertTrue(controller.isRootVisible());
            assertEquals(0, controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);

            Rect pillBounds = controller.rootScreenBounds();
            controller.onDodgeCoordinates(pillBounds.centerX(), pillBounds.centerY(), 200L);
            drainOverlayFrame();
            assertFalse(controller.isRootVisible());
            assertTrue((controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0);
            assertTrue((controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0);

            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(250));
            drainOverlayFrame();
            assertTrue(controller.isRootVisible());
            assertEquals(0, controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);

            shadowKeyguard.setKeyguardLocked(true);
            controller.onForegroundWindowChanged("com.google.android.deskclock", "DeskClock", false, false);
            drainOverlayFrame();
            assertFalse(controller.isRootVisible());
            assertTrue((controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0);
            assertTrue((controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0);

            shadowKeyguard.setKeyguardLocked(false);
            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(1100));
            drainOverlayFrame();
            assertTrue(controller.isRootVisible());
            assertEquals(0, controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);

            controller.onControlState(false, "", "", 0, 0);
            drainOverlayFrame();
            assertFalse(controller.isRootVisible());
            assertEquals(0, controller.currentWindowFlags());
        } finally {
            shadowKeyguard.setKeyguardLocked(false);
            controller.onControlState(false, "", "", 0, 0);
            controller.detachFallbackService(app);
            drainOverlayFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    private static void drainOverlayFrame() {
        ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(16));
        ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(16));
    }

    @Test
    public void floatingOverlayPendingExpandSurvivesMidAttachVisibilityRefreshWhenAmbientPillSuppressed() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.expandFromAssist("widget", "Check weather", false);
            ShadowLooper.shadowMainLooper().idle();
            assertTrue(controller.hasPendingExpand());

            controller.attachFallbackService(app);
            ShadowLooper.shadowMainLooper().idle();
            assertFalse(controller.hasPendingExpand());
            assertTrue(controller.isSheetExpanded());
            assertTrue(controller.isRootVisible());
            assertEquals(0, controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);

            controller.collapseToPill();
            ShadowLooper.shadowMainLooper().idle();
            assertFalse(controller.isSheetExpanded());
            assertFalse(controller.isRootVisible());
            assertEquals(0, controller.currentWindowFlags());

            controller.ensureWindowAttached(true);
            controller.applyVisibilityState();
            assertTrue(controller.currentWindowFlags() != 0);
            controller.collapseToPill();
            controller.flushPendingExpandIfAttached();
            assertFalse(controller.isRootVisible());
            assertEquals(0, controller.currentWindowFlags());
        } finally {
            controller.detachFallbackService(app);
            ShadowLooper.shadowMainLooper().idle();
            ShadowSettings.setCanDrawOverlays(false);
        }
    }

    private static Set<String> pluginMethodNames(Class<?> pluginClass) {
        Set<String> names = new HashSet<>();
        for (Class<?> cursor = pluginClass; cursor != null && cursor != Object.class; cursor = cursor.getSuperclass()) {
            for (Method method : cursor.getDeclaredMethods()) {
                if (!method.isAnnotationPresent(PluginMethod.class)) continue;
                Class<?>[] params = method.getParameterTypes();
                if (params.length == 1 && params[0] == PluginCall.class) {
                    names.add(method.getName());
                }
            }
        }
        return names;
    }
}

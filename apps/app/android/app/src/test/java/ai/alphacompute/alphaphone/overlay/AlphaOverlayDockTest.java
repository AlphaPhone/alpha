package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.R;
import ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService;
import ai.alphacompute.alphaphone.ipc.AlphaPreferencesProvider;
import ai.alphacompute.alphaphone.runtime.RuntimeUpdatePause;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.AlphaVoiceContinuation;
import ai.alphacompute.ipc.IAlphaContextRegistry;
import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ProviderInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.EditText;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowSettings;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaOverlayDockTest {
    private Application app;

    private static final class VoiceStateRecorder implements AlphaOverlayChatClient.Listener {
        final List<Boolean> listeningStates = new ArrayList<>();
        final List<Boolean> pausedStates = new ArrayList<>();
        final List<Boolean> playbackStates = new ArrayList<>();
        final List<String> statuses = new ArrayList<>();

        @Override public void onAssistantDelta(String accumulatedText) {}
        @Override public void onAssistantDone(String finalText, boolean spoken) {}
        @Override public void onAssistantError(String message) {}
        @Override public void onVoiceState(boolean listening, String statusText) {
            listeningStates.add(listening);
            statuses.add(statusText);
        }
        @Override public void onVoicePausedChanged(boolean paused) {
            pausedStates.add(paused);
        }
        @Override public void onVoicePlaybackState(boolean speaking) {
            playbackStates.add(speaking);
        }
        @Override public void onVoiceTranscript(String transcript) {}
        @Override public void onLeaseRequested(String packageName, String appLabel) {}
        @Override public void onControlState(boolean active, String packageName, String label, int usedOps, int maxOps) {}
    }

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        AlphaDockLayoutPolicy.save(app, AlphaDockLayoutPolicy.PersistedPosition.DEFAULT);
        Settings.Global.putFloat(app.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
    }

    @Test
    public void inkDarkAndCrispLightPalettesRemoveSlateNavyTint() {
        AlphaFloatingOverlayController.OverlayPalette inkDark =
            AlphaFloatingOverlayController.resolvePalette("ink-dark", true);
        assertTrue(inkDark.isDark());
        assertEquals(0xFF111114, inkDark.surface());
        assertEquals(0xFF0B0B0B, inkDark.sheetSurface());
        assertEquals(0xFF151515, inkDark.subtle());
        assertEquals(0xFF262626, inkDark.border());
        assertEquals(0xFFFFFFFF, inkDark.ink());
        assertEquals(0xFF8F8F8F, inkDark.secondary());
        assertEquals(0xFF0000FF, inkDark.alphaBlue());
        assertEquals(0xFF8A93FF, inkDark.accent());
        assertEquals(0xFF4F4FC1, inkDark.voicePaused());
        assertEquals(0xFF4747FF, inkDark.voiceProcessing());
        assertEquals(0xFF0719FF, inkDark.voiceSpeaking());
        assertNotEquals(0xFF181A20, inkDark.surface());

        AlphaFloatingOverlayController.OverlayPalette crispLight =
            AlphaFloatingOverlayController.resolvePalette("crisp-light", false);
        assertFalse(crispLight.isDark());
        assertEquals(0xFFFFFFFF, crispLight.surface());
        assertEquals(0xFFFFFFFF, crispLight.sheetSurface());
        assertEquals(0xFFF3F3F3, crispLight.subtle());
        assertEquals(0xFFE3E3E3, crispLight.border());
        assertEquals(0xFF000000, crispLight.ink());
        assertEquals(0xFF666666, crispLight.secondary());
        assertEquals(0xFF0000FF, crispLight.alphaBlue());
        assertEquals(0xFF3B3BAE, crispLight.voicePaused());
        assertEquals(0xFF0000B8, crispLight.voiceProcessing());

        AlphaFloatingOverlayController.OverlayPalette tokyoNight =
            AlphaFloatingOverlayController.resolvePalette("tokyo-night", true);
        assertEquals(0xFF1C2131, tokyoNight.surface());
    }

    @Test
    public void layoutPolicyRoutesCameraTopRightBottomNavAppsEdgeTuckedAndHomeWideBar() {
        assertEquals(
            AlphaFloatingOverlayController.AppMode.CAMERA,
            AlphaFloatingOverlayController.resolveAppMode("ai.alphacompute.native.camera", "CameraActivity")
        );
        assertEquals(
            AlphaFloatingOverlayController.AppMode.NAVIGATION,
            AlphaFloatingOverlayController.resolveAppMode("ai.alphacompute.native.maps", "MapsActivity")
        );

        AlphaDockLayoutPolicy.ResolvedPlacement cameraPlacement = AlphaDockLayoutPolicy.resolvePlacement(
            AlphaFloatingOverlayController.AppMode.CAMERA,
            "ai.alphacompute.native.camera",
            false,
            AlphaDockLayoutPolicy.PersistedPosition.DEFAULT
        );
        assertEquals(AlphaDockLayoutPolicy.DockPlacement.BOTTOM_WIDE_BAR, cameraPlacement.placement());
        assertEquals(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, cameraPlacement.gravity());
        assertTrue(cameraPlacement.wideBar());
        assertFalse(cameraPlacement.cameraBubble());

        for (String appPkg : List.of(
            "ai.alphacompute.native.clock",
            "ai.alphacompute.native.photos",
            "ai.alphacompute.native.phone",
            "ai.alphacompute.native.messages",
            "ai.alphacompute.native.telegram",
            "ai.alphacompute.native.slack",
            "ai.alphacompute.native.signal"
        )) {
            AlphaDockLayoutPolicy.ResolvedPlacement centered = AlphaDockLayoutPolicy.resolvePlacement(
                AlphaFloatingOverlayController.AppMode.NATIVE_APP,
                appPkg,
                false,
                AlphaDockLayoutPolicy.PersistedPosition.DEFAULT
            );
            assertEquals(AlphaDockLayoutPolicy.DockPlacement.BOTTOM_WIDE_BAR, centered.placement());
            assertEquals(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, centered.gravity());
            assertEquals(0, centered.xMarginDp());
            assertEquals(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP, centered.yMarginDp());
            assertTrue(centered.wideBar());
        }

        for (String widePkg : List.of(
            "com.android.launcher3",
            "com.google.android.apps.nexuslauncher",
            "com.google.android.googlequicksearchbox",
            "ai.alphacompute.launcher",
            "ai.alphacompute.native.browser",
            "com.android.chrome"
        )) {
            AlphaDockLayoutPolicy.ResolvedPlacement wide = AlphaDockLayoutPolicy.resolvePlacement(
                AlphaFloatingOverlayController.AppMode.STANDARD,
                widePkg,
                false,
                AlphaDockLayoutPolicy.PersistedPosition.DEFAULT
            );
            assertEquals(AlphaDockLayoutPolicy.DockPlacement.BOTTOM_WIDE_BAR, wide.placement());
            assertEquals(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, wide.gravity());
            assertTrue(wide.wideBar());
        }

        AlphaDockLayoutPolicy.ResolvedPlacement notesDefault = AlphaDockLayoutPolicy.resolvePlacement(
            AlphaFloatingOverlayController.AppMode.NATIVE_APP,
            "ai.alphacompute.native.notes",
            false,
            AlphaDockLayoutPolicy.PersistedPosition.DEFAULT
        );
        assertEquals(AlphaDockLayoutPolicy.DockPlacement.BOTTOM_WIDE_BAR, notesDefault.placement());
        assertTrue(notesDefault.wideBar());

        AlphaDockLayoutPolicy.ResolvedPlacement dynamicBottomControls = AlphaDockLayoutPolicy.resolvePlacement(
            AlphaFloatingOverlayController.AppMode.STANDARD,
            "com.example.chatapp",
            false,
            AlphaDockLayoutPolicy.PersistedPosition.DEFAULT,
            false,
            true
        );
        assertEquals(AlphaDockLayoutPolicy.DockPlacement.BOTTOM_WIDE_BAR, dynamicBottomControls.placement());
        assertEquals(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, dynamicBottomControls.gravity());
        assertTrue(dynamicBottomControls.wideBar());

        AlphaDockLayoutPolicy.ResolvedPlacement homeBar = AlphaDockLayoutPolicy.resolvePlacement(
            AlphaFloatingOverlayController.AppMode.STANDARD,
            "com.android.launcher3",
            false,
            AlphaDockLayoutPolicy.PersistedPosition.DEFAULT
        );
        assertEquals(AlphaDockLayoutPolicy.DockPlacement.BOTTOM_WIDE_BAR, homeBar.placement());
        assertEquals(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, homeBar.gravity());
        assertTrue(homeBar.wideBar());

        AlphaDockLayoutPolicy.ResolvedPlacement tuckedHome = AlphaDockLayoutPolicy.resolvePlacement(
            AlphaFloatingOverlayController.AppMode.STANDARD,
            "com.android.launcher3",
            false,
            AlphaDockLayoutPolicy.PersistedPosition.DEFAULT,
            true,
            false
        );
        assertEquals(AlphaDockLayoutPolicy.DockPlacement.STOWED_PILL, tuckedHome.placement());
        assertTrue(tuckedHome.compactPill());
        assertFalse(tuckedHome.wideBar());

        AlphaDockLayoutPolicy.ResolvedPlacement activeVoiceInCamera = AlphaDockLayoutPolicy.resolvePlacement(
            AlphaFloatingOverlayController.AppMode.CAMERA,
            "ai.alphacompute.native.camera",
            true,
            AlphaDockLayoutPolicy.PersistedPosition.DEFAULT
        );
        assertEquals(AlphaDockLayoutPolicy.DockPlacement.BOTTOM_WIDE_BAR, activeVoiceInCamera.placement());
        assertTrue(activeVoiceInCamera.wideBar());

        AlphaDockLayoutPolicy.PersistedPosition dragged =
            new AlphaDockLayoutPolicy.PersistedPosition(true, AlphaDockLayoutPolicy.SnappedEdge.START, 140);
        AlphaDockLayoutPolicy.save(app, dragged);
        AlphaDockLayoutPolicy.PersistedPosition reloaded = AlphaDockLayoutPolicy.load(app);
        assertTrue(reloaded.hasCustom());
        assertEquals(AlphaDockLayoutPolicy.SnappedEdge.START, reloaded.edge());
        assertEquals(140, reloaded.yOffsetDp());

        AlphaDockLayoutPolicy.ResolvedPlacement customResolved = AlphaDockLayoutPolicy.resolvePlacement(
            AlphaFloatingOverlayController.AppMode.STANDARD,
            "com.android.launcher3",
            false,
            reloaded
        );
        assertEquals(AlphaDockLayoutPolicy.DockPlacement.USER_DRAGGED_EDGE, customResolved.placement());
        assertEquals(Gravity.BOTTOM | Gravity.START, customResolved.gravity());
        assertEquals(140, customResolved.yMarginDp());

        assertEquals(AlphaDockLayoutPolicy.SnappedEdge.BOTTOM_CENTER, AlphaDockLayoutPolicy.resolveSnappedEdge(540f, 1080, 20));
        assertEquals(AlphaDockLayoutPolicy.SnappedEdge.START, AlphaDockLayoutPolicy.resolveSnappedEdge(180f, 1080, 120));
        assertEquals(AlphaDockLayoutPolicy.SnappedEdge.END, AlphaDockLayoutPolicy.resolveSnappedEdge(900f, 1080, 120));

        assertTrue(AlphaDockLayoutPolicy.isSwipeUpToOpenSheet(6f, -90f, 72f));
        assertFalse(AlphaDockLayoutPolicy.isSwipeUpToOpenSheet(120f, -80f, 72f));
        assertFalse(AlphaDockLayoutPolicy.isSwipeUpToOpenSheet(0f, 80f, 72f));
        assertTrue(AlphaDockLayoutPolicy.isSwipeDownToStow(6f, 84f, 72f));
        AlphaDockLayoutPolicy.ResolvedPlacement stowedHome = AlphaDockLayoutPolicy.resolvePlacement(
            AlphaFloatingOverlayController.AppMode.STANDARD, "com.android.launcher3", false,
            AlphaDockLayoutPolicy.PersistedPosition.DEFAULT, true, false);
        assertEquals(AlphaDockLayoutPolicy.DockPlacement.STOWED_PILL, stowedHome.placement());
        assertEquals(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, stowedHome.gravity());
        assertEquals(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP, stowedHome.yMarginDp());
        AlphaDockLayoutPolicy.ResolvedPlacement stowedOverAppBar = AlphaDockLayoutPolicy.resolvePlacement(
            AlphaFloatingOverlayController.AppMode.NATIVE_APP, "ai.alphacompute.native.messages", false,
            AlphaDockLayoutPolicy.PersistedPosition.DEFAULT, true, true);
        assertEquals(AlphaDockLayoutPolicy.DockPlacement.STOWED_PILL, stowedOverAppBar.placement());
        assertEquals(AlphaDockLayoutPolicy.BOTTOM_NAV_CLEARANCE_DP, stowedOverAppBar.yMarginDp());
        assertFalse(AlphaDockLayoutPolicy.isSwipeDownToStow(120f, 80f, 72f));
        assertFalse(AlphaDockLayoutPolicy.isSwipeDownToStow(0f, -80f, 72f));
    }

    @Test
    public void motionAndWaveformRespectAnimatorDurationScaleReducedMotion() {
        Settings.Global.putFloat(app.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 0f);
        assertTrue(AlphaOverlayMotion.isReducedMotion(app));
        assertEquals(0L, AlphaOverlayMotion.resolveDuration(app, AlphaOverlayMotion.DURATION_RISE_MS));
        assertEquals(
            0.32f,
            AlphaDockWaveformView.computeBarScale(AlphaDockWaveformView.Phase.LISTENING, 2, 0.4f, 0.9f, true),
            0.001f
        );
        assertEquals(0.65f, AlphaShimmerLabelView.computeBlinkDotAlpha(1, 0.3f, true), 0.001f);

        Settings.Global.putFloat(app.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        assertFalse(AlphaOverlayMotion.isReducedMotion(app));
        assertEquals(460L, AlphaOverlayMotion.resolveDuration(app, AlphaOverlayMotion.DURATION_RISE_MS));
        float quiet = AlphaDockWaveformView.computeBarScale(AlphaDockWaveformView.Phase.LISTENING, 2, 0.25f, 0f, false);
        float loud = AlphaDockWaveformView.computeBarScale(AlphaDockWaveformView.Phase.LISTENING, 2, 0.25f, 1f, false);
        assertTrue(loud > quiet);
    }

    @Test
    public void shimmerThinkingDotsUseOpticalCenteringAndMonochromeDefaultColor() {
        AlphaShimmerLabelView label = new AlphaShimmerLabelView(app);
        assertEquals(0xFF9A9A9A, label.getDotColorForTest());
        assertNotEquals(0xFF8A93FF, label.getDotColorForTest());
        float opticalCenter = AlphaShimmerLabelView.computeOpticalDotCenterY(36f, -30f, 60f);
        assertEquals(25.8f, opticalCenter, 0.001f);
        assertNotEquals(30f, opticalCenter, 0.5f);
        assertEquals(30f, AlphaShimmerLabelView.computeOpticalDotCenterY(0f, -30f, 60f), 0.001f);
        assertEquals(30f, AlphaShimmerLabelView.computeOpticalDotCenterY(36f, 0f, 60f), 0.001f);
        assertEquals(1_800L, AlphaOverlayMotion.SWEEP_DURATION_MS);
        int dimmed = AlphaShimmerLabelView.blendShimmerBaseColor(0xFF000000, 0xFFFFFFFF);
        int channel = (dimmed >>> 16) & 0xFF;
        assertTrue("Expected subtle ~54% highlight veil, got " + channel, channel >= 130 && channel <= 145);
        float startTx = AlphaShimmerLabelView.computeShimmerTranslateX(200f, 0f);
        float endTx = AlphaShimmerLabelView.computeShimmerTranslateX(200f, 1f);
        assertTrue(startTx < -100f);
        assertTrue(endTx > 400f);
    }

    @Test
    public void voiceClientSupportsPauseResumeSpeakerMuteAndBargeInInterrupt() {
        List<String> calls = new ArrayList<>();
        VoiceStateRecorder listener = new VoiceStateRecorder();
        AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, listener, (plugin, method, callId, options, resolve, reject) -> {
            if (AlphaOverlayChatClientVoiceTest.answerDeviceDecoder(method, resolve)) return true;
            calls.add(method);
            if ("startRecording".equals(method)) {
                try {
                    resolve.accept(new JSONObject().put("recordingId", "rec-pause"));
                } catch (JSONException impossible) {
                    throw new AssertionError(impossible);
                }
            }
            if ("synthesizeLocal".equals(method)) {
                try {
                    resolve.accept(new JSONObject().put("playbackId", "play-1"));
                } catch (JSONException impossible) {
                    throw new AssertionError(impossible);
                }
            }
            return true;
        });

        try {
            client.toggleVoiceInput();
            assertTrue(client.isVoiceActivityActive());
            assertFalse(client.isVoicePaused());

            client.pauseVoiceCapture();
            assertTrue(client.isVoicePaused());
            assertTrue(client.isVoiceActivityActive());
            assertTrue(listener.pausedStates.contains(true));
            assertTrue(calls.contains("cancelRecording"));

            client.resumeVoiceCapture();
            assertFalse(client.isVoicePaused());
            assertTrue(client.isVoiceActivityActive());

            client.stopActiveVoiceSession();
            assertFalse(client.isVoiceActivityActive());

            client.speakText("Reading the forecast.");
            assertTrue(client.isVoiceActivityActive());

            client.interruptSpeechAndListen();
            assertTrue(calls.contains("stopPlayback"));
            assertTrue(client.isVoiceActivityActive());
            assertFalse(client.isVoicePaused());

            client.stopActiveVoiceSession();
            assertTrue(client.toggleSpeakerMuted());
            int synthBeforeMuted = calls.size();
            client.speakText("Muted reply should not synthesize");
            assertEquals(synthBeforeMuted, calls.size());
        } finally {
            client.close();
        }
    }

    @Test
    public void floatingOverlayControllerAdaptsGravityAndWaveformAcrossStates() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();

            controller.onForegroundWindowChanged("ai.alphacompute.native.camera", "CameraActivity", false, false);
            drainPlacementSettle();
            assertFalse(controller.isRootVisible());

            controller.onForegroundWindowChanged("ai.alphacompute.native.clock", "ClockActivity", false, false);
            drainPlacementSettle();
            assertTrue(controller.isRootVisible());
            assertEquals(AlphaDockLayoutPolicy.DockPlacement.BOTTOM_WIDE_BAR, controller.currentPlacement().placement());
            assertEquals(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, controller.currentWindowGravity());
            assertEquals(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP, controller.currentPlacement().yMarginDp());

            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainPlacementSettle();
            assertEquals(AlphaDockLayoutPolicy.DockPlacement.BOTTOM_WIDE_BAR, controller.currentPlacement().placement());
            assertEquals(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, controller.currentWindowGravity());

            controller.onVoiceState(true, "Listening...");
            drainFrame();
            assertEquals(AlphaDockWaveformView.Phase.LISTENING, controller.currentWaveformPhase());
            assertTrue(controller.debugDockView().getKeepScreenOn());

            controller.onVoicePausedChanged(true);
            controller.onVoiceState(false, "Paused");
            drainFrame();
            assertTrue(controller.isVoicePaused());
            assertEquals(AlphaDockWaveformView.Phase.PAUSED, controller.currentWaveformPhase());
            assertTrue(controller.debugDockView().getKeepScreenOn());

            controller.onVoicePausedChanged(false);
            controller.onVoiceState(false, "Transcribing...");
            drainFrame();
            assertEquals(AlphaDockWaveformView.Phase.TRANSCRIBING, controller.currentWaveformPhase());
            assertTrue(controller.debugDockView().getKeepScreenOn());

            controller.onVoiceState(false, "");
            controller.onVoicePlaybackState(true);
            drainFrame();
            assertEquals(AlphaDockWaveformView.Phase.SPEAKING, controller.currentWaveformPhase());
            assertTrue(controller.debugDockView().getKeepScreenOn());

            controller.onVoicePlaybackState(false);
            drainFrame();
            assertEquals(AlphaDockWaveformView.Phase.IDLE, controller.currentWaveformPhase());
            assertFalse(controller.debugDockView().getKeepScreenOn());
        } finally {
            controller.onVoicePlaybackState(false);
            controller.onVoicePausedChanged(false);
            controller.onVoiceState(false, "");
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    @Test
    public void dockAndSheetStopButtonsCancelThinkingTurnAndClearShimmer() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainFrame();

            controller.expandFromAssist("launcher", "Check my schedule", false);
            drainFrame();
            View root = controller.debugRootView();
            EditText input = root.findViewById(R.id.alpha_overlay_input);
            View send = root.findViewById(R.id.alpha_overlay_send);
            View dockCancel = controller.debugDockView().findViewById(R.id.alpha_overlay_cancel_control);

            send.performClick();
            assertTrue(controller.isTurnInFlight());
            assertTrue(controller.isActiveAssistantShimmerActive());
            assertTrue(controller.isPillShimmerActive());
            assertEquals("Stop", send.getContentDescription());
            assertFalse(root.getKeepScreenOn());

            send.performClick();
            assertFalse(controller.isTurnInFlight());
            assertFalse(controller.isActiveAssistantShimmerActive());
            assertFalse(controller.isPillShimmerActive());
            assertEquals("Talk", send.getContentDescription());

            input.setText("Summarize my inbox");
            assertEquals("Send", send.getContentDescription());
            send.performClick();
            assertTrue(controller.isTurnInFlight());
            assertTrue(controller.isActiveAssistantShimmerActive());

            controller.collapseSheet();
            assertEquals(View.VISIBLE, dockCancel.getVisibility());
            assertFalse(controller.debugDockView().findViewById(R.id.alpha_overlay_chat_actions).isShown());
            assertTrue(controller.isTurnInFlight());
            assertTrue(controller.isPillShimmerActive());

            dockCancel.performClick();
            assertFalse(controller.isTurnInFlight());
            assertFalse(controller.isActiveAssistantShimmerActive());
            assertFalse(controller.isPillShimmerActive());
            assertEquals(AlphaDockWaveformView.Phase.IDLE, controller.currentWaveformPhase());
            assertEquals(View.GONE, dockCancel.getVisibility());
        } finally {
            controller.onAssistantDone("", false);
            controller.collapseToPill();
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    private AlphaFloatingOverlayController prepareTalkDock() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        Shadows.shadowOf(app.getSystemService(android.os.UserManager.class)).setUserForeground(true);
        var controller = AlphaFloatingOverlayController.shared(app);
        controller.setSpeechDispatchForTest((plugin, method, id, options, resolve, reject) -> {
            if (AlphaOverlayChatClientVoiceTest.answerDeviceDecoder(method, resolve)) return true;
            if ("startRecording".equals(method)) resolve.accept(new JSONObject(java.util.Map.of("recordingId", id, "status", "recording")));
            else if ("cancelRecording".equals(method) || "stopPlayback".equals(method)) resolve.accept(new JSONObject());
            return true;
        });
        return controller;
    }

    private void closeTalkDock(AlphaFloatingOverlayController controller) {
        controller.chatClientForTest().stopActiveVoiceSession();
        controller.onVoiceState(false, "");
        controller.setSpeechDispatchForTest(null);
        controller.collapseToPill();
        controller.detachFallbackService(app);
        drainFrame();
        ShadowSettings.setCanDrawOverlays(false);
        ShadowChoreographer.reset();
    }

    private static void assertDockStopReceipt(AlphaFloatingOverlayController controller, String expected) {
        var output = new java.io.StringWriter();
        controller.dumpState(new java.io.PrintWriter(output));
        assertFalse(output.toString().contains("private"));
        if (BuildConfig.DEBUG) assertTrue(output.toString().contains("dockStopPending=" + expected));
        else assertFalse(output.toString().contains("dockStopPending="));
    }

    // spec/app/voice/index.md, "Story: Go where the conversation takes me"
    @Test
    @Config(shadows = AlphaOverlayChatClientVoiceTest.FrameworkResultReceiver.class)
    public void dockStopRecordsOnlyTheCurrentHandoffAtTheClick() {
        var controller = prepareTalkDock();
        var client = controller.chatClientForTest();
        try {
            controller.attachFallbackService(app);
            controller.onForegroundWindowChanged("ai.alphacompute.native.notes", "NotesActivity", false, false);
            drainPlacementSettle();
            for (boolean pending : List.of(true, false)) {
                var prefix = new AlphaVoiceContinuation.Sender(() -> {});
                controller.continueVoiceFromHandoff("native-assistant", "", "", false, prefix.transport(),
                    false, () -> true, () -> true);
                drainFrame();
                assertTrue(client.recorderStarted());
                assertTrue(client.handoffPending());
                assertDockStopReceipt(controller, "none");
                if (!pending) {
                    prefix.complete("private prefix");
                    drainFrame();
                    assertTrue(client.handoffConfirmed());
                }
                assertEquals(pending, client.handoffPending());
                var stop = controller.debugDockView().findViewById(R.id.alpha_overlay_cancel_control);
                assertEquals(View.VISIBLE, stop.getVisibility());
                assertTrue(stop.performClick());
                if (pending) prefix.complete("late private prefix");
                drainFrame();
                assertTrue(client.recorderReleased());
                assertFalse(client.handoffPending());
                assertFalse(client.handoffConfirmed());
                assertDockStopReceipt(controller, Boolean.toString(pending));
            }
            controller.onResidentChanged();
            drainFrame();
            assertDockStopReceipt(controller, "none");
        } finally {
            closeTalkDock(controller);
        }
    }

    // spec/app/voice/index.md, "Story: Hold a spoken conversation"; spec/app/voice/index.md, "Story: Go where the conversation takes me"
    @Test
    public void talkHoldsOnlyTheVisibleWindowAndCannotResumeFromAStalePlaybackCallback() throws Exception {
        var controller = prepareTalkDock();
        var client = controller.chatClientForTest();
        try {
            controller.attachFallbackService(app);
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainPlacementSettle();
            var dock = controller.debugDockView();
            var sheet = controller.debugSheetWindowRoot();
            assertFalse(dock.getKeepScreenOn());
            controller.continueVoiceFromHandoff("native-assistant", "", "", false, () -> true);
            drainFrame();
            assertTrue(client.recorderStarted());
            assertTrue(dock.getKeepScreenOn());
            controller.onForegroundWindowChanged("ai.alphacompute.native.notes", "NotesActivity", false, false);
            drainPlacementSettle();
            assertTrue(dock.getKeepScreenOn());
            controller.expandFromAssist("launcher", "", false);
            drainFrame();
            assertTrue(controller.isSheetWindowAttached());
            assertTrue(sheet.getKeepScreenOn());
            assertFalse(dock.getKeepScreenOn());
            controller.collapseSheet();
            drainFrame();
            assertFalse(sheet.getKeepScreenOn());
            assertTrue(dock.getKeepScreenOn());
            controller.onResidentChanged();
            drainFrame();
            assertFalse(client.isVoiceActivityActive());
            assertFalse(dock.getKeepScreenOn());

            var playback = new Thread(() -> client.speakText("Test reply"));
            playback.start();
            playback.join(5000L);
            assertFalse(playback.isAlive());
            assertTrue(client.isVoiceActivityActive());
            client.stopActiveVoiceSession();
            drainFrame();
            assertFalse(dock.getKeepScreenOn());
            assertFalse(client.isVoiceActivityActive());

            controller.onVoiceState(true, "Listening...");
            drainFrame();
            assertTrue(dock.getKeepScreenOn());
            controller.detachFallbackService(app);
            drainFrame();
            assertNull(controller.debugDockView());
            assertFalse(dock.getKeepScreenOn());
            assertFalse(sheet.getKeepScreenOn());
            controller.onVoiceState(false, "");
            controller.attachFallbackService(app);
            drainFrame();
            assertFalse(controller.debugDockView().getKeepScreenOn());
        } finally {
            closeTalkDock(controller);
        }
    }

    @Test
    public void breathingRingCancelsWhenSheetOpensOrOverlayBecomesHiddenOrProtected() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainFrame();

            controller.onVoiceState(true, "Listening...");
            drainFrame();
            assertTrue(controller.isBreathingRingRunning());
            controller.onVoiceState(true, "Still listening...");
            drainFrame();
            View ring = ReflectionHelpers.getField(controller, "pillRingFrame");
            int brightness = ring.getBackground().getAlpha();
            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(300));
            assertNotEquals(brightness, ring.getBackground().getAlpha());

            controller.expandFromAssist("launcher", "", false);
            drainFrame();
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
            assertFalse(controller.isBreathingRingRunning());

            controller.collapseToPill();
            drainFrame();
            assertEquals(AlphaFloatingOverlayController.Mode.VOICE_ACTIVE, controller.currentMode());
            assertTrue(controller.isBreathingRingRunning());

            var beforeProtected = controller.debugDockView();
            controller.onForegroundWindowChanged("com.android.packageinstaller", "InstallActivity", false, false);
            drainFrame();
            assertFalse(controller.isBreathingRingRunning());
            assertFalse(beforeProtected.getKeepScreenOn());

            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainFrame();
            controller.onVoiceState(true, "Listening...");
            drainFrame();
            assertTrue(controller.isBreathingRingRunning());

            controller.onForegroundWindowChanged("ai.alphacompute.native.notes", "NotesActivity", true, false);
            drainFrame();
            assertFalse(controller.isBreathingRingRunning());

            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainFrame();
            controller.onVoiceState(true, "Listening...");
            drainFrame();
            assertTrue(controller.isBreathingRingRunning());

            int[] loc = new int[2];
            controller.debugRootView().getLocationOnScreen(loc);
            controller.onDodgeCoordinates(loc[0], loc[1], 250L);
            drainFrame();
            assertFalse(controller.isBreathingRingRunning());
            assertFalse(controller.debugDockView().getKeepScreenOn());

            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(300));
            assertTrue(controller.isBreathingRingRunning());
            assertTrue(controller.debugDockView().getKeepScreenOn());
        } finally {
            controller.onVoiceState(false, "");
            controller.collapseToPill();
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    // spec/app/assistant/entry.md, "Story: Summon my assistant from anywhere on the phone"
    @Test
    public void setupSurfacesIncludeWelcomeAndProvisioningButExcludeOrdinarySettings() {
        assertTrue(AlphaFloatingOverlayController.isOnboardingOrSetupSurface(
            "ai.alphacompute.os.settings",
            "ai.alphacompute.os.settings.AlphaWelcomeActivity"
        ));
        assertTrue(AlphaFloatingOverlayController.isOnboardingOrSetupSurface(
            "ai.alphacompute.os.settings",
            ".AlphaWelcomeActivity"
        ));
        assertTrue(AlphaFloatingOverlayController.isOnboardingOrSetupSurface(
            "com.google.android.setupwizard",
            "SetupWizardActivity"
        ));
        assertTrue(AlphaFloatingOverlayController.isOnboardingOrSetupSurface(
            "com.android.provision",
            "DefaultActivity"
        ));
        assertFalse(AlphaFloatingOverlayController.isOnboardingOrSetupSurface(
            "ai.alphacompute.os.settings",
            "ai.alphacompute.os.settings.AlphaSettingsHubActivity"
        ));
        assertFalse(AlphaFloatingOverlayController.isOnboardingOrSetupSurface(
            "com.android.launcher3",
            "Launcher"
        ));
    }

    // spec/app/assistant/entry.md, "Story: Summon my assistant from anywhere on the phone"
    @Test
    public void floatingOverlayAutoHidesOnWelcomeActivityAndSetupWizardAndRestoresOnExit() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainFrame();
            assertFalse(controller.isSensitiveHidden());
            assertTrue(controller.isRootVisible());

            controller.onForegroundWindowChanged(
                "ai.alphacompute.os.settings",
                "ai.alphacompute.os.settings.AlphaWelcomeActivity",
                false,
                false
            );
            drainFrame();
            assertTrue(controller.isSensitiveHidden());
            assertFalse(controller.isRootVisible());

            controller.onForegroundWindowChanged(
                "ai.alphacompute.os.settings",
                "",
                false,
                false
            );
            drainFrame();
            assertTrue(controller.isSensitiveHidden());
            assertFalse(controller.isRootVisible());

            controller.onAccessibilityDisconnected();
            drainFrame();
            assertTrue(controller.isSensitiveHidden());
            assertFalse(controller.isRootVisible());

            controller.onForegroundWindowChanged(
                "ai.alphacompute.os.settings",
                "ai.alphacompute.os.settings.AlphaSettingsHubActivity",
                false,
                false
            );
            drainFrame();
            assertFalse(controller.isSensitiveHidden());
            assertTrue(controller.isRootVisible());

            controller.onForegroundWindowChanged(
                "com.google.android.setupwizard",
                "com.google.android.setupwizard.SetupWizardActivity",
                false,
                false
            );
            drainFrame();
            assertTrue(controller.isSensitiveHidden());
            assertFalse(controller.isRootVisible());

            controller.onForegroundWindowChanged("com.x8bit.bitwarden", "", false, false);
            drainFrame();
            assertTrue(controller.isSensitiveHidden());
            controller.onForegroundWindowChanged("", "", false, false);
            drainFrame();
            assertTrue(controller.isSensitiveHidden());
            assertFalse(controller.isRootVisible());

            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainFrame();
            assertFalse(controller.isSensitiveHidden());
            assertTrue(controller.isRootVisible());
        } finally {
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    // spec/app/assistant/entry.md, "Story: Summon my assistant from anywhere on the phone"
    @Test
    public void setupStateDistinguishesUnknownSettingsFromAnOrdinaryApp() {
        assertTrue(AlphaFloatingOverlayController.isOnboardingOrSetupSurface(
            "com.android.launcher3",
            "Launcher",
            true,
            false
        ));
        assertTrue(AlphaFloatingOverlayController.isOnboardingOrSetupSurface(
            "",
            "",
            false,
            true
        ));
        assertTrue(AlphaFloatingOverlayController.isOnboardingOrSetupSurface(
            "ai.alphacompute.os.settings",
            "",
            false,
            true
        ));
        assertFalse(AlphaFloatingOverlayController.isOnboardingOrSetupSurface(
            "ai.alphacompute.os.settings",
            "ai.alphacompute.os.settings.AlphaSettingsHubActivity",
            false,
            true
        ));
        assertFalse(AlphaFloatingOverlayController.isOnboardingOrSetupSurface(
            "com.android.launcher3",
            "Launcher",
            false,
            true
        ));
        assertFalse(AlphaFloatingOverlayController.isOnboardingOrSetupSurface(
            "ai.alphacompute.os.settings",
            "",
            false,
            false
        ));
    }

    // spec/app/assistant/entry.md, "Story: Summon my assistant from anywhere on the phone"
    @Test
    public void floatingOverlaySuppressesDuringIncompleteUserSetupAndIncompleteOobeStatus() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        Signature coreSig = new Signature(new byte[] {0x41, 0x4C, 0x50, 0x48});
        installSignedPackage(app.getPackageName(), coreSig);
        installSignedPackage("ai.alphacompute.os.settings", coreSig);
        final boolean[] oobeCompleted = {false};
        ShadowContentResolver.registerProviderInternal("ai.alphacompute.os.settings.oobe", new ContentProvider() {
            @Override public boolean onCreate() {
                return true;
            }

            @Override public Cursor query(
                Uri uri,
                String[] projection,
                String selection,
                String[] selectionArgs,
                String sortOrder
            ) {
                MatrixCursor cursor = new MatrixCursor(new String[] {"oobe_completed", "configured"});
                int flag = oobeCompleted[0] ? 1 : 0;
                cursor.addRow(new Object[] {flag, flag});
                return cursor;
            }

            @Override public String getType(Uri uri) {
                return null;
            }

            @Override public Uri insert(Uri uri, ContentValues values) {
                return null;
            }

            @Override public int delete(Uri uri, String selection, String[] selectionArgs) {
                return 0;
            }

            @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
                return 0;
            }
        });
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            Settings.Secure.putInt(app.getContentResolver(), AlphaFloatingOverlayController.SETTING_USER_SETUP_COMPLETE, 0);
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            controller.attachFallbackService(app);
            drainFrame();
            assertTrue(controller.isSensitiveHidden());
            assertFalse(controller.isRootVisible());

            Settings.Secure.putInt(app.getContentResolver(), AlphaFloatingOverlayController.SETTING_USER_SETUP_COMPLETE, 1);
            controller.onForegroundWindowChanged("ai.alphacompute.os.settings", "", false, false);
            drainFrame();
            assertTrue(controller.isSensitiveHidden());
            assertFalse(controller.isRootVisible());

            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainFrame();
            assertFalse(controller.isSensitiveHidden());
            assertTrue(controller.isRootVisible());

            controller.onForegroundWindowChanged("", "", false, false);
            drainFrame();
            assertFalse(controller.isSensitiveHidden());
            assertTrue(controller.isRootVisible());

            controller.onForegroundWindowChanged("ai.alphacompute.os.settings", "", false, false);
            drainFrame();
            assertTrue(controller.isSensitiveHidden());
            oobeCompleted[0] = true;
            controller.attachFallbackService(app);
            drainFrame();
            assertFalse(controller.isSensitiveHidden());
            assertTrue(controller.isRootVisible());

            oobeCompleted[0] = false;
            controller.expandFromAssist("launcher", "", false);
            drainFrame();
            assertFalse(controller.isSheetExpanded());
            assertTrue(controller.isSensitiveHidden());
            oobeCompleted[0] = true;
            controller.expandFromAssist("launcher", "", false);
            drainFrame();
            assertTrue(controller.isSheetExpanded());
            oobeCompleted[0] = false;
            controller.attachFallbackService(app);
            drainFrame();
            assertFalse(controller.isSheetExpanded());
            oobeCompleted[0] = true;

            controller.onForegroundWindowChanged("com.example.private", "Secret", true, false);
            drainFrame();
            controller.attachFallbackService(app);
            drainFrame();
            assertTrue(controller.isSensitiveHidden());
            assertFalse(controller.isRootVisible());

            controller.onForegroundWindowChanged("ai.alphacompute.os.settings", "", false, false);
            drainFrame();
            assertFalse(controller.isSensitiveHidden());
            assertTrue(controller.isRootVisible());
        } finally {
            oobeCompleted[0] = true;
            Settings.Secure.putInt(app.getContentResolver(), AlphaFloatingOverlayController.SETTING_USER_SETUP_COMPLETE, 1);
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    // spec/app/assistant/entry.md, "Story: Summon my assistant from anywhere on the phone"
    @Test
    public void androidSetupCompletionRestoresTheColdFallbackWithoutReplayingAssist() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        Shadows.shadowOf(app.getSystemService(android.os.UserManager.class)).setUserForeground(true);
        var resolver = app.getContentResolver();
        var setup = AlphaFloatingOverlayController.SETTING_USER_SETUP_COMPLETE;
        Settings.Secure.putInt(resolver, setup, 0);
        var controller = new AlphaFloatingOverlayController(app, () -> null);
        try {
            controller.chatClientForTest().configureAgentForTest(() -> null, () -> {}, ready -> () -> {}, 15_000L, 200L);
            controller.attachFallbackService(app);
            controller.expandFromAssist("gesture", null, true);
            drainFrame();
            assertTrue(controller.isSensitiveHidden());
            assertFalse(controller.isRootVisible());
            assertFalse(controller.hasPendingExpand());
            assertFalse(controller.chatClientForTest().isVoiceActivityActive());

            // Android completes after Alpha. No service restart, unlock or window report follows.
            Settings.Secure.putInt(resolver, setup, 1);
            resolver.notifyChange(Settings.Secure.getUriFor(setup), null);
            drainFrame();
            assertFalse(controller.isSensitiveHidden());
            assertTrue(controller.isRootVisible());
            assertEquals(AlphaFloatingOverlayController.Mode.PILL, controller.currentMode());
            assertFalse(controller.chatClientForTest().isVoiceActivityActive());
            assertFalse(controller.isTurnInFlight());
        } finally {
            controller.detachFallbackService(app);
            drainFrame();
            controller.chatClientForTest().close();
            Settings.Secure.putInt(resolver, setup, 1);
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    @Test
    public void voiceReadyHonorsDirectBootUpdatePauseAndOwnerStopWithOneAdmission() {
        AlphaAgentService.clearOwnerStopped(app);
        var users = Shadows.shadowOf(app.getSystemService(android.os.UserManager.class));
        var admissions = new AtomicInteger();
        RuntimeUpdatePause.configureStartAdmission(() -> false);
        try {
            assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "local"));
            RuntimeUpdatePause.configureStartAdmission(() -> {
                admissions.incrementAndGet();
                return false;
            });
            users.setUserUnlocked(false);
            AlphaVoiceInteractionService.startReadyServices(app);
            assertEquals(0, admissions.get());

            users.setUserUnlocked(true);
            AlphaVoiceInteractionService.startReadyServices(app);
            assertEquals(1, admissions.get());

            AlphaAgentService.stopAgent(app);
            AlphaVoiceInteractionService.startReadyServices(app);
            assertTrue(AlphaAgentService.isOwnerStopped(app));
            assertEquals(1, admissions.get());
        } finally {
            users.setUserUnlocked(true);
            RuntimeUpdatePause.configureStartAdmission(() -> true);
            AlphaAgentService.clearOwnerStopped(app);
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    public void settingsQueryWaitsForUnlockedAssistAndRefreshesBeforeColdCapture() {
        Signature coreSig = new Signature(new byte[] {0x41, 0x4C, 0x50, 0x48});
        installSignedPackage(app.getPackageName(), coreSig);
        ProviderInfo info = new ProviderInfo();
        info.packageName = "ai.alphacompute.os.settings";
        info.name = info.packageName + ".ThemeProvider";
        info.authority = info.packageName + ".theme";
        info.exported = true;
        installSignedPackage(info.packageName, coreSig);
        Shadows.shadowOf(app.getPackageManager()).addOrUpdateProvider(info);
        var reads = new AtomicInteger();
        ShadowContentResolver.registerProviderInternal(info.authority, new ContentProvider() {
            @Override public boolean onCreate() { return true; }
            @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
                var row = new MatrixCursor(new String[] {AlphaFloatingOverlayController.COLUMN_SEE_SCREEN_ENABLED});
                row.addRow(new Object[] {reads.incrementAndGet() == 1 ? 1 : 0});
                return row;
            }
            @Override public String getType(Uri uri) { return null; }
            @Override public Uri insert(Uri uri, ContentValues values) { return null; }
            @Override public int delete(Uri uri, String selection, String[] args) { return 0; }
            @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { return 0; }
        });
        var controller = new AlphaFloatingOverlayController(app, null);
        assertEquals(0, reads.get());
        assertFalse(controller.isSeeScreenEnabled());

        var users = Shadows.shadowOf(app.getSystemService(android.os.UserManager.class));
        users.setUserUnlocked(false);
        try {
            assertNull(controller.prepareExternalScreen());
            assertEquals(0, reads.get());
        } finally {
            users.setUserUnlocked(true);
        }
        controller.prepareExternalScreen();
        assertEquals(1, reads.get());
        var consent = controller.ambientScreenConsent();
        assertTrue(consent.getAsBoolean());
        assertNull(controller.prepareExternalScreen());
        assertEquals(2, reads.get());
        assertFalse(consent.getAsBoolean());
    }

    private void installSignedPackage(String packageName, Signature signature) {
        PackageInfo info = new PackageInfo();
        info.packageName = packageName;
        info.applicationInfo = new ApplicationInfo();
        info.applicationInfo.packageName = packageName;
        info.signatures = new Signature[] {signature};
        info.signingInfo = new SigningInfo();
        Shadows.shadowOf(info.signingInfo).setSignatures(info.signatures);
        Shadows.shadowOf(app.getPackageManager()).installPackage(info);
    }

    @Test
    public void expandedSheetHasNoAutoChipAboveComposer() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainFrame();

            controller.expandFromAssist("launcher", "", false);
            drainFrame();
            View root = controller.debugRootView();
            View screenChip = root.findViewById(R.id.alpha_overlay_screen_chip);
            View seeScreenHeader = root.findViewById(R.id.alpha_overlay_see_screen);
            View privacyBadge = root.findViewById(R.id.alpha_overlay_privacy_badge);
            assertEquals(View.GONE, screenChip.getVisibility());
            assertNull(seeScreenHeader);
            assertEquals(View.GONE, privacyBadge.getVisibility());
        } finally {
            controller.collapseToPill();
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    // spec/app/assistant/entry.md, "Story: Summon my assistant from anywhere on the phone"
    @Test
    public void fullScreenAssistantOnlyHidesTheIdlePill() {
        assertTrue(AlphaFloatingOverlayController.isFullScreenAssistantSurface("ai.alphacompute.native.assistant"));
        assertTrue(AlphaFloatingOverlayController.isFullScreenAssistantSurface(" AI.AlphaCompute.Native.Assistant "));
        assertFalse(AlphaFloatingOverlayController.isFullScreenAssistantSurface("com.android.launcher3"));
        assertFalse(AlphaFloatingOverlayController.isFullScreenAssistantSurface("ai.alphacompute.native.notes"));
        assertFalse(AlphaFloatingOverlayController.isFullScreenAssistantSurface(""));
        assertFalse(AlphaFloatingOverlayController.isFullScreenAssistantSurface(null));

        assertTrue(AlphaFloatingOverlayController.shouldHideAmbientPillForSurface(
            true, false, true, false, false, AlphaFloatingOverlayController.Mode.PILL
        ));
        assertFalse(AlphaFloatingOverlayController.shouldHideAmbientPillForSurface(
            true, false, true, false, true, AlphaFloatingOverlayController.Mode.VOICE_ACTIVE
        ));
        assertFalse(AlphaFloatingOverlayController.shouldHideAmbientPillForSurface(
            true, false, true, true, false, AlphaFloatingOverlayController.Mode.CONTROL_ACTIVE
        ));
        assertFalse(AlphaFloatingOverlayController.shouldHideAmbientPillForSurface(
            true, false, true, false, false, AlphaFloatingOverlayController.Mode.LEASE_PROMPT
        ));
        assertFalse(AlphaFloatingOverlayController.shouldHideAmbientPillForSurface(
            true, false, true, false, false, AlphaFloatingOverlayController.Mode.SHEET
        ));
        assertFalse(AlphaFloatingOverlayController.shouldHideAmbientPillForSurface(
            true, false, false, false, false, AlphaFloatingOverlayController.Mode.PILL
        ));
    }

    // spec/app/assistant/entry.md, "Story: Summon my assistant from anywhere on the phone"
    @Test
    public void floatingOverlayAutoHidesOnFullScreenAssistantAndRestoresOnExit() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainFrame();
            assertTrue(controller.isRootVisible());
            assertFalse(controller.isSensitiveHidden());
            assertFalse(controller.isAssistantForegroundHidden());

            controller.expandFromAssist("launcher", "", false);
            drainFrame();
            assertTrue(controller.isSheetExpanded());

            controller.onForegroundWindowChanged(
                "ai.alphacompute.native.assistant",
                "ai.alphacompute.native.assistant.AssistantActivity",
                false,
                false
            );
            drainFrame();
            assertFalse(controller.isSheetExpanded());
            assertFalse(controller.isSensitiveHidden());
            assertTrue(controller.isAssistantForegroundHidden());
            assertFalse(controller.isRootVisible());

            var session = new AlphaVoiceInteractionSession(app, new AlphaVoiceInteractionSessionService.WarmOverlayWebViewPool(app));
            var visit = session.new CoreAssistVisit();
            ReflectionHelpers.setField(session, "coreAssistVisit", visit);
            controller.expandFromAssist(null, AlphaFloatingOverlayController.PillAction.TYPE, visit);
            drainFrame();
            assertTrue(controller.isSheetExpanded());
            ReflectionHelpers.setField(visit, "localAssistant", true);
            controller.beginAssistantTurnForTest();
            controller.onAssistantDone("Done.", false);
            drainFrame();
            ReflectionHelpers.setField(session, "coreAssistVisit", null);
            controller.collapseSheet();
            drainFrame();
            assertFalse(controller.isRootVisible());
            assertFalse(controller.isSheetWindowAttached());
            assertTrue((controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0);
            controller.expandFromAssist("gesture", "", false);
            drainFrame();
            assertTrue(controller.isSheetExpanded());
            assertTrue(controller.isRootVisible());
            controller.endAssist(visit);
            drainFrame();
            assertTrue(controller.isSheetExpanded());
            assertEquals(1L, collectAllTextViews(controller.debugSheetWindowRoot().findViewById(R.id.alpha_overlay_messages))
                .stream().filter(view -> "Done.".equals(view.getText().toString().trim())).count());
            controller.collapseSheet();
            drainFrame();
            assertFalse(controller.isRootVisible());
            controller.onResidentChanged();
            drainFrame();
            controller.expandFromAssist("gesture", "", false);
            drainFrame();
            assertTrue(controller.isSheetExpanded());
            assertTrue(collectAllTextViews(controller.debugSheetWindowRoot().findViewById(R.id.alpha_overlay_messages))
                .stream().noneMatch(view -> "Done.".equals(view.getText().toString().trim())));
            controller.collapseSheet();
            drainFrame();

            controller.onVoiceState(true, "Listening...");
            drainFrame();
            assertTrue(controller.isAssistantForegroundHidden());
            assertTrue(controller.isRootVisible());
            assertEquals(AlphaFloatingOverlayController.Mode.VOICE_ACTIVE, controller.currentMode());

            controller.onVoiceState(false, "");
            drainFrame();
            assertTrue(controller.isAssistantForegroundHidden());
            assertFalse(controller.isRootVisible());

            controller.onForegroundWindowChanged(
                "ai.alphacompute.native.notes",
                "ai.alphacompute.native.notes.NotesActivity",
                false,
                false
            );
            drainFrame();
            assertFalse(controller.isAssistantForegroundHidden());
            assertFalse(controller.isSensitiveHidden());
            assertTrue(controller.isRootVisible());

            controller.onForegroundWindowChanged(
                "ai.alphacompute.native.assistant",
                "ai.alphacompute.native.assistant.AssistantActivity",
                false,
                false
            );
            drainFrame();
            assertTrue(controller.isAssistantForegroundHidden());
            assertFalse(controller.isRootVisible());

            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainFrame();
            assertFalse(controller.isAssistantForegroundHidden());
            assertTrue(controller.isRootVisible());
        } finally {
            controller.onVoiceState(false, "");
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            controller.collapseToPill();
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    @Test
    public void externalKeyboardDiscardsHiddenDockSpeechButLeavesTheOpenSheetAlone() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        var controller = AlphaFloatingOverlayController.shared(app);
        var client = controller.chatClientForTest();
        var calls = new ArrayList<String>();
        var words = new ArrayList<String>();
        var result = new java.util.concurrent.atomic.AtomicReference<java.util.function.Consumer<JSONObject>>();
        controller.setSpeechDispatchForTest((plugin, method, id, options, resolve, reject) -> {
            if (AlphaOverlayChatClientVoiceTest.answerDeviceDecoder(method, resolve)) return true;
            calls.add(method);
            switch (method) {
                case "startRecording" -> resolve.accept(new JSONObject(java.util.Map.of("recordingId", id, "status", "recording")));
                case "transcribeLocalRecording" -> result.set(resolve);
                case "liveCaptureStatus", "stopRecording", "cancelRecording", "discardRecording", "cancel" -> resolve.accept(new JSONObject());
                default -> throw new AssertionError(method);
            }
            return true;
        });
        try {
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("ai.alphacompute.native.clock", "ClockActivity", false, false);
            drainPlacementSettle();
            for (boolean finishing : List.of(false, true)) {
                calls.clear();
                client.toggleAmbientVoiceInput(words::add);
                assertTrue(client.recorderStarted());
                if (finishing) assertTrue(client.finishCurrentRecording());
                controller.onOverlayEnvironmentChanged(false, true, false);
                if (finishing) result.get().accept(new JSONObject(java.util.Map.of("text", "late words")));
                drainPlacementSettle();
                assertTrue(controller.isExternalImeVisible());
                assertFalse(controller.isRootVisible());
                assertFalse(controller.debugDockView().getKeepScreenOn());
                assertTrue(calls.contains(finishing ? "cancel" : "cancelRecording"));
                assertTrue(client.recorderReleased());
                assertFalse(client.isVoiceActivityActive());
                controller.startInPlaceDockVoiceForTest();
                assertFalse(client.isVoiceActivityActive());
                controller.onOverlayEnvironmentChanged(false, false, false);
                drainPlacementSettle();
                assertTrue(controller.isRootVisible());
                assertEquals(1, java.util.Collections.frequency(calls, "startRecording"));
                assertTrue(words.isEmpty());
            }
            controller.debugRootView().findViewById(R.id.alpha_floating_pill).performClick();
            drainPlacementSettle();
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
            client.toggleVoiceInput(words::add);
            controller.onOverlayEnvironmentChanged(false, true, false);
            drainPlacementSettle();
            assertTrue(client.recorderStarted());
        } finally {
            client.stopActiveVoiceSession();
            controller.setSpeechDispatchForTest(null);
            controller.onOverlayEnvironmentChanged(false, false, false);
            controller.collapseToPill();
            controller.detachFallbackService(app);
            drainFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    @Test
    public void tuckToThreeIconCompactPillAndInPlaceVoiceBarAndAutoHideOsSurfaces() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        assertTrue(ai.alphacompute.control.AlphaAccessibilityService.isRecentsOrSystemUiActivity(
            "com.android.systemui",
            "NotificationShade"
        ));
        assertTrue(ai.alphacompute.control.AlphaAccessibilityService.isRecentsOrSystemUiActivity(
            "com.google.android.apps.nexuslauncher",
            "com.android.quickstep.RecentsActivity"
        ));
        assertFalse(ai.alphacompute.control.AlphaAccessibilityService.isRecentsOrSystemUiActivity(
            "com.example.bank",
            "com.example.bank.AccountOverviewActivity"
        ));
        assertFalse(ai.alphacompute.control.AlphaAccessibilityService.isLauncherOverviewMarker(
            "com.google.android.apps.nexuslauncher:id/overview_actions_view",
            null,
            null
        ));
        assertTrue(ai.alphacompute.control.AlphaAccessibilityService.isLauncherOverviewMarker(
            "com.google.android.apps.nexuslauncher:id/overview_panel",
            null,
            null
        ));
        assertTrue(ai.alphacompute.control.AlphaAccessibilityService.isLauncherOverviewMarker(
            "com.google.android.apps.nexuslauncher:id/action_screenshot",
            "Screenshot",
            null
        ));
        assertTrue(ai.alphacompute.control.AlphaAccessibilityService.isLauncherOverviewMarker(
            null,
            "Clear all",
            null
        ));
        assertTrue(ai.alphacompute.control.AlphaAccessibilityService.isBottomInteractiveBounds(
            new android.graphics.Rect(100, 2240, 300, 2360),
            2400,
            2.75f
        ));
        assertFalse(ai.alphacompute.control.AlphaAccessibilityService.isBottomInteractiveBounds(
            new android.graphics.Rect(100, 200, 300, 320),
            2400,
            2.75f
        ));

        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged(
                "com.google.android.apps.nexuslauncher",
                "com.google.android.apps.nexuslauncher.NexusLauncherActivity",
                false,
                false
            );
            drainFrame();

            View root = controller.debugRootView();
            View pill = root.findViewById(R.id.alpha_floating_pill);
            View kbBtn = root.findViewById(R.id.alpha_overlay_keyboard);
            View actions = root.findViewById(R.id.alpha_overlay_chat_actions);
            View micBtn = root.findViewById(R.id.alpha_overlay_mic);
            View muteBtn = root.findViewById(R.id.alpha_overlay_mute);
            View pauseBtn = root.findViewById(R.id.alpha_overlay_pause);
            View cancelBtn = root.findViewById(R.id.alpha_overlay_cancel_control);
            View waveform = root.findViewById(R.id.alpha_overlay_waveform);

            assertEquals(AlphaDockLayoutPolicy.DockPlacement.BOTTOM_WIDE_BAR, controller.currentPlacement().placement());
            assertEquals(View.GONE, kbBtn.getVisibility());
            assertEquals(View.VISIBLE, micBtn.getVisibility());
            assertTrue(actions.isShown());

            controller.stowDockForTest();
            drainFrame();
            assertTrue(controller.isPillStowed());
            assertEquals(AlphaDockLayoutPolicy.DockPlacement.STOWED_PILL, controller.currentPlacement().placement());
            assertEquals(View.GONE, kbBtn.getVisibility());
            assertFalse(actions.isShown());
            assertEquals(View.GONE, micBtn.getVisibility());
            assertEquals("Show Ask Alpha", String.valueOf(root.findViewById(R.id.alpha_floating_pill).getContentDescription()));

            controller.onVoiceState(true, "Listening...");
            drainFrame();
            assertEquals(AlphaFloatingOverlayController.Mode.VOICE_ACTIVE, controller.currentMode());
            assertEquals(View.VISIBLE, waveform.getVisibility());
            assertEquals(View.VISIBLE, muteBtn.getVisibility());
            assertEquals(View.VISIBLE, pauseBtn.getVisibility());
            assertEquals(View.VISIBLE, cancelBtn.getVisibility());
            assertEquals(View.GONE, micBtn.getVisibility());
            assertEquals(View.GONE, kbBtn.getVisibility());
            assertFalse(actions.isShown());

            controller.onVoicePausedChanged(true);
            controller.onVoiceState(false, "Paused");
            drainFrame();
            assertTrue(controller.isVoicePaused());
            assertEquals(AlphaFloatingOverlayController.Mode.VOICE_ACTIVE, controller.currentMode());
            for (android.widget.TextView tv : collectAllTextViews(root)) {
                assertFalse("Paused".equalsIgnoreCase(tv.getText().toString().trim()) && tv.getVisibility() == View.VISIBLE);
            }

            controller.onVoicePausedChanged(false);
            controller.onVoiceState(false, "");
            drainFrame();
            assertEquals(AlphaFloatingOverlayController.Mode.PILL, controller.currentMode());
            assertTrue(controller.isPillStowed());
            assertEquals(AlphaDockLayoutPolicy.DockPlacement.STOWED_PILL, controller.currentPlacement().placement());

            controller.onForegroundWindowChanged(
                "com.google.android.googlequicksearchbox",
                "com.google.android.apps.search.googleapp.launcher.minusone.activity.MinusOneActivity",
                false,
                false
            );
            drainFrame();
            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(220));
            drainFrame();
            assertTrue(controller.isPillStowed());
            assertEquals(AlphaDockLayoutPolicy.DockPlacement.STOWED_PILL, controller.currentPlacement().placement());

            controller.onForegroundWindowChanged(
                "ai.alphacompute.native.notes",
                "NotesActivity",
                false,
                false
            );
            drainFrame();
            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(220));
            drainFrame();
            assertEquals(AlphaDockLayoutPolicy.DockPlacement.STOWED_PILL, controller.currentPlacement().placement());
            assertEquals(View.GONE, kbBtn.getVisibility());
            assertEquals(View.GONE, micBtn.getVisibility());
            assertEquals("Show Ask Alpha", String.valueOf(root.findViewById(R.id.alpha_floating_pill).getContentDescription()));

            controller.onForegroundWindowChanged(
                "com.google.android.apps.nexuslauncher",
                "com.google.android.apps.nexuslauncher.NexusLauncherActivity",
                false,
                false
            );
            drainFrame();
            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(220));
            drainFrame();
            assertTrue(controller.isPillStowed());
            assertEquals(AlphaDockLayoutPolicy.DockPlacement.STOWED_PILL, controller.currentPlacement().placement());

            controller.unstowDockForTest();
            drainFrame();
            assertFalse(controller.isPillStowed());
            assertEquals(AlphaDockLayoutPolicy.DockPlacement.BOTTOM_WIDE_BAR, controller.currentPlacement().placement());
            assertTrue(actions.isShown());

            controller.onControlState(true, "ai.alphacompute.native.notes", "Notes", 1, 2);
            drainFrame();
            assertFalse(actions.isShown());
            controller.onControlState(false, "", "", 0, 0);
            drainFrame();
            assertTrue(actions.isShown());

            controller.onOverlayEnvironmentChanged(true, false, false);
            drainFrame();
            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(160));
            drainFrame();
            assertTrue(controller.isSystemOverlayHidden());
            assertFalse(controller.isRootVisible());

            controller.onOverlayEnvironmentChanged(false, false, false);
            drainFrame();
            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(100));
            drainFrame();
            assertFalse(controller.isSystemOverlayHidden());
            assertTrue(controller.isRootVisible());

            controller.onOverlayEnvironmentChanged(false, true, false);
            drainFrame();
            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(160));
            drainFrame();
            assertTrue(controller.isExternalImeVisible());
            assertFalse(controller.isRootVisible());
            int behindKeyboard = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM;
            assertEquals(behindKeyboard, controller.currentWindowFlags() & behindKeyboard);

            controller.onOverlayEnvironmentChanged(false, false, false);
            drainFrame();
            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(100));
            drainFrame();
            assertFalse(controller.isExternalImeVisible());
            assertTrue(controller.isRootVisible());
            assertEquals(behindKeyboard, controller.currentWindowFlags() & behindKeyboard);

            pill.performClick();
            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(100));
            drainFrame();
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
            assertEquals(0, controller.currentWindowFlags() & behindKeyboard);

            controller.collapseToPill();
            drainFrame();
            assertEquals(AlphaFloatingOverlayController.Mode.PILL, controller.currentMode());
            assertEquals(behindKeyboard, controller.currentWindowFlags() & behindKeyboard);
            assertFalse(controller.isPillStowed());
            assertEquals(AlphaDockLayoutPolicy.DockPlacement.BOTTOM_WIDE_BAR, controller.currentPlacement().placement());
        } finally {
            controller.onOverlayEnvironmentChanged(false, false, false);
            controller.onVoiceState(false, "");
            controller.collapseToPill();
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    @Test
    public void overlapWindowHandoverKeepsDockOpaqueAndCleansUpWithoutLeak() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        Settings.Global.putFloat(app.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.google.android.apps.nexuslauncher", "NexusLauncherActivity", false, false);
            drainPlacementSettle();

            View dock = controller.debugDockView();
            View pill = dock.findViewById(R.id.alpha_floating_pill);
            assertNotNull(dock);
            assertNotNull(pill);
            assertFalse(controller.isSheetWindowAttached());
            assertEquals(1f, pill.getAlpha(), 0.001f);

            controller.expandFromAssist("launcher", "", false);
            drainFrame();
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
            assertTrue(controller.isSheetWindowAttached());
            View sheetRoot = controller.debugSheetWindowRoot();
            assertNotNull(sheetRoot);
            View sheetCard = sheetRoot.findViewById(R.id.alpha_floating_sheet);
            assertNotNull(sheetCard);
            assertEquals(1f, sheetCard.getAlpha(), 0.001f);
            assertTrue(sheetCard.getTranslationY() > 0f);

            for (int frame = 0; frame < 20; frame++) {
                ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(16));
            }
            assertEquals(View.INVISIBLE, dock.getVisibility());
            assertEquals(1f, sheetCard.getAlpha(), 0.001f);

            controller.collapseSheet();
            assertEquals(AlphaFloatingOverlayController.Mode.PILL, controller.currentMode());
            assertEquals(View.VISIBLE, dock.getVisibility());
            assertEquals(1f, pill.getAlpha(), 0.001f);
            assertTrue(controller.isSheetWindowAttached());

            controller.expandFromAssist("launcher", "", false);
            for (int frame = 0; frame < 20; frame++) {
                ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(16));
            }
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
            assertTrue(controller.isSheetWindowAttached());
            assertEquals(View.INVISIBLE, dock.getVisibility());

            controller.collapseSheet();
            assertTrue(controller.isSheetWindowAttached());
            controller.onOverlayEnvironmentChanged(true, false, false);
            drainFrame();
            assertFalse(controller.isSheetWindowAttached());

            controller.onOverlayEnvironmentChanged(false, false, false);
            drainFrame();
            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(100));
            drainFrame();
            assertEquals(AlphaFloatingOverlayController.Mode.PILL, controller.currentMode());
            assertFalse(controller.isSheetWindowAttached());
            assertEquals(View.VISIBLE, dock.getVisibility());
            assertEquals(1f, pill.getAlpha(), 0.001f);
        } finally {
            Settings.Global.putFloat(app.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 0f);
            controller.collapseToPill();
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            assertFalse(controller.isSheetWindowAttached());
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    @Test
    public void dynamicIslandPillWidthMorphAnimatesMonotonicallyWithoutAlphaFade() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        Settings.Global.putFloat(app.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.google.android.apps.nexuslauncher", "NexusLauncherActivity", false, false);
            drainPlacementSettle();

            View dock = controller.debugDockView();
            View pill = dock.findViewById(R.id.alpha_floating_pill);
            View micBtn = dock.findViewById(R.id.alpha_overlay_mic);
            assertNotNull(pill);
            assertNotNull(micBtn);
            int wideW = pill.getLayoutParams().width;
            assertTrue(wideW > 200);
            pill.layout(0, 0, wideW, 120);

            controller.stowDockForTest();
            assertTrue(controller.isPillWidthAnimating());
            assertEquals(1f, pill.getAlpha(), 0.001f);
            assertEquals(1f, pill.getScaleX(), 0.001f);
            assertEquals(1f, micBtn.getAlpha(), 0.001f);

            for (int frame = 0; frame < 6; frame++) {
                ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(16));
            }
            int midW = pill.getLayoutParams().width;
            assertTrue(midW < wideW);
            assertEquals(1f, pill.getAlpha(), 0.001f);
            assertEquals(1f, pill.getScaleX(), 0.001f);
            assertEquals(1f, micBtn.getAlpha(), 0.001f);

            for (int frame = 0; frame < 18; frame++) {
                ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(16));
            }
            assertFalse(controller.isPillWidthAnimating());
            int tuckedW = pill.getLayoutParams().width;
            assertTrue(tuckedW <= midW);
            assertTrue(tuckedW < wideW);
            assertEquals(0, dock.getMinimumWidth());
            assertEquals(1f, pill.getAlpha(), 0.001f);

            controller.onVoiceState(true, "");
            drainFrame();
            assertEquals(1f, pill.getAlpha(), 0.001f);
            for (int frame = 0; frame < 20; frame++) {
                ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(16));
            }
            assertEquals(wideW, pill.getLayoutParams().width);
            assertEquals(0, dock.getMinimumWidth());
            assertEquals(1f, pill.getAlpha(), 0.001f);
        } finally {
            Settings.Global.putFloat(app.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 0f);
            controller.onVoiceState(false, "");
            controller.collapseToPill();
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    @Test
    public void wideBarBlocksDiagonalFreeWindowDragWhileCompactTuckedPillAllowsDragging() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.google.android.apps.nexuslauncher", "NexusLauncherActivity", false, false);
            drainPlacementSettle();

            View dock = controller.debugDockView();
            View pill = dock.findViewById(R.id.alpha_floating_pill);
            assertNotNull(pill);
            assertTrue(controller.currentPlacement().wideBar());
            assertEquals(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, controller.currentWindowGravity());

            long t1 = 5000L;
            MotionEvent d1 = MotionEvent.obtain(t1, t1, MotionEvent.ACTION_DOWN, 200f, 600f, 0);
            MotionEvent m1 = MotionEvent.obtain(t1, t1 + 20L, MotionEvent.ACTION_MOVE, 290f, 540f, 0);
            MotionEvent u1 = MotionEvent.obtain(t1, t1 + 40L, MotionEvent.ACTION_UP, 320f, 520f, 0);
            pill.dispatchTouchEvent(d1);
            pill.dispatchTouchEvent(m1);
            pill.dispatchTouchEvent(u1);
            d1.recycle();
            m1.recycle();
            u1.recycle();
            drainFrame();
            assertEquals(AlphaFloatingOverlayController.Mode.PILL, controller.currentMode());
            assertTrue(controller.currentPlacement().wideBar());
            assertEquals(AlphaDockLayoutPolicy.DockPlacement.BOTTOM_WIDE_BAR, controller.currentPlacement().placement());
            assertEquals(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, controller.currentWindowGravity());

            controller.stowDockForTest();
            drainFrame();
            assertFalse(controller.currentPlacement().wideBar());

            long t2 = 6000L;
            MotionEvent d2 = MotionEvent.obtain(t2, t2, MotionEvent.ACTION_DOWN, 200f, 600f, 0);
            MotionEvent m2 = MotionEvent.obtain(t2, t2 + 20L, MotionEvent.ACTION_MOVE, 40f, 420f, 0);
            MotionEvent u2 = MotionEvent.obtain(t2, t2 + 40L, MotionEvent.ACTION_UP, 24f, 400f, 0);
            pill.dispatchTouchEvent(d2);
            pill.dispatchTouchEvent(m2);
            pill.dispatchTouchEvent(u2);
            d2.recycle();
            m2.recycle();
            u2.recycle();
            drainFrame();
            assertTrue(controller.isPillStowed());
            assertEquals(AlphaDockLayoutPolicy.DockPlacement.STOWED_PILL, controller.currentPlacement().placement());
            assertEquals(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, controller.currentWindowGravity());

            controller.saveCustomPosition(new AlphaDockLayoutPolicy.PersistedPosition(true, AlphaDockLayoutPolicy.SnappedEdge.END, 160));
            drainFrame();
            assertEquals(AlphaDockLayoutPolicy.DockPlacement.USER_DRAGGED_EDGE, controller.currentPlacement().placement());
            assertFalse(pill.findViewById(R.id.alpha_overlay_chat_actions).isShown());

            long t3 = 7000L;
            MotionEvent d3 = MotionEvent.obtain(t3, t3, MotionEvent.ACTION_DOWN, 900f, 600f, 0);
            MotionEvent m3 = MotionEvent.obtain(t3, t3 + 20L, MotionEvent.ACTION_MOVE, 120f, 520f, 0);
            MotionEvent u3 = MotionEvent.obtain(t3, t3 + 40L, MotionEvent.ACTION_UP, 40f, 500f, 0);
            pill.dispatchTouchEvent(d3);
            pill.dispatchTouchEvent(m3);
            pill.dispatchTouchEvent(u3);
            d3.recycle();
            m3.recycle();
            u3.recycle();
            drainFrame();
            assertEquals(AlphaDockLayoutPolicy.DockPlacement.USER_DRAGGED_EDGE, controller.currentPlacement().placement());
            assertEquals(Gravity.BOTTOM | Gravity.START, controller.currentWindowGravity());
        } finally {
            controller.collapseToPill();
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    @Test
    public void expandSheetPrePositionsCollapsedFrameZeroWithZeroLayoutThrashAcrossDetents() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        Settings.Global.putFloat(app.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.google.android.apps.nexuslauncher", "NexusLauncherActivity", false, false);
            drainPlacementSettle();

            View dock = controller.debugDockView();
            controller.expandFromAssist("launcher", "", false);
            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(16));
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
            View sheetRoot = controller.debugSheetWindowRoot();
            View sheetCard = sheetRoot.findViewById(R.id.alpha_floating_sheet);
            View expandBtn = sheetRoot.findViewById(R.id.alpha_overlay_expand);
            View footer = controller.debugSheetFooterContainer();
            assertNotNull(sheetCard);
            assertNotNull(expandBtn);
            assertNotNull(footer);
            assertEquals(View.VISIBLE, dock.getVisibility());
            assertEquals(android.view.ViewGroup.LayoutParams.MATCH_PARENT, sheetCard.getLayoutParams().height);
            assertTrue(sheetCard.getTranslationY() >= controller.debugSheetFullHeightPx() - 1f);
            assertEquals(1f, sheetCard.getAlpha(), 0.001f);

            int layoutUpdatesAfterAttach = controller.debugSheetLayoutParamsUpdateCount();
            assertEquals(0, layoutUpdatesAfterAttach);
            for (int frame = 0; frame < 20; frame++) {
                ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(16));
            }
            assertEquals(layoutUpdatesAfterAttach, controller.debugSheetLayoutParamsUpdateCount());
            assertEquals(View.INVISIBLE, dock.getVisibility());
            float halfOffset = sheetCard.getTranslationY();
            assertTrue(halfOffset > 0f);
            assertEquals(-halfOffset, footer.getTranslationY(), 1f);

            expandBtn.performClick();
            for (int frame = 0; frame < 22; frame++) {
                ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(16));
            }
            assertEquals(AlphaOverlaySheetPhysics.SheetDetent.FULL, controller.currentSheetDetent());
            assertEquals(0f, sheetCard.getTranslationY(), 0.5f);
            assertEquals(0f, footer.getTranslationY(), 0.5f);
            assertEquals(layoutUpdatesAfterAttach, controller.debugSheetLayoutParamsUpdateCount());

            expandBtn.performClick();
            for (int frame = 0; frame < 22; frame++) {
                ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(16));
            }
            assertEquals(AlphaOverlaySheetPhysics.SheetDetent.HALF, controller.currentSheetDetent());
            assertEquals(halfOffset, sheetCard.getTranslationY(), 1f);
            assertEquals(-halfOffset, footer.getTranslationY(), 1f);
            assertEquals(layoutUpdatesAfterAttach, controller.debugSheetLayoutParamsUpdateCount());
        } finally {
            Settings.Global.putFloat(app.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 0f);
            controller.collapseToPill();
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    @Test
    public void fullDetentStatusBarClearanceTranslatesUpperSheetChildrenWithoutOverlap() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        Settings.Global.putFloat(app.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 0f);
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.google.android.apps.nexuslauncher", "NexusLauncherActivity", false, false);
            drainPlacementSettle();

            controller.expandFromAssist("launcher", "", false);
            drainFrame();
            View sheetRoot = controller.debugSheetWindowRoot();
            ViewGroup sheetCard = sheetRoot.findViewById(R.id.alpha_floating_sheet);
            View expandBtn = sheetRoot.findViewById(R.id.alpha_overlay_expand);
            View messagesScroll = sheetRoot.findViewById(R.id.alpha_overlay_messages);
            View footer = controller.debugSheetFooterContainer();
            assertNotNull(sheetCard);
            assertNotNull(expandBtn);
            assertNotNull(messagesScroll);
            assertNotNull(footer);

            int statusInsetPx = 72;
            WindowInsets statusInsets = new WindowInsets.Builder()
                .setInsets(WindowInsets.Type.statusBars(), Insets.of(0, statusInsetPx, 0, 0))
                .build();
            sheetRoot.dispatchApplyWindowInsets(statusInsets);
            drainFrame();

            int layoutUpdatesBeforeExpand = controller.debugSheetLayoutParamsUpdateCount();
            expandBtn.performClick();
            drainFrame();
            assertEquals(AlphaOverlaySheetPhysics.SheetDetent.FULL, controller.currentSheetDetent());
            assertEquals(0f, sheetCard.getTranslationY(), 0.5f);
            assertEquals(0f, footer.getTranslationY(), 0.5f);
            assertEquals(layoutUpdatesBeforeExpand, controller.debugSheetLayoutParamsUpdateCount());

            View headerRow = sheetCard.getChildAt(0);
            View searchBar = sheetCard.getChildAt(1);
            View leaseBar = sheetCard.getChildAt(2);
            assertTrue(headerRow.getTranslationY() >= statusInsetPx - 1f);
            assertEquals(headerRow.getTranslationY(), searchBar.getTranslationY(), 0.5f);
            assertEquals(headerRow.getTranslationY(), leaseBar.getTranslationY(), 0.5f);
            assertEquals(headerRow.getTranslationY(), messagesScroll.getTranslationY(), 0.5f);

            View messagesList = ((ViewGroup) messagesScroll).getChildAt(0);
            assertTrue(messagesList.getPaddingBottom() >= statusInsetPx);

            int gutter = sheetCard.getPaddingLeft();
            int notchHeight = statusInsetPx + 64;
            WindowInsets cutout = new WindowInsets.Builder(statusInsets)
                .setInsets(WindowInsets.Type.displayCutout(), Insets.of(48, notchHeight, 12, 0))
                .build();
            sheetRoot.dispatchApplyWindowInsets(cutout);
            drainFrame();
            assertTrue(headerRow.getTranslationY() >= notchHeight - 1f);
            assertEquals(gutter + 48, sheetCard.getPaddingLeft());
            assertEquals(gutter + 12, sheetCard.getPaddingRight());
            sheetRoot.dispatchApplyWindowInsets(statusInsets);
            drainFrame();
            assertEquals(gutter, sheetCard.getPaddingLeft());
            assertEquals(gutter, sheetCard.getPaddingRight());

            WindowInsets hidden = new WindowInsets.Builder()
                .setInsetsIgnoringVisibility(WindowInsets.Type.statusBars(), Insets.of(0, notchHeight, 0, 0))
                .setInsetsIgnoringVisibility(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, 128))
                .setVisible(WindowInsets.Type.systemBars(), false)
                .build();
            sheetRoot.dispatchApplyWindowInsets(hidden);
            assertEquals(notchHeight, (int) ReflectionHelpers.getField(controller, "statusTopInsetPx"));
            assertEquals(128, (int) ReflectionHelpers.getField(controller, "navBottomInsetPx"));
            sheetRoot.dispatchApplyWindowInsets(statusInsets);
            assertEquals(statusInsetPx, (int) ReflectionHelpers.getField(controller, "statusTopInsetPx"));
            assertTrue((int) ReflectionHelpers.getField(controller, "navBottomInsetPx") < 128);

            controller.collapseToPill();
            drainFrame();
            assertEquals(0f, headerRow.getTranslationY(), 0.5f);
            assertEquals(0f, searchBar.getTranslationY(), 0.5f);
            assertEquals(0f, leaseBar.getTranslationY(), 0.5f);
            assertEquals(0f, messagesScroll.getTranslationY(), 0.5f);
        } finally {
            Settings.Global.putFloat(app.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 0f);
            controller.collapseToPill();
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    @Test
    public void unchangedSheetLayoutIsSkippedAndFailedChangesAreRetried() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("ai.alphacompute.native.notes", "Notes", false, false);
            drainPlacementSettle();
            controller.expandFromAssist(null, AlphaFloatingOverlayController.PillAction.OPEN, null);
            drainPlacementSettle();
            assertTrue(controller.isSheetWindowAttached());
            View sheet = controller.debugSheetWindowRoot();
            WindowManager manager = ReflectionHelpers.getField(controller, "activeWindowManager");
            List<Integer> widths = new ArrayList<>();
            WindowManager observed = (WindowManager) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] { WindowManager.class }, (proxy, method, args) -> {
                    if (method.getName().equals("updateViewLayout") && args[0] == sheet) {
                        widths.add(((WindowManager.LayoutParams) args[1]).width);
                        if (widths.size() == 1) throw new IllegalStateException("transient failure");
                    }
                    return method.invoke(manager, args);
                });
            ReflectionHelpers.setField(controller, "activeWindowManager", observed);
            try {
                controller.applyVisibilityState();
                controller.applyVisibilityState();
                assertTrue(widths.isEmpty());
                ReflectionHelpers.setField(controller, "externalScreenReveal", new Object());
                controller.applyVisibilityState();
                controller.applyVisibilityState();
                controller.applyVisibilityState();
                assertEquals(List.of(1, 1), widths);
                ReflectionHelpers.setField(controller, "externalScreenReveal", null);
                controller.applyVisibilityState();
                controller.applyVisibilityState();
                assertEquals(List.of(1, 1, ViewGroup.LayoutParams.MATCH_PARENT), widths);
            } finally {
                ReflectionHelpers.setField(controller, "externalScreenReveal", null);
                ReflectionHelpers.setField(controller, "activeWindowManager", manager);
            }
        } finally {
            controller.collapseToPill();
            controller.detachFallbackService(app);
            drainFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    public void dismissingImeInHalfSheetRePinsFooterInsideVisibleViewportBounds() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        Settings.Global.putFloat(app.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 0f);
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = new AlphaFloatingOverlayController(app, null);
        try {
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.google.android.apps.nexuslauncher", "NexusLauncherActivity", false, false);
            drainPlacementSettle();

            controller.expandFromAssist("launcher", "", false);
            drainFrame();
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
            assertEquals(AlphaOverlaySheetPhysics.SheetDetent.HALF, controller.currentSheetDetent());

            View sheetRoot = controller.debugSheetWindowRoot();
            View sheetCard = sheetRoot.findViewById(R.id.alpha_floating_sheet);
            View footer = controller.debugSheetFooterContainer();
            assertNotNull(sheetRoot);
            assertNotNull(sheetCard);
            assertNotNull(footer);

            int fullViewportW = sheetRoot.getWidth() > 0 ? sheetRoot.getWidth() : 1080;
            int fullViewportH = sheetRoot.getHeight() > 0 ? sheetRoot.getHeight() : 2400;
            int imeViewportH = 1100;
            int imeInsetPx = Math.max(300, fullViewportH - imeViewportH);
            int navInsetPx = 64;
            ViewGroup transcript = sheetRoot.findViewById(R.id.alpha_overlay_messages);
            ViewGroup list = (ViewGroup) transcript.getChildAt(0);
            Runnable layoutFullViewport = () -> {
                for (View view = list; view != null; view = view.getParent() instanceof View parent ? parent : null) {
                    view.forceLayout();
                }
                sheetRoot.measure(
                    View.MeasureSpec.makeMeasureSpec(fullViewportW, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(fullViewportH, View.MeasureSpec.EXACTLY)
                );
                sheetRoot.layout(0, 0, fullViewportW, fullViewportH);
            };

            sheetRoot.measure(
                View.MeasureSpec.makeMeasureSpec(fullViewportW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(imeViewportH, View.MeasureSpec.EXACTLY)
            );
            sheetRoot.layout(0, 0, fullViewportW, imeViewportH);
            WindowInsets imeOpenInsets = new WindowInsets.Builder()
                .setInsets(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, navInsetPx))
                .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, imeInsetPx))
                .build();
            sheetRoot.dispatchApplyWindowInsets(imeOpenInsets);

            assertEquals(imeViewportH, controller.currentSheetHeightPx());
            assertEquals(0f, sheetCard.getTranslationY(), 0.5f);
            assertEquals(0f, footer.getTranslationY(), 0.5f);

            int layoutUpdatesBeforeImeClose = controller.debugSheetLayoutParamsUpdateCount();
            WindowInsets imeClosedInsets = new WindowInsets.Builder()
                .setInsets(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, navInsetPx))
                .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, 0))
                .build();
            controller.debugDockView().dispatchApplyWindowInsets(imeClosedInsets);
            assertEquals(imeInsetPx, (int) ReflectionHelpers.getField(controller, "imeBottomInsetPx"));
            assertEquals(imeViewportH, controller.currentSheetHeightPx());
            sheetRoot.dispatchApplyWindowInsets(imeClosedInsets);
            layoutFullViewport.run();
            drainFrame();

            float density = app.getResources().getDisplayMetrics().density;
            int expectedHalfH = AlphaOverlaySheetPhysics.computeBounds(fullViewportH, density).halfPx();
            float expectedOffset = fullViewportH - expectedHalfH;
            assertTrue(expectedHalfH > imeViewportH);
            assertEquals(AlphaOverlaySheetPhysics.SheetDetent.HALF, controller.currentSheetDetent());
            assertEquals(expectedHalfH, controller.currentSheetHeightPx());
            assertEquals(expectedOffset, sheetCard.getTranslationY(), 1f);
            assertEquals(-expectedOffset, footer.getTranslationY(), 1f);
            assertEquals(0f, sheetCard.getTranslationY() + footer.getTranslationY(), 0.5f);
            assertTrue(footer.getBottom() + sheetCard.getTranslationY() + footer.getTranslationY() <= fullViewportH + 0.5f);
            assertTrue(footer.getPaddingBottom() >= navInsetPx);
            assertEquals(layoutUpdatesBeforeImeClose, controller.debugSheetLayoutParamsUpdateCount());

            EditText editor = sheetRoot.findViewById(R.id.alpha_overlay_input);
            for (int turn = 0; turn < 32; turn++) {
                controller.beginAssistantTurnForTest();
                controller.onAssistantDone("Done.", false);
                drainFrame();
                layoutFullViewport.run();
                if (list.getHeight() > transcript.getHeight()) break;
            }
            controller.beginAssistantTurnForTest();
            String reply = "Clock controls";
            controller.onAssistantDelta(reply);
            drainFrame();
            layoutFullViewport.run();
            int priorHeight = transcript.getHeight();
            assertTrue("rows=" + list.getChildCount() + ", list=" + list.getHeight()
                + ", first=" + list.getChildAt(0).getHeight() + ", padding=" + list.getPaddingBottom()
                + ", viewport=" + priorHeight, priorHeight > 0 && list.getHeight() > priorHeight);
            assertFalse(transcript.canScrollVertically(1));
            editor.requestFocus();
            editor.setText("Press World");
            editor.setSelection(2, 5);
            sheetRoot.dispatchApplyWindowInsets(imeOpenInsets);
            layoutFullViewport.run();
            assertTrue(transcript.getHeight() > 0 && transcript.getHeight() < priorHeight);
            assertTrue(transcript.getScrollY() > 0);
            assertFalse(transcript.canScrollVertically(1));
            assertTrue(editor.isFocused());
            assertEquals(2, editor.getSelectionStart());
            assertEquals(5, editor.getSelectionEnd());
            int reading = transcript.getScrollY() - Math.round(100 * density);
            assertTrue(reading > 0);
            transcript.scrollTo(0, reading);
            controller.onAssistantDone(reply + " include New alarm", false);
            drainFrame();
            layoutFullViewport.run();
            assertTrue(list.getHeight() > transcript.getHeight());
            assertEquals(reading, transcript.getScrollY());
            sheetRoot.dispatchApplyWindowInsets(imeClosedInsets);
            controller.collapseToPill();
            drainPlacementSettle();
            assertFalse(controller.isSheetWindowAttached());
            controller.debugDockView().dispatchApplyWindowInsets(imeClosedInsets);
            sheetRoot.dispatchApplyWindowInsets(imeOpenInsets);
            assertEquals(0, (int) ReflectionHelpers.getField(controller, "imeBottomInsetPx"));
        } finally {
            Settings.Global.putFloat(app.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 0f);
            controller.collapseToPill();
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    @Test
    public void compactPillSuppressesAccidentalClickOnAbortedSwipeAndOpensSheetOnAngledSwipeUp() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.google.android.apps.nexuslauncher", "NexusLauncherActivity", false, false);
            drainPlacementSettle();

            controller.stowDockForTest();
            drainFrame();
            assertTrue(controller.isPillStowed());
            assertEquals(AlphaDockLayoutPolicy.DockPlacement.STOWED_PILL, controller.currentPlacement().placement());

            View dock = controller.debugDockView();
            View pill = dock.findViewById(R.id.alpha_floating_pill);
            View micBtn = dock.findViewById(R.id.alpha_overlay_mic);
            assertNotNull(pill);
            assertNotNull(micBtn);
            pill.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST)
            );
            pill.layout(0, 0, pill.getMeasuredWidth(), pill.getMeasuredHeight());

            float micX = micBtn.getLeft() + micBtn.getWidth() * 0.5f;
            float micY = micBtn.getTop() + micBtn.getHeight() * 0.5f;
            long t1 = 7000L;
            MotionEvent d1 = MotionEvent.obtain(t1, t1, MotionEvent.ACTION_DOWN, micX, micY, 0);
            MotionEvent m1 = MotionEvent.obtain(t1, t1 + 60L, MotionEvent.ACTION_MOVE, micX, micY - 22f, 0);
            MotionEvent u1 = MotionEvent.obtain(t1, t1 + 120L, MotionEvent.ACTION_UP, micX, micY - 22f, 0);
            pill.dispatchTouchEvent(d1);
            pill.dispatchTouchEvent(m1);
            pill.dispatchTouchEvent(u1);
            d1.recycle();
            m1.recycle();
            u1.recycle();
            drainFrame();
            assertEquals(AlphaFloatingOverlayController.Mode.PILL, controller.currentMode());
            assertTrue(controller.isPillStowed());

            long t2 = 8000L;
            MotionEvent d2 = MotionEvent.obtain(t2, t2, MotionEvent.ACTION_DOWN, micX, micY, 0);
            MotionEvent m2 = MotionEvent.obtain(t2, t2 + 40L, MotionEvent.ACTION_MOVE, micX + 36f, micY - 52f, 0);
            MotionEvent u2 = MotionEvent.obtain(t2, t2 + 80L, MotionEvent.ACTION_UP, micX + 42f, micY - 60f, 0);
            pill.dispatchTouchEvent(d2);
            pill.dispatchTouchEvent(m2);
            pill.dispatchTouchEvent(u2);
            d2.recycle();
            m2.recycle();
            u2.recycle();
            drainFrame();
            assertEquals(AlphaFloatingOverlayController.Mode.PILL, controller.currentMode());
            assertFalse(controller.isPillStowed());
            assertEquals(AlphaDockLayoutPolicy.DockPlacement.BOTTOM_WIDE_BAR, controller.currentPlacement().placement());

            drainPlacementSettle();
            pill.measure(
                View.MeasureSpec.makeMeasureSpec(pill.getLayoutParams().width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST)
            );
            pill.layout(0, 0, pill.getMeasuredWidth(), pill.getMeasuredHeight());
            View actions = pill.findViewById(R.id.alpha_overlay_chat_actions);
            android.graphics.Rect target = new android.graphics.Rect();
            actions.getDrawingRect(target);
            ((ViewGroup) pill).offsetDescendantRectToMyCoords(actions, target);
            assertFalse(target.isEmpty());
            float x = target.exactCenterX();
            float y = target.exactCenterY();
            long t3 = 9000L;
            MotionEvent d3 = MotionEvent.obtain(t3, t3, MotionEvent.ACTION_DOWN, x, y, 0);
            MotionEvent m3 = MotionEvent.obtain(t3, t3 + 40L, MotionEvent.ACTION_MOVE, x + 30f, y - 56f, 0);
            MotionEvent u3 = MotionEvent.obtain(t3, t3 + 80L, MotionEvent.ACTION_UP, x + 36f, y - 64f, 0);
            pill.dispatchTouchEvent(d3);
            pill.dispatchTouchEvent(m3);
            pill.dispatchTouchEvent(u3);
            d3.recycle();
            m3.recycle();
            u3.recycle();
            drainFrame();
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
            assertFalse(controller.debugRootView().findViewById(R.id.alpha_overlay_attach_sheet).isShown());
        } finally {
            controller.collapseToPill();
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    @Test
    public void midRiseHeaderTouchSettlesCleanlyAndNaturalFlickDownResetsHalfDetent() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        Settings.Global.putFloat(app.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.google.android.apps.nexuslauncher", "NexusLauncherActivity", false, false);
            drainPlacementSettle();

            controller.expandFromAssist("launcher", "", false);
            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(48));
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());

            View sheetRoot = controller.debugSheetWindowRoot();
            ViewGroup sheetCard = sheetRoot.findViewById(R.id.alpha_floating_sheet);
            View headerRow = sheetCard.getChildAt(0);
            long t1 = 9000L;
            MotionEvent d1 = MotionEvent.obtain(t1, t1, MotionEvent.ACTION_DOWN, 200f, 200f, 0);
            MotionEvent u1 = MotionEvent.obtain(t1, t1 + 16L, MotionEvent.ACTION_UP, 200f, 202f, 0);
            headerRow.dispatchTouchEvent(d1);
            headerRow.dispatchTouchEvent(u1);
            d1.recycle();
            u1.recycle();

            for (int frame = 0; frame < 24; frame++) {
                ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(16));
            }
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
            assertEquals(AlphaOverlaySheetPhysics.SheetDetent.HALF, controller.currentSheetDetent());
            assertEquals(View.INVISIBLE, controller.debugDockView().getVisibility());
            assertTrue(controller.currentSheetHeightPx() >= controller.debugSheetFullHeightPx() / 2);

            AlphaOverlaySheetPhysics.SheetBounds bounds = AlphaOverlaySheetPhysics.computeBounds(2400, 3f);
            AlphaOverlaySheetPhysics.Landing naturalFlick = AlphaOverlaySheetPhysics.resolveLanding(
                AlphaOverlaySheetPhysics.SheetDetent.FULL,
                1900,
                2100f,
                270,
                bounds,
                3f
            );
            assertEquals(AlphaOverlaySheetPhysics.SheetDetent.HALF, naturalFlick.detent());
            assertEquals(bounds.halfPx(), naturalFlick.targetHeightPx());
            assertEquals(0f, naturalFlick.keptShare(), 0.001f);
        } finally {
            Settings.Global.putFloat(app.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 0f);
            controller.collapseToPill();
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    // spec/app/assistant/index.md, "Story: Stop a reply"
    // spec/app/assistant/reply.md, "Story: Understand why a reply did not finish"
    @Test
    public void stopKeepsOnlyShownTextAndRejectsQueuedAndLateReplies() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainFrame();
            controller.expandFromAssist("launcher", "", false);
            drainFrame();
            View sheet = controller.debugSheetWindowRoot();
            View transcript = sheet.findViewById(R.id.alpha_overlay_messages);
            View send = sheet.findViewById(R.id.alpha_overlay_send);
            String notice = "Couldn’t confirm the reply stopped. Check this chat later.";

            controller.beginAssistantTurnForTest();
            controller.onAssistantProgress("Checking the calendar", List.of());
            drainFrame();
            assertEquals("Checking the calendar", controller.activeAssistantBubbleTextForTest());
            controller.onAssistantDone("Queued result from the first turn", false);
            send.performClick();
            assertFalse(controller.isTurnInFlight());
            var stopped = collectAllTextViews(transcript);
            assertEquals(1, stopped.size());
            assertFalse(stopped.get(0) instanceof AlphaShimmerLabelView);
            assertEquals(notice, stopped.get(0).getText().toString());
            assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, stopped.get(0).getAccessibilityLiveRegion());
            assertFalse(stopped.get(0).isClickable());

            controller.beginAssistantTurnForTest();
            assertNull(stopped.get(0).getParent());
            drainFrame();
            assertTrue(controller.isTurnInFlight());
            assertEquals("Thinking", controller.activeAssistantBubbleTextForTest());
            controller.onAssistantDelta("**First line.**\n<tool_call>unsettled");
            drainFrame();
            assertEquals("First line.", controller.activeAssistantBubbleTextForTest().trim());
            controller.onAssistantDelta("Queued extension");
            controller.onAssistantDone("Queued result", false);
            send.performClick();
            assertFalse(controller.isTurnInFlight());
            controller.onAssistantDelta("Late extension");
            controller.onAssistantProgress("Late progress", List.of());
            controller.onAssistantDone("Late result", false);
            controller.onAssistantError("Late failure");
            drainFrame();
            var retained = collectAllTextViews(transcript);
            assertEquals(2, retained.size());
            assertTrue(retained.get(0) instanceof AlphaShimmerLabelView);
            assertFalse(((AlphaShimmerLabelView) retained.get(0)).isShimmerActive());
            assertEquals("First line.", retained.get(0).getText().toString().trim());
            assertEquals(notice, retained.get(1).getText().toString());
            assertFalse(controller.isTurnInFlight());
            assertEquals("Talk", send.getContentDescription());
        } finally {
            controller.collapseToPill();
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    public void queuedScreenDescriptionStillNeedsTheSameVisitWhenTheBubbleIsKept() throws Exception {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        var controller = new AlphaFloatingOverlayController(app, null);
        AlphaOverlayChatClient client = ReflectionHelpers.getField(controller, "chatClient");
        java.util.concurrent.ExecutorService worker = ReflectionHelpers.getField(client, "worker");
        try {
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainFrame();
            controller.expandFromAssist("launcher", "", false);
            drainPlacementSettle();
            View transcript = controller.debugSheetWindowRoot().findViewById(R.id.alpha_overlay_messages);
            for (String stage : List.of("different view", "permission", "lost host", "current")) {
                ReflectionHelpers.setField(controller, "seeScreenEnabled", true);
                controller.beginAssistantTurnForTest();
                android.widget.TextView bubble = ReflectionHelpers.getField(controller, "activeAssistantBubble");
                assertNotNull(bubble);
                var visible = new java.util.concurrent.atomic.AtomicBoolean(true);
                var access = new AlphaOverlayChatClient.CoreScreenAccess(() -> true, () -> true, () -> false,
                    turn -> { throw new AssertionError("Screen read dispatched an action"); }, () -> null);
                String description = "Original screen " + stage;
                client.sendPrompt("Scroll down — what else is on this screen?", null, true, false,
                    (current, reply) -> reply.accept(new AlphaNativeScreen.Description(new JSONObject(), description, () -> {
                        if (!visible.get() && stage.equals("lost host")) throw new IllegalStateException();
                        return visible.get();
                    })), access);
                worker.submit(() -> {}).get(5, java.util.concurrent.TimeUnit.SECONDS);
                assertTrue(controller.isTurnInFlight());
                if (stage.equals("permission")) ReflectionHelpers.setField(controller, "seeScreenEnabled", false);
                else if (!stage.equals("current")) visible.set(false);
                drainPlacementSettle();
                assertFalse(controller.isTurnInFlight());
                String expected = "I haven’t scrolled. " + (stage.equals("current") ? description
                    : "I couldn’t see the active app screen. Reopen Ask Alpha and try again.");
                assertEquals(expected, bubble.getText().toString().trim());
                assertEquals(stage.equals("current"), collectAllTextViews(transcript).stream()
                    .anyMatch(view -> view.getText().toString().contains(description)));
            }
        } finally {
            controller.collapseToPill();
            controller.detachFallbackService(app);
            drainFrame();
            client.close();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    @Test
    public void liveProgressPillsStaySeparateFromReplyTextAndCollapseOnFirstDelta() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainFrame();
            controller.expandFromAssist("launcher", "", false);
            drainFrame();
            assertTrue(controller.isSheetExpanded());

            controller.beginAssistantTurnForTest();
            assertEquals("Thinking", controller.activeAssistantBubbleTextForTest());
            assertTrue(controller.isActiveAssistantShimmerActive());
            assertEquals(0, controller.activeAssistantProgressRowCountForTest());

            controller.onAssistantProgress("Looking Carson up in your contacts...", List.of());
            drainFrame();
            assertEquals("Looking Carson up in your contacts...", controller.activeAssistantBubbleTextForTest());
            assertTrue(controller.isActiveAssistantShimmerActive());
            assertEquals(0, controller.activeAssistantProgressRowCountForTest());

            controller.onAssistantProgress(
                "Using Messages",
                List.of(
                    new AlphaOverlayChatClient.StepSummary("Using Contacts", "done"),
                    new AlphaOverlayChatClient.StepSummary("Using Messages", "running")
                )
            );
            drainFrame();
            assertEquals("Using Messages", controller.activeAssistantBubbleTextForTest());
            assertTrue(controller.isActiveAssistantShimmerActive());
            assertEquals(0, controller.activeAssistantProgressRowCountForTest());
            assertEquals(List.of(), controller.activeAssistantProgressLabelsForTest());

            controller.onAssistantDelta("Sent to Carson.");
            drainFrame();
            assertEquals("Sent to Carson.", controller.activeAssistantBubbleTextForTest());
            assertFalse(controller.isActiveAssistantShimmerActive());
            assertEquals(0, controller.activeAssistantProgressRowCountForTest());

            controller.onAssistantProgress(
                "Late step",
                List.of(new AlphaOverlayChatClient.StepSummary("Late step", "running"))
            );
            drainFrame();
            assertEquals("Sent to Carson.", controller.activeAssistantBubbleTextForTest());
            assertEquals(0, controller.activeAssistantProgressRowCountForTest());

            controller.onAssistantDone("Sent to Carson.", false);
            drainFrame();
            assertEquals(0, controller.activeAssistantProgressRowCountForTest());
            assertFalse(controller.isActiveAssistantShimmerActive());
            assertFalse(controller.isTurnInFlight());
        } finally {
            controller.onAssistantDone("", false);
            drainFrame();
            controller.collapseToPill();
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    // spec/app/assistant/entry.md, "Story: Summon my assistant from anywhere on the phone"
    @Test
    public void fallbackOverlayHidesWhenAssistantPublishesActiveContextWithoutAccessibility() throws Exception {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        var registryHost = Robolectric.buildService(AlphaContextRegistryService.class).create();
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        Signature coreSig = new Signature(new byte[] {0x41, 0x4C, 0x50, 0x48});
        installSignedPackage(app.getPackageName(), coreSig);
        installSignedPackage(AlphaFloatingOverlayController.NATIVE_ASSISTANT_PACKAGE, coreSig);
        int assistantUid = 10442;
        Shadows.shadowOf(app.getPackageManager()).setPackagesForUid(
            assistantUid,
            AlphaFloatingOverlayController.NATIVE_ASSISTANT_PACKAGE
        );
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            IBinder service = registryHost.get().onBind(new Intent(AlphaIpcContract.ACTION_CONTEXT_REGISTRY));
            IAlphaContextRegistry registry = IAlphaContextRegistry.Stub.asInterface(new Binder() {
                @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                    throws RemoteException {
                    return service.transact(code, data, reply, flags);
                }
            });
            controller.onAccessibilityDisconnected();
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();
            assertTrue(controller.isRootVisible());
            assertFalse(controller.isAssistantForegroundHidden());

            ShadowBinder.setCallingUid(assistantUid);
            AlphaContextRegistryService.clearResident();
            var main = new Handler(Looper.getMainLooper());
            var visible = new ArrayList<Boolean>();
            var departing = new Binder();
            long previous = android.os.SystemClock.elapsedRealtimeNanos();
            registry.setForegroundAppBar(departing, previous, true);
            main.post(() -> visible.add(controller.isRootVisible()));
            registry.setForegroundAppBar(departing, previous, false);
            drainFrame();
            assertEquals(List.of(true), visible);

            var visit = new Binder();
            long first = android.os.SystemClock.elapsedRealtimeNanos();
            registry.setForegroundAppBar(visit, first, true);
            assertTrue(controller.isRootVisible());
            controller.onForegroundAppBarChanged();
            assertFalse(controller.isRootVisible());
            main.post(() -> visible.add(controller.isRootVisible()));
            drainFrame();
            assertEquals(List.of(true, false), visible);
            assertFalse(controller.isRootVisible());
            assertNull(controller.debugDockView());
            assertFalse(controller.isSheetWindowAttached());
            assertEquals(AlphaFloatingOverlayController.Mode.HIDDEN, controller.currentMode());
            assertFalse(AlphaContextRegistryService.hasForegroundAppBarOwner());
            assertEquals("", AlphaContextRegistryService.currentForegroundRegisteredPackage());
            assertNull(AlphaContextRegistryService.currentActiveContextJson());

            controller.onVoiceState(true, "Listening...");
            drainFrame();
            assertTrue(controller.isRootVisible());
            assertEquals(AlphaFloatingOverlayController.Mode.VOICE_ACTIVE, controller.currentMode());
            controller.onVoiceState(false, "");
            drainFrame();
            assertFalse(controller.isRootVisible());

            controller.expandFromAssist("gesture", "", false);
            drainFrame();
            assertTrue(controller.isSheetExpanded());
            var replacement = new Binder();
            long next = android.os.SystemClock.elapsedRealtimeNanos();
            registry.setForegroundAppBar(replacement, next, true);
            registry.setForegroundAppBar(visit, first, false);
            drainFrame();
            assertTrue(controller.isSheetExpanded());
            registry.publishContext("assistant", "/chat", "{}", false, 30_000L);
            controller.onForegroundWindowChanged(AlphaFloatingOverlayController.NATIVE_ASSISTANT_PACKAGE,
                "AssistantActivity", false, false);
            drainFrame();
            assertTrue(controller.isSheetExpanded());
            controller.collapseSheet();
            registry.clearContext("assistant");
            controller.onAccessibilityDisconnected();
            drainFrame();
            assertFalse(controller.isRootVisible());
            registry.setForegroundAppBar(replacement, next, false);
            registry.setForegroundAppBar(visit, first, true);
            drainFrame();
            assertTrue(controller.isRootVisible());
            assertEquals(0, controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);

            controller.expandFromAssist("gesture", "", false);
            drainFrame();
            assertTrue(controller.isSheetExpanded());
            var another = new Binder();
            long returned = android.os.SystemClock.elapsedRealtimeNanos();
            registry.setForegroundAppBar(another, returned, true);
            drainFrame();
            assertTrue(controller.isSheetExpanded());
            registry.publishContext("assistant", "/chat", "{}", false, 30_000L);
            drainFrame();
            assertFalse(controller.isSheetExpanded());
            registry.setForegroundAppBar(another, returned, false);
            drainFrame();
            assertTrue(controller.isAssistantForegroundHidden());
            assertFalse(controller.isRootVisible());

            ReflectionHelpers.setStaticField(AlphaContextRegistryService.class, "currentContext", null);
            assertNull(AlphaContextRegistryService.currentActiveContextJson());
            controller.expandFromAssist("gesture", "", false);
            drainFrame();
            assertTrue(controller.isSheetExpanded());
            controller.collapseSheet();
            drainFrame();
            assertFalse(controller.isRootVisible());
            assertNull(AlphaContextRegistryService.currentActiveContextJson());

            registry.clearContext("assistant");
            drainFrame();
            assertFalse(controller.isAssistantForegroundHidden());
            assertTrue(controller.isRootVisible());
        } finally {
            ShadowBinder.reset();
            controller.onVoiceState(false, "");
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            AlphaContextRegistryService.clearForPackage(AlphaFloatingOverlayController.NATIVE_ASSISTANT_PACKAGE);
            registryHost.destroy();
            controller.collapseToPill();
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    @Test
    public void stowedWhitePillIgnoresHorizontalDragDownSwipeAndTrailingMovesWhileAnimatingCleanly() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.google.android.apps.nexuslauncher", "NexusLauncherActivity", false, false);
            drainPlacementSettle();

            View dock = controller.debugDockView();
            View pill = dock.findViewById(R.id.alpha_floating_pill);
            assertNotNull(pill);
            pill.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST)
            );
            pill.layout(0, 0, pill.getMeasuredWidth(), pill.getMeasuredHeight());

            long tDown = 11_000L;
            MotionEvent d1 = MotionEvent.obtain(tDown, tDown, MotionEvent.ACTION_DOWN, 180f, 20f, 0);
            MotionEvent m1 = MotionEvent.obtain(tDown, tDown + 32L, MotionEvent.ACTION_MOVE, 182f, 56f, 0);
            MotionEvent m1Trail = MotionEvent.obtain(tDown, tDown + 48L, MotionEvent.ACTION_MOVE, 182f, 80f, 0);
            MotionEvent u1 = MotionEvent.obtain(tDown, tDown + 64L, MotionEvent.ACTION_UP, 182f, 80f, 0);
            pill.dispatchTouchEvent(d1);
            pill.dispatchTouchEvent(m1);
            pill.dispatchTouchEvent(m1Trail);
            pill.dispatchTouchEvent(u1);
            d1.recycle();
            m1.recycle();
            m1Trail.recycle();
            u1.recycle();
            drainPlacementSettle();
            assertTrue(controller.isPillStowed());
            assertEquals(AlphaDockLayoutPolicy.DockPlacement.STOWED_PILL, controller.currentPlacement().placement());
            assertTrue(pill.getBackground() instanceof android.graphics.drawable.LayerDrawable);
            android.graphics.drawable.LayerDrawable stowedLayer =
                (android.graphics.drawable.LayerDrawable) pill.getBackground();
            assertEquals(Gravity.CENTER, stowedLayer.getLayerGravity(0));
            assertTrue(stowedLayer.getLayerWidth(0) < 200);
            assertEquals(0f, dock.getTranslationY(), 0.01f);

            long tHoriz = 12_000L;
            MotionEvent d2 = MotionEvent.obtain(tHoriz, tHoriz, MotionEvent.ACTION_DOWN, 40f, 20f, 0);
            MotionEvent m2 = MotionEvent.obtain(tHoriz, tHoriz + 32L, MotionEvent.ACTION_MOVE, 140f, 28f, 0);
            MotionEvent u2 = MotionEvent.obtain(tHoriz, tHoriz + 64L, MotionEvent.ACTION_UP, 160f, 30f, 0);
            pill.dispatchTouchEvent(d2);
            pill.dispatchTouchEvent(m2);
            pill.dispatchTouchEvent(u2);
            d2.recycle();
            m2.recycle();
            u2.recycle();
            drainPlacementSettle();
            assertTrue(controller.isPillStowed());
            assertEquals(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, controller.currentWindowGravity());
            assertFalse(AlphaDockLayoutPolicy.load(app).hasCustom());

            long tDownAgain = 13_000L;
            MotionEvent d3 = MotionEvent.obtain(tDownAgain, tDownAgain, MotionEvent.ACTION_DOWN, 40f, 16f, 0);
            MotionEvent m3 = MotionEvent.obtain(tDownAgain, tDownAgain + 32L, MotionEvent.ACTION_MOVE, 40f, 25f, 0);
            MotionEvent u3 = MotionEvent.obtain(tDownAgain, tDownAgain + 64L, MotionEvent.ACTION_UP, 40f, 26f, 0);
            pill.dispatchTouchEvent(d3);
            pill.dispatchTouchEvent(m3);
            pill.dispatchTouchEvent(u3);
            d3.recycle();
            m3.recycle();
            u3.recycle();
            drainPlacementSettle();
            assertTrue(controller.isPillStowed());
            assertEquals(AlphaFloatingOverlayController.Mode.PILL, controller.currentMode());

            long tUp = 14_000L;
            MotionEvent d4 = MotionEvent.obtain(tUp, tUp, MotionEvent.ACTION_DOWN, 40f, 20f, 0);
            MotionEvent m4 = MotionEvent.obtain(tUp, tUp + 32L, MotionEvent.ACTION_MOVE, 42f, -36f, 0);
            MotionEvent m4Trail = MotionEvent.obtain(tUp, tUp + 48L, MotionEvent.ACTION_MOVE, 42f, -64f, 0);
            MotionEvent u4 = MotionEvent.obtain(tUp, tUp + 64L, MotionEvent.ACTION_UP, 42f, -64f, 0);
            pill.dispatchTouchEvent(d4);
            pill.dispatchTouchEvent(m4);
            pill.dispatchTouchEvent(m4Trail);
            pill.dispatchTouchEvent(u4);
            d4.recycle();
            m4.recycle();
            m4Trail.recycle();
            u4.recycle();
            drainPlacementSettle();
            assertFalse(controller.isPillStowed());
            assertEquals(AlphaFloatingOverlayController.Mode.PILL, controller.currentMode());
            assertEquals(AlphaDockLayoutPolicy.DockPlacement.BOTTOM_WIDE_BAR, controller.currentPlacement().placement());
            assertEquals(0f, dock.getTranslationY(), 0.01f);
            assertEquals(1f, dock.findViewById(R.id.alpha_overlay_mic).getAlpha(), 0.01f);
        } finally {
            controller.collapseToPill();
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    private static List<android.widget.TextView> collectAllTextViews(View root) {
        List<android.widget.TextView> out = new ArrayList<>();
        if (root instanceof android.widget.TextView tv) {
            out.add(tv);
        }
        if (root instanceof android.view.ViewGroup vg) {
            for (int i = 0; i < vg.getChildCount(); i++) {
                out.addAll(collectAllTextViews(vg.getChildAt(i)));
            }
        }
        return out;
    }

    private static void drainFrame() {
        ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(16));
        ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(16));
    }

    private static void drainPlacementSettle() {
        for (int step = 0; step < 30; step++) {
            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(16));
        }
    }
}

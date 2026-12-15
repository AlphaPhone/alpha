package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.ipc.AlphaVoiceContinuation;
import android.Manifest;
import android.app.Notification;
import android.content.Context;
import android.content.pm.ServiceInfo;
import android.media.AudioManager;
import android.os.Looper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class AlphaOverlayReadAloudForegroundTest {

    @Test
    public void readAloudPlaybackIncludesMediaPlaybackForegroundTypeWithoutMic() {
        int types = AlphaFloatingOverlayService.resolveForegroundServiceTypes(false, false, true);

        assertTrue((types & ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) != 0);
        assertTrue((types & ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) != 0);
        assertEquals(0, types & ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
    }

    @Test
    public void voiceAndPlaybackTogetherIncludeMicAndMediaPlaybackTypes() {
        int types = AlphaFloatingOverlayService.resolveForegroundServiceTypes(true, true, true);

        assertTrue((types & ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) != 0);
        assertTrue((types & ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) != 0);
        assertTrue((types & ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) != 0);
    }

    // spec/app/voice/index.md, "A phone call ends Talk quietly, and only the owner starts it again"
    @Test
    public void aCallDuringSynthesisStopsTheReplyAndDoesNotPlayItsLateAnswer() {
        org.junit.Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        var service = Robolectric.buildService(AlphaFloatingOverlayService.class).create();
        var audio = service.get().getSystemService(AudioManager.class);
        var handler = shadowOf(Looper.getMainLooper());
        var client = AlphaFloatingOverlayController.shared(service.get()).chatClientForTest();
        var calls = new ArrayList<String>();
        var pending = new AtomicReference<Consumer<JSONObject>>();
        var previous = audio.getMode();
        try {
            handler.idle();
            client.setSpeechDispatchForTest((plugin, method, id, options, resolve, reject) -> {
                calls.add(method);
                if ("synthesizeLocal".equals(method)) pending.set(resolve);
                else resolve.accept(new JSONObject());
                return true;
            });
            assertTrue(client.speakText("The meeting is at four."));
            assertTrue(client.isVoicePlaybackActive());
            audio.setMode(AudioManager.MODE_IN_COMMUNICATION);
            handler.idle();
            assertFalse(client.isVoiceActivityActive());
            audio.setMode(AudioManager.MODE_NORMAL);
            handler.idle();
            pending.get().accept(new JSONObject(Map.of("playbackId", "retired")));
            assertFalse(client.isVoiceActivityActive());
            assertEquals(List.of("synthesizeLocal", "cancel", "stopPlayback"), calls);
        } finally {
            service.destroy();
            client.setSpeechDispatchForTest(null);
            audio.setMode(previous);
        }
    }

    // spec/app/voice/index.md, "Talk keeps talking wherever the owner or the conversation goes, and follows only the navigation it asked for"
    @Test
    public void replacementPreservesTheConversationButLosingTheCurrentHostReleasesCapture() {
        org.junit.Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        var first = Robolectric.buildService(AlphaFloatingOverlayService.class).create();
        var client = AlphaFloatingOverlayController.shared(first.get()).chatClientForTest();
        var calls = new ArrayList<String>();
        client.setSpeechDispatchForTest((plugin, method, id, options, resolve, reject) -> {
            if (AlphaOverlayChatClientVoiceTest.answerDeviceDecoder(method, resolve)) return true;
            calls.add(method);
            resolve.accept("startRecording".equals(method)
                ? new JSONObject(Map.of("recordingId", id, "status", "recording")) : new JSONObject());
            return true;
        });
        var host = AlphaFloatingOverlayService.currentVoiceHost();
        client.continueHandedOffVoice("conversation", "", words -> {}, null, host);
        var replacement = Robolectric.buildService(AlphaFloatingOverlayService.class).create();
        try {
            first.destroy();
            assertTrue(host.getAsBoolean());
            assertTrue(client.recorderStarted());
            client.pauseVoiceCapture();
            client.resumeVoiceCapture();
            assertTrue(client.recorderStarted());
            assertEquals("conversation", client.draftRoute().handed());
        } finally {
            replacement.destroy();
        }
        assertFalse(host.getAsBoolean());
        assertFalse(client.isVoiceActivityActive());
        assertTrue(client.recorderReleased());
        assertEquals(List.of("startRecording", "cancelRecording", "startRecording", "cancelRecording"), calls);
        var restart = Robolectric.buildService(AlphaFloatingOverlayService.class).create();
        try {
            assertFalse(host.getAsBoolean());
            assertTrue(AlphaFloatingOverlayService.currentVoiceHost().getAsBoolean());
            assertEquals("conversation", client.draftRoute().handed());
        } finally {
            restart.destroy();
            client.setSpeechDispatchForTest(null);
        }
    }

    @Test
    @Config(shadows = AlphaOverlayChatClientVoiceTest.FrameworkResultReceiver.class)
    public void currentServiceDestructionAbortsTheWaitingHandoffWithoutRestoringIt() {
        org.junit.Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        var service = Robolectric.buildService(AlphaFloatingOverlayService.class).create();
        var overlay = AlphaFloatingOverlayController.shared(service.get());
        var handler = shadowOf(Looper.getMainLooper());
        var restored = new ArrayList<String>();
        var releases = new java.util.concurrent.atomic.AtomicInteger();
        var capture = new AlphaVoiceContinuation.Sender(releases::incrementAndGet, restored::add);
        try {
            overlay.onForegroundWindowChanged(AlphaFloatingOverlayController.NATIVE_OVERLAY_PACKAGE, "Sheet", false, false);
            handler.idle();
            overlay.continueVoiceFromHandoff("alpha-overlay", "", "part", false, capture.transport(), false,
                () -> true, () -> true);
            handler.idle();
            assertEquals(0, releases.get());
        } finally {
            service.destroy();
        }
        handler.idle();
        assertEquals(1, releases.get());
        assertTrue(restored.isEmpty());
    }

    @Test
    public void queuedPromotionCannotRunOnARetiredService() throws Exception {
        var first = Robolectric.buildService(AlphaFloatingOverlayService.class).create();
        var old = first.get();
        var update = new Thread(() -> AlphaFloatingOverlayService.updateVoiceForegroundState(old, false, true));
        update.start();
        update.join();
        var replacement = Robolectric.buildService(AlphaFloatingOverlayService.class).create();
        try {
            shadowOf(Looper.getMainLooper()).idle();
            old.onStartCommand(null, 0, 2);
            assertEquals(0, old.currentForegroundTypes() & ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            assertTrue((replacement.get().currentForegroundTypes() & ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) != 0);
        } finally {
            first.destroy();
            replacement.destroy();
        }
    }

    // spec/app/voice/index.md, "Talk keeps talking wherever the owner or the conversation goes, and follows only the navigation it asked for"
    @Test
    public void losingMicPermissionStopsAdvertisingCaptureButKeepsPlayback() {
        var app = RuntimeEnvironment.getApplication();
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO);
        var controller = Robolectric.buildService(AlphaFloatingOverlayService.class).create();
        var service = controller.get();
        try {
            AlphaFloatingOverlayService.updateVoiceForegroundState(app, true, true);
            var listening = shadowOf(service).getLastForegroundNotification().extras.getString(Notification.EXTRA_TEXT);
            assertTrue((service.currentForegroundTypes() & ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) != 0);
            shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO);
            AlphaFloatingOverlayService.updateVoiceForegroundState(app, true, true);
            assertEquals(0, service.currentForegroundTypes() & ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            assertTrue((service.currentForegroundTypes() & ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) != 0);
            var withoutMic = shadowOf(service).getLastForegroundNotification().extras.getString(Notification.EXTRA_TEXT);
            assertTrue(withoutMic != null && !withoutMic.equals(listening));
        } finally {
            controller.destroy();
        }
    }

    @Test
    public void mainThreadPlaybackPromotionUpdatesForegroundTypesSynchronously() {
        Context context = RuntimeEnvironment.getApplication();
        ServiceController<AlphaFloatingOverlayService> controller =
            Robolectric.buildService(AlphaFloatingOverlayService.class).create();
        AlphaFloatingOverlayService service = controller.get();
        try {
            AlphaFloatingOverlayService.updateVoiceForegroundState(context, false, true);
            assertTrue(
                (service.currentForegroundTypes() & ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) != 0
            );

            AlphaFloatingOverlayService.updateVoiceForegroundState(context, false, false);
            assertEquals(
                0,
                service.currentForegroundTypes() & ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            );
        } finally {
            controller.destroy();
        }
    }
}

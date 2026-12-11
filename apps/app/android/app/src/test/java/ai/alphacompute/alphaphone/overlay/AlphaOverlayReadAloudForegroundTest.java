package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.pm.ServiceInfo;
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

package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

public final class AlphaRecognitionServiceTest {
    @Test public void cancelledOrStoppedRequestsCannotOpenTheMicWhenDequeued() {
        var starts = new AtomicInteger();
        var cancelled = new AlphaRecognitionService.CaptureSession(null);
        cancelled.cancel();
        assertFalse(cancelled.startIfWanted(starts::incrementAndGet));
        var stopped = new AlphaRecognitionService.CaptureSession(null);
        stopped.requestStop();
        assertFalse(stopped.startIfWanted(starts::incrementAndGet));
        var live = new AlphaRecognitionService.CaptureSession(null);
        assertTrue(live.startIfWanted(starts::incrementAndGet));
        live.cancel();
        assertFalse(live.startIfWanted(starts::incrementAndGet));
        assertEquals(1, starts.get());
    }

    @Test public void speechIsVisibleToAndroidRecognizerClientsAndSilenceCannotClipTheMeter() {
        for (float noise : new float[] { Float.NaN, Float.POSITIVE_INFINITY, -1f, 0f, 0.008f }) {
            assertEquals(-2f, AlphaRecognitionService.recognizerDb(noise), 0.001f);
        }
        float voice = AlphaRecognitionService.recognizerDb(AlphaVoiceNoiseGate.PcmSpeechGate.MIN_SPEECH_RMS);
        float loud = AlphaRecognitionService.recognizerDb(0.035f);
        assertTrue(voice > 0f && loud > voice && loud < 10f);
        assertEquals(10f, AlphaRecognitionService.recognizerDb(1f), 0.001f);
    }
}

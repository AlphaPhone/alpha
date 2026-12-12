package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import ai.eliza.voice.LocalMicrophoneLease;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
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

    @Test public void draftWaitsForPhysicalReleaseBeforeTakingTheMicFromTheNativeRecognizer() {
        for (boolean recording : new boolean[] { false, true }) {
            var slot = new LocalMicrophoneLease.Slot();
            var session = new AlphaRecognitionService.CaptureSession(null);
            var lease = session.reserveMicrophone(slot);
            if (recording) assertTrue(lease.opened());
            var admitted = new AtomicInteger();
            assertTrue(slot.requestDraft(admitted::incrementAndGet, () -> { throw new AssertionError("Premature refusal"); }));
            assertFalse(session.startIfWanted(() -> { throw new AssertionError("Reopened after handoff"); }));
            assertFalse(lease.opened());
            assertEquals(0, admitted.get());
            AlphaRecognitionService.releaseMicrophone(lease, () -> assertEquals(0, admitted.get()));
            assertEquals(1, admitted.get());
            var draft = slot.reserve(LocalMicrophoneLease.User.DRAFT_RECORDER, false, null);
            assertThrows(LocalMicrophoneLease.Refused.class, () -> session.reserveMicrophone(slot));
            assertTrue(draft.release());
        }
    }

    @Test public void anUnconfirmedHardwareReleaseRefusesDraftAndBlocksASecondRecorder() {
        var slot = new LocalMicrophoneLease.Slot();
        var session = new AlphaRecognitionService.CaptureSession(null);
        var lease = session.reserveMicrophone(slot);
        assertTrue(lease.opened());
        var refused = new AtomicInteger();
        assertTrue(slot.requestDraft(() -> { throw new AssertionError("Recorder is not released"); }, refused::incrementAndGet));
        assertThrows(IllegalStateException.class, () -> AlphaRecognitionService.releaseMicrophone(lease, () -> {
            throw new IllegalStateException("AudioRecord failed to close");
        }));
        assertEquals(1, refused.get());
        assertEquals(LocalMicrophoneLease.Phase.UNCONFIRMED, slot.snapshot().phase);
        assertThrows(LocalMicrophoneLease.Refused.class, () -> session.reserveMicrophone(slot));
    }

    @Test public void eachRecognizerReleasesItsModelHoldOnSuccessFailureOrPriorCancellation() throws Exception {
        var releases = new AtomicInteger();
        var cancels = new AtomicInteger();
        var stopped = new AlphaRecognitionService.CaptureSession(null);
        stopped.requestStop();
        assertEquals("final", stopped.recognize(() -> "final", cancels::incrementAndGet, releases::incrementAndGet));
        stopped.cancel();
        assertEquals(1, releases.get());
        assertEquals(0, cancels.get());
        var failed = new AlphaRecognitionService.CaptureSession(null);
        assertThrows(IOException.class, () -> failed.recognize(() -> { throw new IOException(); },
            cancels::incrementAndGet, releases::incrementAndGet));
        assertEquals(2, releases.get());
        var abandoned = new AlphaRecognitionService.CaptureSession(null);
        abandoned.cancel();
        assertNull(abandoned.recognize(() -> { throw new AssertionError("Cancelled before admission"); },
            cancels::incrementAndGet, releases::incrementAndGet));
        assertEquals(3, releases.get());
    }

    @Test public void cancellingRunningInferenceDropsLateTextAndReleasesOnTheWorker() throws Exception {
        var session = new AlphaRecognitionService.CaptureSession(null);
        var running = new CountDownLatch(1);
        var cancelled = new CountDownLatch(1);
        var cancels = new AtomicInteger();
        var releases = new AtomicInteger();
        var recognizer = new FutureTask<>(() -> session.recognize(() -> {
            running.countDown();
            assertTrue(cancelled.await(5, TimeUnit.SECONDS));
            return "late transcript";
        }, () -> {
            cancels.incrementAndGet();
            cancelled.countDown();
        }, () -> {
            assertEquals("recognizer-worker", Thread.currentThread().getName());
            releases.incrementAndGet();
        }));
        new Thread(recognizer, "recognizer-worker").start();
        assertTrue(running.await(5, TimeUnit.SECONDS));
        session.cancel();
        session.cancel();
        assertNull(recognizer.get(5, TimeUnit.SECONDS));
        assertEquals(1, cancels.get());
        assertEquals(1, releases.get());
    }

    // spec/app/voice/index.md, "Story: Go where the conversation takes me"
    @Test public void mutedAndStuckMicrophonesDoNotInvokeInference() {
        assertFalse(AlphaRecognitionService.hasSignal(new float[0]));
        assertFalse(AlphaRecognitionService.hasSignal(new float[] { 0.5f }));
        assertFalse(AlphaRecognitionService.hasSignal(new float[16_000 * 30]));
        assertFalse(AlphaRecognitionService.hasSignal(new float[] { 0.002f, 0.002f, 0.002f }));
        assertFalse(AlphaRecognitionService.hasSignal(new float[] { 0f, 0.0001f, -0.0001f }));
    }

    @Test public void digitalMuteRejectsSixteenPcmStepsEvenWithAnOffsetButAcceptsSeventeen() {
        for (int offset : new int[] { 0, 2048, -2048 }) {
            var samples = new float[16_000];
            for (int i = 0; i < samples.length; i++) {
                samples[i] = (offset + 7 - (i / 8) % 16) / 32768f;
            }
            assertFalse(AlphaRecognitionService.hasSignal(samples));
            samples[0] = (offset + 8) / 32768f;
            assertFalse(AlphaRecognitionService.hasSignal(samples));
            samples[0] = (offset + 9) / 32768f;
            assertTrue(AlphaRecognitionService.hasSignal(samples));
            samples[0] = (offset + 8) / 32768f;
            samples[samples.length - 1] = (offset - 9) / 32768f;
            assertTrue(AlphaRecognitionService.hasSignal(samples));
        }
    }

    @Test public void acceptsAQuietVoicedTailAfterNearlyThirtySecondsOfSilence() {
        var samples = new float[16_000 * 30];
        for (int i = samples.length - 1600; i < samples.length; i++) {
            samples[i] = Math.round(9 * Math.sin(2 * Math.PI * 200 * i / 16_000)) / 32768f;
        }
        assertTrue(AlphaRecognitionService.hasSignal(samples));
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

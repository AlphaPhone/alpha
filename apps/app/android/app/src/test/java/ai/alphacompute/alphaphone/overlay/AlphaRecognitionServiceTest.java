package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import ai.eliza.voice.LocalMicrophoneLease;
import android.speech.SpeechRecognizer;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

public final class AlphaRecognitionServiceTest {
    private static final class Decode implements AssistantPartials.Decoder {
        final java.util.List<Integer> lengths = new java.util.ArrayList<>();
        final java.util.List<float[]> blocks = new java.util.ArrayList<>();
        int closed;
        int cancelled;
        String finalWords = "final";
        Runnable duringDecode = () -> {};
        Runnable onClose = () -> {};
        @Override public String decode(float[] pcm, boolean last) {
            lengths.add(pcm.length);
            blocks.add(pcm);
            duringDecode.run();
            return last ? finalWords : "preview";
        }
        @Override public void close() {
            closed++;
            onClose.run();
        }
        @Override public void cancel() { cancelled++; }
    }

    private static String unexpectedDecode() {
        throw new AssertionError("Unexpected recognition backend");
    }

    // spec/app/voice/index.md, "What the owner says is shown as it is heard"
    @Test public void ordinaryDictationUsesSharedInferenceAndNeverOpensAPrivateModel() throws Exception {
        assertEquals("dictation", AlphaRecognitionService.finishRecording(null, new float[] {0f, 0.5f},
            () -> "dictation", AlphaRecognitionServiceTest::unexpectedDecode));
    }

    @Test public void slowPartialCoalescesFramesAndFinishesOnTheSameDecoderOnce() {
        var queued = new java.util.ArrayDeque<Runnable>();
        var emitted = new java.util.ArrayList<String>();
        var decoder = new Decode();
        var audio = new float[30_000];
        java.util.Arrays.fill(audio, 0.5f);
        try (var stream = new AssistantPartials(queued::add, () -> decoder, () -> true, emitted::add)) {
            stream.offer(audio, 11_999);
            assertTrue(queued.isEmpty());
            stream.offer(audio, 12_000);
            stream.offer(audio, 24_000);
            assertEquals(1, queued.size());
            queued.remove().run();
            stream.offer(audio, 26_000);
            queued.remove().run();
            assertEquals(java.util.List.of("preview"), emitted);
            assertEquals("final", stream.finish(audio));
            assertEquals(java.util.List.of(12_000, 14_000, 4_000), decoder.lengths);
            for (var block : decoder.blocks) assertEquals(0f, block[0], 0f);
            assertEquals(0.5f, audio[0], 0f);
        }
        assertEquals(1, decoder.closed);
    }

    // spec/app/voice/index.md, "What the owner says is shown as it is heard"
    @Test public void blankFinalUsesTheCompleteClipOnceAndNeverPromotesThePreview() throws Exception {
        for (String last : new String[] { "", " \t\n", "\u2003", null, "spoken words" }) {
            var decoder = new Decode();
            decoder.finalWords = last;
            var previews = new java.util.ArrayList<String>();
            var attempts = new AtomicInteger();
            var audio = new float[16_000];
            audio[0] = 0.4f;
            audio[15_999] = -0.3f;
            assertTrue(AlphaRecognitionService.hasSignal(audio));
            var stream = new AssistantPartials(Runnable::run, () -> decoder, () -> true, previews::add);
            stream.offer(audio, 12_000);
            String finalWords = AlphaRecognitionService.finishRecording(stream, audio, AlphaRecognitionServiceTest::unexpectedDecode, () -> {
                assertEquals(1, decoder.closed);
                assertEquals(0.4f, audio[0], 0f);
                assertEquals(-0.3f, audio[15_999], 0f);
                assertEquals(1, attempts.incrementAndGet());
                return last == null ? "" : "recovered words";
            });
            assertEquals(java.util.List.of("preview"), previews);
            assertEquals(java.util.List.of(12_000, 4_000), decoder.lengths);
            assertEquals(1, decoder.closed);
            if ("spoken words".equals(last)) {
                assertEquals("spoken words", finalWords);
                assertEquals(0, attempts.get());
            } else {
                assertEquals(last == null ? "" : "recovered words", finalWords);
                assertEquals(1, attempts.get());
            }
        }
    }

    // spec/app/voice/index.md, "What the owner says is shown as it is heard"
    @Test public void aBlockedPreviewDoesNotDelayTheFinalOrPublishAfterTheSwitch() throws Exception {
        for (boolean opening : new boolean[] {true, false}) {
            var worker = java.util.concurrent.Executors.newSingleThreadExecutor();
            var entered = new CountDownLatch(1);
            var resume = new CountDownLatch(1);
            var closed = new CountDownLatch(1);
            var previews = new AtomicInteger();
            var attempts = new AtomicInteger();
            var decoder = new Decode();
            decoder.onClose = closed::countDown;
            Runnable block = () -> {
                entered.countDown();
                try {
                    if (!resume.await(30, TimeUnit.SECONDS)) throw new AssertionError("Preview never released");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            };
            if (!opening) decoder.duringDecode = block;
            var session = new AlphaRecognitionService.CaptureSession(null, () -> true);
            try (var stream = new AssistantPartials(worker, () -> {
                if (opening) block.run();
                return decoder;
            }, session::current, ignored -> previews.incrementAndGet())) {
                var audio = new float[16_000];
                audio[0] = 0.4f;
                audio[15_999] = -0.3f;
                stream.offer(audio, 12_000);
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                session.requestStop();
                var words = new FutureTask<>(() -> AlphaRecognitionService.finishRecording(
                    stream, audio, AlphaRecognitionServiceTest::unexpectedDecode, () -> {
                        attempts.incrementAndGet();
                        assertEquals(0.4f, audio[0], 0f);
                        assertEquals(-0.3f, audio[15_999], 0f);
                        return "complete recording";
                    }));
                new Thread(words).start();
                assertEquals("complete recording", words.get(5, TimeUnit.SECONDS));
                assertEquals(1, attempts.get());
                assertEquals(0, decoder.closed);
                if (!opening) assertEquals(1, decoder.cancelled);
                resume.countDown();
                assertTrue(closed.await(5, TimeUnit.SECONDS));
                assertEquals(1, decoder.cancelled);
                assertEquals(1, decoder.closed);
                assertEquals(0, previews.get());
                assertEquals(opening ? 0 : 1, decoder.lengths.size());
                for (var blockCopy : decoder.blocks) assertEquals(0f, blockCopy[0], 0f);
            } finally {
                resume.countDown();
                worker.shutdownNow();
            }
        }
    }

    // spec/app/voice/index.md, "What the owner says is shown as it is heard"
    @Test public void aQueuedPreviewCannotReplaceAWithdrawnCaptureWithBatchRecognition() throws Exception {
        for (boolean cancel : new boolean[] {true, false}) {
            var queued = new java.util.ArrayDeque<Runnable>();
            var owner = new java.util.concurrent.atomic.AtomicBoolean(true);
            var session = new AlphaRecognitionService.CaptureSession(null, owner::get);
            var opened = new AtomicInteger();
            try (var stream = new AssistantPartials(queued::add, () -> {
                opened.incrementAndGet();
                return new Decode();
            }, session::current, ignored -> { throw new AssertionError("Retired preview"); })) {
                var audio = new float[16_000];
                stream.offer(audio, 12_000);
                if (cancel) stream.cancel();
                else owner.set(false);
                assertNull(stream.finishOrBatch(audio, () -> { throw new AssertionError("Retired recording"); }));
                owner.set(true);
                queued.remove().run();
                assertEquals(0, opened.get());
            }
        }
    }

    // spec/app/voice/index.md, "What the owner says is shown as it is heard"
    @Test public void cancellingOrChangingOwnerBeforeBatchRefusesTheWholeRecording() throws Exception {
        for (boolean cancel : new boolean[] { false, true }) {
            var owner = new java.util.concurrent.atomic.AtomicBoolean(true);
            var session = new AlphaRecognitionService.CaptureSession(null, owner::get);
            var decoder = new Decode();
            decoder.finalWords = " ";
            var stream = new AssistantPartials(Runnable::run, () -> decoder, session::current, ignored -> {});
            var audio = new float[12_000];
            audio[0] = 0.4f;
            stream.offer(audio, audio.length);
            session.requestStop();
            if (cancel) decoder.duringDecode = stream::cancel;
            else decoder.onClose = () -> owner.set(false);
            assertNull(AlphaRecognitionService.finishRecording(stream, audio,
                AlphaRecognitionServiceTest::unexpectedDecode, AlphaRecognitionServiceTest::unexpectedDecode));
            assertEquals(1, decoder.closed);
        }
    }

    // spec/app/voice/index.md, "What the owner says is shown as it is heard"
    @Test public void ownerLossBeforeOrDuringBatchDropsWordsAndReleasesTheClient() throws Exception {
        for (boolean before : new boolean[] { false, true }) {
            var owner = new java.util.concurrent.atomic.AtomicBoolean(true);
            var session = new AlphaRecognitionService.CaptureSession(null, owner::get);
            var releases = new AtomicInteger();
            var decoder = new Decode();
            decoder.finalWords = "";
            var stream = new AssistantPartials(Runnable::run, () -> decoder, session::current, ignored -> {});
            var audio = new float[12_000];
            audio[0] = 0.4f;
            stream.offer(audio, audio.length);
            session.requestStop();
            assertNull(stream.finishOrBatch(audio, () -> {
                if (before) owner.set(false);
                return session.recognize(() -> {
                    assertFalse(before);
                    owner.set(false);
                    return "old owner's words";
                }, () -> {}, releases::incrementAndGet);
            }));
            assertEquals(1, releases.get());
            owner.set(true);
            assertFalse(session.current());
        }
    }

    @Test public void cancellationOrOwnerChangeDuringPartialSuppressesBothAnswers() {
        for (boolean cancel : new boolean[] {false, true}) {
            var owner = new java.util.concurrent.atomic.AtomicBoolean(true);
            var decoder = new Decode();
            var stream = new AssistantPartials(Runnable::run, () -> decoder, owner::get,
                ignored -> { throw new AssertionError("Retired partial"); });
            decoder.duringDecode = () -> {
                if (cancel) stream.cancel();
                else owner.set(false);
            };
            try (stream) {
                var audio = new float[12_000];
                stream.offer(audio, audio.length);
                assertNull(stream.finish(audio));
                assertEquals(cancel ? 1 : 0, decoder.cancelled);
                assertEquals(1, decoder.lengths.size());
            }
            assertEquals(1, decoder.closed);
        }
    }

    @Test public void unsupportedOrBrokenStreamKeepsTheWholeClipForBatchRecognition() {
        for (boolean unsupported : new boolean[] {false, true}) {
            var decoder = new Decode();
            decoder.duringDecode = () -> { throw new IllegalStateException("Decoder unavailable"); };
            try (var stream = new AssistantPartials(Runnable::run, () -> {
                if (unsupported) throw new IOException();
                return decoder;
            }, () -> true, ignored -> { throw new AssertionError("Unexpected partial"); })) {
                var audio = new float[12_000];
                audio[0] = 0.4f;
                stream.offer(audio, audio.length);
                assertNull(stream.finish(audio));
                assertEquals(0.4f, audio[0], 0f);
            }
            assertEquals(unsupported ? 0 : 1, decoder.closed);
        }
    }

    // spec/app/voice/index.md, "Story: Mute, interrupt and stop"
    @Test public void closeReturnsImmediatelyWhilePartialWorkerIsBlockedAndClosesDecoderOnceOnFinish() throws Exception {
        var worker = java.util.concurrent.Executors.newSingleThreadExecutor();
        var enteredFactory = new CountDownLatch(1);
        var finishing = new CountDownLatch(1);
        var releaseFactory = new CountDownLatch(1);
        var decoderClosed = new CountDownLatch(1);
        var decoder = new Decode();
        decoder.onClose = decoderClosed::countDown;
        try {
            var stream = new AssistantPartials(
                worker,
                () -> {
                    enteredFactory.countDown();
                    releaseFactory.await(30, TimeUnit.SECONDS);
                    return decoder;
                },
                () -> {
                    if (enteredFactory.getCount() == 0) finishing.countDown();
                    return true;
                },
                ignored -> { throw new AssertionError("Closed stream must not publish"); }
            );
            var audio = new float[12_000];
            stream.offer(audio, audio.length);
            assertTrue(enteredFactory.await(5, TimeUnit.SECONDS));
            var finalWords = new FutureTask<>(() -> stream.finish(audio));
            new Thread(finalWords).start();
            assertTrue(finishing.await(5, TimeUnit.SECONDS));

            stream.cancel();
            assertNull(finalWords.get(5, TimeUnit.SECONDS));
            stream.close();
            assertEquals(0, decoder.closed);

            releaseFactory.countDown();
            assertTrue(decoderClosed.await(5, TimeUnit.SECONDS));
            assertEquals(1, decoder.cancelled);
            assertEquals(1, decoder.closed);
            assertTrue(decoder.lengths.isEmpty());
        } finally {
            releaseFactory.countDown();
            worker.shutdownNow();
        }
    }

    @Test public void failedFieldIsVolatileAndStopsSubsequentOffersAcrossThreads() throws Exception {
        var failedField = AssistantPartials.class.getDeclaredField("failed");
        assertTrue(java.lang.reflect.Modifier.isVolatile(failedField.getModifiers()));
        var worker = java.util.concurrent.Executors.newSingleThreadExecutor();
        var calls = new AtomicInteger();
        var firstFailed = new CountDownLatch(1);
        try (var stream = new AssistantPartials(
            worker,
            () -> {
                calls.incrementAndGet();
                firstFailed.countDown();
                throw new IOException("Streaming unsupported");
            },
            () -> true,
            ignored -> {}
        )) {
            var audio = new float[24_000];
            stream.offer(audio, 12_000);
            assertTrue(firstFailed.await(5, TimeUnit.SECONDS));
            worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
            stream.offer(audio, 24_000);
            worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertEquals(1, calls.get());
        } finally {
            worker.shutdownNow();
        }
    }

    // spec/app/voice/index.md, "Story: Go where the conversation takes me"
    @Test public void cancelledOrStoppedRequestsCannotOpenTheMicWhenDequeued() {
        var starts = new AtomicInteger();
        var cancelled = new AlphaRecognitionService.CaptureSession(null);
        cancelled.cancel();
        assertFalse(cancelled.startIfWanted(starts::incrementAndGet));
        var stopped = new AlphaRecognitionService.CaptureSession(null);
        stopped.requestStop();
        assertFalse(stopped.startIfWanted(starts::incrementAndGet));
        assertEquals(SpeechRecognizer.ERROR_NO_MATCH, stopped.noSignalError(0));
        var assistant = new AlphaRecognitionService.CaptureSession(null, () -> true);
        assistant.requestStop();
        assertFalse(assistant.startIfWanted(starts::incrementAndGet));
        assertEquals(SpeechRecognizer.ERROR_CLIENT, assistant.noSignalError(0));
        var live = new AlphaRecognitionService.CaptureSession(null);
        assertTrue(live.startIfWanted(starts::incrementAndGet));
        live.cancel();
        assertFalse(live.startIfWanted(starts::incrementAndGet));
        assertEquals(1, starts.get());
    }

    @Test public void silenceCannotKeepTheRecorderAfterTheOwnerOrDeviceChanges() {
        for (boolean unavailable : new boolean[] { false, true }) {
            var allowed = new java.util.concurrent.atomic.AtomicBoolean(true);
            var session = new AlphaRecognitionService.CaptureSession(null, () -> {
                if (!allowed.get() && unavailable) throw new IllegalStateException("Owner unavailable");
                return allowed.get();
            });
            var slot = new LocalMicrophoneLease.Slot();
            var mic = session.reserveMicrophone(slot);
            var starts = new AtomicInteger();
            assertTrue(session.startIfWanted(starts::incrementAndGet));
            assertTrue(mic.opened());
            assertTrue(session.canRead());
            allowed.set(false);
            assertFalse(session.canRead());
            allowed.set(true);
            assertFalse(session.current());
            assertFalse(session.startIfWanted(starts::incrementAndGet));
            assertEquals(1, starts.get());
            AlphaRecognitionService.releaseMicrophone(mic, () -> {});
            var draft = slot.reserve(LocalMicrophoneLease.User.DRAFT_RECORDER, false, null);
            assertTrue(draft.release());
        }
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
        var silence = new float[16_000 * 30];
        assertFalse(AlphaRecognitionService.hasSignal(silence));
        var assistant = new AlphaRecognitionService.CaptureSession(null, () -> true);
        assertEquals(SpeechRecognizer.ERROR_NO_MATCH, assistant.noSignalError(silence.length));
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

    // spec/app/voice/index.md, "Story: Go where the conversation takes me"
    @Test public void aQuietUnresolvedSignalCannotVerifyAnEmptyAssistantPrefix() throws Exception {
        var frame = new short[1_024];
        var audio = new float[frame.length];
        for (int i = 0; i < frame.length; i++) {
            frame[i] = (short) (i % 2 == 0 ? 9 : -8);
            audio[i] = frame[i] / 32768f;
        }
        var gate = new AlphaVoiceNoiseGate.PcmSpeechGate();
        assertFalse(gate.processFrame(frame, frame.length, false).speechActive());
        assertTrue(AlphaRecognitionService.hasSignal(audio));
        var assistant = new AlphaRecognitionService.CaptureSession(null, () -> true);
        try (var stream = new AssistantPartials(Runnable::run, Decode::new, assistant::current,
                ignored -> { throw new AssertionError("Unexpected preview"); })) {
            assertEquals("", AlphaRecognitionService.finishRecording(stream, audio,
                AlphaRecognitionServiceTest::unexpectedDecode, () -> ""));
        }
        assertEquals(SpeechRecognizer.ERROR_CLIENT, assistant.unresolvedSignalError());
        var other = new AlphaRecognitionService.CaptureSession(null);
        assertEquals(SpeechRecognizer.ERROR_NO_MATCH, other.unresolvedSignalError());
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

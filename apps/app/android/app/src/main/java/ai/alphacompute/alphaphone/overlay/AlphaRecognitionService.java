package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.AlphaCoreSpeechHost;
import ai.alphacompute.alphaphone.SpokenDomainNormalizer;
import ai.alphacompute.ipc.AlphaCameraCaptureHandoff;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.eliza.plugins.passwords.PasswordSurfaces;
import ai.eliza.voice.InferenceSession;
import ai.eliza.voice.LocalMicrophoneLease;
import ai.eliza.voice.VoiceAssets;
import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Bundle;
import android.os.RemoteException;
import android.os.SystemClock;
import android.speech.RecognitionService;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BooleanSupplier;

/**
 * Offline {@link RecognitionService} qualifying {@link AlphaVoiceInteractionService} for Android 17
 * {@code ROLE_ASSISTANT}, backed directly by on-device Phonon-2 ASR with zero Cloud dependency.
 */
public final class AlphaRecognitionService extends RecognitionService {
    private static final int SAMPLE_RATE_HZ = 16_000;
    private static final int MAX_CAPTURE_SAMPLES = SAMPLE_RATE_HZ * 30;
    private static final float PCM16_SCALE = 32768.0f;
    private static final float MUTED_PEAK_TO_PEAK = 16f / PCM16_SCALE;

    private static ExecutorService recognitionWorker(String name) {
        return Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, name);
            thread.setDaemon(true);
            return thread;
        });
    }

    private final ExecutorService executor = recognitionWorker("AlphaRecognitionWorker");
    private final ExecutorService partialWorker = recognitionWorker("AlphaInterimWorker");
    private final Object sessionLock = new Object();
    private CaptureSession activeSession;

    private BooleanSupplier assistantOwner(Intent request, Callback listener) {
        try {
            if (request == null || !request.getBooleanExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)) return null;
            return assistantOwner(this, listener.getCallingUid());
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    // spec/app/voice/index.md, "What the owner says is shown as it is heard"
    static BooleanSupplier assistantOwner(Context context, int uid) {
        if (!android.os.Process.myUserHandle().equals(android.os.UserHandle.getUserHandleForUid(uid))) return null;
        if (!AlphaCameraCaptureHandoff.signedOnlyPackage(context, uid, "ai.alphacompute.native.assistant")
            && !AlphaCameraCaptureHandoff.signedOnlyPackage(context, uid, AlphaIpcContract.OS_OVERLAY_PACKAGE)) return null;
        var owner = AlphaCoreSpeechHost.brokerOwner(context.getApplicationContext());
        return () -> owner.getAsBoolean() && AlphaIpcContract.isInteractiveAndUnlocked(context)
            && !PasswordSurfaces.visible()
            && context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    @Override protected void onStartListening(Intent recognizerIntent, Callback listener) {
        if (listener == null) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            deliverError(listener, SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS);
            return;
        }
        var owner = assistantOwner(recognizerIntent, listener);
        CaptureSession session = new CaptureSession(listener, owner);
        if (owner != null) {
            session.partials = new AssistantPartials(partialWorker,
                () -> AssistantPartials.open(getApplicationContext(), SAMPLE_RATE_HZ), session::current, session::partial);
        }
        synchronized (sessionLock) {
            if (activeSession != null) {
                activeSession.cancel();
            }
            activeSession = session;
        }
        try {
            executor.execute(() -> runSession(session));
        } catch (RejectedExecutionException stopped) {
            clearIfActive(session);
            session.error(SpeechRecognizer.ERROR_CLIENT);
        }
    }

    @Override protected void onStopListening(Callback listener) {
        synchronized (sessionLock) {
            if (activeSession != null && activeSession.listener == listener) {
                activeSession.requestStop();
            }
        }
    }

    @Override protected void onCancel(Callback listener) {
        synchronized (sessionLock) {
            if (activeSession != null && activeSession.listener == listener) {
                activeSession.cancel();
                activeSession = null;
            }
        }
    }

    @Override public void onDestroy() {
        synchronized (sessionLock) {
            if (activeSession != null) {
                activeSession.cancel();
                activeSession = null;
            }
        }
        executor.shutdownNow();
        for (Runnable dropped : partialWorker.shutdownNow()) {
            dropped.run();
        }
        super.onDestroy();
    }

    // spec/app/voice/index.md, "Story: Go where the conversation takes me"
    private void runSession(CaptureSession session) {
        float[] audio = null;
        try {
            if (session.cancelled) return;
            if (session.stopRequested) {
                session.error(session.noSignalError(0));
                return;
            }
            if (!session.current()) {
                session.error(SpeechRecognizer.ERROR_CLIENT);
                return;
            }
            audio = capture(session);
            if (session.cancelled || audio == null) return;
            if (!session.current()) {
                session.error(SpeechRecognizer.ERROR_CLIENT);
                return;
            }
            if (session.partials != null) session.requestStop();
            deliverEndOfSpeech(session.listener);
            if (!hasSignal(audio)) {
                session.error(session.noSignalError(audio.length));
                return;
            }
            transcribe(session, audio);
        } catch (SecurityException denied) {
            session.error(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS);
        } catch (RuntimeException unavailable) {
            session.error(SpeechRecognizer.ERROR_AUDIO);
        } finally {
            if (audio != null) Arrays.fill(audio, 0f);
            if (session.partials != null) session.partials.close();
            clearIfActive(session);
        }
    }

    static boolean hasSignal(float[] audio) {
        if (audio.length < 2) return false;
        float low = audio[0];
        float high = low;
        for (int index = 1; index < audio.length; index++) {
            low = Math.min(low, audio[index]);
            high = Math.max(high, audio[index]);
            if (high - low > MUTED_PEAK_TO_PEAK) return true;
        }
        return false;
    }

    private static float[] capture(CaptureSession session) {
        int minBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBytes <= 0) {
            session.error(SpeechRecognizer.ERROR_AUDIO);
            return null;
        }
        LocalMicrophoneLease lease;
        try {
            lease = session.reserveMicrophone(LocalMicrophoneLease.PROCESS);
        } catch (LocalMicrophoneLease.Refused busy) {
            session.error(SpeechRecognizer.ERROR_RECOGNIZER_BUSY);
            return null;
        }
        AudioRecord recorder = null;
        float[] samples = null;
        short[] chunk = null;
        try {
            recorder = new AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                Math.max(minBytes * 2, SAMPLE_RATE_HZ / 2)
            );
            if (recorder.getState() != AudioRecord.STATE_INITIALIZED) {
                session.error(SpeechRecognizer.ERROR_AUDIO);
                return null;
            }
            if (!session.startIfWanted(recorder::startRecording)) return new float[0];
            if (recorder.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                session.error(SpeechRecognizer.ERROR_AUDIO);
                return null;
            }
            if (!lease.opened()) return new float[0];
            if (!session.current()) return new float[0];
            deliverReadyForSpeech(session.listener);
            var noiseGate = new AlphaVoiceNoiseGate.PcmSpeechGate();
            chunk = new short[1024];
            samples = new float[MAX_CAPTURE_SAMPLES];
            long deadline = SystemClock.elapsedRealtime() + MAX_CAPTURE_SAMPLES * 1000L / SAMPLE_RATE_HZ;
            int count = 0;
            int buffered = 0;
            while (count < samples.length && SystemClock.elapsedRealtime() < deadline && session.canRead()) {
                int frameSize = Math.min(chunk.length, samples.length - count);
                int read = recorder.read(chunk, buffered, frameSize - buffered, AudioRecord.READ_NON_BLOCKING);
                if (session.cancelled) return null;
                if (read < 0) {
                    session.error(SpeechRecognizer.ERROR_AUDIO);
                    return null;
                }
                if (read == 0) {
                    SystemClock.sleep(10);
                    continue;
                }
                buffered += read;
                if (buffered < frameSize) continue;
                for (int i = 0; i < buffered; i++) samples[count++] = chunk[i] / PCM16_SCALE;
                var decision = noiseGate.processFrame(chunk, buffered, false);
                buffered = 0;
                deliverRmsChanged(session.listener, recognizerDb(decision.fullRms()));
                if (decision.speechJustStarted()) deliverBeginningOfSpeech(session.listener);
                if (decision.shouldEndSpeech()) break;
                if (decision.speechActive() && session.partials != null) session.partials.offer(samples, count);
            }
            if (!session.current()) return new float[0];
            for (int i = 0; i < buffered; i++) samples[count++] = chunk[i] / PCM16_SCALE;
            if (count < samples.length) return Arrays.copyOf(samples, count);
            float[] complete = samples;
            samples = null;
            return complete;
        } finally {
            if (chunk != null) Arrays.fill(chunk, (short) 0);
            if (samples != null) Arrays.fill(samples, 0f);
            releaseMicrophone(lease, recorder == null ? () -> {} : recorder::release);
        }
    }

    static void releaseMicrophone(LocalMicrophoneLease lease, Runnable release) {
        lease.cancel();
        try {
            release.run();
        } catch (RuntimeException | Error unconfirmed) {
            lease.releaseUnconfirmed();
            throw unconfirmed;
        }
        lease.release();
    }

    static float recognizerDb(float rms) {
        if (!Float.isFinite(rms) || rms <= 0f) return -2f;
        return Math.max(-2f, Math.min(10f, (float) (20d * Math.log10(rms / 0.01d)) - 2f));
    }

    // spec/app/voice/index.md, "What the owner says is shown as it is heard"
    private void transcribe(CaptureSession session, float[] audio) {
        try {
            Callable<String> wholeClip = () -> {
                if (!session.current()) return null;
                InferenceSession.Client client = VoiceAssets.sharedInference(getApplicationContext()).client();
                return session.recognize(() -> client.transcribe(audio), client::cancel, client::release);
            };
            String transcript = finishRecording(session.partials, audio, wholeClip, () -> {
                if (!session.current()) return null;
                var model = VoiceAssets.install(getApplicationContext()).openAsr();
                return session.recognize(() -> model.transcribe(audio), model::cancel, model::close);
            });
            String cleaned = transcript == null || transcript.isBlank() ? "" : SpokenDomainNormalizer.normalize(transcript.trim());
            synchronized (session) {
                if (!session.current()) session.error(SpeechRecognizer.ERROR_CLIENT);
                else if (cleaned.isEmpty()) session.error(session.unresolvedSignalError());
                else deliverResults(session.listener, words(cleaned));
            }
        } catch (Exception | LinkageError failed) {
            session.error(SpeechRecognizer.ERROR_CLIENT);
        }
    }

    // spec/app/voice/index.md, "What the owner says is shown as it is heard"
    static String finishRecording(AssistantPartials partials, float[] audio,
            Callable<String> sharedClip, Callable<String> privateClip) throws Exception {
        return partials == null ? sharedClip.call() : partials.finishOrBatch(audio, privateClip);
    }

    private static Bundle words(String text) {
        Bundle result = new Bundle();
        ArrayList<String> matches = new ArrayList<>(1);
        matches.add(text);
        result.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, matches);
        return result;
    }

    private void clearIfActive(CaptureSession session) {
        synchronized (sessionLock) {
            if (activeSession == session) {
                activeSession = null;
            }
        }
    }

    private static void deliverReadyForSpeech(Callback listener) {
        try {
            listener.readyForSpeech(Bundle.EMPTY);
        } catch (RemoteException ignored) {
        }
    }

    private static void deliverBeginningOfSpeech(Callback listener) {
        try {
            listener.beginningOfSpeech();
        } catch (RemoteException ignored) {
        }
    }

    private static void deliverRmsChanged(Callback listener, float rmsDb) {
        try {
            listener.rmsChanged(rmsDb);
        } catch (RemoteException ignored) {
        }
    }

    private static void deliverEndOfSpeech(Callback listener) {
        try {
            listener.endOfSpeech();
        } catch (RemoteException ignored) {
        }
    }

    private static void deliverResults(Callback listener, Bundle results) {
        try {
            listener.results(results);
        } catch (RemoteException ignored) {
        }
    }

    private static void deliverError(Callback listener, int errorCode) {
        try {
            listener.error(errorCode);
        } catch (RemoteException ignored) {
        }
    }

    static final class CaptureSession {
        final Callback listener;
        private volatile boolean stopRequested;
        private volatile boolean cancelled;
        private Runnable cancelInference;
        private final BooleanSupplier owner;
        private AssistantPartials partials;
        private volatile boolean retired;

        boolean current() {
            if (cancelled || retired) return false;
            if (owner == null) return true;
            try {
                if (owner.getAsBoolean()) return !cancelled && !retired;
            } catch (RuntimeException unavailable) {
            }
            retired = true;
            requestStop();
            return false;
        }

        synchronized void partial(String text) {
            if (stopRequested || !current()) return;
            try {
                listener.partialResults(words(text));
            } catch (RemoteException disconnected) {
                cancel();
            }
        }

        CaptureSession(Callback listener) {
            this(listener, null);
        }

        CaptureSession(Callback listener, BooleanSupplier owner) {
            this.listener = listener;
            this.owner = owner;
        }

        boolean canRead() {
            return !stopRequested && current();
        }

        LocalMicrophoneLease reserveMicrophone(LocalMicrophoneLease.Slot slot) {
            return slot.reserve(LocalMicrophoneLease.User.LIVE_CAPTURE, false, this::requestStop);
        }

        synchronized boolean startIfWanted(Runnable start) {
            if (!canRead()) return false;
            start.run();
            return true;
        }

        synchronized void requestStop() {
            stopRequested = true;
        }

        synchronized void cancel() {
            if (cancelled) return;
            cancelled = true;
            stopRequested = true;
            if (partials != null) partials.cancel();
            if (cancelInference != null) cancelInference.run();
        }

        String recognize(Callable<String> decode, Runnable cancel, Runnable release) throws Exception {
            try {
                synchronized (this) {
                    if (!current()) return null;
                    cancelInference = cancel;
                }
                String transcript = decode.call();
                return current() ? transcript : null;
            } finally {
                synchronized (this) {
                    cancelInference = null;
                }
                release.run();
            }
        }

        // spec/app/voice/index.md, "Story: Go where the conversation takes me"
        int noSignalError(int samples) {
            return samples > 0 ? SpeechRecognizer.ERROR_NO_MATCH : unresolvedSignalError();
        }

        int unresolvedSignalError() {
            return owner == null ? SpeechRecognizer.ERROR_NO_MATCH : SpeechRecognizer.ERROR_CLIENT;
        }

        synchronized void error(int code) {
            if (cancelled) return;
            if (partials != null) {
                stopRequested = true;
                partials.cancel();
            }
            deliverError(listener, code);
        }
    }
}

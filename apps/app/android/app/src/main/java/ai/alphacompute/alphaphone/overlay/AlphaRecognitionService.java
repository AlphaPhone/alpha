package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.SpokenDomainNormalizer;
import ai.eliza.voice.InferenceSession;
import ai.eliza.voice.VoiceAssets;
import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Bundle;
import android.os.RemoteException;
import android.os.SystemClock;
import android.speech.RecognitionService;
import android.speech.SpeechRecognizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Offline {@link RecognitionService} qualifying {@link AlphaVoiceInteractionService} for Android 17
 * {@code ROLE_ASSISTANT}, backed directly by on-device Phonon-2 ASR with zero Cloud dependency.
 */
public final class AlphaRecognitionService extends RecognitionService {
    private static final int SAMPLE_RATE_HZ = 16_000;
    private static final int MAX_CAPTURE_SAMPLES = SAMPLE_RATE_HZ * 30;

    private final ExecutorService executor = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "AlphaRecognitionWorker");
        thread.setDaemon(true);
        return thread;
    });
    private final Object sessionLock = new Object();
    private CaptureSession activeSession;

    @Override protected void onStartListening(Intent recognizerIntent, Callback listener) {
        if (listener == null) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            deliverError(listener, SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS);
            return;
        }
        CaptureSession session = new CaptureSession(listener);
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
        super.onDestroy();
    }

    // spec/app/voice/index.md, "Story: Go where the conversation takes me"
    private void runSession(CaptureSession session) {
        try {
            if (session.cancelled) return;
            if (session.stopRequested) {
                session.error(SpeechRecognizer.ERROR_NO_MATCH);
                return;
            }
            float[] audio = capture(session);
            if (session.cancelled || audio == null) return;
            deliverEndOfSpeech(session.listener);
            if (audio.length == 0) {
                session.error(SpeechRecognizer.ERROR_NO_MATCH);
                return;
            }
            transcribe(session, audio);
        } catch (SecurityException denied) {
            session.error(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS);
        } catch (RuntimeException unavailable) {
            session.error(SpeechRecognizer.ERROR_AUDIO);
        } finally {
            clearIfActive(session);
        }
    }

    private static float[] capture(CaptureSession session) {
        int minBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBytes <= 0) {
            session.error(SpeechRecognizer.ERROR_AUDIO);
            return null;
        }
        var recorder = new AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            Math.max(minBytes * 2, SAMPLE_RATE_HZ / 2)
        );
        try {
            if (recorder.getState() != AudioRecord.STATE_INITIALIZED) {
                session.error(SpeechRecognizer.ERROR_AUDIO);
                return null;
            }
            if (!session.startIfWanted(recorder::startRecording)) return new float[0];
            if (recorder.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                session.error(SpeechRecognizer.ERROR_AUDIO);
                return null;
            }
            if (session.cancelled) return null;
            deliverReadyForSpeech(session.listener);
            var noiseGate = new AlphaVoiceNoiseGate.PcmSpeechGate();
            short[] chunk = new short[1024];
            float[] samples = new float[MAX_CAPTURE_SAMPLES];
            long deadline = SystemClock.elapsedRealtime() + MAX_CAPTURE_SAMPLES * 1000L / SAMPLE_RATE_HZ;
            int count = 0;
            int buffered = 0;
            while (!session.stopRequested && count < samples.length && SystemClock.elapsedRealtime() < deadline) {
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
                for (int i = 0; i < buffered; i++) samples[count++] = chunk[i] / 32768.0f;
                var decision = noiseGate.processFrame(chunk, buffered, false);
                buffered = 0;
                deliverRmsChanged(session.listener, recognizerDb(decision.fullRms()));
                if (decision.speechJustStarted()) deliverBeginningOfSpeech(session.listener);
                if (decision.shouldEndSpeech()) break;
            }
            if (session.cancelled) return null;
            for (int i = 0; i < buffered; i++) samples[count++] = chunk[i] / 32768.0f;
            return count == samples.length ? samples : Arrays.copyOf(samples, count);
        } finally {
            recorder.release();
        }
    }

    static float recognizerDb(float rms) {
        if (!Float.isFinite(rms) || rms <= 0f) return -2f;
        return Math.max(-2f, Math.min(10f, (float) (20d * Math.log10(rms / 0.01d)) - 2f));
    }

    private void transcribe(CaptureSession session, float[] audio) {
        try {
            InferenceSession inference = VoiceAssets.sharedInference(getApplicationContext());
            String transcript = inference.client().transcribe(audio);
            String cleaned = transcript == null ? "" : SpokenDomainNormalizer.normalize(transcript.trim());
            if (session.cancelled) return;
            if (cleaned.isEmpty()) {
                deliverError(session.listener, SpeechRecognizer.ERROR_NO_MATCH);
            } else {
                Bundle bundle = new Bundle();
                ArrayList<String> matches = new ArrayList<>(1);
                matches.add(cleaned);
                bundle.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, matches);
                bundle.putFloatArray(SpeechRecognizer.CONFIDENCE_SCORES, new float[] { 1.0f });
                deliverResults(session.listener, bundle);
            }
        } catch (Exception | LinkageError failed) {
            session.error(SpeechRecognizer.ERROR_CLIENT);
        }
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

        CaptureSession(Callback listener) {
            this.listener = listener;
        }

        synchronized boolean startIfWanted(Runnable start) {
            if (stopRequested) return false;
            start.run();
            return true;
        }

        synchronized void requestStop() {
            stopRequested = true;
        }

        synchronized void cancel() {
            cancelled = true;
            stopRequested = true;
        }

        void error(int code) {
            if (!cancelled) deliverError(listener, code);
        }
    }
}

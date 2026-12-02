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
import android.speech.RecognitionService;
import android.speech.SpeechRecognizer;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Offline {@link RecognitionService} qualifying {@link AlphaVoiceInteractionService} for Android 17
 * {@code ROLE_ASSISTANT}, backed directly by on-device Phonon-2 ASR with zero Cloud dependency.
 */
public final class AlphaRecognitionService extends RecognitionService {
    private static final int SAMPLE_RATE_HZ = 16_000;
    private static final int MAX_CAPTURE_SAMPLES = SAMPLE_RATE_HZ * 30;
    private static final int SILENCE_STOP_WINDOWS = 25;
    private static final float SPEECH_RMS_THRESHOLD = 0.015f;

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
        executor.execute(() -> runSession(session));
    }

    @Override protected void onStopListening(Callback listener) {
        synchronized (sessionLock) {
            if (activeSession != null) {
                activeSession.requestStop();
            }
        }
    }

    @Override protected void onCancel(Callback listener) {
        synchronized (sessionLock) {
            if (activeSession != null) {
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

    private void runSession(CaptureSession session) {
        int minBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        );
        if (minBytes <= 0) {
            deliverError(session.listener, SpeechRecognizer.ERROR_AUDIO);
            clearIfActive(session);
            return;
        }
        AudioRecord recorder;
        try {
            recorder = new AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                Math.max(minBytes * 2, SAMPLE_RATE_HZ / 2)
            );
        } catch (SecurityException denied) {
            deliverError(session.listener, SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS);
            clearIfActive(session);
            return;
        } catch (IllegalArgumentException unavailable) {
            deliverError(session.listener, SpeechRecognizer.ERROR_AUDIO);
            clearIfActive(session);
            return;
        }
        if (recorder.getState() != AudioRecord.STATE_INITIALIZED) {
            recorder.release();
            deliverError(session.listener, SpeechRecognizer.ERROR_AUDIO);
            clearIfActive(session);
            return;
        }

        ByteArrayOutputStream pcmBytes = new ByteArrayOutputStream(SAMPLE_RATE_HZ * 4);
        boolean speechStarted = false;
        int silentWindowsAfterSpeech = 0;
        int capturedSamples = 0;
        short[] chunk = new short[1024];

        try {
            recorder.startRecording();
            deliverReadyForSpeech(session.listener);
            while (!session.cancelled.get() && !session.stopRequested.get() && capturedSamples < MAX_CAPTURE_SAMPLES) {
                int read = recorder.read(chunk, 0, chunk.length);
                if (read < 0) {
                    deliverError(session.listener, SpeechRecognizer.ERROR_AUDIO);
                    return;
                }
                if (read == 0) continue;
                double sumSq = 0.0d;
                for (int i = 0; i < read; i++) {
                    short sample = chunk[i];
                    pcmBytes.write(sample & 0xFF);
                    pcmBytes.write((sample >>> 8) & 0xFF);
                    double normalized = sample / 32768.0d;
                    sumSq += normalized * normalized;
                }
                capturedSamples += read;
                float rms = (float) Math.sqrt(sumSq / read);
                float rmsDb = rms > 1e-6f ? (float) (20.0d * Math.log10(rms)) : -60.0f;
                deliverRmsChanged(session.listener, rmsDb);
                if (rms >= SPEECH_RMS_THRESHOLD) {
                    if (!speechStarted) {
                        speechStarted = true;
                        deliverBeginningOfSpeech(session.listener);
                    }
                    silentWindowsAfterSpeech = 0;
                } else if (speechStarted) {
                    silentWindowsAfterSpeech++;
                    if (silentWindowsAfterSpeech >= SILENCE_STOP_WINDOWS) {
                        break;
                    }
                }
            }
        } catch (RuntimeException audioFailed) {
            if (!session.cancelled.get()) {
                deliverError(session.listener, SpeechRecognizer.ERROR_AUDIO);
            }
            return;
        } finally {
            try {
                if (recorder.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                    recorder.stop();
                }
            } catch (IllegalStateException ignored) {
            }
            recorder.release();
        }

        if (session.cancelled.get()) {
            clearIfActive(session);
            return;
        }

        deliverEndOfSpeech(session.listener);
        byte[] raw = pcmBytes.toByteArray();
        int sampleCount = raw.length / 2;
        if (sampleCount == 0) {
            deliverError(session.listener, SpeechRecognizer.ERROR_NO_MATCH);
            clearIfActive(session);
            return;
        }

        float[] audio = new float[sampleCount];
        for (int i = 0; i < sampleCount; i++) {
            int lo = raw[i * 2] & 0xFF;
            int hi = raw[i * 2 + 1];
            short sample = (short) ((hi << 8) | lo);
            audio[i] = sample / 32768.0f;
        }

        try {
            InferenceSession inference = VoiceAssets.sharedInference(getApplicationContext());
            String transcript = inference.client().transcribe(audio);
            String cleaned = transcript == null ? "" : SpokenDomainNormalizer.normalize(transcript.trim());
            if (session.cancelled.get()) return;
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
            if (!session.cancelled.get()) {
                deliverError(session.listener, SpeechRecognizer.ERROR_CLIENT);
            }
        } finally {
            clearIfActive(session);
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

    private static final class CaptureSession {
        final Callback listener;
        final AtomicBoolean stopRequested = new AtomicBoolean(false);
        final AtomicBoolean cancelled = new AtomicBoolean(false);

        CaptureSession(Callback listener) {
            this.listener = listener;
        }

        void requestStop() {
            stopRequested.set(true);
        }

        void cancel() {
            cancelled.set(true);
            stopRequested.set(true);
        }
    }
}

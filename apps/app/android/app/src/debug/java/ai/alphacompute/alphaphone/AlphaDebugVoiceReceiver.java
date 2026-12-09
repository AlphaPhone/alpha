package ai.alphacompute.alphaphone;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Debug-only broadcast receiver that injects paced 16 kHz mono PCM16 audio into
 * {@link AlphaDebugAudioFeed} for automated Android emulator barge-in testing.
 * Strictly disabled in release builds via {@code BuildConfig.DEBUG}.
 */
public final class AlphaDebugVoiceReceiver extends BroadcastReceiver {
 public static final String ACTION_DEBUG_INJECT_VOICE_PCM = "ai.alphacompute.alphaphone.DEBUG_INJECT_VOICE_PCM";
 private static final String TAG = "AlphaDebugVoice";
 private static final int DEFAULT_DURATION_MS = 600;
 private static final float DEFAULT_AMPLITUDE = 0.35f;
 private static final int MAX_DELAY_MS = 15_000;

 private static ExecutorService worker;
 private static Handler mainHandler;

 private static synchronized ExecutorService worker() {
  if (worker == null) {
   worker = Executors.newSingleThreadExecutor(task -> {
    Thread thread = new Thread(task, "AlphaDebugVoiceInject");
    thread.setDaemon(true);
    return thread;
   });
  }
  return worker;
 }

 private static synchronized Handler mainHandler() {
  if (mainHandler == null) {
   mainHandler = new Handler(Looper.getMainLooper());
  }
  return mainHandler;
 }

 @Override public void onReceive(Context context, Intent intent) {
  if (!BuildConfig.DEBUG || context == null || intent == null) return;
  if (!ACTION_DEBUG_INJECT_VOICE_PCM.equals(intent.getAction())) return;

  String mode = intent.getStringExtra("mode");
  String wavPath = intent.getStringExtra("wavPath");
  String transcript = intent.getStringExtra("transcript");
  int durationMs = intent.getIntExtra("durationMs", DEFAULT_DURATION_MS);
  float amplitude = intent.getFloatExtra("amplitude", DEFAULT_AMPLITUDE);
  int delayMs = Math.max(0, Math.min(MAX_DELAY_MS, intent.getIntExtra("delayMs", 0)));

  Runnable task = () -> worker().execute(() -> dispatch(mode, wavPath, transcript, durationMs, amplitude));
  if (delayMs > 0) {
   mainHandler().postDelayed(task, delayMs);
  } else {
   task.run();
  }
 }

 private static void dispatch(String mode, String wavPath, String transcript, int durationMs, float amplitude) {
  if (!BuildConfig.DEBUG) return;
  AlphaDebugAudioFeed feed = AlphaDebugAudioFeed.shared();
  if ("clear".equalsIgnoreCase(mode)) {
   feed.clear();
   Log.i(TAG, "{\"action\":\"clear\",\"ok\":true}");
   return;
  }
  if (wavPath != null && !wavPath.isBlank()) {
   try {
    feed.injectFile(new File(wavPath.trim()), transcript);
    Log.i(TAG, "{\"action\":\"injectFile\",\"ok\":true}");
   } catch (IOException | SecurityException failure) {
    Log.w(TAG, "{\"action\":\"injectFile\",\"ok\":false}");
   }
   return;
  }
  if ("silence".equalsIgnoreCase(mode)) {
   feed.injectSilence(durationMs);
   Log.i(TAG, "{\"action\":\"injectSilence\",\"ok\":true}");
   return;
  }
  feed.injectSpeechBurst(durationMs, amplitude, transcript);
  Log.i(TAG, "{\"action\":\"injectSpeechBurst\",\"ok\":true}");
 }
}

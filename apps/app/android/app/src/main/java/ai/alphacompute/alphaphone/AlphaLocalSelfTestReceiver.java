package ai.alphacompute.alphaphone;

import ai.alphacompute.localllm.AlphaLocalChatTemplate;
import ai.alphacompute.localllm.AlphaLocalInferenceHost;
import ai.alphacompute.localllm.AlphaLocalLlmCatalog;
import ai.alphacompute.localllm.AlphaLocalModelManager;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentService;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import ai.eliza.os.agent.ChannelPolicy.Outcome;
import ai.eliza.os.agent.ChannelPolicy.OutcomeKind;
import ai.eliza.voice.InferenceSession;
import ai.eliza.voice.ParadeeVoice;
import ai.eliza.voice.VoiceAssets;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Debug-only receiver exercising local Gemma 4 cold+warm inference, BGE-small 384-dim embeddings,
 * bidirectional Paradee TTS/VAD/ASR loopback, and zero-cloud Node 26 {@code agent.mjs} streaming
 * on a {@code userdebug} device without holding a {@code BroadcastReceiver} ANR window.
 */
public final class AlphaLocalSelfTestReceiver extends BroadcastReceiver {
  public static final String ACTION_LOCAL_SELF_TEST = "ai.alphacompute.action.LOCAL_SELF_TEST";
  private static final String TAG = "AlphaLocalSelfTest";
  private static final String DEFAULT_PROMPT = "Say hello from Alpha on-device in five words.";
  private static final String DEFAULT_WARM_PROMPT = "Reply with three words: local mode active.";
  private static final String DEFAULT_VOICE_TEXT = "Alpha local voice check";
  private static final String EMBEDDING_MODEL_ID = "bge-small-en-v1.5";
  private static final String EMBEDDING_SAMPLE_TEXT = "Alpha on-device memory embedding check";
  private static final int ELIZA_POOLING_CLS = 2;
  private static final int EXPECTED_EMBEDDING_DIMS = 384;
  private static final int DEFAULT_MAX_TOKENS = 32;
  private static final int ASR_SAMPLE_RATE = 16_000;
  private static final long WAKE_LOCK_TIMEOUT_MS = 5L * 60_000L;
  private static final long AGENT_READY_TIMEOUT_MS = 120_000L;
  private static final long AGENT_CALL_TIMEOUT_MS = 180_000L;

  private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
  private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(task -> {
    Thread thread = new Thread(task, "AlphaLocalSelfTest");
    thread.setDaemon(true);
    return thread;
  });

  @Override public void onReceive(Context context, Intent intent) {
    if (!BuildConfig.DEBUG || context == null || intent == null) return;
    if (!ACTION_LOCAL_SELF_TEST.equals(intent.getAction())) return;
    if (!RUNNING.compareAndSet(false, true)) {
      Log.w(TAG, "{\"stage\":\"busy\",\"ok\":false,\"error\":\"Self-test already running\"}");
      return;
    }
    Context appContext = context.getApplicationContext();
    String stage = intent.getStringExtra("stage");
    String resolvedStage = stage == null || stage.isBlank() ? "all" : stage.trim();
    String prompt = intent.getStringExtra("prompt");
    String resolvedPrompt = prompt == null || prompt.isBlank() ? DEFAULT_PROMPT : prompt;
    String warmPrompt = intent.getStringExtra("warmPrompt");
    String resolvedWarmPrompt = warmPrompt == null || warmPrompt.isBlank() ? DEFAULT_WARM_PROMPT : warmPrompt;
    String voiceText = intent.getStringExtra("voiceText");
    String resolvedVoiceText = voiceText == null || voiceText.isBlank() ? DEFAULT_VOICE_TEXT : voiceText;
    int maxTokens = Math.max(4, Math.min(256, intent.getIntExtra("maxTokens", DEFAULT_MAX_TOKENS)));
    String modelId = intent.getStringExtra("modelId");

    WORKER.execute(() -> {
      PowerManager.WakeLock wakeLock = acquireWakeLock(appContext);
      try {
        runSuite(appContext, resolvedStage, modelId, resolvedPrompt, resolvedWarmPrompt, resolvedVoiceText, maxTokens);
      } finally {
        releaseWakeLock(wakeLock);
        RUNNING.set(false);
      }
    });
  }

  private static PowerManager.WakeLock acquireWakeLock(Context appContext) {
    try {
      PowerManager power = appContext.getSystemService(PowerManager.class);
      if (power == null) return null;
      PowerManager.WakeLock lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AlphaPhone:LocalSelfTest");
      lock.setReferenceCounted(false);
      lock.acquire(WAKE_LOCK_TIMEOUT_MS);
      return lock;
    } catch (RuntimeException unavailable) {
      return null;
    }
  }

  private static void releaseWakeLock(PowerManager.WakeLock lock) {
    if (lock == null) return;
    try {
      if (lock.isHeld()) lock.release();
    } catch (RuntimeException ignored) {
    }
  }

  private static void runSuite(
    Context appContext,
    String stage,
    String requestedModelId,
    String prompt,
    String warmPrompt,
    String voiceText,
    int maxTokens
  ) {
    long suiteStart = SystemClock.elapsedRealtime();
    JSONObject report = new JSONObject();
    boolean runLlm = "all".equals(stage) || "llm".equals(stage);
    boolean runVoice = "all".equals(stage) || "voice".equals(stage);
    boolean runAgent = "all".equals(stage) || "agent".equals(stage);

    JSONObject voiceResult = runVoice ? runVoiceLoopback(appContext, voiceText) : skipped("voice");
    JSONObject llmResult = runLlm ? runLlmCheck(appContext, requestedModelId, prompt, warmPrompt, maxTokens) : skipped("llm");
    JSONObject agentResult = runAgent ? runAgentCheck(appContext) : skipped("agent");

    boolean voiceOk = !runVoice || voiceResult.optBoolean("ok", false);
    boolean llmOk = !runLlm || llmResult.optBoolean("ok", false);
    boolean agentOk = !runAgent || agentResult.optBoolean("ok", false);
    boolean allOk = llmOk && voiceOk && agentOk;
    long totalMs = SystemClock.elapsedRealtime() - suiteStart;

    try {
      report.put("stage", "summary")
        .put("ok", allOk)
        .put("requestedStage", stage)
        .put("totalLatencyMs", totalMs)
        .put("llmOk", llmOk)
        .put("voiceOk", voiceOk)
        .put("agentOk", agentOk)
        .put("llm", llmResult)
        .put("voice", voiceResult)
        .put("agent", agentResult);
    } catch (JSONException ignored) {
    }
    writeReportAtomically(appContext, report);
    Log.i(TAG, report.toString());
  }

  private static JSONObject runLlmCheck(
    Context appContext,
    String requestedModelId,
    String prompt,
    String warmPrompt,
    int maxTokens
  ) {
    long start = SystemClock.elapsedRealtime();
    JSONObject out = new JSONObject();
    try {
      AlphaLocalModelManager manager = AlphaLocalModelManager.shared(appContext);
      AlphaLocalInferenceHost host = AlphaLocalInferenceHost.shared(appContext);
      host.start();
      String modelId = requestedModelId == null || requestedModelId.isBlank()
        ? (manager.activeModelId() == null || manager.activeModelId().isBlank() ? AlphaLocalLlmCatalog.DEFAULT_MODEL_ID : manager.activeModelId())
        : requestedModelId.trim();
      boolean engineAvailable = host.isEngineAvailable();
      out.put("stage", "llm")
        .put("modelId", modelId)
        .put("engineAvailable", engineAvailable)
        .put("socket", host.socketPath().toString());

      long coldStart = SystemClock.elapsedRealtime();
      AlphaLocalChatTemplate.ParsedCompletion cold = host.generate(
        modelId,
        List.of(AlphaLocalChatTemplate.ChatMessage.of("user", prompt)),
        List.of(),
        maxTokens,
        0.0f,
        null
      );
      long coldLatencyMs = Math.max(1L, SystemClock.elapsedRealtime() - coldStart);
      int coldPromptTokens = cold.usage() == null ? 0 : cold.usage().promptTokens();
      int coldCompletionTokens = cold.usage() == null ? 0 : cold.usage().completionTokens();
      double coldTokPerSec = coldCompletionTokens > 0 ? (coldCompletionTokens * 1000.0d) / coldLatencyMs : 0.0d;
      boolean coldOk = !cold.text().isBlank();

      long warmStart = SystemClock.elapsedRealtime();
      AlphaLocalChatTemplate.ParsedCompletion warm = host.generate(
        modelId,
        List.of(AlphaLocalChatTemplate.ChatMessage.of("user", warmPrompt)),
        List.of(),
        maxTokens,
        0.0f,
        null
      );
      long warmLatencyMs = Math.max(1L, SystemClock.elapsedRealtime() - warmStart);
      int warmPromptTokens = warm.usage() == null ? 0 : warm.usage().promptTokens();
      int warmCompletionTokens = warm.usage() == null ? 0 : warm.usage().completionTokens();
      double warmTokPerSec = warmCompletionTokens > 0 ? (warmCompletionTokens * 1000.0d) / warmLatencyMs : 0.0d;
      boolean warmOk = !warm.text().isBlank();

      AlphaLocalLlmCatalog.ModelEntry embeddingEntry = AlphaLocalLlmCatalog.byId(EMBEDDING_MODEL_ID);
      boolean embeddingPresent = embeddingEntry != null && manager.isInstalled(embeddingEntry);
      boolean embeddingOk = !embeddingPresent;
      int embeddingDims = 0;
      long embeddingLatencyMs = 0L;
      String embeddingError = null;
      if (embeddingPresent) {
        long embStart = SystemClock.elapsedRealtime();
        try {
          float[] vec = host.embed(EMBEDDING_MODEL_ID, EMBEDDING_SAMPLE_TEXT, ELIZA_POOLING_CLS);
          embeddingLatencyMs = Math.max(1L, SystemClock.elapsedRealtime() - embStart);
          embeddingDims = vec == null ? 0 : vec.length;
          embeddingOk = embeddingDims == EXPECTED_EMBEDDING_DIMS;
        } catch (Exception embFailed) {
          embeddingLatencyMs = Math.max(1L, SystemClock.elapsedRealtime() - embStart);
          embeddingOk = false;
          embeddingError = embFailed.getClass().getSimpleName() + ": " + String.valueOf(embFailed.getMessage());
        }
      }

      long totalMs = Math.max(1L, SystemClock.elapsedRealtime() - start);
      out.put("ok", coldOk && warmOk && embeddingOk)
        .put("latencyMs", totalMs)
        .put("coldLatencyMs", coldLatencyMs)
        .put("coldPromptTokens", coldPromptTokens)
        .put("coldCompletionTokens", coldCompletionTokens)
        .put("coldTokensPerSecond", round2(coldTokPerSec))
        .put("promptTokens", warmPromptTokens)
        .put("completionTokens", warmCompletionTokens)
        .put("tokensPerSecond", round2(warmTokPerSec))
        .put("text", cold.text())
        .put("warmLatencyMs", warmLatencyMs)
        .put("warmPromptTokens", warmPromptTokens)
        .put("warmCompletionTokens", warmCompletionTokens)
        .put("warmTokensPerSecond", round2(warmTokPerSec))
        .put("warmText", warm.text())
        .put("embeddingModelId", EMBEDDING_MODEL_ID)
        .put("embeddingPresent", embeddingPresent)
        .put("embeddingOk", embeddingOk)
        .put("embeddingDims", embeddingDims)
        .put("embeddingLatencyMs", embeddingLatencyMs);
      if (embeddingError != null) {
        out.put("embeddingError", embeddingError);
      }
    } catch (Exception failed) {
      putFailure(out, "llm", start, failed);
    }
    Log.i(TAG, out.toString());
    return out;
  }

  private static JSONObject runVoiceLoopback(Context appContext, String voiceText) {
    long start = SystemClock.elapsedRealtime();
    JSONObject out = new JSONObject();
    try {
      InferenceSession session = VoiceAssets.sharedInference(appContext);
      InferenceSession.Client client = session.client();
      long ttsStart = SystemClock.elapsedRealtime();
      ParadeeVoice.Audio audio = client.synthesize(voiceText, 1.0f);
      long ttsLatencyMs = SystemClock.elapsedRealtime() - ttsStart;
      float[] pcm16k = resampleLinear(audio.samples, audio.sampleRate, ASR_SAMPLE_RATE);

      boolean vadSupported = session.vadSupported();
      float vadMaxProb = 0f;
      int vadSpeechWindows = 0;
      if (vadSupported) {
        int aligned = (pcm16k.length / InferenceSession.VAD_WINDOW) * InferenceSession.VAD_WINDOW;
        if (aligned > 0) {
          float[] vadInput = new float[aligned];
          System.arraycopy(pcm16k, 0, vadInput, 0, aligned);
          try (InferenceSession.Vad vad = session.openVad()) {
            float[] probs = vad.process(vadInput);
            if (probs != null) {
              for (float prob : probs) {
                if (prob > vadMaxProb) vadMaxProb = prob;
                if (prob >= 0.5f) vadSpeechWindows++;
              }
            }
          }
        }
      }

      long asrStart = SystemClock.elapsedRealtime();
      String transcript = client.transcribe(pcm16k);
      long asrLatencyMs = SystemClock.elapsedRealtime() - asrStart;
      String cleaned = transcript == null ? "" : transcript.trim();
      long totalMs = SystemClock.elapsedRealtime() - start;

      out.put("stage", "voice")
        .put("ok", !cleaned.isEmpty())
        .put("inputText", voiceText)
        .put("ttsLatencyMs", ttsLatencyMs)
        .put("sampleRate", audio.sampleRate)
        .put("samples", audio.samples.length)
        .put("durationMs", Math.round(audio.seconds() * 1000.0d))
        .put("vadSupported", vadSupported)
        .put("vadMaxProb", Math.round(vadMaxProb * 1000.0d) / 1000.0d)
        .put("vadSpeechWindows", vadSpeechWindows)
        .put("asrLatencyMs", asrLatencyMs)
        .put("transcript", cleaned)
        .put("latencyMs", totalMs);
    } catch (Exception failed) {
      putFailure(out, "voice", start, failed);
    }
    Log.i(TAG, out.toString());
    return out;
  }

  private static JSONObject runAgentCheck(Context appContext) {
    long start = SystemClock.elapsedRealtime();
    JSONObject out = new JSONObject();
    String currentStep = "boot";
    try {
      boolean hasCloudCreds = AlphaAgentService.hasCloudCredentials(appContext);
      AlphaAgentService.startLocalForSelfTest(appContext);
      boolean ready = AlphaLocalAgentRunner.shared(appContext).awaitReady(AGENT_READY_TIMEOUT_MS);
      out.put("stage", "agent")
        .put("step", currentStep)
        .put("zeroCloudCredentials", !hasCloudCreds)
        .put("runnerReady", ready)
        .put("bootLatencyMs", SystemClock.elapsedRealtime() - start)
        .put("status", AlphaAgentService.status(appContext));
      if (!ready) {
        out.put("ok", false)
          .put("failedStep", currentStep)
          .put("latencyMs", SystemClock.elapsedRealtime() - start)
          .put("error", "Local agent did not become ready within timeout");
        Log.i(TAG, out.toString());
        return out;
      }

      currentStep = "health";
      out.put("step", currentStep);
      AgentChannel.Response health = AgentService.channel()
        .request(CallerKind.RENDERER, "GET", "/api/health", null)
        .get(AGENT_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
      String healthText = health.body() == null ? "" : new String(health.body(), StandardCharsets.UTF_8);
      out.put("healthStatus", health.status()).put("healthBody", healthText);

      currentStep = "local-llm-status";
      out.put("step", currentStep);
      AgentChannel.Response localStatus = AgentService.channel()
        .request(CallerKind.RENDERER, "GET", "/api/alpha/local-llm/status", null)
        .get(AGENT_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
      String localStatusText = localStatus.body() == null ? "" : new String(localStatus.body(), StandardCharsets.UTF_8);
      out.put("localLlmStatusCode", localStatus.status()).put("localLlmStatus", localStatusText);

      currentStep = "create-conversation";
      out.put("step", currentStep);
      AgentChannel.Response created = AgentService.channel()
        .request(CallerKind.RENDERER, "POST", "/api/conversations", "{}".getBytes(StandardCharsets.UTF_8))
        .get(AGENT_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
      String createdText = created.body() == null ? "" : new String(created.body(), StandardCharsets.UTF_8);
      JSONObject createdJson = createdText.isBlank() ? new JSONObject() : new JSONObject(createdText);
      JSONObject convObj = createdJson.optJSONObject("conversation");
      String convId = convObj != null ? convObj.optString("id", "") : createdJson.optString("id", "");
      out.put("conversationId", convId);

      int streamStatus = 0;
      int streamChunks = 0;
      long streamLatencyMs = 0L;
      String replyPreview = "";
      if (!convId.isEmpty()) {
        currentStep = "stream-turn";
        out.put("step", currentStep);
        long streamStart = SystemClock.elapsedRealtime();
        JSONObject body = new JSONObject().put("text", "Reply with two words: alpha ready.");
        StreamCapture capture = runStreamTurn(convId, body.toString().getBytes(StandardCharsets.UTF_8), out, streamStart);
        streamLatencyMs = SystemClock.elapsedRealtime() - streamStart;
        streamStatus = capture.status;
        streamChunks = capture.chunks;
        replyPreview = capture.preview;
        out.put("streamStatus", streamStatus)
          .put("streamChunks", streamChunks)
          .put("streamLatencyMs", streamLatencyMs)
          .put("replyPreview", replyPreview);
      }

      boolean ok = health.status() == 200
        && localStatus.status() == 200
        && !convId.isEmpty()
        && streamStatus >= 200
        && streamStatus < 300
        && streamChunks > 0;
      out.put("step", "done")
        .put("ok", ok)
        .put("latencyMs", SystemClock.elapsedRealtime() - start);
    } catch (Exception failed) {
      try {
        out.put("failedStep", currentStep);
      } catch (JSONException ignored) {
      }
      putFailure(out, "agent", start, failed);
    }
    Log.i(TAG, out.toString());
    return out;
  }

  private record StreamCapture(int status, int chunks, String preview) {}

  private static StreamCapture runStreamTurn(
    String conversationId,
    byte[] body,
    JSONObject telemetry,
    long streamStart
  ) throws Exception {
    CompletableFuture<StreamCapture> done = new CompletableFuture<>();
    AtomicInteger statusHolder = new AtomicInteger(0);
    AtomicInteger chunkCount = new AtomicInteger(0);
    ByteArrayOutputStream collected = new ByteArrayOutputStream();
    Object bufferLock = new Object();
    String path = "/api/conversations/" + conversationId + "/messages/stream";
    AgentChannel.Call call = AgentService.channel().requestStream(
      CallerKind.RENDERER,
      "POST",
      path,
      body,
      Map.of(),
      new AgentChannel.Listener() {
        @Override public void head(String id, long index, int status, Map<String, String> headers) {
          statusHolder.set(status);
        }

        @Override public void chunk(String id, long index, byte[] data) {
          if (data != null && data.length > 0) {
            chunkCount.incrementAndGet();
            synchronized (bufferLock) {
              if (collected.size() < 4096) {
                collected.write(data, 0, Math.min(data.length, 4096 - collected.size()));
              }
            }
          }
        }

        @Override public void event(String id, long index, JSONObject event) {}

        @Override public void settled(String id, Outcome outcome, byte[] replyBody) {
          if (outcome.kind() == OutcomeKind.RESPONSE && statusHolder.get() == 0) {
            statusHolder.set((int) outcome.status());
          }
          done.complete(new StreamCapture(statusHolder.get(), chunkCount.get(), previewOf(collected, bufferLock)));
        }
      }
    );
    try {
      return done.get(AGENT_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
    } catch (Exception failed) {
      try {
        telemetry.put("streamStatus", statusHolder.get())
          .put("streamChunks", chunkCount.get())
          .put("streamLatencyMs", SystemClock.elapsedRealtime() - streamStart)
          .put("replyPreview", previewOf(collected, bufferLock));
      } catch (JSONException ignored) {
      }
      throw failed;
    } finally {
      call.close();
    }
  }

  private static String previewOf(ByteArrayOutputStream collected, Object lock) {
    String text;
    synchronized (lock) {
      text = collected.toString(StandardCharsets.UTF_8);
    }
    return text.length() > 512 ? text.substring(0, 512) : text;
  }

  private static float[] resampleLinear(float[] input, int srcRate, int dstRate) {
    if (input == null || input.length == 0 || srcRate <= 0 || dstRate <= 0 || srcRate == dstRate) {
      return input == null ? new float[0] : input;
    }
    int outLen = Math.max(1, (int) Math.round((double) input.length * dstRate / srcRate));
    float[] out = new float[outLen];
    double ratio = (double) (input.length - 1) / Math.max(1, outLen - 1);
    for (int i = 0; i < outLen; i++) {
      double pos = i * ratio;
      int left = (int) Math.floor(pos);
      int right = Math.min(input.length - 1, left + 1);
      float frac = (float) (pos - left);
      out[i] = input[left] * (1.0f - frac) + input[right] * frac;
    }
    return out;
  }

  private static double round2(double value) {
    return Math.round(value * 100.0d) / 100.0d;
  }

  private static JSONObject skipped(String stage) {
    JSONObject out = new JSONObject();
    try {
      out.put("stage", stage).put("skipped", true).put("ok", true);
    } catch (JSONException ignored) {
    }
    return out;
  }

  private static void putFailure(JSONObject out, String stage, long start, Exception failed) {
    try {
      out.put("stage", stage)
        .put("ok", false)
        .put("latencyMs", SystemClock.elapsedRealtime() - start)
        .put("error", failed.getClass().getSimpleName() + ": " + String.valueOf(failed.getMessage()));
    } catch (JSONException ignored) {
    }
  }

  private static void writeReportAtomically(Context appContext, JSONObject report) {
    try {
      File target = new File(appContext.getFilesDir(), "local-self-test-last.json");
      File temp = new File(appContext.getFilesDir(), "local-self-test-last.json.tmp");
      Files.write(temp.toPath(), report.toString(2).getBytes(StandardCharsets.UTF_8));
      try {
        Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } catch (IOException atomicFallback) {
        if (!temp.renameTo(target)) {
          Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
      }
    } catch (IOException | JSONException ignored) {
    }
  }
}

package ai.alphacompute.alphaphone;

import ai.eliza.voice.LocalMicrophoneLease;
import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.AudioEffect;
import android.media.audiofx.NoiseSuppressor;
import android.os.Build;
import android.os.Process;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Alpha-owned streaming voice engine for Android.
 * Opens {@link AudioRecord} immediately into a bounded 15-second ring buffer
 * before cloud WebSocket readiness, burst-flushes captured audio upon connect
 * (with streaming HTTP NDJSON fallback and local VAD endpointing), streams LLM
 * text and raw PCM16 TTS audio into a low-latency {@link AudioTrack} with zero
 * inter-sentence gap, and triggers output-energy-aware voice-onset barge-in
 * with pre-roll retention. Also supports mic-less {@code streamTextTurn} for
 * Local Voice + Cloud LLM streaming.
 */
final class AlphaVoiceBridge {
 private static final MediaType JSON_MEDIA = MediaType.get("application/json; charset=utf-8");
 private static final int INPUT_RATE = AlphaVoiceWire.INPUT_SAMPLE_RATE;
 private static final int BARGE_IN_PREROLL_TRIM_BYTES = (200 * AlphaVoiceRingBuffer.BYTES_PER_SECOND) / 1_000;
 static final int LISTENING_PREROLL_BYTES = BARGE_IN_PREROLL_TRIM_BYTES;
 static final int LISTENING_GATE_HANGOVER_FRAMES = 28;
 private static final float SOFT_DUCK_VOLUME = 0.15f;
 private static final int FRAME_BYTES = AlphaVoiceWire.PCM_FRAME_BYTES;
 private static final byte[] SILENCE_FRAME = new byte[FRAME_BYTES];
 private static final int FRAME_MS = AlphaVoiceWire.PCM_FRAME_MS;
 private static final int BURST_FLUSH_BYTES = AlphaVoiceWire.BURST_FLUSH_FRAME_BYTES;
 private static final long LEVEL_INTERVAL_NS = 50_000_000L;
 private static final float MIN_CAPTURE_PEAK = 0.005f;
 private static final long MAX_WS_QUEUE_BYTES = 512 * 1024;
 private static final int PLAYBACK_QUEUE_CAPACITY = 512;
 private static final int PLAYBACK_BUFFER_MS = 200;
 private static final int PLAYBACK_FALLBACK_BUFFER_MS = 100;
 private static final int PLAYBACK_START_MS = 12;
 private static final long DRAIN_GRACE_MS = 1_500L;
 private static final long DRAIN_POLL_MS = 8L;
 private static final long DRAIN_STALL_MIN_MS = 120L;
 private static final long DRAIN_STALL_MAX_MS = 300L;
 private static final long DRAIN_STALL_SLACK_MS = 60L;
 private static final double OUTPUT_ENVELOPE_DECAY_MS = 180.0d;
 private static final long PREWARM_COOLDOWN_MS = 30_000L;
 private static final long PREWARM_TIMEOUT_MS = 5_000L;
 private static final long WS_RECONNECT_COOLDOWN_MS = 3_000L;
 private static final long CREDENTIAL_REFRESH_MARGIN_MS = 15_000L;
 private static final long CREDENTIAL_CACHE_TTL_MS = 60_000L;
 private static final int MAX_ERROR_BODY_BYTES = 16_384;
 private static final int JOIN_MS = 800;

 static final class CredentialInfo {
  final String token;
  final long expiresAt;

  CredentialInfo(String token, long expiresAt) {
   this.token = token;
   this.expiresAt = expiresAt;
  }
 }

 interface Host {
  Context context();
  String cloudOrigin(String environment) throws Exception;
  CredentialInfo readCredentialInfo(String environment, String credentialId, long epoch) throws Exception;
  void reportCredentialRefused(String environment, String credentialId, String reason);
  long authorityEpoch();
  boolean sensitiveSurfaceActive();
  boolean foreground();
  void emit(String eventName, JSONObject data);
 }

 static final class StartConfig {
  final String sessionId;
  final String environment;
  final String credentialId;
  final String voiceId;
  final boolean muted;
  final boolean tts;
  final boolean outputMuted;

  StartConfig(
   String sessionId,
   String environment,
   String credentialId,
   String voiceId,
   boolean muted,
   boolean tts,
   boolean outputMuted
  ) {
   this.sessionId = sessionId;
   this.environment = environment;
   this.credentialId = credentialId;
   this.voiceId = voiceId;
   this.muted = muted;
   this.tts = tts;
   this.outputMuted = outputMuted;
  }
 }

 static final class StartResult {
  final String sessionId;
  final int sampleRate;
  final boolean echoCancelled;
  final boolean muted;

  StartResult(String sessionId, int sampleRate, boolean echoCancelled, boolean muted) {
   this.sessionId = sessionId;
   this.sampleRate = sampleRate;
   this.echoCancelled = echoCancelled;
   this.muted = muted;
  }
 }

 private static final class PlaybackChunk {
  final long generation;
  final String turnId;
  final byte[] pcm16;
  final int sampleRate;
  final boolean eof;
  final boolean hasTurnDone;
  final String transcript;
  final String text;
  final JSONObject timing;

  PlaybackChunk(
   long generation,
   String turnId,
   byte[] pcm16,
   int sampleRate,
   boolean eof,
   boolean hasTurnDone,
   String transcript,
   String text,
   JSONObject timing
  ) {
   this.generation = generation;
   this.turnId = turnId;
   this.pcm16 = pcm16;
   this.sampleRate = sampleRate;
   this.eof = eof;
   this.hasTurnDone = hasTurnDone;
   this.transcript = transcript;
   this.text = text;
   this.timing = timing;
  }
 }

 private static final class ActiveTextTurn {
  final String sessionId;
  final String turnId;
  final long epoch;
  final AtomicBoolean cancelled = new AtomicBoolean(false);
  final AtomicReference<Call> call = new AtomicReference<>();

  ActiveTextTurn(String sessionId, String turnId, long epoch) {
   this.sessionId = sessionId;
   this.turnId = turnId;
   this.epoch = epoch;
  }

  void cancel() {
   cancelled.set(true);
   Call active = call.getAndSet(null);
   if (active != null) active.cancel();
  }
 }

 private static final class HttpFailureDetail {
  final String code;
  final String message;
  final long retryAfterMs;

  HttpFailureDetail(String code, String message, long retryAfterMs) {
   this.code = code;
   this.message = message;
   this.retryAfterMs = retryAfterMs;
  }
 }

 private static final class CachedCredential {
  final String origin;
  final String token;
  final long expiresAt;
  final long epoch;
  final long cachedAtMs;

  CachedCredential(String origin, String token, long expiresAt, long epoch, long cachedAtMs) {
   this.origin = origin;
   this.token = token;
   this.expiresAt = expiresAt;
   this.epoch = epoch;
   this.cachedAtMs = cachedAtMs;
  }
 }

 private final Host host;
 private final OkHttpClient http;
 private final OkHttpClient h2Http;
 private final ExecutorService controlExecutor;
 private final ExecutorService httpExecutor;
 private final ExecutorService textHttpExecutor;
 private final ExecutorService retireExecutor;
 private final ConcurrentHashMap<String, Long> lastPrewarmByOrigin = new ConcurrentHashMap<>();
 private final ConcurrentHashMap<String, CachedCredential> credentialCache = new ConcurrentHashMap<>();
 private final AtomicReference<ActiveTextTurn> activeTextTurn = new AtomicReference<>();
 private final AtomicReference<CompletableFuture<Void>> pendingRetire = new AtomicReference<>(CompletableFuture.completedFuture(null));
 private final Object sessionLock = new Object();
 private volatile Session activeSession;
 private volatile boolean destroyed;

 AlphaVoiceBridge(Host host) {
  this.host = host;
  this.http = new OkHttpClient.Builder()
   .protocols(Collections.singletonList(Protocol.HTTP_1_1))
   .connectTimeout(8, TimeUnit.SECONDS)
   .readTimeout(0, TimeUnit.MILLISECONDS)
   .writeTimeout(10, TimeUnit.SECONDS)
   .pingInterval(20, TimeUnit.SECONDS)
   .followRedirects(false)
   .followSslRedirects(false)
   .retryOnConnectionFailure(false)
   .build();
  this.h2Http = this.http.newBuilder()
   .protocols(Arrays.asList(Protocol.HTTP_2, Protocol.HTTP_1_1))
   .build();
  this.controlExecutor = Executors.newSingleThreadExecutor(task -> {
   Thread thread = new Thread(task, "alpha-voice-ctrl");
   thread.setDaemon(true);
   return thread;
  });
  this.httpExecutor = Executors.newSingleThreadExecutor(task -> {
   Thread thread = new Thread(task, "alpha-voice-http");
   thread.setDaemon(true);
   return thread;
  });
  this.textHttpExecutor = Executors.newSingleThreadExecutor(task -> {
   Thread thread = new Thread(task, "alpha-voice-text");
   thread.setDaemon(true);
   return thread;
  });
  this.retireExecutor = Executors.newSingleThreadExecutor(task -> {
   Thread thread = new Thread(task, "alpha-voice-retire");
   thread.setDaemon(true);
   return thread;
  });
 }

 void prewarm(String environment) {
  prewarm(environment, null);
 }

 void prewarm(String environment, String credentialId) {
  if (destroyed || environment == null || environment.isBlank()) return;
  String env = environment.trim();
  String cred = credentialId == null ? "" : credentialId.trim();
  submit(controlExecutor, () -> runPrewarm(env, cred));
 }

 private void runPrewarm(String environment, String credentialId) {
  if (destroyed || !host.foreground() || host.sensitiveSurfaceActive()) return;
  try {
   String origin = host.cloudOrigin(environment);
   if (!AlphaVoiceWire.isAllowedOrigin(origin, BuildConfig.DEBUG)) return;
   if (!credentialId.isEmpty()) {
    try {
     resolveCredential(environment, credentialId, host.authorityEpoch());
    } catch (Exception ignored) {
    }
   }
   String normalized = AlphaVoiceWire.normalizeOrigin(origin);
   long now = System.currentTimeMillis();
   Long previous = lastPrewarmByOrigin.get(normalized);
   if (previous != null && now - previous < PREWARM_COOLDOWN_MS) return;
   lastPrewarmByOrigin.put(normalized, now);
   Call warm = h2Http.newCall(new Request.Builder().url(normalized + "/health").build());
   warm.timeout().timeout(PREWARM_TIMEOUT_MS, TimeUnit.MILLISECONDS);
   warm.enqueue(new Callback() {
    @Override public void onFailure(Call call, IOException e) {}

    @Override public void onResponse(Call call, Response response) {
     try (Response closed = response) {
      ResponseBody body = closed.body();
      if (body != null) {
       try (InputStream in = body.byteStream()) {
        byte[] buf = new byte[1024];
        int total = 0;
        int n;
        while (total < MAX_ERROR_BODY_BYTES && (n = in.read(buf)) != -1) {
         total += n;
        }
       } catch (IOException ignored) {
       }
      }
     }
    }
   });
  } catch (Exception ignored) {
  }
 }

 private CachedCredential resolveCredential(String environment, String credentialId, long epoch) throws Exception {
  String env = environment == null ? "" : environment.trim();
  String cred = credentialId == null ? "" : credentialId.trim();
  String cacheKey = env + "\0" + cred;
  long now = System.currentTimeMillis();
  CachedCredential cached = credentialCache.get(cacheKey);
  if (cached != null
   && cached.epoch == epoch
   && now - cached.cachedAtMs < CREDENTIAL_CACHE_TTL_MS
   && cached.expiresAt > now + CREDENTIAL_REFRESH_MARGIN_MS) {
   return cached;
  }
  credentialCache.remove(cacheKey, cached);
  String origin = host.cloudOrigin(env);
  if (!AlphaVoiceWire.isAllowedOrigin(origin, BuildConfig.DEBUG)) {
   throw new SecurityException("Disallowed voice origin");
  }
  CredentialInfo info = host.readCredentialInfo(env, cred, epoch);
  if (destroyed || host.authorityEpoch() != epoch) throw new SecurityException("Voice authority changed");
  now = System.currentTimeMillis();
  if (info == null || info.token == null || info.token.isBlank() || info.expiresAt <= now) {
   throw new SecurityException("Missing or expired cloud voice credential");
  }
  CachedCredential fresh = new CachedCredential(origin, info.token, info.expiresAt, epoch, now);
  if (info.expiresAt > now + CREDENTIAL_REFRESH_MARGIN_MS) {
   credentialCache.put(cacheKey, fresh);
  }
  return fresh;
 }

 private void invalidateCredential(String environment, String credentialId) {
  String env = environment == null ? "" : environment.trim();
  String cred = credentialId == null ? "" : credentialId.trim();
  credentialCache.remove(env + "\0" + cred);
 }

 private void awaitPendingRetirement() {
  CompletableFuture<Void> retire = pendingRetire.get();
  if (retire == null || retire.isDone()) return;
  try {
   retire.get(JOIN_MS, TimeUnit.MILLISECONDS);
  } catch (InterruptedException interrupted) {
   Thread.currentThread().interrupt();
  } catch (Exception ignored) {
  }
 }

 StartResult start(StartConfig config) throws Exception {
  return start(config, host.authorityEpoch(), () -> true);
 }

 private void requireAdmission(Context context, StartConfig config, long epoch, BooleanSupplier current) {
  if (destroyed || context == null || !current.getAsBoolean() || !host.foreground() || host.sensitiveSurfaceActive()) {
   throw new IllegalStateException("Voice is not in the foreground");
  }
  if (host.authorityEpoch() != epoch) throw new SecurityException("Voice authority changed");
  if (!config.muted && context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
   throw new SecurityException("Microphone permission required");
  }
  if (isCallActive(context.getSystemService(AudioManager.class))) throw new IllegalStateException("call-active");
 }

 StartResult start(StartConfig config, long epoch, BooleanSupplier current) throws Exception {
  Context context = host.context();
  requireAdmission(context, config, epoch, current);
  awaitPendingRetirement();
  requireAdmission(context, config, epoch, current);
  Session previous;
  Session created = new Session(config, epoch, context.getSystemService(AudioManager.class));
  synchronized (sessionLock) {
   if (destroyed || !current.getAsBoolean()) throw new IllegalStateException("Voice start cancelled");
   previous = activeSession;
   activeSession = created;
  }
  if (previous != null) previous.close(false);
  try {
   requireAdmission(context, config, epoch, current);
   if (activeSession != created) throw new IllegalStateException("Voice start cancelled");
   created.requestAudioFocus();
   requireAdmission(context, config, epoch, current);
   if (activeSession != created) throw new IllegalStateException("Voice start cancelled");
   created.openAudioCapture();
   if (activeSession != created || !current.getAsBoolean() || !created.valid()) {
    throw new IllegalStateException("Voice start cancelled");
   }
   created.startPlaybackWorker();
   submit(controlExecutor, created::connectWebSocket);
   return new StartResult(created.config.sessionId, INPUT_RATE, created.echoCancelled, created.muted);
  } catch (Exception | Error failure) {
   synchronized (sessionLock) {
    if (activeSession == created) activeSession = null;
   }
   created.close(false);
   throw failure;
  }
 }

 void updateContext(
  String sessionId,
  String turnId,
  JSONArray messages,
  String voiceId,
  Boolean tts,
  Integer maxTokens
 ) {
  Session own = requireSession(sessionId);
  if (own == null) return;
  own.updateContext(turnId, messages, voiceId, tts, maxTokens);
 }

 void commit(
  String sessionId,
  String turnId,
  JSONArray messages,
  String text,
  String voiceId,
  Boolean tts,
  Integer maxTokens
 ) {
  Session own = requireSession(sessionId);
  if (own == null) return;
  String effectiveTurn = (turnId == null || turnId.isBlank()) ? UUID.randomUUID().toString() : turnId.trim();
  own.beginTurnCommit(effectiveTurn, messages, text, voiceId, tts, maxTokens);
 }

 void cancel(String sessionId, String turnId, boolean discardAudio) {
  Session own = requireSession(sessionId);
  if (own == null) return;
  own.cancelTurn(turnId, discardAudio);
 }

 boolean setMuted(String sessionId, boolean muted) {
  return setMuted(sessionId, muted, false);
 }

 boolean setMuted(String sessionId, boolean muted, boolean discardAudio) {
  Session own = requireSession(sessionId);
  return own != null && own.setMuted(muted, discardAudio);
 }

 void setOutputMuted(String sessionId, boolean muted) {
  Session own = requireSession(sessionId);
  if (own == null) return;
  own.setOutputMuted(muted);
 }

 void streamTextTurn(
  String sessionId,
  String environment,
  String credentialId,
  String turnId,
  String text,
  JSONArray messages,
  String voiceId,
  Integer maxTokens
 ) {
  if (destroyed || !host.foreground() || host.sensitiveSurfaceActive()) {
   throw new IllegalStateException("Voice is not in the foreground");
  }
  String effectiveTurn = (turnId == null || turnId.isBlank()) ? UUID.randomUUID().toString() : turnId.trim();
  String effectiveSession = (sessionId == null || sessionId.isBlank()) ? ("text:" + effectiveTurn) : sessionId.trim();
  String effectiveEnv = (environment == null || environment.isBlank()) ? "production" : environment.trim();
  String effectiveCred = credentialId == null ? "" : credentialId.trim();
  long epoch = host.authorityEpoch();
  ActiveTextTurn turn = new ActiveTextTurn(effectiveSession, effectiveTurn, epoch);
  ActiveTextTurn prior = activeTextTurn.getAndSet(turn);
  if (prior != null) prior.cancel();
  submit(textHttpExecutor, () -> executeTextTurn(turn, effectiveEnv, effectiveCred, text, messages, voiceId, maxTokens));
 }

 void cancelTextTurn(String turnId) {
  ActiveTextTurn current = activeTextTurn.get();
  if (current == null) return;
  if (turnId != null && !turnId.isBlank() && !turnId.trim().equals(current.turnId)) return;
  if (activeTextTurn.compareAndSet(current, null)) {
   current.cancel();
   emitTextCancelled(current.sessionId, current.turnId);
  }
 }

 void stop(String sessionId) {
  Session own;
  synchronized (sessionLock) {
   if (activeSession == null) return;
   if (sessionId != null && !sessionId.isBlank() && !sessionId.equals(activeSession.config.sessionId)) return;
   own = activeSession;
   activeSession = null;
   closeAsync(own, true);
  }
 }

 void retireAllAsync(String reasonCode) {
  retireAsync(null, reasonCode);
 }

 private void retireAsync(Session expected, String reasonCode) {
  Session own;
  ActiveTextTurn textTurn;
  synchronized (sessionLock) {
   if (expected != null && expected != activeSession) return;
   own = activeSession;
   textTurn = activeTextTurn.get();
   activeSession = null;
   if ("authority-changed".equals(reasonCode)) credentialCache.clear();
   if (own != null) closeAsync(own, false);
  }
  if (textTurn != null && (expected == null || !isTextTurnValid(textTurn)) && activeTextTurn.compareAndSet(textTurn, null)) {
   textTurn.cancel();
   if (reasonCode != null && !reasonCode.isBlank()) {
    emitStandaloneError(textTurn.sessionId, reasonCode, "Text voice turn retired", 0, textTurn.turnId, 0L);
   }
  }
  if (own != null && reasonCode != null && !reasonCode.isBlank()) {
   own.emitError(reasonCode, "Voice session retired", 0, "call-active".equals(reasonCode) ? "" : own.activeTurnId, 0L);
  }
 }

 void destroy() {
  destroyed = true;
  credentialCache.clear();
  ActiveTextTurn textTurn = activeTextTurn.getAndSet(null);
  if (textTurn != null) textTurn.cancel();
  Session own;
  synchronized (sessionLock) {
   own = activeSession;
   activeSession = null;
  }
  if (own != null) {
   own.close(false);
  }
  controlExecutor.shutdownNow();
  httpExecutor.shutdownNow();
  textHttpExecutor.shutdownNow();
  retireExecutor.shutdown();
  http.connectionPool().evictAll();
  http.dispatcher().executorService().shutdown();
 }

 private boolean isTextTurnValid(ActiveTextTurn turn) {
  if (destroyed || turn.cancelled.get() || activeTextTurn.get() != turn
   || !host.foreground() || host.sensitiveSurfaceActive()) {
   return false;
  }
  try {
   return host.authorityEpoch() == turn.epoch;
  } catch (RuntimeException unavailable) {
   return false;
  }
 }

 private void executeTextTurn(
  ActiveTextTurn turn,
  String environment,
  String credentialId,
  String text,
  JSONArray messages,
  String voiceId,
  Integer maxTokens
 ) {
  try {
   if (!isTextTurnValid(turn)) return;
   CachedCredential cred = resolveCredential(environment, credentialId, turn.epoch);
   String bodyJson = AlphaVoiceWire.httpTurnBody(
    turn.turnId,
    null,
    INPUT_RATE,
    text,
    messages,
    voiceId,
    Boolean.FALSE,
    AlphaVoiceWire.DEFAULT_OUTPUT_SAMPLE_RATE,
    maxTokens
   );
   Request request = new Request.Builder()
    .url(AlphaVoiceWire.turnUrl(cred.origin))
    .header("Authorization", "Bearer " + cred.token)
    .header("Accept", "application/x-ndjson")
    .post(RequestBody.create(bodyJson, JSON_MEDIA))
    .build();
   Call call = h2Http.newCall(request);
   turn.call.set(call);
   if (!isTextTurnValid(turn)) {
    turn.call.compareAndSet(call, null);
    call.cancel();
    return;
   }
   try (Response response = call.execute()) {
    if (!isTextTurnValid(turn)) return;
    if (!response.isSuccessful()) {
     int status = response.code();
     HttpFailureDetail detail = readHttpFailureDetail(response, status);
     if (!isTextTurnValid(turn)) return;
     if (status == 401) {
      invalidateCredential(environment, credentialId);
      host.reportCredentialRefused(environment, credentialId, "unauthorized");
      emitStandaloneError(turn.sessionId, "unauthorized", "Cloud speech credential refused", 401, turn.turnId, 0L);
     } else {
      emitStandaloneError(turn.sessionId, detail.code, detail.message, status, turn.turnId, detail.retryAfterMs);
     }
     return;
    }
    ResponseBody body = response.body();
    if (body == null) {
     emitStandaloneError(turn.sessionId, "disconnect", "Text voice stream ended unexpectedly", 0, turn.turnId, 0L);
     return;
    }
    boolean sawTerminal = false;
    try (BufferedReader reader = new BufferedReader(new InputStreamReader(body.byteStream(), StandardCharsets.UTF_8))) {
     String line;
     while ((line = reader.readLine()) != null) {
      if (!isTextTurnValid(turn)) break;
      String trimmed = line.trim();
      if (trimmed.isEmpty()) continue;
      if (handleTextTurnNdjsonLine(turn, trimmed)) {
       sawTerminal = true;
       break;
      }
     }
    }
    if (!sawTerminal && isTextTurnValid(turn)) {
     emitStandaloneError(turn.sessionId, "disconnect", "Text voice stream ended unexpectedly", 0, turn.turnId, 0L);
    }
   } finally {
    turn.call.compareAndSet(call, null);
   }
  } catch (SecurityException refused) {
   if (isTextTurnValid(turn)) {
    emitStandaloneError(turn.sessionId, "signed-out", "Cloud voice credential unavailable", 401, turn.turnId, 0L);
   }
  } catch (Exception failure) {
   if (isTextTurnValid(turn)) {
    emitStandaloneError(turn.sessionId, "connect", "Text voice stream failed", 0, turn.turnId, 0L);
   }
  } finally {
   activeTextTurn.compareAndSet(turn, null);
  }
 }

 private boolean handleTextTurnNdjsonLine(ActiveTextTurn turn, String line) {
  try {
   JSONObject row = new JSONObject(line);
   String type = row.optString("t", "");
   String tagged = row.optString("turnId", "");
   if (!tagged.isEmpty() && !tagged.equals(turn.turnId)) return false;
   String resolvedTurn = turn.turnId;
   switch (type) {
    case "llm_delta" -> {
     String delta = row.optString("delta", "");
     if (!delta.isEmpty()) {
      host.emit("voiceEvent", new JSONObject()
       .put("sessionId", turn.sessionId)
       .put("type", "llmDelta")
       .put("turnId", resolvedTurn)
       .put("delta", delta));
     }
     return false;
    }
    case "done" -> {
     JSONObject event = new JSONObject()
      .put("sessionId", turn.sessionId)
      .put("type", "turnDone")
      .put("turnId", resolvedTurn)
      .put("transcript", row.optString("transcript", ""))
      .put("text", row.optString("text", ""));
     JSONObject timing = row.optJSONObject("timing");
     if (timing != null) event.put("timing", timing);
     host.emit("voiceEvent", event);
     return true;
    }
    case "error" -> {
     emitStandaloneError(
      turn.sessionId,
      row.optString("code", "protocol"),
      row.optString("message", "Voice turn error"),
      0,
      resolvedTurn,
      0L
     );
     return true;
    }
    default -> {
     return false;
    }
   }
  } catch (Exception ignored) {
   return false;
  }
 }

 private void emitTextCancelled(String sessionId, String turnId) {
  try {
   host.emit("voiceEvent", new JSONObject()
    .put("sessionId", sessionId)
    .put("type", "cancelled")
    .put("turnId", turnId == null ? "" : turnId));
  } catch (JSONException ignored) {
  }
 }

 private void emitStandaloneError(
  String sessionId,
  String code,
  String message,
  int status,
  String turnId,
  long retryAfterMs
 ) {
  try {
   if (status == 402 || "insufficient_credits".equals(code) || "allowance_exhausted".equals(code)
    || "out_of_funds".equals(code) || "credit_exhausted".equals(code)) {
    message = "Alpha Cloud couldn’t authorize this voice session.";
   }
   JSONObject event = new JSONObject()
    .put("sessionId", sessionId)
    .put("type", "error")
    .put("code", code == null ? "error" : code)
    .put("message", message == null ? "Voice error" : message);
   if (status > 0) event.put("status", status);
   if (turnId != null && !turnId.isEmpty()) event.put("turnId", turnId);
   if (retryAfterMs > 0L) event.put("retryAfterMs", retryAfterMs);
   host.emit("voiceEvent", event);
  } catch (JSONException ignored) {
  }
 }

 private static HttpFailureDetail readHttpFailureDetail(Response response, int status) {
  String fallbackCode = "voice-http-" + status;
  String fallbackMessage = "Voice turn failed";
  long retryAfterMs = parseRetryAfterMs(response.header("Retry-After"));
  String bodyText = "";
  try {
   ResponseBody body = response.body();
   if (body != null) {
    try (InputStream in = body.byteStream()) {
     byte[] buf = new byte[MAX_ERROR_BODY_BYTES];
     int total = 0;
     int n;
     while (total < buf.length && (n = in.read(buf, total, buf.length - total)) != -1) {
      total += n;
     }
     if (total > 0) {
      bodyText = new String(buf, 0, total, StandardCharsets.UTF_8).trim();
     }
    }
   }
  } catch (IOException ignored) {
  }
  if (!bodyText.isEmpty() && bodyText.startsWith("{")) {
   try {
    JSONObject parsed = new JSONObject(bodyText);
    String errCode = parsed.optString("error", parsed.optString("code", "")).trim();
    String errMessage = parsed.optString("message", "").trim();
    if (!errCode.isEmpty()) fallbackCode = errCode;
    if (!errMessage.isEmpty()) fallbackMessage = errMessage;
   } catch (JSONException ignored) {
   }
  }
  return new HttpFailureDetail(fallbackCode, fallbackMessage, retryAfterMs);
 }

 // spec/app/voice/route.md, "Story: Keep talking when the network fails"
 static long parseRetryAfterMs(String header) {
  return parseRetryAfterMs(header, System.currentTimeMillis());
 }

 static long parseRetryAfterMs(String header, long now) {
  if (header == null || header.isBlank() || header.length() > 128) return 0L;
  String value = header.trim();
  try {
   double seconds = Double.parseDouble(value);
   return Double.isFinite(seconds) && seconds > 0
       ? Math.min(3_600_000L, Math.round(seconds * 1_000.0d)) : 0L;
  } catch (NumberFormatException ignored) {
   try {
    long until = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli();
    return Math.min(3_600_000L, Math.max(0L, until - now));
   } catch (DateTimeParseException | ArithmeticException invalid) {
    return 0L;
   }
  }
 }

 static boolean shouldEmitLocalEndpoint(
  boolean wsFailed,
  boolean wsReady,
  boolean wsReceivedSttForUtterance,
  boolean endOfSpeechTriggered
 ) {
  if (!endOfSpeechTriggered) return false;
  return wsFailed || !wsReady || !wsReceivedSttForUtterance;
 }

 private static float computePcm16Rms(byte[] pcm, int offset, int length) {
  if (pcm == null || length < 2 || offset < 0 || offset + 2 > pcm.length) return 0f;
  int usable = Math.min(length, pcm.length - offset) & ~1;
  int samples = usable / 2;
  if (samples <= 0) return 0f;
  double sumSq = 0.0d;
  for (int i = 0; i < samples; i++) {
   int lo = pcm[offset + i * 2] & 0xff;
   int hi = pcm[offset + i * 2 + 1];
   short s = (short) ((hi << 8) | lo);
   float x = s / 32768.0f;
   sumSq += x * x;
  }
  return (float) Math.sqrt(sumSq / samples);
 }

 static float playbackVolumeScale(AudioManager manager) {
  if (manager == null) return 1.0f;
  try {
   if (manager.isStreamMute(AudioManager.STREAM_MUSIC)) return 0f;
   int maxVol = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
   if (maxVol <= 0) return 1.0f;
   int streamVol = manager.getStreamVolume(AudioManager.STREAM_MUSIC);
   if (streamVol <= 0) return 0f;
   return Math.min(1.0f, (float) streamVol / (float) maxVol);
  } catch (RuntimeException unavailable) {
   return 1.0f;
  }
 }

 private static byte[] concatBoundedPcm(byte[] first, byte[] second, int maxBytes) {
  int firstLen = first == null ? 0 : (first.length & ~1);
  int secondLen = second == null ? 0 : (second.length & ~1);
  int total = firstLen + secondLen;
  if (total <= 0) return new byte[0];
  int cap = maxBytes & ~1;
  if (total <= cap) {
   if (firstLen == 0) return Arrays.copyOf(second, secondLen);
   if (secondLen == 0) return Arrays.copyOf(first, firstLen);
   byte[] combined = new byte[total];
   System.arraycopy(first, 0, combined, 0, firstLen);
   System.arraycopy(second, 0, combined, firstLen, secondLen);
   return combined;
  }
  if (secondLen >= cap) {
   return Arrays.copyOfRange(second, secondLen - cap, secondLen);
  }
  int takeFirst = (cap - secondLen) & ~1;
  byte[] combined = new byte[takeFirst + secondLen];
  System.arraycopy(first, firstLen - takeFirst, combined, 0, takeFirst);
  System.arraycopy(second, 0, combined, takeFirst, secondLen);
  return combined;
 }

 private void closeAsync(Session own, boolean notifyEnded) {
  CompletableFuture<Void> completion = new CompletableFuture<>();
  pendingRetire.set(completion);
  Runnable closeTask = () -> {
   try {
    own.close(notifyEnded);
   } finally {
    completion.complete(null);
   }
  };
  try {
   retireExecutor.execute(closeTask);
  } catch (RejectedExecutionException stopped) {
   Thread fallback = new Thread(closeTask, "alpha-voice-retire-fallback");
   fallback.setDaemon(true);
   fallback.start();
  }
 }

 private Session requireSession(String sessionId) {
  Session own = activeSession;
  if (own == null || own.closed.get()) return null;
  if (sessionId != null && !sessionId.isBlank() && !sessionId.equals(own.config.sessionId)) return null;
  return own;
 }

 private static boolean isCallActive(AudioManager manager) {
  if (manager == null) return false;
  int mode = manager.getMode();
  return mode == AudioManager.MODE_IN_CALL
   || mode == AudioManager.MODE_IN_COMMUNICATION
   || mode == AudioManager.MODE_RINGTONE;
 }

 private static void submit(ExecutorService executor, Runnable task) {
  try {
   executor.execute(task);
  } catch (RejectedExecutionException ignored) {
  }
 }

 private final class Session {
  final StartConfig config;
  final long epoch;
  final AudioManager audioManager;
  final AlphaVoiceRingBuffer ringBuffer = new AlphaVoiceRingBuffer();
  final AlphaVoiceRingBuffer turnAudioBackup = new AlphaVoiceRingBuffer();
  final AlphaVoiceRingBuffer preRollBuffer = new AlphaVoiceRingBuffer(AlphaVoiceRingBuffer.BARGE_IN_PREROLL_BYTES);
  final AlphaVoiceVad vad = new AlphaVoiceVad();
  final AtomicBoolean closed = new AtomicBoolean(false);
  final AtomicBoolean wsReady = new AtomicBoolean(false);
  final AtomicBoolean wsFailed = new AtomicBoolean(false);
  final AtomicBoolean wsConnecting = new AtomicBoolean(false);
  final AtomicBoolean speaking = new AtomicBoolean(false);
  final AtomicLong playbackGeneration = new AtomicLong(0);
  final ArrayBlockingQueue<PlaybackChunk> playbackQueue = new ArrayBlockingQueue<>(PLAYBACK_QUEUE_CAPACITY);
  final AtomicReference<Call> activeHttpCall = new AtomicReference<>();
  final Object captureLock = new Object();
  final Object uplinkLock = new Object();
  final Object trackLock = new Object();
  final Object playbackStateLock = new Object();

  volatile boolean muted;
  volatile boolean outputMuted;
  volatile boolean echoCancelled;
  volatile boolean hardwareCaptureActive;
  volatile String activeTurnId = "";
  volatile String wsActiveTurnId = "";
  volatile String armedTurnId = "";
  volatile boolean contextArmed;
  volatile boolean wsReceivedSttForUtterance;
  volatile String pendingContextFrame;
  volatile boolean wsTextOnly;
  volatile long wsLastFailureMs;
  volatile int outputSampleRate = AlphaVoiceWire.DEFAULT_OUTPUT_SAMPLE_RATE;
  volatile WebSocket socket;

  private AudioRecord recorder;
  private LocalMicrophoneLease micLease;
  private AcousticEchoCanceler aec;
  private NoiseSuppressor noiseSuppressor;
  private AudioTrack audioTrack;
  private int audioTrackRate;
  private volatile boolean softDucked;
  private AudioFocusRequest focusRequest;
  private Thread captureThread;
  private Thread playbackThread;
  private volatile boolean firstAudioEmitted;
  private volatile long playbackStartedNs;
  private volatile float playbackOutputRms;
  private volatile long playbackOutputUpdatedNs;
  private boolean listeningGateOpen;
  private int listeningOnsetFrames;
  private int listeningGateHangoverFrames;
  private int closedGateBufferedBytes;

  private void resetListeningGateLocked() {
   listeningGateOpen = false;
   listeningOnsetFrames = 0;
   listeningGateHangoverFrames = 0;
   closedGateBufferedBytes = 0;
  }

  private void flushPendingSpeechOnsetLocked(boolean wsAudioCapable) {
   if (listeningGateOpen || listeningOnsetFrames <= 0) return;
   int preRollLimit = Math.min(LISTENING_PREROLL_BYTES, closedGateBufferedBytes);
   closedGateBufferedBytes = 0;
   listeningOnsetFrames = 0;
   if (preRollLimit <= 0) return;
   byte[] preRoll = preRollBuffer.snapshotTail(preRollLimit);
   if (preRoll.length > 0) {
    sendOrBufferUplinkLocked(preRoll, preRoll.length, wsAudioCapable);
   }
  }

  private void sendOrBufferUplinkLocked(byte[] pcm, int length, boolean wsAudioCapable) {
   if (wsAudioCapable) {
    flushRingBufferToWsLocked();
    if (sendBinaryFrame(pcm, length)) {
     turnAudioBackup.write(pcm, 0, length);
    } else {
     ringBuffer.write(pcm, 0, length);
    }
   } else {
    ringBuffer.write(pcm, 0, length);
   }
  }

  Session(StartConfig config, long epoch, AudioManager audioManager) {
   this.config = config;
   this.epoch = epoch;
   this.audioManager = audioManager;
   this.muted = config.muted;
   this.outputMuted = config.outputMuted;
  }

  boolean valid() {
   if (destroyed || closed.get() || activeSession != this || !host.foreground() || host.sensitiveSurfaceActive()) return false;
   try {
    return host.authorityEpoch() == epoch && activeSession == this && !closed.get();
   } catch (RuntimeException unavailable) {
    return false;
   }
  }

  void openAudioCapture() throws Exception {
   Context context = host.context();
   boolean hasMicPermission = context != null
    && context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
   boolean emulator = BuildConfig.DEBUG && AlphaVoiceEmulator.isEmulator();
   boolean debugActive = BuildConfig.DEBUG && AlphaDebugAudioFeed.shared().isActive();

   if (config.muted && !hasMicPermission) {
    hardwareCaptureActive = false;
    echoCancelled = AlphaVoiceEmulator.effectiveEchoCancelled(false, emulator, debugActive);
    startCaptureThread();
    return;
   }

   openRecorderHardware(emulator, debugActive);
   startCaptureThread();
  }

  private void openRecorderHardware(boolean emulator, boolean debugActive) throws Exception {
   boolean hardwareAecAvailable = AcousticEchoCanceler.isAvailable();
   boolean hardwareAecAttached = false;
   boolean openedHardware = false;
   LocalMicrophoneLease lease = null;

   try {
    lease = LocalMicrophoneLease.PROCESS.reserve(
     LocalMicrophoneLease.User.LIVE_CAPTURE,
     false,
     () -> retireAsync(this, "microphone-preempted")
    );
    synchronized (captureLock) {
     if (closed.get()) {
      lease.cancel();
      lease.release();
      return;
     }
     micLease = lease;
    }
    int minBuffer = AudioRecord.getMinBufferSize(INPUT_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
    if (minBuffer > 0) {
     int source = hardwareAecAvailable
      ? MediaRecorder.AudioSource.VOICE_COMMUNICATION
      : MediaRecorder.AudioSource.VOICE_RECOGNITION;
     AudioRecord candidate = new AudioRecord.Builder()
      .setAudioSource(source)
      .setAudioFormat(new AudioFormat.Builder()
       .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
       .setSampleRate(INPUT_RATE)
       .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
       .build())
      .setBufferSizeInBytes(Math.max(minBuffer, FRAME_BYTES * 8))
      .build();
     if (candidate.getState() == AudioRecord.STATE_INITIALIZED) {
      boolean abortedBeforeStart = false;
      synchronized (captureLock) {
       if (closed.get()) {
        abortedBeforeStart = true;
       } else {
        recorder = candidate;
        if (hardwareAecAvailable) {
         try {
          AcousticEchoCanceler created = AcousticEchoCanceler.create(candidate.getAudioSessionId());
          if (created != null && created.setEnabled(true) == AudioEffect.SUCCESS && created.getEnabled()) {
           aec = created;
           hardwareAecAttached = true;
          } else if (created != null) {
           created.release();
          }
         } catch (RuntimeException ignored) {
         }
        }
        try {
         if (NoiseSuppressor.isAvailable()) {
          NoiseSuppressor ns = NoiseSuppressor.create(candidate.getAudioSessionId());
          if (ns != null && ns.setEnabled(true) == AudioEffect.SUCCESS && ns.getEnabled()) {
           noiseSuppressor = ns;
          } else if (ns != null) {
           ns.release();
          }
         }
        } catch (RuntimeException ignored) {
        }
       }
      }
      if (abortedBeforeStart) {
       candidate.release();
       releaseCaptureHardware();
       return;
      }
      if (closed.get()) {
       releaseCaptureHardware();
       return;
      }
      candidate.startRecording();
      if (!closed.get() && candidate.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
       if (lease.opened()) {
        openedHardware = true;
       } else {
        releaseCaptureHardware();
       }
      } else {
       releaseCaptureHardware();
      }
     } else {
      candidate.release();
      releaseCaptureHardware();
     }
    } else {
     releaseCaptureHardware();
    }
   } catch (LocalMicrophoneLease.Refused busy) {
    releaseCaptureHardware();
    if (!emulator) {
     throw new IOException("Microphone is in use", busy);
    }
   } catch (RuntimeException | Error hardwareFailure) {
    releaseCaptureHardware();
    if (!emulator) {
     throw hardwareFailure;
    }
   }

   if (!openedHardware && !emulator) {
    throw new IOException("Microphone capture unavailable");
   }

   hardwareCaptureActive = openedHardware;
   echoCancelled = AlphaVoiceEmulator.effectiveEchoCancelled(hardwareAecAttached, emulator, debugActive);
  }

  private void startCaptureThread() {
   captureThread = new Thread(this::captureLoop, "alpha-voice-capture");
   captureThread.setDaemon(true);
   captureThread.start();
  }

  boolean setMuted(boolean nextMuted, boolean discardAudio) {
   synchronized (uplinkLock) {
    muted = nextMuted;
    if (nextMuted) {
     if (discardAudio) {
      resetListeningGateLocked();
      wsReceivedSttForUtterance = false;
      ringBuffer.clear();
      turnAudioBackup.clear();
      preRollBuffer.clear();
      vad.resetBargeIn();
      return false;
     }
     boolean wsAudioCapable = wsReady.get() && !wsFailed.get() && !wsTextOnly;
     flushPendingSpeechOnsetLocked(wsAudioCapable);
     resetListeningGateLocked();
     return valid() && activeTurnId.isEmpty()
      && (ringBuffer.hasPeakAbove(MIN_CAPTURE_PEAK) || turnAudioBackup.hasPeakAbove(MIN_CAPTURE_PEAK));
    }
   }
   if (!hardwareCaptureActive) {
    Context context = host.context();
    if (context != null && context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
     submit(controlExecutor, () -> {
      if (!closed.get() && !hardwareCaptureActive) {
       try {
        openRecorderHardware(
         BuildConfig.DEBUG && AlphaVoiceEmulator.isEmulator(),
         BuildConfig.DEBUG && AlphaDebugAudioFeed.shared().isActive()
        );
       } catch (Exception ignored) {
       }
      }
     });
    }
   }
   maybeReconnectWebSocket();
   return false;
  }

  private float rawPlaybackOutputRms() {
   if (outputMuted || !speaking.get()) return 0f;
   float lastRms = playbackOutputRms;
   if (lastRms <= 1e-4f) return 0f;
   long updatedNs = playbackOutputUpdatedNs;
   if (updatedNs <= 0L) return lastRms;
   double elapsedMs = Math.max(0.0d, (System.nanoTime() - updatedNs) / 1_000_000.0d);
   if (elapsedMs > 900.0d) return 0f;
   return (float) (lastRms * Math.exp(-elapsedMs / OUTPUT_ENVELOPE_DECAY_MS));
  }

  private float currentPlaybackOutputRms() {
   float rawRms = rawPlaybackOutputRms();
   if (rawRms <= 0f) return 0f;
   float volumeScale = playbackVolumeScale(audioManager);
   return volumeScale <= 0f ? 0f : rawRms * volumeScale;
  }

  private long playbackElapsedMs() {
   long started = playbackStartedNs;
   if (started <= 0L) return AlphaVoiceVad.AEC_WARMUP_MS;
   return Math.max(0L, (System.nanoTime() - started) / 1_000_000L);
  }

  private void captureLoop() {
   try {
    Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
   } catch (RuntimeException ignored) {
   }
   byte[] frame = new byte[FRAME_BYTES];
   long lastLevelNs = 0L;
   AlphaDebugAudioFeed debugFeed = BuildConfig.DEBUG ? AlphaDebugAudioFeed.shared() : null;
   try {
    while (!closed.get()) {
     int count;
     boolean fromDebug = false;
     AudioRecord activeRecorder;
     synchronized (captureLock) {
      activeRecorder = recorder;
     }
     if (debugFeed != null && debugFeed.pollFrame(frame, FRAME_BYTES)) {
      count = FRAME_BYTES;
      fromDebug = true;
      try {
       Thread.sleep(FRAME_MS);
      } catch (InterruptedException interrupted) {
       Thread.currentThread().interrupt();
       break;
      }
     } else if (hardwareCaptureActive && activeRecorder != null) {
      count = activeRecorder.read(frame, 0, FRAME_BYTES, AudioRecord.READ_BLOCKING);
      if (closed.get()) break;
      if (count <= 0 || (count & 1) != 0) {
       if (BuildConfig.DEBUG && AlphaVoiceEmulator.isEmulator()) {
        Arrays.fill(frame, (byte) 0);
        count = FRAME_BYTES;
        Thread.sleep(FRAME_MS);
       } else {
        emitError("capture", "Microphone read stopped", 0, activeTurnId, 0L);
        break;
       }
      }
     } else {
      Arrays.fill(frame, (byte) 0);
      count = FRAME_BYTES;
      try {
       Thread.sleep(FRAME_MS);
      } catch (InterruptedException interrupted) {
       Thread.currentThread().interrupt();
       break;
      }
     }

     if (closed.get()) break;
     if (!valid()) {
      retireAsync(this, "authority-changed");
      break;
     }

     boolean currentlyMuted = muted && !fromDebug;
     if (currentlyMuted) {
      Arrays.fill(frame, 0, count, (byte) 0);
     }

     boolean alphaSpeaking = speaking.get();
     boolean alphaThinking = !alphaSpeaking && !activeTurnId.isEmpty();
     boolean bargeArmed = alphaSpeaking || alphaThinking;
     float outRms = alphaSpeaking ? currentPlaybackOutputRms() : 0f;
     long outElapsed = alphaSpeaking ? playbackElapsedMs() : AlphaVoiceVad.AEC_WARMUP_MS;
     AlphaVoiceVad.Decision decision = vad.processPcm16(frame, 0, count, bargeArmed, outRms, outElapsed);

     if (!currentlyMuted) {
      preRollBuffer.write(frame, 0, count);
     }

     if (bargeArmed) {
      synchronized (uplinkLock) {
       resetListeningGateLocked();
      }
      boolean bargeAllowed = alphaThinking || echoCancelled || outputMuted;
      if (!currentlyMuted && bargeAllowed) {
       if (decision.bargeInTriggered) {
        applyTrackDuck(false);
        handleVoiceOnsetBargeIn(decision.peak);
       } else {
        if (alphaSpeaking && decision.softDuck) {
         applyTrackDuck(true);
        } else if (softDucked) {
         applyTrackDuck(false);
        }
        synchronized (uplinkLock) {
         if (wsReady.get() && !wsFailed.get() && !wsTextOnly) {
          sendBinaryFrame(frame, count);
         }
        }
       }
      } else if (softDucked) {
       applyTrackDuck(false);
      }
     } else {
      if (softDucked) {
       applyTrackDuck(false);
      }

      if (!currentlyMuted) {
       boolean frameProcessed = false;
       synchronized (uplinkLock) {
        if (!muted || fromDebug) {
         frameProcessed = true;
         boolean wsAudioCapable = wsReady.get() && !wsFailed.get() && !wsTextOnly;
         boolean openedNow = false;
         if (decision.speechFrame) {
          if (listeningGateOpen) {
           listeningGateHangoverFrames = LISTENING_GATE_HANGOVER_FRAMES;
          } else {
           closedGateBufferedBytes = Math.min(LISTENING_PREROLL_BYTES, closedGateBufferedBytes + count);
           listeningOnsetFrames++;
           if (listeningOnsetFrames >= AlphaVoiceVad.SPEECH_ONSET_FRAMES) {
            listeningGateOpen = true;
            listeningOnsetFrames = 0;
            listeningGateHangoverFrames = LISTENING_GATE_HANGOVER_FRAMES;
            openedNow = true;
           }
          }
         } else {
          listeningOnsetFrames = 0;
          if (listeningGateOpen) {
           listeningGateHangoverFrames--;
           if (listeningGateHangoverFrames <= 0) {
            listeningGateOpen = false;
            listeningGateHangoverFrames = 0;
            closedGateBufferedBytes = 0;
           }
          } else {
           closedGateBufferedBytes = Math.min(LISTENING_PREROLL_BYTES, closedGateBufferedBytes + count);
          }
         }

         if (openedNow) {
          int preRollLimit = Math.min(LISTENING_PREROLL_BYTES, closedGateBufferedBytes);
          closedGateBufferedBytes = 0;
          byte[] preRoll = preRollLimit > 0 ? preRollBuffer.snapshotTail(preRollLimit) : new byte[0];
          if (preRoll.length > 0) {
           sendOrBufferUplinkLocked(preRoll, preRoll.length, wsAudioCapable);
          } else {
           sendOrBufferUplinkLocked(frame, count, wsAudioCapable);
          }
         } else if (listeningGateOpen) {
          sendOrBufferUplinkLocked(frame, count, wsAudioCapable);
         } else if (wsAudioCapable) {
          flushRingBufferToWsLocked();
          sendBinaryFrame(SILENCE_FRAME, count);
         }
        }
       }
       if (frameProcessed
        && activeTurnId.isEmpty()
        && shouldEmitLocalEndpoint(wsFailed.get() || wsTextOnly, wsReady.get(), wsReceivedSttForUtterance, decision.endOfSpeechTriggered)) {
        emitEndpoint();
       }
      }
     }

     long nowNs = System.nanoTime();
     if (nowNs - lastLevelNs >= LEVEL_INTERVAL_NS) {
      lastLevelNs = nowNs;
      emitLevel(currentlyMuted ? 0f : decision.peak);
     }
    }
   } catch (InterruptedException interrupted) {
    Thread.currentThread().interrupt();
   } catch (RuntimeException failure) {
    if (!closed.get()) emitError("capture", "Voice capture failed", 0, activeTurnId, 0L);
   } finally {
    Arrays.fill(frame, (byte) 0);
    releaseCaptureHardware();
   }
  }

  private void handleVoiceOnsetBargeIn(float peak) {
   String interruptedTurn;
   synchronized (uplinkLock) {
    interruptedTurn = activeTurnId;
    interruptPlaybackImmediate();
    cancelActiveHttpCall();
    activeTurnId = "";
    wsActiveTurnId = "";
    armedTurnId = "";
    contextArmed = false;
    wsReceivedSttForUtterance = false;
    pendingContextFrame = null;
    if (wsReady.get()) {
     try {
      sendText(AlphaVoiceWire.cancelFrame(interruptedTurn));
     } catch (JSONException ignored) {
     }
    }
    byte[] preRoll = preRollBuffer.snapshotTail(BARGE_IN_PREROLL_TRIM_BYTES);
    ringBuffer.clear();
    turnAudioBackup.clear();
    if (preRoll.length > 0) {
     ringBuffer.write(preRoll, 0, preRoll.length);
     flushRingBufferToWsLocked();
    }
    listeningGateOpen = true;
    listeningOnsetFrames = 0;
    listeningGateHangoverFrames = LISTENING_GATE_HANGOVER_FRAMES;
    closedGateBufferedBytes = 0;
   }
   try {
    JSONObject event = new JSONObject()
     .put("sessionId", config.sessionId)
     .put("type", "bargeIn")
     .put("reason", "voiceOnset")
     .put("level", (double) peak);
    if (interruptedTurn != null && !interruptedTurn.isEmpty()) {
     event.put("turnId", interruptedTurn);
    }
    host.emit("voiceEvent", event);
   } catch (JSONException ignored) {
   }
  }

  void updateContext(
   String turnId,
   JSONArray messages,
   String voiceId,
   Boolean tts,
   Integer maxTokens
  ) {
   if (!valid()) return;
   String normalizedTurn = (turnId == null || turnId.isBlank()) ? "" : turnId.trim();
   try {
    String payload = AlphaVoiceWire.contextFrame(normalizedTurn, messages, voiceId, tts, maxTokens);
    synchronized (uplinkLock) {
     if (wsTextOnly) return;
     armedTurnId = normalizedTurn;
     contextArmed = true;
     if (wsReady.get() && !wsFailed.get() && sendText(payload)) {
      pendingContextFrame = null;
     } else {
      pendingContextFrame = payload;
     }
    }
   } catch (JSONException ignored) {
   }
  }

  private boolean acceptsWebSocketTurn(String incomingTurnId, boolean adopt) {
   if (incomingTurnId == null || incomingTurnId.isEmpty()) return false;
   synchronized (uplinkLock) {
    if (closed.get()) return false;
    if (!activeTurnId.isEmpty()) return incomingTurnId.equals(activeTurnId) && incomingTurnId.equals(wsActiveTurnId);
    if (!contextArmed) return false;
    if (armedTurnId.isEmpty() || !armedTurnId.equals(incomingTurnId)) return false;
    if (!adopt) return true;
    activeTurnId = incomingTurnId;
    wsActiveTurnId = incomingTurnId;
    preRollBuffer.clear();
    resetListeningGateLocked();
    armedTurnId = "";
    contextArmed = false;
    wsReceivedSttForUtterance = false;
    pendingContextFrame = null;
    synchronized (playbackStateLock) {
     firstAudioEmitted = false;
    }
    vad.onTurnCommitted();
    return true;
   }
  }

  private boolean retireTurn(String turnId) {
   synchronized (uplinkLock) {
    if (closed.get() || turnId.isEmpty() || !turnId.equals(activeTurnId)) return false;
    interruptPlaybackImmediate();
    turnAudioBackup.clear();
    activeTurnId = "";
    wsActiveTurnId = "";
    return true;
   }
  }

  private boolean retireWebSocketTurn(String turnId) {
   synchronized (uplinkLock) {
    if (turnId.isEmpty()) {
     retireTurn(wsActiveTurnId);
    } else if (turnId.equals(wsActiveTurnId)) {
     return retireTurn(turnId);
    } else if (!contextArmed || !turnId.equals(armedTurnId)) {
     return false;
    }
    armedTurnId = "";
    contextArmed = false;
    wsReceivedSttForUtterance = false;
    pendingContextFrame = null;
    return true;
   }
  }

  void connectWebSocket() {
   if (!valid() || wsReady.get() || !wsConnecting.compareAndSet(false, true)) return;
   try {
    CachedCredential credential = resolveCredential(config.environment, config.credentialId, epoch);
    if (!valid()) {
     wsConnecting.set(false);
     return;
    }
    String wsUrl = AlphaVoiceWire.streamUrl(credential.origin);
    Request request = new Request.Builder()
     .url(wsUrl)
     .header("Authorization", "Bearer " + credential.token)
     .build();
    WebSocket opened = http.newWebSocket(request, new VoiceRelayListener());
    WebSocket previous = null;
    synchronized (uplinkLock) {
     if (wsConnecting.get() && activeSession == this && !closed.get()) {
      previous = socket;
      socket = opened;
     }
    }
    if (previous != null && previous != opened) {
     previous.cancel();
    }
    if (closed.get() || activeSession != this) {
     wsConnecting.set(false);
     opened.cancel();
    }
   } catch (SecurityException refused) {
    wsConnecting.set(false);
    wsFailed.set(true);
    wsLastFailureMs = System.currentTimeMillis();
    if (valid()) emitError("signed-out", "Cloud voice credential unavailable", 401, activeTurnId, 0L);
   } catch (Exception unavailable) {
    wsConnecting.set(false);
    wsFailed.set(true);
    wsLastFailureMs = System.currentTimeMillis();
   }
  }

  private void maybeReconnectWebSocket() {
   if (closed.get() || wsTextOnly || wsReady.get() || wsConnecting.get() || !wsFailed.get()) return;
   long now = System.currentTimeMillis();
   if (now - wsLastFailureMs < WS_RECONNECT_COOLDOWN_MS) return;
   wsFailed.set(false);
   submit(controlExecutor, this::connectWebSocket);
  }

  private void flushRingBufferToWsLocked() {
   while (!closed.get() && wsReady.get() && !wsTextOnly) {
    byte[] chunk = ringBuffer.peekUpTo(BURST_FLUSH_BYTES);
    if (chunk.length == 0) break;
    if (!sendBinaryFrame(chunk, chunk.length)) {
     Arrays.fill(chunk, (byte) 0);
     break;
    }
    ringBuffer.consume(chunk.length);
    turnAudioBackup.write(chunk, 0, chunk.length);
    Arrays.fill(chunk, (byte) 0);
   }
  }

  private boolean sendBinaryFrame(byte[] pcm, int length) {
   WebSocket peer = socket;
   if (closed.get() || peer == null || peer.queueSize() > MAX_WS_QUEUE_BYTES) return false;
   return peer.send(ByteString.of(pcm, 0, length));
  }

  boolean sendText(String json) {
   WebSocket peer = socket;
   if (closed.get() || peer == null || peer.queueSize() > MAX_WS_QUEUE_BYTES) return false;
   return peer.send(json);
  }

  void beginTurnCommit(
   String turnId,
   JSONArray messages,
   String text,
   String voiceId,
   Boolean tts,
   Integer maxTokens
  ) {
   if (!valid()) return;
   String effectiveVoice = (voiceId != null && !voiceId.isBlank()) ? voiceId : config.voiceId;
   boolean effectiveTts = tts != null ? tts : config.tts;

   byte[] bufferedPcm;
   synchronized (uplinkLock) {
    if (closed.get() || turnId.equals(activeTurnId)) return;
    boolean hasText = text != null && !text.isBlank();
    boolean wsAudioCapable = wsReady.get() && !wsFailed.get() && !wsTextOnly;
    if (!hasText) {
     flushPendingSpeechOnsetLocked(wsAudioCapable);
    }
    interruptPlaybackImmediate();
    cancelActiveHttpCall();
    vad.onTurnCommitted();
    preRollBuffer.clear();
    resetListeningGateLocked();
    activeTurnId = turnId;
    wsActiveTurnId = "";
    armedTurnId = "";
    contextArmed = false;
    wsReceivedSttForUtterance = false;
    pendingContextFrame = null;
    if (wsReady.get() && !wsFailed.get() && (hasText || !wsTextOnly)) {
     flushRingBufferToWsLocked();
     try {
      String commitJson = AlphaVoiceWire.commitFrame(turnId, messages, text, effectiveVoice, effectiveTts, maxTokens);
      wsActiveTurnId = turnId;
      wsReceivedSttForUtterance = false;
      if (sendText(commitJson)) {
       if (wsTextOnly) ringBuffer.clear();
       return;
      }
      wsActiveTurnId = "";
     } catch (JSONException ignored) {
      wsActiveTurnId = "";
     }
    }
    byte[] priorSent = turnAudioBackup.drainAll();
    byte[] pending = ringBuffer.drainAll();
    bufferedPcm = concatBoundedPcm(priorSent, pending, AlphaVoiceWire.MAX_TURN_AUDIO_BYTES);
    Arrays.fill(priorSent, (byte) 0);
    Arrays.fill(pending, (byte) 0);
   }

   submit(httpExecutor, () -> runHttpTurnFallback(turnId, bufferedPcm, text, messages, effectiveVoice, effectiveTts, maxTokens));
   maybeReconnectWebSocket();
  }

  private void runHttpTurnFallback(
   String turnId,
   byte[] pcm16,
   String text,
   JSONArray messages,
   String voiceId,
   boolean tts,
   Integer maxTokens
  ) {
   try {
    if (!valid() || !turnId.equals(activeTurnId)) return;
    CachedCredential credential = resolveCredential(config.environment, config.credentialId, epoch);
    if (!valid() || !turnId.equals(activeTurnId)) return;
    String bodyJson = AlphaVoiceWire.httpTurnBody(
     turnId,
     pcm16,
     INPUT_RATE,
     text,
     messages,
     voiceId,
     tts,
     outputSampleRate,
     maxTokens
    );
    Request request = new Request.Builder()
     .url(AlphaVoiceWire.turnUrl(credential.origin))
     .header("Authorization", "Bearer " + credential.token)
     .header("Accept", "application/x-ndjson")
     .post(RequestBody.create(bodyJson, JSON_MEDIA))
     .build();
    Call call = h2Http.newCall(request);
    synchronized (uplinkLock) {
     if (closed.get() || !turnId.equals(activeTurnId)) return;
     activeHttpCall.set(call);
    }
    if (!valid() || !turnId.equals(activeTurnId)) {
     activeHttpCall.compareAndSet(call, null);
     call.cancel();
     return;
    }
    try (Response response = call.execute()) {
     if (!valid() || !turnId.equals(activeTurnId)) return;
     if (!response.isSuccessful()) {
      int status = response.code();
      HttpFailureDetail detail = readHttpFailureDetail(response, status);
      if (!valid() || !retireTurn(turnId)) return;
      if (status == 401) {
       invalidateCredential(config.environment, config.credentialId);
       host.reportCredentialRefused(config.environment, config.credentialId, "unauthorized");
       emitError("unauthorized", "Cloud speech credential refused", 401, turnId, 0L);
      } else {
       emitError(detail.code, detail.message, status, turnId, detail.retryAfterMs);
      }
      return;
     }
     ResponseBody body = response.body();
     if (body == null) {
      if (retireTurn(turnId)) {
       emitError("disconnect", "Voice stream ended unexpectedly", 0, turnId, 0L);
      }
      return;
     }
     boolean sawTerminal = false;
     try (BufferedReader reader = new BufferedReader(new InputStreamReader(body.byteStream(), StandardCharsets.UTF_8))) {
      String line;
      while ((line = reader.readLine()) != null) {
       if (!valid() || !turnId.equals(activeTurnId)) return;
       String trimmed = line.trim();
       if (trimmed.isEmpty()) continue;
       if (handleNdjsonLine(turnId, trimmed)) {
        sawTerminal = true;
        break;
       }
      }
     }
     if (!sawTerminal && retireTurn(turnId)) {
      emitError("disconnect", "Voice stream ended unexpectedly", 0, turnId, 0L);
     }
    } finally {
     activeHttpCall.compareAndSet(call, null);
    }
   } catch (SecurityException refused) {
    if (valid() && retireTurn(turnId)) {
     emitError("signed-out", "Cloud voice credential unavailable", 401, turnId, 0L);
    }
   } catch (Exception failure) {
    if (valid() && retireTurn(turnId)) {
     emitError("connect", "Voice stream failed", 0, turnId, 0L);
    }
   } finally {
    if (pcm16 != null) Arrays.fill(pcm16, (byte) 0);
   }
  }

  private boolean handleNdjsonLine(String turnId, String line) {
   try {
    JSONObject row = new JSONObject(line);
    String tagged = row.optString("turnId", "");
    if (!tagged.isEmpty() && !tagged.equals(turnId)) return false;
    String type = row.optString("t", "");
    switch (type) {
     case "transcript" -> {
      JSONObject event = new JSONObject()
       .put("sessionId", config.sessionId)
       .put("type", "sttFinal")
       .put("turnId", turnId)
       .put("text", row.optString("text", ""))
       .put("endOfTurn", true);
      host.emit("voiceEvent", event);
      return false;
     }
     case "llm_delta" -> {
      emitLlmDelta(turnId, row.optString("delta", ""));
      return false;
     }
     case "audio_chunk" -> {
      String b64 = row.optString("pcm16Base64", "");
      if (!b64.isEmpty()) {
       byte[] pcm = Base64.getDecoder().decode(b64);
       int rate = row.optInt("sampleRate", outputSampleRate);
       enqueueAudio(turnId, pcm, rate);
      }
      return false;
     }
     case "done" -> {
      finishTurnAfterPlayback(turnId, row.optString("transcript", ""), row.optString("text", ""), row.optJSONObject("timing"));
      return true;
     }
     case "error" -> {
      if (retireTurn(turnId)) {
       emitError(row.optString("code", "protocol"), row.optString("message", "Voice turn error"), 0, turnId, 0L);
      }
      return true;
     }
     default -> {
      return false;
     }
    }
   } catch (Exception ignored) {
    return false;
   }
  }

  void cancelTurn(String turnId, boolean discardAudio) {
   synchronized (uplinkLock) {
    boolean all = turnId == null || turnId.isBlank();
    String target = all ? activeTurnId : turnId.trim();
    if (!all && !target.equals(activeTurnId) && !(contextArmed && target.equals(armedTurnId))) return;
    if (all || target.equals(activeTurnId)) {
     interruptPlaybackImmediate();
     cancelActiveHttpCall();
     activeTurnId = "";
     wsActiveTurnId = "";
    }
    if (all || target.equals(armedTurnId)) {
     armedTurnId = "";
     contextArmed = false;
     pendingContextFrame = null;
    }
    if (all || discardAudio || target.equals(armedTurnId)) {
     wsReceivedSttForUtterance = false;
    }
    if (discardAudio) {
     ringBuffer.clear();
     turnAudioBackup.clear();
     preRollBuffer.clear();
     resetListeningGateLocked();
    } else {
     byte[] tail = preRollBuffer.snapshotTail(AlphaVoiceRingBuffer.BARGE_IN_PREROLL_BYTES);
     ringBuffer.clear();
     turnAudioBackup.clear();
     resetListeningGateLocked();
     if (tail.length > 0 && (!wsReady.get() || (!echoCancelled && !outputMuted))) {
      ringBuffer.write(tail, 0, tail.length);
     }
    }
    if (wsReady.get()) {
     try {
      sendText(AlphaVoiceWire.cancelFrame(target, discardAudio));
     } catch (JSONException ignored) {
     }
    }
   }
  }

  void startPlaybackWorker() {
   playbackThread = new Thread(this::playbackLoop, "alpha-voice-play");
   playbackThread.setDaemon(true);
   playbackThread.start();
  }

  private void enqueueAudio(String turnId, byte[] pcm16, int sampleRate) {
   if (closed.get() || pcm16 == null || pcm16.length < 2) return;
   boolean emitStart = false;
   synchronized (playbackStateLock) {
    if (closed.get()) return;
    if (activeTurnId.isEmpty() || !activeTurnId.equals(turnId)) return;
    long gen = playbackGeneration.get();
    if (!firstAudioEmitted) {
     firstAudioEmitted = true;
     playbackStartedNs = System.nanoTime();
     playbackOutputRms = 0f;
     playbackOutputUpdatedNs = playbackStartedNs;
     speaking.set(true);
     vad.onPlaybackStarted();
     emitStart = true;
    }
    PlaybackChunk chunk = new PlaybackChunk(gen, turnId, pcm16, sampleRate > 0 ? sampleRate : outputSampleRate, false, false, null, null, null);
    if (!playbackQueue.offer(chunk)) {
     playbackQueue.poll();
     playbackQueue.offer(chunk);
    }
   }
   if (emitStart) {
    emitAudioState("audioStart", turnId);
   }
  }

  private void finishTurnAfterPlayback(String turnId, String transcript, String text, JSONObject timing) {
   if (closed.get()) return;
   synchronized (uplinkLock) {
    if (activeTurnId.isEmpty() || !activeTurnId.equals(turnId)) return;
    wsActiveTurnId = "";
    turnAudioBackup.clear();
   }
   boolean emitImmediate = false;
   synchronized (playbackStateLock) {
    if (closed.get() || !activeTurnId.equals(turnId)) return;
    if (!firstAudioEmitted) {
     activeTurnId = "";
     emitImmediate = true;
    } else {
     long gen = playbackGeneration.get();
     PlaybackChunk eofChunk = new PlaybackChunk(gen, turnId, null, outputSampleRate, true, true, transcript, text, timing);
     if (!playbackQueue.offer(eofChunk)) {
      playbackQueue.poll();
      playbackQueue.offer(eofChunk);
     }
    }
   }
   if (emitImmediate) {
    emitTurnDone(turnId, transcript, text, timing);
    maybeReconnectWebSocket();
   }
  }

  private void playbackLoop() {
   try {
    Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
   } catch (RuntimeException ignored) {
   }
   warmAudioTrack(outputSampleRate);
   long activeGen = -1L;
   long genStartHead = 0L;
   long genFramesWritten = 0L;
   int activeRate = outputSampleRate;
   AudioTrack activeTrack = null;
   try {
    while (!closed.get()) {
     PlaybackChunk chunk = playbackQueue.poll(100, TimeUnit.MILLISECONDS);
     if (chunk == null) continue;
     if (chunk.generation != playbackGeneration.get()) {
      if (chunk.pcm16 != null) Arrays.fill(chunk.pcm16, (byte) 0);
      continue;
     }
     if (chunk.eof) {
      if (activeGen == chunk.generation && activeTrack != null && genFramesWritten > 0L) {
       long thresholdFrames = startThresholdFrames(activeTrack);
       if (thresholdFrames > genFramesWritten) {
        long padFrames = Math.min(thresholdFrames - genFramesWritten, activeRate);
        if (padFrames > 0L) {
         byte[] pad = new byte[(int) (padFrames * 2L)];
         int written = writeTrackFully(activeTrack, pad, chunk.generation);
         genFramesWritten += (written / 2L);
        }
       }
       waitForTrackDrain(activeTrack, genStartHead, genFramesWritten, activeRate, chunk.generation);
       pauseAudioTrack();
      }
      activeGen = -1L;
      genFramesWritten = 0L;
      boolean emitEnd = false;
      synchronized (playbackStateLock) {
       playbackOutputRms = 0f;
       playbackStartedNs = 0L;
       if (!closed.get() && chunk.generation == playbackGeneration.get() && activeTurnId.equals(chunk.turnId)) {
        speaking.set(false);
        firstAudioEmitted = false;
        activeTurnId = "";
        emitEnd = true;
       }
      }
      if (emitEnd) {
       emitAudioState("audioEnd", chunk.turnId);
       if (chunk.hasTurnDone) {
        emitTurnDone(chunk.turnId, chunk.transcript, chunk.text, chunk.timing);
        maybeReconnectWebSocket();
       }
      }
      continue;
     }
     AudioTrack track = ensureAudioTrack(chunk.sampleRate, chunk.generation);
     if (track == null) {
      if (chunk.pcm16 != null) Arrays.fill(chunk.pcm16, (byte) 0);
      continue;
     }
     if (activeGen != chunk.generation || activeTrack != track) {
      activeGen = chunk.generation;
      activeTrack = track;
      activeRate = chunk.sampleRate > 0 ? chunk.sampleRate : outputSampleRate;
      genStartHead = track.getPlaybackHeadPosition() & 0xFFFFFFFFL;
      genFramesWritten = 0L;
     }
     byte[] data = chunk.pcm16;
     try {
      float chunkRms = outputMuted ? 0f : computePcm16Rms(data, 0, data.length);
      float existingRms = rawPlaybackOutputRms();
      playbackOutputRms = Math.max(chunkRms, existingRms);
      playbackOutputUpdatedNs = System.nanoTime();
      int written = writeTrackFully(track, data, chunk.generation);
      genFramesWritten += (written / 2L);
     } finally {
      Arrays.fill(data, (byte) 0);
     }
    }
   } catch (InterruptedException interrupted) {
    Thread.currentThread().interrupt();
   } finally {
    releaseAudioTrack();
   }
  }

  private int writeTrackFully(AudioTrack track, byte[] data, long expectedGeneration) {
   int offset = 0;
   while (offset < data.length && !closed.get() && expectedGeneration == playbackGeneration.get()) {
    int written = track.write(data, offset, data.length - offset, AudioTrack.WRITE_BLOCKING);
    if (written <= 0) break;
    offset += written;
   }
   return offset;
  }

  private long startThresholdFrames(AudioTrack track) {
   try {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
     return Math.max(0L, track.getStartThresholdInFrames());
    }
    return Math.max(0L, track.getBufferSizeInFrames());
   } catch (RuntimeException unavailable) {
    return 0L;
   }
  }

  private void waitForTrackDrain(
   AudioTrack track,
   long startHead,
   long framesWritten,
   int rate,
   long expectedGeneration
  ) throws InterruptedException {
   long initialHead;
   try {
    if (track.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) return;
    initialHead = track.getPlaybackHeadPosition() & 0xFFFFFFFFL;
   } catch (RuntimeException ignored) {
    return;
   }
   long initialPlayed = (initialHead - startHead) & 0xFFFFFFFFL;
   long remainingFrames = Math.max(0L, framesWritten - initialPlayed);
   long remainingMs = (remainingFrames * 1_000L) / Math.max(8_000, rate);
   long startMs = System.currentTimeMillis();
   long deadline = startMs + remainingMs + DRAIN_GRACE_MS;
   long stallWindowMs = Math.max(DRAIN_STALL_MIN_MS, Math.min(DRAIN_STALL_MAX_MS, remainingMs + DRAIN_STALL_SLACK_MS));
   boolean headAdvanced = false;
   while (!closed.get() && expectedGeneration == playbackGeneration.get()) {
    long nowMs = System.currentTimeMillis();
    if (nowMs >= deadline) break;
    long head;
    try {
     if (track.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) break;
     head = track.getPlaybackHeadPosition() & 0xFFFFFFFFL;
    } catch (RuntimeException ignored) {
     break;
    }
    long played = (head - startHead) & 0xFFFFFFFFL;
    if (played >= framesWritten) break;
    if (played > initialPlayed) {
     headAdvanced = true;
    } else if (!headAdvanced && (nowMs - startMs) >= stallWindowMs) {
     break;
    }
    Thread.sleep(DRAIN_POLL_MS);
   }
  }

  private void warmAudioTrack(int rate) {
   if (closed.get() || !config.tts) return;
   int targetRate = (rate >= 8_000 && rate <= 48_000) ? rate : AlphaVoiceWire.DEFAULT_OUTPUT_SAMPLE_RATE;
   synchronized (trackLock) {
    if (closed.get() || (audioTrack != null && audioTrackRate == targetRate)) return;
    try {
     AudioTrack created = buildAudioTrack(targetRate);
     if (created != null) {
      replaceAudioTrackLocked(created, targetRate);
     }
    } catch (RuntimeException ignored) {
    }
   }
  }

  private AudioTrack buildAudioTrack(int targetRate) {
   int minBytes = AudioTrack.getMinBufferSize(targetRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
   if (minBytes <= 0) return null;
   int targetBufferMs = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? PLAYBACK_BUFFER_MS : PLAYBACK_FALLBACK_BUFFER_MS;
   int bufferBytes = Math.max(minBytes, targetRate * 2 * targetBufferMs / 1_000);
   AudioAttributes attributes = new AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_ASSISTANT)
    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
    .build();
   AudioTrack created = new AudioTrack.Builder()
    .setAudioAttributes(attributes)
    .setAudioFormat(new AudioFormat.Builder()
     .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
     .setSampleRate(targetRate)
     .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
     .build())
    .setTransferMode(AudioTrack.MODE_STREAM)
    .setBufferSizeInBytes(bufferBytes)
    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_NONE)
    .build();
   if (created.getState() != AudioTrack.STATE_INITIALIZED) {
    created.release();
    return null;
   }
   if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
    try {
     created.setStartThresholdInFrames(Math.max(1, targetRate * PLAYBACK_START_MS / 1_000));
    } catch (RuntimeException ignored) {
    }
   }
   created.setVolume(outputMuted ? 0f : 1f);
   return created;
  }

  private void replaceAudioTrackLocked(AudioTrack next, int targetRate) {
   if (audioTrack != null) {
    try {
     audioTrack.pause();
     audioTrack.flush();
     audioTrack.release();
    } catch (RuntimeException ignored) {
    }
   }
   audioTrack = next;
   audioTrackRate = targetRate;
  }

  private AudioTrack ensureAudioTrack(int rate, long expectedGeneration) {
   int targetRate = (rate >= 8_000 && rate <= 48_000) ? rate : AlphaVoiceWire.DEFAULT_OUTPUT_SAMPLE_RATE;
   synchronized (trackLock) {
    if (closed.get() || expectedGeneration != playbackGeneration.get()) return null;
    if (audioTrack != null && audioTrackRate == targetRate) {
     if (audioTrack.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) {
      try {
       audioTrack.play();
      } catch (IllegalStateException ignored) {
      }
     }
     return audioTrack;
    }
    AudioTrack created = buildAudioTrack(targetRate);
    if (created == null) return null;
    if (closed.get() || expectedGeneration != playbackGeneration.get()) {
     created.release();
     return null;
    }
    replaceAudioTrackLocked(created, targetRate);
    created.play();
    return created;
   }
  }

  private void pauseAudioTrack() {
   synchronized (trackLock) {
    if (audioTrack != null) {
     try {
      audioTrack.pause();
      audioTrack.flush();
     } catch (RuntimeException ignored) {
     }
    }
   }
  }

  private void applyTrackDuck(boolean duck) {
   if (softDucked == duck) return;
   softDucked = duck;
   synchronized (trackLock) {
    if (audioTrack != null) {
     try {
      audioTrack.setVolume(outputMuted ? 0f : (duck ? SOFT_DUCK_VOLUME : 1f));
     } catch (RuntimeException ignored) {
     }
    }
   }
  }

  void setOutputMuted(boolean mute) {
   outputMuted = mute;
   if (mute) playbackOutputRms = 0f;
   synchronized (trackLock) {
    if (audioTrack != null) {
     try {
      audioTrack.setVolume(mute ? 0f : (softDucked ? SOFT_DUCK_VOLUME : 1f));
     } catch (RuntimeException ignored) {
     }
    }
   }
  }

  void interruptPlaybackImmediate() {
   boolean wasSpeaking;
   String interruptedTurn;
   softDucked = false;
   synchronized (playbackStateLock) {
    playbackGeneration.incrementAndGet();
    wasSpeaking = speaking.getAndSet(false);
    firstAudioEmitted = false;
    playbackOutputRms = 0f;
    playbackStartedNs = 0L;
    playbackQueue.clear();
    interruptedTurn = activeTurnId;
   }
   pauseAudioTrack();
   if (wasSpeaking && interruptedTurn != null && !interruptedTurn.isEmpty()) {
    emitAudioState("audioEnd", interruptedTurn);
   }
  }

  private void cancelActiveHttpCall() {
   Call call = activeHttpCall.getAndSet(null);
   if (call != null) call.cancel();
  }

  void close(boolean notifyEnded) {
   if (!closed.compareAndSet(false, true)) return;
   wsReady.set(false);
   wsConnecting.set(false);
   interruptPlaybackImmediate();
   cancelActiveHttpCall();
   WebSocket peer = socket;
   socket = null;
   if (peer != null) {
    try {
     peer.close(1000, "stopped");
    } catch (RuntimeException ignored) {
     peer.cancel();
    }
   }
   stopCaptureRecorderOnly();
   Thread cap = captureThread;
   boolean captureStopped = true;
   if (cap != null && cap != Thread.currentThread()) {
    cap.interrupt();
    try {
     cap.join(JOIN_MS);
    } catch (InterruptedException interrupted) {
     Thread.currentThread().interrupt();
    }
    captureStopped = !cap.isAlive();
   }
   if (captureStopped) {
    releaseCaptureHardware();
   }
   Thread play = playbackThread;
   boolean playbackStopped = true;
   if (play != null && play != Thread.currentThread()) {
    play.interrupt();
    try {
     play.join(JOIN_MS);
    } catch (InterruptedException interrupted) {
     Thread.currentThread().interrupt();
    }
    playbackStopped = !play.isAlive();
   }
   if (playbackStopped) {
    releaseAudioTrack();
   }
   abandonAudioFocus();
   synchronized (uplinkLock) {
    resetListeningGateLocked();
    ringBuffer.clear();
    turnAudioBackup.clear();
   }
   preRollBuffer.clear();
   if (notifyEnded) {
    try {
     host.emit("voiceEvent", new JSONObject()
      .put("sessionId", config.sessionId)
      .put("type", "ended"));
    } catch (JSONException ignored) {
    }
   }
  }

  private void stopCaptureRecorderOnly() {
   synchronized (captureLock) {
    if (recorder != null) {
     try {
      recorder.stop();
     } catch (RuntimeException ignored) {
     }
    }
   }
  }

  private void releaseCaptureHardware() {
   AudioRecord rec;
   LocalMicrophoneLease lease;
   AcousticEchoCanceler echoEffect;
   NoiseSuppressor nsEffect;
   synchronized (captureLock) {
    rec = recorder;
    recorder = null;
    lease = micLease;
    micLease = null;
    hardwareCaptureActive = false;
    echoEffect = aec;
    aec = null;
    nsEffect = noiseSuppressor;
    noiseSuppressor = null;
   }
   if (lease != null) lease.cancel();
   boolean releasedCleanly = true;
   if (rec != null) {
    try {
     rec.stop();
    } catch (RuntimeException ignored) {
    }
    try {
     rec.release();
    } catch (RuntimeException failure) {
     releasedCleanly = false;
    }
   }
   if (echoEffect != null) {
    try {
     echoEffect.release();
    } catch (RuntimeException ignored) {
    }
   }
   if (nsEffect != null) {
    try {
     nsEffect.release();
    } catch (RuntimeException ignored) {
    }
   }
   if (lease != null) {
    if (releasedCleanly) lease.release();
    else lease.releaseUnconfirmed();
   }
  }

  private void releaseAudioTrack() {
   synchronized (trackLock) {
    if (audioTrack != null) {
     try {
      audioTrack.pause();
      audioTrack.flush();
      audioTrack.release();
     } catch (RuntimeException ignored) {
     }
     audioTrack = null;
     audioTrackRate = 0;
    }
   }
  }

  // spec/app/voice/index.md, "A phone call ends Talk quietly, and only the owner starts it again"
  private synchronized void requestAudioFocus() {
   if (activeSession != this || closed.get()) throw new IllegalStateException("Voice start cancelled");
   if (audioManager == null) throw new IllegalStateException("Audio focus unavailable");
   AudioAttributes attrs = new AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_ASSISTANT)
    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
    .build();
   AudioFocusRequest request = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
    .setAudioAttributes(attrs)
    .setOnAudioFocusChangeListener(change -> {
     if (activeSession != this || closed.get() || change >= 0) return;
     boolean call;
     try {
      call = isCallActive(audioManager);
     } catch (RuntimeException unavailable) {
      retireAsync(this, "audio-unavailable");
      return;
     }
     if (call) retireAsync(this, "call-active");
     else if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
      interruptPlaybackImmediate();
     }
    })
    .build();
   focusRequest = request;
   if (audioManager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
    throw new IllegalStateException(isCallActive(audioManager) ? "call-active" : "Audio focus unavailable");
   }
  }

  private synchronized void abandonAudioFocus() {
   if (audioManager == null || focusRequest == null) return;
   try {
    audioManager.abandonAudioFocusRequest(focusRequest);
   } catch (RuntimeException ignored) {
   }
   focusRequest = null;
  }

  private void emitLevel(float peak) {
   try {
    host.emit("voiceEvent", new JSONObject()
     .put("sessionId", config.sessionId)
     .put("type", "level")
     .put("peak", (double) peak));
   } catch (JSONException ignored) {
   }
  }

  private void emitEndpoint() {
   try {
    host.emit("voiceEvent", new JSONObject()
     .put("sessionId", config.sessionId)
     .put("type", "endpoint"));
   } catch (JSONException ignored) {
   }
  }

  private void emitLlmDelta(String turnId, String delta) {
   if (delta == null || delta.isEmpty()) return;
   try {
    host.emit("voiceEvent", new JSONObject()
     .put("sessionId", config.sessionId)
     .put("type", "llmDelta")
     .put("turnId", turnId)
     .put("delta", delta));
   } catch (JSONException ignored) {
   }
  }

  private void emitAudioState(String type, String turnId) {
   try {
    host.emit("voiceEvent", new JSONObject()
     .put("sessionId", config.sessionId)
     .put("type", type)
     .put("turnId", turnId == null ? "" : turnId));
   } catch (JSONException ignored) {
   }
  }

  private void emitTurnDone(String turnId, String transcript, String text, JSONObject timing) {
   try {
    JSONObject event = new JSONObject()
     .put("sessionId", config.sessionId)
     .put("type", "turnDone")
     .put("turnId", turnId)
     .put("transcript", transcript == null ? "" : transcript)
     .put("text", text == null ? "" : text);
    if (timing != null) event.put("timing", timing);
    host.emit("voiceEvent", event);
   } catch (JSONException ignored) {
   }
  }

  void emitError(String code, String message, int status, String turnId, long retryAfterMs) {
   emitStandaloneError(config.sessionId, code, message, status, turnId, retryAfterMs);
  }

  private final class VoiceRelayListener extends WebSocketListener {
   @Override public void onOpen(WebSocket ws, Response response) {
    boolean stale = false;
    boolean retired = false;
    synchronized (uplinkLock) {
     if (socket != null && socket != ws) {
      stale = true;
     } else if (!valid()) {
      wsConnecting.set(false);
      if (socket == ws) socket = null;
      retired = true;
     } else {
      wsConnecting.set(false);
      socket = ws;
     }
    }
    if (stale) {
     ws.close(1000, "stale");
     return;
    }
    if (retired) {
     ws.close(1000, "retired");
     retireAsync(Session.this, "authority-changed");
     return;
    }
    try {
     ws.send(AlphaVoiceWire.helloFrame(config.voiceId, outputSampleRate, INPUT_RATE, config.tts));
    } catch (JSONException failure) {
     wsFailed.set(true);
     wsLastFailureMs = System.currentTimeMillis();
    }
   }

   @Override public void onMessage(WebSocket ws, String text) {
    if (!valid() || socket != ws) return;
    try {
     JSONObject row = new JSONObject(text);
     String type = row.optString("t", "");
     switch (type) {
      case "ready" -> {
       int rate = row.optInt("sampleRate", AlphaVoiceWire.DEFAULT_OUTPUT_SAMPLE_RATE);
       if (rate >= 8_000 && rate <= 48_000) outputSampleRate = rate;
       synchronized (uplinkLock) {
        wsTextOnly = !Boolean.TRUE.equals(row.opt("pcm16Input"));
        wsReceivedSttForUtterance = false;
        wsReady.set(true);
        wsFailed.set(false);
        if (wsTextOnly) {
         armedTurnId = "";
         contextArmed = false;
         pendingContextFrame = null;
        } else if (pendingContextFrame != null && sendText(pendingContextFrame)) {
         pendingContextFrame = null;
        }
        flushRingBufferToWsLocked();
       }
       host.emit("voiceEvent", new JSONObject()
        .put("sessionId", config.sessionId)
        .put("type", "ready")
        .put("sampleRate", outputSampleRate));
      }
      case "stt_interim" -> {
       String partial = row.optString("text", "");
       if (!partial.isEmpty()) wsReceivedSttForUtterance = true;
       host.emit("voiceEvent", new JSONObject()
        .put("sessionId", config.sessionId)
        .put("type", "sttInterim")
        .put("text", partial));
      }
      case "stt_resume" -> {
       wsReceivedSttForUtterance = true;
       host.emit("voiceEvent", new JSONObject()
        .put("sessionId", config.sessionId)
        .put("type", "sttResume"));
      }
      case "stt_final" -> {
       wsReceivedSttForUtterance = false;
       String turnId = row.optString("turnId", "");
       boolean autoCommitted = row.optBoolean("autoCommitted", false);
       if (!turnId.isEmpty() && !acceptsWebSocketTurn(turnId, autoCommitted)) return;
       JSONObject event = new JSONObject()
        .put("sessionId", config.sessionId)
        .put("type", "sttFinal")
        .put("text", row.optString("text", ""))
        .put("endOfTurn", row.optBoolean("endOfTurn", true));
       if (!turnId.isEmpty()) event.put("turnId", turnId);
       if (autoCommitted) event.put("autoCommitted", true);
       host.emit("voiceEvent", event);
      }
      case "llm_delta" -> {
       String tid = row.optString("turnId", "");
       if (tid.isEmpty()) tid = wsActiveTurnId;
       if (!acceptsWebSocketTurn(tid, true)) return;
       emitLlmDelta(tid, row.optString("delta", ""));
      }
      case "turn_done" -> {
       wsReceivedSttForUtterance = false;
       String tid = row.optString("turnId", wsActiveTurnId);
       if (!acceptsWebSocketTurn(tid, true)) return;
       finishTurnAfterPlayback(tid, row.optString("transcript", ""), row.optString("text", ""), row.optJSONObject("timing"));
      }
      case "cancelled" -> {
       wsReceivedSttForUtterance = false;
       String cancelledTurn = row.optString("turnId", "");
       if (!retireWebSocketTurn(cancelledTurn)) return;
       host.emit("voiceEvent", new JSONObject()
        .put("sessionId", config.sessionId)
        .put("type", "cancelled")
        .put("turnId", cancelledTurn));
      }
      case "error" -> {
       String code = row.optString("code", "protocol");
       String message = row.optString("message", "Voice stream error");
       String errTurn = row.optString("turnId", wsActiveTurnId);
       if ("stt_connect_failed".equals(code) || "stt_failed".equals(code)) {
        WebSocket toClose = null;
        boolean degraded = false;
        synchronized (uplinkLock) {
         if (activeTurnId.isEmpty() && wsActiveTurnId.isEmpty()) {
          if (socket == ws) {
           toClose = socket;
           socket = null;
          }
          wsConnecting.set(false);
          wsReady.set(false);
          wsFailed.set(true);
          wsLastFailureMs = System.currentTimeMillis();
          wsReceivedSttForUtterance = false;
          armedTurnId = "";
          contextArmed = false;
          pendingContextFrame = null;
          degraded = true;
         }
        }
        if (degraded) {
         if (toClose != null) toClose.close(1000, code);
         return;
        }
       }
       if (!retireWebSocketTurn(errTurn)) return;
       int status = 0;
       if ("invalid_credentials".equals(code) || "unauthorized".equals(code) || "authentication_required".equals(code)) {
        status = 401;
        invalidateCredential(config.environment, config.credentialId);
        host.reportCredentialRefused(config.environment, config.credentialId, code);
       } else if ("insufficient_credits".equals(code)) {
        status = 402;
       } else if ("too_many_voice_connections".equals(code) || "too_many_concurrent_turns".equals(code)) {
        status = 429;
       }
       emitError(code, message, status, errTurn, 0L);
      }
      default -> {}
     }
    } catch (JSONException ignored) {
    }
   }

   @Override public void onMessage(WebSocket ws, ByteString bytes) {
    if (!valid() || socket != ws) return;
    try {
     AlphaVoiceWire.AudioFrame frame = AlphaVoiceWire.decodeAudioFrame(bytes.toByteArray());
     if (!acceptsWebSocketTurn(frame.turnId, true)) return;
     enqueueAudio(frame.turnId, frame.pcm16, outputSampleRate);
    } catch (IllegalArgumentException ignored) {
    }
   }

   @Override public void onClosed(WebSocket ws, int code, String reason) {
    String droppedTurn;
    synchronized (uplinkLock) {
     if (socket != null && socket != ws) return;
     if (socket == ws) socket = null;
     wsConnecting.set(false);
     wsReady.set(false);
     wsFailed.set(true);
     wsLastFailureMs = System.currentTimeMillis();
     droppedTurn = wsActiveTurnId;
     wsActiveTurnId = "";
     armedTurnId = "";
     contextArmed = false;
    }
    notifyMidTurnWsDisconnect(droppedTurn, code, null);
   }

   @Override public void onFailure(WebSocket ws, Throwable t, Response response) {
    String droppedTurn;
    synchronized (uplinkLock) {
     if (socket != null && socket != ws) return;
     if (socket == ws) socket = null;
     wsConnecting.set(false);
     wsReady.set(false);
     wsFailed.set(true);
     wsLastFailureMs = System.currentTimeMillis();
     droppedTurn = wsActiveTurnId;
     wsActiveTurnId = "";
     armedTurnId = "";
     contextArmed = false;
    }
    notifyMidTurnWsDisconnect(droppedTurn, 0, response);
   }

   private void notifyMidTurnWsDisconnect(String droppedTurn, int closeCode, Response response) {
    if (!valid()) return;
    int httpStatus = response != null ? response.code() : 0;
    if (httpStatus == 401 || closeCode == 4401) {
     invalidateCredential(config.environment, config.credentialId);
     retireTurn(droppedTurn);
     host.reportCredentialRefused(config.environment, config.credentialId, "unauthorized");
     emitError("unauthorized", "Cloud speech credential refused", 401, droppedTurn, 0L);
     return;
    }
    if (httpStatus == 402 || closeCode == 4402) {
     retireTurn(droppedTurn);
     emitError("insufficient_credits", null, 402, droppedTurn, 0L);
     return;
    }
    if (httpStatus == 429 || closeCode == 4429) {
     long retryAfterMs = response != null ? parseRetryAfterMs(response.header("Retry-After")) : 0L;
     retireTurn(droppedTurn);
     emitError("too_many_voice_connections", "Voice stream rate limited", 429, droppedTurn, retryAfterMs);
     return;
    }
    if (retireTurn(droppedTurn)) {
     emitError("disconnect", "Voice stream disconnected", 0, droppedTurn, 0L);
    }
   }
  }
 }
}

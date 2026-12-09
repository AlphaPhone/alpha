package ai.alphacompute.alphaphone;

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
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.Call;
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
 * Alpha-owned unified streaming voice engine for Android.
 * Opens {@link AudioRecord} immediately into a bounded 15-second ring buffer
 * before cloud WebSocket readiness, burst-flushes captured audio upon connect
 * (with streaming HTTP NDJSON fallback), streams LLM text and raw PCM16 TTS
 * audio into a low-latency {@link AudioTrack} with zero inter-sentence gap,
 * and triggers voice-onset barge-in with pre-roll retention.
 */
final class AlphaUnifiedVoiceBridge {
 private static final MediaType JSON_MEDIA = MediaType.get("application/json; charset=utf-8");
 private static final int INPUT_RATE = AlphaUnifiedVoiceWire.INPUT_SAMPLE_RATE;
 private static final int FRAME_BYTES = AlphaUnifiedVoiceWire.PCM_FRAME_BYTES;
 private static final int FRAME_MS = 32;
 private static final long LEVEL_INTERVAL_NS = 50_000_000L;
 private static final long MAX_WS_QUEUE_BYTES = 512 * 1024;
 private static final int PLAYBACK_QUEUE_CAPACITY = 512;
 private static final int PLAYBACK_BUFFER_MS = 200;
 private static final int PLAYBACK_START_MS = 40;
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

 private final Host host;
 private final OkHttpClient http;
 private final ExecutorService controlExecutor;
 private final ExecutorService httpExecutor;
 private final ExecutorService retireExecutor;
 private final Object sessionLock = new Object();
 private volatile Session activeSession;

 AlphaUnifiedVoiceBridge(Host host) {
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
  this.controlExecutor = Executors.newSingleThreadExecutor(task -> {
   Thread thread = new Thread(task, "alpha-unified-voice-ctrl");
   thread.setDaemon(true);
   return thread;
  });
  this.httpExecutor = Executors.newSingleThreadExecutor(task -> {
   Thread thread = new Thread(task, "alpha-unified-voice-http");
   thread.setDaemon(true);
   return thread;
  });
  this.retireExecutor = Executors.newSingleThreadExecutor(task -> {
   Thread thread = new Thread(task, "alpha-unified-voice-retire");
   thread.setDaemon(true);
   return thread;
  });
 }

 StartResult start(StartConfig config) throws Exception {
  Context context = host.context();
  if (context == null || !host.foreground() || host.sensitiveSurfaceActive()) {
   throw new IllegalStateException("Voice is not in the foreground");
  }
  if (!config.muted && context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
   throw new SecurityException("Microphone permission required");
  }
  AudioManager audioManager = context.getSystemService(AudioManager.class);
  if (isCallActive(audioManager)) {
   throw new IllegalStateException("call-active");
  }

  long epoch = host.authorityEpoch();
  Session previous;
  Session created = new Session(config, epoch, audioManager);
  synchronized (sessionLock) {
   previous = activeSession;
   activeSession = created;
  }
  if (previous != null) {
   previous.close(false);
  }

  try {
   created.openAudioCapture();
  } catch (Exception | Error failure) {
   synchronized (sessionLock) {
    if (activeSession == created) activeSession = null;
   }
   created.close(false);
   throw failure;
  }

  created.startPlaybackWorker();
  submit(controlExecutor, created::connectWebSocket);
  return new StartResult(created.config.sessionId, INPUT_RATE, created.echoCancelled, created.muted);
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
  try {
   String payload = AlphaUnifiedVoiceWire.contextFrame(turnId, messages, voiceId, tts, maxTokens);
   own.pendingContextFrame = payload;
   if (own.wsReady.get()) {
    own.sendText(payload);
   }
  } catch (JSONException ignored) {
  }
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

 void setMuted(String sessionId, boolean muted) {
  setMuted(sessionId, muted, false);
 }

 void setMuted(String sessionId, boolean muted, boolean discardAudio) {
  Session own = requireSession(sessionId);
  if (own == null) return;
  own.muted = muted;
  if (muted && discardAudio) {
   own.ringBuffer.clear();
  }
 }

 void setOutputMuted(String sessionId, boolean muted) {
  Session own = requireSession(sessionId);
  if (own == null) return;
  own.setOutputMuted(muted);
 }

 void stop(String sessionId) {
  Session own;
  synchronized (sessionLock) {
   if (activeSession == null) return;
   if (sessionId != null && !sessionId.isBlank() && !sessionId.equals(activeSession.config.sessionId)) return;
   own = activeSession;
   activeSession = null;
  }
  closeAsync(own, true);
 }

 void retireAllAsync(String reasonCode) {
  Session own;
  synchronized (sessionLock) {
   own = activeSession;
   activeSession = null;
  }
  if (own != null) {
   if (reasonCode != null && !reasonCode.isBlank()) {
    own.emitError(reasonCode, "Unified voice session retired", 0);
   }
   closeAsync(own, false);
  }
 }

 void destroy() {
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
  retireExecutor.shutdownNow();
  http.connectionPool().evictAll();
  http.dispatcher().executorService().shutdown();
 }

 private void closeAsync(Session own, boolean notifyEnded) {
  Runnable closeTask = () -> own.close(notifyEnded);
  try {
   retireExecutor.execute(closeTask);
  } catch (RejectedExecutionException stopped) {
   Thread fallback = new Thread(closeTask, "alpha-unified-voice-retire-fallback");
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
  final AlphaVoiceRingBuffer preRollBuffer = new AlphaVoiceRingBuffer(AlphaVoiceRingBuffer.BARGE_IN_PREROLL_BYTES);
  final AlphaVoiceVad vad = new AlphaVoiceVad();
  final AtomicBoolean closed = new AtomicBoolean(false);
  final AtomicBoolean wsReady = new AtomicBoolean(false);
  final AtomicBoolean wsFailed = new AtomicBoolean(false);
  final AtomicBoolean speaking = new AtomicBoolean(false);
  final AtomicLong playbackGeneration = new AtomicLong(0);
  final ArrayBlockingQueue<PlaybackChunk> playbackQueue = new ArrayBlockingQueue<>(PLAYBACK_QUEUE_CAPACITY);
  final AtomicReference<Call> activeHttpCall = new AtomicReference<>();
  final Object captureLock = new Object();
  final Object trackLock = new Object();

  volatile boolean muted;
  volatile boolean outputMuted;
  volatile boolean echoCancelled;
  volatile String activeTurnId = "";
  volatile String pendingContextFrame;
  volatile String resolvedOrigin;
  volatile String resolvedToken;
  volatile long resolvedExpiresAt;
  volatile int outputSampleRate = AlphaUnifiedVoiceWire.DEFAULT_OUTPUT_SAMPLE_RATE;
  volatile WebSocket socket;

  private AudioRecord recorder;
  private AcousticEchoCanceler aec;
  private NoiseSuppressor noiseSuppressor;
  private AudioTrack audioTrack;
  private int audioTrackRate;
  private AudioFocusRequest focusRequest;
  private Thread captureThread;
  private Thread playbackThread;
  private volatile boolean firstAudioEmitted;

  Session(StartConfig config, long epoch, AudioManager audioManager) {
   this.config = config;
   this.epoch = epoch;
   this.audioManager = audioManager;
   this.muted = config.muted;
   this.outputMuted = config.outputMuted;
  }

  boolean valid() {
   if (closed.get() || activeSession != this || !host.foreground() || host.sensitiveSurfaceActive()) return false;
   try {
    return host.authorityEpoch() == epoch;
   } catch (RuntimeException unavailable) {
    return false;
   }
  }

  void openAudioCapture() throws Exception {
   requestAudioFocus();
   boolean emulator = AlphaVoiceEmulator.isEmulator();
   boolean hardwareAecAvailable = AcousticEchoCanceler.isAvailable();
   boolean hardwareAecAttached = false;
   boolean openedHardware = false;

   try {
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
      synchronized (captureLock) {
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
      candidate.startRecording();
      if (candidate.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
       openedHardware = true;
      } else {
       releaseCaptureHardware();
      }
     } else {
      candidate.release();
     }
    }
   } catch (RuntimeException | Error hardwareFailure) {
    releaseCaptureHardware();
    if (!(BuildConfig.DEBUG && emulator)) {
     throw hardwareFailure;
    }
   }

   if (!openedHardware && !(BuildConfig.DEBUG && emulator)) {
    throw new IOException("Microphone capture unavailable");
   }

   echoCancelled = AlphaVoiceEmulator.effectiveEchoCancelled(
    hardwareAecAttached,
    emulator,
    BuildConfig.DEBUG && AlphaDebugAudioFeed.shared().isActive()
   );

   final boolean useHardware = openedHardware;
   captureThread = new Thread(() -> captureLoop(useHardware), "alpha-unified-voice-capture");
   captureThread.setDaemon(true);
   captureThread.start();
  }

  private void captureLoop(boolean useHardware) {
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
     } else if (useHardware && activeRecorder != null) {
      count = activeRecorder.read(frame, 0, FRAME_BYTES, AudioRecord.READ_BLOCKING);
      if (closed.get()) break;
      if (count <= 0 || (count & 1) != 0) {
       if (BuildConfig.DEBUG && AlphaVoiceEmulator.isEmulator()) {
        Arrays.fill(frame, (byte) 0);
        count = FRAME_BYTES;
        Thread.sleep(FRAME_MS);
       } else {
        emitError("capture", "Microphone read stopped", 0);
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
      retireAllAsync("authority-changed");
      break;
     }

     boolean currentlyMuted = muted && !fromDebug;
     if (currentlyMuted) {
      Arrays.fill(frame, 0, count, (byte) 0);
     }

     boolean alphaSpeaking = speaking.get();
     AlphaVoiceVad.Decision decision = vad.processPcm16(frame, 0, count, alphaSpeaking);

     long nowNs = System.nanoTime();
     if (nowNs - lastLevelNs >= LEVEL_INTERVAL_NS) {
      lastLevelNs = nowNs;
      emitLevel(currentlyMuted ? 0f : decision.peak);
     }

     if (!currentlyMuted) {
      preRollBuffer.write(frame, 0, count);
     }

     if (alphaSpeaking) {
      if (!currentlyMuted && decision.bargeInTriggered) {
       handleVoiceOnsetBargeIn(decision.peak);
      }
      continue;
     }

     if (!currentlyMuted) {
      if (wsReady.get()) {
       flushRingBufferToWs();
       if (!sendBinaryFrame(frame, count)) {
        ringBuffer.write(frame, 0, count);
       }
      } else {
       ringBuffer.write(frame, 0, count);
      }
     }
    }
   } catch (InterruptedException interrupted) {
    Thread.currentThread().interrupt();
   } catch (RuntimeException failure) {
    if (!closed.get()) emitError("capture", "Voice capture failed", 0);
   } finally {
    Arrays.fill(frame, (byte) 0);
    releaseCaptureHardware();
   }
  }

  private void handleVoiceOnsetBargeIn(float peak) {
   String interruptedTurn = activeTurnId;
   interruptPlaybackImmediate();
   cancelActiveHttpCall();
   activeTurnId = "";
   if (wsReady.get()) {
    try {
     sendText(AlphaUnifiedVoiceWire.cancelFrame(interruptedTurn));
    } catch (JSONException ignored) {
    }
   }
   byte[] preRoll = preRollBuffer.snapshotTail(AlphaVoiceRingBuffer.BARGE_IN_PREROLL_BYTES);
   ringBuffer.clear();
   if (preRoll.length > 0) {
    ringBuffer.write(preRoll, 0, preRoll.length);
    if (wsReady.get()) {
     flushRingBufferToWs();
    }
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
    host.emit("unifiedVoiceEvent", event);
   } catch (JSONException ignored) {
   }
  }

  void connectWebSocket() {
   if (!valid()) return;
   try {
    ensureCredentialsResolved();
    String wsUrl = AlphaUnifiedVoiceWire.streamUrl(resolvedOrigin);
    Request request = new Request.Builder()
     .url(wsUrl)
     .header("Authorization", "Bearer " + resolvedToken)
     .build();
    WebSocket opened = http.newWebSocket(request, new UnifiedRelayListener());
    socket = opened;
    if (closed.get()) opened.cancel();
   } catch (SecurityException refused) {
    wsFailed.set(true);
    emitError("signed-out", "Cloud voice credential unavailable", 401);
   } catch (Exception unavailable) {
    wsFailed.set(true);
   }
  }

  private void ensureCredentialsResolved() throws Exception {
   if (resolvedOrigin != null && resolvedToken != null && resolvedExpiresAt > System.currentTimeMillis()) return;
   resolvedToken = null;
   resolvedExpiresAt = 0L;
   String origin = host.cloudOrigin(config.environment);
   if (!AlphaUnifiedVoiceWire.isAllowedOrigin(origin, BuildConfig.DEBUG)) {
    throw new SecurityException("Disallowed voice origin");
   }
   CredentialInfo info = host.readCredentialInfo(config.environment, config.credentialId, epoch);
   if (info == null || info.token == null || info.token.isBlank() || info.expiresAt <= System.currentTimeMillis()) {
    throw new SecurityException("Missing or expired cloud voice credential");
   }
   resolvedOrigin = origin;
   resolvedToken = info.token;
   resolvedExpiresAt = info.expiresAt;
  }

  private void flushRingBufferToWs() {
   while (!closed.get() && wsReady.get()) {
    byte[] chunk = ringBuffer.drainUpTo(FRAME_BYTES);
    if (chunk.length == 0) break;
    if (!sendBinaryFrame(chunk, chunk.length)) {
     ringBuffer.write(chunk, 0, chunk.length);
     break;
    }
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
   interruptPlaybackImmediate();
   cancelActiveHttpCall();
   activeTurnId = turnId;
   firstAudioEmitted = false;
   vad.resetBargeIn();

   String effectiveVoice = (voiceId != null && !voiceId.isBlank()) ? voiceId : config.voiceId;
   boolean effectiveTts = tts != null ? tts : config.tts;

   if (wsReady.get() && !wsFailed.get()) {
    flushRingBufferToWs();
    try {
     String commitJson = AlphaUnifiedVoiceWire.commitFrame(turnId, messages, text, effectiveVoice, effectiveTts, maxTokens);
     if (sendText(commitJson)) {
      return;
     }
    } catch (JSONException ignored) {
    }
   }

   byte[] bufferedPcm = ringBuffer.drainAll();
   submit(httpExecutor, () -> runHttpTurnFallback(turnId, bufferedPcm, text, messages, effectiveVoice, effectiveTts, maxTokens));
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
    ensureCredentialsResolved();
    String bodyJson = AlphaUnifiedVoiceWire.httpTurnBody(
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
     .url(AlphaUnifiedVoiceWire.turnUrl(resolvedOrigin))
     .header("Authorization", "Bearer " + resolvedToken)
     .header("Accept", "application/x-ndjson")
     .post(RequestBody.create(bodyJson, JSON_MEDIA))
     .build();
    Call call = http.newCall(request);
    activeHttpCall.set(call);
    try (Response response = call.execute()) {
     if (closed.get() || !turnId.equals(activeTurnId)) return;
     if (!response.isSuccessful()) {
      int status = response.code();
      if (status == 401) {
       resolvedToken = null;
       resolvedExpiresAt = 0L;
       host.reportCredentialRefused(config.environment, config.credentialId, "unauthorized");
       emitError("unauthorized", "Cloud speech credential refused", 401);
      } else {
       emitError("voice-http-" + status, "Unified voice turn failed", status);
      }
      return;
     }
     ResponseBody body = response.body();
     if (body == null) return;
     try (BufferedReader reader = new BufferedReader(new InputStreamReader(body.byteStream(), StandardCharsets.UTF_8))) {
      String line;
      while ((line = reader.readLine()) != null) {
       if (closed.get() || !turnId.equals(activeTurnId)) break;
       String trimmed = line.trim();
       if (trimmed.isEmpty()) continue;
       handleNdjsonLine(turnId, trimmed);
      }
     }
    } finally {
     activeHttpCall.compareAndSet(call, null);
    }
   } catch (SecurityException refused) {
    if (!closed.get() && turnId.equals(activeTurnId)) {
     emitError("signed-out", "Cloud voice credential unavailable", 401);
    }
   } catch (Exception failure) {
    if (!closed.get() && turnId.equals(activeTurnId)) {
     emitError("connect", "Unified voice stream failed", 0);
    }
   } finally {
    if (pcm16 != null) Arrays.fill(pcm16, (byte) 0);
   }
  }

  private void handleNdjsonLine(String turnId, String line) {
   try {
    JSONObject row = new JSONObject(line);
    String type = row.optString("t", "");
    switch (type) {
     case "transcript" -> {
      JSONObject event = new JSONObject()
       .put("sessionId", config.sessionId)
       .put("type", "sttFinal")
       .put("turnId", row.optString("turnId", turnId))
       .put("text", row.optString("text", ""))
       .put("endOfTurn", true);
      host.emit("unifiedVoiceEvent", event);
     }
     case "llm_delta" -> emitLlmDelta(row.optString("turnId", turnId), row.optString("delta", ""));
     case "audio_chunk" -> {
      String b64 = row.optString("pcm16Base64", "");
      if (!b64.isEmpty()) {
       byte[] pcm = Base64.getDecoder().decode(b64);
       int rate = row.optInt("sampleRate", outputSampleRate);
       enqueueAudio(row.optString("turnId", turnId), pcm, rate);
      }
     }
     case "done" -> {
      String resolvedTurn = row.optString("turnId", turnId);
      finishTurnAfterPlayback(resolvedTurn, row.optString("transcript", ""), row.optString("text", ""), row.optJSONObject("timing"));
     }
     case "error" -> emitError(row.optString("code", "protocol"), row.optString("message", "Voice turn error"), 0);
     default -> {}
    }
   } catch (Exception ignored) {
   }
  }

  void cancelTurn(String turnId, boolean discardAudio) {
   String target = (turnId != null && !turnId.isBlank()) ? turnId.trim() : activeTurnId;
   interruptPlaybackImmediate();
   cancelActiveHttpCall();
   if (target == null || target.isEmpty() || target.equals(activeTurnId)) {
    activeTurnId = "";
   }
   if (discardAudio) {
    ringBuffer.clear();
    preRollBuffer.clear();
   } else {
    byte[] tail = preRollBuffer.snapshotTail(AlphaVoiceRingBuffer.BARGE_IN_PREROLL_BYTES);
    ringBuffer.clear();
    if (tail.length > 0) ringBuffer.write(tail, 0, tail.length);
   }
   if (wsReady.get()) {
    try {
     sendText(AlphaUnifiedVoiceWire.cancelFrame(target));
    } catch (JSONException ignored) {
    }
   }
  }

  void startPlaybackWorker() {
   playbackThread = new Thread(this::playbackLoop, "alpha-unified-voice-play");
   playbackThread.setDaemon(true);
   playbackThread.start();
  }

  private void enqueueAudio(String turnId, byte[] pcm16, int sampleRate) {
   if (closed.get() || pcm16 == null || pcm16.length < 2) return;
   if (!activeTurnId.isEmpty() && !activeTurnId.equals(turnId)) return;
   long gen = playbackGeneration.get();
   if (!firstAudioEmitted) {
    firstAudioEmitted = true;
    speaking.set(true);
    vad.onPlaybackStarted();
    emitAudioState("audioStart", turnId);
   }
   PlaybackChunk chunk = new PlaybackChunk(gen, turnId, pcm16, sampleRate > 0 ? sampleRate : outputSampleRate, false, false, null, null, null);
   if (!playbackQueue.offer(chunk)) {
    playbackQueue.poll();
    playbackQueue.offer(chunk);
   }
  }

  private void finishTurnAfterPlayback(String turnId, String transcript, String text, JSONObject timing) {
   if (closed.get()) return;
   if (!firstAudioEmitted) {
    emitTurnDone(turnId, transcript, text, timing);
    return;
   }
   long gen = playbackGeneration.get();
   PlaybackChunk eofChunk = new PlaybackChunk(gen, turnId, null, outputSampleRate, true, true, transcript, text, timing);
   while (!closed.get() && gen == playbackGeneration.get()) {
    if (playbackQueue.offer(eofChunk)) return;
    playbackQueue.poll();
   }
  }

  private void playbackLoop() {
   try {
    Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
   } catch (RuntimeException ignored) {
   }
   long activeGen = -1L;
   long genStartHead = 0L;
   long genFramesWritten = 0L;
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
       waitForTrackDrain(activeTrack, genStartHead, genFramesWritten, chunk.generation);
      }
      activeGen = -1L;
      genFramesWritten = 0L;
      if (!closed.get() && chunk.generation == playbackGeneration.get()) {
       speaking.set(false);
       emitAudioState("audioEnd", chunk.turnId);
       if (chunk.hasTurnDone) {
        emitTurnDone(chunk.turnId, chunk.transcript, chunk.text, chunk.timing);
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
      genStartHead = track.getPlaybackHeadPosition() & 0xFFFFFFFFL;
      genFramesWritten = 0L;
     }
     byte[] data = chunk.pcm16;
     try {
      int offset = 0;
      while (offset < data.length && !closed.get() && chunk.generation == playbackGeneration.get()) {
       int written = track.write(data, offset, data.length - offset, AudioTrack.WRITE_BLOCKING);
       if (written <= 0) break;
       offset += written;
       genFramesWritten += (written / 2L);
      }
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

  private void waitForTrackDrain(AudioTrack track, long startHead, long framesWritten, long expectedGeneration)
   throws InterruptedException {
   long deadline = System.currentTimeMillis() + PLAYBACK_BUFFER_MS + 250L;
   while (!closed.get() && expectedGeneration == playbackGeneration.get() && System.currentTimeMillis() < deadline) {
    long head;
    try {
     head = track.getPlaybackHeadPosition() & 0xFFFFFFFFL;
    } catch (RuntimeException ignored) {
     break;
    }
    long played = (head - startHead) & 0xFFFFFFFFL;
    if (played >= framesWritten) break;
    Thread.sleep(10L);
   }
  }

  private AudioTrack ensureAudioTrack(int rate, long expectedGeneration) {
   int targetRate = (rate >= 8_000 && rate <= 48_000) ? rate : AlphaUnifiedVoiceWire.DEFAULT_OUTPUT_SAMPLE_RATE;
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
    int minBytes = AudioTrack.getMinBufferSize(targetRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
    if (minBytes <= 0) return null;
    int bufferBytes = Math.max(minBytes, targetRate * 2 * PLAYBACK_BUFFER_MS / 1_000);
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
     .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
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
    if (closed.get() || expectedGeneration != playbackGeneration.get()) {
     created.release();
     return null;
    }
    created.play();
    audioTrack = created;
    audioTrackRate = targetRate;
    return created;
   }
  }

  void setOutputMuted(boolean mute) {
   outputMuted = mute;
   synchronized (trackLock) {
    if (audioTrack != null) {
     try {
      audioTrack.setVolume(mute ? 0f : 1f);
     } catch (RuntimeException ignored) {
     }
    }
   }
  }

  void interruptPlaybackImmediate() {
   playbackGeneration.incrementAndGet();
   boolean wasSpeaking = speaking.getAndSet(false);
   firstAudioEmitted = false;
   playbackQueue.clear();
   synchronized (trackLock) {
    if (audioTrack != null) {
     try {
      audioTrack.pause();
      audioTrack.flush();
     } catch (RuntimeException ignored) {
     }
    }
   }
   if (wasSpeaking && activeTurnId != null && !activeTurnId.isEmpty()) {
    emitAudioState("audioEnd", activeTurnId);
   }
  }

  private void cancelActiveHttpCall() {
   Call call = activeHttpCall.getAndSet(null);
   if (call != null) call.cancel();
  }

  void close(boolean notifyEnded) {
   if (!closed.compareAndSet(false, true)) return;
   wsReady.set(false);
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
   if (play != null && play != Thread.currentThread()) {
    play.interrupt();
    try {
     play.join(JOIN_MS);
    } catch (InterruptedException interrupted) {
     Thread.currentThread().interrupt();
    }
   }
   releaseAudioTrack();
   abandonAudioFocus();
   ringBuffer.clear();
   preRollBuffer.clear();
   resolvedToken = null;
   resolvedExpiresAt = 0L;
   if (notifyEnded) {
    try {
     host.emit("unifiedVoiceEvent", new JSONObject()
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
   AcousticEchoCanceler echoEffect;
   NoiseSuppressor nsEffect;
   synchronized (captureLock) {
    rec = recorder;
    recorder = null;
    echoEffect = aec;
    aec = null;
    nsEffect = noiseSuppressor;
    noiseSuppressor = null;
   }
   if (rec != null) {
    try {
     rec.stop();
    } catch (RuntimeException ignored) {
    }
    try {
     rec.release();
    } catch (RuntimeException ignored) {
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

  private void requestAudioFocus() {
   if (audioManager == null) return;
   try {
    AudioAttributes attrs = new AudioAttributes.Builder()
     .setUsage(AudioAttributes.USAGE_ASSISTANT)
     .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
     .build();
    AudioFocusRequest request = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
     .setAudioAttributes(attrs)
     .setOnAudioFocusChangeListener(change -> {
      if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
       interruptPlaybackImmediate();
      }
     })
     .build();
    focusRequest = request;
    audioManager.requestAudioFocus(request);
   } catch (RuntimeException ignored) {
   }
  }

  private void abandonAudioFocus() {
   if (audioManager == null || focusRequest == null) return;
   try {
    audioManager.abandonAudioFocusRequest(focusRequest);
   } catch (RuntimeException ignored) {
   }
   focusRequest = null;
  }

  private void emitLevel(float peak) {
   try {
    host.emit("unifiedVoiceEvent", new JSONObject()
     .put("sessionId", config.sessionId)
     .put("type", "level")
     .put("peak", (double) peak));
   } catch (JSONException ignored) {
   }
  }

  private void emitLlmDelta(String turnId, String delta) {
   if (delta == null || delta.isEmpty()) return;
   try {
    host.emit("unifiedVoiceEvent", new JSONObject()
     .put("sessionId", config.sessionId)
     .put("type", "llmDelta")
     .put("turnId", turnId)
     .put("delta", delta));
   } catch (JSONException ignored) {
   }
  }

  private void emitAudioState(String type, String turnId) {
   try {
    host.emit("unifiedVoiceEvent", new JSONObject()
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
    host.emit("unifiedVoiceEvent", event);
   } catch (JSONException ignored) {
   }
  }

  void emitError(String code, String message, int status) {
   try {
    JSONObject event = new JSONObject()
     .put("sessionId", config.sessionId)
     .put("type", "error")
     .put("code", code == null ? "error" : code)
     .put("message", message == null ? "Voice error" : message);
    if (status > 0) event.put("status", status);
    host.emit("unifiedVoiceEvent", event);
   } catch (JSONException ignored) {
   }
  }

  private final class UnifiedRelayListener extends WebSocketListener {
   @Override public void onOpen(WebSocket ws, Response response) {
    socket = ws;
    if (!valid()) {
     retireAllAsync("authority-changed");
     return;
    }
    try {
     ws.send(AlphaUnifiedVoiceWire.helloFrame(config.voiceId, outputSampleRate, INPUT_RATE, config.tts));
    } catch (JSONException failure) {
     wsFailed.set(true);
    }
   }

   @Override public void onMessage(WebSocket ws, String text) {
    if (!valid()) return;
    try {
     JSONObject row = new JSONObject(text);
     String type = row.optString("t", "");
     switch (type) {
      case "ready" -> {
       int rate = row.optInt("sampleRate", AlphaUnifiedVoiceWire.DEFAULT_OUTPUT_SAMPLE_RATE);
       if (rate >= 8_000 && rate <= 48_000) outputSampleRate = rate;
       wsReady.set(true);
       String pendingCtx = pendingContextFrame;
       if (pendingCtx != null) sendText(pendingCtx);
       flushRingBufferToWs();
       host.emit("unifiedVoiceEvent", new JSONObject()
        .put("sessionId", config.sessionId)
        .put("type", "ready")
        .put("sampleRate", outputSampleRate));
      }
      case "stt_interim" -> host.emit("unifiedVoiceEvent", new JSONObject()
       .put("sessionId", config.sessionId)
       .put("type", "sttInterim")
       .put("text", row.optString("text", "")));
      case "stt_final" -> host.emit("unifiedVoiceEvent", new JSONObject()
       .put("sessionId", config.sessionId)
       .put("type", "sttFinal")
       .put("text", row.optString("text", ""))
       .put("endOfTurn", row.optBoolean("endOfTurn", true)));
      case "llm_delta" -> emitLlmDelta(row.optString("turnId", activeTurnId), row.optString("delta", ""));
      case "turn_done" -> {
       String tid = row.optString("turnId", activeTurnId);
       finishTurnAfterPlayback(tid, row.optString("transcript", ""), row.optString("text", ""), row.optJSONObject("timing"));
      }
      case "cancelled" -> {
       interruptPlaybackImmediate();
       host.emit("unifiedVoiceEvent", new JSONObject()
        .put("sessionId", config.sessionId)
        .put("type", "cancelled")
        .put("turnId", row.optString("turnId", "")));
      }
      case "error" -> emitError(row.optString("code", "protocol"), row.optString("message", "Voice stream error"), 0);
      default -> {}
     }
    } catch (JSONException ignored) {
    }
   }

   @Override public void onMessage(WebSocket ws, ByteString bytes) {
    if (!valid()) return;
    try {
     AlphaUnifiedVoiceWire.AudioFrame frame = AlphaUnifiedVoiceWire.decodeAudioFrame(bytes.toByteArray());
     enqueueAudio(frame.turnId, frame.pcm16, outputSampleRate);
    } catch (IllegalArgumentException ignored) {
    }
   }

   @Override public void onClosed(WebSocket ws, int code, String reason) {
    wsReady.set(false);
    wsFailed.set(true);
   }

   @Override public void onFailure(WebSocket ws, Throwable t, Response response) {
    wsReady.set(false);
    wsFailed.set(true);
    if (response != null && response.code() == 401) {
     resolvedToken = null;
     resolvedExpiresAt = 0L;
     host.reportCredentialRefused(config.environment, config.credentialId, "unauthorized");
     emitError("unauthorized", "Cloud speech credential refused", 401);
    }
   }
  }
 }
}

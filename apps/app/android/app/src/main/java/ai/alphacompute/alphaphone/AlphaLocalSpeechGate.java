package ai.alphacompute.alphaphone;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Adaptive PCM16 speech-band, energy, and humming gate for on-device live ASR segments.
 * Sits in {@link AlphaTalkTransport} ahead of {@code POST /api/asr/local-inference/live} so
 * quiet-room AGC noise and low-frequency humming that false-trigger Silero VAD never wake
 * {@code ElizaInferenceHost}/{@code ElizaVoiceJni} or emit hallucinated turns ("Okay."/"Yeah.").
 *
 * <p>Bypassed whenever Alpha is playing audio ({@code playbackActive}) or when {@code soFar} is
 * requested, preserving sensitive full-duplex barge-in (-40..-46 dBFS under AEC).
 */
final class AlphaLocalSpeechGate {
 static final float MIN_SPEECH_RMS = 0.028f;
 static final float SPEECH_SNR_MULTIPLIER = 2.6f;
 static final float MIN_SPEECH_BAND_RATIO = 0.42f;
 static final float MIN_ZCR = 0.020f;
 static final float MAX_ZCR = 0.45f;
 static final int MIN_QUALIFIED_WINDOWS = 4;
 static final int STEADY_NOISE_ADAPT_WINDOWS = 10;
 static final int MAX_BUFFERED_BATCHES = 12;

 private static final float INITIAL_NOISE_FLOOR = 0.008f;
 private static final float MIN_NOISE_FLOOR = 0.003f;
 private static final float MAX_INITIAL_FLOOR = 0.016f;
 private static final float FLOOR_EMA_FAST = 0.25f;
 private static final float FLOOR_EMA_UPWARD = 0.08f;
 private static final float FLOOR_EMA_STEADY_NOISE = 0.08f;
 /** A hum sets the floor at this share of its band level: its own pitch swings stay below the threshold and speech as loud as the hum clears it. */
 private static final float HUM_FLOOR_SHARE = 0.65f;
 private static final float STATIONARY_DELTA_RATIO = 0.14f;
 private static final float HP_ALPHA = 0.895f;
 private static final float LP_ALPHA = 0.572f;
 private static final double LEVEL_FLOOR_DBFS = -120.0d;

 private enum State { IDLE, BUFFERING, FORWARDING }

 private record HeldBatch(JSONObject body, int qualifiedWindows) {}

 @FunctionalInterface
 interface Sender {
  JSONObject post(JSONObject body) throws Exception;
 }

 private final BooleanSupplier playbackActive;
 private State state = State.IDLE;
 /** The newest {@link #MAX_BUFFERED_BATCHES} batches of a segment not yet heard as speech. The oldest carries its speech-start. */
 private final ArrayDeque<HeldBatch> buffered = new ArrayDeque<>();
 /** Speech-like windows in {@link #buffered} and the batch being judged. */
 private int qualifiedWindows;
 private int gatedCount;
 private double segmentMaxDbfs = LEVEL_FLOOR_DBFS;

 private float noiseFloorRms = INITIAL_NOISE_FLOOR;
 private boolean initialized;
 private float prevRawSample;
 private float prevHpSample;
 private float prevLpSample;
 private float lastFullRms;
 private int consecutiveSteadyWindows;

 AlphaLocalSpeechGate(BooleanSupplier playbackActive) {
  this.playbackActive = playbackActive == null ? () -> false : playbackActive;
 }

 synchronized void resetSegment() {
  state = State.IDLE;
  buffered.clear();
  qualifiedWindows = 0;
  segmentMaxDbfs = LEVEL_FLOOR_DBFS;
 }

 synchronized float noiseFloorRms() {
  return noiseFloorRms;
 }

 JSONObject post(JSONObject body, Sender sender) throws Exception {
  if (body == null) return sender.post(null);
  if (body.optBoolean("close")) {
   synchronized (this) {
    resetSegment();
   }
   return sender.post(body);
  }
  JSONArray frames = body.optJSONArray("frames");
  JSONArray vad = body.optJSONArray("vad");
  boolean hasFrames = frames != null && frames.length() > 0;
  boolean hasVad = vad != null && vad.length() > 0;
  boolean soFar = body.optBoolean("soFar");
  if (!hasFrames && !hasVad && !soFar) {
   return sender.post(body);
  }

  boolean speechStart = hasEdge(vad, "speech-start");
  boolean speechEnd = hasEdge(vad, "speech-end");
  boolean bypass = soFar || playbackActive.getAsBoolean();

  List<JSONObject> toFlush = null;
  boolean forwardNow = false;
  boolean emitGatedFinal = false;
  double gatedDbfs = LEVEL_FLOOR_DBFS;
  int gatedSeq = 0;

  synchronized (this) {
   if (speechStart) {
    buffered.clear();
    qualifiedWindows = 0;
    segmentMaxDbfs = LEVEL_FLOOR_DBFS;
    state = bypass ? State.FORWARDING : State.BUFFERING;
   }

   if (state == State.IDLE) {
    forwardNow = true;
   } else if (state == State.FORWARDING) {
    forwardNow = true;
    if (speechEnd) state = State.IDLE;
   } else {
    // State.BUFFERING
    int qualifiedBefore = qualifiedWindows;
    boolean missingPcm = evaluateBatch(frames);
    if (bypass || missingPcm || qualifiedWindows >= MIN_QUALIFIED_WINDOWS) {
     toFlush = new ArrayList<>(buffered.size() + 1);
     for (HeldBatch held : buffered) toFlush.add(held.body());
     toFlush.add(body);
     buffered.clear();
     state = speechEnd ? State.IDLE : State.FORWARDING;
    } else if (speechEnd) {
     emitGatedFinal = true;
     gatedDbfs = segmentMaxDbfs;
     gatedSeq = ++gatedCount;
     resetSegment();
    } else {
     buffered.add(new HeldBatch(body, qualifiedWindows - qualifiedBefore));
     if (buffered.size() > MAX_BUFFERED_BATCHES) {
      HeldBatch oldest = buffered.remove();
      qualifiedWindows -= oldest.qualifiedWindows();
      buffered.element().body().put("vad", oldest.body().get("vad"));
     }
    }
   }
  }

  if (toFlush != null) {
   JSONObject last = null;
   for (JSONObject batch : toFlush) {
    last = sender.post(batch);
   }
   return last;
  }
  if (forwardNow) {
   return sender.post(body);
  }
  String sessionId = body.optString("sessionId", "");
  if (emitGatedFinal) {
   return syntheticGatedFinal(sessionId, "gated-" + gatedSeq, gatedDbfs);
  }
  return syntheticAck(sessionId);
 }

 /**
  * Evaluates PCM16 frames in {@code frames} under the monitor. Returns {@code true} if any frame
  * lacks a {@code pcm16} payload (e.g. stub frames in tests) so the gate safely bypasses.
  */
 private boolean evaluateBatch(JSONArray frames) {
  if (frames == null || frames.length() == 0) return false;
  boolean missingPcm = false;
  for (int i = 0; i < frames.length(); i++) {
   JSONObject frame = frames.optJSONObject(i);
   if (frame == null) continue;
   String encoded = frame.optString("pcm16", "");
   if (encoded.isEmpty()) {
    missingPcm = true;
    continue;
   }
   byte[] pcm;
   try {
    pcm = Base64.getDecoder().decode(encoded);
   } catch (IllegalArgumentException malformed) {
    continue;
   }
   if (pcm.length < 2) continue;
   if (evaluatePcm16(pcm)) {
    qualifiedWindows++;
   }
  }
  return missingPcm;
 }

 private boolean evaluatePcm16(byte[] pcm) {
  int samples = (pcm.length & ~1) / 2;
  if (samples <= 0) return false;
  double fullSumSq = 0.0d;
  double bandSumSq = 0.0d;
  int crossings = 0;
  float prevBand = prevLpSample;
  for (int i = 0; i < samples; i++) {
   int lo = pcm[i * 2] & 0xff;
   int hi = pcm[i * 2 + 1];
   short s = (short) ((hi << 8) | lo);
   float x = s / 32768.0f;
   fullSumSq += x * x;
   float hp = HP_ALPHA * (prevHpSample + x - prevRawSample);
   prevRawSample = x;
   prevHpSample = hp;
   float lp = prevLpSample + LP_ALPHA * (hp - prevLpSample);
   if (i > 0 && ((prevBand >= 0f && lp < 0f) || (prevBand < 0f && lp >= 0f))) {
    crossings++;
   }
   prevBand = lp;
   prevLpSample = lp;
   bandSumSq += lp * lp;
  }
  float fullRms = (float) Math.sqrt(fullSumSq / samples);
  float bandRms = (float) Math.sqrt(bandSumSq / samples);
  float zcr = samples > 1 ? (float) crossings / (samples - 1) : 0f;

  double dbfs = fullRms > 0f ? Math.max(LEVEL_FLOOR_DBFS, Math.round(40.0d * Math.log10(fullRms)) / 2.0d) : LEVEL_FLOOR_DBFS;
  if (dbfs > segmentMaxDbfs) segmentMaxDbfs = dbfs;

  if (!initialized) {
   noiseFloorRms = Math.max(INITIAL_NOISE_FLOOR, Math.min(bandRms, MAX_INITIAL_FLOOR));
   lastFullRms = fullRms;
   initialized = true;
  }

  float deltaFromPrev = Math.abs(fullRms - lastFullRms);
  boolean looksStationary = fullRms > 1e-4f && deltaFromPrev <= fullRms * STATIONARY_DELTA_RATIO;
  lastFullRms = fullRms;

  float bandRatio = fullRms > 1e-5f ? bandRms / fullRms : 0f;
  boolean speechBand = bandRatio >= MIN_SPEECH_BAND_RATIO && zcr >= MIN_ZCR && zcr <= MAX_ZCR;
  float threshold = Math.max(MIN_SPEECH_RMS, noiseFloorRms * SPEECH_SNR_MULTIPLIER);
  boolean candidate = bandRms >= threshold && speechBand;

  if (!candidate) {
   float level = speechBand ? bandRms : bandRms * HUM_FLOOR_SHARE;
   float alpha = speechBand && level >= noiseFloorRms ? FLOOR_EMA_UPWARD : FLOOR_EMA_FAST;
   noiseFloorRms = Math.max(MIN_NOISE_FLOOR, noiseFloorRms + alpha * (level - noiseFloorRms));
   consecutiveSteadyWindows = 0;
   return false;
  }

  if (looksStationary) {
   consecutiveSteadyWindows++;
   if (consecutiveSteadyWindows >= STEADY_NOISE_ADAPT_WINDOWS) {
    noiseFloorRms = Math.max(MIN_NOISE_FLOOR, noiseFloorRms + FLOOR_EMA_STEADY_NOISE * (bandRms - noiseFloorRms));
    return false;
   }
  } else {
   consecutiveSteadyWindows = 0;
  }
  return true;
 }

 private static boolean hasEdge(JSONArray vad, String type) {
  if (vad == null) return false;
  for (int i = 0; i < vad.length(); i++) {
   JSONObject edge = vad.optJSONObject(i);
   if (edge != null && type.equals(edge.optString("type"))) return true;
  }
  return false;
 }

 private static JSONObject syntheticAck(String sessionId) throws Exception {
  JSONObject body = new JSONObject()
   .put("ok", true)
   .put("sessionId", sessionId)
   .put("mode", "batch");
  return new JSONObject().put("status", 200).put("body", body.toString());
 }

 private static JSONObject syntheticGatedFinal(String sessionId, String turnId, double levelDbfs) throws Exception {
  JSONObject finalObj = new JSONObject()
   .put("turnId", turnId)
   .put("text", "")
   .put("levelDbfs", levelDbfs)
   .put("mode", "gated");
  JSONObject body = new JSONObject()
   .put("ok", true)
   .put("sessionId", sessionId)
   .put("mode", "batch")
   .put("final", finalObj);
  return new JSONObject().put("status", 200).put("body", body.toString());
 }
}

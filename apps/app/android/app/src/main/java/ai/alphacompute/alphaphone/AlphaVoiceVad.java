package ai.alphacompute.alphaphone;

/**
 * Adaptive speech-onset VAD for 16 kHz mono PCM16 20 ms frames.
 * Filters for the 300 Hz to 3400 Hz speech band and voice zero-crossing rate,
 * tracks ambient noise and playback residual echo floors separately, applies
 * an AEC convergence warmup holdoff and output-energy-aware gating during
 * TTS playback so loudspeaker echo never self-interrupts on a physical phone,
 * and tracks silence endpointing for hands-free HTTP fallback turns.
 */
final class AlphaVoiceVad {
 static final int DEFAULT_BARGE_IN_FRAMES = 5;
 static final float MIN_BARGE_IN_RMS = 0.030f;
 static final float BARGE_IN_SNR_MULTIPLIER = 3.0f;
 static final float ECHO_LEAKAGE_RATIO = 0.15f;
 static final float ECHO_SNR_MULTIPLIER = 2.0f;
 static final long AEC_WARMUP_MS = 160L;
 static final float WARMUP_BARGE_IN_RMS = 0.18f;
 static final float MIN_SPEECH_RMS = 0.042f;
 static final float SPEECH_SNR_MULTIPLIER = 3.0f;
 static final int SPEECH_ONSET_FRAMES = 5;
 static final int POST_COMMIT_SILENCE_FRAMES = 2;
 static final int SILENCE_ENDPOINT_FRAMES = 22;
 static final int SOFT_DUCK_FRAMES = 2;
 static final int STEADY_NOISE_ADAPT_FRAMES = 14;
 static final float MIN_SPEECH_BAND_RATIO = 0.44f;
 static final float MIN_ZCR = 0.022f;
 static final float MAX_ZCR = 0.45f;

 private static final float INITIAL_NOISE_FLOOR = 0.008f;
 private static final float MIN_NOISE_FLOOR = 0.003f;
 private static final float MAX_INITIAL_FLOOR = 0.016f;
 private static final float FLOOR_EMA_DOWNWARD = 0.25f;
 private static final float FLOOR_EMA_UPWARD = 0.08f;
 private static final float FLOOR_EMA_STEADY_NOISE = 0.08f;
 private static final float STATIONARY_DELTA_RATIO = 0.14f;
 private static final float ECHO_FLOOR_EMA_UPWARD = 0.15f;
 private static final float ECHO_FLOOR_EMA_DOWNWARD = 0.25f;
 private static final float ECHO_FLOOR_IDLE_DECAY = 0.70f;
 private static final float OUTPUT_ACTIVE_RMS = 0.005f;
 private static final float SOFT_DIP_FACTOR = 0.75f;
 private static final float HP_ALPHA = 0.895f;
 private static final float LP_ALPHA = 0.572f;

 static final class Decision {
  final float peak;
  final float fullRms;
  final float speechBandRms;
  final float zeroCrossingRate;
  final float noiseFloorRms;
  final float echoFloorRms;
  final boolean speechFrame;
  final boolean bargeInTriggered;
  final boolean endOfSpeechTriggered;
  final boolean softDuck;

  Decision(
   float peak,
   float fullRms,
   float speechBandRms,
   float zeroCrossingRate,
   float noiseFloorRms,
   float echoFloorRms,
   boolean speechFrame,
   boolean bargeInTriggered,
   boolean endOfSpeechTriggered
  ) {
   this(peak, fullRms, speechBandRms, zeroCrossingRate, noiseFloorRms, echoFloorRms, speechFrame, bargeInTriggered, endOfSpeechTriggered, false);
  }

  Decision(
   float peak,
   float fullRms,
   float speechBandRms,
   float zeroCrossingRate,
   float noiseFloorRms,
   float echoFloorRms,
   boolean speechFrame,
   boolean bargeInTriggered,
   boolean endOfSpeechTriggered,
   boolean softDuck
  ) {
   this.peak = peak;
   this.fullRms = fullRms;
   this.speechBandRms = speechBandRms;
   this.zeroCrossingRate = zeroCrossingRate;
   this.noiseFloorRms = noiseFloorRms;
   this.echoFloorRms = echoFloorRms;
   this.speechFrame = speechFrame;
   this.bargeInTriggered = bargeInTriggered;
   this.endOfSpeechTriggered = endOfSpeechTriggered;
   this.softDuck = softDuck;
  }
 }

 private final int bargeInFrames;
 private float noiseFloorRms = INITIAL_NOISE_FLOOR;
 private float echoFloorRms;
 private float prevRawSample;
 private float prevHpSample;
 private float prevLpSample;
 private float lastFullRms;
 private int consecutiveSpeechFrames;
 private int consecutiveSoftDips;
 private int consecutiveSteadyFrames;
 private boolean bargeInLatched;
 private boolean lastFrameWasSpeech;
 private int awaitingSilenceBeforeBargeInFrames;
 private boolean listeningSpeechActive;
 private int listeningSpeechFrames;
 private int listeningSilenceFrames;
 private boolean initialized;

 AlphaVoiceVad() {
  this(DEFAULT_BARGE_IN_FRAMES);
 }

 AlphaVoiceVad(int bargeInFrames) {
  this.bargeInFrames = Math.max(1, bargeInFrames);
 }

 synchronized void reset() {
  noiseFloorRms = INITIAL_NOISE_FLOOR;
  echoFloorRms = 0f;
  prevRawSample = 0f;
  prevHpSample = 0f;
  prevLpSample = 0f;
  lastFullRms = 0f;
  consecutiveSpeechFrames = 0;
  consecutiveSoftDips = 0;
  consecutiveSteadyFrames = 0;
  bargeInLatched = false;
  lastFrameWasSpeech = false;
  awaitingSilenceBeforeBargeInFrames = 0;
  listeningSpeechActive = false;
  listeningSpeechFrames = 0;
  listeningSilenceFrames = 0;
  initialized = false;
 }

 synchronized void onPlaybackStarted() {
  echoFloorRms = 0f;
  consecutiveSpeechFrames = 0;
  consecutiveSoftDips = 0;
  consecutiveSteadyFrames = 0;
  bargeInLatched = false;
  awaitingSilenceBeforeBargeInFrames = 0;
  listeningSpeechActive = false;
  listeningSpeechFrames = 0;
  listeningSilenceFrames = 0;
 }

 synchronized void resetBargeIn() {
  consecutiveSpeechFrames = 0;
  consecutiveSoftDips = 0;
  consecutiveSteadyFrames = 0;
  bargeInLatched = false;
  awaitingSilenceBeforeBargeInFrames = 0;
  listeningSpeechActive = false;
  listeningSpeechFrames = 0;
  listeningSilenceFrames = 0;
 }

 synchronized void onTurnCommitted() {
  consecutiveSpeechFrames = 0;
  consecutiveSoftDips = 0;
  consecutiveSteadyFrames = 0;
  bargeInLatched = false;
  awaitingSilenceBeforeBargeInFrames = lastFrameWasSpeech ? POST_COMMIT_SILENCE_FRAMES : 0;
  listeningSpeechActive = false;
  listeningSpeechFrames = 0;
  listeningSilenceFrames = 0;
 }

 synchronized float noiseFloorRms() {
  return noiseFloorRms;
 }

 synchronized float echoFloorRms() {
  return echoFloorRms;
 }

 synchronized Decision processPcm16(byte[] pcm, int offset, int length, boolean alphaSpeaking) {
  return processPcm16(pcm, offset, length, alphaSpeaking, 0f, AEC_WARMUP_MS);
 }

 synchronized Decision processPcm16(
  byte[] pcm,
  int offset,
  int length,
  boolean alphaSpeaking,
  float playbackOutputRms,
  long playbackElapsedMs
 ) {
  if (pcm == null || length < 2 || offset < 0 || offset + 2 > pcm.length) {
   return new Decision(0f, 0f, 0f, 0f, noiseFloorRms, echoFloorRms, false, false, false);
  }
  int available = Math.min(length, pcm.length - offset) & ~1;
  int samples = available / 2;
  if (samples <= 0) {
   return new Decision(0f, 0f, 0f, 0f, noiseFloorRms, echoFloorRms, false, false, false);
  }
  double fullSumSq = 0.0d;
  double bandSumSq = 0.0d;
  float peak = 0f;
  int crossings = 0;
  float prevBand = prevLpSample;
  for (int i = 0; i < samples; i++) {
   int lo = pcm[offset + i * 2] & 0xff;
   int hi = pcm[offset + i * 2 + 1];
   short s = (short) ((hi << 8) | lo);
   float x = s / 32768.0f;
   float absX = Math.abs(x);
   if (absX > peak) peak = absX;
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
  float safeOutputRms = Float.isFinite(playbackOutputRms) ? Math.max(0f, playbackOutputRms) : 0f;
  long safeElapsedMs = Math.max(0L, playbackElapsedMs);
  return evaluate(Math.min(1f, peak), fullRms, bandRms, zcr, alphaSpeaking, safeOutputRms, safeElapsedMs);
 }

 private Decision evaluate(
  float peak,
  float fullRms,
  float bandRms,
  float zcr,
  boolean alphaSpeaking,
  float playbackOutputRms,
  long playbackElapsedMs
 ) {
  if (!initialized) {
   if (!alphaSpeaking || playbackOutputRms <= OUTPUT_ACTIVE_RMS) {
    noiseFloorRms = Math.max(INITIAL_NOISE_FLOOR, Math.min(bandRms, MAX_INITIAL_FLOOR));
    lastFullRms = fullRms;
    initialized = true;
   }
  }
  float deltaFromPrev = Math.abs(fullRms - lastFullRms);
  boolean looksStationary = fullRms > 1e-4f && deltaFromPrev <= fullRms * STATIONARY_DELTA_RATIO;
  lastFullRms = fullRms;
  float bandRatio = fullRms > 1e-5f ? bandRms / fullRms : 0f;
  boolean speechBand = bandRatio >= MIN_SPEECH_BAND_RATIO && zcr >= MIN_ZCR && zcr <= MAX_ZCR;

  if (!alphaSpeaking) {
   echoFloorRms *= ECHO_FLOOR_IDLE_DECAY;
   if (echoFloorRms < 1e-4f) echoFloorRms = 0f;
   consecutiveSpeechFrames = 0;
   consecutiveSoftDips = 0;

   float listenThreshold = Math.max(MIN_SPEECH_RMS, noiseFloorRms * SPEECH_SNR_MULTIPLIER);
   boolean speech = bandRms >= listenThreshold && speechBand;
   if (!speech) {
    lastFrameWasSpeech = false;
    if (awaitingSilenceBeforeBargeInFrames > 0) awaitingSilenceBeforeBargeInFrames--;
    float alpha = bandRms < noiseFloorRms ? FLOOR_EMA_DOWNWARD : FLOOR_EMA_UPWARD;
    noiseFloorRms = Math.max(MIN_NOISE_FLOOR, noiseFloorRms + alpha * (bandRms - noiseFloorRms));
    listeningSpeechFrames = 0;
    consecutiveSteadyFrames = 0;
    boolean ended = false;
    if (listeningSpeechActive) {
     listeningSilenceFrames++;
     if (listeningSilenceFrames >= SILENCE_ENDPOINT_FRAMES) {
      listeningSpeechActive = false;
      listeningSilenceFrames = 0;
      ended = true;
     }
    }
    return new Decision(peak, fullRms, bandRms, zcr, noiseFloorRms, echoFloorRms, false, false, ended);
   }
   if (looksStationary) {
    consecutiveSteadyFrames++;
    if (consecutiveSteadyFrames >= STEADY_NOISE_ADAPT_FRAMES) {
     lastFrameWasSpeech = false;
     if (awaitingSilenceBeforeBargeInFrames > 0) awaitingSilenceBeforeBargeInFrames--;
     noiseFloorRms = Math.max(MIN_NOISE_FLOOR, noiseFloorRms + FLOOR_EMA_STEADY_NOISE * (bandRms - noiseFloorRms));
     listeningSpeechFrames = 0;
     listeningSpeechActive = false;
     listeningSilenceFrames = 0;
     return new Decision(peak, fullRms, bandRms, zcr, noiseFloorRms, echoFloorRms, false, false, false);
    }
   } else {
    consecutiveSteadyFrames = 0;
   }
   lastFrameWasSpeech = true;
   listeningSilenceFrames = 0;
   listeningSpeechFrames++;
   if (listeningSpeechFrames >= SPEECH_ONSET_FRAMES) {
    listeningSpeechActive = true;
   }
   return new Decision(peak, fullRms, bandRms, zcr, noiseFloorRms, echoFloorRms, true, false, false);
  }

  listeningSpeechActive = false;
  listeningSpeechFrames = 0;
  listeningSilenceFrames = 0;
  consecutiveSteadyFrames = 0;

  float baseThreshold = Math.max(MIN_BARGE_IN_RMS, noiseFloorRms * BARGE_IN_SNR_MULTIPLIER);
  float echoThreshold = Math.max(echoFloorRms * ECHO_SNR_MULTIPLIER, playbackOutputRms * ECHO_LEAKAGE_RATIO);
  float threshold = Math.max(baseThreshold, echoThreshold);
  if (playbackOutputRms > OUTPUT_ACTIVE_RMS && playbackElapsedMs < AEC_WARMUP_MS) {
   threshold = Math.max(threshold, WARMUP_BARGE_IN_RMS);
  }

  boolean speech = bandRms >= threshold && speechBand;
  if (!speech) {
   lastFrameWasSpeech = false;
   if (awaitingSilenceBeforeBargeInFrames > 0) awaitingSilenceBeforeBargeInFrames--;
   boolean softDip = consecutiveSpeechFrames > 0
    && consecutiveSoftDips == 0
    && speechBand
    && bandRms >= threshold * SOFT_DIP_FACTOR;
   if (softDip) {
    consecutiveSoftDips = 1;
   } else {
    consecutiveSpeechFrames = 0;
    consecutiveSoftDips = 0;
   }
   if (playbackOutputRms > OUTPUT_ACTIVE_RMS) {
    float echoAlpha = bandRms < echoFloorRms ? ECHO_FLOOR_EMA_DOWNWARD : ECHO_FLOOR_EMA_UPWARD;
    echoFloorRms = Math.max(0f, echoFloorRms + echoAlpha * (bandRms - echoFloorRms));
   } else {
    float alpha = bandRms < noiseFloorRms ? FLOOR_EMA_DOWNWARD : FLOOR_EMA_UPWARD;
    noiseFloorRms = Math.max(MIN_NOISE_FLOOR, noiseFloorRms + alpha * (bandRms - noiseFloorRms));
   }
   return new Decision(
    peak,
    fullRms,
    bandRms,
    zcr,
    noiseFloorRms,
    echoFloorRms,
    false,
    false,
    false,
    !bargeInLatched && softDip && consecutiveSpeechFrames >= SOFT_DUCK_FRAMES
   );
  }

  lastFrameWasSpeech = true;
  if (awaitingSilenceBeforeBargeInFrames > 0) {
   awaitingSilenceBeforeBargeInFrames = POST_COMMIT_SILENCE_FRAMES;
   consecutiveSpeechFrames = 0;
   consecutiveSoftDips = 0;
   return new Decision(peak, fullRms, bandRms, zcr, noiseFloorRms, echoFloorRms, true, false, false, false);
  }
  consecutiveSoftDips = 0;
  consecutiveSpeechFrames++;
  boolean triggered = false;
  if (!bargeInLatched && consecutiveSpeechFrames >= bargeInFrames) {
   bargeInLatched = true;
   triggered = true;
  }
  boolean duck = !bargeInLatched && !triggered && consecutiveSpeechFrames >= SOFT_DUCK_FRAMES;
  return new Decision(peak, fullRms, bandRms, zcr, noiseFloorRms, echoFloorRms, true, triggered, false, duck);
 }
}

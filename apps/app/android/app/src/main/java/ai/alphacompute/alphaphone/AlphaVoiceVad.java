package ai.alphacompute.alphaphone;

/**
 * Adaptive speech-onset VAD for 16 kHz mono PCM16 32 ms frames.
 * Filters for the 300 Hz to 3400 Hz speech band and voice zero-crossing rate,
 * tracking an ambient floor EMA and requiring consecutive speech frames so
 * real user barge-in triggers within ~128 ms while brief clicks are ignored.
 */
final class AlphaVoiceVad {
 static final int DEFAULT_BARGE_IN_FRAMES = 4;
 static final float MIN_BARGE_IN_RMS = 0.032f;
 static final float BARGE_IN_SNR_MULTIPLIER = 2.6f;
 static final float MIN_SPEECH_BAND_RATIO = 0.38f;
 static final float MIN_ZCR = 0.015f;
 static final float MAX_ZCR = 0.45f;

 private static final float INITIAL_NOISE_FLOOR = 0.008f;
 private static final float MIN_NOISE_FLOOR = 0.003f;
 private static final float MAX_INITIAL_FLOOR = 0.016f;
 private static final float FLOOR_EMA_DOWNWARD = 0.25f;
 private static final float FLOOR_EMA_UPWARD = 0.08f;
 private static final float HP_ALPHA = 0.895f;
 private static final float LP_ALPHA = 0.572f;

 static final class Decision {
  final float peak;
  final float fullRms;
  final float speechBandRms;
  final float zeroCrossingRate;
  final float noiseFloorRms;
  final boolean speechFrame;
  final boolean bargeInTriggered;

  Decision(
   float peak,
   float fullRms,
   float speechBandRms,
   float zeroCrossingRate,
   float noiseFloorRms,
   boolean speechFrame,
   boolean bargeInTriggered
  ) {
   this.peak = peak;
   this.fullRms = fullRms;
   this.speechBandRms = speechBandRms;
   this.zeroCrossingRate = zeroCrossingRate;
   this.noiseFloorRms = noiseFloorRms;
   this.speechFrame = speechFrame;
   this.bargeInTriggered = bargeInTriggered;
  }
 }

 private final int bargeInFrames;
 private float noiseFloorRms = INITIAL_NOISE_FLOOR;
 private float prevRawSample;
 private float prevHpSample;
 private float prevLpSample;
 private int consecutiveSpeechFrames;
 private boolean bargeInLatched;
 private boolean initialized;

 AlphaVoiceVad() {
  this(DEFAULT_BARGE_IN_FRAMES);
 }

 AlphaVoiceVad(int bargeInFrames) {
  this.bargeInFrames = Math.max(1, bargeInFrames);
 }

 synchronized void reset() {
  noiseFloorRms = INITIAL_NOISE_FLOOR;
  prevRawSample = 0f;
  prevHpSample = 0f;
  prevLpSample = 0f;
  consecutiveSpeechFrames = 0;
  bargeInLatched = false;
  initialized = false;
 }

 synchronized void onPlaybackStarted() {
  consecutiveSpeechFrames = 0;
  bargeInLatched = false;
 }

 synchronized void resetBargeIn() {
  consecutiveSpeechFrames = 0;
  bargeInLatched = false;
 }

 synchronized float noiseFloorRms() {
  return noiseFloorRms;
 }

 synchronized Decision processPcm16(byte[] pcm, int offset, int length, boolean alphaSpeaking) {
  if (pcm == null || length < 2 || offset < 0 || offset + 2 > pcm.length) {
   return new Decision(0f, 0f, 0f, 0f, noiseFloorRms, false, false);
  }
  int available = Math.min(length, pcm.length - offset) & ~1;
  int samples = available / 2;
  if (samples <= 0) {
   return new Decision(0f, 0f, 0f, 0f, noiseFloorRms, false, false);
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
  return evaluate(Math.min(1f, peak), fullRms, bandRms, zcr, alphaSpeaking);
 }

 private Decision evaluate(float peak, float fullRms, float bandRms, float zcr, boolean alphaSpeaking) {
  if (!initialized) {
   noiseFloorRms = Math.max(INITIAL_NOISE_FLOOR, Math.min(bandRms, MAX_INITIAL_FLOOR));
   initialized = true;
  }
  float bandRatio = fullRms > 1e-5f ? bandRms / fullRms : 0f;
  float threshold = Math.max(MIN_BARGE_IN_RMS, noiseFloorRms * BARGE_IN_SNR_MULTIPLIER);
  boolean speech = bandRms >= threshold && bandRatio >= MIN_SPEECH_BAND_RATIO && zcr >= MIN_ZCR && zcr <= MAX_ZCR;
  if (!speech) {
   float alpha = bandRms < noiseFloorRms ? FLOOR_EMA_DOWNWARD : FLOOR_EMA_UPWARD;
   noiseFloorRms = Math.max(MIN_NOISE_FLOOR, noiseFloorRms + alpha * (bandRms - noiseFloorRms));
   consecutiveSpeechFrames = 0;
   return new Decision(peak, fullRms, bandRms, zcr, noiseFloorRms, false, false);
  }
  if (!alphaSpeaking) {
   consecutiveSpeechFrames = 0;
   return new Decision(peak, fullRms, bandRms, zcr, noiseFloorRms, true, false);
  }
  consecutiveSpeechFrames++;
  boolean triggered = false;
  if (!bargeInLatched && consecutiveSpeechFrames >= bargeInFrames) {
   bargeInLatched = true;
   triggered = true;
  }
  return new Decision(peak, fullRms, bandRms, zcr, noiseFloorRms, true, triggered);
 }
}

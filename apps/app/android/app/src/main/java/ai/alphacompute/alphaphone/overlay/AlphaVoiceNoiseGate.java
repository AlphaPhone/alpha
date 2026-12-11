package ai.alphacompute.alphaphone.overlay;

/**
 * Adaptive ambient noise-floor and speech-band barge-in gate for native overlay voice capture.
 * Tracks sustained background room noise via an exponential moving average, filters for the
 * 300Hz-3400Hz human speech band on PCM frames, and requires sustained speech-over-floor rise
 * before triggering speech onset or playback barge-in so loud rooms never cut Alpha off mid-sentence.
 */
final class AlphaVoiceNoiseGate {
    private AlphaVoiceNoiseGate() {}

    /** PCM speech onset and barge-in gate operating on 16kHz mono frames. */
    static final class PcmSpeechGate {
        static final float MIN_SPEECH_RMS = 0.022f;
        static final float MIN_BARGE_IN_SPEECH_RMS = 0.045f;
        static final float SPEECH_SNR_MULTIPLIER = 2.4f;
        static final float BARGE_IN_SNR_MULTIPLIER = 3.1f;
        static final float MIN_SPEECH_BAND_RATIO = 0.42f;
        static final int SPEECH_ONSET_FRAMES = 3;
        static final int BARGE_IN_DEBOUNCE_FRAMES = 5;
        static final int SILENCE_STOP_FRAMES = 25;
        static final int STEADY_NOISE_ADAPT_FRAMES = 14;

        private static final float INITIAL_NOISE_FLOOR = 0.008f;
        private static final float FLOOR_EMA_IDLE = 0.14f;
        private static final float FLOOR_EMA_DOWNWARD = 0.25f;
        private static final float FLOOR_EMA_STEADY_NOISE = 0.08f;
        private static final float HP_ALPHA = 0.895f;
        private static final float LP_ALPHA = 0.572f;

        record FrameDecision(
            float fullRms,
            float speechBandRms,
            float noiseFloorRms,
            boolean speechFrame,
            boolean speechActive,
            boolean speechJustStarted,
            boolean bargeInTriggered,
            boolean shouldEndSpeech
        ) {}

        private float noiseFloorRms = INITIAL_NOISE_FLOOR;
        private float prevRawSample;
        private float prevHpSample;
        private float prevLpSample;
        private int consecutiveSpeechFrames;
        private int consecutiveSteadyFrames;
        private int silentFramesAfterSpeech;
        private float lastFrameRms;
        private boolean speechActive;
        private boolean initialized;

        void reset() {
            noiseFloorRms = INITIAL_NOISE_FLOOR;
            prevRawSample = 0f;
            prevHpSample = 0f;
            prevLpSample = 0f;
            consecutiveSpeechFrames = 0;
            consecutiveSteadyFrames = 0;
            silentFramesAfterSpeech = 0;
            lastFrameRms = 0f;
            speechActive = false;
            initialized = false;
        }

        float noiseFloorRms() {
            return noiseFloorRms;
        }

        boolean isSpeechActive() {
            return speechActive;
        }

        FrameDecision processFrame(short[] samples, int count, boolean alphaSpeaking) {
            if (samples == null || count <= 0) {
                return new FrameDecision(0f, 0f, noiseFloorRms, false, speechActive, false, false, false);
            }
            int limit = Math.min(count, samples.length);
            double fullSumSq = 0.0d;
            double bandSumSq = 0.0d;
            for (int i = 0; i < limit; i++) {
                float x = samples[i] / 32768.0f;
                fullSumSq += x * x;
                float hp = HP_ALPHA * (prevHpSample + x - prevRawSample);
                prevRawSample = x;
                prevHpSample = hp;
                float lp = prevLpSample + LP_ALPHA * (hp - prevLpSample);
                prevLpSample = lp;
                bandSumSq += lp * lp;
            }
            float fullRms = (float) Math.sqrt(fullSumSq / limit);
            float speechBandRms = (float) Math.sqrt(bandSumSq / limit);
            return evaluateMetrics(fullRms, speechBandRms, alphaSpeaking);
        }

        private FrameDecision evaluateMetrics(float fullRms, float speechBandRms, boolean alphaSpeaking) {
            if (!initialized) {
                noiseFloorRms = Math.max(INITIAL_NOISE_FLOOR, Math.min(speechBandRms, 0.25f));
                lastFrameRms = fullRms;
                initialized = true;
            }

            float bandRatio = fullRms > 1e-5f ? speechBandRms / fullRms : 0f;
            float minRms = alphaSpeaking ? MIN_BARGE_IN_SPEECH_RMS : MIN_SPEECH_RMS;
            float snrMult = alphaSpeaking ? BARGE_IN_SNR_MULTIPLIER : SPEECH_SNR_MULTIPLIER;
            float threshold = Math.max(minRms, noiseFloorRms * snrMult);

            float deltaFromPrev = Math.abs(fullRms - lastFrameRms);
            boolean looksStationary = fullRms > 1e-4f && deltaFromPrev <= fullRms * 0.14f;
            lastFrameRms = fullRms;

            boolean speechCandidate = speechBandRms >= threshold && bandRatio >= MIN_SPEECH_BAND_RATIO;

            if (!speechCandidate) {
                float alpha = speechBandRms < noiseFloorRms ? FLOOR_EMA_DOWNWARD : FLOOR_EMA_IDLE;
                noiseFloorRms = Math.max(0.003f, noiseFloorRms + alpha * (speechBandRms - noiseFloorRms));
                consecutiveSpeechFrames = 0;
                consecutiveSteadyFrames = 0;
                boolean shouldEnd = false;
                if (speechActive) {
                    silentFramesAfterSpeech++;
                    if (silentFramesAfterSpeech >= SILENCE_STOP_FRAMES) {
                        shouldEnd = true;
                    }
                }
                return new FrameDecision(
                    fullRms,
                    speechBandRms,
                    noiseFloorRms,
                    false,
                    speechActive,
                    false,
                    false,
                    shouldEnd
                );
            }

            if (looksStationary && !speechActive) {
                consecutiveSteadyFrames++;
                if (consecutiveSteadyFrames >= STEADY_NOISE_ADAPT_FRAMES) {
                    noiseFloorRms = noiseFloorRms + FLOOR_EMA_STEADY_NOISE * (speechBandRms - noiseFloorRms);
                    consecutiveSpeechFrames = 0;
                    return new FrameDecision(
                        fullRms,
                        speechBandRms,
                        noiseFloorRms,
                        false,
                        false,
                        false,
                        false,
                        false
                    );
                }
            } else {
                consecutiveSteadyFrames = 0;
            }

            consecutiveSpeechFrames++;
            silentFramesAfterSpeech = 0;

            boolean justStarted = false;
            boolean bargeIn = false;
            if (alphaSpeaking) {
                if (consecutiveSpeechFrames >= BARGE_IN_DEBOUNCE_FRAMES) {
                    bargeIn = true;
                    if (!speechActive) {
                        speechActive = true;
                        justStarted = true;
                    }
                }
            } else if (!speechActive && consecutiveSpeechFrames >= SPEECH_ONSET_FRAMES) {
                speechActive = true;
                justStarted = true;
            }

            return new FrameDecision(
                fullRms,
                speechBandRms,
                noiseFloorRms,
                true,
                speechActive,
                justStarted,
                bargeIn,
                false
            );
        }
    }

    /**
     * Normalized 0..1 level stream guard used by {@link AlphaOverlayChatClient} while Alpha is speaking.
     * Adapts continuously to sustained room noise and requires a clear, debounced rise above the
     * ambient floor before authorizing barge-in.
     */
    static final class LevelBargeInGuard {
        static final float MIN_ABSOLUTE_BARGE_IN_LEVEL = 0.28f;
        static final float MIN_RISE_ABOVE_FLOOR = 0.16f;
        static final float MIN_RATIO_OVER_FLOOR = 1.38f;
        static final long BARGE_IN_DEBOUNCE_MS = 320L;
        static final int MIN_BARGE_IN_FRAMES = 4;

        private static final float FLOOR_EMA_IDLE = 0.15f;
        private static final float FLOOR_EMA_SPEAKING = 0.12f;
        private static final float FLOOR_EMA_DOWNWARD = 0.25f;

        record LevelOutcome(
            float normalizedDisplayLevel,
            float ambientFloor,
            boolean shouldBargeIn
        ) {}

        private float ambientFloor = 0.08f;
        private boolean initialized;
        private long riseStartMs = -1L;
        private int consecutiveRiseFrames;

        synchronized void reset() {
            ambientFloor = 0.08f;
            initialized = false;
            riseStartMs = -1L;
            consecutiveRiseFrames = 0;
        }

        synchronized void onPlaybackStarted() {
            riseStartMs = -1L;
            consecutiveRiseFrames = 0;
        }

        synchronized float ambientFloor() {
            return ambientFloor;
        }

        synchronized LevelOutcome onLevelSample(float rawLevel, long timestampMs, boolean alphaSpeaking) {
            float clamped = Float.isFinite(rawLevel) ? Math.max(0f, Math.min(1f, rawLevel)) : 0f;
            if (!initialized) {
                ambientFloor = Math.min(clamped, 0.72f);
                initialized = true;
            }

            float bargeThreshold = Math.max(
                MIN_ABSOLUTE_BARGE_IN_LEVEL,
                Math.min(0.94f, Math.max(ambientFloor + MIN_RISE_ABOVE_FLOOR, ambientFloor * MIN_RATIO_OVER_FLOOR))
            );
            boolean aboveFloor = clamped >= bargeThreshold;

            boolean triggerBargeIn = false;
            if (alphaSpeaking) {
                if (aboveFloor) {
                    if (riseStartMs < 0L) {
                        riseStartMs = timestampMs;
                        consecutiveRiseFrames = 1;
                    } else {
                        consecutiveRiseFrames++;
                    }
                    long elapsed = Math.max(0L, timestampMs - riseStartMs);
                    if (consecutiveRiseFrames >= MIN_BARGE_IN_FRAMES && elapsed >= BARGE_IN_DEBOUNCE_MS) {
                        triggerBargeIn = true;
                        riseStartMs = -1L;
                        consecutiveRiseFrames = 0;
                    }
                } else {
                    riseStartMs = -1L;
                    consecutiveRiseFrames = 0;
                    float alpha = clamped < ambientFloor ? FLOOR_EMA_DOWNWARD : FLOOR_EMA_SPEAKING;
                    ambientFloor = clampUnit(ambientFloor + alpha * (clamped - ambientFloor));
                }
            } else {
                riseStartMs = -1L;
                consecutiveRiseFrames = 0;
                if (!aboveFloor) {
                    float alpha = clamped < ambientFloor ? FLOOR_EMA_DOWNWARD : FLOOR_EMA_IDLE;
                    ambientFloor = clampUnit(ambientFloor + alpha * (clamped - ambientFloor));
                }
            }

            float headroom = Math.max(0.15f, 1.0f - ambientFloor);
            float displayLevel = clampUnit((clamped - ambientFloor) / headroom);
            return new LevelOutcome(displayLevel, ambientFloor, triggerBargeIn);
        }

        boolean shouldAcceptTranscriptBargeIn(String text, float lastDisplayLevel) {
            if (text == null) return false;
            String trimmed = text.trim();
            if (trimmed.length() < 3) return false;
            int letters = 0;
            for (int i = 0; i < trimmed.length(); i++) {
                if (Character.isLetterOrDigit(trimmed.charAt(i))) {
                    letters++;
                }
            }
            if (letters < 3) return false;
            return lastDisplayLevel >= 0.18f || trimmed.indexOf(' ') > 0;
        }

        private static float clampUnit(float value) {
            return Math.max(0f, Math.min(1f, value));
        }
    }
}

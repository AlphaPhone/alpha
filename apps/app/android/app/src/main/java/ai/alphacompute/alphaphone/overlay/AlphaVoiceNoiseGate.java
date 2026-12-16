package ai.alphacompute.alphaphone.overlay;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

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
        static final float MIN_ABSOLUTE_BARGE_IN_LEVEL = 0.09f;
        static final float MIN_RISE_ABOVE_FLOOR = 0.06f;
        static final float MIN_RATIO_OVER_FLOOR = 1.38f;
        static final long BARGE_IN_DEBOUNCE_MS = 240L;
        static final int MIN_BARGE_IN_FRAMES = 4;
        static final long PLAYBACK_WARMUP_MS = 180L;

        private static final float FLOOR_EMA_IDLE = 0.15f;
        private static final float FLOOR_EMA_SPEAKING = 0.12f;
        private static final float FLOOR_EMA_DOWNWARD = 0.25f;
        private static final int MAX_REFERENCE_WORDS = 400;
        private static final int MAX_HEARD_WORDS = 60;
        private static final int ECHO_RUN = 3;
        private static final double ECHO_SHARE = 0.6d;
        private static final Set<String> INTERRUPT_WORDS = Set.of(
            "no", "stop", "wait", "pause", "quiet", "cancel", "hold", "alpha", "hey"
        );
        private static final Set<String> FILLER_WORDS = Set.of(
            "uh", "um", "er", "ah", "hmm", "hm", "mm", "mhm", "uhh", "umm"
        );

        record LevelOutcome(
            float normalizedDisplayLevel,
            float ambientFloor,
            boolean shouldBargeIn
        ) {}

        private float ambientFloor = 0.08f;
        private boolean initialized;
        private long playbackStartMs = -1L;
        private long riseStartMs = -1L;
        private int consecutiveRiseFrames;
        private List<String> spokenWords = List.of();

        synchronized void reset() {
            ambientFloor = 0.08f;
            initialized = false;
            playbackStartMs = -1L;
            riseStartMs = -1L;
            consecutiveRiseFrames = 0;
            spokenWords = List.of();
        }

        synchronized void onPlaybackStarted() {
            playbackStartMs = -1L;
            riseStartMs = -1L;
            consecutiveRiseFrames = 0;
        }

        synchronized void recordSpokenText(String text) {
            List<String> tokens = tokenize(text);
            if (tokens.isEmpty()) return;
            List<String> combined = new ArrayList<>(spokenWords.size() + tokens.size());
            combined.addAll(spokenWords);
            combined.addAll(tokens);
            int overflow = combined.size() - MAX_REFERENCE_WORDS;
            spokenWords = overflow > 0
                ? List.copyOf(combined.subList(overflow, combined.size()))
                : List.copyOf(combined);
        }

        synchronized void clearSpokenText() {
            spokenWords = List.of();
            playbackStartMs = -1L;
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
                if (playbackStartMs < 0L) {
                    playbackStartMs = timestampMs;
                }
                boolean inWarmup = Math.max(0L, timestampMs - playbackStartMs) < PLAYBACK_WARMUP_MS;
                if (aboveFloor && !inWarmup) {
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
                playbackStartMs = -1L;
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

        synchronized boolean shouldAcceptTranscriptBargeIn(String text, float lastDisplayLevel) {
            List<String> tokens = tokenize(text);
            if (tokens.isEmpty()) return false;
            List<String> heard = new ArrayList<>(Math.min(tokens.size(), MAX_HEARD_WORDS));
            for (int i = 0; i < tokens.size() && heard.size() < MAX_HEARD_WORDS; i++) {
                String word = tokens.get(i);
                if (!FILLER_WORDS.contains(word)) {
                    heard.add(word);
                }
            }
            if (heard.isEmpty()) return false;
            if (heard.size() == 1) {
                String single = heard.get(0);
                if (INTERRUPT_WORDS.contains(single)) return true;
                if (containsPhrase(heard, spokenWords, false)) return false;
                return single.length() >= 3 && lastDisplayLevel >= 0.18f;
            }
            if (heard.size() == 2) {
                return !containsPhrase(heard, spokenWords, true);
            }
            boolean isEcho = longestRun(heard, spokenWords) >= ECHO_RUN
                && inOrder(heard, spokenWords) >= (int) Math.ceil(heard.size() * ECHO_SHARE);
            return !isEcho;
        }

        private static List<String> tokenize(String text) {
            if (text == null || text.isBlank()) return List.of();
            String lower = text.toLowerCase(Locale.ROOT);
            List<String> words = new ArrayList<>();
            StringBuilder current = new StringBuilder();
            for (int i = 0; i < lower.length(); i++) {
                char c = lower.charAt(i);
                if (Character.isLetterOrDigit(c)) {
                    current.append(c);
                } else if ((c == '\'' || c == '\u2019' || c == '-') && current.length() > 0
                    && i + 1 < lower.length() && Character.isLetterOrDigit(lower.charAt(i + 1))) {
                    current.append(c == '\u2019' ? '\'' : c);
                } else if (current.length() > 0) {
                    words.add(current.toString());
                    current.setLength(0);
                }
            }
            if (current.length() > 0) {
                words.add(current.toString());
            }
            return words;
        }

        private static boolean containsPhrase(List<String> heard, List<String> said, boolean fuzzy) {
            if (heard.isEmpty() || heard.size() > said.size()) return false;
            for (int i = 0; i <= said.size() - heard.size(); i++) {
                boolean match = true;
                for (int j = 0; j < heard.size(); j++) {
                    String h = heard.get(j);
                    String s = said.get(i + j);
                    if (fuzzy ? !wordsMatch(h, s) : !h.equals(s)) {
                        match = false;
                        break;
                    }
                }
                if (match) return true;
            }
            return false;
        }

        private static boolean wordsMatch(String heard, String said) {
            if (heard.equals(said)) return true;
            if (heard.length() < 3 || said.length() < 3 || heard.charAt(0) != said.charAt(0)) return false;
            if (heard.length() == 3 && said.length() == 3) {
                return heard.charAt(2) == said.charAt(2) && editDistanceWithin(heard, said, 1);
            }
            return editDistanceWithin(heard, said, Math.min(heard.length(), said.length()) >= 6 ? 2 : 1);
        }

        private static boolean editDistanceWithin(String a, String b, int max) {
            if (Math.abs(a.length() - b.length()) > max) return false;
            int[] prev = new int[b.length() + 1];
            for (int j = 0; j <= b.length(); j++) prev[j] = j;
            for (int i = 1; i <= a.length(); i++) {
                int[] curr = new int[b.length() + 1];
                curr[0] = i;
                int rowMin = i;
                for (int j = 1; j <= b.length(); j++) {
                    int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                    int best = Math.min(Math.min(prev[j] + 1, curr[j - 1] + 1), prev[j - 1] + cost);
                    curr[j] = best;
                    if (best < rowMin) rowMin = best;
                }
                if (rowMin > max) return false;
                prev = curr;
            }
            return prev[b.length()] <= max;
        }

        private static int inOrder(List<String> heard, List<String> said) {
            if (heard.isEmpty() || said.isEmpty()) return 0;
            int[] row = new int[said.size() + 1];
            for (String word : heard) {
                int[] next = new int[said.size() + 1];
                for (int j = 1; j <= said.size(); j++) {
                    next[j] = wordsMatch(word, said.get(j - 1))
                        ? row[j - 1] + 1
                        : Math.max(row[j], next[j - 1]);
                }
                row = next;
            }
            return row[said.size()];
        }

        private static int longestRun(List<String> heard, List<String> said) {
            if (heard.isEmpty() || said.isEmpty()) return 0;
            int best = 0;
            int[] row = new int[said.size() + 1];
            for (String word : heard) {
                int[] next = new int[said.size() + 1];
                for (int j = 1; j <= said.size(); j++) {
                    if (!wordsMatch(word, said.get(j - 1))) continue;
                    next[j] = row[j - 1] + 1;
                    if (next[j] > best) best = next[j];
                }
                row = next;
            }
            return best;
        }

        private static float clampUnit(float value) {
            return Math.max(0f, Math.min(1f, value));
        }
    }
}

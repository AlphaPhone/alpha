package ai.alphacompute.os.overlay.voice

/**
 * Adaptive ambient dB noise-floor and debounced barge-in guard for native Compose voice capture.
 * Prevents sustained room noise or brief transient clicks from pegging the waveform or interrupting
 * spoken replies mid-sentence while preserving deliberate user speech barge-in.
 */
class VoiceNoiseFloorGuard(
    private val bargeInRiseDb: Float = DEFAULT_BARGE_IN_RISE_DB,
    private val bargeInDebounceMs: Long = DEFAULT_BARGE_IN_DEBOUNCE_MS,
    private val minBargeInFrames: Int = DEFAULT_MIN_BARGE_IN_FRAMES,
) {
    data class SampleDecision(
        val adjustedLevel: Float,
        val ambientFloorDb: Float,
        val speechAboveFloor: Boolean,
        val shouldBargeIn: Boolean,
    )

    private var ambientFloorDb: Float = INITIAL_FLOOR_DB
    private var initialized: Boolean = false
    private var riseStartMs: Long = -1L
    private var consecutiveRiseFrames: Int = 0

    fun reset() {
        ambientFloorDb = INITIAL_FLOOR_DB
        initialized = false
        riseStartMs = -1L
        consecutiveRiseFrames = 0
    }

    fun currentFloorDb(): Float = ambientFloorDb

    fun onRmsSample(
        rmsdB: Float,
        timestampMs: Long,
        alphaSpeaking: Boolean,
    ): SampleDecision {
        val safeDb = if (rmsdB.isFinite()) rmsdB.coerceIn(MIN_DB, MAX_DB) else MIN_DB
        if (!initialized) {
            ambientFloorDb = safeDb.coerceIn(MIN_DB, MAX_INITIAL_FLOOR_DB)
            initialized = true
        }

        val requiredRise = if (alphaSpeaking) bargeInRiseDb else SPEECH_RISE_DB
        val aboveFloor = (safeDb - ambientFloorDb) >= requiredRise && safeDb >= MIN_ABSOLUTE_SPEECH_DB
        var triggerBargeIn = false

        if (alphaSpeaking) {
            if (aboveFloor) {
                if (riseStartMs < 0L) {
                    riseStartMs = timestampMs
                    consecutiveRiseFrames = 1
                } else {
                    consecutiveRiseFrames++
                }
                val elapsed = (timestampMs - riseStartMs).coerceAtLeast(0L)
                if (consecutiveRiseFrames >= minBargeInFrames && elapsed >= bargeInDebounceMs) {
                    triggerBargeIn = true
                    riseStartMs = -1L
                    consecutiveRiseFrames = 0
                }
            } else {
                riseStartMs = -1L
                consecutiveRiseFrames = 0
                val alpha = if (safeDb < ambientFloorDb) FLOOR_EMA_DOWN else FLOOR_EMA_UP
                ambientFloorDb = (ambientFloorDb + alpha * (safeDb - ambientFloorDb)).coerceIn(MIN_DB, MAX_FLOOR_DB)
            }
        } else {
            riseStartMs = -1L
            consecutiveRiseFrames = 0
            if (!aboveFloor) {
                val alpha = if (safeDb < ambientFloorDb) FLOOR_EMA_DOWN else FLOOR_EMA_UP
                ambientFloorDb = (ambientFloorDb + alpha * (safeDb - ambientFloorDb)).coerceIn(MIN_DB, MAX_FLOOR_DB)
            }
        }

        val adjustedLevel = ((safeDb - ambientFloorDb) / DYNAMIC_RANGE_DB).coerceIn(0f, 1f)
        return SampleDecision(
            adjustedLevel = adjustedLevel,
            ambientFloorDb = ambientFloorDb,
            speechAboveFloor = aboveFloor,
            shouldBargeIn = triggerBargeIn,
        )
    }

    companion object {
        const val DEFAULT_BARGE_IN_RISE_DB: Float = 7.5f
        const val DEFAULT_BARGE_IN_DEBOUNCE_MS: Long = 320L
        const val DEFAULT_MIN_BARGE_IN_FRAMES: Int = 4
        private const val SPEECH_RISE_DB: Float = 4.5f
        private const val INITIAL_FLOOR_DB: Float = -2f
        private const val MIN_DB: Float = -10f
        private const val MAX_DB: Float = 20f
        private const val MAX_INITIAL_FLOOR_DB: Float = 10f
        private const val MAX_FLOOR_DB: Float = 12f
        private const val MIN_ABSOLUTE_SPEECH_DB: Float = 1.5f
        private const val DYNAMIC_RANGE_DB: Float = 12f
        private const val FLOOR_EMA_UP: Float = 0.14f
        private const val FLOOR_EMA_DOWN: Float = 0.25f
    }
}

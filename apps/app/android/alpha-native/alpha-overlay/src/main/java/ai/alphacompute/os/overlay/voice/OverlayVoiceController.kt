package ai.alphacompute.os.overlay.voice

import ai.alphacompute.nativeapp.common.ipc.VoiceFinalizer
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import ai.alphacompute.os.overlay.model.OverlayVoiceUiPhase
import java.util.Locale

/** Voice capture lifecycle phase for the Ask Alpha orb & mic button. */
enum class VoiceCapturePhase {
    IDLE,
    LISTENING_SYSTEM,
    PAUSED,
    PROCESSING,
    UNAVAILABLE,
}

/**
 * Pure-Kotlin voice capture state enforcing Alpha OS anti-slop rules:
 * intentionally carries NO user-facing error banner string so error clutter can never
 * render near the Ask Alpha composer.
 */
data class VoiceCaptureState(
    val phase: VoiceCapturePhase = VoiceCapturePhase.IDLE,
    val partialTranscript: String = "",
    val lastCompletedTranscript: String = "",
    val usesSystemRecognizer: Boolean = false,
    val voiceLevel: Float = 0f,
) {
    val isActive: Boolean
        get() = phase == VoiceCapturePhase.LISTENING_SYSTEM ||
            phase == VoiceCapturePhase.PROCESSING

    val handoffTranscript: String?
        get() = partialTranscript.trim().takeIf { isActive && usesSystemRecognizer }

    val isPaused: Boolean
        get() = phase == VoiceCapturePhase.PAUSED

    fun toUiPhase(): OverlayVoiceUiPhase = when (phase) {
        VoiceCapturePhase.IDLE, VoiceCapturePhase.UNAVAILABLE -> OverlayVoiceUiPhase.IDLE
        VoiceCapturePhase.LISTENING_SYSTEM -> OverlayVoiceUiPhase.LISTENING
        VoiceCapturePhase.PAUSED -> OverlayVoiceUiPhase.PAUSED
        VoiceCapturePhase.PROCESSING -> OverlayVoiceUiPhase.TRANSCRIBING
    }
}

/** Deterministic pure reducer for voice capture transitions, tested directly on the JVM. */
object VoiceCaptureReducer {

    fun normalizeRmsDb(rmsdB: Float): Float {
        if (!rmsdB.isFinite()) return 0f
        return ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
    }

    fun onMicToggle(
        state: VoiceCaptureState,
        speechAvailable: Boolean,
        hasAudioPermission: Boolean,
    ): VoiceCaptureState {
        if (state.isActive) {
            return state.copy(
                phase = VoiceCapturePhase.IDLE,
                partialTranscript = "",
                usesSystemRecognizer = false,
                voiceLevel = 0f,
            )
        }
        return if (speechAvailable && hasAudioPermission) {
            state.copy(
                lastCompletedTranscript = "",
                phase = VoiceCapturePhase.LISTENING_SYSTEM,
                partialTranscript = "",
                usesSystemRecognizer = true,
                voiceLevel = 0.25f,
            )
        } else {
            VoiceCaptureState(phase = VoiceCapturePhase.UNAVAILABLE)
        }
    }

    fun onPause(state: VoiceCaptureState): VoiceCaptureState {
        if (!state.isActive) return state
        return state.copy(
            phase = VoiceCapturePhase.PAUSED,
            partialTranscript = "",
            usesSystemRecognizer = false,
            voiceLevel = 0f,
        )
    }

    fun onResume(
        state: VoiceCaptureState,
        speechAvailable: Boolean,
        hasAudioPermission: Boolean,
    ): VoiceCaptureState {
        if (state.phase != VoiceCapturePhase.PAUSED) return state
        return if (speechAvailable && hasAudioPermission) {
            state.copy(
                lastCompletedTranscript = "",
                phase = VoiceCapturePhase.LISTENING_SYSTEM,
                usesSystemRecognizer = true,
                voiceLevel = 0.25f,
            )
        } else {
            VoiceCaptureState(phase = VoiceCapturePhase.UNAVAILABLE)
        }
    }

    fun onVoiceLevel(state: VoiceCaptureState, rmsdB: Float): VoiceCaptureState {
        if (!state.isActive) return state
        return state.copy(voiceLevel = normalizeRmsDb(rmsdB))
    }

    fun onNormalizedVoiceLevel(state: VoiceCaptureState, normalizedLevel: Float): VoiceCaptureState {
        if (!state.isActive) return state
        val safe = if (normalizedLevel.isFinite()) normalizedLevel.coerceIn(0f, 1f) else 0f
        return state.copy(voiceLevel = safe)
    }

    fun onEndOfSpeech(state: VoiceCaptureState): VoiceCaptureState =
        if (state.phase == VoiceCapturePhase.LISTENING_SYSTEM) {
            state.copy(phase = VoiceCapturePhase.PROCESSING, voiceLevel = 0f)
        } else {
            state
        }

    fun onPartialTranscript(state: VoiceCaptureState, rawPartial: String): VoiceCaptureState {
        if (!state.isActive) return state
        return state.copy(partialTranscript = rawPartial.trim())
    }

    fun onFinalTranscript(state: VoiceCaptureState, rawFinal: String): VoiceCaptureState {
        if (!state.isActive || !state.usesSystemRecognizer) return state
        return state.copy(
            phase = VoiceCapturePhase.IDLE,
            partialTranscript = "",
            lastCompletedTranscript = rawFinal.trim(),
            usesSystemRecognizer = false,
            voiceLevel = 0f,
        )
    }

    /** Settles silently to [VoiceCapturePhase.IDLE] with zero composer error text. */
    fun onStopOrError(state: VoiceCaptureState): VoiceCaptureState = state.copy(
        phase = VoiceCapturePhase.IDLE,
        partialTranscript = "",
        usesSystemRecognizer = false,
        voiceLevel = 0f,
    )
}

/**
 * Real Android `SpeechRecognizer` controller wired to the Ask Alpha mic orb.
 * Strictly guards `RECORD_AUDIO` permission and recognizer availability, falling back
 * gracefully with zero error banners or crashes when unavailable on stock AOSP images.
 */
class OverlayVoiceController(
    context: Context,
    private val onStateChanged: (VoiceCaptureState) -> Unit,
    private val onFinalTranscript: (String) -> Unit,
    private val onBargeIn: () -> Unit = {},
) {
    private val appContext: Context = context.applicationContext
    private val noiseFloorGuard = VoiceNoiseFloorGuard()
    private var recognizer: SpeechRecognizer? = null
    private var finalizer: VoiceFinalizer? = null
    private var outgoing: VoiceFinalizer.Ticket? = null
    private var currentState: VoiceCaptureState = VoiceCaptureState()
    @Volatile
    private var alphaSpeaking: Boolean = false

    fun setAlphaSpeaking(speaking: Boolean) {
        alphaSpeaking = speaking
    }

    internal val capturePhase: VoiceCapturePhase get() = currentState.phase
    internal val captureVisit: Any? get() = finalizer ?: currentState.takeIf { it.isPaused }
    // spec/app/voice/index.md, "Story: Go where the conversation takes me"
    internal val hasHandoff: Boolean get() = outgoing?.isPending == true

    fun handoffTranscript(): String? =
        currentState.handoffTranscript?.takeIf { recognizer != null && hasRecordAudioPermission() }

    fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun isSystemSpeechAvailable(): Boolean = runCatching {
        SpeechRecognizer.isRecognitionAvailable(appContext)
    }.getOrDefault(false)

    /** Toggles real Android speech recognition, or falls back gracefully when unavailable. */
    fun toggle(): VoiceCaptureState {
        val next = VoiceCaptureReducer.onMicToggle(
            state = currentState,
            speechAvailable = isSystemSpeechAvailable(),
            hasAudioPermission = hasRecordAudioPermission(),
        )
        currentState = next
        onStateChanged(next)

        when (next.phase) {
            VoiceCapturePhase.LISTENING_SYSTEM -> {
                noiseFloorGuard.reset()
                startSystemRecognition()
            }
            VoiceCapturePhase.IDLE, VoiceCapturePhase.PAUSED -> {
                noiseFloorGuard.reset()
                stopSystemRecognition()
            }
            VoiceCapturePhase.UNAVAILABLE, VoiceCapturePhase.PROCESSING -> Unit
        }
        return currentState
    }

    /** Pauses active capture cleanly into the OG voice-paused state. */
    fun pause(): VoiceCaptureState {
        noiseFloorGuard.reset()
        stopSystemRecognition()
        currentState = VoiceCaptureReducer.onPause(currentState)
        onStateChanged(currentState)
        return currentState
    }

    /** Resumes capture directly from the OG voice-paused state. */
    fun resume(): VoiceCaptureState {
        val next = VoiceCaptureReducer.onResume(
            state = currentState,
            speechAvailable = isSystemSpeechAvailable(),
            hasAudioPermission = hasRecordAudioPermission(),
        )
        currentState = next
        onStateChanged(next)
        if (next.phase == VoiceCapturePhase.LISTENING_SYSTEM) {
            noiseFloorGuard.reset()
            startSystemRecognition()
        }
        return currentState
    }

    /** Explicitly starts real system recognition after runtime `RECORD_AUDIO` grant. */
    fun startIfPermitted(): VoiceCaptureState {
        if (currentState.isActive) return currentState
        return toggle()
    }

    /** Stops any active capture without emitting status/error clutter. */
    fun stop() {
        noiseFloorGuard.reset()
        stopSystemRecognition()
        currentState = VoiceCaptureReducer.onStopOrError(currentState)
        onStateChanged(currentState)
    }

    /** Releases the underlying Android `SpeechRecognizer` cleanly on Activity destroy. */
    fun release() {
        outgoing?.releaseHost()
        outgoing = null
        stopSystemRecognition()
        currentState = VoiceCaptureState()
    }

    private fun startSystemRecognition() {
        stopSystemRecognition()
        try {
            val speech = SpeechRecognizer.createSpeechRecognizer(appContext)
            recognizer = speech
            val capture = VoiceFinalizer(speech, listenerFor(speech))
            finalizer = capture
            speech.setRecognitionListener(capture)
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
            }
            speech.startListening(intent)
        } catch (_: RuntimeException) {
            stopSystemRecognition()
            currentState = VoiceCaptureState(phase = VoiceCapturePhase.UNAVAILABLE)
            onStateChanged(currentState)
        }
    }

    fun finishForHandoff(onUnclaimed: (String?) -> Unit): VoiceFinalizer.Ticket? {
        val capture = finalizer ?: return null
        finalizer = null
        recognizer = null
        noiseFloorGuard.reset()
        currentState = VoiceCaptureReducer.onStopOrError(currentState)
        onStateChanged(currentState)
        return capture.detach { words -> onUnclaimed(words) }.also { outgoing = it }
    }

    private fun stopSystemRecognition() {
        outgoing?.discard()
        outgoing = null
        finalizer = null
        val active = recognizer ?: return
        recognizer = null
        runCatching { active.cancel() }
        runCatching { active.destroy() }
    }

    private fun listenerFor(capture: SpeechRecognizer) = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = Unit

        override fun onBeginningOfSpeech() = Unit

        override fun onRmsChanged(rmsdB: Float) {
            if (recognizer !== capture) return
            val decision = noiseFloorGuard.onRmsSample(
                rmsdB = rmsdB,
                timestampMs = SystemClock.elapsedRealtime(),
                alphaSpeaking = alphaSpeaking,
            )
            currentState = VoiceCaptureReducer.onNormalizedVoiceLevel(currentState, decision.adjustedLevel)
            onStateChanged(currentState)
            if (alphaSpeaking && decision.shouldBargeIn) {
                onBargeIn()
            }
        }

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            if (recognizer !== capture) return
            currentState = VoiceCaptureReducer.onEndOfSpeech(currentState)
            onStateChanged(currentState)
        }

        override fun onError(error: Int) {
            if (recognizer !== capture) return
            stopSystemRecognition()
            currentState = VoiceCaptureReducer.onStopOrError(currentState)
            onStateChanged(currentState)
        }

        override fun onResults(results: Bundle?) {
            if (recognizer !== capture) return
            stopSystemRecognition()
            val transcript = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            currentState = VoiceCaptureReducer.onFinalTranscript(currentState, transcript)
            onStateChanged(currentState)
            val delivered = currentState.lastCompletedTranscript
            if (delivered.isNotEmpty()) {
                onFinalTranscript(delivered)
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (recognizer !== capture) return
            val partial = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (partial.isNotEmpty()) {
                currentState = VoiceCaptureReducer.onPartialTranscript(currentState, partial)
                onStateChanged(currentState)
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }
}

package ai.alphacompute.os.overlay.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import ai.alphacompute.os.overlay.model.AntiSlopPolicy
import java.util.Locale

/** Voice capture lifecycle phase for the Ask Alpha orb & mic button. */
enum class VoiceCapturePhase {
    IDLE,
    LISTENING_SYSTEM,
    PROCESSING,
    LISTENING_FALLBACK,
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
) {
    val isActive: Boolean
        get() = phase == VoiceCapturePhase.LISTENING_SYSTEM ||
            phase == VoiceCapturePhase.PROCESSING ||
            phase == VoiceCapturePhase.LISTENING_FALLBACK
}

/** Deterministic pure reducer for voice capture transitions, tested directly on the JVM. */
object VoiceCaptureReducer {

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
            )
        }
        return if (speechAvailable && hasAudioPermission) {
            state.copy(
                phase = VoiceCapturePhase.LISTENING_SYSTEM,
                partialTranscript = "",
                usesSystemRecognizer = true,
            )
        } else {
            state.copy(
                phase = VoiceCapturePhase.LISTENING_FALLBACK,
                partialTranscript = "",
                usesSystemRecognizer = false,
            )
        }
    }

    fun onEndOfSpeech(state: VoiceCaptureState): VoiceCaptureState =
        if (state.phase == VoiceCapturePhase.LISTENING_SYSTEM) {
            state.copy(phase = VoiceCapturePhase.PROCESSING)
        } else {
            state
        }

    fun onPartialTranscript(state: VoiceCaptureState, rawPartial: String): VoiceCaptureState {
        if (!state.isActive) return state
        return state.copy(partialTranscript = rawPartial.trim())
    }

    fun onFinalTranscript(state: VoiceCaptureState, rawFinal: String): VoiceCaptureState {
        val cleaned = AntiSlopPolicy.stripCannedAckPrefix(rawFinal).trim()
        return state.copy(
            phase = VoiceCapturePhase.IDLE,
            partialTranscript = "",
            lastCompletedTranscript = cleaned.ifEmpty { rawFinal.trim() },
            usesSystemRecognizer = false,
        )
    }

    /** Settles silently to [VoiceCapturePhase.IDLE] with zero composer error text. */
    fun onStopOrError(state: VoiceCaptureState): VoiceCaptureState = state.copy(
        phase = VoiceCapturePhase.IDLE,
        partialTranscript = "",
        usesSystemRecognizer = false,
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
    private val onPartialTranscript: (String) -> Unit,
    private val onFinalTranscript: (String) -> Unit,
) {
    private val appContext: Context = context.applicationContext
    private var recognizer: SpeechRecognizer? = null
    private var currentState: VoiceCaptureState = VoiceCaptureState()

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
            VoiceCapturePhase.LISTENING_SYSTEM -> startSystemRecognition()
            VoiceCapturePhase.IDLE -> stopSystemRecognition()
            VoiceCapturePhase.LISTENING_FALLBACK, VoiceCapturePhase.PROCESSING -> Unit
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
        stopSystemRecognition()
        currentState = VoiceCaptureReducer.onStopOrError(currentState)
        onStateChanged(currentState)
    }

    /** Releases the underlying Android `SpeechRecognizer` cleanly on Activity destroy. */
    fun release() {
        val active = recognizer
        recognizer = null
        if (active != null) {
            runCatching { active.cancel() }
            runCatching { active.destroy() }
        }
        currentState = VoiceCaptureReducer.onStopOrError(currentState)
    }

    private fun startSystemRecognition() {
        try {
            val speech = recognizer ?: SpeechRecognizer.createSpeechRecognizer(appContext).also {
                it.setRecognitionListener(listener)
                recognizer = it
            }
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
        } catch (_: SecurityException) {
            fallbackToQuietOrb()
        } catch (_: RuntimeException) {
            fallbackToQuietOrb()
        }
    }

    private fun stopSystemRecognition() {
        val active = recognizer ?: return
        runCatching { active.stopListening() }
        runCatching { active.cancel() }
    }

    private fun fallbackToQuietOrb() {
        currentState = currentState.copy(
            phase = VoiceCapturePhase.LISTENING_FALLBACK,
            usesSystemRecognizer = false,
        )
        onStateChanged(currentState)
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = Unit

        override fun onBeginningOfSpeech() = Unit

        override fun onRmsChanged(rmsdB: Float) = Unit

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            currentState = VoiceCaptureReducer.onEndOfSpeech(currentState)
            onStateChanged(currentState)
        }

        override fun onError(error: Int) {
            currentState = VoiceCaptureReducer.onStopOrError(currentState)
            onStateChanged(currentState)
        }

        override fun onResults(results: Bundle?) {
            val transcript = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            currentState = VoiceCaptureReducer.onFinalTranscript(currentState, transcript)
            onStateChanged(currentState)
            if (transcript.isNotEmpty()) {
                onFinalTranscript(transcript)
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val partial = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (partial.isNotEmpty()) {
                currentState = VoiceCaptureReducer.onPartialTranscript(currentState, partial)
                onStateChanged(currentState)
                onPartialTranscript(partial)
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }
}

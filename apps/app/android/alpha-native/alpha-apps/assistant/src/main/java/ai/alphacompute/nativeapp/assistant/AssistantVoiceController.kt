package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.ipc.SpeechOutput
import ai.alphacompute.nativeapp.common.ipc.VoiceFinalizer
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import java.util.Locale

enum class VoiceCaptureMode {
    IDLE,
    STOPPED,
    PREPARING,
    LISTENING_SPEECH_API,
    MANUAL_FALLBACK,
    MANUAL_INPUT_ONLY,
}

internal class VoiceCaptureHistory {
    private var captureAttempted = false

    fun recordAttempt() {
        captureAttempted = true
    }

    fun preflightRefusal() =
        if (captureAttempted) VoiceCaptureMode.MANUAL_FALLBACK else VoiceCaptureMode.MANUAL_INPUT_ONLY
}

enum class VoiceUiPhase {
    IDLE,
    STARTING,
    LISTENING,
    TRANSCRIBING,
    THINKING,
    SPEAKING,
    MUTED;

    internal val microphoneHeld: Boolean
        get() = this == TRANSCRIBING || this == THINKING || this == SPEAKING
}

interface AssistantVoiceBridge {
    val hasPendingCapture: Boolean get() = false
    fun hasMicPermission(): Boolean
    fun isRecognizerAvailable(): Boolean
    fun beginCapture(
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onEnded: () -> Unit,
    ): VoiceCaptureMode
    fun beginCaptureWithLevel(
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onEnded: () -> Unit,
        onRmsLevel: (Float) -> Unit,
        onReady: () -> Unit = {},
        onAudioEnded: () -> Unit = {},
    ): VoiceCaptureMode = beginCapture(onPartial, onFinal, onEnded)
    fun endCapture()
    fun finishForHandoff(onUnclaimed: (String?) -> Unit): VoiceFinalizer.Ticket? {
        endCapture()
        return null
    }
    fun release()
}

class NoOpVoiceBridge : AssistantVoiceBridge {
    override fun hasMicPermission(): Boolean = false
    override fun isRecognizerAvailable(): Boolean = false
    override fun beginCapture(
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onEnded: () -> Unit,
    ): VoiceCaptureMode = VoiceCaptureMode.MANUAL_INPUT_ONLY
    override fun endCapture() = Unit
    override fun release() = Unit
}

class NoOpSpeechOutput : SpeechOutput {
    override fun speak(
        utteranceId: String,
        text: String,
        onDone: () -> Unit,
        onError: () -> Unit,
    ) = Unit
    override fun stop() = true
    override fun release() = Unit
}

/**
 * Production Android `SpeechRecognizer` mic capture hook with clean fallback when
 * `RECORD_AUDIO` is ungranted or no recognition service is present on the emulator.
 */
class AndroidSpeechVoiceBridge(private val context: Context) : AssistantVoiceBridge {
    private companion object {
        val captureHistory = VoiceCaptureHistory()
    }

    private val appContext = context.applicationContext
    private var recognizer: SpeechRecognizer? = null
    private var finalizer: VoiceFinalizer? = null
    private var outgoing: VoiceFinalizer.Ticket? = null

    override val hasPendingCapture: Boolean get() = recognizer != null && finalizer != null

    override fun hasMicPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
    }

    override fun isRecognizerAvailable(): Boolean {
        return runCatching { SpeechRecognizer.isRecognitionAvailable(appContext) }.getOrDefault(false)
    }

    override fun beginCapture(
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onEnded: () -> Unit,
    ): VoiceCaptureMode = beginCaptureWithLevel(
        onPartial = onPartial,
        onFinal = onFinal,
        onEnded = onEnded,
        onRmsLevel = {},
    )

    override fun beginCaptureWithLevel(
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onEnded: () -> Unit,
        onRmsLevel: (Float) -> Unit,
        onReady: () -> Unit,
        onAudioEnded: () -> Unit,
    ): VoiceCaptureMode {
        endCapture()
        if (!hasMicPermission() || !isRecognizerAvailable()) {
            return captureHistory.preflightRefusal()
        }
        captureHistory.recordAttempt()
        val active = runCatching {
            val instance = SpeechRecognizer.createSpeechRecognizer(appContext)
            recognizer = instance
            val capture = VoiceFinalizer(
                instance,
                SpeechResultAdapter(
                    onReady = { if (recognizer === instance) onReady() },
                    onAudioEnded = { if (recognizer === instance) onAudioEnded() },
                    onPartial = { if (recognizer === instance) onPartial(it) },
                    onFinal = {
                        if (recognizer === instance) {
                            endCapture()
                            onFinal(it)
                        }
                    },
                    onEnded = {
                        if (recognizer === instance) {
                            endCapture()
                            onEnded()
                        }
                    },
                    onRmsLevel = { if (recognizer === instance) onRmsLevel(it) },
                ),
            )
            finalizer = capture
            instance.setRecognitionListener(capture)
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            }
            instance.startListening(intent)
            true
        }.getOrElse {
            endCapture()
            false
        }

        return if (active) VoiceCaptureMode.PREPARING else VoiceCaptureMode.MANUAL_FALLBACK
    }

    override fun finishForHandoff(onUnclaimed: (String?) -> Unit): VoiceFinalizer.Ticket? {
        val capture = finalizer ?: return null
        recognizer = null
        finalizer = null
        return capture.detach { onUnclaimed(it) }.also { outgoing = it }
    }

    override fun endCapture() {
        outgoing?.close()
        outgoing = null
        finalizer = null
        val current = recognizer ?: return
        recognizer = null
        runCatching { current.cancel() }
        runCatching { current.destroy() }
    }

    override fun release() {
        outgoing?.releaseHost()
        outgoing = null
        endCapture()
    }
}

private class SpeechResultAdapter(
    private val onReady: () -> Unit,
    private val onAudioEnded: () -> Unit,
    private val onPartial: (String) -> Unit,
    private val onFinal: (String) -> Unit,
    private val onEnded: () -> Unit,
    private val onRmsLevel: (Float) -> Unit,
) : RecognitionListener {
    override fun onPartialResults(bundle: Bundle?) {
        val text = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
        if (!text.isNullOrBlank()) onPartial(text)
    }

    override fun onResults(bundle: Bundle?) {
        val text = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
        if (!text.isNullOrBlank()) onFinal(text) else onEnded()
    }

    override fun onError(errorCode: Int) {
        onRmsLevel(0f)
        onEnded()
    }

    override fun onReadyForSpeech(params: Bundle?) = onReady()
    override fun onBeginningOfSpeech() = onReady()
    override fun onRmsChanged(rmsdB: Float) {
        val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
        onRmsLevel(normalized)
    }
    override fun onBufferReceived(buffer: ByteArray?) = Unit
    override fun onEndOfSpeech() {
        onRmsLevel(0f)
        onAudioEnded()
    }
    override fun onEvent(eventType: Int, params: Bundle?) = Unit
}

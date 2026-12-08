package ai.alphacompute.nativeapp.assistant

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

interface AssistantVoiceBridge {
    fun hasMicPermission(): Boolean
    fun isRecognizerAvailable(): Boolean
    fun beginCapture(
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onEnded: () -> Unit,
    ): VoiceCaptureMode
    fun endCapture()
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
    ): VoiceCaptureMode {
        if (!hasMicPermission() || !isRecognizerAvailable()) {
            return captureHistory.preflightRefusal()
        }
        endCapture()
        if (recognizer != null) return VoiceCaptureMode.MANUAL_FALLBACK
        captureHistory.recordAttempt()
        val active = runCatching {
            val instance = SpeechRecognizer.createSpeechRecognizer(appContext)
            recognizer = instance
            instance.setRecognitionListener(
                SpeechResultAdapter(
                    onPartial = onPartial,
                    onFinal = onFinal,
                    onEnded = onEnded,
                ),
            )
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            }
            instance.startListening(intent)
            true
        }.getOrDefault(false)

        return if (active) VoiceCaptureMode.LISTENING_SPEECH_API else VoiceCaptureMode.MANUAL_FALLBACK
    }

    override fun endCapture() {
        val current = recognizer ?: return
        runCatching { current.stopListening() }
        runCatching { current.cancel() }
        if (runCatching { current.destroy() }.isSuccess) recognizer = null
    }

    override fun release() {
        endCapture()
    }
}

private class SpeechResultAdapter(
    private val onPartial: (String) -> Unit,
    private val onFinal: (String) -> Unit,
    private val onEnded: () -> Unit,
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
        onEnded()
    }

    override fun onReadyForSpeech(params: Bundle?) = Unit
    override fun onBeginningOfSpeech() = Unit
    override fun onRmsChanged(rmsdB: Float) = Unit
    override fun onBufferReceived(buffer: ByteArray?) = Unit
    override fun onEndOfSpeech() = Unit
    override fun onEvent(eventType: Int, params: Bundle?) = Unit
}

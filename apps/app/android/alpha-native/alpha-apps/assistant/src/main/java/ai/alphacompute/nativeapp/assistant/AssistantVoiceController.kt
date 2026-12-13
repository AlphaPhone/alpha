package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.ipc.VoiceFinalizer
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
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

interface AssistantSpeechOutput {
    fun speak(
        utteranceId: String,
        text: String,
        onDone: () -> Unit = {},
        onError: () -> Unit = {},
    )
    /** True only if no queued or playing speech can still be heard. */
    fun stop(): Boolean
    fun release()
}

class NoOpSpeechOutput : AssistantSpeechOutput {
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

class AndroidTextToSpeechOutput(context: Context, private val voiceAllowed: () -> Boolean) : AssistantSpeechOutput {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var engine: TextToSpeech? = null
    private var isReady = false
    private var isReleased = false
    private var pendingRequest: PendingSpeech? = null
    private var activeRequest: PendingSpeech? = null
    private var needsStop = false

    private data class PendingSpeech(
        val utteranceId: String,
        val text: String,
        val onDone: () -> Unit,
        val onError: () -> Unit,
    )

    init {
        prewarm()
    }

    fun prewarm() {
        if (isReleased || engine != null) return
        ensureEngineInitialized()
    }

    override fun speak(
        utteranceId: String,
        text: String,
        onDone: () -> Unit,
        onError: () -> Unit,
    ) {
        if (isReleased || needsStop) {
            onError()
            return
        }
        val cleanText = text.trim()
        if (cleanText.isEmpty()) {
            onDone()
            return
        }
        val request = PendingSpeech(utteranceId, cleanText, onDone, onError)
        val current = engine
        if (current != null && isReady) {
            dispatchSpeak(current, request)
            return
        }
        val superseded = pendingRequest
        pendingRequest = request
        superseded?.onError?.invoke()
        if (current == null && !ensureEngineInitialized()) {
            val failed = pendingRequest
            pendingRequest = null
            failed?.onError?.invoke()
        }
    }

    private fun ensureEngineInitialized(): Boolean {
        if (isReleased) return false
        if (engine != null) return true
        var created: TextToSpeech? = null
        created = runCatching {
            TextToSpeech(appContext) { status ->
                mainHandler.post {
                    val tts = created ?: return@post
                    if (isReleased) {
                        runCatching { tts.shutdown() }
                        return@post
                    }
                    if (status == TextToSpeech.SUCCESS) {
                        runCatching { tts.language = Locale.getDefault() }
                        tts.setOnUtteranceProgressListener(
                            object : UtteranceProgressListener() {
                                override fun onStart(id: String?) = Unit

                                private fun ended(id: String?, played: Boolean) {
                                    mainHandler.post report@{
                                        if (isReleased || engine !== tts) return@report
                                        val active = activeRequest ?: return@report
                                        if (active.utteranceId != id) return@report
                                        activeRequest = null
                                        if (played) active.onDone() else active.onError()
                                    }
                                }

                                override fun onDone(id: String?) = ended(id, true)

                                override fun onStop(id: String?, interrupted: Boolean) = ended(id, false)

                                @Suppress("OVERRIDE_DEPRECATION")
                                @Deprecated("Deprecated in Java")
                                override fun onError(id: String?) = ended(id, false)

                                override fun onError(id: String?, errorCode: Int) = ended(id, false)
                            },
                        )
                        isReady = true
                        val next = pendingRequest
                        pendingRequest = null
                        if (next != null) {
                            dispatchSpeak(tts, next)
                        }
                    } else {
                        if (engine === tts) {
                            engine = null
                        }
                        isReady = false
                        runCatching { tts.shutdown() }
                        val failed = pendingRequest
                        pendingRequest = null
                        failed?.onError?.invoke()
                    }
                }
            }
        }.getOrNull()
        if (created == null) {
            return false
        }
        engine = created
        return true
    }

    private fun dispatchSpeak(tts: TextToSpeech, request: PendingSpeech) {
        if (isReleased || tts !== engine || !voiceAllowed()) {
            request.onError()
            return
        }
        activeRequest = request
        needsStop = true
        val status = runCatching {
            tts.speak(request.text, TextToSpeech.QUEUE_FLUSH, null, request.utteranceId)
        }.getOrDefault(TextToSpeech.ERROR)
        if (status != TextToSpeech.SUCCESS && activeRequest === request) {
            activeRequest = null
            request.onError()
        }
    }

    override fun stop(): Boolean {
        pendingRequest = null
        activeRequest = null
        if (!needsStop) return true
        if (!runCatching { engine?.stop() == TextToSpeech.SUCCESS }.getOrDefault(false)) return false
        needsStop = false
        return true
    }

    override fun release() {
        isReleased = true
        pendingRequest = null
        activeRequest = null
        val current = engine
        engine = null
        isReady = false
        runCatching { current?.stop() }
        runCatching { current?.shutdown() }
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

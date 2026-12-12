// spec/app/voice/index.md, "Story: Go where the conversation takes me"
package ai.alphacompute.nativeapp.common.ipc

import ai.alphacompute.ipc.AlphaVoiceContinuation
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer
import java.util.function.Consumer

class VoiceFinalizer internal constructor(
    listener: RecognitionListener,
    private val stop: () -> Unit,
    private val release: () -> Unit,
) : RecognitionListener {
    constructor(recognizer: SpeechRecognizer, listener: RecognitionListener) : this(
        listener,
        recognizer::stopListening,
        {
            kotlin.runCatching { recognizer.cancel() }
            kotlin.runCatching { recognizer.destroy() }
        },
    )

    class Ticket internal constructor(private val pending: AlphaVoiceContinuation.Sender) : AutoCloseable {
        private var dispatched = false

        fun attach(intent: Intent) {
            intent.putExtra(AlphaVoiceContinuation.EXTRA, pending.transport())
        }

        fun onDispatched() {
            dispatched = true
        }

        fun releaseHost() {
            if (!dispatched) close()
        }

        override fun close() = pending.close()
    }

    private var listener: RecognitionListener? = listener
    private var sender: AlphaVoiceContinuation.Sender? = null
    private var heardSpeech = false
    private var ended = false

    override fun onReadyForSpeech(params: Bundle?) {
        listener?.onReadyForSpeech(params)
    }

    override fun onRmsChanged(rmsdB: Float) {
        listener?.onRmsChanged(rmsdB)
    }

    override fun onBufferReceived(buffer: ByteArray?) {
        listener?.onBufferReceived(buffer)
    }

    override fun onEvent(eventType: Int, params: Bundle?) {
        listener?.onEvent(eventType, params)
    }

    override fun onBeginningOfSpeech() {
        heardSpeech = true
        listener?.onBeginningOfSpeech()
    }

    override fun onPartialResults(partialResults: Bundle?) {
        if (partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.any { it.isNotBlank() } == true) {
            heardSpeech = true
        }
        listener?.onPartialResults(partialResults)
    }

    override fun onEndOfSpeech() {
        ended = true
        sender?.onAudioEnded() ?: listener?.onEndOfSpeech()
    }

    fun detach(onUnclaimed: Consumer<String?>? = null): Ticket {
        check(sender == null)
        val pending = AlphaVoiceContinuation.Sender(release, onUnclaimed)
        listener = null
        sender = pending
        if (ended) pending.onAudioEnded() else runCatching(stop).onFailure { pending.complete(null) }
        return Ticket(pending)
    }

    override fun onResults(results: Bundle?) {
        val pending = sender
        if (pending == null) {
            listener?.onResults(results)
            return
        }
        val words = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
        pending.complete(words?.takeUnless { heardSpeech && it.isBlank() })
    }

    override fun onError(error: Int) {
        val pending = sender
        if (pending == null) {
            listener?.onError(error)
            return
        }
        if (!heardSpeech && (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) {
            pending.complete("")
        } else {
            pending.complete(null)
        }
    }
}

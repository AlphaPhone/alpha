// spec/app/voice/index.md, "Story: Go where the conversation takes me"
package ai.alphacompute.nativeapp.common.ipc

import ai.alphacompute.ipc.AlphaVoiceContinuation
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer

class VoiceFinalizer internal constructor(
    private val listener: RecognitionListener,
    private val stop: () -> Unit,
    private val release: () -> Unit,
) : RecognitionListener by listener {
    constructor(recognizer: SpeechRecognizer, listener: RecognitionListener) : this(
        listener,
        recognizer::stopListening,
        {
            kotlin.runCatching { recognizer.cancel() }
            kotlin.runCatching { recognizer.destroy() }
        },
    )

    interface Ticket : AutoCloseable {
        fun attach(intent: Intent)
    }

    private var sender: AlphaVoiceContinuation.Sender? = null
    private var heardSpeech = false
    private var ended = false

    override fun onBeginningOfSpeech() {
        heardSpeech = true
        if (sender == null) listener.onBeginningOfSpeech()
    }

    override fun onPartialResults(partialResults: Bundle?) {
        if (partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.any { it.isNotBlank() } == true) {
            heardSpeech = true
        }
        if (sender == null) listener.onPartialResults(partialResults)
    }

    override fun onEndOfSpeech() {
        ended = true
        sender?.onAudioEnded() ?: listener.onEndOfSpeech()
    }

    fun detach(): Ticket {
        check(sender == null)
        val pending = AlphaVoiceContinuation.Sender(release)
        sender = pending
        if (ended) pending.onAudioEnded() else runCatching(stop).onFailure { pending.close() }
        return object : Ticket {
            override fun attach(intent: Intent) {
                intent.putExtra(AlphaVoiceContinuation.EXTRA, pending.transport())
            }

            override fun close() = pending.close()
        }
    }

    override fun onResults(results: Bundle?) {
        val pending = sender ?: return listener.onResults(results)
        val words = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
        pending.complete(words?.takeUnless { heardSpeech && it.isBlank() })
    }

    override fun onError(error: Int) {
        val pending = sender ?: return listener.onError(error)
        if (!heardSpeech && (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) {
            pending.complete("")
        } else {
            pending.complete(null)
        }
    }
}

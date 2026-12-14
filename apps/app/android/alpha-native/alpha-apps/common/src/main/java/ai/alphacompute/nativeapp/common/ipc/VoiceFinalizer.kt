// spec/app/voice/index.md, "Story: Go where the conversation takes me"
package ai.alphacompute.nativeapp.common.ipc

import ai.alphacompute.ipc.AlphaVoiceContinuation
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import java.util.function.Consumer

/** Only the same unlocked foreground owner may use speech. An app switch alone does not retire voice. */
class NativeVoiceAccess(
    context: Context,
    private val currentOwner: () -> Boolean,
    private val interrupt: () -> Unit,
) : AutoCloseable {
    private val app = context.applicationContext
    private val audio = app.getSystemService(AudioManager::class.java)
    private var closed = false
    private val privacy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!closed && (intent.action == Intent.ACTION_USER_BACKGROUND || intent.action == Intent.ACTION_SCREEN_OFF)) {
                interrupt()
            }
        }
    }
    private val calls = if (Build.VERSION.SDK_INT >= 31 && audio != null) {
        val listener = AudioManager.OnModeChangedListener { mode ->
            if (!closed && mode != AudioManager.MODE_NORMAL) interrupt()
        }
        runCatching {
            audio.addOnModeChangedListener(app.mainExecutor, listener)
            AutoCloseable { audio.removeOnModeChangedListener(listener) }
        }.getOrNull()
    } else null

    init {
        val actions = IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_USER_BACKGROUND) }
        ContextCompat.registerReceiver(app, privacy, actions, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun allowed(): Boolean = !closed && currentOwner() && AlphaCrossAppIntents.isUnlocked(app) &&
        (Build.VERSION.SDK_INT < 31 || calls != null) && runCatching { audio?.mode == AudioManager.MODE_NORMAL }.getOrDefault(false)

    override fun close() {
        if (closed) return
        closed = true
        app.unregisterReceiver(privacy)
        runCatching { calls?.close() }
    }
}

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

    class Ticket internal constructor(
        private val pending: AlphaVoiceContinuation.Sender,
        private val active: State<Boolean>,
    ) : AutoCloseable {
        val isPending: Boolean get() = active.value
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

        fun discard() = pending.discard()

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
        val active = mutableStateOf(true)
        val pending = AlphaVoiceContinuation.Sender(release, onUnclaimed) { active.value = false }
        listener = null
        sender = pending
        if (ended) pending.onAudioEnded() else runCatching(stop).onFailure { pending.complete(null) }
        return Ticket(pending, active)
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

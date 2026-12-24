// spec/app/voice/index.md, "Story: Go where the conversation takes me"
package ai.alphacompute.nativeapp.common.ipc

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

interface SpeechOutput {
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

/** Cuts [text] at sentence or word ends into pieces short enough for one [TextToSpeech.speak] call. */
fun speechPieces(text: String, limit: Int = TextToSpeech.getMaxSpeechInputLength() - 1): List<String> = buildList {
    var rest = text.trim()
    while (rest.length > limit) {
        val spaces = (1..limit).filter { rest[it].isWhitespace() }
        val cut = spaces.lastOrNull { rest[it] == '\n' || rest[it - 1] in ".!?…" }
            ?: spaces.lastOrNull()
            ?: if (rest[limit].isLowSurrogate()) limit - 1 else limit
        add(rest.take(cut))
        rest = rest.drop(cut).trimStart()
    }
    add(rest)
}

class AndroidTextToSpeechOutput(
    context: Context,
    private val voiceAllowed: () -> Boolean,
    private val prepareVoice: (TextToSpeech) -> Boolean = { true },
) : SpeechOutput {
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

                                override fun onStop(id: String?, interrupted: Boolean) = ended(id?.substringBefore('#'), false)

                                @Suppress("OVERRIDE_DEPRECATION")
                                @Deprecated("Deprecated in Java")
                                override fun onError(id: String?) = ended(id?.substringBefore('#'), false)

                                override fun onError(id: String?, errorCode: Int) = ended(id?.substringBefore('#'), false)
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
        if (isReleased || tts !== engine || !runCatching { prepareVoice(tts) }.getOrDefault(false) || !voiceAllowed()) {
            request.onError()
            return
        }
        activeRequest = request
        needsStop = true
        val pieces = speechPieces(request.text)
        val queued = runCatching {
            pieces.withIndex().all { (index, piece) ->
                tts.speak(
                    piece,
                    if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD,
                    null,
                    if (index == pieces.lastIndex) request.utteranceId else "${request.utteranceId}#$index",
                ) == TextToSpeech.SUCCESS
            }
        }.getOrDefault(false)
        if (!queued && activeRequest === request) {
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

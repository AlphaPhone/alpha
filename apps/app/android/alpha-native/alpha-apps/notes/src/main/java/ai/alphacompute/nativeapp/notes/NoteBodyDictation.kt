// spec/app/voice/index.md, "Using the transcript fills the field dictation started in, and dictation never sends"
package ai.alphacompute.nativeapp.notes

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.NativeVoiceAccess
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import android.Manifest
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay

internal class NoteBodyTarget private constructor(
    private val note: NoteEntry,
    private val visit: NotesEditorVisit,
    private val owner: ResidentSession,
) {
    companion object {
        fun from(state: NotesUiState, owner: ResidentSession?): NoteBodyTarget? {
            if (owner == null) return null
            val editor = state.editor ?: return null
            val note = state.editingNote ?: return null
            if (!editor.visit.publishesDetails || note.sourceKind != NoteSourceKind.ORDINARY ||
                note.checklist.isNotEmpty() || note.voiceClips.isNotEmpty() || !available(state)
            ) return null
            return NoteBodyTarget(note, editor.visit, owner)
        }

        private fun available(state: NotesUiState) =
            state.editor?.analysis === NotesAnalysis.Idle && state.moveSheet == null &&
                state.voiceRecording == null && state.transcribingClipId == null && state.voicePlayback.clipId == null
    }

    fun matches(state: NotesUiState, current: ResidentSession?): Boolean {
        val editor = state.editor ?: return false
        return current === owner && editor.visit === visit && state.editingNote === note &&
            !editor.menuOpen && available(state)
    }

    fun append(store: NotesStore, current: ResidentSession?, words: String) {
        if (!matches(store.uiState.value, current) || words.isBlank()) return
        val separator = if (note.body.isEmpty() || note.body.endsWith('\n')) "" else "\n"
        store.updateNoteBody(note.id, note.body + separator + words)
    }
}

internal interface NoteInput : AutoCloseable {
    fun allowed(): Boolean
    fun requestFocus(interrupted: () -> Unit): Boolean
    fun releaseFocus()
    fun start()
    fun stop()
    fun releaseMic()
}

internal sealed interface BodyStage {
    data object Ready : BodyStage
    data object Starting : BodyStage
    data object Listening : BodyStage
    data object Decoding : BodyStage
    class Review(val words: String) : BodyStage
    data object Unavailable : BodyStage
    data object Closed : BodyStage
}

/** A single owner action and final result. Neither the microphone nor words survive a visit. */
internal class NoteBodyDictation(
    private val input: (NoteBodyDictation) -> NoteInput,
    private val current: () -> Boolean,
    private val append: (String) -> Unit,
    private val dismissed: (NoteBodyDictation) -> Unit,
) {
    var stage by mutableStateOf<BodyStage>(BodyStage.Ready)
        private set
    private var mic: NoteInput? = null

    fun checkVisit(): Boolean {
        if (stage === BodyStage.Closed) return false
        if (current() && mic?.allowed() != false) return true
        cancel()
        return false
    }

    fun start() {
        if (stage !== BodyStage.Ready || !checkVisit()) return
        stage = BodyStage.Starting
        runCatching {
            val capture = input(this)
            if (stage !== BodyStage.Starting) return capture.close()
            mic = capture
            check(capture.allowed() && current())
            check(capture.requestFocus { if (mic === capture && active()) cancel() })
            if (stage === BodyStage.Starting && checkVisit()) capture.start()
        }.onFailure { failed() }
    }

    fun ready() {
        if (stage === BodyStage.Starting && checkVisit()) stage = BodyStage.Listening
    }

    fun ended() {
        if (!active() || !checkVisit()) return
        stage = BodyStage.Decoding
        mic?.releaseFocus()
    }

    fun stop() {
        if (stage !== BodyStage.Listening || !checkVisit()) return
        stage = BodyStage.Decoding
        runCatching { mic?.stop() }.onFailure { failed() }
    }

    private fun active() = stage === BodyStage.Starting || stage === BodyStage.Listening || stage === BodyStage.Decoding

    fun failed() {
        if (!active()) return
        stage = BodyStage.Unavailable
        val capture = mic
        mic = null
        capture?.close()
    }

    fun result(text: String?) {
        if (!active() || !checkVisit()) return
        if (text.isNullOrBlank()) return failed()
        stage = BodyStage.Review(text)
        mic?.releaseMic()
    }

    fun add(review: BodyStage.Review) {
        if (stage !== review || !checkVisit()) return
        cancel()
        if (current()) append(review.words)
    }

    fun cancel() {
        if (stage === BodyStage.Closed) return
        stage = BodyStage.Closed
        mic?.close()
        mic = null
        dismissed(this)
    }
}

/** The named, same-signer Core service decodes locally. No app text, audio file or fallback recognizer. */
internal class CoreNoteInput(
    private val context: Context,
    private val visit: NoteBodyDictation,
) : NoteInput, RecognitionListener {
    private val audio = checkNotNull(context.getSystemService(AudioManager::class.java))
    private val access = NativeVoiceAccess(context, {
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
            AlphaCrossAppIntents.hasTrustedCore(context) &&
            context.packageManager.checkPermission(Manifest.permission.RECORD_AUDIO, AlphaIpcContract.CORE_PACKAGE) ==
                PackageManager.PERMISSION_GRANTED && !audio.isMicrophoneMute
    }, visit::cancel)
    private var speech: SpeechRecognizer? = null
    private var focus: AudioFocusRequest? = null
    private var watchingMute = false
    private val muteChanged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (watchingMute && intent.action == AudioManager.ACTION_MICROPHONE_MUTE_CHANGED) visit.cancel()
        }
    }

    override fun allowed() = runCatching { access.allowed() }.getOrDefault(false)

    override fun requestFocus(interrupted: () -> Unit): Boolean {
        check(audio.activeRecordingConfigurations.isEmpty())
        ContextCompat.registerReceiver(
            context, muteChanged, IntentFilter(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        watchingMute = true
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build())
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener { change -> if (change < 0 && focus != null) interrupted() }
            .build()
        focus = request
        return audio.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    override fun releaseFocus() {
        val request = focus ?: return
        focus = null
        runCatching { audio.abandonAudioFocusRequest(request) }
    }

    override fun start() {
        check(focus != null && audio.activeRecordingConfigurations.isEmpty())
        val service = ComponentName(AlphaIpcContract.CORE_PACKAGE, "ai.alphacompute.alphaphone.overlay.AlphaRecognitionService")
        val recognizer = SpeechRecognizer.createSpeechRecognizer(context, service)
        speech = recognizer
        recognizer.setRecognitionListener(this)
        check(allowed())
        recognizer.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        })
    }

    override fun stop() = checkNotNull(speech).stopListening()
    override fun releaseMic() {
        val recognizer = speech
        speech = null
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }
        releaseFocus()
    }

    override fun close() {
        if (watchingMute) {
            watchingMute = false
            runCatching { context.unregisterReceiver(muteChanged) }
        }
        releaseMic()
        runCatching { access.close() }
    }

    override fun onReadyForSpeech(params: Bundle?) = visit.ready()
    override fun onEndOfSpeech() = visit.ended()
    override fun onError(error: Int) = visit.failed()
    override fun onResults(results: Bundle?) =
        visit.result(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull())
    override fun onBeginningOfSpeech() = Unit
    override fun onRmsChanged(rmsdB: Float) = Unit
    override fun onBufferReceived(buffer: ByteArray?) = Unit
    override fun onPartialResults(partialResults: Bundle?) = Unit
    override fun onEvent(eventType: Int, params: Bundle?) = Unit
}

@Composable
internal fun NoteBodyDialog(visit: NoteBodyDictation) {
    val stage = visit.stage
    if (stage === BodyStage.Closed) return
    LaunchedEffect(visit, stage) {
        val limit = when (stage) {
            BodyStage.Starting -> 10_000L
            BodyStage.Listening -> 35_000L
            BodyStage.Decoding -> 30_000L
            else -> return@LaunchedEffect
        }
        delay(limit)
        if (visit.stage === stage) visit.failed()
    }
    AlertDialog(
        onDismissRequest = visit::cancel,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(if (stage is BodyStage.Review) "Review dictation" else "Dictate text") },
        text = {
            val message = when (stage) {
                BodyStage.Ready -> "This phone transcribes your words. Review them before adding them to the end of this note."
                BodyStage.Starting -> "Opening microphone…"
                BodyStage.Listening -> "Listening…"
                BodyStage.Decoding -> "Transcribing on this phone…"
                BodyStage.Unavailable -> "No text was added. Check microphone access for Notes and Alpha Core, then try again."
                is BodyStage.Review -> stage.words
                BodyStage.Closed -> ""
            }
            Text(message, Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()))
        },
        confirmButton = {
            when (stage) {
                BodyStage.Ready -> TextButton(onClick = visit::start) { Text("Start") }
                BodyStage.Listening -> TextButton(onClick = visit::stop) { Text("Stop") }
                is BodyStage.Review -> TextButton(onClick = { visit.add(stage) }) { Text("Add to note") }
                else -> Unit
            }
        },
        dismissButton = { TextButton(onClick = visit::cancel) { Text("Cancel") } },
    )
}

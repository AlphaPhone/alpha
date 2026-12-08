package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class NotesActivity : ScreenActionActivity<NotesScreenFrame>() {
    private data class Placement(val noteId: String?, val coordinates: LayoutCoordinates)

    private lateinit var transport: AlphaAgentTransport
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var database: AlphaNotesDatabase
    private lateinit var voiceRecorder: NotesVoiceRecorder
    private lateinit var voicePlayer: NotesVoicePlayer
    private lateinit var store: NotesStore
    private var isActivityResumed by mutableStateOf(false)
    private var displayedNotes: NotesUiState? = null
    private var pendingRecordNoteId: String? = null
    private var activeRecordingClipId: String? = null
    private val placedControls = mutableMapOf<NotesScreenControl, Placement>()
    private val screenFrames = NotesScreenFrames()

    private val recordAudioPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            store.setRecordAudioPermission(granted)
            val targetNoteId = pendingRecordNoteId
            pendingRecordNoteId = null
            if (granted && targetNoteId != null) {
                startVoiceRecording(targetNoteId)
            } else if (!granted && targetNoteId != null) {
                store.cancelVoiceRecording("Microphone permission is required to record voice notes.")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        val brokerProbe = AndroidBinderBrokerProbe(applicationContext)
        transport = ResilientAlphaAgentTransport(probe = brokerProbe)
        contextPublisher = AlphaContextPublisher.create(applicationContext, "notes")
        database = AlphaNotesDatabase(applicationContext)
        voiceRecorder = NotesVoiceRecorder(applicationContext)
        voicePlayer = NotesVoicePlayer()
        store = NotesStore(
            transport = transport,
            persistence = SqliteNotesPersistence(database),
            voiceTranscriber = BinderNotesVoiceTranscriber(probe = brokerProbe),
        )
        store.setRecordAudioPermission(hasRecordAudioPermission())
        handleIncomingIntent(intent)

        setContent {
            AlphaAppTheme {
                val uiState = store.uiState.collectAsState().value
                val contextSnapshot = remember(uiState) { NotesContextBuilder.fromState(uiState) }

                LaunchedEffect(isActivityResumed, contextSnapshot) {
                    if (isActivityResumed) {
                        contextPublisher.publish(contextSnapshot)
                    }
                }

                LaunchedEffect(uiState.voiceRecording?.isRecording) {
                    while (isActive && uiState.voiceRecording?.isRecording == true) {
                        store.updateVoiceRecordingMeter(
                            elapsedMs = voiceRecorder.elapsedMs(),
                            normalizedLevel = voiceRecorder.readNormalizedAmplitude(),
                        )
                        delay(60L)
                    }
                }

                LaunchedEffect(uiState.voicePlayback.clipId, uiState.voicePlayback.isPlaying) {
                    while (isActive && uiState.voicePlayback.isPlaying) {
                        val polled = voicePlayer.pollState()
                        store.updateVoicePlayback(polled)
                        if (!polled.isPlaying) break
                        delay(150L)
                    }
                }

                BackHandler(enabled = uiState.editingNoteId != null) {
                    closeEditorSafely()
                }

                NotesScreen(
                    uiState = uiState,
                    onSearchChange = store::updateSearch,
                    onToggleLayoutMode = store::toggleLayoutMode,
                    onOpenNote = store::openNote,
                    onCreateNote = { store.createNote() },
                    onCloseEditor = ::closeEditorSafely,
                    onEditorMenuChange = store::setEditorMenuOpen,
                    onControlPlaced = ::controlPlaced,
                    onCoverChanged = ::coverChanged,
                    onUpdateTitle = store::updateNoteTitle,
                    onUpdateBody = store::updateNoteBody,
                    onTogglePin = store::togglePin,
                    onSetTint = store::setNoteTint,
                    onToggleChecklistItem = store::toggleChecklistItem,
                    onAddChecklistItem = { noteId -> store.addChecklistItem(noteId) },
                    onUpdateChecklistItemText = store::updateChecklistItemText,
                    onRemoveChecklistItem = store::removeChecklistItem,
                    onClearCompletedChecklist = store::clearCompletedChecklistItems,
                    onAddToChecklist = store::addToChecklist,
                    onDeleteNote = ::deleteNoteSafely,
                    onUndoDelete = store::undoDelete,
                    onDismissUndoDelete = store::dismissUndoDelete,
                    onAskAlpha = { noteId ->
                        lifecycleScope.launch { store.askAlphaAboutNote(noteId) }
                    },
                    onDismissAlphaAnalysis = store::dismissAlphaAnalysis,
                    onAppendAlphaAnalysis = store::appendAnalysisToNote,
                    onToggleVoiceRecording = ::toggleVoiceRecording,
                    onCancelVoiceRecording = ::cancelVoiceRecording,
                    onTogglePlayVoiceClip = ::togglePlayVoiceClip,
                    onSeekVoiceClip = ::seekVoiceClip,
                    onTranscribeVoiceClip = { noteId, clipId ->
                        lifecycleScope.launch { store.transcribeVoiceClip(noteId, clipId) }
                    },
                    onDeleteVoiceClip = ::deleteVoiceClip,
                    onDismissVoiceStatus = store::clearVoiceStatusMessage,
                )
                SideEffect {
                    displayedNotes = uiState
                    currentScreen()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        transport.connect()
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        store.setRecordAudioPermission(hasRecordAudioPermission())
        isActivityResumed = true
    }

    override fun onPause() {
        isActivityResumed = false
        stopActiveRecordingIfAny()
        if (store.uiState.value.voicePlayback.isPlaying) {
            voicePlayer.stop()
            store.updateVoicePlayback(VoicePlaybackUiState())
        }
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        contextPublisher.disconnect()
        transport.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        voiceRecorder.release()
        voicePlayer.release()
        contextPublisher.close()
        database.close()
        super.onDestroy()
    }

    override fun currentScreen(): NotesScreenFrame? {
        val state = displayedNotes?.takeIf { it === store.uiState.value }
        placedControls.entries.removeAll { (control, placed) ->
            control is NotesScreenControl.ChecklistField && !placed.coordinates.isAttached
        }
        val visible = if (state == null) emptySet() else placedControls.filterValues { placed ->
            placed.noteId == state.editingNoteId && placed.coordinates.isAttached &&
                !placed.coordinates.boundsInRoot().isEmpty
        }.keys
        return screenFrames.capture(state, visible).also(::screenRendered)
    }

    override fun describeScreen(state: NotesScreenFrame) = store.notesScreenSurface(state)

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun toggleVoiceRecording(noteId: String) {
        val active = store.uiState.value.voiceRecording
        if (active?.isRecording == true || voiceRecorder.isRecording) {
            stopActiveRecordingIfAny(fallbackNoteId = noteId)
            return
        }
        if (!hasRecordAudioPermission()) {
            pendingRecordNoteId = noteId
            recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        startVoiceRecording(noteId)
    }

    private fun startVoiceRecording(noteId: String) {
        voicePlayer.stop()
        store.updateVoicePlayback(VoicePlaybackUiState())
        val clipId = "voice-${System.currentTimeMillis()}"
        if (voiceRecorder.start(clipId)) {
            activeRecordingClipId = clipId
            store.beginVoiceRecording(noteId)
        } else {
            activeRecordingClipId = null
            store.cancelVoiceRecording("Microphone is unavailable right now.")
        }
    }

    private fun stopActiveRecordingIfAny(fallbackNoteId: String? = null) {
        val activeNoteId = store.uiState.value.voiceRecording?.noteId ?: fallbackNoteId
        if (!voiceRecorder.isRecording && activeNoteId == null) return
        val saved = voiceRecorder.stopAndSave()
        val clipId = activeRecordingClipId
        activeRecordingClipId = null
        if (saved != null && activeNoteId != null) {
            store.finishVoiceRecording(
                noteId = activeNoteId,
                filePath = saved.filePath,
                durationMs = saved.durationMs,
                clipId = clipId,
            )
        } else if (store.uiState.value.voiceRecording?.isRecording == true) {
            store.cancelVoiceRecording("Recording was too short to save.")
        }
    }

    private fun cancelVoiceRecording() {
        voiceRecorder.cancelAndDelete()
        activeRecordingClipId = null
        store.cancelVoiceRecording("Voice recording discarded.")
    }

    private fun togglePlayVoiceClip(clip: VoiceNoteClip) {
        if (voiceRecorder.isRecording) {
            stopActiveRecordingIfAny()
        }
        val state = voicePlayer.togglePlay(
            clipId = clip.id,
            filePath = clip.filePath,
            fallbackDurationMs = clip.durationMs,
        )
        store.updateVoicePlayback(state)
    }

    private fun seekVoiceClip(clipId: String, positionMs: Long) {
        val state = voicePlayer.seekTo(clipId, positionMs)
        if (state.clipId == clipId) {
            store.updateVoicePlayback(state)
        }
    }

    private fun deleteVoiceClip(noteId: String, clipId: String) {
        val clip = store.uiState.value.notes
            .firstOrNull { it.id == noteId }
            ?.voiceClips
            ?.firstOrNull { it.id == clipId }
        if (store.uiState.value.voicePlayback.clipId == clipId) {
            voicePlayer.stop()
        }
        store.removeVoiceClip(noteId, clipId)
        if (clip != null && clip.filePath.isNotBlank()) {
            runCatching { File(clip.filePath).delete() }
        }
    }

    private fun closeEditorSafely() {
        stopActiveRecordingIfAny()
        voicePlayer.stop()
        store.updateVoicePlayback(VoicePlaybackUiState())
        store.closeEditor()
    }

    private fun deleteNoteSafely(noteId: String) {
        val activeNoteId = store.uiState.value.voiceRecording?.noteId
        if (activeNoteId == noteId) {
            voiceRecorder.cancelAndDelete()
            activeRecordingClipId = null
            store.cancelVoiceRecording()
        }
        voicePlayer.stop()
        store.updateVoicePlayback(VoicePlaybackUiState())
        store.deleteNote(noteId)
    }

    private fun controlPlaced(control: NotesScreenControl, noteId: String?, coordinates: LayoutCoordinates) {
        placedControls[control] = Placement(noteId, coordinates)
        currentScreen()
    }

    private fun coverChanged(token: Any, mounted: Boolean) {
        screenFrames.coverChanged(token, mounted)
        currentScreen()
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            NotesAgentOpenHandler.apply(store, verified)
            return
        }
        val parsed = NotesIntentParser.parse(
            action = intent.action,
            mimeType = intent.type,
            subjectExtra = intent.getStringExtra(Intent.EXTRA_SUBJECT),
            textExtra = intent.getStringExtra(Intent.EXTRA_TEXT),
            createTitleExtra = intent.getStringExtra(EXTRA_CREATE_TITLE),
            createBodyExtra = intent.getStringExtra(EXTRA_CREATE_BODY),
            useStylusMode = intent.getBooleanExtra(NotesIntentParser.EXTRA_USE_STYLUS_MODE, false),
        ) ?: return
        store.createNote(
            initialTitle = parsed.title,
            initialBody = parsed.body,
            openInEditor = parsed.openInEditor,
        )
    }

    companion object {
        const val EXTRA_CREATE_TITLE = "create_title"
        const val EXTRA_CREATE_BODY = "create_body"
    }
}

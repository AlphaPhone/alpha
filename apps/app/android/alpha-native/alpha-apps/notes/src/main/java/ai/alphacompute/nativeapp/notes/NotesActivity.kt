package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.TransportMode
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.boundsInWindow
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class NotesActivity : ScreenActionActivity<NotesScreenFrame>() {
    private data class Placement(val visit: NotesEditorVisit?, val coordinates: LayoutCoordinates)

    private lateinit var transport: AlphaAgentTransport
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var database: AlphaNotesDatabase
    private lateinit var voiceRecorder: NotesVoiceRecorder
    private lateinit var voicePlayer: NotesVoicePlayer
    private lateinit var store: NotesStore
    private var transportConnected = false
    private val pendingUpsertJobs = mutableMapOf<String, Job>()
    private var isActivityResumed by mutableStateOf(false)
    private var displayedNotes: NotesUiState? = null
    private var pendingRecordNoteId: String? = null
    private var activeRecordingClipId: String? = null
    private val drawnScreen = MutableStateFlow<NotesScreenFrame?>(null)
    private val placedControls = mutableMapOf<NotesScreenControl, Placement>()
    private var listViewport: LayoutCoordinates? = null
    private var listSnackbar: LayoutCoordinates? = null
    private val coverPlacements = mutableMapOf<NotesScreenCover, LayoutCoordinates>()
    private val foregroundVisit = MutableStateFlow<Any?>(null)
    private val screenFrames = NotesScreenFrames { expected, control ->
        val visit = foregroundVisit.value
        fun confirmed(drawn: NotesScreenFrame?) =
            drawn != null && drawn.state === expected && control in drawn.visible
        val observed = combine(foregroundVisit, store.uiState, drawnScreen) { active, live, drawn ->
            if (active == null || active !== visit || live !== expected) false else true.takeIf { confirmed(drawn) }
        }.first { it != null }
        observed == true && foregroundVisit.value === visit && confirmed(currentScreen())
    }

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
            agentClient = NotesAgentClient(probe = brokerProbe),
            onSyncEvent = ::handleSyncEvent,
        )
        store.setRecordAudioPermission(hasRecordAudioPermission())
        ensureTransportConnected()
        handleIncomingIntent(intent)

        lifecycleScope.launch {
            transport.connectionState.collect { conn ->
                val isLive = conn.mode == TransportMode.BINDER_LIVE
                store.setAgentLive(isLive)
                if (isLive) {
                    store.syncWithAgent()
                }
            }
        }

        setContent {
            AlphaAppTheme {
                val uiState = store.uiState.collectAsState().value
                val contextSnapshot = remember(uiState) { NotesContextBuilder.fromState(uiState) }

                LaunchedEffect(isActivityResumed, contextSnapshot) {
                    if (isActivityResumed) {
                        contextPublisher.publish(contextSnapshot)
                    }
                }

                LaunchedEffect(isActivityResumed, uiState.agentLive) {
                    while (isActive && isActivityResumed && uiState.agentLive) {
                        delay(10_000L)
                        if (store.uiState.value.editor == null) {
                            store.syncWithAgent()
                        }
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
                    onSearchPillPlaced = { pill, visible ->
                        screenFrames.searchPills.placed(pill, visible)
                        currentScreen()
                    },
                    onListModeChange = { store.showListMode(it) },
                    onListCoverChanged = { cover, mounted ->
                        screenFrames.listCoverChanged(cover, mounted)
                        currentScreen()
                    },
                    onToggleLayoutMode = { store.toggleLayoutMode() },
                    onOpenNote = store::openNote,
                    onCreateNote = { store.createNote() },
                    onCreateVoiceNote = {
                        val id = store.createNote()
                        toggleVoiceRecording(id)
                    },
                    onCloseEditor = ::closeEditorSafely,
                    onEditorMenuChange = store::setEditorMenuOpen,
                    onControlPlaced = ::controlPlaced,
                    onListPlaced = { coordinates ->
                        listViewport = coordinates
                        currentScreen()
                    },
                    onSnackbarPlaced = { coordinates ->
                        listSnackbar = coordinates
                        currentScreen()
                    },
                    onSavedCardPlaced = ::savedCardPlaced,
                    onCoverChanged = ::coverChanged,
                    onCoverControlPlaced = ::coverControlPlaced,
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
                    onRestoreTrashedNote = { noteId, deletedAtIso ->
                        lifecycleScope.launch { store.restoreTrashedNote(noteId, deletedAtIso) }
                    },
                    onEraseTrashedNote = { noteId, deletedAtIso ->
                        lifecycleScope.launch { store.eraseTrashedNote(noteId, deletedAtIso) }
                    },
                    onEmptyTrash = {
                        lifecycleScope.launch { store.emptyTrash() }
                    },
                    onAskAlpha = { visit ->
                        lifecycleScope.launch { store.askAlphaAboutNote(visit) }
                    },
                    onDismissAlphaAnalysis = { store.dismissAlphaAnalysis(it) },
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
                    onSelectFolder = store::selectFolder,
                    onCreateFolder = store::createFolder,
                    onRenameFolder = store::renameFolder,
                    onDeleteFolder = store::deleteFolder,
                    onMoveNoteToFolder = store::moveNoteToFolder,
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
        ensureTransportConnected()
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        store.setRecordAudioPermission(hasRecordAudioPermission())
        isActivityResumed = true
        lifecycleScope.launch { store.syncWithAgent() }
    }

    override fun onPause() {
        isActivityResumed = false
        flushPendingUpserts()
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
        if (transportConnected) {
            transportConnected = false
            transport.disconnect()
        }
        super.onStop()
    }

    private fun ensureTransportConnected() {
        if (transportConnected) return
        transportConnected = true
        transport.connect()
    }

    override fun onDestroy() {
        voiceRecorder.release()
        voicePlayer.release()
        contextPublisher.close()
        database.close()
        super.onDestroy()
    }

    protected override fun onAppBarForegroundChanged(topResumed: Boolean) {
        foregroundVisit.value = if (topResumed) foregroundVisit.value ?: Any() else null
        screenFrames.searchPills.foregroundChanged(topResumed)
        currentScreen()
    }

    override fun currentScreen(): NotesScreenFrame? {
        val state = displayedNotes?.takeIf { foregroundVisit.value != null && it === store.uiState.value }
        placedControls.entries.removeAll { (control, placed) ->
            (control is NotesScreenControl.ChecklistField || control is NotesScreenControl.ChecklistToggle ||
                control is NotesScreenControl.SavedCard) &&
                !placed.coordinates.isAttached
        }
        val viewport = listViewport?.visibleWindowBounds()
        val listObstructions = listOfNotNull(
            placedControls[NotesScreenControl.NEW_NOTE]?.coordinates?.visibleWindowBounds(),
            listSnackbar?.visibleWindowBounds(),
        )
        val visible = if (state == null) emptySet() else placedControls.filter { (control, placed) ->
            placed.visit === state.editor?.visit && placed.coordinates.isAttached && when (control) {
                is NotesScreenControl.SavedCard -> viewport != null && placed.coordinates.drawnInside(viewport, listObstructions)
                else -> if (placed.visit == null) {
                    val bounds = placed.coordinates.visibleWindowBounds()
                    bounds != null && bounds.width + 1 >= placed.coordinates.size.width &&
                        bounds.height + 1 >= placed.coordinates.size.height
                } else !placed.coordinates.boundsInRoot().isEmpty
            }
        }.keys
        val placedCover = coverPlacements.entries.singleOrNull { (_, coordinates) ->
            coordinates.isAttached && !coordinates.boundsInRoot().isEmpty
        }?.key
        return screenFrames.capture(state, visible, placedCover).also { frame ->
            screenRendered(frame)
            drawnScreen.value = frame
        }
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

    private fun savedCardPlaced(card: NotesScreenControl.SavedCard, coordinates: LayoutCoordinates?) {
        if (coordinates == null) placedControls.remove(card) else placedControls[card] = Placement(null, coordinates)
        currentScreen()
    }

    private fun LayoutCoordinates.visibleWindowBounds(): Rect? =
        if (isAttached) boundsInWindow().takeUnless { it.isEmpty } else null

    private fun LayoutCoordinates.drawnInside(viewport: Rect, obstructions: List<Rect>): Boolean {
        val bounds = visibleWindowBounds() ?: return false
        return bounds.width + 1 >= size.width && bounds.height + 1 >= size.height &&
            bounds.left >= viewport.left && bounds.top >= viewport.top &&
            bounds.right <= viewport.right && bounds.bottom <= viewport.bottom &&
            obstructions.none(bounds::overlaps)
    }

    private fun controlPlaced(control: NotesScreenControl, visit: NotesEditorVisit?, coordinates: LayoutCoordinates) {
        if (control is NotesScreenControl.ChecklistToggle) {
            placedControls.remove(control.copy(checked = !control.checked))
        }
        placedControls[control] = Placement(visit, coordinates)
        currentScreen()
    }

    private fun coverControlPlaced(cover: NotesScreenCover, coordinates: LayoutCoordinates) {
        coverPlacements[cover] = coordinates
        currentScreen()
    }

    private fun coverChanged(cover: NotesScreenCover, mounted: Boolean) {
        if (!mounted) coverPlacements.remove(cover)
        screenFrames.coverChanged(cover, mounted)
        currentScreen()
    }

    private fun handleSyncEvent(event: NotesSyncEvent) {
        when (event) {
            is NotesSyncEvent.Upsert -> {
                pendingUpsertJobs.remove(event.noteId)?.cancel()
                pendingUpsertJobs[event.noteId] = lifecycleScope.launch {
                    if (!event.immediate) {
                        delay(500L)
                    }
                    store.pushUpsert(event.noteId)
                    pendingUpsertJobs.remove(event.noteId)
                }
            }
            is NotesSyncEvent.Delete -> {
                pendingUpsertJobs.remove(event.noteId)?.cancel()
                lifecycleScope.launch { store.pushDelete(event.noteId) }
            }
            is NotesSyncEvent.Restore -> {
                pendingUpsertJobs.remove(event.noteId)?.cancel()
                lifecycleScope.launch { store.pushRestore(event.noteId, event.deletedAtIso) }
            }
        }
    }

    private fun flushPendingUpserts() {
        val pendingIds = (pendingUpsertJobs.keys + store.pendingDirtyNoteIds()).toSet()
        pendingUpsertJobs.values.forEach { it.cancel() }
        pendingUpsertJobs.clear()
        if (pendingIds.isNotEmpty()) {
            lifecycleScope.launch {
                for (noteId in pendingIds) {
                    store.pushUpsert(noteId)
                }
            }
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            ensureTransportConnected()
            lifecycleScope.launch {
                NotesAgentOpenHandler.apply(store, verified)
            }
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

package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.forSession
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.screen.containsScreenRow
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import android.Manifest
import android.media.AudioManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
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
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal class NotesTask : ViewModel() {
    private data class Bookmark(
        val owner: String?,
        val epoch: Long?,
        val noteId: String,
        val publishesDetails: Boolean,
        val pendingAudio: PendingVoiceSave?,
        val blank: NoteEntry?,
    )

    private var bookmark: Bookmark? = null
    var preferAccount: Boolean? = null

    fun rememberEditor(
        editor: NotesEditor?,
        session: ResidentSession?,
        pendingAudio: PendingVoiceSave? = null,
        blank: NoteEntry? = null,
    ) {
        if (session == null && editor == null && bookmark?.owner != null) return
        bookmark = editor?.let { Bookmark(session?.ownerScope, session?.epoch, it.noteId, it.visit.publishesDetails, pendingAudio, blank) }
    }

    fun restoreEditor(store: NotesStore, session: ResidentSession?) {
        val pending = bookmark ?: return
        if (session == null && pending.owner != null) return
        bookmark = null
        if (pending.owner != session?.ownerScope || pending.epoch != session?.epoch) return
        pending.blank?.takeIf { it.id == pending.noteId }?.let(store::resumeBlank)
        store.reopenEditor(pending.noteId, pending.publishesDetails)
        pending.pendingAudio?.let(store::restoreVoiceSave)
    }

    fun forgetEditor() {
        bookmark = null
    }
}

class NotesActivity : ScreenActionActivity<NotesScreenFrame>() {
    private val task by viewModels<NotesTask>()
    private data class Placement(val visit: NotesEditorVisit?, val coordinates: LayoutCoordinates, val current: () -> Boolean)

    private lateinit var transport: AlphaAgentTransport
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var database: AlphaNotesDatabase
    private lateinit var voiceRecorder: NotesVoiceRecorder
    private lateinit var voicePlayer: NotesVoicePlayer
    private lateinit var store: NotesStore
    private lateinit var brokerProbe: AndroidBinderBrokerProbe
    private lateinit var sessionScope: CoroutineScope
    private var activeSession by mutableStateOf<ResidentSession?>(null)
    private var preferAccount = false
    private val pendingUpsertJobs = mutableMapOf<String, Job>()
    private var isActivityResumed by mutableStateOf(false)
    private var displayedNotes: NotesUiState? = null
    private var pendingRecordVisit: NotesEditorVisit? = null
    private var waitingForRecordGrant = false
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
            waitingForRecordGrant = false
            val visit = pendingRecordVisit ?: return@registerForActivityResult
            if (granted) {
                startPendingRecording()
            } else {
                pendingRecordVisit = null
                if (store.uiState.value.editor?.visit === visit) {
                    store.cancelVoiceRecording("Microphone permission is required to record voice notes.")
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        brokerProbe = AndroidBinderBrokerProbe(applicationContext)
        transport = ResilientAlphaAgentTransport(probe = brokerProbe)
        contextPublisher = AlphaContextPublisher.create(applicationContext, "notes")
        openStorage(null)
        preferAccount = task.preferAccount ?: store.uiState.value.notes.isEmpty()
        if (savedInstanceState == null) handleIncomingIntent(intent)
        lifecycleScope.launch {
            transport.ownerSession.collect { session ->
                if (activeSession === session) return@collect
                if (activeSession != null) openStorage(null)
                if (session != null && preferAccount && store.uiState.value.editor == null) {
                    openStorage(session)
                }
            }
        }
        setContent {
            val session = activeSession
            val available by transport.ownerSession.collectAsState()
            if (session == null || session === available) {
                key(store) { NotesContent(store, sessionScope, session, available) }
            }
        }
    }

    private fun openStorage(session: ResidentSession?) {
        if (session != null && session !== transport.ownerSession.value) return
        if (::store.isInitialized) {
            if (session === activeSession) return
            closeStorage()
        }
        sessionScope = CoroutineScope(lifecycleScope.coroutineContext + SupervisorJob(lifecycleScope.coroutineContext[Job]))
        database = AlphaNotesDatabase(applicationContext, session)
        voiceRecorder = NotesVoiceRecorder(applicationContext, session)
        voicePlayer = NotesVoicePlayer()
        val probe = session?.let { brokerProbe.forSession(it) }
        store = NotesStore(
            transport = transport,
            persistence = SqliteNotesPersistence(database),
            voiceTranscriber = probe?.let { BinderNotesVoiceTranscriber(probe = it) } ?: NoOpNotesVoiceTranscriber,
            agentClient = probe?.let { NotesAgentClient(probe = it) },
            eraseDeviceClip = voiceRecorder::eraseDeleted,
            onSyncEvent = if (probe == null) null else { event ->
                if (session === activeSession && session === transport.ownerSession.value) handleSyncEvent(event)
            },
        )
        activeSession = session
        task.restoreEditor(store, session)
        store.setRecordAudioPermission(hasRecordAudioPermission())
        if (session != null && isActivityResumed) sessionScope.launch { store.syncWithAgent() }
    }

    private fun closeStorage() {
        store.forgetDeferredDelete()
        stopActiveRecordingIfAny()
        pendingRecordVisit = null
        sessionScope.cancel()
        pendingUpsertJobs.clear()
        displayedNotes = null
        placedControls.clear()
        listViewport = null
        listSnackbar = null
        coverPlacements.clear()
        currentScreen()
        contextPublisher.clear()
        voiceRecorder.release()
        voicePlayer.release()
        database.close()
    }

    @Composable
    private fun NotesContent(
        store: NotesStore,
        sessionScope: CoroutineScope,
        session: ResidentSession?,
        available: ResidentSession?,
    ) {
        AlphaAppTheme {
            val uiState = store.uiState.collectAsState().value
            val contextSnapshot = remember(uiState) { NotesContextBuilder.fromState(uiState) }

            PublishScreenContext(contextPublisher, isActivityResumed, contextSnapshot) {
                session != null && session === transport.ownerSession.value
            }

            fun currentStore() = isActivityResumed && this@NotesActivity.store === store &&
                (session == null || session === transport.ownerSession.value)

            fun changeTrash(action: suspend (() -> Boolean) -> Boolean) {
                val visit = foregroundVisit.value ?: return
                fun atTrash() = foregroundVisit.value === visit && currentStore() &&
                    store.uiState.value.listMode == NotesListMode.TRASH && AlphaCrossAppIntents.isUnlocked(this@NotesActivity)
                sessionScope.launch {
                    if (atTrash() && !action(::atTrash) && atTrash()) {
                        Toast.makeText(this@NotesActivity, "Notes couldn’t confirm the change. Check Recently deleted.", Toast.LENGTH_LONG).show()
                    }
                }
            }

            LaunchedEffect(isActivityResumed, session) {
                while (isActive && isActivityResumed && session == null) {
                    store.maintainDeviceTrash()
                    delay(15 * 60_000L)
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

            LaunchedEffect(uiState.voiceRecording?.take) {
                var nextModeCheck = 0L
                while (isActive && uiState.voiceRecording?.isRecording == true) {
                    val active = store.uiState.value.voiceRecording ?: break
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now >= nextModeCheck) {
                        nextModeCheck = now + 250L
                        val blocked = microphoneBusy()
                        if (blocked && !active.paused) pauseRecording(active, blocked)
                        else if (active.paused && blocked != active.resumeBlocked) {
                            store.setRecordingPaused(active, true, blocked, voiceRecorder.elapsedMs())
                        }
                    }
                    if (!active.paused && voiceRecorder.isRecording) {
                        store.updateVoiceRecordingMeter(voiceRecorder.elapsedMs(), voiceRecorder.readNormalizedAmplitude())
                    }
                    delay(if (active.paused) 250L else 60L)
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
                val recording = uiState.voiceRecording
                if (recording?.discardReview != null) store.reviewVoiceDiscard(recording, false) else closeEditorSafely()
            }

            NotesScreen(
                uiState = uiState,
                accountSelected = session != null,
                accountAvailable = available != null,
                onSwitchStorage = {
                    task.forgetEditor()
                    preferAccount = session == null
                    if (preferAccount && available == null) transport.connect()
                    else openStorage(if (preferAccount) available else null)
                },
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
                onCoverChanged = ::coverChanged,
                onCoverControlPlaced = ::coverControlPlaced,
                onUpdateTitle = store::updateNoteTitle,
                onUpdateBody = store::updateNoteBody,
                onTogglePin = { id ->
                    if (currentStore() && uiState.editingNoteId == id && uiState.editingNote == store.uiState.value.editingNote) {
                        store.togglePin(id)
                    }
                },
                onPrepareShare = { note -> if (currentStore()) store.prepareShare(note) else null },
                onSetTint = store::setNoteTint,
                onToggleChecklistItem = store::toggleChecklistItem,
                onAddChecklistItem = { noteId -> store.addChecklistItem(noteId) },
                onUpdateChecklistItemText = store::updateChecklistItemText,
                onRemoveChecklistItem = store::removeChecklistItem,
                onClearCompletedChecklist = store::clearCompletedChecklistItems,
                onAddToChecklist = store::addToChecklist,
                onDeleteNote = { id ->
                    if (currentStore() && uiState.notes.firstOrNull { it.id == id } == store.uiState.value.notes.firstOrNull { it.id == id }) {
                        deleteNoteSafely(id)
                    }
                },
                onUndoDelete = store::undoDelete,
                onDismissUndoDelete = store::dismissUndoDelete,
                onRestoreTrashedNote = { noteId, deletedAtIso ->
                    changeTrash { store.restoreTrashedNote(noteId, deletedAtIso) }
                },
                onConfirmErase = { review ->
                    changeTrash { current -> store.eraseReviewed(review, current) }
                },
                onAskAlpha = { visit ->
                    sessionScope.launch { store.askAlphaAboutNote(visit) }
                },
                onDismissAlphaAnalysis = { store.dismissAlphaAnalysis(it) },
                onAppendAlphaAnalysis = store::appendAnalysisToNote,
                onToggleVoiceRecording = ::toggleVoiceRecording,
                onRecordingAction = ::handleRecordingAction,
                onTogglePlayVoiceClip = ::togglePlayVoiceClip,
                onSeekVoiceClip = ::seekVoiceClip,
                onTranscribeVoiceClip = { noteId, clipId ->
                    sessionScope.launch { store.transcribeVoiceClip(noteId, clipId) }
                },
                onDeleteVoiceClip = ::deleteVoiceClip,
                onDismissVoiceStatus = store::clearVoiceStatusMessage,
                onSelectFolder = store::selectFolder,
                onMoveSheetChange = { store.showMoveSheet(it) },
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        pendingRecordVisit = null
        stopActiveRecordingIfAny()
        setIntent(intent)
        task.forgetEditor()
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
        if (activeSession == null || activeSession === transport.ownerSession.value) store.retryVoiceSaves()
        startPendingRecording()
        if (activeSession != null) sessionScope.launch { store.syncWithAgent() }
    }

    override fun onPause() {
        isActivityResumed = false
        store.forgetDeferredDelete()
        if (store.uiState.value.listMode == NotesListMode.TRASH) store.showListMode(NotesListMode.LIST)
        stopActiveRecordingIfAny()
        if (activeSession != null) flushPendingUpserts()
        if (store.uiState.value.voicePlayback.clipId != null) {
            voicePlayer.stop()
            store.updateVoicePlayback(VoicePlaybackUiState())
        }
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        pendingRecordVisit = null
        contextPublisher.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        if (isChangingConfigurations) {
            task.preferAccount = preferAccount
            if (activeSession == null || activeSession === transport.ownerSession.value) {
                task.rememberEditor(store.uiState.value.editor, activeSession, store.pendingVoiceSave(), store.blankForRotation())
            } else {
                task.forgetEditor()
            }
        }
        closeStorage()
        transport.disconnect()
        contextPublisher.close()
        super.onDestroy()
    }

    protected override fun onAppBarForegroundChanged(topResumed: Boolean) {
        foregroundVisit.value = if (topResumed) foregroundVisit.value ?: Any() else null
        screenFrames.searchPills.foregroundChanged(topResumed)
        if (topResumed) startPendingRecording()
        currentScreen()
    }

    override fun currentScreen(): NotesScreenFrame? {
        val state = displayedNotes?.takeIf {
            foregroundVisit.value != null && it === store.uiState.value &&
                 (activeSession == null || activeSession === transport.ownerSession.value)
        }
        placedControls.entries.removeAll { (control, placed) ->
            (control is NotesScreenControl.ChecklistField || control is NotesScreenControl.ChecklistToggle ||
                control is NotesScreenControl.SavedCard || control is NotesScreenControl.FolderChip) &&
                !placed.coordinates.isAttached
        }
        val viewport = listViewport?.visibleWindowBounds()
        val rowBottom = rowViewportBottom()
        val listObstructions = listOfNotNull(
            placedControls[NotesScreenControl.NEW_NOTE]?.coordinates?.visibleWindowBounds(),
            listSnackbar?.visibleWindowBounds(),
        )
        val visible = if (state == null) emptySet() else placedControls.filter { (control, placed) ->
            placed.visit === state.editor?.visit && placed.coordinates.isAttached && placed.current() && when (control) {
                is NotesScreenControl.SavedCard ->
                    viewport != null && placed.coordinates.drawnInside(viewport, rowBottom, listObstructions)
                is NotesScreenControl.ChecklistField, is NotesScreenControl.ChecklistToggle,
                is NotesScreenControl.FolderChip, NotesScreenControl.CLEAR_FOLDER, NotesScreenControl.SHOW_ALL,
                NotesScreenControl.MOVE_CHIP, NotesScreenControl.MOVE_MENU, NotesScreenControl.CLOSE_MOVE,
                NotesScreenControl.CLOSE_TRASH ->
                    placed.coordinates.fullyDrawnBounds()?.let { it.bottom <= rowBottom } == true
                else -> if (placed.visit == null) {
                    placed.coordinates.fullyDrawnBounds() != null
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
        val state = store.uiState.value
        val editor = state.editor?.takeIf { it.noteId == noteId } ?: return
        if (state.voiceRecording?.isRecording == true || voiceRecorder.isRecording) {
            stopActiveRecordingIfAny()
            return
        }
        if (!isActivityResumed || pendingRecordVisit != null) return
        pendingRecordVisit = editor.visit
        waitingForRecordGrant = !hasRecordAudioPermission()
        if (waitingForRecordGrant) recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        else startPendingRecording()
    }

    private fun startPendingRecording() {
        val visit = pendingRecordVisit ?: return
        if (waitingForRecordGrant || !isActivityResumed || foregroundVisit.value == null) return
        pendingRecordVisit = null
        if (!hasRecordAudioPermission() || isFinishing || isDestroyed || !AlphaCrossAppIntents.isUnlocked(this) || voiceRecorder.isRecording ||
            (activeSession != null && activeSession !== transport.ownerSession.value)
        ) return
        val noteId = store.uiState.value.recordingTarget(visit) ?: return
        if (microphoneBusy()) {
            store.cancelVoiceRecording("Microphone is unavailable right now.")
            return
        }
        voicePlayer.stop()
        store.updateVoicePlayback(VoicePlaybackUiState())
        val clipId = "voice-${UUID.randomUUID()}"
        if (voiceRecorder.start(clipId)) {
            activeRecordingClipId = clipId
            store.beginVoiceRecording(noteId)
        } else {
            activeRecordingClipId = null
            store.cancelVoiceRecording("Microphone is unavailable right now.")
        }
    }

    private fun stopActiveRecordingIfAny() {
        val activeNoteId = store.uiState.value.voiceRecording?.noteId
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
            store.cancelVoiceRecording("Could not finish recording. Check the recording length and free storage.")
        }
    }

    private fun microphoneBusy(): Boolean = runCatching {
        getSystemService(AudioManager::class.java).mode != AudioManager.MODE_NORMAL
    }.getOrDefault(true)

    // spec/app/notes/recording.md, "The owner pauses and goes on, from Notes or from the notification, and a call pauses the recording"
    private fun pauseRecording(shown: VoiceRecordingUiState, blocked: Boolean) {
        if (voiceRecorder.changePause(true)) store.setRecordingPaused(shown, true, blocked, voiceRecorder.elapsedMs())
        else stopActiveRecordingIfAny()
    }

    // spec/app/notes/recording.md, "The owner reviews the current take before discarding it"
    private fun handleRecordingAction(shown: VoiceRecordingUiState, action: RecordingAction) {
        val state = store.uiState.value
        val active = state.voiceRecording ?: return
        if (!isActivityResumed || foregroundVisit.value == null || !AlphaCrossAppIntents.isUnlocked(this) ||
            (activeSession != null && activeSession !== transport.ownerSession.value) ||
            state.editingNoteId != active.noteId || active.take !== shown.take || !voiceRecorder.isRecording
        ) return
        when (action) {
            RecordingAction.PAUSE -> if (!active.paused) pauseRecording(active, microphoneBusy())
            RecordingAction.RESUME -> if (active.paused && !active.resumeBlocked && !microphoneBusy() && hasRecordAudioPermission()) {
                if (voiceRecorder.changePause(false)) store.setRecordingPaused(active, false, false, voiceRecorder.elapsedMs())
                else stopActiveRecordingIfAny()
            }
            RecordingAction.REVIEW -> store.reviewVoiceDiscard(shown, true)
            RecordingAction.KEEP -> store.reviewVoiceDiscard(shown, false)
            RecordingAction.DISCARD -> if (store.confirmVoiceDiscard(shown)) {
                voiceRecorder.cancelAndDelete()
                activeRecordingClipId = null
            }
        }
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
        if (clip != null && clip.filePath.isNotBlank() && store.removeVoiceClip(noteId, clipId)) {
            runCatching { File(clip.filePath).delete() }
        }
    }

    private fun closeEditorSafely() {
        pendingRecordVisit = null
        stopActiveRecordingIfAny()
        voicePlayer.stop()
        store.updateVoicePlayback(VoicePlaybackUiState())
        store.closeEditor()
    }

    private fun deleteNoteSafely(noteId: String) {
        val activeNoteId = store.uiState.value.voiceRecording?.noteId
        if (activeNoteId == noteId) return
        voicePlayer.stop()
        store.updateVoicePlayback(VoicePlaybackUiState())
        store.deleteNote(noteId)
        if (store.waitingToDelete(noteId)) {
            Toast.makeText(this, "Waiting for this note to finish saving.", Toast.LENGTH_SHORT).show()
        } else if (store.uiState.value.notes.any { it.id == noteId }) {
            Toast.makeText(this, "Notes couldn’t move this note to Recently deleted.", Toast.LENGTH_LONG).show()
        }
    }

    private fun LayoutCoordinates.visibleWindowBounds(): Rect? =
        if (isAttached) boundsInWindow().takeUnless { it.isEmpty } else null

    private fun LayoutCoordinates.fullyDrawnBounds(): Rect? =
        visibleWindowBounds()?.takeIf { it.width + 1 >= size.width && it.height + 1 >= size.height }

    private fun LayoutCoordinates.drawnInside(viewport: Rect, rowBottom: Float, obstructions: List<Rect>): Boolean {
        val bounds = fullyDrawnBounds() ?: return false
        return viewport.containsScreenRow(bounds, rowBottom) && obstructions.none(bounds::overlaps)
    }

    private fun controlPlaced(
        control: NotesScreenControl,
        visit: NotesEditorVisit?,
        coordinates: LayoutCoordinates?,
        current: () -> Boolean,
    ) {
        if (control is NotesScreenControl.ChecklistToggle) {
            placedControls.remove(control.copy(checked = !control.checked))
        }
        if (coordinates == null) placedControls.remove(control)
        else placedControls[control] = Placement(visit, coordinates, current)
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
        if (activeSession == null || activeSession !== transport.ownerSession.value) return
        val store = store
        when (event) {
            is NotesSyncEvent.Upsert -> {
                pendingUpsertJobs.remove(event.noteId)?.cancel()
                pendingUpsertJobs[event.noteId] = sessionScope.launch {
                    if (!event.immediate) {
                        delay(500L)
                    }
                    store.pushUpsert(event.noteId)
                    pendingUpsertJobs.remove(event.noteId)
                }
            }
            is NotesSyncEvent.Delete -> {
                pendingUpsertJobs.remove(event.noteId)?.cancel()
                sessionScope.launch { store.pushDelete(event.noteId) }
            }
            is NotesSyncEvent.Restore -> {
                pendingUpsertJobs.remove(event.noteId)?.cancel()
                sessionScope.launch { store.pushRestore(event.noteId, event.deletedAtIso) }
            }
        }
    }

    private fun flushPendingUpserts() {
        val store = store
        val pendingIds = (pendingUpsertJobs.keys + store.pendingDirtyNoteIds()).toSet()
        pendingUpsertJobs.values.forEach { it.cancel() }
        pendingUpsertJobs.clear()
        if (pendingIds.isNotEmpty()) {
            sessionScope.launch {
                for (noteId in pendingIds) {
                    store.pushUpsert(noteId)
                }
            }
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            lifecycleScope.launch {
                val session = withTimeoutOrNull(NotesStore.COLD_OPEN_BROKER_WAIT_MS) {
                    transport.ownerSession.first { it != null }
                }
                if (session == null || session !== transport.ownerSession.value || !verified.matchesSession(session)) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                    return@launch
                }
                preferAccount = true
                openStorage(session)
                sessionScope.launch { NotesAgentOpenHandler.apply(store, verified) }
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
        preferAccount = false
        openStorage(null)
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

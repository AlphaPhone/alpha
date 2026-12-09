package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.NoteAgentAnalysis
import ai.alphacompute.nativeapp.common.ipc.TransportMode
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

sealed interface NotesSyncEvent {
    data class Upsert(val noteId: String, val immediate: Boolean = false) : NotesSyncEvent
    data class Delete(val noteId: String) : NotesSyncEvent
    data class Restore(val noteId: String, val deletedAtIso: String? = null) : NotesSyncEvent
}

enum class NoteTint(val label: String) {
    DEFAULT("Default"),
    SAGE("Sage"),
    SAND("Sand"),
    MIST("Mist"),
    TERRACOTTA("Terracotta"),
}

data class ChecklistItem(
    val id: String,
    val text: String,
    val checked: Boolean = false,
)

data class VoiceNoteClip(
    val id: String,
    val filePath: String,
    val durationMs: Long,
    val createdEpochSec: Long,
    val transcript: String = "",
)

data class VoiceRecordingUiState(
    val noteId: String,
    val isRecording: Boolean = false,
    val elapsedMs: Long = 0L,
    val levels: List<Float> = emptyList(),
    val errorMessage: String? = null,
)

data class VoicePlaybackUiState(
    val clipId: String? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
)

data class NoteEntry(
    val id: String,
    val title: String,
    val body: String,
    val checklist: List<ChecklistItem> = emptyList(),
    val isPinned: Boolean = false,
    val tint: NoteTint = NoteTint.DEFAULT,
    val updatedEpochSec: Long,
    val editedLabel: String,
    val voiceClips: List<VoiceNoteClip> = emptyList(),
) {
    val uncheckedItems: List<ChecklistItem>
        get() = checklist.filterNot { it.checked }

    val checkedItems: List<ChecklistItem>
        get() = checklist.filter { it.checked }

    internal val hasContent: Boolean
        get() = title.isNotBlank() || body.isNotBlank() || checklist.any { it.text.isNotBlank() } || voiceClips.isNotEmpty()
}

data class NotesPartitions(
    val pinned: List<NoteEntry>,
    val others: List<NoteEntry>,
)

internal class NotesEditorVisit(val publishesDetails: Boolean = true)

internal sealed interface NotesAnalysis {
    data object Idle : NotesAnalysis
    class Pending : NotesAnalysis
    class Ready(val result: NoteAgentAnalysis) : NotesAnalysis
}

@ConsistentCopyVisibility
data class NotesEditor internal constructor(
    val noteId: String,
    val menuOpen: Boolean = false,
    internal val visit: NotesEditorVisit = NotesEditorVisit(),
    internal val analysis: NotesAnalysis = NotesAnalysis.Idle,
) {
    internal val readyAnalysis: NotesAnalysis.Ready?
        get() = analysis as? NotesAnalysis.Ready

    internal fun clearReadyAnalysis() =
        if (readyAnalysis == null) this else copy(analysis = NotesAnalysis.Idle)
}

data class NotesUiState(
    val notes: List<NoteEntry> = emptyList(),
    val trashedNotes: List<TrashedNoteEntry> = emptyList(),
    val searchQuery: String = "",
    val isGridMode: Boolean = true,
    val editor: NotesEditor? = null,
    val recentlyDeletedNote: NoteEntry? = null,
    val voiceRecording: VoiceRecordingUiState? = null,
    val voicePlayback: VoicePlaybackUiState = VoicePlaybackUiState(),
    val transcribingClipId: String? = null,
    val voiceStatusMessage: String? = null,
    val hasRecordAudioPermission: Boolean = false,
    val isSyncing: Boolean = false,
    val agentLive: Boolean = false,
) {
    val editingNoteId: String?
        get() = editor?.noteId

    val editingNote: NoteEntry?
        get() = editingNoteId?.let { id -> notes.firstOrNull { it.id == id } }
}

object NotesShareFormatter {
    fun format(note: NoteEntry): String {
        val parts = mutableListOf<String>()
        val title = note.title.trim()
        if (title.isNotEmpty()) {
            parts += title
        }
        val body = note.body.trim()
        if (body.isNotEmpty()) {
            parts += body
        }
        val checklistLines = note.checklist
            .map { item ->
                val text = item.text.trim()
                if (text.isEmpty()) null else if (item.checked) "[x] $text" else "[ ] $text"
            }
            .filterNotNull()
        if (checklistLines.isNotEmpty()) {
            parts += checklistLines.joinToString("\n")
        }
        val transcriptLines = note.voiceClips
            .map { it.transcript.trim() }
            .filter { it.isNotEmpty() }
        if (transcriptLines.isNotEmpty()) {
            parts += transcriptLines.joinToString("\n")
        }
        return parts.joinToString("\n\n")
    }
}

data class ParsedNotesIntent(
    val title: String = "",
    val body: String = "",
    val openInEditor: Boolean = true,
    val useStylusMode: Boolean = false,
)

object NotesIntentParser {
    const val ACTION_CREATE_NOTE = "android.intent.action.CREATE_NOTE"
    const val ACTION_SEND = "android.intent.action.SEND"
    const val EXTRA_USE_STYLUS_MODE = "android.intent.extra.USE_STYLUS_MODE"

    fun parse(
        action: String?,
        mimeType: String?,
        subjectExtra: String?,
        textExtra: String?,
        createTitleExtra: String?,
        createBodyExtra: String?,
        useStylusMode: Boolean = false,
    ): ParsedNotesIntent? {
        val cleanSubject = subjectExtra?.trim().orEmpty()
        val cleanText = textExtra?.trim().orEmpty()
        val cleanCreateTitle = createTitleExtra?.trim().orEmpty()
        val cleanCreateBody = createBodyExtra?.trim().orEmpty()

        if (action == ACTION_CREATE_NOTE) {
            return ParsedNotesIntent(
                title = cleanCreateTitle.ifEmpty { cleanSubject },
                body = cleanCreateBody.ifEmpty { cleanText },
                openInEditor = true,
                useStylusMode = useStylusMode,
            )
        }
        if (action == ACTION_SEND && isPlainTextMime(mimeType)) {
            if (cleanText.isNotEmpty() || cleanSubject.isNotEmpty()) {
                return ParsedNotesIntent(
                    title = cleanSubject,
                    body = cleanText,
                    openInEditor = true,
                    useStylusMode = false,
                )
            }
            return null
        }
        if (cleanCreateTitle.isNotEmpty() || cleanCreateBody.isNotEmpty()) {
            return ParsedNotesIntent(
                title = cleanCreateTitle,
                body = cleanCreateBody,
                openInEditor = false,
                useStylusMode = false,
            )
        }
        return null
    }

    private fun isPlainTextMime(mimeType: String?): Boolean {
        val base = mimeType?.substringBefore(';')?.trim().orEmpty()
        return base.equals("text/plain", ignoreCase = true)
    }
}

/**
 * Pure-Kotlin note filtering, pinning partition, and checklist mutations.
 */
object NotesOrganizer {
    fun filterAndPartition(notes: List<NoteEntry>, query: String): NotesPartitions {
        val trimmed = query.trim().lowercase()
        val matching = if (trimmed.isEmpty()) {
            notes
        } else {
            notes.filter { note ->
                note.title.lowercase().contains(trimmed) ||
                    note.body.lowercase().contains(trimmed) ||
                    note.checklist.any { it.text.lowercase().contains(trimmed) } ||
                    note.voiceClips.any { it.transcript.lowercase().contains(trimmed) }
            }
        }
        val sorted = matching.sortedByDescending { it.updatedEpochSec }
        return NotesPartitions(
            pinned = sorted.filter { it.isPinned },
            others = sorted.filterNot { it.isPinned },
        )
    }

    fun toggleChecklistItem(note: NoteEntry, itemId: String, updatedEpochSec: Long): NoteEntry {
        val toggled = note.checklist.map { item ->
            if (item.id == itemId) item.copy(checked = !item.checked) else item
        }
        return note.copy(
            checklist = toggled,
            updatedEpochSec = updatedEpochSec,
            editedLabel = "Edited just now",
        )
    }

    fun togglePin(note: NoteEntry, updatedEpochSec: Long): NoteEntry {
        return note.copy(
            isPinned = !note.isPinned,
            updatedEpochSec = updatedEpochSec,
        )
    }
}

class NotesStore(
    private val transport: AlphaAgentTransport,
    private val persistence: NotesPersistence = InMemoryNotesPersistence(),
    initialSeedNotes: List<NoteEntry> = emptyList(),
    private val voiceTranscriber: NotesVoiceTranscriber = NoOpNotesVoiceTranscriber,
    private val agentClient: NotesAgentClient? = null,
    private val onSyncEvent: ((NotesSyncEvent) -> Unit)? = null,
) {
    private val _uiState: MutableStateFlow<NotesUiState>
    val uiState: StateFlow<NotesUiState>

    private val syncMutex = Mutex()
    private val syncCoalesceLock = Any()
    private var inFlightSync: CompletableDeferred<Boolean>? = null
    private var inFlightSyncToken: Long = 0L
    private var syncTokenCounter: Long = 0L
    private val metaLock = Any()
    private val syncedRemoteIds = LinkedHashSet<String>()
    private val dirtyNoteIds = LinkedHashSet<String>()
    private val pendingDeleteIds = LinkedHashSet<String>()
    private var remoteRevision: Int? = null

    private var idCounter = 200
    private var epochClock = System.currentTimeMillis() / 1_000L

    init {
        val loaded = persistence.loadAll().ifEmpty {
            if (initialSeedNotes.isNotEmpty()) {
                persistence.upsertAll(initialSeedNotes)
                persistence.loadAll()
            } else {
                emptyList()
            }
        }
        synchronized(metaLock) {
            syncedRemoteIds += NotesJsonCodec.decodeStringSet(persistence.loadMeta(META_SYNC_REMOTE_IDS))
            dirtyNoteIds += NotesJsonCodec.decodeStringSet(persistence.loadMeta(META_SYNC_DIRTY_IDS))
            pendingDeleteIds += NotesJsonCodec.decodeStringSet(persistence.loadMeta(META_SYNC_PENDING_DELETES))
            remoteRevision = persistence.loadMeta(META_SYNC_REVISION)?.toIntOrNull()
        }
        val maxExistingEpoch = loaded.maxOfOrNull { it.updatedEpochSec } ?: 0L
        if (epochClock <= maxExistingEpoch) {
            epochClock = maxExistingEpoch + 1L
        }
        _uiState = MutableStateFlow(
            NotesUiState(
                notes = loaded,
                agentLive = agentClient?.isLive == true,
            ),
        )
        uiState = _uiState.asStateFlow()
    }

    fun setAgentLive(live: Boolean) {
        _uiState.update { it.copy(agentLive = live) }
    }

    fun updateSearch(query: String) {
        replaceSearch(query)
    }

    internal fun replaceSearchOnScreen(before: NotesUiState, query: String): NotesUiState? =
        replaceSearch(query, before)

    private fun replaceSearch(query: String, expected: NotesUiState? = null): NotesUiState? {
        while (true) {
            val before = _uiState.value
            if (expected != null && before !== expected) return null
            val after = if (before.searchQuery == query) before else before.copy(searchQuery = query)
            if (_uiState.compareAndSet(before, after)) return after
        }
    }

    fun toggleLayoutMode() {
        _uiState.update { it.copy(isGridMode = !it.isGridMode) }
    }

    fun openNote(noteId: String) {
        openEditor(NotesEditor(noteId))
    }

    internal fun openSavedNoteFromScreen(expected: NotesUiState, note: NoteEntry): NotesUiState? {
        if (expected.editor != null || expected.recentlyDeletedNote != null || !note.hasContent ||
            expected.notes.none { it === note }) return null
        return openEditor(NotesEditor(note.id, visit = NotesEditorVisit(publishesDetails = false)), expected)
    }

    private fun openEditor(editor: NotesEditor, expected: NotesUiState? = null): NotesUiState? =
        _uiState.updateAndGet { state ->
            if (expected == null || state === expected) state.copy(editor = editor, recentlyDeletedNote = null) else state
        }.takeIf { it.editor === editor }

    fun setEditorMenuOpen(open: Boolean) {
        _uiState.update { state ->
            val editor = state.editor ?: return@update state
            state.copy(editor = editor.copy(menuOpen = open))
        }
    }

    fun closeEditor() {
        val currentId = _uiState.value.editingNoteId
        if (currentId != null) {
            val target = _uiState.value.notes.firstOrNull { it.id == currentId }
            if (target?.hasContent == false) {
                persistence.delete(currentId)
                val shouldSyncDelete = synchronized(metaLock) {
                    dirtyNoteIds.remove(currentId)
                    val isRemote = currentId in syncedRemoteIds
                    if (isRemote) {
                        pendingDeleteIds.add(currentId)
                    }
                    persistSyncMetaLocked()
                    isRemote
                }
                _uiState.update { state ->
                    state.copy(
                        notes = state.notes.filterNot { it.id == currentId },
                        editor = null,
                    )
                }
                if (shouldSyncDelete) {
                    onSyncEvent?.invoke(NotesSyncEvent.Delete(currentId))
                }
                return
            }
            val shouldFlush = target?.hasContent == true && synchronized(metaLock) { currentId in dirtyNoteIds }
            _uiState.update { it.copy(editor = null) }
            if (shouldFlush) {
                onSyncEvent?.invoke(NotesSyncEvent.Upsert(currentId, immediate = true))
            }
            return
        }
        _uiState.update { it.copy(editor = null) }
    }

    fun createNote(
        initialTitle: String = "",
        initialBody: String = "",
        openInEditor: Boolean = true,
    ): String {
        epochClock += 1L
        val id = "note-${epochClock}-${++idCounter}"
        val fresh = NoteEntry(
            id = id,
            title = initialTitle,
            body = initialBody,
            updatedEpochSec = epochClock,
            editedLabel = "Edited just now",
        )
        persistence.upsert(fresh)
        _uiState.update { state ->
            state.copy(
                notes = listOf(fresh) + state.notes,
                editor = if (openInEditor) NotesEditor(id) else state.editor?.clearReadyAnalysis(),
                recentlyDeletedNote = null,
            )
        }
        if (fresh.hasContent) {
            markDirty(id, immediate = !openInEditor)
        }
        return id
    }

    fun updateNoteTitle(noteId: String, title: String) {
        mutateNote(noteId) { it.copy(title = title, editedLabel = "Edited just now") }
    }

    fun updateNoteBody(noteId: String, body: String) {
        mutateNote(noteId) { it.copy(body = body, editedLabel = "Edited just now") }
    }

    fun setNoteTint(noteId: String, tint: NoteTint) {
        mutateNote(noteId) { it.copy(tint = tint) }
    }

    fun togglePin(noteId: String) {
        epochClock += 1L
        var updatedNote: NoteEntry? = null
        _uiState.update { state ->
            state.copy(
                notes = state.notes.map { note ->
                    if (note.id == noteId) {
                        NotesOrganizer.togglePin(note, epochClock).also { updatedNote = it }
                    } else {
                        note
                    }
                },
            )
        }
        updatedNote?.let { note ->
            persistence.upsert(note)
            if (note.hasContent) markDirty(note.id, immediate = true)
        }
    }

    fun toggleChecklistItem(noteId: String, itemId: String) {
        epochClock += 1L
        var updatedNote: NoteEntry? = null
        _uiState.update { state ->
            state.copy(
                notes = state.notes.map { note ->
                    if (note.id == noteId) {
                        NotesOrganizer.toggleChecklistItem(note, itemId, epochClock).also { updatedNote = it }
                    } else {
                        note
                    }
                },
            )
        }
        updatedNote?.let { note ->
            persistence.upsert(note)
            if (note.hasContent) markDirty(note.id, immediate = true)
        }
    }

    fun addChecklistItem(noteId: String, text: String = "") {
        val item = ChecklistItem(id = "chk-${epochClock}-${++idCounter}", text = text, checked = false)
        mutateNote(noteId) { note ->
            note.copy(
                checklist = note.checklist + item,
                editedLabel = "Edited just now",
            )
        }
    }

    fun updateChecklistItemText(noteId: String, itemId: String, text: String) {
        mutateNote(noteId) { note ->
            note.copy(
                checklist = note.checklist.map { item ->
                    if (item.id == itemId) item.copy(text = text) else item
                },
                editedLabel = "Edited just now",
            )
        }
    }

    fun removeChecklistItem(noteId: String, itemId: String) {
        mutateNote(noteId) { note ->
            note.copy(
                checklist = note.checklist.filterNot { it.id == itemId },
                editedLabel = "Edited just now",
            )
        }
    }

    fun clearCompletedChecklistItems(noteId: String) {
        mutateNote(noteId) { note ->
            if (note.checkedItems.isEmpty()) return@mutateNote note
            note.copy(
                checklist = note.uncheckedItems,
                editedLabel = "Edited just now",
            )
        }
    }

    fun addToChecklist(noteId: String) {
        val note = _uiState.value.notes.firstOrNull { it.id == noteId } ?: return
        if (note.checklist.isEmpty()) convertBodyToChecklist(noteId) else addChecklistItem(noteId)
    }

    private fun convertBodyToChecklist(noteId: String) {
        mutateNote(noteId) { note ->
            if (note.checklist.isNotEmpty()) return@mutateNote note
            val lines = note.body.lines()
                .map { it.trim().trimStart('-', '*', '•').trim() }
                .filter { it.isNotEmpty() }
            val items = if (lines.isEmpty()) {
                listOf(ChecklistItem(id = "chk-${epochClock}-${++idCounter}", text = ""))
            } else {
                lines.map { line -> ChecklistItem(id = "chk-${epochClock}-${++idCounter}", text = line) }
            }
            note.copy(body = "", checklist = items, editedLabel = "Edited just now")
        }
    }

    fun deleteNote(noteId: String) {
        val deleted = _uiState.value.notes.firstOrNull { it.id == noteId }
        persistence.delete(noteId)
        val shouldSyncDelete = synchronized(metaLock) {
            dirtyNoteIds.remove(noteId)
            val isRemote = noteId in syncedRemoteIds
            if (isRemote) {
                pendingDeleteIds.add(noteId)
            }
            persistSyncMetaLocked()
            isRemote
        }
        _uiState.update { state ->
            state.copy(
                notes = state.notes.filterNot { it.id == noteId },
                editor = state.editor?.takeUnless { it.noteId == noteId }?.clearReadyAnalysis(),
                recentlyDeletedNote = deleted ?: state.recentlyDeletedNote,
            )
        }
        if (shouldSyncDelete) {
            onSyncEvent?.invoke(NotesSyncEvent.Delete(noteId))
        }
    }

    fun undoDelete() {
        val deleted = _uiState.value.recentlyDeletedNote ?: return
        val trashedEntry = _uiState.value.trashedNotes.firstOrNull { it.note.id == deleted.id }
        persistence.upsert(deleted)
        val isRemoteOrTrashed = synchronized(metaLock) {
            val wasPendingDelete = pendingDeleteIds.remove(deleted.id)
            val knownRemote = deleted.id in syncedRemoteIds || wasPendingDelete || trashedEntry != null
            if (!knownRemote && deleted.hasContent) {
                dirtyNoteIds.add(deleted.id)
            }
            persistSyncMetaLocked()
            knownRemote
        }
        _uiState.update { state ->
            val restoredList = if (state.notes.any { it.id == deleted.id }) {
                state.notes
            } else {
                listOf(deleted) + state.notes
            }
            state.copy(
                notes = restoredList,
                recentlyDeletedNote = null,
            )
        }
        if (isRemoteOrTrashed) {
            onSyncEvent?.invoke(NotesSyncEvent.Restore(deleted.id, trashedEntry?.deletedAtIso))
        } else if (deleted.hasContent) {
            onSyncEvent?.invoke(NotesSyncEvent.Upsert(deleted.id, immediate = true))
        }
    }

    fun dismissUndoDelete() {
        _uiState.update { it.copy(recentlyDeletedNote = null) }
    }

    internal suspend fun askAlphaAboutNote(visit: NotesEditorVisit) {
        val pending = NotesAnalysis.Pending()
        val previous = _uiState.getAndUpdate { state ->
            val editor = state.editor
            if (editor?.visit === visit && state.editingNote != null) {
                state.copy(editor = editor.copy(analysis = pending))
            } else state
        }
        val note = previous.editingNote?.takeIf { previous.editor?.visit === visit } ?: return
        val result = try {
            transport.analyzeNote(
                title = note.title,
                body = note.body,
                uncheckedItems = note.uncheckedItems.map { it.text }.filter { it.isNotBlank() },
            )
        } catch (e: CancellationException) {
            finishAnalysis(pending, null)
            throw e
        } catch (_: Throwable) {
            null
        }
        finishAnalysis(pending, result)
    }

    private fun finishAnalysis(pending: NotesAnalysis.Pending, result: NoteAgentAnalysis?) {
        val analysis = result?.let { NotesAnalysis.Ready(it) } ?: NotesAnalysis.Idle
        _uiState.update { state ->
            val editor = state.editor
            if (editor?.analysis === pending) state.copy(editor = editor.copy(analysis = analysis)) else state
        }
    }

    private fun consumeAnalysis(ready: NotesAnalysis.Ready): NotesEditor? =
        _uiState.getAndUpdate { state ->
            val editor = state.editor
            if (editor?.analysis === ready) state.copy(editor = editor.clearReadyAnalysis()) else state
        }.editor?.takeIf { it.analysis === ready }

    internal fun dismissAlphaAnalysis(ready: NotesAnalysis.Ready) = consumeAnalysis(ready) != null

    internal fun appendAnalysisToNote(ready: NotesAnalysis.Ready) {
        val editor = consumeAnalysis(ready) ?: return
        val analysis = ready.result
        val block = buildString {
            append(analysis.summary)
            if (analysis.actionItems.isNotEmpty()) {
                append("\n")
                analysis.actionItems.forEach { append("• ").append(it).append("\n") }
            }
        }.trim()

        mutateNote(editor.noteId) { note ->
            val combined = if (note.body.isBlank()) block else "${note.body.trimEnd()}\n\n$block"
            note.copy(body = combined, editedLabel = "Edited just now")
        }
    }

    fun setRecordAudioPermission(granted: Boolean) {
        _uiState.update { it.copy(hasRecordAudioPermission = granted) }
    }

    fun beginVoiceRecording(noteId: String) {
        _uiState.update { state ->
            state.copy(
                voiceRecording = VoiceRecordingUiState(
                    noteId = noteId,
                    isRecording = true,
                    elapsedMs = 0L,
                    levels = emptyList(),
                ),
                voiceStatusMessage = null,
            )
        }
    }

    fun updateVoiceRecordingMeter(elapsedMs: Long, normalizedLevel: Float) {
        _uiState.update { state ->
            val active = state.voiceRecording ?: return@update state
            if (!active.isRecording) return@update state
            val clamped = normalizedLevel.coerceIn(0.08f, 1f)
            val nextLevels = (active.levels + clamped).takeLast(NotesVoiceContract.MAX_WAVEFORM_BARS)
            state.copy(
                voiceRecording = active.copy(
                    elapsedMs = elapsedMs.coerceAtLeast(0L),
                    levels = nextLevels,
                ),
            )
        }
    }

    fun finishVoiceRecording(
        noteId: String,
        filePath: String,
        durationMs: Long,
        clipId: String? = null,
    ): VoiceNoteClip? {
        if (filePath.isBlank()) {
            cancelVoiceRecording("Recording could not be saved.")
            return null
        }
        epochClock += 1L
        val resolvedId = clipId?.takeIf { it.isNotBlank() } ?: "voice-${epochClock}-${++idCounter}"
        val clip = VoiceNoteClip(
            id = resolvedId,
            filePath = filePath,
            durationMs = durationMs.coerceAtLeast(500L),
            createdEpochSec = epochClock,
        )
        mutateNote(noteId) { note ->
            note.copy(
                voiceClips = note.voiceClips + clip,
                editedLabel = "Edited just now",
            )
        }
        _uiState.update {
            it.copy(
                voiceRecording = null,
                voiceStatusMessage = "Voice recording saved (${NotesTranscriptionCodec.formatDuration(clip.durationMs)})",
            )
        }
        return clip
    }

    fun cancelVoiceRecording(errorMessage: String? = null) {
        _uiState.update { state ->
            state.copy(
                voiceRecording = null,
                voiceStatusMessage = errorMessage ?: state.voiceStatusMessage,
            )
        }
    }

    fun updateVoicePlayback(playback: VoicePlaybackUiState) {
        _uiState.update { it.copy(voicePlayback = playback) }
    }

    fun removeVoiceClip(noteId: String, clipId: String) {
        mutateNote(noteId) { note ->
            note.copy(
                voiceClips = note.voiceClips.filterNot { it.id == clipId },
                editedLabel = "Edited just now",
            )
        }
        _uiState.update { state ->
            val clearedPlayback = if (state.voicePlayback.clipId == clipId) {
                VoicePlaybackUiState()
            } else {
                state.voicePlayback
            }
            state.copy(voicePlayback = clearedPlayback)
        }
    }

    suspend fun transcribeVoiceClip(noteId: String, clipId: String): Boolean {
        val note = _uiState.value.notes.firstOrNull { it.id == noteId } ?: return false
        val clip = note.voiceClips.firstOrNull { it.id == clipId } ?: return false
        _uiState.update {
            it.copy(
                transcribingClipId = clipId,
                voiceStatusMessage = null,
            )
        }
        val outcome = try {
            voiceTranscriber.transcribeFile(clip.filePath)
        } catch (cancelled: CancellationException) {
            _uiState.update { it.copy(transcribingClipId = null) }
            throw cancelled
        } catch (_: Throwable) {
            _uiState.update {
                it.copy(
                    transcribingClipId = null,
                    voiceStatusMessage = "Transcription failed unexpectedly.",
                )
            }
            return false
        }
        return when (outcome) {
            is VoiceTranscriptionResult.Unavailable -> {
                _uiState.update {
                    it.copy(
                        transcribingClipId = null,
                        voiceStatusMessage = outcome.reason,
                    )
                }
                false
            }
            is VoiceTranscriptionResult.Success -> {
                val transcript = outcome.text.trim()
                if (transcript.isEmpty()) {
                    _uiState.update {
                        it.copy(
                            transcribingClipId = null,
                            voiceStatusMessage = "No speech detected in this recording.",
                        )
                    }
                    return false
                }
                mutateNote(noteId) { current ->
                    val updatedClips = current.voiceClips.map { item ->
                        if (item.id == clipId) item.copy(transcript = transcript) else item
                    }
                    val nextBody = when {
                        current.body.isBlank() -> transcript
                        current.body.contains(transcript) -> current.body
                        else -> "${current.body.trimEnd()}\n\n$transcript"
                    }
                    current.copy(
                        body = nextBody,
                        voiceClips = updatedClips,
                        editedLabel = "Edited just now",
                    )
                }
                _uiState.update {
                    it.copy(
                        transcribingClipId = null,
                        voiceStatusMessage = if (outcome.local) {
                            "Transcribed on device and added to note"
                        } else {
                            "Transcript added to note"
                        },
                    )
                }
                true
            }
        }
    }

    fun clearVoiceStatusMessage() {
        _uiState.update { it.copy(voiceStatusMessage = null) }
    }

    private fun mutateNote(noteId: String, transform: (NoteEntry) -> NoteEntry) {
        epochClock += 1L
        var updatedNote: NoteEntry? = null
        _uiState.update { state ->
            state.copy(
                notes = state.notes.map { note ->
                    if (note.id == noteId) {
                        transform(note).copy(updatedEpochSec = epochClock).also { updatedNote = it }
                    } else {
                        note
                    }
                },
            )
        }
        updatedNote?.let { note ->
            persistence.upsert(note)
            if (note.hasContent) {
                markDirty(note.id, immediate = false)
            }
        }
    }

    fun pendingDirtyNoteIds(): List<String> = synchronized(metaLock) { dirtyNoteIds.toList() }

    suspend fun syncWithAgent(): Boolean {
        val client = agentClient ?: return false
        if (!client.isLive) {
            _uiState.update { it.copy(agentLive = false, isSyncing = false) }
            return false
        }
        val (deferred, isLeader) = synchronized(syncCoalesceLock) {
            val existing = inFlightSync
            if (existing != null && existing.isActive) {
                existing to false
            } else {
                val created = CompletableDeferred<Boolean>()
                inFlightSync = created
                inFlightSyncToken = ++syncTokenCounter
                created to true
            }
        }
        if (!isLeader) {
            return deferred.await()
        }
        var ok = false
        try {
            ok = runSyncPass(client)
            return ok
        } finally {
            synchronized(syncCoalesceLock) {
                if (inFlightSync === deferred) {
                    inFlightSync = null
                }
            }
            deferred.complete(ok)
        }
    }

    suspend fun syncBeforeExplicitNoteOpen(
        noteId: String,
        brokerWaitTimeoutMs: Long = COLD_OPEN_BROKER_WAIT_MS,
        syncTimeoutMs: Long = COLD_OPEN_SYNC_TIMEOUT_MS,
    ): Boolean {
        if (uiState.value.notes.any { it.id == noteId }) return true
        val client = agentClient ?: return false
        val requestToken = synchronized(syncCoalesceLock) { ++syncTokenCounter }
        if (!client.isLive) {
            val connected = withTimeoutOrNull(brokerWaitTimeoutMs.coerceAtLeast(0L)) {
                transport.connectionState.first {
                    it.mode == TransportMode.BINDER_LIVE || client.isLive
                }
                true
            } == true
            if (!connected && !client.isLive) {
                return uiState.value.notes.any { it.id == noteId }
            }
        }
        val joinedPreExistingSync = synchronized(syncCoalesceLock) {
            inFlightSync?.isActive == true && inFlightSyncToken < requestToken
        }
        withTimeoutOrNull(syncTimeoutMs.coerceAtLeast(0L)) {
            syncWithAgent()
        }
        if (uiState.value.notes.any { it.id == noteId }) return true
        if (joinedPreExistingSync && client.isLive) {
            withTimeoutOrNull(syncTimeoutMs.coerceAtLeast(0L)) {
                syncWithAgent()
            }
        }
        return uiState.value.notes.any { it.id == noteId }
    }

    private suspend fun runSyncPass(client: NotesAgentClient): Boolean {
        return syncMutex.withLock {
            _uiState.update { it.copy(isSyncing = true, agentLive = true) }
            try {
                val initialSnapshot = client.fetchState()
                if (initialSnapshot == null) {
                    return@withLock false
                }
                var snapshot: NotesRemoteSnapshot = initialSnapshot
                synchronized(metaLock) {
                    remoteRevision = snapshot.revision
                    persistSyncMetaLocked()
                }

                val deletesToFlush = synchronized(metaLock) { pendingDeleteIds.toList() }
                for (delId in deletesToFlush) {
                    val presentRemotely = snapshot.notes.any { it.id == delId }
                    if (!presentRemotely) {
                        synchronized(metaLock) {
                            pendingDeleteIds.remove(delId)
                            syncedRemoteIds.remove(delId)
                            persistSyncMetaLocked()
                        }
                        continue
                    }
                    val outcome = deleteWithConflictRetryLocked(client, delId)
                    if (outcome.ok || outcome.notFound) {
                        synchronized(metaLock) {
                            pendingDeleteIds.remove(delId)
                            syncedRemoteIds.remove(delId)
                            outcome.snapshot?.let { remoteRevision = it.revision }
                            persistSyncMetaLocked()
                        }
                        outcome.snapshot?.let { snapshot = it }
                    }
                }

                val localNotes = _uiState.value.notes
                val toPush = synchronized(metaLock) {
                    localNotes.filter { note ->
                        note.hasContent && (note.id in dirtyNoteIds || note.id !in syncedRemoteIds)
                    }
                }
                for (local in toPush) {
                    val pushed = pushUpsertInternalLocked(client, local.id)
                    if (pushed != null) {
                        snapshot = pushed
                    }
                }

                applyRemoteSnapshotLocked(snapshot)
                true
            } finally {
                _uiState.update { it.copy(isSyncing = false, agentLive = client.isLive) }
            }
        }
    }

    suspend fun pushUpsert(noteId: String): Boolean {
        val client = agentClient ?: return false
        if (!client.isLive) return false
        return syncMutex.withLock {
            if (synchronized(metaLock) { remoteRevision } == null) {
                client.fetchState()?.let { initial ->
                    synchronized(metaLock) {
                        remoteRevision = initial.revision
                        persistSyncMetaLocked()
                    }
                }
            }
            val updated = pushUpsertInternalLocked(client, noteId)
            if (updated != null) {
                applyRemoteSnapshotLocked(updated)
                true
            } else {
                false
            }
        }
    }

    suspend fun pushDelete(noteId: String): Boolean {
        val client = agentClient ?: return false
        if (!client.isLive) return false
        return syncMutex.withLock {
            val stillPendingDelete = synchronized(metaLock) { noteId in pendingDeleteIds }
            if (!stillPendingDelete) return@withLock true
            if (synchronized(metaLock) { remoteRevision } == null) {
                client.fetchState()?.let { initial ->
                    synchronized(metaLock) {
                        remoteRevision = initial.revision
                        persistSyncMetaLocked()
                    }
                }
            }
            val outcome = deleteWithConflictRetryLocked(client, noteId)
            if (outcome.ok || outcome.notFound) {
                synchronized(metaLock) {
                    pendingDeleteIds.remove(noteId)
                    syncedRemoteIds.remove(noteId)
                    outcome.snapshot?.let { remoteRevision = it.revision }
                    persistSyncMetaLocked()
                }
                outcome.snapshot?.let { applyRemoteSnapshotLocked(it) }
                true
            } else {
                false
            }
        }
    }

    suspend fun pushRestore(noteId: String, deletedAtIso: String? = null): Boolean {
        val client = agentClient ?: return false
        if (!client.isLive) return false
        return syncMutex.withLock {
            val outcome = restoreWithConflictRetryLocked(client, noteId, deletedAtIso)
            if (outcome.ok) {
                synchronized(metaLock) {
                    pendingDeleteIds.remove(noteId)
                    syncedRemoteIds.add(noteId)
                    outcome.snapshot?.let { remoteRevision = it.revision }
                    persistSyncMetaLocked()
                }
                outcome.snapshot?.let { applyRemoteSnapshotLocked(it) }
                return@withLock true
            }
            if (outcome.notFound) {
                val createdSnapshot = pushUpsertInternalLocked(client, noteId)
                if (createdSnapshot != null) {
                    applyRemoteSnapshotLocked(createdSnapshot)
                    return@withLock true
                }
            }
            false
        }
    }

    suspend fun restoreTrashedNote(noteId: String, deletedAtIso: String? = null): Boolean {
        val client = agentClient ?: return false
        if (!client.isLive) return false
        return syncMutex.withLock {
            val fresh = client.fetchState() ?: return@withLock false
            synchronized(metaLock) {
                remoteRevision = fresh.revision
                persistSyncMetaLocked()
            }
            val resolvedDeletedAt = deletedAtIso?.takeIf { it.isNotBlank() }
                ?: fresh.trash.firstOrNull { it.note.id == noteId }?.deletedAtIso
            val outcome = restoreWithConflictRetryLocked(client, noteId, resolvedDeletedAt)
            if (!outcome.ok) return@withLock false
            synchronized(metaLock) {
                pendingDeleteIds.remove(noteId)
                syncedRemoteIds.add(noteId)
                outcome.snapshot?.let { remoteRevision = it.revision }
                persistSyncMetaLocked()
            }
            val nextSnapshot = outcome.snapshot ?: client.fetchState() ?: return@withLock true
            applyRemoteSnapshotLocked(nextSnapshot)
            true
        }
    }

    suspend fun eraseTrashedNote(noteId: String, deletedAtIso: String): Boolean {
        val client = agentClient ?: return false
        if (!client.isLive) return false
        return syncMutex.withLock {
            val fresh = client.fetchState() ?: return@withLock false
            val erased = client.eraseTrashEntry(noteId, deletedAtIso, fresh.revision) ?: return@withLock false
            applyRemoteSnapshotLocked(erased)
            true
        }
    }

    suspend fun emptyTrash(): Boolean {
        val client = agentClient ?: return false
        if (!client.isLive) return false
        return syncMutex.withLock {
            val fresh = client.fetchState() ?: return@withLock false
            val erased = client.emptyTrash(fresh.revision) ?: return@withLock false
            applyRemoteSnapshotLocked(erased)
            true
        }
    }

    private suspend fun pushUpsertInternalLocked(
        client: NotesAgentClient,
        noteId: String,
    ): NotesRemoteSnapshot? {
        val local = _uiState.value.notes.firstOrNull { it.id == noteId } ?: return null
        if (!local.hasContent) return null
        val sentEpoch = local.updatedEpochSec
        val isKnownRemote = synchronized(metaLock) { noteId in syncedRemoteIds }
        if (isKnownRemote) {
            val rev = synchronized(metaLock) { remoteRevision }
            var outcome = client.updateNote(local, expectedRevision = rev)
            if (outcome.conflict) {
                val fresh = client.fetchState()
                if (fresh != null) {
                    synchronized(metaLock) {
                        remoteRevision = fresh.revision
                        persistSyncMetaLocked()
                    }
                    if (fresh.notes.any { it.id == noteId }) {
                        outcome = client.updateNote(local, expectedRevision = fresh.revision)
                    } else {
                        return createAndRemapLocked(client, local, sentEpoch)
                    }
                }
            }
            if (outcome.notFound) {
                return createAndRemapLocked(client, local, sentEpoch)
            }
            if (!outcome.ok) return null
            val currentAfter = _uiState.value.notes.firstOrNull { it.id == noteId }
            val stillDirty = currentAfter != null && currentAfter.updatedEpochSec > sentEpoch
            synchronized(metaLock) {
                if (!stillDirty) {
                    dirtyNoteIds.remove(noteId)
                }
                syncedRemoteIds.add(noteId)
                outcome.snapshot?.let { remoteRevision = it.revision }
                persistSyncMetaLocked()
            }
            if (stillDirty) {
                onSyncEvent?.invoke(NotesSyncEvent.Upsert(noteId, immediate = false))
            }
            return outcome.snapshot
        }
        return createAndRemapLocked(client, local, sentEpoch)
    }

    private suspend fun createAndRemapLocked(
        client: NotesAgentClient,
        local: NoteEntry,
        sentEpoch: Long,
    ): NotesRemoteSnapshot? {
        val outcome = client.createNote(local, creationId = local.id)
        if (!outcome.ok) return null
        val remoteId = outcome.note?.id?.takeIf { it.isNotBlank() } ?: local.id
        val currentAfter = _uiState.value.notes.firstOrNull { it.id == local.id }
        val editedInFlight = currentAfter != null && currentAfter.updatedEpochSec > sentEpoch
        if (remoteId != local.id) {
            val remappedNote = (currentAfter ?: local).copy(id = remoteId)
            persistence.delete(local.id)
            persistence.upsert(remappedNote)
            _uiState.update { state ->
                val updatedNotes = state.notes.map { entry ->
                    if (entry.id == local.id) remappedNote else entry
                }.distinctBy { it.id }
                val updatedEditor = state.editor?.let { editor ->
                    if (editor.noteId == local.id) editor.copy(noteId = remoteId) else editor
                }
                val updatedRecording = state.voiceRecording?.let { rec ->
                    if (rec.noteId == local.id) rec.copy(noteId = remoteId) else rec
                }
                val updatedDeleted = state.recentlyDeletedNote?.let { del ->
                    if (del.id == local.id) del.copy(id = remoteId) else del
                }
                state.copy(
                    notes = updatedNotes,
                    editor = updatedEditor,
                    voiceRecording = updatedRecording,
                    recentlyDeletedNote = updatedDeleted,
                )
            }
        }
        synchronized(metaLock) {
            dirtyNoteIds.remove(local.id)
            syncedRemoteIds.remove(local.id)
            syncedRemoteIds.add(remoteId)
            if (editedInFlight) {
                dirtyNoteIds.add(remoteId)
            }
            outcome.snapshot?.let { remoteRevision = it.revision }
            persistSyncMetaLocked()
        }
        if (editedInFlight) {
            onSyncEvent?.invoke(NotesSyncEvent.Upsert(remoteId, immediate = false))
        }
        return outcome.snapshot
    }

    private suspend fun deleteWithConflictRetryLocked(
        client: NotesAgentClient,
        noteId: String,
    ): NotesInteractOutcome {
        val rev = synchronized(metaLock) { remoteRevision }
        val first = client.deleteNote(noteId, expectedRevision = rev)
        if (!first.conflict) return first
        val fresh = client.fetchState() ?: return first
        synchronized(metaLock) {
            remoteRevision = fresh.revision
            persistSyncMetaLocked()
        }
        if (fresh.notes.none { it.id == noteId }) {
            return NotesInteractOutcome(ok = true, notFound = true, snapshot = fresh)
        }
        return client.deleteNote(noteId, expectedRevision = fresh.revision)
    }

    private suspend fun restoreWithConflictRetryLocked(
        client: NotesAgentClient,
        noteId: String,
        initialDeletedAtIso: String? = null,
    ): NotesInteractOutcome {
        var resolvedDeletedAt = initialDeletedAtIso?.takeIf { it.isNotBlank() }
            ?: _uiState.value.trashedNotes.firstOrNull { it.note.id == noteId }?.deletedAtIso?.takeIf { it.isNotBlank() }
        var rev = synchronized(metaLock) { remoteRevision }
        if (rev == null || resolvedDeletedAt == null) {
            val fresh = client.fetchState()
            if (fresh != null) {
                synchronized(metaLock) {
                    remoteRevision = fresh.revision
                    persistSyncMetaLocked()
                }
                rev = fresh.revision
                val fromTrash = fresh.trash.firstOrNull { it.note.id == noteId }?.deletedAtIso?.takeIf { it.isNotBlank() }
                if (fromTrash != null) {
                    resolvedDeletedAt = fromTrash
                } else if (fresh.notes.any { it.id == noteId }) {
                    return NotesInteractOutcome(ok = true, snapshot = fresh)
                } else {
                    return NotesInteractOutcome(ok = false, notFound = true, snapshot = fresh)
                }
            }
        }
        val first = client.restoreNote(noteId, expectedRevision = rev, deletedAtIso = resolvedDeletedAt)
        if (!first.conflict) return first
        val fresh = client.fetchState() ?: return first
        synchronized(metaLock) {
            remoteRevision = fresh.revision
            persistSyncMetaLocked()
        }
        if (fresh.notes.any { it.id == noteId }) {
            return NotesInteractOutcome(ok = true, snapshot = fresh)
        }
        val retryDeletedAt = fresh.trash.firstOrNull { it.note.id == noteId }?.deletedAtIso?.takeIf { it.isNotBlank() }
            ?: return NotesInteractOutcome(ok = false, notFound = true, snapshot = fresh)
        return client.restoreNote(noteId, expectedRevision = fresh.revision, deletedAtIso = retryDeletedAt)
    }

    private fun applyRemoteSnapshotLocked(snapshot: NotesRemoteSnapshot) {
        val currentState = _uiState.value
        val existingById = currentState.notes.associateBy { it.id }
        val editingId = currentState.editingNoteId
        val remoteIds = LinkedHashSet<String>()
        val merged = LinkedHashMap<String, NoteEntry>()

        val (knownSynced, dirtySnapshot, pendingDelSnapshot) = synchronized(metaLock) {
            Triple(syncedRemoteIds.toSet(), dirtyNoteIds.toSet(), pendingDeleteIds.toSet())
        }

        for (remote in snapshot.notes) {
            remoteIds.add(remote.id)
            if (remote.id in pendingDelSnapshot) continue
            val local = existingById[remote.id]
            val resolved = if (local != null && remote.id in dirtySnapshot) {
                local
            } else {
                remote.copy(voiceClips = local?.voiceClips.orEmpty())
            }
            merged[resolved.id] = resolved
            persistence.upsert(resolved)
        }

        val removedIds = mutableSetOf<String>()
        for (local in currentState.notes) {
            if (local.id in merged) continue
            val keepLocalOnly = local.id !in knownSynced || (local.id == editingId && local.id in dirtySnapshot)
            if (keepLocalOnly) {
                merged[local.id] = local
            } else {
                persistence.delete(local.id)
                removedIds.add(local.id)
            }
        }

        val sortedNotes = merged.values.sortedByDescending { it.updatedEpochSec }
        val maxEpoch = sortedNotes.maxOfOrNull { it.updatedEpochSec } ?: 0L
        if (epochClock <= maxEpoch) {
            epochClock = maxEpoch + 1L
        }

        synchronized(metaLock) {
            syncedRemoteIds.clear()
            syncedRemoteIds.addAll(remoteIds)
            remoteRevision = snapshot.revision
            persistSyncMetaLocked()
        }

        _uiState.update { state ->
            val nextEditor = state.editor?.takeUnless { it.noteId in removedIds }
            state.copy(
                notes = sortedNotes,
                trashedNotes = snapshot.trash,
                editor = nextEditor,
            )
        }
    }

    private fun markDirty(noteId: String, immediate: Boolean) {
        synchronized(metaLock) {
            dirtyNoteIds.add(noteId)
            pendingDeleteIds.remove(noteId)
            persistSyncMetaLocked()
        }
        onSyncEvent?.invoke(NotesSyncEvent.Upsert(noteId, immediate = immediate))
    }

    private fun persistSyncMetaLocked() {
        persistence.putMeta(META_SYNC_REMOTE_IDS, NotesJsonCodec.encodeStringSet(syncedRemoteIds))
        persistence.putMeta(META_SYNC_DIRTY_IDS, NotesJsonCodec.encodeStringSet(dirtyNoteIds))
        persistence.putMeta(META_SYNC_PENDING_DELETES, NotesJsonCodec.encodeStringSet(pendingDeleteIds))
        remoteRevision?.let { rev ->
            persistence.putMeta(META_SYNC_REVISION, rev.toString())
        }
    }

    companion object {
        const val COLD_OPEN_BROKER_WAIT_MS = 2_500L
        const val COLD_OPEN_SYNC_TIMEOUT_MS = 5_000L
        private const val META_SYNC_REMOTE_IDS = "sync_remote_ids"
        private const val META_SYNC_DIRTY_IDS = "sync_dirty_ids"
        private const val META_SYNC_PENDING_DELETES = "sync_pending_deletes"
        private const val META_SYNC_REVISION = "sync_remote_revision"
    }
}

object NotesContextBuilder {
    fun fromState(state: NotesUiState): ForegroundContextSnapshot {
        val editing = state.editingNote
        if (editing != null && state.editor?.visit?.publishesDetails == false) {
            return ForegroundContextSnapshot(view = "notes", route = "/notes/editor", screen = "editor", summary = "Note editor")
        }
        return if (editing != null) {
            ForegroundContextSnapshot(
                view = "notes",
                route = "/notes/${editing.id}",
                screen = "editor",
                focusedEntityId = editing.id,
                summary = editing.title.ifBlank { "Untitled note" },
                sensitive = false,
                metadata = mapOf(
                    "pinned" to editing.isPinned.toString(),
                    "checklistCount" to editing.checklist.size.toString(),
                    "uncheckedCount" to editing.uncheckedItems.size.toString(),
                    "voiceClipCount" to editing.voiceClips.size.toString(),
                ),
            )
        } else {
            ForegroundContextSnapshot(
                view = "notes",
                route = "/notes",
                screen = "list",
                summary = if (state.searchQuery.isNotBlank()) {
                    "${state.notes.size} notes (filtered)"
                } else {
                    "${state.notes.size} notes"
                },
                sensitive = false,
                metadata = mapOf(
                    "layout" to if (state.isGridMode) "grid" else "list",
                    "noteCount" to state.notes.size.toString(),
                    "searchActive" to state.searchQuery.isNotBlank().toString(),
                ),
            )
        }
    }
}

object NotesAgentOpenHandler {
    suspend fun apply(
        store: NotesStore,
        verified: VerifiedAgentOpen,
        brokerWaitTimeoutMs: Long = NotesStore.COLD_OPEN_BROKER_WAIT_MS,
        syncTimeoutMs: Long = NotesStore.COLD_OPEN_SYNC_TIMEOUT_MS,
    ): Boolean {
        val target = verified.parseTarget()
        if (target == null || !AlphaAgentOpenRouter.hostMatchesView(target.host, "notes")) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        val first = target.firstSegment()
        val firstLower = first?.lowercase(Locale.ROOT)
        val createTitle = target.queryOrPayload("title").orEmpty()
        val createBody = target.queryOrPayload("body").orEmpty()
        if (firstLower == "new") {
            store.createNote(initialTitle = createTitle, initialBody = createBody, openInEditor = true)
            verified.reply(true, """{"view":"notes","action":"create"}""", null)
            return true
        }
        if (firstLower == "list") {
            store.closeEditor()
            val search = target.queryOrPayload("search", "q")
            if (!search.isNullOrBlank()) {
                store.updateSearch(search)
            }
            verified.reply(true, """{"view":"notes"}""", null)
            return true
        }
        val explicitNoteId = when {
            firstLower == "note" -> target.secondSegment()
            firstLower != null && firstLower != "search" -> first
            else -> target.queryOrPayload("id", "noteId")
        }
        if (!explicitNoteId.isNullOrBlank()) {
            val exists = try {
                store.syncBeforeExplicitNoteOpen(
                    noteId = explicitNoteId,
                    brokerWaitTimeoutMs = brokerWaitTimeoutMs,
                    syncTimeoutMs = syncTimeoutMs,
                )
            } catch (e: CancellationException) {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                throw e
            }
            if (!exists) {
                verified.reply(false, null, "NotFound")
                return false
            }
            store.openNote(explicitNoteId)
            verified.reply(true, """{"view":"notes","noteId":"${BinderJsonCodec.escape(explicitNoteId)}"}""", null)
            return true
        }
        if (firstLower == null && (createTitle.isNotEmpty() || createBody.isNotEmpty())) {
            store.createNote(initialTitle = createTitle, initialBody = createBody, openInEditor = true)
            verified.reply(true, """{"view":"notes","action":"create"}""", null)
            return true
        }
        val search = target.queryOrPayload("search", "q")
        if (!search.isNullOrBlank()) {
            store.closeEditor()
            store.updateSearch(search)
        }
        verified.reply(true, """{"view":"notes"}""", null)
        return true
    }
}

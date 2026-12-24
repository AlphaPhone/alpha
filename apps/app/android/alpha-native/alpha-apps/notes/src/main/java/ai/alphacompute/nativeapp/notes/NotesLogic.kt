package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.NoteAgentAnalysis
import ai.alphacompute.nativeapp.common.ipc.SelectedObjectContext
import ai.alphacompute.nativeapp.common.ipc.TransportMode
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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

internal fun List<ChecklistItem>.withUniqueIds(): List<ChecklistItem> {
    val used = HashSet<String>()
    return map { item ->
        item.copy(id = generateSequence(0) { it + 1 }.map { if (it == 0) item.id else "${item.id}-$it" }.first(used::add))
    }
}

data class VoiceNoteClip(
    val id: String,
    val filePath: String,
    val durationMs: Long,
    val createdEpochSec: Long,
    val transcript: String = "",
    val draftTranscript: String = "",
)

internal data class PendingVoiceSave(val noteId: String, val revision: Long, val clips: List<VoiceNoteClip>)

internal fun NotesUiState.recordingTarget(visit: NotesEditorVisit): String? =
    editingNote?.id?.takeIf { editor?.visit === visit && voiceRecording == null }

internal enum class RecordingAction { PAUSE, RESUME, REVIEW, KEEP, DISCARD }

data class VoiceRecordingUiState(
    val noteId: String,
    val isRecording: Boolean = false,
    val elapsedMs: Long = 0L,
    val levels: List<Float> = emptyList(),
    val take: Any = Any(),
    val paused: Boolean = false,
    val resumeBlocked: Boolean = false,
    val discardReview: Any? = null,
    val recoveredClip: String? = null,
    val damaged: Boolean = false,
    val errorMessage: String? = null,
)

internal fun VoiceRecordingUiState.withLevel(elapsed: Long, level: Float) = copy(
    elapsedMs = elapsed.coerceAtLeast(0L),
    levels = (levels + level.coerceIn(0.08f, 1f)).takeLast(NotesVoiceContract.MAX_WAVEFORM_BARS),
)

data class VoicePlaybackUiState(
    val clipId: String? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
)

data class NoteFolder(
    val id: String,
    val name: String,
    val createdEpochSec: Long = 0L,
)

object NoteFolderRules {
    const val MAX_NAME_LENGTH = 40
    const val MAX_DRAFT_LENGTH = MAX_NAME_LENGTH + 8
    const val MAX_ID_LENGTH = 128
    const val MAX_FOLDERS = 100

    private val FOLDER_ID_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$")
    private val WHITESPACE_RUN = Regex("\\s+")
    private val SEPARATORS = Regex("[-_]+")

    fun normalizeName(raw: String?): String? {
        if (raw == null) return null
        val collapsed = raw.replace(WHITESPACE_RUN, " ").trim()
        if (collapsed.isEmpty() || collapsed.length > MAX_NAME_LENGTH || collapsed.contains('\u0000')) {
            return null
        }
        return collapsed
    }

    fun canonicalNameKey(name: String): String =
        Normalizer.normalize(name, Normalizer.Form.NFKC).lowercase(Locale.ROOT)

    fun isValidFolderId(id: String?): Boolean =
        !id.isNullOrBlank() && FOLDER_ID_PATTERN.matches(id)

    fun deriveFallbackName(folderId: String): String {
        val stripped = folderId.trim()
            .removePrefix("folder-")
            .removePrefix("folder_")
            .removePrefix("f-")
            .replace(SEPARATORS, " ")
            .replace(WHITESPACE_RUN, " ")
            .trim()
        val candidate = stripped.ifEmpty { "Folder" }
        val capitalized = candidate.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
        }
        return capitalized.take(MAX_NAME_LENGTH).trim().ifEmpty { "Folder" }
    }

    fun deduplicateUniqueName(baseName: String, existing: List<NoteFolder>): String {
        val cleanBase = normalizeName(baseName) ?: "Folder"
        val usedKeys = existing.mapTo(HashSet()) { canonicalNameKey(it.name) }
        if (canonicalNameKey(cleanBase) !in usedKeys) return cleanBase
        for (suffix in 2..MAX_FOLDERS + 2) {
            val tag = " ($suffix)"
            val prefix = cleanBase.take((MAX_NAME_LENGTH - tag.length).coerceAtLeast(1)).trimEnd()
            val candidate = "$prefix$tag"
            if (canonicalNameKey(candidate) !in usedKeys) return candidate
        }
        return cleanBase.take(MAX_NAME_LENGTH)
    }
}

enum class NoteSourceKind { ORDINARY, LINK, VOICE, UNVERIFIED }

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
    val folderId: String? = null,
    val sourceKind: NoteSourceKind = NoteSourceKind.ORDINARY,
) {
    internal val ownerOnly: Boolean
        get() = sourceKind == NoteSourceKind.LINK || sourceKind == NoteSourceKind.UNVERIFIED

    internal val canAddChecklist: Boolean
        get() = sourceKind == NoteSourceKind.ORDINARY

    val uncheckedItems: List<ChecklistItem>
        get() = checklist.filterNot { it.checked }

    val checkedItems: List<ChecklistItem>
        get() = checklist.filter { it.checked }

    internal val hasContent: Boolean
        get() = sourceKind != NoteSourceKind.ORDINARY || title.isNotBlank() || body.isNotBlank() ||
            checklist.any { it.text.isNotBlank() } || voiceClips.isNotEmpty()
}

data class NotesPartitions(
    val pinned: List<NoteEntry>,
    val others: List<NoteEntry>,
) {
    val hasVisibleNotes: Boolean get() = pinned.isNotEmpty() || others.isNotEmpty()
}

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

sealed interface NotesListCover {
    data object BLOCKED : NotesListCover
    class Move(val noteId: String) : NotesListCover
}

sealed interface NotesListMode {
    data object LIST : NotesListMode
    data object SEARCH : NotesListMode
    sealed class Panel(val heading: String) : NotesListMode, NotesListCover
    data object OPTIONS : Panel("Notes options")
    data object TRASH : Panel("Recently deleted")
    class Selecting(val ids: Set<String> = emptySet()) : Panel("Select notes")
    class NewFolder(val name: String = "") : Panel("New folder")
}

data class NotesUiState(
    val notes: List<NoteEntry> = emptyList(),
    val trashedNotes: List<TrashedNoteEntry> = emptyList(),
    val trashUnavailable: Boolean = false,
    val searchQuery: String = "",
    val isGridMode: Boolean = false,
    val listMode: NotesListMode = NotesListMode.LIST,
    val editor: NotesEditor? = null,
    val recentlyDeletedNote: NoteEntry? = null,
    val voiceRecording: VoiceRecordingUiState? = null,
    val voicePlayback: VoicePlaybackUiState = VoicePlaybackUiState(),
    val transcribingClipId: String? = null,
    val retryTranscription: String? = null,
    val voiceStatusMessage: String? = null,
    val hasRecordAudioPermission: Boolean = false,
    val displayedRevision: Int? = null,
    val deletedElsewhere: Set<String> = emptySet(),
    val agentLive: Boolean = false,
    val folders: List<NoteFolder> = emptyList(),
    val selectedFolderId: String? = null,
    val publishesFolderDetails: Boolean = true,
    val moveSheet: NotesListCover.Move? = null,
) {
    val showsSearch: Boolean get() = listMode == NotesListMode.SEARCH

    val editingNoteId: String?
        get() = editor?.noteId

    val editingNote: NoteEntry?
        get() = editingNoteId?.let { id -> notes.firstOrNull { it.id == id } }

    val movingNote: NoteEntry?
        get() = moveSheet?.let { sheet -> notes.singleOrNull { it.id == sheet.noteId } }

    val selectedFolder: NoteFolder?
        get() = selectedFolderId?.let { id -> folders.firstOrNull { it.id == id } }

    fun folderFor(note: NoteEntry): NoteFolder? =
        note.folderId?.let { id -> folders.firstOrNull { it.id == id } }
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
            .filter { it.isNotEmpty() && !body.contains(it) }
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
    fun filterAndPartition(
        notes: List<NoteEntry>,
        query: String,
        folderId: String? = null,
    ): NotesPartitions {
        val folderScoped = if (folderId.isNullOrBlank()) {
            notes
        } else {
            notes.filter { it.folderId == folderId }
        }
        val trimmed = query.trim().lowercase()
        val matching = if (trimmed.isEmpty()) {
            folderScoped
        } else {
            folderScoped.filter { note ->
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

    fun moveToFolder(note: NoteEntry, folderId: String?, updatedEpochSec: Long): NoteEntry {
        return note.copy(
            folderId = folderId,
            updatedEpochSec = updatedEpochSec,
            editedLabel = "Edited just now",
        )
    }

    fun folderNoteCounts(notes: List<NoteEntry>): Map<String, Int> {
        val counts = LinkedHashMap<String, Int>()
        for (note in notes) {
            val id = note.folderId ?: continue
            counts[id] = (counts[id] ?: 0) + 1
        }
        return counts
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
    trashClock: () -> Long = System::currentTimeMillis,
    private val eraseDeviceClip: (String) -> Boolean = { false },
    internal var onSyncEvent: ((NotesSyncEvent) -> Unit)? = null,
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
    private val dirtyFields = LinkedHashMap<String, Set<NoteField>>()
    private val dirtyNoteIds get() = dirtyFields.keys
    private class Creation(val note: NoteEntry, var deleteAsked: Boolean = false, var visit: NotesEditorVisit? = null)
    private var creating: Creation? = null
    /** What the first save of a new note sent, by the note's id: the save may have landed although no answer came. */
    private val firstSent = LinkedHashMap<String, Int>()
    private val pendingDeletes = linkedMapOf<String, Int>()
    private val pendingDeleteIds get() = pendingDeletes.keys
    private val retiredFolderIds = LinkedHashSet<String>()
    private var remoteRevision: Int? = null

    private val deviceTrash = if (agentClient == null) DeviceNotesTrash(persistence, trashClock, eraseDeviceClip) else null
    private var deviceUndo: TrashedNoteEntry? = null
    private var emptyDraft: NoteEntry? = null
    private var idCounter = 200
    private var epochClock = System.currentTimeMillis() / 1_000L

    init {
        val deleted = runCatching { deviceTrash?.read().orEmpty() }
        val loaded = persistence.loadAll().ifEmpty {
            if (initialSeedNotes.isNotEmpty() && deleted.getOrNull()?.isEmpty() == true) {
                persistence.upsertAll(initialSeedNotes)
                persistence.loadAll()
            } else {
                emptyList()
            }
        }
        val retiredAtInit = LinkedHashSet<String>()
        synchronized(metaLock) {
            syncedRemoteIds += NotesJsonCodec.decodeStringSet(persistence.loadMeta(META_SYNC_REMOTE_IDS))
            val changed = NotesJsonCodec.decodeStringSet(persistence.loadMeta(META_SYNC_DIRTY_FIELDS))
            for (id in NotesJsonCodec.decodeStringSet(persistence.loadMeta(META_SYNC_DIRTY_IDS))) {
                dirtyFields[id] = NoteField.entries.filterTo(mutableSetOf()) { "$id:$it" in changed }
                    .ifEmpty { NoteField.entries.toSet() }
            }
            for (sent in NotesJsonCodec.decodeStringSet(persistence.loadMeta(META_SYNC_FIRST_SENT))) {
                val id = sent.substringAfter(':', "")
                if (loaded.any { it.id == id }) firstSent[id] = sent.substringBefore(':').toIntOrNull() ?: continue
            }
            for (review in NotesJsonCodec.decodeStringSet(persistence.loadMeta(META_SYNC_REVIEWED_DELETES))) {
                val revision = review.substringBefore(':').toIntOrNull()?.takeIf { it >= 0 } ?: continue
                val id = review.substringAfter(':', "")
                if (id.isNotBlank()) pendingDeletes[id] = revision
            }
            retiredFolderIds += NotesJsonCodec.decodeStringSet(persistence.loadMeta(META_RETIRED_FOLDER_IDS))
            retiredAtInit += retiredFolderIds
            remoteRevision = persistence.loadMeta(META_SYNC_REVISION)?.toIntOrNull()
        }
        val loadedFolders = persistence.loadFolders()
            .filterNot { it.id in retiredAtInit }
            .toMutableList()
        val knownFolderIds = loadedFolders.mapTo(HashSet()) { it.id }
        val maxExistingEpoch = maxOf(
            loaded.maxOfOrNull { it.updatedEpochSec } ?: 0L,
            deleted.getOrNull()?.maxOfOrNull { it.note.updatedEpochSec } ?: 0L,
            loadedFolders.maxOfOrNull { it.createdEpochSec } ?: 0L,
        )
        if (epochClock <= maxExistingEpoch) {
            epochClock = maxExistingEpoch + 1L
        }
        val reconciledNotes = loaded.map { saved ->
            val note = if (saved.id in syncedRemoteIds) saved.copy(sourceKind = NoteSourceKind.UNVERIFIED) else saved
            val fid = note.folderId
            if (fid != null && fid in retiredAtInit) {
                note.copy(folderId = null).also { persistence.upsert(it) }
            } else {
                if (fid != null && fid !in knownFolderIds && loadedFolders.size < NoteFolderRules.MAX_FOLDERS) {
                    epochClock += 1L
                    val discovered = NoteFolder(
                        id = fid,
                        name = NoteFolderRules.deduplicateUniqueName(
                            NoteFolderRules.deriveFallbackName(fid),
                            loadedFolders,
                        ),
                        createdEpochSec = epochClock,
                    )
                    loadedFolders += discovered
                    knownFolderIds += fid
                    persistence.upsertFolder(discovered)
                }
                note
            }
        }
        _uiState = MutableStateFlow(
            NotesUiState(
                notes = reconciledNotes,
                trashedNotes = deleted.getOrNull().orEmpty(),
                trashUnavailable = deleted.isFailure,
                agentLive = agentClient?.isLive == true,
                folders = loadedFolders,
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
            val after = if (before.searchQuery == query) before else before.copy(
                searchQuery = query,
                listMode = NotesListMode.SEARCH,
            )
            if (_uiState.compareAndSet(before, after)) return after
        }
    }

    internal fun showListMode(mode: NotesListMode, before: NotesUiState = uiState.value): NotesUiState? {
        if (mode is NotesListMode.NewFolder && mode.name.length > NoteFolderRules.MAX_DRAFT_LENGTH) return null
        val after = before.copy(listMode = mode, searchQuery = "")
        return after.takeIf { before.editor == null && uiState.value === before && _uiState.compareAndSet(before, after) }
    }

    internal fun toggleLayoutMode(before: NotesUiState = uiState.value): NotesUiState? {
        if (before.listMode != NotesListMode.OPTIONS || before.editor != null || uiState.value !== before) return null
        val after = before.copy(isGridMode = !before.isGridMode, listMode = NotesListMode.LIST)
        return after.takeIf { _uiState.compareAndSet(before, after) }
    }

    fun selectFolder(folderId: String?) {
        _uiState.update { it.withFolderFilter(folderId, publish = true) }
    }

    private fun NotesUiState.withFolderFilter(folderId: String?, publish: Boolean): NotesUiState {
        val resolved = folderId?.takeIf { id -> folders.any { it.id == id } }
        return copy(selectedFolderId = resolved, publishesFolderDetails = publish || resolved == null)
    }

    internal fun selectFolderFromScreen(before: NotesUiState, folderId: String?): NotesUiState? {
        if (before.editor != null || before.moveSheet != null || before.listMode is NotesListMode.Panel ||
            uiState.value !== before || before.selectedFolderId == folderId ||
            (before.selectedFolderId != null && folderId != null)
        ) return null
        val after = before.withFolderFilter(folderId, publish = false)
        return after.takeIf { it.selectedFolderId == folderId && _uiState.compareAndSet(before, after) }
    }

    internal fun showMoveSheet(noteId: String?, before: NotesUiState = uiState.value): NotesUiState? {
        if (uiState.value !== before || before.listMode is NotesListMode.Panel) return null
        if (noteId == null) {
            if (before.moveSheet == null) return null
        } else {
            if (before.moveSheet != null || before.notes.none { it.id == noteId }) return null
            if (before.editor != null && (before.editor.noteId != noteId || before.editor.analysis != NotesAnalysis.Idle)) return null
        }
        val after = before.copy(
            editor = before.editor?.copy(menuOpen = false),
            moveSheet = noteId?.let { NotesListCover.Move(it) },
        )
        return after.takeIf { _uiState.compareAndSet(before, after) }
    }

    fun toggleFolderFilter(folderId: String) {
        _uiState.update { state ->
            if (state.selectedFolderId == folderId) {
                state.withFolderFilter(null, publish = true)
            } else if (state.folders.any { it.id == folderId }) {
                state.withFolderFilter(folderId, publish = true)
            } else {
                state
            }
        }
    }

    fun clearFolderFilterIfNoteHidden(noteId: String) {
        _uiState.update { state ->
            val activeFilter = state.selectedFolderId ?: return@update state
            val note = state.notes.firstOrNull { it.id == noteId } ?: return@update state
            if (note.folderId == activeFilter) state else state.withFolderFilter(null, publish = true)
        }
    }

    fun resolveFolderByIdOrName(idOrName: String?): NoteFolder? {
        val raw = idOrName?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val folders = _uiState.value.folders
        folders.firstOrNull { it.id == raw }?.let { return it }
        val normalized = NoteFolderRules.normalizeName(raw) ?: return null
        val wantedKey = NoteFolderRules.canonicalNameKey(normalized)
        return folders.firstOrNull { NoteFolderRules.canonicalNameKey(it.name) == wantedKey }
    }

    fun createFolder(rawName: String): NoteFolder? {
        val cleanName = NoteFolderRules.normalizeName(rawName) ?: return null
        val currentFolders = _uiState.value.folders
        if (currentFolders.size >= NoteFolderRules.MAX_FOLDERS) return null
        val targetKey = NoteFolderRules.canonicalNameKey(cleanName)
        if (currentFolders.any { NoteFolderRules.canonicalNameKey(it.name) == targetKey }) {
            return null
        }
        epochClock += 1L
        val retiredSnapshot = synchronized(metaLock) { retiredFolderIds.toSet() }
        val existingIds = currentFolders.mapTo(HashSet()) { it.id }
        var candidateId: String
        do {
            candidateId = "f-${epochClock}-${++idCounter}"
        } while (candidateId in retiredSnapshot || candidateId in existingIds)
        val created = NoteFolder(
            id = candidateId,
            name = cleanName,
            createdEpochSec = epochClock,
        )
        persistence.upsertFolder(created)
        _uiState.update { state ->
            state.copy(folders = state.folders + created)
        }
        return created
    }

    fun renameFolder(folderId: String, rawName: String): NoteFolder? {
        val cleanName = NoteFolderRules.normalizeName(rawName) ?: return null
        val currentFolders = _uiState.value.folders
        val existing = currentFolders.firstOrNull { it.id == folderId } ?: return null
        val targetKey = NoteFolderRules.canonicalNameKey(cleanName)
        if (currentFolders.any { it.id != folderId && NoteFolderRules.canonicalNameKey(it.name) == targetKey }) {
            return null
        }
        val renamed = existing.copy(name = cleanName)
        persistence.upsertFolder(renamed)
        _uiState.update { state ->
            state.copy(
                folders = state.folders.map { folder ->
                    if (folder.id == folderId) renamed else folder
                },
            )
        }
        return renamed
    }

    fun deleteFolder(folderId: String): Boolean {
        val currentState = _uiState.value
        if (currentState.folders.none { it.id == folderId }) return false
        persistence.deleteFolder(folderId)
        synchronized(metaLock) {
            retiredFolderIds.add(folderId)
            persistSyncMetaLocked()
        }
        val affectedNotes = mutableListOf<NoteEntry>()
        _uiState.update { state ->
            val updatedNotes = state.notes.map { note ->
                if (note.folderId == folderId) {
                    epochClock += 1L
                    NotesOrganizer.moveToFolder(note, null, epochClock).also { affectedNotes += it }
                } else {
                    note
                }
            }
            state.copy(
                notes = updatedNotes,
                folders = state.folders.filterNot { it.id == folderId },
                selectedFolderId = if (state.selectedFolderId == folderId) null else state.selectedFolderId,
            )
        }
        if (affectedNotes.isNotEmpty()) {
            persistence.upsertAll(affectedNotes.filterNot { it.id == emptyDraft?.id })
            affectedNotes.forEach { note ->
                if (note.hasContent) {
                    markDirty(note.id, immediate = true, fields = setOf(NoteField.FOLDER))
                }
            }
        }
        return true
    }

    fun moveNoteToFolder(noteId: String, folderId: String?): Boolean {
        val currentState = _uiState.value
        val existing = currentState.notes.firstOrNull { it.id == noteId } ?: return false
        if (folderId != null && currentState.folders.none { it.id == folderId }) {
            return false
        }
        if (existing.folderId == folderId) return true
        epochClock += 1L
        var updatedNote: NoteEntry? = null
        _uiState.update { state ->
            state.copy(
                notes = state.notes.map { note ->
                    if (note.id == noteId) {
                        NotesOrganizer.moveToFolder(note, folderId, epochClock).also { updatedNote = it }
                    } else {
                        note
                    }
                },
            )
        }
        updatedNote?.let { note ->
            keepEdit(note)
            if (note.hasContent) {
                markDirty(note.id, immediate = true, fields = setOf(NoteField.FOLDER))
            }
        }
        return true
    }

    fun openNote(noteId: String) {
        openEditor(NotesEditor(noteId))
    }

    internal fun reopenEditor(noteId: String, publishesDetails: Boolean) {
        val state = _uiState.value
        if (state.editor != null || state.notes.none { it.id == noteId }) return
        openEditor(NotesEditor(noteId, visit = NotesEditorVisit(publishesDetails)), expected = state)
    }

    internal fun openSavedNoteFromScreen(expected: NotesUiState, note: NoteEntry): NotesUiState? {
        if (note.ownerOnly || expected.editor != null || expected.recentlyDeletedNote != null || !note.hasContent ||
            expected.notes.none { it === note }) return null
        return openEditor(NotesEditor(note.id, visit = NotesEditorVisit(publishesDetails = false)), expected)
    }

    private fun openEditor(editor: NotesEditor, expected: NotesUiState? = null): NotesUiState? =
        _uiState.updateAndGet { state ->
            if (expected == null || state === expected) state.copy(
                notes = if (emptyDraft?.id == editor.noteId) state.notes else state.notesWithoutBlank(),
                editor = editor,
                moveSheet = null,
                listMode = if (state.searchQuery.isEmpty()) NotesListMode.LIST else NotesListMode.SEARCH,
                recentlyDeletedNote = null,
            ) else state
        }.takeIf { it.editor === editor }

    private fun NotesUiState.notesWithoutBlank(): List<NoteEntry> =
        notes.filterNot { it.id == emptyDraft?.id && !it.hasContent && !it.isPinned }

    fun setEditorMenuOpen(open: Boolean) {
        _uiState.update { state ->
            val editor = state.editor ?: return@update state
            state.copy(editor = editor.copy(menuOpen = open))
        }
    }

    // spec/app/notes/editor.md, "Closing the editor keeps an unsaved draft for later, and lets go of a saved one"
    internal fun blankForRotation(): NoteEntry? = emptyDraft?.takeIf { it.id == _uiState.value.editingNoteId }

    internal fun resumeBlank(note: NoteEntry) {
        val state = _uiState.value
        if (state.editor != null || note.hasContent || note.isPinned || state.notes.any { it.id == note.id } ||
            state.trashedNotes.any { it.note.id == note.id }) return
        epochClock = maxOf(epochClock, note.updatedEpochSec)
        emptyDraft = note
        _uiState.update { it.copy(notes = listOf(note) + it.notes) }
    }

    private fun keepEdit(note: NoteEntry) {
        if (emptyDraft?.id == note.id && !note.hasContent && !note.isPinned) {
            emptyDraft = note
            return
        }
        persistence.upsert(note)
        if (emptyDraft?.id == note.id) emptyDraft = null
    }

    fun closeEditor() {
        forgetDeferredDelete()
        val target = _uiState.value.editingNote
        if (target != null && target.id == emptyDraft?.id && !target.hasContent && !target.isPinned) {
            emptyDraft = null
            _uiState.update { it.copy(notes = it.notes - target, editor = null, moveSheet = null) }
            return
        }
        val shouldFlush = target != null && synchronized(metaLock) { target.id in dirtyNoteIds }
        _uiState.update { it.copy(editor = null, moveSheet = null) }
        if (target != null && shouldFlush) onSyncEvent?.invoke(NotesSyncEvent.Upsert(target.id, immediate = true))
    }

    // spec/app/notes/editor.md, "More over a new note offers Share, Pin and Delete"
    private fun defaultTitle(): String {
        val state = uiState.value
        val titles = state.notes.asSequence() + state.trashedNotes.asSequence().map { it.note }
        val numbered = Regex("""new note\s+#?([0-9]+)""")
        val highest = titles.maxOfOrNull {
            val title = it.title.trim().lowercase()
            if (title == "new note") 1L else numbered.matchEntire(title)?.groupValues?.get(1)
                ?.toLongOrNull()?.takeIf { n -> n in 1..9_007_199_254_740_991L } ?: 0L
        } ?: 0L
        return if (highest == 0L) "New note" else "New note ${highest + 1}"
    }

    internal fun prepareShare(shown: NoteEntry): NoteEntry? {
        if (uiState.value.editingNote != shown) return null
        if (shown.id == emptyDraft?.id && !shown.hasContent) updateNoteTitle(shown.id, defaultTitle())
        return uiState.value.editingNote?.takeIf { it.id == shown.id }
    }

    fun createNote(
        initialTitle: String = "",
        initialBody: String = "",
        openInEditor: Boolean = true,
        folderId: String? = _uiState.value.selectedFolderId,
    ): String {
        epochClock += 1L
        val id = if (agentClient == null) "note-${epochClock}-${++idCounter}" else newAccountId()
        val resolvedFolderId = folderId?.takeIf { candidate ->
            _uiState.value.folders.any { it.id == candidate }
        }
        val fresh = NoteEntry(
            id = id,
            title = initialTitle,
            body = initialBody,
            updatedEpochSec = epochClock,
            editedLabel = "Edited just now",
            folderId = resolvedFolderId,
        )
        if (openInEditor) _uiState.update { it.copy(notes = it.notesWithoutBlank()) }
        if (openInEditor && !fresh.hasContent) emptyDraft = fresh else persistence.upsert(fresh)
        _uiState.update { state ->
            state.copy(
                notes = listOf(fresh) + state.notes,
                editor = if (openInEditor) NotesEditor(id) else state.editor?.clearReadyAnalysis(),
                moveSheet = if (openInEditor) null else state.moveSheet,
                listMode = if (openInEditor && state.searchQuery.isEmpty()) NotesListMode.LIST else state.listMode,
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
        val title = if (noteId == emptyDraft?.id) defaultTitle() else null
        _uiState.update { state ->
            state.copy(
                notes = state.notes.map { note ->
                    if (note.id == noteId) {
                        val original = if (title != null && !note.hasContent) note.copy(title = title) else note
                        NotesOrganizer.togglePin(original, epochClock).also { updatedNote = it }
                    } else {
                        note
                    }
                },
            )
        }
        updatedNote?.let { note ->
            keepEdit(note)
            if (note.hasContent) markDirty(note.id, immediate = true, fields = setOf(NoteField.PIN))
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
            keepEdit(note)
            if (note.hasContent) markDirty(note.id, immediate = true, fields = setOf(NoteField.ITEMS))
        }
    }

    fun addChecklistItem(noteId: String, text: String = "") {
        if (_uiState.value.notes.none { it.id == noteId && it.canAddChecklist }) return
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
        if (!note.canAddChecklist) return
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

    internal fun waitingToDelete(noteId: String): Boolean = creating?.let { it.note.id == noteId && it.deleteAsked } == true

    internal fun forgetDeferredDelete() {
        creating?.deleteAsked = false
    }

    private fun keepReviewedDelete(local: NoteEntry, remoteId: String, revision: Int): Boolean {
        val next = pendingDeletes + (remoteId to revision)
        return runCatching {
            persistence.atomic {
                check(persistence.findNote(local.id)?.copy(sourceKind = local.sourceKind) == local)
                persistDeletes(next)
                dropKeepingClips(local, remoteId)
            }
            pendingDeletes[remoteId] = revision
            true
        }.getOrDefault(false)
    }

    private fun dropKeepingClips(note: NoteEntry, remoteId: String = note.id) = persistence.atomic {
        persistence.delete(note.id)
        if (note.voiceClips.isNotEmpty()) {
            persistence.loadTrash().filter { it.note.id == remoteId }.forEach(persistence::dropTrash)
            persistence.putTrash(TrashedNoteEntry(note.copy(id = remoteId), deletedAtIso = ""))
        }
    }

    // spec/app/notes/trash.md, "The recording of an erased voice note is erased after it, and its outcome is kept honestly"
    private fun eraseClipsOfErasedNotes(snapshot: NotesRemoteSnapshot) {
        val state = _uiState.value
        val held = (snapshot.notes + snapshot.trash.map { it.note }).mapTo(HashSet()) { it.id }
        val undoable = state.recentlyDeletedNote?.voiceClips.orEmpty()
        for (kept in persistence.loadTrash()) {
            val clips = kept.note.voiceClips
            if (kept.note.id in held || clips.any { it in undoable }) continue
            val live = (state.notes + (persistence.loadTrash() - kept).map { it.note })
                .flatMap { it.voiceClips }.mapTo(HashSet()) { it.filePath }
            if (clips.all { it.filePath in live || eraseDeviceClip(it.filePath) }) persistence.dropTrash(kept)
        }
    }

    // spec/app/notes/editor.md, "When the note was deleted meanwhile, only the owner keeps the draft as a new note or discards it"
    internal fun keepAsNew(shown: NoteEntry): Boolean {
        val state = _uiState.value
        return shown.id in state.deletedElsewhere && state.notes.any { it === shown } && keepApart(shown)
    }

    private fun keepApart(shown: NoteEntry): Boolean {
        val fresh = shown.copy(id = newAccountId(), sourceKind = NoteSourceKind.ORDINARY)
        runCatching {
            persistence.atomic {
                persistence.upsert(fresh)
                persistence.delete(shown.id)
            }
        }.onFailure { return false }
        synchronized(metaLock) {
            syncedRemoteIds.remove(shown.id)
            dirtyFields.remove(shown.id)
        }
        renumberNote(shown.id, fresh)
        markDirty(fresh.id, immediate = true)
        return true
    }

    private fun newAccountId() = "note-${UUID.randomUUID()}"

    private fun renumberNote(oldId: String, note: NoteEntry) = _uiState.update { state ->
        state.copy(
            notes = state.notes.filterNot { it.id == note.id }.map { if (it.id == oldId) note else it },
            editor = state.editor?.let { if (it.noteId == oldId) it.copy(noteId = note.id) else it },
            moveSheet = state.moveSheet?.takeUnless { it.noteId == oldId },
            voiceRecording = state.voiceRecording?.let { if (it.noteId == oldId) it.copy(noteId = note.id) else it },
            recentlyDeletedNote = state.recentlyDeletedNote?.let { if (it.id == oldId) it.copy(id = note.id) else it },
            deletedElsewhere = state.deletedElsewhere - oldId,
        )
    }

    fun deleteNote(noteId: String) {
        val state = _uiState.value
        val deleted = state.notes.firstOrNull { it.id == noteId } ?: return
        if (deleted.id == emptyDraft?.id && !deleted.hasContent) {
            if (uiState.value.editingNoteId == noteId) closeEditor()
            return
        }
        val trash = deviceTrash
        val gone = noteId in state.deletedElsewhere
        val moved = if (trash == null) {
            val pending = creating
            if (pending?.note?.id == noteId) {
                pending.deleteAsked = pending.note == deleted
                pending.visit = state.editor?.takeIf { it.noteId == noteId }?.visit
                return
            }
            if (noteId in syncedRemoteIds && !gone) {
                val reviewed = state.displayedRevision ?: return
                if (noteId in dirtyNoteIds || !keepReviewedDelete(deleted, noteId, reviewed)) return
            } else {
                dropKeepingClips(deleted)
                syncedRemoteIds.remove(noteId)
            }
            null
        } else {
            runCatching { trash.move(deleted) }.getOrElse { return }
        }
        deviceUndo = moved
        val shouldSyncDelete = synchronized(metaLock) {
            dirtyNoteIds.remove(noteId)
            val isRemote = noteId in syncedRemoteIds
            persistSyncMetaLocked()
            isRemote
        }
        _uiState.update { state ->
            state.copy(
                notes = state.notes.filterNot { it.id == noteId },
                editor = state.editor?.takeUnless { it.noteId == noteId }?.clearReadyAnalysis(),
                moveSheet = state.moveSheet?.takeUnless { it.noteId == noteId },
                recentlyDeletedNote = if (gone) deleted.copy(id = newAccountId(), sourceKind = NoteSourceKind.ORDINARY) else deleted,
                deletedElsewhere = state.deletedElsewhere - noteId,
                trashedNotes = if (moved == null) state.trashedNotes else listOf(moved) + state.trashedNotes,
            )
        }
        if (shouldSyncDelete) {
            onSyncEvent?.invoke(NotesSyncEvent.Delete(noteId))
        }
    }

    fun undoDelete() {
        val rawDeleted = _uiState.value.recentlyDeletedNote ?: return
        if (deviceTrash != null) {
            deviceUndo?.takeIf { it.note == rawDeleted }?.let(::restoreDeviceNote)
            return
        }
        if (_uiState.value.notes.any { it.id == rawDeleted.id }) return
        val activeFolderIds = _uiState.value.folders.mapTo(HashSet()) { it.id }
        val deleted = if (rawDeleted.folderId != null && rawDeleted.folderId !in activeFolderIds) {
            rawDeleted.copy(folderId = null)
        } else {
            rawDeleted
        }
        val trashedEntry = _uiState.value.trashedNotes.firstOrNull { it.note.id == deleted.id }
        persistence.upsert(deleted)
        val isRemoteOrTrashed = synchronized(metaLock) {
            val wasPendingDelete = pendingDeleteIds.remove(deleted.id)
            val knownRemote = deleted.id in syncedRemoteIds || wasPendingDelete || trashedEntry != null
            if (!knownRemote && deleted.hasContent) {
                dirtyFields[deleted.id] = NoteField.entries.toSet()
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
        deviceUndo = null
        _uiState.update { it.copy(recentlyDeletedNote = null) }
    }

    internal suspend fun askAlphaAboutNote(visit: NotesEditorVisit) {
        val pending = NotesAnalysis.Pending()
        val previous = _uiState.getAndUpdate { state ->
            val editor = state.editor
            if (editor?.visit === visit && state.editingNote?.ownerOnly == false) {
                state.copy(editor = editor.copy(analysis = pending))
            } else state
        }
        val note = previous.editingNote?.takeIf { !it.ownerOnly && previous.editor?.visit === visit } ?: return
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

    fun beginVoiceRecording(noteId: String, foregroundOnly: Boolean = false) {
        _uiState.update { state ->
            state.copy(
                voiceRecording = VoiceRecordingUiState(
                    noteId = noteId,
                    isRecording = true,
                    elapsedMs = 0L,
                    levels = emptyList(),
                ),
                voiceStatusMessage = if (foregroundOnly) {
                    "Recording stops when you leave Notes. Allow notifications to keep recording in the background."
                } else null,
            )
        }
    }

    // spec/app/notes/recording.md, "The owner reviews the current take before discarding it"
    internal fun reviewVoiceDiscard(shown: VoiceRecordingUiState, open: Boolean): Boolean {
        val state = uiState.value
        val active = state.voiceRecording ?: return false
        if (!active.isRecording || active.take !== shown.take || active.discardReview !== shown.discardReview ||
            active.noteId != state.editingNoteId || open == (active.discardReview != null)
        ) return false
        _uiState.value = state.copy(voiceRecording = active.copy(discardReview = if (open) Any() else null))
        return true
    }

    internal fun confirmVoiceDiscard(shown: VoiceRecordingUiState, retire: () -> Boolean = { true }): Boolean {
        if (shown.discardReview == null || !reviewVoiceDiscard(shown, false)) return false
        if (!retire()) {
            _uiState.update { it.copy(voiceStatusMessage = "Could not discard this recording. Try again.") }
            return false
        }
        cancelVoiceRecording("Voice recording discarded.")
        return true
    }

    internal fun setRecordingPaused(shown: VoiceRecordingUiState, paused: Boolean, blocked: Boolean, elapsedMs: Long) {
        _uiState.update { state ->
            val current = state.voiceRecording ?: return@update state
            if (current.take !== shown.take || (!paused && blocked)) return@update state
            state.copy(voiceRecording = current.copy(
                paused = paused, resumeBlocked = blocked, elapsedMs = maxOf(current.elapsedMs, elapsedMs),
            ))
        }
    }

    fun updateVoiceRecordingMeter(elapsedMs: Long, normalizedLevel: Float) {
        _uiState.update { state ->
            val active = state.voiceRecording ?: return@update state
            if (!active.isRecording || active.paused) return@update state
            state.copy(voiceRecording = active.withLevel(elapsedMs, normalizedLevel))
        }
    }

    private val pendingVoiceSaves = mutableMapOf<String, Long>()
    internal var voiceStored: ((VoiceNoteClip) -> Unit)? = null

    // spec/app/notes/recording.md, "Story: Pick up a recording a crash cut off"
    internal fun offerInterrupted(recorder: NotesVoiceRecorder) {
        val state = uiState.value
        if (state.voiceRecording != null || pendingVoiceSaves.isNotEmpty()) return
        val known = state.notes.flatMap { it.voiceClips } + state.trashedNotes.flatMap { it.note.voiceClips }
        val found = recorder.recover(known) ?: return
        val note = state.notes.singleOrNull { it.id == found.note }
        val id = if (note != null) {
            if (state.editingNoteId != note.id) openNote(note.id)
            note.id
        } else {
            createNote(folderId = null)
        }
        _uiState.update {
            it.copy(
                voiceRecording = VoiceRecordingUiState(
                    noteId = id, isRecording = true, paused = true, elapsedMs = found.elapsed,
                    recoveredClip = found.clip, damaged = found.damaged, resumeBlocked = found.damaged,
                ),
                voiceStatusMessage = if (found.damaged) "Recording damaged. Only Discard is available." else null,
            )
        }
    }

    internal fun keepInterrupted(shown: VoiceRecordingUiState, recorder: NotesVoiceRecorder) {
        val state = uiState.value
        val id = shown.recoveredClip ?: return
        if (shown.damaged || state.voiceRecording !== shown || shown.noteId != state.editingNoteId) return
        val saved = recorder.submitRecovered()
        if (saved == null) {
            _uiState.update { it.copy(voiceStatusMessage = "Could not save this recording. Check free storage.") }
            return
        }
        finishVoiceRecording(shown.noteId, saved.filePath, saved.durationMs, id)
    }

    internal fun recoverable(visit: NotesEditorVisit): VoiceRecordingUiState? {
        val state = uiState.value
        return state.voiceRecording?.takeIf {
            state.editor?.visit === visit && state.editingNoteId == it.noteId && it.paused &&
                it.recoveredClip != null && !it.damaged
        }
    }

    internal fun pendingVoiceSave(): PendingVoiceSave? {
        val note = _uiState.value.editingNote ?: return null
        val clips = note.voiceClips.filter { it.id in pendingVoiceSaves && it.transcript.isEmpty() }
        val first = clips.firstOrNull() ?: return null
        return PendingVoiceSave(note.id, pendingVoiceSaves.getValue(first.id), clips)
    }

    internal fun restoreVoiceSave(pending: PendingVoiceSave) {
        val state = _uiState.value
        val note = state.editingNote ?: return
        if (pending.noteId != note.id || pending.revision != note.updatedEpochSec || pending.clips.isEmpty()) return
        for (clip in pending.clips) {
            if (state.notes.any { n -> n.voiceClips.any { it.id == clip.id || it.filePath == clip.filePath } }) return
            if (!runCatching { java.io.File(clip.filePath).let { it.isFile && it.length() > 0 } }.getOrDefault(false)) return
        }
        epochClock = maxOf(epochClock, pending.clips.maxOf { it.createdEpochSec }) + 1L
        appendRecordings(note, pending.clips)
    }

    private fun keepVoiceNote(note: NoteEntry): Boolean = try {
        keepEdit(note)
        note.voiceClips.forEach {
            pendingVoiceSaves.remove(it.id)
            voiceStored?.invoke(it)
        }
        true
    } catch (_: Exception) {
        false
    }

    internal fun retryVoiceSaves() {
        if (pendingVoiceSaves.isEmpty()) return
        val state = _uiState.value
        for (note in state.notes) {
            if (note.voiceClips.none { it.id in pendingVoiceSaves }) continue
            if (keepVoiceNote(note) && state.editingNoteId == note.id) {
                _uiState.update { it.copy(voiceStatusMessage = "Voice recording saved.") }
            }
        }
    }

    fun finishVoiceRecording(
        noteId: String,
        filePath: String,
        durationMs: Long,
        clipId: String? = null,
    ): VoiceNoteClip? {
        val state = _uiState.value
        if (state.voiceRecording?.noteId != noteId) return null
        val note = state.notes.singleOrNull { it.id == noteId }
        if (filePath.isBlank() || note == null ||
            note.voiceClips.any { it.id == clipId || it.filePath == filePath }
        ) {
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
        return clip.takeIf { appendRecordings(note, listOf(clip)) }
    }

    private fun appendRecordings(note: NoteEntry, clips: List<VoiceNoteClip>): Boolean {
        val changed = note.copy(
            voiceClips = note.voiceClips + clips,
            editedLabel = "Edited just now",
            updatedEpochSec = epochClock,
        )
        val saved = keepVoiceNote(changed)
        if (!saved) clips.forEach { pendingVoiceSaves[it.id] = note.updatedEpochSec }
        _uiState.update { current ->
            current.copy(
                notes = current.notes.map { if (it === note) changed else it },
                voiceRecording = null,
                voiceStatusMessage = if (saved) {
                    "Voice recording saved (${NotesTranscriptionCodec.formatDuration(clips.last().durationMs)})"
                } else {
                    "Recording not saved. Free up storage and return to Notes to retry before closing it."
                },
            )
        }
        return saved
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

    fun removeVoiceClip(noteId: String, clipId: String): Boolean {
        val note = _uiState.value.notes.singleOrNull { it.id == noteId } ?: return false
        val clip = note.voiceClips.singleOrNull { it.id == clipId } ?: return false
        val changed = note.copy(
            voiceClips = note.voiceClips - clip,
            editedLabel = "Edited just now",
            updatedEpochSec = ++epochClock,
        )
        val saved = keepVoiceNote(changed)
        if (saved && pendingVoiceSaves.remove(clipId) != null) voiceStored?.invoke(clip)
        _uiState.update { state ->
            val clearedPlayback = if (state.voicePlayback.clipId == clipId) {
                VoicePlaybackUiState()
            } else {
                state.voicePlayback
            }
            state.copy(
                notes = if (saved) state.notes.map { if (it === note) changed else it } else state.notes,
                voicePlayback = clearedPlayback,
                voiceStatusMessage = if (saved) null else "Recording could not be removed.",
            )
        }
        return saved
    }

    private var speechAttempt: Any? = null

    // spec/app/notes/voice.md, "The owner cancels a transcription, and only the owner's Try again transcribes after a failure or a cancel"
    internal fun cancelTranscription() {
        val clip = uiState.value.transcribingClipId ?: return
        speechAttempt = null
        _uiState.update { it.copy(transcribingClipId = null, retryTranscription = clip, voiceStatusMessage = null) }
    }

    suspend fun transcribeVoiceClip(
        noteId: String, clipId: String,
        transcriber: NotesVoiceTranscriber = voiceTranscriber,
        current: () -> Boolean = { true },
    ): Boolean {
        val start = uiState.value
        val visit = start.editor?.visit ?: return false
        if (start.editingNoteId != noteId || start.transcribingClipId != null || start.voicePlayback.isPlaying ||
            start.voiceRecording != null || clipId in pendingVoiceSaves || !current()
        ) return false
        val clip = start.editingNote?.voiceClips?.singleOrNull { it.id == clipId } ?: return false
        if (clip.draftTranscript.isNotEmpty()) return false
        val attempt = Any()
        speechAttempt = attempt
        _uiState.update { it.copy(transcribingClipId = clipId, voiceStatusMessage = null) }
        val result = try {
            transcriber.transcribeFile(clip.filePath)
        } catch (cancelled: CancellationException) {
            if (speechAttempt === attempt) cancelTranscription()
            throw cancelled
        } catch (_: Exception) {
            VoiceTranscriptionResult.Unavailable("Local transcription is unavailable.")
        }
        if (speechAttempt !== attempt) return false
        val state = uiState.value
        val target = state.editingNote
        if (!current() || state.editor?.visit !== visit || target == null || target.voiceClips.none { it === clip } ||
            state.voiceRecording != null
        ) {
            cancelTranscription()
            return false
        }
        speechAttempt = null
        val words = (result as? VoiceTranscriptionResult.Success)?.takeIf { it.local }?.text?.trim().orEmpty()
        val staged = target.copy(voiceClips = target.voiceClips.map {
            if (it === clip) it.copy(draftTranscript = words) else it
        })
        if (words.isEmpty() || !keepVoiceNote(staged)) {
            val reason = (result as? VoiceTranscriptionResult.Unavailable)?.reason ?: "Could not keep the transcript on this device."
            _uiState.update { it.copy(transcribingClipId = null, retryTranscription = clipId, voiceStatusMessage = reason) }
            return false
        }
        _uiState.update {
            it.copy(
                notes = it.notes.map { note -> if (note === target) staged else note },
                transcribingClipId = null,
                retryTranscription = null,
                voiceStatusMessage = "Transcript ready to review.",
            )
        }
        return true
    }

    // spec/app/notes/voice.md, "The owner reads the new transcript, and adding it writes it to the note only as it was shown"
    internal fun addTranscript(note: NoteEntry, clip: VoiceNoteClip, visit: NotesEditorVisit): Boolean {
        val state = uiState.value
        if (state.editor?.visit !== visit || state.editingNote !== note || note.voiceClips.none { it === clip } ||
            clip.draftTranscript.isBlank() || state.transcribingClipId != null || state.voiceRecording != null
        ) return false
        val words = clip.draftTranscript
        val body = when {
            note.body.isBlank() -> words
            words in note.body -> note.body
            else -> note.body.trimEnd() + "\n\n" + words
        }
        val changed = note.copy(
            body = body,
            voiceClips = note.voiceClips.map {
                if (it === clip) it.copy(transcript = words, draftTranscript = "") else it
            },
            updatedEpochSec = ++epochClock,
            editedLabel = "Edited just now",
        )
        if (!keepVoiceNote(changed)) {
            _uiState.update { it.copy(voiceStatusMessage = "Could not add the transcript. Check free storage and try again.") }
            return false
        }
        _uiState.update {
            it.copy(
                notes = it.notes.map { entry -> if (entry === note) changed else entry },
                voiceStatusMessage = "Transcript added to note.",
            )
        }
        if (body != note.body) {
            try {
                markDirty(note.id, immediate = false, fields = changedWords(note, changed))
            } catch (_: Exception) {
                _uiState.update { it.copy(voiceStatusMessage = "Transcript saved on this device. Sync is pending.") }
            }
        }
        return true
    }

    fun clearVoiceStatusMessage() {
        _uiState.update { it.copy(voiceStatusMessage = null) }
    }

    /** The words that changed, both title and body when the agent, which splits a note after its first line, would not keep that title apart. */
    private fun changedWords(before: NoteEntry, after: NoteEntry): Set<NoteField> {
        val changed = buildSet {
            if (after.title != before.title) add(NoteField.TITLE)
            if (after.body != before.body) add(NoteField.BODY)
        }
        val split = listOf(before.title.trim(), after.title.trim()).any {
            it.isEmpty() || '\n' in it || it.length > NotesJsonCodec.MAX_TITLE
        }
        return if (split && changed.isNotEmpty()) setOf(NoteField.TITLE, NoteField.BODY) else changed
    }

    private fun mutateNote(noteId: String, transform: (NoteEntry) -> NoteEntry) {
        epochClock += 1L
        var updatedNote: NoteEntry? = null
        var fields = emptySet<NoteField>()
        _uiState.update { state ->
            state.copy(
                notes = state.notes.map { note ->
                    if (note.id == noteId) {
                        transform(note).copy(updatedEpochSec = epochClock).also { edited ->
                            fields = buildSet {
                                addAll(changedWords(note, edited))
                                if (edited.tint != note.tint) add(NoteField.TINT)
                                if (edited.checklist != note.checklist) add(NoteField.ITEMS)
                            }
                            updatedNote = edited
                        }
                    } else {
                        note
                    }
                },
            )
        }
        updatedNote?.let { note ->
            keepEdit(note)
            if (fields.isNotEmpty() && (note.hasContent || synchronized(metaLock) { note.id in syncedRemoteIds })) {
                markDirty(note.id, immediate = false, fields = fields)
            }
        }
    }

    fun pendingDirtyNoteIds(): List<String> = synchronized(metaLock) { dirtyNoteIds.toList() }

    suspend fun syncWithAgent(): Boolean {
        val client = agentClient ?: return false
        if (!client.isLive) {
            setAgentLive(false)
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
        forceRefresh: Boolean = false,
    ): Boolean {
        if (!forceRefresh && uiState.value.notes.any { it.id == noteId && it.sourceKind != NoteSourceKind.UNVERIFIED }) return true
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

    private suspend fun fetchCurrent(client: NotesAgentClient): NotesRemoteSnapshot? {
        val snapshot = client.fetchState() ?: return null
        synchronized(metaLock) {
            val known = remoteRevision ?: return snapshot
            if (snapshot.revision < known) return null
            if (snapshot.revision == known) {
                val active = snapshot.notes.mapTo(HashSet()) { it.id }
                if (_uiState.value.notes.any { it.id in syncedRemoteIds && it.id !in dirtyNoteIds && it.id !in active }) return null
            }
        }
        return snapshot
    }

    private suspend fun ensureRevision(client: NotesAgentClient): Boolean {
        if (synchronized(metaLock) { remoteRevision } != null) return true
        val current = fetchCurrent(client) ?: return false
        synchronized(metaLock) {
            remoteRevision = current.revision
            persistSyncMetaLocked()
        }
        return true
    }

    private suspend fun runSyncPass(client: NotesAgentClient): Boolean {
        return syncMutex.withLock {
            setAgentLive(true)
            var applied = false
            try {
                var snapshot = fetchCurrent(client) ?: return@withLock false
                var complete = true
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
                    val outcome = deleteReviewedLocked(client, delId)
                    if (outcome.ok) {
                        synchronized(metaLock) {
                            pendingDeleteIds.remove(delId)
                            syncedRemoteIds.remove(delId)
                            outcome.snapshot?.let { remoteRevision = it.revision }
                            persistSyncMetaLocked()
                        }
                        outcome.snapshot?.let { snapshot = it }
                    } else {
                        complete = false
                    }
                }

                val localNotes = _uiState.value.notes
                val toPush = synchronized(metaLock) {
                    localNotes.filter { note ->
                        if (note.id in syncedRemoteIds) note.id in dirtyNoteIds else note.hasContent
                    }
                }
                for (local in toPush) {
                    val pushed = pushUpsertInternalLocked(client, local.id)
                    if (pushed != null) snapshot = pushed else complete = false
                }

                if (snapshot.revision < synchronized(metaLock) { remoteRevision ?: 0 }) return@withLock false
                applyRemoteSnapshotLocked(snapshot)
                applied = true
                complete
            } finally {
                if (!applied) _uiState.update { it.copy(displayedRevision = null) }
                setAgentLive(client.isLive)
            }
        }
    }

    suspend fun pushUpsert(noteId: String): Boolean {
        val client = agentClient ?: return false
        if (!client.isLive) return false
        return syncMutex.withLock {
            if (!ensureRevision(client)) return@withLock false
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
            if (!ensureRevision(client)) return@withLock false
            val outcome = deleteReviewedLocked(client, noteId)
            if (outcome.ok) {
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

    private fun updateDeviceTrash(entries: List<TrashedNoteEntry>) {
        deviceUndo = deviceUndo?.takeIf { it.note == uiState.value.recentlyDeletedNote && it in entries }
        _uiState.update { it.copy(trashedNotes = entries, trashUnavailable = false, recentlyDeletedNote = deviceUndo?.note) }
    }

    internal fun maintainDeviceTrash() {
        val trash = deviceTrash ?: return
        runCatching { trash.read() }.onSuccess(::updateDeviceTrash).onFailure {
            deviceUndo = null
            _uiState.update { it.copy(trashedNotes = emptyList(), trashUnavailable = true, recentlyDeletedNote = null) }
        }
    }

    private fun restoreDeviceNote(entry: TrashedNoteEntry): Boolean {
        val trash = deviceTrash ?: return false
        if (_uiState.value.notes.any { it.id == entry.note.id }) return false
        val restored = runCatching { trash.restore(entry) }.getOrNull() ?: return false
        if (deviceUndo == entry) deviceUndo = null
        _uiState.update { state ->
            state.copy(
                notes = listOf(restored) + state.notes,
                trashedNotes = state.trashedNotes - entry,
                recentlyDeletedNote = deviceUndo?.note,
            )
        }
        return true
    }

    suspend fun restoreTrashedNote(noteId: String, deletedAtIso: String? = null): Boolean {
        if (deviceTrash != null) {
            val entry = uiState.value.trashedNotes.singleOrNull { it.note.id == noteId && it.deletedAtIso == deletedAtIso }
            return entry != null && restoreDeviceNote(entry)
        }
        return restoreSelected(NoteTarget(noteId, byTitle = false), deletedAtIso) != null
    }

    internal suspend fun restoreForAgent(target: NoteTarget): String? {
        val state = _uiState.value
        val matches = state.trashedNotes.filter { target.matches(it.note) }
        val recent = state.recentlyDeletedNote?.takeIf(target::matches)
        if (matches.size > 1 || matches.any { it.note.ownerOnly || (recent != null && recent.id != it.note.id) }) return null
        val shown = matches.singleOrNull()
        if ((shown == null || deviceTrash != null) && recent != null) {
            if (recent.ownerOnly) return null
            undoDelete()
            return recent.id.takeIf { id -> uiState.value.notes.any { it.id == id } }
        }
        return restoreSelected(target, shown?.deletedAtIso, forAgent = true, expectedId = shown?.note?.id)
    }

    private suspend fun restoreSelected(
        target: NoteTarget,
        deletedAtIso: String?,
        forAgent: Boolean = false,
        expectedId: String? = null,
    ): String? {
        val client = agentClient ?: return null
        if (!client.isLive) return null
        return syncMutex.withLock {
            val fresh = fetchCurrent(client) ?: return@withLock null
            synchronized(metaLock) {
                remoteRevision = fresh.revision
                persistSyncMetaLocked()
            }
            val matchedTrash = fresh.trash.singleOrNull { target.matches(it.note) } ?: return@withLock null
            if (forAgent && matchedTrash.note.ownerOnly) return@withLock null
            if (expectedId != null && matchedTrash.note.id != expectedId) return@withLock null
            val resolvedNoteId = matchedTrash.note.id
            if (uiState.value.notes.any { it.id == resolvedNoteId } || fresh.notes.any { it.id == resolvedNoteId }) return@withLock null
            val resolvedDeletedAt = matchedTrash.deletedAtIso
            if (!deletedAtIso.isNullOrBlank() && deletedAtIso != resolvedDeletedAt) return@withLock null
            val outcome = restoreWithConflictRetryLocked(client, resolvedNoteId, resolvedDeletedAt)
            if (!outcome.ok) return@withLock null
            synchronized(metaLock) {
                pendingDeleteIds.remove(resolvedNoteId)
                syncedRemoteIds.add(resolvedNoteId)
                outcome.snapshot?.let { remoteRevision = it.revision }
                persistSyncMetaLocked()
            }
            val nextSnapshot = outcome.snapshot ?: return@withLock null
            applyRemoteSnapshotLocked(nextSnapshot)
            resolvedNoteId
        }
    }

    suspend fun eraseTrashedNote(noteId: String, deletedAtIso: String): Boolean {
        val state = uiState.value
        val target = state.trashedNotes.singleOrNull { it.note.id == noteId && it.deletedAtIso == deletedAtIso } ?: return false
        return eraseReviewed(NotesTrashReview(state.trashedNotes, state.displayedRevision, target))
    }

    suspend fun emptyTrash(): Boolean {
        val state = uiState.value
        return eraseReviewed(NotesTrashReview(state.trashedNotes, state.displayedRevision, null))
    }

    internal suspend fun eraseReviewed(review: NotesTrashReview, current: () -> Boolean = { true }): Boolean = syncMutex.withLock {
        if (!current() || !review.matches(uiState.value)) return@withLock false
        val trash = deviceTrash
        if (trash != null) {
            val kept = runCatching { trash.read(review) }.getOrNull() ?: return@withLock false
            updateDeviceTrash(kept)
            return@withLock true
        }
        val client = agentClient?.takeIf { it.isLive } ?: return@withLock false
        val fresh = fetchCurrent(client) ?: return@withLock false
        if (!current() || !review.matches(uiState.value) || fresh.revision != review.revision ||
            fresh.trash.map { it.note.id to it.deletedAtIso } != review.entries.map { it.note.id to it.deletedAtIso }
        ) return@withLock false
        val target = review.target
        val erased = if (target == null) client.emptyTrash(fresh.revision)
            else client.eraseTrashEntry(target.note.id, target.deletedAtIso, fresh.revision)
        applyRemoteSnapshotLocked(erased ?: return@withLock false)
        true
    }

    private suspend fun pushUpsertInternalLocked(
        client: NotesAgentClient,
        noteId: String,
    ): NotesRemoteSnapshot? {
        val local = _uiState.value.notes.firstOrNull { it.id == noteId } ?: return null
        val sentEpoch = local.updatedEpochSec
        val isKnownRemote = synchronized(metaLock) { noteId in syncedRemoteIds }
        if (!isKnownRemote && !local.hasContent) return null
        if (isKnownRemote) {
            val (rev, fields) = synchronized(metaLock) {
                remoteRevision to (dirtyFields[noteId] ?: return null)
            }
            var outcome = client.updateNote(local, rev, fields)
            if (outcome.conflict) {
                val fresh = fetchCurrent(client)
                if (fresh != null) {
                    synchronized(metaLock) {
                        remoteRevision = fresh.revision
                        persistSyncMetaLocked()
                    }
                    if (fresh.notes.any { it.id == noteId }) {
                        outcome = client.updateNote(local, fresh.revision, fields)
                    } else {
                        applyRemoteSnapshotLocked(fresh)
                    }
                }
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
        val revision = synchronized(metaLock) { remoteRevision }
        val first = synchronized(metaLock) {
            firstSent[local.id] ?: local.sentForm().also {
                firstSent[local.id] = it
                persistFirstSent()
            }
        }
        val attempt = Creation(local)
        creating = attempt
        val outcome = try {
            client.createNote(local, creationId = local.id)
        } finally {
            creating = null
        }
        currentCoroutineContext().ensureActive()
        if (!outcome.ok) return null
        val committed = outcome.snapshot ?: return null
        if (committed.revision < synchronized(metaLock) { remoteRevision ?: 0 }) return null
        val received = outcome.note ?: return null
        val remoteId = received.id
        val source = committed.sources[remoteId]
        val listed = _uiState.value.notes.firstOrNull { it.id == remoteId && it.id != local.id }
        if (remoteId in pendingDeleteIds || ((remoteId in syncedRemoteIds || listed != null) && !outcome.replayed)) return null
        val currentAfter = _uiState.value.notes.firstOrNull { it.id == local.id }
        val latest = currentAfter ?: local
        val changedThere = outcome.replayed && source?.changedSinceCreated == true
        val editedTwice = (listed != null && remoteId in dirtyNoteIds) || (changedThere && latest.sentForm() != first)
        if (outcome.replayed && (editedTwice || (changedThere && !received.holdsAllOf(latest, source.content)))) {
            return committed.takeIf { keepApart(latest) }
        }
        val unsent = currentAfter != null && !changedThere && (outcome.replayed || currentAfter.updatedEpochSec > sentEpoch)
        val sameContent = source?.content == NotesJsonCodec.composeNoteContent(local)
        val delete = attempt.deleteAsked && currentAfter == local && !outcome.replayed && sameContent &&
            (attempt.visit == null || attempt.visit === _uiState.value.editor?.visit) &&
            revision != null && committed.revision == revision + 1
        if (delete) {
            if (!keepReviewedDelete(local, remoteId, committed.revision)) return null
            _uiState.update { state ->
                state.copy(
                    notes = state.notes.filterNot { it.id == local.id },
                    editor = state.editor?.takeUnless { it.noteId == local.id },
                    moveSheet = state.moveSheet?.takeUnless { it.noteId == local.id },
                    recentlyDeletedNote = local.copy(id = remoteId),
                )
            }
        } else if (remoteId != local.id) {
            val kept = if (changedThere) received else latest
            val remappedNote = kept.copy(id = remoteId, voiceClips = latest.voiceClips + listed?.voiceClips.orEmpty())
            if (currentAfter != null) persistence.upsert(remappedNote)
            persistence.delete(local.id)
            renumberNote(local.id, remappedNote)
        }
        synchronized(metaLock) {
            val fields = dirtyFields.remove(local.id)
            firstSent.remove(local.id)
            syncedRemoteIds.remove(local.id)
            syncedRemoteIds.add(remoteId)
            if (unsent) dirtyFields[remoteId] = fields?.takeUnless { outcome.replayed } ?: NoteField.entries.toSet()
            remoteRevision = committed.revision
            persistSyncMetaLocked()
        }
        if (delete) onSyncEvent?.invoke(NotesSyncEvent.Delete(remoteId))
        if (unsent) onSyncEvent?.invoke(NotesSyncEvent.Upsert(remoteId, immediate = false))
        return committed
    }

    private fun NoteEntry.sentForm(): Int = NotesJsonCodec.encodeCreateNoteBody(this, id).hashCode()

    private fun NoteEntry.holdsAllOf(mine: NoteEntry, content: String): Boolean =
        content.startsWith(NotesJsonCodec.composeNoteContent(mine)) && checklist.containsAll(mine.checklist) &&
            isPinned == mine.isPinned && tint == mine.tint && folderId == mine.folderId

    private suspend fun deleteReviewedLocked(
        client: NotesAgentClient,
        noteId: String,
    ): NotesInteractOutcome {
        val reviewed = synchronized(metaLock) { pendingDeletes[noteId] } ?: return NotesInteractOutcome(ok = false)
        val outcome = if (reviewed == remoteRevision) client.deleteNote(noteId, expectedRevision = reviewed)
            else NotesInteractOutcome(ok = false, conflict = true)
        if (outcome.ok && outcome.snapshot?.revision == reviewed + 1) {
            synchronized(metaLock) {
                pendingDeletes.replaceAll { _, revision -> if (revision == reviewed) reviewed + 1 else revision }
            }
        }
        if (!outcome.conflict && !outcome.notFound) return outcome
        val fresh = fetchCurrent(client) ?: return outcome
        synchronized(metaLock) {
            pendingDeleteIds.remove(noteId)
            remoteRevision = fresh.revision
            persistSyncMetaLocked()
        }
        return if (fresh.notes.none { it.id == noteId }) {
            NotesInteractOutcome(ok = true, notFound = true, snapshot = fresh)
        } else {
            applyRemoteSnapshotLocked(fresh)
            _uiState.update { state ->
                if (state.recentlyDeletedNote?.id == noteId) state.copy(recentlyDeletedNote = null) else state
            }
            outcome
        }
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
            val fresh = fetchCurrent(client) ?: return NotesInteractOutcome(ok = false)
            synchronized(metaLock) {
                remoteRevision = fresh.revision
                persistSyncMetaLocked()
            }
            rev = fresh.revision
            val fromTrash = fresh.trash.firstOrNull { it.note.id == noteId }?.deletedAtIso?.takeIf { it.isNotBlank() }
            if (fromTrash != null) {
                if (resolvedDeletedAt != null && resolvedDeletedAt != fromTrash) return NotesInteractOutcome(ok = false)
                resolvedDeletedAt = fromTrash
            } else if (fresh.notes.any { it.id == noteId }) {
                return NotesInteractOutcome(ok = true, snapshot = fresh)
            } else {
                return NotesInteractOutcome(ok = false, notFound = true, snapshot = fresh)
            }
        }
        val first = client.restoreNote(noteId, expectedRevision = rev, deletedAtIso = resolvedDeletedAt)
        if (!first.conflict) return first
        val fresh = fetchCurrent(client) ?: return first
        synchronized(metaLock) {
            remoteRevision = fresh.revision
            persistSyncMetaLocked()
        }
        if (fresh.notes.any { it.id == noteId }) {
            return NotesInteractOutcome(ok = true, snapshot = fresh)
        }
        val retryDeletedAt = fresh.trash.firstOrNull { it.note.id == noteId }?.deletedAtIso?.takeIf { it.isNotBlank() }
            ?: return NotesInteractOutcome(ok = false, notFound = true, snapshot = fresh)
        if (resolvedDeletedAt != retryDeletedAt) return first
        return client.restoreNote(noteId, expectedRevision = fresh.revision, deletedAtIso = retryDeletedAt)
    }

    private fun applyRemoteSnapshotLocked(snapshot: NotesRemoteSnapshot) {
        val currentState = _uiState.value
        val existingById = currentState.notes.associateBy { it.id }
        val remoteIds = LinkedHashSet<String>()
        val merged = LinkedHashMap<String, NoteEntry>()

        val knownSynced: Set<String>
        val dirtySnapshot: Set<String>
        val pendingDelSnapshot: Set<String>
        val retiredSnapshot: Set<String>
        synchronized(metaLock) {
            knownSynced = syncedRemoteIds.toSet()
            dirtySnapshot = dirtyNoteIds.toSet()
            pendingDelSnapshot = pendingDeleteIds.toSet()
            retiredSnapshot = retiredFolderIds.toSet()
        }

        val updatedFolders = currentState.folders.toMutableList()
        val folderIdsPresent = updatedFolders.mapTo(HashSet()) { it.id }
        val newlyDiscoveredFolders = mutableListOf<NoteFolder>()

        fun ensureDiscoveredFolder(folderId: String?) {
            if (folderId == null || folderId in retiredSnapshot || folderId in folderIdsPresent) return
            if (updatedFolders.size >= NoteFolderRules.MAX_FOLDERS) return
            epochClock += 1L
            val preferredName = snapshot.discoveredFolders[folderId]
                ?: NoteFolderRules.deriveFallbackName(folderId)
            val uniqueName = NoteFolderRules.deduplicateUniqueName(preferredName, updatedFolders)
            val created = NoteFolder(
                id = folderId,
                name = uniqueName,
                createdEpochSec = epochClock,
            )
            updatedFolders += created
            folderIdsPresent += folderId
            newlyDiscoveredFolders += created
        }

        for ((remoteFolderId, _) in snapshot.discoveredFolders) {
            ensureDiscoveredFolder(remoteFolderId)
        }

        val keptClips = persistence.loadTrash().associateBy { it.note.id }
        for (remote in snapshot.notes) {
            remoteIds.add(remote.id)
            if (remote.id in pendingDelSnapshot) continue
            val local = existingById[remote.id]
            val effectiveFolderId = remote.folderId?.takeUnless { it in retiredSnapshot }
            val resolved = if (local != null && remote.id in dirtySnapshot) {
                local.copy(sourceKind = remote.sourceKind)
            } else {
                ensureDiscoveredFolder(effectiveFolderId)
                val typed = local?.takeIf { it.id == currentState.editingNoteId && it.wordsMatch(remote, snapshot) }
                remote.copy(
                    title = typed?.title ?: remote.title,
                    body = typed?.body ?: remote.body,
                    folderId = effectiveFolderId,
                    voiceClips = (local ?: keptClips[remote.id]?.note)?.voiceClips.orEmpty(),
                )
            }
            merged[resolved.id] = resolved
            persistence.upsert(resolved)
            keptClips[remote.id]?.let(persistence::dropTrash)
        }

        if (newlyDiscoveredFolders.isNotEmpty()) {
            persistence.upsertFolders(newlyDiscoveredFolders)
        }

        val removedIds = mutableSetOf<String>()
        for (local in currentState.notes) {
            if (local.id in merged) continue
            val keepLocalOnly = local.id !in knownSynced || local.id in dirtySnapshot
            if (keepLocalOnly) {
                merged[local.id] = local
            } else {
                dropKeepingClips(local)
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
            syncedRemoteIds.addAll(knownSynced.intersect(dirtySnapshot))
            remoteRevision = snapshot.revision
            persistSyncMetaLocked()
        }

        _uiState.update { state ->
            val nextEditor = state.editor?.takeUnless { it.noteId in removedIds }
            val nextSelectedFolder = state.selectedFolderId?.takeIf { id -> updatedFolders.any { it.id == id } }
            state.copy(
                notes = sortedNotes,
                displayedRevision = snapshot.revision,
                deletedElsewhere = knownSynced.intersect(dirtySnapshot) - remoteIds,
                trashedNotes = snapshot.trash,
                recentlyDeletedNote = state.recentlyDeletedNote?.takeUnless { note ->
                    state.trashedNotes.any { old -> old.note.id == note.id && snapshot.trash.none {
                        it.note.id == note.id && it.deletedAtIso == old.deletedAtIso
                    } }
                },
                editor = nextEditor,
                moveSheet = state.moveSheet?.takeIf { sheet -> sortedNotes.any { it.id == sheet.noteId } },
                folders = updatedFolders,
                selectedFolderId = nextSelectedFolder,
            )
        }
        eraseClipsOfErasedNotes(snapshot)
    }

    private fun NoteEntry.wordsMatch(remote: NoteEntry, snapshot: NotesRemoteSnapshot): Boolean =
        (title.trim() == remote.title && body == remote.body) ||
            snapshot.sources[remote.id]?.content == NotesJsonCodec.composeNoteContent(this)

    private fun markDirty(noteId: String, immediate: Boolean, fields: Set<NoteField> = NoteField.entries.toSet()) {
        synchronized(metaLock) {
            dirtyFields[noteId] = dirtyFields[noteId].orEmpty() + fields
            pendingDeleteIds.remove(noteId)
            persistSyncMetaLocked()
        }
        onSyncEvent?.invoke(NotesSyncEvent.Upsert(noteId, immediate = immediate))
    }

    private fun persistDeletes(reviews: Map<String, Int>) {
        val encoded = reviews.mapTo(LinkedHashSet()) { (id, revision) -> "$revision:$id" }
        persistence.putMeta(META_SYNC_REVIEWED_DELETES, NotesJsonCodec.encodeStringSet(encoded))
    }

    private fun persistFirstSent() {
        val encoded = firstSent.entries.mapTo(LinkedHashSet()) { (id, sent) -> "$sent:$id" }
        persistence.putMeta(META_SYNC_FIRST_SENT, NotesJsonCodec.encodeStringSet(encoded))
    }

    private fun persistSyncMetaLocked() {
        persistence.putMeta(META_SYNC_REMOTE_IDS, NotesJsonCodec.encodeStringSet(syncedRemoteIds))
        val changes = dirtyFields.flatMapTo(mutableSetOf()) { (id, fields) -> fields.map { "$id:$it" } }
        persistence.putMeta(META_SYNC_DIRTY_FIELDS, NotesJsonCodec.encodeStringSet(changes))
        persistence.putMeta(META_SYNC_DIRTY_IDS, NotesJsonCodec.encodeStringSet(dirtyNoteIds))
        persistDeletes(pendingDeletes)
        persistFirstSent()
        persistence.putMeta(META_RETIRED_FOLDER_IDS, NotesJsonCodec.encodeStringSet(retiredFolderIds))
        remoteRevision?.let { rev ->
            persistence.putMeta(META_SYNC_REVISION, rev.toString())
        }
    }

    companion object {
        const val COLD_OPEN_BROKER_WAIT_MS = 2_500L
        const val COLD_OPEN_SYNC_TIMEOUT_MS = 5_000L
        private const val META_SYNC_REMOTE_IDS = "sync_remote_ids"
        private const val META_SYNC_DIRTY_IDS = "sync_dirty_ids"
        private const val META_SYNC_DIRTY_FIELDS = "sync_dirty_fields"
        private const val META_SYNC_REVIEWED_DELETES = "sync_reviewed_deletes"
        private const val META_SYNC_FIRST_SENT = "sync_first_sent"
        private const val META_RETIRED_FOLDER_IDS = "sync_retired_folder_ids"
        private const val META_SYNC_REVISION = "sync_remote_revision"
    }
}

object NotesContextBuilder {
    fun fromState(state: NotesUiState): ForegroundContextSnapshot {
        val editing = state.editingNote
        if (editing?.ownerOnly == true || state.movingNote?.ownerOnly == true) {
            return ForegroundContextSnapshot(view = "notes", route = "/notes/editor", screen = "editor", sensitive = true)
        }
        if (state.moveSheet != null) {
            return ForegroundContextSnapshot(view = "notes", route = "/notes", screen = "move", summary = "Move to folder")
        }
        if (editing == null && state.listMode is NotesListMode.Panel) {
            return ForegroundContextSnapshot(view = "notes", route = "/notes", screen = "list", summary = state.listMode.heading)
        }
        if (editing != null && state.editor?.visit?.publishesDetails == false) {
            return ForegroundContextSnapshot(view = "notes", route = "/notes/editor", screen = "editor", summary = "Note editor")
        }
        return if (editing != null) {
            val folder = state.folderFor(editing)
            val meta = buildMap {
                put("pinned", editing.isPinned.toString())
                put("checklistCount", editing.checklist.size.toString())
                put("uncheckedCount", editing.uncheckedItems.size.toString())
                put("voiceClipCount", editing.voiceClips.size.toString())
                if (editing.folderId != null && state.publishesFolderDetails) {
                    put("folderId", editing.folderId)
                }
                if (folder != null && state.publishesFolderDetails) {
                    put("folderName", folder.name)
                }
            }
            ForegroundContextSnapshot(
                view = "notes",
                route = "/notes/${editing.id}",
                screen = "editor",
                focusedEntityId = editing.id,
                summary = editing.title.ifBlank { "Untitled note" },
                sensitive = false,
                metadata = meta,
                selectedObject = SelectedObjectContext(
                    kind = "saved-note",
                    id = editing.id,
                    revision = editing.updatedEpochSec.takeIf { it > 0L }?.toString(),
                ),
            )
        } else {
            val activeFolder = state.selectedFolder
            val isFiltered = state.searchQuery.isNotBlank() || activeFolder != null
            val meta = buildMap {
                put("layout", if (state.isGridMode) "grid" else "list")
                put("noteCount", state.notes.size.toString())
                put("searchActive", state.searchQuery.isNotBlank().toString())
                put("folderCount", state.folders.size.toString())
                if (activeFolder != null && state.publishesFolderDetails) {
                    put("selectedFolderId", activeFolder.id)
                    put("selectedFolderName", activeFolder.name)
                }
            }
            ForegroundContextSnapshot(
                view = "notes",
                route = "/notes",
                screen = "list",
                summary = if (isFiltered) {
                    "${state.notes.size} notes (filtered)"
                } else {
                    "${state.notes.size} notes"
                },
                sensitive = false,
                metadata = meta,
            )
        }
    }
}

internal class NoteTarget(val value: String, val byTitle: Boolean) {
    fun matches(note: NoteEntry): Boolean =
        if (byTitle) note.title.trim().equals(value, ignoreCase = true) else note.id == value

    companion object {
        fun of(id: String?, title: String?): NoteTarget? {
            val query = (id ?: title)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return NoteTarget(query, byTitle = id == null)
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
        if (store.uiState.value.voiceRecording != null ||
            target == null || !AlphaAgentOpenRouter.hostMatchesView(target.host, "notes")
        ) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        val first = target.firstSegment()
        val firstLower = first?.lowercase(Locale.ROOT)
        val createTitle = target.queryOrPayload("title").orEmpty()
        val createBody = target.queryOrPayload("body").orEmpty()
        val requestedFolder = target.queryOrPayload("folder", "folderId")
        if (firstLower == "new") {
            val targetFolderId = store.resolveFolderByIdOrName(requestedFolder)?.id
                ?: store.uiState.value.selectedFolderId
            store.createNote(
                initialTitle = createTitle,
                initialBody = createBody,
                openInEditor = true,
                folderId = targetFolderId,
            )
            verified.reply(true, """{"view":"notes","action":"create"}""", null)
            return true
        }
        if (firstLower == "list") {
            store.closeEditor()
            val search = target.queryOrPayload("search", "q")
            if (!search.isNullOrBlank()) {
                store.updateSearch(search)
            }
            if (!requestedFolder.isNullOrBlank()) {
                store.resolveFolderByIdOrName(requestedFolder)?.let { store.selectFolder(it.id) }
            }
            verified.reply(true, """{"view":"notes"}""", null)
            return true
        }
        if (firstLower == "folder-create") {
            val folderName = target.queryOrPayload("name", "folder")?.trim()
            if (folderName.isNullOrEmpty()) {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                return false
            }
            val created = store.createFolder(folderName)
            if (created == null) {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                return false
            }
            store.closeEditor()
            store.selectFolder(created.id)
            verified.reply(true, """{"view":"notes","action":"folder-create","folderId":"${BinderJsonCodec.escape(created.id)}"}""", null)
            return true
        }
        val queryId = target.queryOrPayload("noteId", "id")
        val queryTitle = target.queryOrPayload("title")
        suspend fun findNote(needle: NoteTarget, refreshFolder: Boolean = false): NoteEntry? {
            val matches = store.uiState.value.notes.filter(needle::matches)
            if (matches.size > 1) return null
            val original = matches.singleOrNull()
            if (original == null || original.sourceKind == NoteSourceKind.UNVERIFIED || refreshFolder) {
                try {
                    store.syncBeforeExplicitNoteOpen(
                        noteId = needle.value,
                        brokerWaitTimeoutMs = brokerWaitTimeoutMs,
                        syncTimeoutMs = syncTimeoutMs,
                        forceRefresh = needle.byTitle || refreshFolder,
                    )
                } catch (e: CancellationException) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                    throw e
                }
            }
            if (store.uiState.value.voiceRecording != null) return null
            return store.uiState.value.notes.singleOrNull(needle::matches)
                ?.takeIf { !it.ownerOnly && (original == null || original.id == it.id) }
        }
        if (firstLower == "move") {
            val needsFolderSync = !requestedFolder.isNullOrBlank() && store.resolveFolderByIdOrName(requestedFolder) == null
            val targetNote = NoteTarget.of(queryId, queryTitle)?.let { findNote(it, needsFolderSync) }
            if (targetNote == null) {
                verified.reply(false, null, "NotFound")
                return false
            }
            val targetFolderId = if (requestedFolder.isNullOrBlank()) {
                null
            } else {
                val folder = store.resolveFolderByIdOrName(requestedFolder)
                if (folder == null) {
                    verified.reply(false, null, "NotFound")
                    return false
                }
                folder.id
            }
            val moved = store.moveNoteToFolder(targetNote.id, targetFolderId)
            verified.reply(
                moved,
                """{"view":"notes","action":"move","noteId":"${BinderJsonCodec.escape(targetNote.id)}"}""",
                if (moved) null else AlphaAgentOpenContract.FAIL_NOT_READY,
            )
            return moved
        }
        if (firstLower == "restore") {
            val restoredId = try {
                NoteTarget.of(queryId, queryTitle)?.let { store.restoreForAgent(it) }
            } catch (e: CancellationException) {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                throw e
            }
            if (restoredId == null) {
                verified.reply(false, null, "NotFound")
                return false
            }
            verified.reply(true, """{"view":"notes","action":"restore","noteId":"${BinderJsonCodec.escape(restoredId)}"}""", null)
            return true
        }
        if (firstLower == "folder") {
            store.closeEditor()
            val folderArg = target.secondSegment() ?: requestedFolder
            if (folderArg.isNullOrBlank() || folderArg.equals("all", ignoreCase = true)) {
                store.selectFolder(null)
            } else {
                val matched = store.resolveFolderByIdOrName(folderArg)
                if (matched == null) {
                    verified.reply(false, null, "NotFound")
                    return false
                }
                store.selectFolder(matched.id)
            }
            verified.reply(true, """{"view":"notes"}""", null)
            return true
        }
        val explicit = when {
            firstLower == "note" || firstLower == "open" -> NoteTarget.of(target.secondSegment() ?: queryId, queryTitle)
            firstLower != null && firstLower != "search" -> NoteTarget.of(first, null)
            else -> NoteTarget.of(queryId, null)
        }
        if (explicit != null) {
            val resolvedId = findNote(explicit)?.id
            if (resolvedId == null) {
                verified.reply(false, null, "NotFound")
                return false
            }
            store.clearFolderFilterIfNoteHidden(resolvedId)
            store.openNote(resolvedId)
            verified.reply(true, """{"view":"notes","noteId":"${BinderJsonCodec.escape(resolvedId)}"}""", null)
            return true
        }
        if (firstLower == null && (createTitle.isNotEmpty() || createBody.isNotEmpty())) {
            val targetFolderId = store.resolveFolderByIdOrName(requestedFolder)?.id
                ?: store.uiState.value.selectedFolderId
            store.createNote(
                initialTitle = createTitle,
                initialBody = createBody,
                openInEditor = true,
                folderId = targetFolderId,
            )
            verified.reply(true, """{"view":"notes","action":"create"}""", null)
            return true
        }
        val search = target.queryOrPayload("search", "q")
        if (!search.isNullOrBlank()) {
            store.closeEditor()
            store.updateSearch(search)
        }
        if (!requestedFolder.isNullOrBlank()) {
            store.closeEditor()
            store.resolveFolderByIdOrName(requestedFolder)?.let { store.selectFolder(it.id) }
        }
        verified.reply(true, """{"view":"notes"}""", null)
        return true
    }
}

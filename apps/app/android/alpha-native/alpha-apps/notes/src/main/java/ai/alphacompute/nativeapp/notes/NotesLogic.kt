package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.NoteAgentAnalysis
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet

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

data class NoteEntry(
    val id: String,
    val title: String,
    val body: String,
    val checklist: List<ChecklistItem> = emptyList(),
    val isPinned: Boolean = false,
    val tint: NoteTint = NoteTint.DEFAULT,
    val updatedEpochSec: Long,
    val editedLabel: String,
) {
    val uncheckedItems: List<ChecklistItem>
        get() = checklist.filterNot { it.checked }

    val checkedItems: List<ChecklistItem>
        get() = checklist.filter { it.checked }

    internal val hasContent: Boolean
        get() = title.isNotBlank() || body.isNotBlank() || checklist.any { it.text.isNotBlank() }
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
    val searchQuery: String = "",
    val isGridMode: Boolean = true,
    val editor: NotesEditor? = null,
    val recentlyDeletedNote: NoteEntry? = null,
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
        if (action == ACTION_SEND && mimeType == "text/plain") {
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
                    note.checklist.any { it.text.lowercase().contains(trimmed) }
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
) {
    private val _uiState: MutableStateFlow<NotesUiState>
    val uiState: StateFlow<NotesUiState>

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
        val maxExistingEpoch = loaded.maxOfOrNull { it.updatedEpochSec } ?: 0L
        if (epochClock <= maxExistingEpoch) {
            epochClock = maxExistingEpoch + 1L
        }
        _uiState = MutableStateFlow(NotesUiState(notes = loaded))
        uiState = _uiState.asStateFlow()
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
                _uiState.update { state ->
                    state.copy(
                        notes = state.notes.filterNot { it.id == currentId },
                        editor = null,
                    )
                }
                return
            }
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
        updatedNote?.let(persistence::upsert)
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
        updatedNote?.let(persistence::upsert)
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
        _uiState.update { state ->
            state.copy(
                notes = state.notes.filterNot { it.id == noteId },
                editor = state.editor?.takeUnless { it.noteId == noteId }?.clearReadyAnalysis(),
                recentlyDeletedNote = deleted ?: state.recentlyDeletedNote,
            )
        }
    }

    fun undoDelete() {
        val deleted = _uiState.value.recentlyDeletedNote ?: return
        persistence.upsert(deleted)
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
        updatedNote?.let(persistence::upsert)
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
    fun apply(store: NotesStore, verified: VerifiedAgentOpen): Boolean {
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
            val exists = store.uiState.value.notes.any { it.id == explicitNoteId }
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

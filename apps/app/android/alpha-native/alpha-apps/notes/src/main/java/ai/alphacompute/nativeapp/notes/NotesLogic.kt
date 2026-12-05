package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.NoteAgentAnalysis
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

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
}

data class NotesPartitions(
    val pinned: List<NoteEntry>,
    val others: List<NoteEntry>,
)

data class NotesEditor(val noteId: String, val menuOpen: Boolean = false)

data class NotesUiState(
    val notes: List<NoteEntry> = defaultNotes(),
    val searchQuery: String = "",
    val isGridMode: Boolean = true,
    val editor: NotesEditor? = null,
    val alphaAnalysis: NoteAgentAnalysis? = null,
    val isAskingAlpha: Boolean = false,
) {
    val editingNoteId: String?
        get() = editor?.noteId

    val editingNote: NoteEntry?
        get() = editingNoteId?.let { id -> notes.firstOrNull { it.id == id } }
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

fun defaultNotes(): List<NoteEntry> = listOf(
    NoteEntry(
        id = "note-groceries",
        title = "Weekend Market",
        body = "",
        checklist = listOf(
            ChecklistItem("g1", "Sourdough loaf", checked = false),
            ChecklistItem("g2", "Honeycrisp apples", checked = false),
            ChecklistItem("g3", "Oat milk", checked = false),
            ChecklistItem("g4", "Fresh basil", checked = false),
            ChecklistItem("g5", "Espresso beans", checked = true),
            ChecklistItem("g6", "Sparkling water", checked = true),
        ),
        isPinned = true,
        tint = NoteTint.SAGE,
        updatedEpochSec = 1_764_708_900L,
        editedLabel = "Edited 2:10 PM",
    ),
    NoteEntry(
        id = "note-design-sync",
        title = "4:30 Design Sync",
        body = "Review Material 3 Expressive type scale on 412dp viewport.\n\nConfirm edge-to-edge inset behavior for gesture nav bar and adaptive icon monochrome silhouettes.",
        isPinned = true,
        tint = NoteTint.MIST,
        updatedEpochSec = 1_764_707_400L,
        editedLabel = "Edited 1:45 PM",
    ),
    NoteEntry(
        id = "note-packing",
        title = "Tokyo Flight Checklist",
        body = "",
        checklist = listOf(
            ChecklistItem("p1", "Passport & Suica card", checked = true),
            ChecklistItem("p2", "65W USB-C GaN charger", checked = false),
            ChecklistItem("p3", "SIM ejector pin", checked = false),
            ChecklistItem("p4", "Noise-cancelling earbuds", checked = false),
        ),
        isPinned = false,
        tint = NoteTint.SAND,
        updatedEpochSec = 1_764_700_000L,
        editedLabel = "Edited 11:40 AM",
    ),
    NoteEntry(
        id = "note-coffee",
        title = "Pour-over recipe",
        body = "18g medium-fine grind\n300g water at 93°C\n45g bloom for 40s\nTwo steady pours to 2:45 total drawdown.",
        isPinned = false,
        tint = NoteTint.DEFAULT,
        updatedEpochSec = 1_764_640_000L,
        editedLabel = "Edited Yesterday",
    ),
    NoteEntry(
        id = "note-books",
        title = "Reading list",
        body = "• The Design of Everyday Things\n• Designing Data-Intensive Applications\n• Making Things See",
        isPinned = false,
        tint = NoteTint.TERRACOTTA,
        updatedEpochSec = 1_764_590_000L,
        editedLabel = "Edited Mon",
    ),
    NoteEntry(
        id = "note-home",
        title = "Hardware bench",
        body = "Pixel 10a test unit on bench 4. South lobby unlocked until 6 PM.",
        isPinned = false,
        tint = NoteTint.DEFAULT,
        updatedEpochSec = 1_764_520_000L,
        editedLabel = "Edited Sun",
    ),
)

class NotesStore(
    private val transport: AlphaAgentTransport,
    private val persistence: NotesPersistence = InMemoryNotesPersistence(),
    initialSeedNotes: List<NoteEntry> = defaultNotes(),
) {
    private val _uiState: MutableStateFlow<NotesUiState>
    val uiState: StateFlow<NotesUiState>

    private var idCounter = 200
    private var epochClock = System.currentTimeMillis() / 1_000L

    init {
        val loaded = if (!persistence.isSeeded()) {
            persistence.upsertAll(initialSeedNotes)
            persistence.markSeeded()
            persistence.loadAll()
        } else {
            persistence.loadAll()
        }
        val maxExistingEpoch = loaded.maxOfOrNull { it.updatedEpochSec } ?: 0L
        if (epochClock <= maxExistingEpoch) {
            epochClock = maxExistingEpoch + 1L
        }
        _uiState = MutableStateFlow(NotesUiState(notes = loaded))
        uiState = _uiState.asStateFlow()
    }

    fun updateSearch(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun toggleLayoutMode() {
        _uiState.update { it.copy(isGridMode = !it.isGridMode) }
    }

    fun openNote(noteId: String) {
        _uiState.update { it.copy(editor = NotesEditor(noteId), alphaAnalysis = null) }
    }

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
            if (target != null && target.title.isBlank() && target.body.isBlank() && target.checklist.isEmpty()) {
                persistence.delete(currentId)
                _uiState.update { state ->
                    state.copy(
                        notes = state.notes.filterNot { it.id == currentId },
                        editor = null,
                        alphaAnalysis = null,
                    )
                }
                return
            }
        }
        _uiState.update { it.copy(editor = null, alphaAnalysis = null) }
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
                editor = if (openInEditor) NotesEditor(id) else state.editor,
                alphaAnalysis = null,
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
        persistence.delete(noteId)
        _uiState.update { state ->
            state.copy(
                notes = state.notes.filterNot { it.id == noteId },
                editor = state.editor?.takeUnless { it.noteId == noteId },
                alphaAnalysis = null,
            )
        }
    }

    suspend fun askAlphaAboutNote(noteId: String) {
        val note = _uiState.value.notes.firstOrNull { it.id == noteId } ?: return
        _uiState.update { it.copy(isAskingAlpha = true) }
        val result = transport.analyzeNote(
            title = note.title,
            body = note.body,
            uncheckedItems = note.uncheckedItems.map { it.text }.filter { it.isNotBlank() },
        )
        _uiState.update { it.copy(isAskingAlpha = false, alphaAnalysis = result) }
    }

    fun dismissAlphaAnalysis() {
        _uiState.update { it.copy(alphaAnalysis = null) }
    }

    fun appendAnalysisToNote(noteId: String) {
        val analysis = _uiState.value.alphaAnalysis ?: return
        val block = buildString {
            append(analysis.summary)
            if (analysis.actionItems.isNotEmpty()) {
                append("\n")
                analysis.actionItems.forEach { append("• ").append(it).append("\n") }
            }
        }.trim()

        mutateNote(noteId) { note ->
            val combined = if (note.body.isBlank()) block else "${note.body.trimEnd()}\n\n$block"
            note.copy(body = combined, editedLabel = "Edited just now")
        }
        dismissAlphaAnalysis()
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

package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
internal const val NOTES_SEARCH_LABEL = "Search your notes"

internal sealed interface NotesScreenControl {
    sealed class Fixed(val label: String) : NotesScreenControl
    data object NEW_NOTE : Fixed("New note")
    data object BACK : Fixed("Back")
    data object MORE_OPTIONS : Fixed("More options")
    data object TITLE : Fixed("Title")
    data object BODY : Fixed("Note")
    data object PIN : NotesScreenControl
    data object CHECKLIST : Fixed("Add checklist")
    data object ADD_ITEM : Fixed("List item")
    data class Tint(val tint: NoteTint) : Fixed("${tint.label} tint")
    data class ChecklistField(val itemId: String) : NotesScreenControl
}

class NotesScreenFrame internal constructor(
    internal val state: NotesUiState,
    internal val visible: Set<NotesScreenControl>,
    internal val confirmsTint: suspend (NotesUiState, NotesScreenControl.Tint) -> Boolean,
)

internal class NotesScreenFrames(
    private val confirmsTint: suspend (NotesUiState, NotesScreenControl.Tint) -> Boolean = { _, _ -> false },
) {
    private var current: NotesScreenFrame? = null
    private val covers = mutableSetOf<Any>()

    fun coverChanged(token: Any, mounted: Boolean) {
        if (mounted) covers.add(token) else covers.remove(token)
        current = null
    }

    fun capture(state: NotesUiState?, visible: Set<NotesScreenControl>): NotesScreenFrame? {
        if (state == null || covers.isNotEmpty()) {
            current = null
        } else if (current?.state !== state || current?.visible != visible) {
            current = NotesScreenFrame(state, visible, confirmsTint)
        }
        return current
    }
}

internal fun notesLayoutLabel(isGridMode: Boolean) =
    if (isGridMode) "Single column view" else "Grid view"

internal fun pinNoteLabel(pinned: Boolean) = if (pinned) "Unpin note" else "Pin note"

internal fun checklistItemLabel(index: Int) = "Checklist item ${index + 1}"

internal val NoteEntry.showsBodyEditor: Boolean
    get() = checklist.isEmpty() || body.isNotEmpty()

internal fun NotesStore.notesScreenSurface(frame: NotesScreenFrame): ScreenSurface? {
    val state = frame.state
    val visible = frame.visible
    if (state.editor != null) {
        val note = state.editingNote ?: return null
        if (state.editor.menuOpen || state.alphaAnalysis != null || state.isAskingAlpha) return null
        val controls = buildList {
            if (NotesScreenControl.BACK in visible) {
                add(ScreenControl.Button(NotesScreenControl.BACK.label) {
                    closeEditor()
                    uiState.value.editor == null
                })
            }
            if (NotesScreenControl.MORE_OPTIONS in visible) {
                add(ScreenControl.Button(NotesScreenControl.MORE_OPTIONS.label) {
                    setEditorMenuOpen(true)
                    uiState.value.editor?.menuOpen == true
                })
            }
            if (NotesScreenControl.TITLE in visible) {
                add(ScreenControl.Field(NotesScreenControl.TITLE.label, multiline = true) { value ->
                    updateNoteTitle(note.id, value)
                    uiState.value.editingNote?.title == value
                })
            }
            if (NotesScreenControl.BODY in visible && note.showsBodyEditor) {
                add(ScreenControl.Field(NotesScreenControl.BODY.label, multiline = true) { value ->
                    updateNoteBody(note.id, value)
                    uiState.value.editingNote?.body == value
                })
            }
            if (NotesScreenControl.PIN in visible) {
                add(ScreenControl.Button(pinNoteLabel(note.isPinned)) {
                    togglePin(note.id)
                    uiState.value.editingNote?.isPinned == !note.isPinned
                })
            }
            if (NotesScreenControl.CHECKLIST in visible) {
                add(ScreenControl.Button(NotesScreenControl.CHECKLIST.label) {
                    addToChecklist(note.id)
                    uiState.value.editingNote?.checklist?.size?.let { it > note.checklist.size } == true
                })
            }
            if (NotesScreenControl.ADD_ITEM in visible && note.checklist.isNotEmpty()) {
                add(ScreenControl.Button(NotesScreenControl.ADD_ITEM.label) {
                    addChecklistItem(note.id)
                    uiState.value.editingNote?.checklist?.size == note.checklist.size + 1
                })
            }
            note.checklist.forEachIndexed { index, item ->
                if (NotesScreenControl.ChecklistField(item.id) in visible) {
                    add(ScreenControl.Field(checklistItemLabel(index), multiline = true) { value ->
                        updateChecklistItemText(note.id, item.id, value)
                        uiState.value.editingNote?.checklist?.firstOrNull { it.id == item.id }?.text == value
                    })
                }
            }
        }
        val tints = NoteTint.entries.mapNotNull { tint ->
            val control = NotesScreenControl.Tint(tint)
            if (control !in visible || tint == note.tint) null
            else ScreenControl.Button(control.label) {
                if (runCatching { setNoteTint(note.id, tint) }.isFailure) return@Button null
                val updated = uiState.value
                val shown = updated.editingNote
                if (shown?.id != note.id || shown.tint != tint) false
                else if (frame.confirmsTint(updated, control)) true else null
            }
        }
        return (controls.take(16) + tints).takeIf { it.isNotEmpty() }?.let { ScreenSurface("notes", "notes-editor", it) }
    }
    val controls = buildList {
        add(ScreenControl.Field(NOTES_SEARCH_LABEL) { value ->
            updateSearch(value)
            uiState.value.searchQuery == value
        })
        add(ScreenControl.Button(notesLayoutLabel(state.isGridMode)) {
            toggleLayoutMode()
            uiState.value.isGridMode != state.isGridMode
        })
        if (NotesScreenControl.NEW_NOTE in visible) {
            add(ScreenControl.Button(NotesScreenControl.NEW_NOTE.label) {
                val created = createNote()
                uiState.value.editingNoteId == created
            })
        }
    }
    return ScreenSurface("notes", "notes-list", controls)
}

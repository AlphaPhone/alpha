package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import ai.alphacompute.nativeapp.common.screen.DrawnSearchPill
import ai.alphacompute.nativeapp.common.screen.SearchPillFrames

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
internal const val NOTES_SEARCH_LABEL = "Search your notes"
private const val NOTES_CONTROL_LIMIT = 60

internal sealed interface NotesScreenControl {
    sealed class Fixed(val label: String) : NotesScreenControl
    data object SEARCH : Fixed("Search notes")
    data object CLOSE_SEARCH : Fixed("Close search")
    data object SEARCH_FIELD : NotesScreenControl
    data object LIST_OPTIONS : Fixed(NotesListMode.OPTIONS.heading)
    data object OPTIONS_DRAWN : NotesScreenControl
    sealed class MenuItem(label: String) : Fixed(label)
    data object SELECT : MenuItem("Select")
    data object DONE : Fixed("Done")
    data object NEW_FOLDER : MenuItem("New folder")
    data object FOLDER_NAME : Fixed("Folder name")
    data object CANCEL : Fixed("Cancel")
    data object TRASH : MenuItem(NotesListMode.TRASH.heading)
    data object TRASH_HEADING : Fixed(NotesListMode.TRASH.heading)
    data class Layout(val grid: Boolean) : MenuItem(if (grid) "List view" else "Grid view")
    data object NEW_NOTE : Fixed("New note")
    data object BACK : Fixed("Back")
    data object MORE_OPTIONS : Fixed("More options")
    data object CLOSE_OPTIONS : Fixed("Close note options")
    data object CLOSE_ANALYSIS : Fixed("Close note analysis")
    data object TITLE : Fixed("Title")
    data object BODY : Fixed("Note")
    data object PIN : NotesScreenControl
    data object CHECKLIST : Fixed("Add checklist")
    data object ADD_ITEM : Fixed("List item")
    data class Tint(val tint: NoteTint) : Fixed("${tint.label} tint")
    data class ChecklistField(val itemId: String) : NotesScreenControl
    data class ChecklistToggle(val itemId: String, val checked: Boolean) : NotesScreenControl
    class SavedCard(val note: NoteEntry, val position: Int) : NotesScreenControl
}

internal sealed class NotesScreenCover(val visit: NotesEditorVisit, val close: NotesScreenControl.Fixed) {
    abstract fun shows(editor: NotesEditor): Boolean

    class Options(visit: NotesEditorVisit) : NotesScreenCover(visit, NotesScreenControl.CLOSE_OPTIONS) {
        override fun shows(editor: NotesEditor) = editor.menuOpen && editor.analysis == NotesAnalysis.Idle
    }

    class Analysis(visit: NotesEditorVisit, private val ready: NotesAnalysis.Ready) :
        NotesScreenCover(visit, NotesScreenControl.CLOSE_ANALYSIS) {
        override fun shows(editor: NotesEditor) = !editor.menuOpen && editor.readyAnalysis === ready
    }
}

class NotesScreenFrame internal constructor(
    internal val state: NotesUiState,
    internal val visible: Set<NotesScreenControl>,
    internal val confirmsControl: suspend (NotesUiState, NotesScreenControl) -> Boolean,
    internal val search: DrawnSearchPill<NotesUiState>? = null,
)

internal class NotesScreenFrames(
    private val confirmsControl: suspend (NotesUiState, NotesScreenControl) -> Boolean = { _, _ -> false },
) {
    private var current: NotesScreenFrame? = null
    private val listCovers = mutableListOf<NotesListCover>()
    private val covers = mutableSetOf<NotesScreenCover>()
    val searchPills = SearchPillFrames<NotesUiState> { it.searchQuery }

    fun listCoverChanged(cover: NotesListCover, mounted: Boolean) {
        if (mounted) listCovers.add(cover) else listCovers.remove(cover)
        current = null
    }

    fun coverChanged(cover: NotesScreenCover, mounted: Boolean) {
        if (mounted) covers.add(cover) else covers.remove(cover)
        current = null
    }

    fun capture(
        state: NotesUiState?,
        placed: Set<NotesScreenControl>,
        placedCover: NotesScreenCover? = null,
    ): NotesScreenFrame? {
        val editor = state?.editor
        val visible = when {
            state == null -> null
            state.listMode is NotesListMode.Panel -> when {
                editor != null || covers.isNotEmpty() || listCovers.singleOrNull() !== state.listMode -> null
                state.listMode == NotesListMode.OPTIONS -> {
                    val menu = placed.filterIsInstance<NotesScreenControl.MenuItem>().toSet()
                    if (menu.isEmpty()) null else menu + NotesScreenControl.OPTIONS_DRAWN
                }
                else -> placed
            }
            listCovers.isNotEmpty() -> null
            editor != null && placedCover != null && covers.singleOrNull() === placedCover &&
                editor.visit === placedCover.visit && placedCover.shows(editor) -> setOf(placedCover.close)
            covers.isNotEmpty() -> null
            editor?.menuOpen == true || (editor != null && editor.analysis != NotesAnalysis.Idle) -> null
            else -> placed
        }
        val search = searchPills.capture(state?.takeIf { visible != null && editor == null && it.showsSearch })
        val controls = if (search != null) visible?.plus(NotesScreenControl.SEARCH_FIELD) else visible
        if (state == null || controls == null) {
            current = null
        } else if (current?.state !== state || current?.visible != controls || current?.search !== search) {
            current = NotesScreenFrame(state, controls, confirmsControl, search)
        }
        return current
    }
}

internal fun pinNoteLabel(pinned: Boolean) = if (pinned) "Unpin note" else "Pin note"

internal fun checklistItemLabel(index: Int) = "Checklist item ${index + 1}"

internal fun checklistToggleLabel(index: Int, checked: Boolean) =
    "${if (checked) "Uncheck" else "Check"} item ${index + 1}"

internal val NoteEntry.showsBodyEditor: Boolean
    get() = checklist.isEmpty() || body.isNotEmpty()

internal fun NotesStore.notesScreenSurface(frame: NotesScreenFrame): ScreenSurface? {
    val state = frame.state
    val visible = frame.visible
    if (state.editor != null) {
        val note = state.editingNote?.takeUnless { it.ownerOnly } ?: return null
        if (state.voiceRecording?.isRecording == true || state.transcribingClipId != null) {
            return null
        }
        val ready = state.editor.readyAnalysis
        if (ready != null && NotesScreenControl.CLOSE_ANALYSIS in visible) {
            return ScreenSurface("notes", "notes-editor-analysis", listOf(
                ScreenControl.Button(NotesScreenControl.CLOSE_ANALYSIS.label) {
                    if (!dismissAlphaAnalysis(ready)) return@Button false
                    val updated = uiState.value
                    if (updated.editor?.visit !== state.editor.visit) false
                    else if (frame.confirmsControl(updated, NotesScreenControl.MORE_OPTIONS)) true else null
                },
            ))
        }
        if (state.editor.analysis != NotesAnalysis.Idle) return null
        if (state.editor.menuOpen) {
            return ScreenSurface("notes", "notes-editor-options", listOf(
                ScreenControl.Button(NotesScreenControl.CLOSE_OPTIONS.label) { changeOptions(frame, false) },
            ))
        }
        val controls = buildList {
            if (NotesScreenControl.BACK in visible) {
                add(ScreenControl.Button(NotesScreenControl.BACK.label) {
                    closeEditor()
                    uiState.value.editor == null
                })
            }
            if (NotesScreenControl.MORE_OPTIONS in visible) {
                add(ScreenControl.Button(NotesScreenControl.MORE_OPTIONS.label) { changeOptions(frame, true) })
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
            if (note.canAddChecklist && NotesScreenControl.CHECKLIST in visible) {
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
                val toggle = NotesScreenControl.ChecklistToggle(item.id, item.checked)
                if (toggle in visible) {
                    add(ScreenControl.Button(checklistToggleLabel(index, item.checked)) {
                        if (runCatching { toggleChecklistItem(note.id, item.id) }.isFailure) return@Button null
                        val updated = uiState.value
                        val changed = toggle.copy(checked = !item.checked)
                        val shown = updated.editingNote
                        if (shown?.id != note.id || shown.checklist.none { it.id == item.id && it.checked == changed.checked }) false
                        else if (frame.confirmsControl(updated, changed)) true else null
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
                else if (frame.confirmsControl(updated, control)) true else null
            }
        }
        return (controls.take(NOTES_CONTROL_LIMIT - tints.size) + tints)
            .takeIf { it.isNotEmpty() }?.let { ScreenSurface("notes", "notes-editor", it) }
    }
    val notes = NotesOrganizer.filterAndPartition(state.notes, state.searchQuery, state.selectedFolderId)
    val layout = NotesScreenControl.Layout(state.isGridMode)
    val mode = state.listMode
    val controls = buildList {
        fun navigate(button: NotesScreenControl.Fixed, target: NotesListMode, destination: NotesScreenControl) {
            if (button !in visible) return
            add(ScreenControl.Button(button.label) {
                val updated = showListMode(target, state) ?: return@Button false
                if (frame.confirmsControl(updated, destination)) true else null
            })
        }
        when (mode) {
            NotesListMode.OPTIONS -> {
                if (notes.hasVisibleNotes) navigate(NotesScreenControl.SELECT, NotesListMode.Selecting(), NotesScreenControl.DONE)
                if (state.folders.size < NoteFolderRules.MAX_FOLDERS) {
                    navigate(NotesScreenControl.NEW_FOLDER, NotesListMode.NewFolder(), NotesScreenControl.FOLDER_NAME)
                }
                navigate(NotesScreenControl.TRASH, NotesListMode.TRASH, NotesScreenControl.TRASH_HEADING)
                if (notes.hasVisibleNotes && layout in visible) {
                    add(ScreenControl.Button(layout.label) {
                        val updated = toggleLayoutMode(state) ?: return@Button false
                        if (frame.confirmsControl(updated, NotesScreenControl.LIST_OPTIONS)) true else null
                    })
                }
            }
            NotesListMode.TRASH -> if (NotesScreenControl.TRASH_HEADING in visible) {
                add(ScreenControl.Heading(NotesScreenControl.TRASH_HEADING.label))
            }
            is NotesListMode.Selecting -> if (mode.ids.isEmpty()) {
                navigate(NotesScreenControl.DONE, NotesListMode.LIST, NotesScreenControl.LIST_OPTIONS)
            }
            is NotesListMode.NewFolder -> {
                if (NotesScreenControl.FOLDER_NAME in visible) {
                    add(ScreenControl.Field(NotesScreenControl.FOLDER_NAME.label) { value ->
                        val updated = showListMode(NotesListMode.NewFolder(value), state) ?: return@Field false
                        if (frame.confirmsControl(updated, NotesScreenControl.FOLDER_NAME)) true else null
                    })
                }
                navigate(NotesScreenControl.CANCEL, NotesListMode.LIST, NotesScreenControl.LIST_OPTIONS)
            }
            NotesListMode.SEARCH -> navigate(NotesScreenControl.CLOSE_SEARCH, NotesListMode.LIST, NotesScreenControl.NEW_NOTE)
            NotesListMode.LIST -> {
                if (state.notes.isNotEmpty()) {
                    navigate(NotesScreenControl.SEARCH, NotesListMode.SEARCH, NotesScreenControl.SEARCH_FIELD)
                }
                navigate(NotesScreenControl.LIST_OPTIONS, NotesListMode.OPTIONS, NotesScreenControl.OPTIONS_DRAWN)
            }
        }
        if (mode is NotesListMode.Panel) return@buildList
        frame.search?.let { search ->
            add(search.fillField(NOTES_SEARCH_LABEL, uiState, ::replaceSearchOnScreen))
            search.clearButton(uiState, ::replaceSearchOnScreen)?.let(::add)
        }
        if (!state.showsSearch && NotesScreenControl.NEW_NOTE in visible) {
            add(ScreenControl.Button(NotesScreenControl.NEW_NOTE.label) {
                val created = createNote()
                uiState.value.editingNoteId == created
            })
        }
        if (state.recentlyDeletedNote == null) {
            val cards = visible.filterIsInstance<NotesScreenControl.SavedCard>().associateBy { it.position }
            for ((index, note) in (notes.pinned + notes.others).withIndex()) {
                val position = index + 1
                if (!note.ownerOnly && note.hasContent && cards[position]?.note === note) {
                    add(ScreenControl.Button("Open note in position $position") {
                        val opened = openSavedNoteFromScreen(state, note) ?: return@Button false
                        if (frame.confirmsControl(opened, NotesScreenControl.BACK)) true else null
                    })
                    if (size == NOTES_CONTROL_LIMIT) break
                }
            }
        }
    }
    if (controls.isEmpty()) return null
    val layer = when (mode) {
        NotesListMode.OPTIONS -> "notes-list-options"
        NotesListMode.TRASH -> "notes-trash"
        is NotesListMode.Selecting -> "notes-selection"
        is NotesListMode.NewFolder -> "notes-folder-draft"
        NotesListMode.LIST, NotesListMode.SEARCH -> "notes-list"
    }
    return ScreenSurface("notes", layer, controls)
}

private suspend fun NotesStore.changeOptions(frame: NotesScreenFrame, open: Boolean): Boolean? {
    setEditorMenuOpen(open)
    val updated = uiState.value
    if (updated.editor?.menuOpen != open || updated.editor.visit !== frame.state.editor?.visit) return false
    val target = if (open) NotesScreenControl.CLOSE_OPTIONS else NotesScreenControl.MORE_OPTIONS
    return if (frame.confirmsControl(updated, target)) true else null
}

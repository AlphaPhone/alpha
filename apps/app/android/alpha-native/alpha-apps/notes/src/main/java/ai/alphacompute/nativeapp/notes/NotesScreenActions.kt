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
    data class FolderChip(val folderId: String, val position: Int) : NotesScreenControl
    data object CLEAR_FOLDER : Fixed("Clear folder filter")
    data object SHOW_ALL : Fixed("Show all notes")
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
    data object CLOSE_TRASH : Fixed("Close recently deleted")
    data class Layout(val grid: Boolean) : MenuItem(if (grid) "List view" else "Grid view")
    data object NEW_NOTE : Fixed("New note")
    data object BACK : Fixed("Back")
    data object KEEP_RECORDING : Fixed("Keep")
    data object STOP_RECORDING : Fixed("Stop recording")
    data object PAUSE_RECORDING : Fixed("Pause")
    data object RESUME_RECORDING : Fixed("Resume")
    data object MORE_OPTIONS : Fixed("More options")
    data object MOVE_MENU : Fixed("Move to folder")
    data object MOVE_CHIP : Fixed(MOVE_MENU.label)
    data object CLOSE_MOVE : Fixed("Close move to folder")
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

    class Transcript(visit: NotesEditorVisit) : NotesScreenCover(visit, NotesScreenControl.CANCEL) {
        override fun shows(editor: NotesEditor) = false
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
    internal val pressRecording: ((VoiceRecordingUiState, RecordingAction) -> Unit)? = null,
)

internal class NotesScreenFrames(
    private val pressRecording: ((VoiceRecordingUiState, RecordingAction) -> Unit)? = null,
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
            state.moveSheet != null -> {
                if (listCovers.singleOrNull() !== state.moveSheet || covers.isNotEmpty() ||
                    state.listMode is NotesListMode.Panel || NotesScreenControl.CLOSE_MOVE !in placed ||
                    (editor != null && (editor.noteId != state.moveSheet.noteId || editor.menuOpen || editor.analysis != NotesAnalysis.Idle))
                ) null else setOf(NotesScreenControl.CLOSE_MOVE)
            }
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
                editor.visit === placedCover.visit && placedCover.shows(editor) -> buildSet {
                    add(placedCover.close)
                    if (placedCover is NotesScreenCover.Options) {
                        if (NotesScreenControl.PIN in placed) add(NotesScreenControl.PIN)
                        if (NotesScreenControl.MOVE_MENU in placed) add(NotesScreenControl.MOVE_MENU)
                    }
                }
            covers.isNotEmpty() -> null
            editor?.menuOpen == true || (editor != null && editor.analysis != NotesAnalysis.Idle) -> null
            else -> placed
        }
        val search = searchPills.capture(state?.takeIf { visible != null && editor == null && it.moveSheet == null && it.showsSearch })
        val controls = if (search != null) visible?.plus(NotesScreenControl.SEARCH_FIELD) else visible
        if (state == null || controls == null) {
            current = null
        } else if (current?.state !== state || current?.visible != controls || current?.search !== search) {
            current = NotesScreenFrame(state, controls, confirmsControl, search, pressRecording)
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

internal fun NotesStore.notesScreenSurface(
    frame: NotesScreenFrame,
    finishEditor: () -> Unit = this::closeEditor,
): ScreenSurface? {
    val state = frame.state
    val visible = frame.visible
    if (state.moveSheet != null) {
        val note = state.movingNote ?: return null
        if (note.ownerOnly || state.voiceRecording?.isRecording == true || state.transcribingClipId != null ||
            NotesScreenControl.CLOSE_MOVE !in visible
        ) return null
        return ScreenSurface("notes", "notes-move", listOf(
            ScreenControl.Button(NotesScreenControl.CLOSE_MOVE.label) {
                val updated = showMoveSheet(null, state) ?: return@Button false
                val target = when {
                    updated.editor != null -> NotesScreenControl.MORE_OPTIONS
                    updated.showsSearch -> NotesScreenControl.CLOSE_SEARCH
                    else -> NotesScreenControl.LIST_OPTIONS
                }
                if (frame.confirmsControl(updated, target)) true else null
            },
        ))
    }
    if (state.editor != null) {
        val note = state.editingNote?.takeUnless { it.ownerOnly } ?: return null
        // spec/app/notes/recording.md, "Story: Discard a recording"
        val recording = state.voiceRecording
        if (recording?.isRecording == true && recording.discardReview != null && recording.noteId == note.id &&
            NotesScreenControl.KEEP_RECORDING in visible && state.transcribingClipId == null
        ) {
            return ScreenSurface("notes", "notes-recording-discard-review", listOf(
                ScreenControl.Button(NotesScreenControl.KEEP_RECORDING.label) {
                    if (uiState.value.editor !== state.editor || !reviewVoiceDiscard(recording, false)) return@Button false
                    if (frame.confirmsControl(uiState.value, NotesScreenControl.STOP_RECORDING)) true else null
                },
            ))
        }
        if (state.transcribingClipId != null) return null
        // spec/app/notes/recording.md, "The owner pauses and goes on, from Notes or from the notification, and a call pauses the recording"
        if (recording?.isRecording == true) {
            val press = frame.pressRecording ?: return null
            if (recording.noteId != note.id || recording.discardReview != null || recording.resumeBlocked ||
                recording.recoveredClip != null || recording.damaged || !state.hasRecordAudioPermission
            ) return null
            val button = if (recording.paused) NotesScreenControl.RESUME_RECORDING else NotesScreenControl.PAUSE_RECORDING
            val changed = if (recording.paused) NotesScreenControl.PAUSE_RECORDING else NotesScreenControl.RESUME_RECORDING
            if (button !in visible || changed in visible) return null
            return ScreenSurface("notes", "notes-recording-active", listOf(
                ScreenControl.Button(button.label) {
                    if (uiState.value !== state) return@Button false
                    press(recording, if (recording.paused) RecordingAction.RESUME else RecordingAction.PAUSE)
                    val updated = uiState.value
                    val actual = updated.voiceRecording ?: return@Button false
                    if (updated.editor !== state.editor || actual.take !== recording.take || actual.noteId != note.id ||
                        actual.paused == recording.paused || actual.recoveredClip != null
                    ) return@Button false
                    if (frame.confirmsControl(updated, changed)) true else null
                },
            ))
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
        val move = ScreenControl.Button(NotesScreenControl.MOVE_MENU.label) {
            val updated = showMoveSheet(note.id, state) ?: return@Button false
            if (frame.confirmsControl(updated, NotesScreenControl.CLOSE_MOVE)) true else null
        }
        if (state.editor.menuOpen) {
            return ScreenSurface("notes", "notes-editor-options", buildList {
                add(ScreenControl.Button(NotesScreenControl.CLOSE_OPTIONS.label) { changeOptions(frame, false) })
                if (NotesScreenControl.PIN in visible) {
                    add(ScreenControl.Button(pinNoteLabel(note.isPinned)) {
                        if (uiState.value !== state) return@Button false
                        setEditorMenuOpen(false)
                        val closed = uiState.value
                        if (closed.editor?.menuOpen != false || closed.editor.visit !== state.editor.visit ||
                            closed.editingNote !== note
                        ) return@Button false
                        if (runCatching { togglePin(note.id) }.isFailure) return@Button null
                        val updated = uiState.value
                        if (updated.editor?.visit !== state.editor.visit || updated.editingNoteId != note.id ||
                            updated.editingNote?.isPinned != !note.isPinned
                        ) return@Button null
                        if (frame.confirmsControl(updated, NotesScreenControl.MORE_OPTIONS)) true else null
                    })
                }
                if (NotesScreenControl.MOVE_MENU in visible) add(move)
            })
        }
        fun editorField(
            target: NotesScreenControl,
            label: String,
            read: (NoteEntry) -> String?,
            edit: (String) -> NotesUiState,
        ) = ScreenControl.Field(label, multiline = true) { value ->
            if (uiState.value !== state) return@Field false
            val updated = runCatching { edit(value) }.getOrNull() ?: return@Field null
            val shown = updated.editingNote
            if (updated.editor?.visit !== state.editor.visit || shown?.id != note.id || read(shown) != value) return@Field null
            if (frame.confirmsControl(updated, target) && uiState.value === updated) true else null
        }
        fun addRow(label: String) = ScreenControl.Button(label) {
            if (uiState.value !== state) return@Button false
            if (runCatching { addToChecklist(note.id) }.isFailure) return@Button null
            val updated = uiState.value
            val shown = updated.editingNote
            if (updated.editor?.visit !== state.editor.visit || shown?.id != note.id) return@Button null
            val added = shown.checklist.getOrNull(note.checklist.size) ?: return@Button null
            if (frame.confirmsControl(updated, NotesScreenControl.ChecklistField(added.id))) true else null
        }
        val controls = buildList {
            for (exit in listOf(NotesScreenControl.BACK, NotesScreenControl.DONE)) {
                if (exit !in visible) continue
                add(ScreenControl.Button(exit.label) {
                    if (uiState.value !== state) return@Button false
                    finishEditor()
                    val updated = uiState.value
                    if (updated.editor != null) return@Button false
                    val target = if (updated.showsSearch) NotesScreenControl.CLOSE_SEARCH else NotesScreenControl.LIST_OPTIONS
                    if (frame.confirmsControl(updated, target)) true else null
                })
            }
            if (NotesScreenControl.MORE_OPTIONS in visible) {
                add(ScreenControl.Button(NotesScreenControl.MORE_OPTIONS.label) { changeOptions(frame, true) })
            }
            if (NotesScreenControl.MOVE_CHIP in visible && state.folderFor(note) != null) add(move)
            if (NotesScreenControl.TITLE in visible) {
                add(editorField(NotesScreenControl.TITLE, NotesScreenControl.TITLE.label, NoteEntry::title) {
                    updateNoteTitle(note.id, it)
                })
            }
            if (NotesScreenControl.BODY in visible && note.showsBodyEditor) {
                add(editorField(NotesScreenControl.BODY, NotesScreenControl.BODY.label, NoteEntry::body) {
                    updateNoteBody(note.id, it)
                })
            }
            if (note.canAddChecklist && NotesScreenControl.CHECKLIST in visible) add(addRow(NotesScreenControl.CHECKLIST.label))
            if (note.canAddChecklist && NotesScreenControl.ADD_ITEM in visible && note.checklist.isNotEmpty()) {
                add(addRow(NotesScreenControl.ADD_ITEM.label))
            }
            note.checklist.forEachIndexed { index, item ->
                val field = NotesScreenControl.ChecklistField(item.id)
                if (field in visible) {
                    add(editorField(field, checklistItemLabel(index), { edited ->
                        edited.checklist.getOrNull(index)?.takeIf { it.id == item.id }?.text
                    }) { updateChecklistItemText(note.id, item.id, it) })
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
            if (control !in visible) null
            else if (tint == note.tint) ScreenControl.SelectedOption(control.label)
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
            NotesListMode.TRASH -> {
                if (NotesScreenControl.CLOSE_TRASH in visible) {
                    navigate(NotesScreenControl.CLOSE_TRASH, NotesListMode.LIST, NotesScreenControl.LIST_OPTIONS)
                } else if (NotesScreenControl.TRASH_HEADING in visible) {
                    add(ScreenControl.Heading(NotesScreenControl.TRASH_HEADING.label))
                }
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
                val opened = uiState.value
                if (opened.editingNoteId == created && frame.confirmsControl(opened, NotesScreenControl.BACK)) true else null
            })
        }
        fun filter(label: String, folderId: String?) {
            add(ScreenControl.Button(label) {
                val updated = selectFolderFromScreen(state, folderId) ?: return@Button false
                val target = when {
                    folderId != null -> NotesScreenControl.CLEAR_FOLDER
                    state.showsSearch -> NotesScreenControl.CLOSE_SEARCH
                    else -> NotesScreenControl.LIST_OPTIONS
                }
                if (frame.confirmsControl(updated, target)) true else null
            })
        }
        if (state.selectedFolder != null) {
            if (NotesScreenControl.CLEAR_FOLDER in visible) filter(NotesScreenControl.CLEAR_FOLDER.label, null)
            if (NotesScreenControl.SHOW_ALL in visible && !notes.hasVisibleNotes && state.searchQuery.isBlank()) {
                filter(NotesScreenControl.SHOW_ALL.label, null)
            }
        } else {
            for ((index, folder) in state.folders.take(NoteFolderRules.MAX_FOLDERS).withIndex()) {
                if (NotesScreenControl.FolderChip(folder.id, index + 1) in visible) {
                    filter("Open folder in position ${index + 1}", folder.id)
                }
                if (size == NOTES_CONTROL_LIMIT) return@buildList
            }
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

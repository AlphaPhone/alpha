package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
internal const val NOTES_SEARCH_LABEL = "Search your notes"

internal fun notesLayoutLabel(isGridMode: Boolean) =
    if (isGridMode) "Single column view" else "Grid view"

internal fun NotesStore.notesScreenSurface(state: NotesUiState): ScreenSurface? {
    if (state.editingNoteId != null) return null
    return ScreenSurface("notes", "notes-list", listOf(
        ScreenControl.Field(NOTES_SEARCH_LABEL) { value ->
            updateSearch(value)
            uiState.value.searchQuery == value
        },
        ScreenControl.Button(notesLayoutLabel(state.isGridMode)) {
            toggleLayoutMode()
            uiState.value.isGridMode != state.isGridMode
        },
    ))
}

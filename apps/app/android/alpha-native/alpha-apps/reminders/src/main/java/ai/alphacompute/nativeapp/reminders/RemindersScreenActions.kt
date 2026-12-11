package ai.alphacompute.nativeapp.reminders

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface

internal const val REMINDERS_SEARCH_LABEL = "Search reminders"
internal const val REMINDERS_CLEAR_SEARCH_LABEL = "Clear"
internal const val REMINDERS_QUICK_ADD_LABEL = "New reminder..."
internal const val REMINDERS_NEW_LABEL = "New reminder"
internal const val REMINDERS_BACK_LABEL = "Back"
internal const val REMINDERS_FILTERS_LABEL = "Sort and filter"
internal const val REMINDERS_TITLE_LABEL = "Title"
internal const val REMINDERS_NOTES_LABEL = "Notes"

internal enum class RemindersCover { FILTERS, OWNER }

internal val reminderPriorityOptions = mapOf(
    ReminderPriority.NONE to "All priorities",
    ReminderPriority.HIGH to "High priority",
    ReminderPriority.MEDIUM to "Medium priority",
    ReminderPriority.LOW to "Low priority",
)

class RemindersScreenFrame internal constructor(
    internal val state: RemindersUiState,
    internal val visibleControls: Set<String>,
)

internal class RemindersScreenFrames {
    private var current: RemindersScreenFrame? = null

    fun capture(state: RemindersUiState?, visibleControls: Set<String>): RemindersScreenFrame? {
        if (state == null) {
            current = null
        } else if (current?.state !== state || current?.visibleControls != visibleControls) {
            current = RemindersScreenFrame(state, visibleControls)
        }
        return current
    }
}

internal fun RemindersStore.remindersScreenSurface(
    frame: RemindersScreenFrame,
    confirm: suspend ((RemindersScreenFrame) -> Boolean) -> Boolean?,
): ScreenSurface? {
    val state = frame.state
    val controls = mutableListOf<ScreenControl>()
    fun button(label: String, press: suspend () -> Boolean?) {
        if (label in frame.visibleControls) controls += ScreenControl.Button(label, press)
    }
    fun field(label: String, multiline: Boolean = false, fill: suspend (String) -> Boolean?) {
        if (label in frame.visibleControls) controls += ScreenControl.Field(label, multiline, fill)
    }
    fun sameList(candidate: RemindersUiState) =
        candidate.editorDraft == null && candidate.navView == state.navView

    val draft = state.editorDraft
    val layer = if (draft != null) {
        fun sameDraft(candidate: RemindersUiState) = candidate.editorDraft?.visit == draft.visit
        if (state.editorPage == ReminderEditorPage.FORM) {
            field(REMINDERS_TITLE_LABEL) { value ->
                updateEditorDraft { it.copy(title = value) }
                confirm {
                    sameDraft(it.state) && it.state.editorPage == ReminderEditorPage.FORM &&
                        REMINDERS_TITLE_LABEL in it.visibleControls && it.state.editorDraft?.title == value
                }
            }
            field(REMINDERS_NOTES_LABEL, multiline = true) { value ->
                updateEditorDraft { it.copy(notes = value) }
                confirm {
                    sameDraft(it.state) && it.state.editorPage == ReminderEditorPage.FORM &&
                        REMINDERS_NOTES_LABEL in it.visibleControls && it.state.editorDraft?.notes == value
                }
            }
            button(REMINDERS_BACK_LABEL) {
                closeEditor()
                confirm { sameList(it.state) && it.state.searchQuery == state.searchQuery && REMINDERS_NEW_LABEL in it.visibleControls }
            }
            val pages = if (draft.dueDate == null) {
                listOf(ReminderEditorPage.LIST, ReminderEditorPage.PRIORITY)
            } else {
                listOf(ReminderEditorPage.REPEAT, ReminderEditorPage.ALERT, ReminderEditorPage.LIST, ReminderEditorPage.PRIORITY)
            }
            for (page in pages) {
                button(page.title) {
                    setEditorPage(page)
                    confirm { sameDraft(it.state) && it.state.editorPage == page && REMINDERS_BACK_LABEL in it.visibleControls }
                }
            }
            if (draft.editingItemId == null) "reminders-editor" else "reminders-edit-editor"
        } else {
            button(REMINDERS_BACK_LABEL) {
                setEditorPage(ReminderEditorPage.FORM)
                confirm { sameDraft(it.state) && it.state.editorPage == ReminderEditorPage.FORM && REMINDERS_BACK_LABEL in it.visibleControls }
            }
            "reminders-editor-${state.editorPage.name.lowercase()}"
        }
    } else if (state.sortMenuOpen) {
        for (sort in ReminderSortKey.entries) {
            button(sort.label) {
                val ascending = if (state.sortKey == sort) !state.sortAscending else sort.defaultAscending
                setSortKey(sort)
                confirm { sameList(it.state) && !it.state.sortMenuOpen && it.state.sortKey == sort &&
                    it.state.sortAscending == ascending && REMINDERS_FILTERS_LABEL in it.visibleControls }
            }
        }
        for ((priority, label) in reminderPriorityOptions) {
            button(label) {
                setPriorityFilter(priority)
                confirm { sameList(it.state) && !it.state.sortMenuOpen && it.state.priorityFilter == priority &&
                    REMINDERS_FILTERS_LABEL in it.visibleControls }
            }
        }
        "reminders-filters"
    } else {
        button(REMINDERS_NEW_LABEL) {
            openNewEditor()
            val visit = uiState.value.editorDraft?.visit
            confirm { visit != null && it.state.editorDraft?.visit == visit && REMINDERS_BACK_LABEL in it.visibleControls }
        }
        if (state.searchQuery.isNotBlank() || state.navView == ReminderNavView.Overview) {
            field(REMINDERS_SEARCH_LABEL) { value ->
                updateSearch(value)
                confirm { sameList(it.state) && it.state.searchQuery == value && REMINDERS_SEARCH_LABEL in it.visibleControls }
            }
            if (state.searchQuery.isNotEmpty()) {
                button(REMINDERS_CLEAR_SEARCH_LABEL) {
                    updateSearch("")
                    confirm {
                        val landed = if (state.navView == ReminderNavView.Overview) REMINDERS_SEARCH_LABEL else REMINDERS_BACK_LABEL
                        sameList(it.state) && it.state.searchQuery.isEmpty() && landed in it.visibleControls
                    }
                }
            }
            if (state.searchQuery.isNotBlank()) {
                "reminders-search"
            } else {
                for (view in ReminderSmartView.entries) {
                    button(view.label) {
                        openSmartView(view)
                        confirm { it.state.navView == ReminderNavView.Smart(view) && REMINDERS_BACK_LABEL in it.visibleControls }
                    }
                }
                "reminders-overview"
            }
        } else {
            button(REMINDERS_BACK_LABEL) {
                navigateToOverview()
                confirm { it.state.navView == ReminderNavView.Overview && REMINDERS_SEARCH_LABEL in it.visibleControls }
            }
            button(REMINDERS_FILTERS_LABEL) {
                setSortMenuOpen(true)
                confirm { sameList(it.state) && it.state.sortMenuOpen && it.visibleControls.any { label ->
                    ReminderSortKey.entries.any { sort -> sort.label == label }
                } }
            }
            field(REMINDERS_QUICK_ADD_LABEL) { value ->
                updateQuickTitle(value)
                confirm { sameList(it.state) && it.state.quickTitle == value && REMINDERS_QUICK_ADD_LABEL in it.visibleControls }
            }
            "reminders-list"
        }
    }
    return controls.takeIf { it.isNotEmpty() }?.let { ScreenSurface("reminders", layer, it) }
}

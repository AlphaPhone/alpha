package ai.alphacompute.nativeapp.reminders

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import ai.alphacompute.nativeapp.common.screen.screenRowPositions

internal const val REMINDERS_SEARCH_LABEL = "Search reminders"
internal const val REMINDERS_NO_MATCHES = "No matches"
internal const val REMINDERS_CLEAR_SEARCH_LABEL = "Clear"
internal const val REMINDERS_QUICK_ADD_LABEL = "New reminder..."
internal const val REMINDERS_NEW_LABEL = "New reminder"
internal const val REMINDERS_NEW_LIST_LABEL = "New list"
internal const val REMINDERS_NEW_LIST_LAYER = "reminders-new-list"
internal const val REMINDERS_LIST_NAME_LABEL = "List name"
internal const val REMINDERS_CLOSE_LIST_LABEL = "Close list editor"
internal const val REMINDERS_CANCEL_LIST_LABEL = "Cancel"
internal const val REMINDERS_BACK_LABEL = "Back"
internal const val REMINDERS_FILTERS_LABEL = "Sort and filter"
internal const val REMINDERS_TITLE_LABEL = "Title"
internal const val REMINDERS_NOTES_LABEL = "Notes"

internal const val REMINDERS_DATE_LABEL = "Date"
internal const val REMINDERS_TIME_LABEL = "Time"
internal const val DEFAULT_MORNING_MINUTE = 9 * 60
internal val reminderTimePresets = listOf(DEFAULT_MORNING_MINUTE, 12 * 60, 15 * 60, 18 * 60)
    .associateBy(ReminderTimeMath::formatMinute)

internal fun reminderDatePresets(today: String) = mapOf(
    "Today" to today,
    "Tomorrow" to ReminderTimeMath.addDays(today, 1),
    "Next week" to ReminderTimeMath.addDays(today, 7),
)

internal fun ReminderEditorDraft.withDate(on: Boolean, today: String) = if (on) {
    copy(dueDate = today, alertMinutes = alertMinutes ?: 0)
} else {
    copy(dueDate = null, dueMinute = null, recurrence = ReminderRecurrence.NONE, alertMinutes = null)
}

internal fun ReminderEditorDraft.withTime(on: Boolean, today: String) = if (on) {
    copy(dueDate = dueDate ?: today, dueMinute = DEFAULT_MORNING_MINUTE, alertMinutes = if (dueDate == null) 0 else alertMinutes)
} else {
    copy(dueMinute = null)
}

internal data class AlertChoice(val minutes: Int?, val label: String)

internal val reminderAlertChoices = listOf(
    AlertChoice(null, "No alert"),
    AlertChoice(0, "At due time"),
    AlertChoice(5, "5 minutes before"),
    AlertChoice(15, "15 minutes before"),
    AlertChoice(30, "30 minutes before"),
    AlertChoice(60, "1 hour before"),
)

internal class ReminderEditorChoice(
    val label: String,
    val controlLabel: String = label,
    val applyTo: (ReminderEditorDraft) -> ReminderEditorDraft,
)

internal fun ReminderEditorPage.choices(lists: List<ReminderList>): List<ReminderEditorChoice> = when (this) {
    ReminderEditorPage.REPEAT -> ReminderRecurrence.entries.map { recurrence ->
        ReminderEditorChoice(recurrence.displayLabel) { it.copy(recurrence = recurrence) }
    }
    ReminderEditorPage.ALERT -> reminderAlertChoices.map { alert ->
        ReminderEditorChoice(alert.label) { it.copy(alertMinutes = alert.minutes) }
    }
    ReminderEditorPage.PRIORITY -> ReminderPriority.entries.map { priority ->
        ReminderEditorChoice(priority.label) { it.copy(priority = priority) }
    }
    ReminderEditorPage.LIST -> lists.mapIndexed { index, list ->
        ReminderEditorChoice(list.name, "Select list in position ${index + 1}") { it.copy(listId = list.id) }
    }
    ReminderEditorPage.FORM -> emptyList()
}

internal enum class RemindersCover { FILTERS, OWNER }

internal class ReminderListChoice(
    val key: String,
    val label: String,
    val applyTo: (ReminderListDraft) -> ReminderListDraft,
)

internal val reminderListColors = listOf("Accent", "Blue", "Green", "Amber", "Rose", "Violet").map { label ->
    val key = label.lowercase()
    ReminderListChoice(key, label) { it.copy(color = key) }
}

internal val reminderListIcons = listOf(
    "list" to "List", "home" to "Home", "work" to "Work", "shopping" to "Shopping",
    "heart" to "Personal", "star" to "Star", "bookmark" to "Bookmark", "bolt" to "Quick",
).map { (key, label) -> ReminderListChoice(key, label) { it.copy(icon = key) } }

internal fun reverseSortLabel(ascending: Boolean) = if (ascending) "Sort descending" else "Sort ascending"

internal fun completedFilterLabel(showCompleted: Boolean) = if (showCompleted) "Hide completed" else "Show completed"

internal val reminderPriorityOptions = mapOf(
    ReminderPriority.NONE to "All priorities",
    ReminderPriority.HIGH to "High priority",
    ReminderPriority.MEDIUM to "Medium priority",
    ReminderPriority.LOW to "Low priority",
)

internal sealed interface ReminderScreenRow {
    val position: Int
}

internal data class ReminderListRow(override val position: Int, val list: ReminderList) : ReminderScreenRow {
    val label get() = "Open list in position $position"

    fun matches(state: RemindersUiState) =
        position in screenRowPositions && !list.isDefault && list.id != DEFAULT_REMINDER_LIST_ID &&
            state.lists.getOrNull(position - 1) === list && state.lists.singleOrNull { it.id == list.id } === list
}

internal data class ReminderRow(override val position: Int, val item: ReminderItem) : ReminderScreenRow {
    val label get() = "Open reminder in position $position"
}

class RemindersScreenFrame internal constructor(
    internal val state: RemindersUiState,
    internal val visibleControls: Set<String>,
    internal val today: String,
    internal val rows: List<ReminderScreenRow> = emptyList(),
)

internal class RemindersScreenFrames {
    private var current: RemindersScreenFrame? = null

    fun capture(
        state: RemindersUiState?,
        visibleControls: Set<String>,
        today: String,
        rows: List<ReminderScreenRow> = emptyList(),
    ): RemindersScreenFrame? {
        if (state == null) {
            current = null
        } else if (current?.state !== state || current?.visibleControls != visibleControls || current?.today != today ||
            current?.rows != rows
        ) {
            current = RemindersScreenFrame(state, visibleControls, today, rows)
        }
        return current
    }
}

internal fun RemindersUiState.defaultListControl(): ReminderList? = lists.singleOrNull {
    it.id == DEFAULT_REMINDER_LIST_ID || it.isDefault || it.name.trim().equals(DEFAULT_REMINDER_LIST_NAME, ignoreCase = true)
}?.takeIf { it.id == DEFAULT_REMINDER_LIST_ID && it.isDefault && it.name == DEFAULT_REMINDER_LIST_NAME }

internal fun RemindersStore.remindersScreenSurface(
    frame: RemindersScreenFrame,
    confirm: suspend ((RemindersScreenFrame) -> Boolean) -> Boolean?,
): ScreenSurface? {
    val state = frame.state
    if (!sourceCurrent() || uiState.value !== state) return null
    val controls = mutableListOf<ScreenControl>()
    fun button(label: String, selected: Boolean = false, press: suspend () -> Boolean?) {
        if (label !in frame.visibleControls) return
        controls += if (selected) ScreenControl.SelectedOption(label) else ScreenControl.Button(label, press)
    }
    fun field(label: String, multiline: Boolean = false, fill: suspend (String) -> Boolean?) {
        if (label in frame.visibleControls) controls += ScreenControl.Field(label, multiline, fill)
    }
    fun sameList(candidate: RemindersUiState) =
        candidate.listDraft == null && candidate.editorDraft == null && candidate.navView == state.navView

    fun searchDrawn(drawn: RemindersScreenFrame, results: List<ReminderItem>, opened: ReminderEditorDraft? = null): Boolean {
        if (drawn.state.isSyncing || REMINDERS_SEARCH_LABEL !in drawn.visibleControls || displayedItems(drawn.state) != results) return false
        if (results.isEmpty()) return opened?.editingItemId == null && REMINDERS_NO_MATCHES in drawn.visibleControls
        return drawn.rows.any { row ->
            row is ReminderRow && results.getOrNull(row.position - 1) == row.item && (opened?.editingItemId == null ||
                (row.item.id == opened.editingItemId && row.item.revision == opened.originalRevision))
        }
    }

    val draft = state.editorDraft
    val listDraft = state.listDraft
    val layer = if (listDraft != null) {
        if (listDraft.editingListId != null || draft != null || state.sortMenuOpen ||
            state.navView != ReminderNavView.Overview || state.searchQuery.isNotBlank()
        ) return null
        suspend fun edit(label: String, next: ReminderListDraft): Boolean? {
            if (!sourceCurrent() || uiState.value !== state) return false
            updateListDraft(listDraft.visit) { if (it === listDraft) next else it }
            return confirm { it.state.listDraft == next && label in it.visibleControls }
        }
        field(REMINDERS_LIST_NAME_LABEL) { value -> edit(REMINDERS_LIST_NAME_LABEL, listDraft.copy(name = value)) }
        fun choices(options: List<ReminderListChoice>, selected: String) {
            for (option in options) {
                button(option.label, option.key == selected) {
                    edit(option.label, option.applyTo(listDraft))
                }
            }
        }
        choices(reminderListColors, listDraft.color)
        choices(reminderListIcons, listDraft.icon)
        for (label in listOf(REMINDERS_CLOSE_LIST_LABEL, REMINDERS_CANCEL_LIST_LABEL)) {
            button(label) {
                if (!sourceCurrent() || uiState.value !== state) return@button false
                closeListEditor(listDraft)
                confirm { sameList(it.state) && REMINDERS_NEW_LIST_LABEL in it.visibleControls }
            }
        }
        REMINDERS_NEW_LIST_LAYER
    } else if (draft != null) {
        fun sameDraft(candidate: RemindersUiState) = candidate.editorDraft?.visit == draft.visit
        if (state.editorPage == ReminderEditorPage.FORM) {
            fun timing(label: String, next: ReminderEditorDraft) {
                if (next == draft) return
                button(label) {
                    if (uiState.value !== state || frame.today != editorToday()) return@button false
                    updateEditorDraft { if (it === draft) next else it }
                    val expected = uiState.value
                    if (expected.editorDraft != next.copy(changed = true, error = null)) return@button false
                    confirm { it.state === expected && it.today == frame.today && label in it.visibleControls }
                }
            }
            timing(REMINDERS_DATE_LABEL, draft.withDate(draft.dueDate == null, frame.today))
            timing(REMINDERS_TIME_LABEL, draft.withTime(draft.dueMinute == null, frame.today))
            if (draft.dueDate != null) {
                for ((label, date) in reminderDatePresets(frame.today)) timing(label, draft.copy(dueDate = date))
            }
            if (draft.dueMinute != null) {
                for ((label, minute) in reminderTimePresets) timing(label, draft.copy(dueMinute = minute))
            }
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
                if (!sourceCurrent() || uiState.value !== state) return@button false
                val searching = state.searchQuery.isNotBlank()
                val results = if (searching) displayedItems(state) else emptyList()
                val closed = state.copy(editorDraft = null)
                closeEditor()
                confirm { returned ->
                    returned.state == closed && REMINDERS_NEW_LABEL in returned.visibleControls &&
                        (!searching || searchDrawn(returned, results, draft))
                }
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
            if (draft.editingItemId == null) state.editorPage.layer else "reminders-edit-editor"
        } else {
            button(REMINDERS_BACK_LABEL) {
                setEditorPage(ReminderEditorPage.FORM)
                confirm { sameDraft(it.state) && it.state.editorPage == ReminderEditorPage.FORM && REMINDERS_BACK_LABEL in it.visibleControls }
            }
            val available = when (state.editorPage) {
                ReminderEditorPage.LIST -> !state.isSyncing && REMINDERS_BACK_LABEL in frame.visibleControls
                ReminderEditorPage.PRIORITY -> true
                ReminderEditorPage.REPEAT, ReminderEditorPage.ALERT -> draft.dueDate != null
                ReminderEditorPage.FORM -> false
            }
            if (available) {
                for (choice in state.editorPage.choices(state.lists)) {
                    button(choice.controlLabel) {
                        if (!sourceCurrent() || uiState.value !== state) return@button false
                        val expected = draft.edited(choice.applyTo)
                        updateEditorDraft(choice.applyTo)
                        setEditorPage(ReminderEditorPage.FORM)
                        confirm {
                            it.state.editorDraft == expected && it.state.lists == state.lists &&
                                it.state.editorPage == ReminderEditorPage.FORM &&
                                REMINDERS_BACK_LABEL in it.visibleControls
                        }
                    }
                }
            }
            state.editorPage.layer
        }
    } else if (state.sortMenuOpen) {
        val closed = state.copy(sortMenuOpen = false)
        fun choice(label: String, selected: Boolean, expected: RemindersUiState, change: () -> Unit) {
            button(label, selected) {
                if (!sourceCurrent() || uiState.value !== state) return@button false
                change()
                confirm { it.state == expected && REMINDERS_FILTERS_LABEL in it.visibleControls }
            }
        }
        for (sort in ReminderSortKey.entries) {
            choice(sort.label, state.sortKey == sort, closed.copy(sortKey = sort, sortAscending = sort.defaultAscending)) {
                setSortKey(sort)
            }
        }
        if (state.sortKey.label in frame.visibleControls) {
            choice(reverseSortLabel(state.sortAscending), false, closed.copy(sortAscending = !state.sortAscending)) {
                setSortKey(state.sortKey)
            }
        }
        if (state.navView is ReminderNavView.CustomList || state.navView == ReminderNavView.Smart(ReminderSmartView.ALL)) {
            choice(completedFilterLabel(state.showCompleted), false, closed.copy(showCompleted = !state.showCompleted), ::toggleShowCompleted)
        }
        for ((priority, label) in reminderPriorityOptions) {
            choice(label, state.priorityFilter == priority, closed.copy(priorityFilter = priority)) {
                setPriorityFilter(priority)
            }
        }
        "reminders-filters"
    } else {
        button(REMINDERS_NEW_LABEL) {
            openNewEditor()
            val visit = uiState.value.editorDraft?.visit
            confirm { visit != null && it.state.editorDraft?.visit == visit && REMINDERS_BACK_LABEL in it.visibleControls }
        }
        val searching = state.searchQuery.isNotBlank()
        val anchor = if (searching) REMINDERS_SEARCH_LABEL else REMINDERS_BACK_LABEL
        if (!state.isSyncing && anchor in frame.visibleControls && frame.rows.isNotEmpty()) {
            val items = displayedItems(state)
            for (row in frame.rows) {
                if (row !is ReminderRow) continue
                val index = row.position - 1
                if (items.getOrNull(index) !== row.item) continue
                controls += ScreenControl.Button(row.label) {
                    if (!sourceCurrent() || uiState.value !== state || displayedItems(state).getOrNull(index) !== row.item ||
                        state.items.singleOrNull { it.id == row.item.id } !== row.item
                    ) return@Button false
                    if (!openEditEditor(row.item.id)) return@Button false
                    val opened = uiState.value.editorDraft ?: return@Button false
                    confirm {
                        it.state.editorDraft === opened && opened.editingItemId == row.item.id &&
                            opened.originalRevision == row.item.revision && it.state.editorPage == ReminderEditorPage.FORM &&
                            REMINDERS_BACK_LABEL in it.visibleControls && REMINDERS_TITLE_LABEL in it.visibleControls
                    }
                }
            }
        }
        if (searching || state.navView == ReminderNavView.Overview) {
            field(REMINDERS_SEARCH_LABEL) { value ->
                if (!sourceCurrent() || uiState.value !== state) return@field false
                updateSearch(value)
                val expected = uiState.value
                val results = if (value.isBlank()) emptyList() else displayedItems(expected)
                confirm {
                    it.state === expected && it.state.searchQuery == value && REMINDERS_SEARCH_LABEL in it.visibleControls &&
                        (value.isBlank() || searchDrawn(it, results))
                }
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
            if (searching) {
                "reminders-search"
            } else {
                button(REMINDERS_NEW_LIST_LABEL) {
                    if (uiState.value !== state) return@button false
                    openListEditor(null)
                    val opened = uiState.value.listDraft ?: return@button false
                    confirm {
                        it.state.listDraft === opened && REMINDERS_LIST_NAME_LABEL in it.visibleControls
                    }
                }
                state.defaultListControl()?.let { list ->
                    button(DEFAULT_REMINDER_LIST_NAME) {
                        if (!sourceCurrent() || uiState.value !== state) return@button false
                        openCustomList(list.id)
                        confirm {
                            it.state.navView == ReminderNavView.CustomList(list.id) && it.state.selectedListId == list.id &&
                                it.state.defaultListControl() === list && it.state.editorDraft == null && it.state.listDraft == null &&
                                !it.state.sortMenuOpen && it.state.searchQuery.isBlank() && REMINDERS_BACK_LABEL in it.visibleControls
                        }
                    }
                }
                if (state.searchQuery.isEmpty() && !state.isSyncing && REMINDERS_SEARCH_LABEL in frame.visibleControls &&
                    canOpenOtherLists(state)
                ) {
                    for (row in frame.rows) {
                        if (row !is ReminderListRow || !row.matches(state)) continue
                        controls += ScreenControl.Button(row.label) {
                            if (!canOpenOtherLists(state) || !row.matches(state)) return@Button false
                            openCustomList(row.list.id)
                            confirm {
                                it.state.navView == ReminderNavView.CustomList(row.list.id) && it.state.selectedListId == row.list.id &&
                                    it.state.lists === state.lists && !it.state.isSyncing && it.state.editorDraft == null &&
                                    it.state.listDraft == null && !it.state.sortMenuOpen && it.state.searchQuery.isEmpty() &&
                                    REMINDERS_BACK_LABEL in it.visibleControls
                            }
                        }
                    }
                }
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
            for (day in QuickReminderDay.entries) {
                if (day.label !in frame.visibleControls) continue
                controls += ScreenControl.Toggle(day.label, day == state.quickPreset) {
                    if (!sourceCurrent() || uiState.value !== state || frame.today != editorToday()) return@Toggle false
                    val next = day.toggled(state.quickPreset)
                    updateQuickPreset(next)
                    confirm {
                        it.state == state.copy(quickPreset = next) && it.today == frame.today && day.label in it.visibleControls
                    }
                }
            }
            "reminders-list"
        }
    }
    return controls.takeIf { it.isNotEmpty() }?.let { ScreenSurface("reminders", layer, it) }
}

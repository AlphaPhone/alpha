package ai.alphacompute.nativeapp.reminders

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface

internal const val REMINDERS_SEARCH_LABEL = "Search reminders"
internal const val REMINDERS_QUICK_ADD_LABEL = "Quick reminder"

class RemindersScreenFrame internal constructor(
    internal val state: RemindersUiState,
)

internal class RemindersScreenFrames {
    private var current: RemindersScreenFrame? = null

    fun capture(state: RemindersUiState?): RemindersScreenFrame? {
        if (state == null) {
            current = null
        } else if (current?.state !== state) {
            current = RemindersScreenFrame(state)
        }
        return current
    }
}

internal fun RemindersStore.remindersScreenSurface(frame: RemindersScreenFrame): ScreenSurface {
    val state = frame.state
    val draft = state.editorDraft
    if (draft != null) {
        val controls = listOf(
            ScreenControl.Button("Close editor") {
                closeEditor()
                uiState.value.editorDraft == null
            },
            ScreenControl.Field("Reminder title") { value ->
                updateEditorDraft { it.copy(title = value) }
                uiState.value.editorDraft?.title == value
            },
            ScreenControl.Field("Notes", multiline = true) { value ->
                updateEditorDraft { it.copy(notes = value) }
                uiState.value.editorDraft?.notes == value
            },
            ScreenControl.Field("Due date (YYYY-MM-DD)") { value ->
                val cleaned = value.trim().takeIf { it.isNotEmpty() }
                if (cleaned != null && ReminderTimeMath.parseCivilDate(cleaned) == null) {
                    false
                } else {
                    updateEditorDraft {
                        it.copy(
                            dueDate = cleaned,
                            dueMinute = if (cleaned == null) null else it.dueMinute,
                            recurrence = if (cleaned == null) ReminderRecurrence.NONE else it.recurrence,
                            alertMinutes = when {
                                cleaned == null -> null
                                it.dueDate == null -> 0
                                else -> it.alertMinutes
                            },
                        )
                    }
                    uiState.value.editorDraft?.dueDate == cleaned
                }
            },
            ScreenControl.Button("Save reminder") {
                saveEditorDraft() != null
            },
        )
        return ScreenSurface("reminders", "reminders-editor", controls)
    }

    val controls = buildList {
        add(
            ScreenControl.Field(REMINDERS_SEARCH_LABEL) { value ->
                updateSearch(value)
                uiState.value.searchQuery == value
            },
        )
        add(
            ScreenControl.Field(REMINDERS_QUICK_ADD_LABEL) { value ->
                updateQuickTitle(value)
                uiState.value.quickTitle == value
            },
        )
        add(
            ScreenControl.Button("Add quick reminder") {
                quickCreateFromInput() != null
            },
        )
        add(
            ScreenControl.Button("New reminder") {
                openNewEditor()
                uiState.value.editorDraft != null
            },
        )
        add(
            ScreenControl.Button("Sync reminders") {
                syncWithAgent()
                true
            },
        )
        for (tab in ReminderTab.entries) {
            add(
                ScreenControl.Button("Tab ${tab.label}") {
                    selectTab(tab)
                    uiState.value.activeTab == tab
                },
            )
        }
    }
    return ScreenSurface("reminders", "reminders-list", controls)
}

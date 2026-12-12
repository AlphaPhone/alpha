package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface

internal const val NEW_EVENT_LABEL = "New event"
internal const val TODAY_LABEL = "Today"
internal const val PREV_PERIOD_LABEL = "Previous"
internal const val NEXT_PERIOD_LABEL = "Next"
internal const val CLOSE_EVENT_LABEL = "Close event"
internal const val EDIT_EVENT_LABEL = "Edit event"
internal const val CANCEL_EVENT_DRAFT_LABEL = "Cancel"
internal const val CLOSE_CALENDAR_APPROVAL_LABEL = "Done"

internal fun CalendarStore.calendarScreenSurface(state: CalendarUiState): ScreenSurface? {
    if (state.pendingDeleteEventId != null) return null

    state.draft?.let { draft ->
        if (draft.approvalPending) {
            return ScreenSurface(
                view = "calendar",
                layer = "calendar-approval-pending",
                controls = listOf(ScreenControl.Button(CLOSE_CALENDAR_APPROVAL_LABEL) {
                    closeDraft(draft.visit)
                }),
            )
        }
        return ScreenSurface(
            view = "calendar",
            layer = if (draft.isEditing) "calendar-edit-event" else "calendar-new-event",
            controls = listOf(
                ScreenControl.Field(CalendarDraftField.TITLE.label) { value ->
                    updateDraftField(draft.visit, CalendarDraftField.TITLE, value)
                },
                ScreenControl.Field(CalendarDraftField.LOCATION.label) { value ->
                    updateDraftField(draft.visit, CalendarDraftField.LOCATION, value)
                },
                ScreenControl.Field(CalendarDraftField.NOTES.label, multiline = true) { value ->
                    updateDraftField(draft.visit, CalendarDraftField.NOTES, value)
                },
                ScreenControl.Button(CANCEL_EVENT_DRAFT_LABEL) {
                    closeDraft(draft.visit)
                },
            ),
        )
    }

    state.selectedEvent?.let { selected ->
        val controls = buildList {
            add(
                ScreenControl.Button(CLOSE_EVENT_LABEL) {
                    closeEventDetail()
                    uiState.value.selectedEventId == null
                },
            )
            if (selected.supportsEditing && (!selected.fromProvider || state.permissions.writeCalendar)) {
                add(
                    ScreenControl.Button(EDIT_EVENT_LABEL) {
                        openEditEventDraft(selected.id) != null
                    },
                )
            }
        }
        return ScreenSurface("calendar", "calendar-event-detail", controls)
    }

    val controls = buildList {
        for (mode in CalendarViewMode.entries) {
            add(
                ScreenControl.Button(mode.label) {
                    selectViewMode(mode)
                    uiState.value.viewMode == mode
                },
            )
        }
        add(
            ScreenControl.Button(TODAY_LABEL) {
                jumpToToday()
                true
            },
        )
        add(
            ScreenControl.Button(PREV_PERIOD_LABEL) {
                navigatePeriod(-1)
                true
            },
        )
        add(
            ScreenControl.Button(NEXT_PERIOD_LABEL) {
                navigatePeriod(1)
                true
            },
        )
        add(
            ScreenControl.Button(NEW_EVENT_LABEL) {
                openNewEventDraft()
                uiState.value.draft != null
            },
        )
    }
    return ScreenSurface(
        view = "calendar",
        layer = "calendar-${state.viewMode.name.lowercase()}",
        controls = controls,
    )
}

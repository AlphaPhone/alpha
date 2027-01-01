package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.nativeapp.common.screen.SCREEN_CONTROL_LIMIT
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import ai.alphacompute.nativeapp.common.screen.screenRowPositions
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit

internal const val NEW_EVENT_LABEL = "New event"
internal const val TODAY_LABEL = "Today"
internal const val REFRESH_CALENDAR_LABEL = "Refresh"
internal const val RETRY_CALENDAR_LABEL = "Retry"
internal const val PREV_PERIOD_LABEL = "Previous"
internal const val NEXT_PERIOD_LABEL = "Next"
internal const val OPEN_MONTH_PICKER_LABEL = "Open month picker"
internal const val CLOSE_MONTH_PICKER_LABEL = "Close month picker"
internal const val SEARCH_EVENTS_LABEL = "Search events"
internal const val CLOSE_SEARCH_LABEL = "Close search"
internal const val CLOSE_EVENT_LABEL = "Close event"
internal const val EDIT_EVENT_LABEL = "Edit event"
internal const val CANCEL_EVENT_DRAFT_LABEL = "Cancel"
internal const val CLOSE_CALENDAR_APPROVAL_LABEL = "Done"
internal const val DISMISS_CALENDAR_STATUS_LABEL = "Dismiss"
internal const val CLOSE_REMINDER_LABEL = "Back to calendar"
internal val calendarHourLabels = List(24) { "New event at ${it.toString().padStart(2, '0')}:00" }
private const val CALENDAR_DRAFT_CONTROL_LIMIT = 60

internal data class CalendarWeekTarget(val label: String, val date: LocalDate)

internal fun calendarWeekTargets(selected: LocalDate) = listOf(
    CalendarWeekTarget("Previous week", selected.minusWeeks(1)),
    CalendarWeekTarget("Next week", selected.plusWeeks(1)),
).filter { CalendarDateMath.supports(it.date) }

internal data class CalendarEventRow(val position: Int, val event: CalendarEvent, val mount: Any) {
    val label: String get() = "Open event in position $position"
}

class CalendarScreenFrame internal constructor(
    val state: CalendarUiState,
    val today: LocalDate,
    val visibleDraftControls: Set<CalendarDraftControl>,
    val visibleNavigation: Set<String> = emptySet(),
    internal val visibleEventRows: List<CalendarEventRow> = emptyList(),
    internal val drawnEvent: CalendarEvent? = null,
)

internal fun CalendarUiState.canOpenVisibleEventRows(): Boolean = draft == null && selectedEvent == null && selectedReminder == null &&
    reopening == null && pendingDeletion == null && (panel is CalendarPanel.Search || (panel == CalendarPanel.Closed &&
        (viewMode == CalendarViewMode.DAY || viewMode == CalendarViewMode.AGENDA)))

// spec/app/calendar/index.md, "An event opens from the rows shown, with what it offers"
private fun CalendarEvent.ordinaryPhoneEvent(): Boolean =
    source == CalendarSource.DEVICE && !backedByAgent && !repeating && cancellationMode != CalendarEvent.DECLINE_CANCELLATION_MODE

internal fun CalendarStore.calendarScreenSurface(
    frame: CalendarScreenFrame,
    confirm: suspend ((CalendarScreenFrame) -> Boolean) -> Boolean?,
): ScreenSurface? {
    val state = frame.state
    if (uiState.value !== state || state.reminderBusy || state.pendingDeletion != null ||
        state.draft?.approvalPending == true
    ) return null
    suspend fun confirmState(matches: (CalendarUiState) -> Boolean) = confirm { matches(it.state) }

    val dismiss = if (state.statusBanner != null && DISMISS_CALENDAR_STATUS_LABEL in frame.visibleNavigation) {
        ScreenControl.Button(DISMISS_CALENDAR_STATUS_LABEL) {
            if (uiState.value !== state) return@Button false
            clearStatusBanner()
            confirm {
                it.state.statusBanner == null && DISMISS_CALENDAR_STATUS_LABEL !in it.visibleNavigation &&
                    it.state.selectedReminder === state.selectedReminder &&
                    (state.selectedReminder == null || CLOSE_REMINDER_LABEL in it.visibleNavigation)
            }
        }
    } else null

    // spec/app/calendar/index.md, "Opening a reminder shows that reminder by itself until I go back"
    if (state.selectedReminder != null) {
        if (state.draft != null || state.selectedEventId != null || state.panel != CalendarPanel.Closed ||
            CLOSE_REMINDER_LABEL !in frame.visibleNavigation
        ) return null
        return ScreenSurface("calendar", "calendar-reminder", listOfNotNull(
            ScreenControl.Button(CLOSE_REMINDER_LABEL) {
                if (!closeReminder(state)) return@Button false
                confirm { drawn ->
                    val current = drawn.state
                    current === uiState.value && current.selectedDate == state.selectedDate &&
                        current.viewMode == state.viewMode && current.panel == CalendarPanel.Closed &&
                        current.draft == null && current.selectedEventId == null && current.selectedReminder == null &&
                        CLOSE_REMINDER_LABEL !in drawn.visibleNavigation && (if (state.viewMode == CalendarViewMode.AGENDA) {
                            CalendarViewMode.DAY.label in drawn.visibleNavigation
                        } else state.selectedDate.toString() in drawn.visibleNavigation)
                }
            },
            dismiss,
        ))
    }

    state.draft?.let { draft ->
        val fields = frame.visibleDraftControls.filterIsInstance<CalendarDraftField>().map { field ->
            ScreenControl.Field(field.label, multiline = field == CalendarDraftField.NOTES) { value ->
                if (uiState.value !== state || !updateDraftField(draft.visit, field, value)) return@Field false
                confirm { rendered ->
                    val current = rendered.state.draft
                    current != null && current.visit == draft.visit && field in rendered.visibleDraftControls &&
                        field.read(current) == value
                }
            }
        }
        val steps = frame.visibleDraftControls.filterIsInstance<CalendarTimeStep>().filter { it.available(draft) }.map { step ->
            ScreenControl.Button(step.label) {
                if (uiState.value !== state || !stepDraftTime(draft.visit, step)) return@Button false
                val expected = uiState.value.draft ?: return@Button null
                if (expected.visit != draft.visit || expected == draft) return@Button false
                confirm { rendered -> rendered.state.draft === expected && step in rendered.visibleDraftControls }
            }
        }
        val allDay = CalendarDraftControl.AllDay.takeIf { !draft.timingLocked && it in frame.visibleDraftControls }?.let { control ->
            ScreenControl.Button(control.label) {
                if (uiState.value !== state || !setDraftAllDay(draft.visit, !draft.isAllDay)) return@Button false
                val expected = uiState.value.draft ?: return@Button null
                if (expected != draft.copy(isAllDay = !draft.isAllDay)) return@Button false
                confirm { rendered ->
                    rendered.state.draft === expected && (control in rendered.visibleDraftControls ||
                        (!expected.isAllDay && rendered.visibleDraftControls.any { it is CalendarTimeStep }))
                }
            }
        }
        val cancel = ScreenControl.Button(CANCEL_EVENT_DRAFT_LABEL) {
            if (uiState.value !== state || !closeDraft(draft.visit)) return@Button false
            confirmState { it.draft == null && it.selectedEventId == state.selectedEventId && it.panel == state.panel }
        }
        val controls = fields + steps + listOfNotNull(allDay, cancel)
        val choices = buildList {
            for (date in draft.quickDates(frame.today)) {
                val choice = CalendarDraftControl.QuickDate(date)
                if (date == draft.startDate || choice !in frame.visibleDraftControls) continue
                val days = ChronoUnit.DAYS.between(draft.startDate, date)
                val shifted = draft.shiftedBy(days) ?: continue
                add(ScreenControl.Button(choice.label) {
                    if (uiState.value !== state || !shiftDraftStartDate(draft.visit, days)) return@Button false
                    confirm { it.state.draft == shifted && choice in it.visibleDraftControls }
                })
            }
            if (!draft.canSelectCalendar) return@buildList
            val calendars = state.writableCalendars
            for (choice in frame.visibleDraftControls.filterIsInstance<CalendarDraftControl.Destination>().sortedBy { it.position }) {
                if (size + controls.size >= CALENDAR_DRAFT_CONTROL_LIMIT) break
                if (choice.position !in screenRowPositions || calendars.getOrNull(choice.position - 1) != choice.account ||
                    draft.matchesCalendar(choice.account)
                ) continue
                add(ScreenControl.Button(choice.label) {
                    if (uiState.value !== state || !selectDraftCalendar(draft.visit, choice.account)) return@Button false
                    val expected = uiState.value.draft ?: return@Button null
                    if (expected.visit != draft.visit || !expected.matchesCalendar(choice.account)) return@Button null
                    val receipt = if (expected.hasOtherDestination(calendars)) choice else CalendarDraftControl.DestinationSummary
                    confirm { it.state.draft === expected && receipt in it.visibleDraftControls }
                })
            }
        }
        return ScreenSurface(
            view = "calendar",
            layer = if (draft.isEditing) "calendar-edit-event" else "calendar-new-event",
            controls = controls + choices,
        )
    }

    state.selectedEvent?.let { selected ->
        val controls = buildList {
            add(ScreenControl.Button(CLOSE_EVENT_LABEL) {
                closeEventDetail()
                confirmState { it.selectedEventId == null && it.draft == null && it.panel == state.panel }
            })
            dismiss?.let(::add)
            if (selected.ordinaryPhoneEvent() && selected.supportsEditing &&
                (!selected.fromProvider || state.permissions.writeCalendar)
            ) {
                add(ScreenControl.Button(EDIT_EVENT_LABEL) {
                    val visit = openEditEventDraft(selected.id) ?: return@Button false
                    confirmState { it.draft?.let { current -> current.visit == visit && current.editingEvent?.id == selected.id } == true }
                })
            }
        }
        return ScreenSurface("calendar", "calendar-event-detail", controls)
    }

    fun isLanding(current: CalendarUiState): Boolean =
        current.draft == null && current.selectedEvent == null && current.selectedReminder == null && current.reopening == null
    fun onPanel(expected: CalendarPanel): (CalendarUiState) -> Boolean = { isLanding(it) && it.panel == expected }
    val month = state.panel == CalendarPanel.Month
    val day = state.panel == CalendarPanel.Closed && state.viewMode == CalendarViewMode.DAY
    val schedule = state.panel == CalendarPanel.Closed && state.viewMode == CalendarViewMode.AGENDA
    val read = when {
        month -> REFRESH_CALENDAR_LABEL
        day && phoneOnly && state.syncStatus.deviceIncomplete && !state.syncStatus.incomplete -> RETRY_CALENDAR_LABEL
        else -> null
    }

    val controls = buildList {
        dismiss?.let(::add)
        if (read != null && read in frame.visibleNavigation && !state.syncStatus.isSyncing && canReadCalendar(state)) {
            add(ScreenControl.Button(read) {
                if (uiState.value !== state || !canReadCalendar(state)) return@Button false
                val fresh = refreshCalendar() ?: return@Button null
                if (fresh === state || fresh.syncStatus.readNotice != null || !canReadCalendar(fresh) ||
                    fresh.permissions.readCalendar != state.permissions.readCalendar || !stillOnPage(state)
                ) return@Button null
                confirm {
                    it.state === fresh && RETRY_CALENDAR_LABEL !in it.visibleNavigation &&
                        (if (month) read in it.visibleNavigation else state.selectedDate.toString() in it.visibleNavigation)
                }
            })
        }
        if (month) {
            add(ScreenControl.Button(CLOSE_MONTH_PICKER_LABEL) {
                closeCalendarPanel()
                confirmState(onPanel(CalendarPanel.Closed))
            })
            for (mode in listOf(CalendarViewMode.DAY, CalendarViewMode.AGENDA)) {
                add(ScreenControl.Button(mode.label) {
                    val date = if (mode == CalendarViewMode.AGENDA && state.viewMode != mode) state.today else state.selectedDate
                    selectViewMode(mode)
                    confirmState { isLanding(it) && it.panel == CalendarPanel.Closed && it.viewMode == mode && it.selectedDate == date }
                })
            }
            for ((label, delta) in listOf(PREV_PERIOD_LABEL to -1, NEXT_PERIOD_LABEL to 1)) {
                val expected = state.selectedDate.plusMonths(delta.toLong())
                if (!CalendarDateMath.supports(expected)) continue
                add(ScreenControl.Button(label) {
                    shiftMonthPicker(delta)
                    confirmState { isLanding(it) && it.panel == CalendarPanel.Month && it.selectedDate == expected }
                })
            }
            add(ScreenControl.Button(SEARCH_EVENTS_LABEL) {
                openCalendarSearch()
                confirmState(onPanel(CalendarPanel.Search()))
            })
        } else {
            add(ScreenControl.Button(OPEN_MONTH_PICKER_LABEL) {
                openMonthPicker()
                confirmState(onPanel(CalendarPanel.Month))
            })
            add(ScreenControl.Button(NEW_EVENT_LABEL) {
                val visit = openNewEventDraft()
                confirmState { it.draft?.let { current -> current.visit == visit && !current.isEditing } == true }
            })
        }
        // spec/app/calendar/index.md, "Picking a day in the week strip or the month dialog shows that day's timeline"
        fun dateButton(label: String, date: LocalDate) = ScreenControl.Button(label) {
            if (uiState.value !== state) return@Button false
            if (month) chooseMonthDay(date) else selectDate(date)
            val selected = uiState.value
            confirm { rendered ->
                val current = rendered.state
                isLanding(current) && current.panel == CalendarPanel.Closed && current.viewMode == CalendarViewMode.DAY &&
                    current.selectedDate == date && current.visibleMonth == YearMonth.from(date) &&
                    current.navigationRevision == selected.navigationRevision && current.screenRevision > state.screenRevision &&
                    date.toString() in rendered.visibleNavigation
            }
        }
        if (day && state.selectedDate.toString() in frame.visibleNavigation) {
            for (target in calendarWeekTargets(state.selectedDate)) add(dateButton(target.label, target.date))
        }
        val dates = when {
            month -> (1..state.visibleMonth.lengthOfMonth()).map(state.visibleMonth::atDay)
            day -> CalendarDateMath.buildWeekDays(state.selectedDate)
            else -> emptyList()
        }
        for (date in dates) {
            if (date.toString() !in frame.visibleNavigation || date == state.selectedDate || !CalendarDateMath.supports(date)) continue
            val label = if (month) "Choose day ${date.dayOfMonth}" else "Choose date $date"
            add(dateButton(label, date))
        }
        if (month || state.selectedDate != frame.today) {
            add(ScreenControl.Button(TODAY_LABEL) {
                val expected = today()
                val expectedPanel = if (state.panel == CalendarPanel.Month) CalendarPanel.Closed else state.panel
                jumpToToday()
                confirmState { isLanding(it) && it.panel == expectedPanel && it.selectedDate == expected }
            })
        }
        if (state.panel is CalendarPanel.Search) {
            add(ScreenControl.Field(SEARCH_EVENTS_LABEL) { value ->
                updateCalendarSearch(value)
                confirmState(onPanel(CalendarPanel.Search(value)))
            })
            add(ScreenControl.Button(CLOSE_SEARCH_LABEL) {
                closeCalendarPanel()
                confirmState(onPanel(CalendarPanel.Closed))
            })
        }
        if (schedule && CalendarViewMode.DAY.label in frame.visibleNavigation) {
            add(ScreenControl.Button(CalendarViewMode.DAY.label) {
                if (uiState.value !== state) return@Button false
                selectViewMode(CalendarViewMode.DAY)
                confirmState { isLanding(it) && it.panel == CalendarPanel.Closed && it.viewMode == CalendarViewMode.DAY &&
                    it.selectedDate == state.selectedDate }
            })
        }
        if (day) {
            for ((hour, label) in calendarHourLabels.withIndex()) {
                if (label !in frame.visibleNavigation || CalendarDateMath.formatTimelineHour(hour) !in frame.visibleNavigation ||
                    state.reminders.any { it.coversHour(state.selectedDate, hour) } ||
                    hour == 23 && !CalendarDateMath.supports(state.selectedDate.plusDays(1))
                ) continue
                add(ScreenControl.Button(label) {
                    if (uiState.value !== state) return@Button false
                    val visit = openNewEventDraft(date = state.selectedDate, startHour = hour)
                    confirm { rendered ->
                        val current = rendered.state.draft
                        current != null && current.visit == visit && !current.isEditing && current.startDate == state.selectedDate &&
                            current.startHour == hour && current.startMinute == 0 && CalendarDraftField.TITLE in rendered.visibleDraftControls
                    }
                })
            }
        }
        // spec/app/calendar/index.md, "A read the phone cut short, or Google gave only in part, is shown as limited, never as complete"
        // Keep every row in the geometry and position counts, including rows only the owner can open.
        if (state.canOpenVisibleEventRows() && state.syncStatus.readNotice == null) {
            val positions = frame.visibleEventRows.groupingBy { it.position }.eachCount()
            val events = state.events.groupBy { it.id }
            val limit = SCREEN_CONTROL_LIMIT - size
            frame.visibleEventRows.asSequence().filter { it.position in screenRowPositions && positions[it.position] == 1 }
                .mapNotNull { row -> events[row.event.id]?.singleOrNull()?.takeIf { it == row.event && it.ordinaryPhoneEvent() }?.let { row to it } }
                .take(limit).forEach { (row, event) ->
                    add(ScreenControl.Button(row.label) {
                        if (uiState.value !== state || !openEvent(event.id)) return@Button false
                        confirm { rendered ->
                            rendered.drawnEvent == event && rendered.state.selectedEvent == event &&
                                rendered.state.panel == state.panel && rendered.state.draft == null
                        }
                    })
                }
        }
    }
    val layer = when (state.panel) {
        CalendarPanel.Month -> "calendar-month"
        is CalendarPanel.Search -> "calendar-search"
        CalendarPanel.Closed -> if (state.viewMode == CalendarViewMode.AGENDA) "calendar-agenda" else "calendar-day"
    }
    return ScreenSurface("calendar", layer, controls)
}

private fun CalendarDraftField.read(draft: CalendarDraft): String = when (this) {
    CalendarDraftField.TITLE -> draft.title
    CalendarDraftField.LOCATION -> draft.location
    CalendarDraftField.NOTES -> draft.description
}

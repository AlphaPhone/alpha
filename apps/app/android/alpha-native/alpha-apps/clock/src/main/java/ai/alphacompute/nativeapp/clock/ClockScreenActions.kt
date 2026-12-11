package ai.alphacompute.nativeapp.clock

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface

internal const val NEW_ALARM_LABEL = "New alarm"
internal const val CANCEL_ALARM_LABEL = "Cancel"
internal const val ALARM_LABEL_FIELD = "Alarm label"
internal const val DISMISS_ALERT_LABEL = "Dismiss"
internal const val SNOOZE_ALERT_LABEL = "Snooze"
internal const val START_TIMER_LABEL = "Start timer"
internal const val TIMER_LABEL_FIELD = "Timer label"
internal const val START_STOPWATCH_LABEL = "Start"
internal const val PAUSE_STOPWATCH_LABEL = "Pause"
internal const val LAP_STOPWATCH_LABEL = "Lap"
internal const val RESET_STOPWATCH_LABEL = "Reset"
internal const val ADD_CITY_LABEL = "Add city"
internal const val SEARCH_CITY_LABEL = "Search cities"

internal fun ClockStore.clockScreenSurface(state: ClockUiState): ScreenSurface {
    state.ringingAlert?.let {
        val controls = buildList {
            add(
                ScreenControl.Button(DISMISS_ALERT_LABEL) {
                    dismissRingingAlert()
                    uiState.value.ringingAlert == null
                },
            )
            add(
                ScreenControl.Button(SNOOZE_ALERT_LABEL) {
                    snoozeRingingAlert()
                    true
                },
            )
        }
        return ScreenSurface("clock", "clock-ringing", controls)
    }

    state.alarmDraft?.let { draft ->
        return ScreenSurface(
            view = "clock",
            layer = if (draft.isEditing) "clock-edit-alarm" else "clock-new-alarm",
            controls = listOf(
                ScreenControl.Field(ALARM_LABEL_FIELD) { value ->
                    updateAlarmDraftLabel(draft.visit, value)
                },
                ScreenControl.Button(CANCEL_ALARM_LABEL) {
                    closeAlarmDraft(draft.visit)
                },
            ),
        )
    }

    if (state.showAddCitySheet) {
        return ScreenSurface(
            view = "clock",
            layer = "clock-add-city",
            controls = listOf(
                ScreenControl.Field(SEARCH_CITY_LABEL) { value ->
                    updateCitySearch(value)
                    uiState.value.citySearchQuery == value
                },
                ScreenControl.Button(CANCEL_ALARM_LABEL) {
                    closeAddCitySheet()
                    !uiState.value.showAddCitySheet
                },
            ),
        )
    }

    val controls = buildList {
        for (tab in ClockTab.entries) {
            add(
                ScreenControl.Button(tab.label) {
                    selectTab(tab)
                    uiState.value.selectedTab == tab
                },
            )
        }
        when (state.selectedTab) {
            ClockTab.ALARMS -> {
                add(
                    ScreenControl.Button(NEW_ALARM_LABEL) {
                        openNewAlarmDraft()
                        uiState.value.alarmDraft != null
                    },
                )
            }
            ClockTab.TIMER -> {
                add(
                    ScreenControl.Field(TIMER_LABEL_FIELD) { value ->
                        updateTimerCreator(label = value)
                        uiState.value.timerCreatorLabel == value
                    },
                )
                add(
                    ScreenControl.Button(START_TIMER_LABEL) {
                        startTimerFromCreator() != null
                    },
                )
            }
            ClockTab.STOPWATCH -> {
                val toggleLabel = if (state.stopwatch.isRunning) PAUSE_STOPWATCH_LABEL else START_STOPWATCH_LABEL
                add(
                    ScreenControl.Button(toggleLabel) {
                        toggleStopwatch()
                        true
                    },
                )
                if (state.stopwatch.isRunning) {
                    add(
                        ScreenControl.Button(LAP_STOPWATCH_LABEL) {
                            recordStopwatchLap() != null
                        },
                    )
                } else if (state.stopwatch.currentElapsedMs > 0L) {
                    add(
                        ScreenControl.Button(RESET_STOPWATCH_LABEL) {
                            resetStopwatch()
                            uiState.value.stopwatch.currentElapsedMs == 0L
                        },
                    )
                }
            }
            ClockTab.WORLD -> {
                add(
                    ScreenControl.Button(ADD_CITY_LABEL) {
                        openAddCitySheet()
                        uiState.value.showAddCitySheet
                    },
                )
            }
        }
    }

    return ScreenSurface(
        view = "clock",
        layer = "clock-${state.selectedTab.name.lowercase()}",
        controls = controls,
    )
}

package ai.alphacompute.nativeapp.clock

import ai.alphacompute.nativeapp.common.screen.CLEAR_SEARCH_LABEL
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

internal const val NEW_ALARM_LABEL = "New alarm"
internal const val CANCEL_ALARM_LABEL = "Cancel"
internal const val ALARM_LABEL_FIELD = "Alarm label"
internal const val DISMISS_ALERT_LABEL = "Dismiss"
internal const val SNOOZE_ALERT_LABEL = "Snooze"
internal const val NEW_TIMER_LABEL = "New timer"
internal const val BACK_TO_TIMERS_LABEL = "Back to timers"
internal const val START_TIMER_LABEL = "Start timer"
internal const val TIMER_LABEL_FIELD = "Timer label"
internal const val START_STOPWATCH_LABEL = "Start"
internal const val PAUSE_STOPWATCH_LABEL = "Pause"
internal const val LAP_STOPWATCH_LABEL = "Lap"
internal const val RESET_STOPWATCH_LABEL = "Reset"
internal const val ADD_CITY_LABEL = "Add city"
internal const val CLOSE_CITY_PICKER_LABEL = "Close add city"
internal const val SEARCH_CITY_LABEL = "Search cities"

internal enum class TimerDraftUnit(val label: String, val limit: Int, val step: Int = 1) {
    HOURS("Hours", 24),
    MINUTES("Minutes", 60),
    SECONDS("Seconds", 60, 5);

    fun controlLabel(increase: Boolean): String = if (increase) "Increase $label" else "Decrease $label"

    fun adjusted(value: Int, increase: Boolean): Int = (value + if (increase) step else -step).mod(limit)

    fun value(draft: ClockScreenPage.TimerDraft): Int = when (this) {
        HOURS -> draft.hours
        MINUTES -> draft.minutes
        SECONDS -> draft.seconds
    }
}

internal enum class AlarmDraftUnit(val label: String) {
    HOUR("hour"),
    MINUTE("minute");

    fun controlLabel(increase: Boolean): String = if (increase) "Increase $label" else "Decrease $label"

    fun adjust(draft: AlarmDraft, increase: Boolean): Pair<Int, Int> {
        val step = if (increase) 1 else -1
        return when (this) {
            HOUR -> (draft.hour + step).mod(24) to draft.minute
            MINUTE -> draft.hour to (draft.minute + step).mod(60)
        }
    }
}

internal sealed interface ClockScreenPage {
    val layer: String

    data class Overview(val tab: ClockTab) : ClockScreenPage {
        override val layer: String = "clock-${tab.name.lowercase()}"
    }

    data class Alarm(val draft: AlarmDraft) : ClockScreenPage {
        override val layer: String = if (draft.isEditing) "clock-edit-alarm" else "clock-new-alarm"
    }

    data class TimerDraft(val visit: Long, val hours: Int, val minutes: Int, val seconds: Int, val label: String) : ClockScreenPage {
        override val layer: String = "clock-new-timer"
    }

    data class CityPicker(val visit: Long, val query: String, val pinnedIds: List<String>) : ClockScreenPage {
        override val layer: String = "clock-add-city"
    }
}

internal fun ClockUiState.screenPage(): ClockScreenPage? = when {
    ringingAlert != null -> null
    alarmDraft != null -> ClockScreenPage.Alarm(alarmDraft)
    cityPickerVisit != null -> ClockScreenPage.CityPicker(cityPickerVisit, citySearchQuery, worldCities.map { it.id })
    selectedTab == ClockTab.TIMER && timerCreatorVisit != null -> ClockScreenPage.TimerDraft(
        timerCreatorVisit, timerCreatorHours, timerCreatorMinutes, timerCreatorSeconds, timerCreatorLabel,
    )
    else -> ClockScreenPage.Overview(selectedTab)
}

data class ClockScreenFrame internal constructor(
    internal val page: ClockScreenPage,
    internal val mountedLabels: Set<String>,
)

internal class ClockScreenFrames {
    private val drawn = MutableStateFlow<ClockScreenFrame?>(null)

    fun rendered(state: ClockUiState, mountedLabels: Set<String>) {
        drawn.value = state.screenPage()?.let { ClockScreenFrame(it, mountedLabels) }
    }

    fun clear() {
        drawn.value = null
    }

    fun current(state: ClockUiState): ClockScreenFrame? = drawn.value?.takeIf { it.page == state.screenPage() }

    suspend fun confirm(before: ClockScreenFrame, expected: ClockScreenPage, label: String?): Boolean? {
        val settled = drawn.first { next ->
            next == null || (next.page != before.page && next.page != expected) ||
                next.page == expected && (label == null || label in next.mountedLabels)
        }
        return true.takeIf { settled != null && settled.page == expected }
    }
}

// spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review"
internal fun ClockStore.clockScreenSurface(frame: ClockScreenFrame, frames: ClockScreenFrames): ScreenSurface? {
    suspend fun apply(receiptLabel: String? = null, change: () -> Unit): Boolean? {
        if (frames.current(uiState.value) !== frame) return false
        change()
        val expected = uiState.value.screenPage() ?: return null
        return frames.confirm(frame, expected, receiptLabel)
    }

    fun button(label: String, action: suspend () -> Boolean?): ScreenControl.Button? =
        ScreenControl.Button(label, action).takeIf { label in frame.mountedLabels }

    fun field(label: String, action: suspend (String) -> Boolean?): ScreenControl.Field? =
        ScreenControl.Field(label, fill = action).takeIf { label in frame.mountedLabels }

    val controls = when (val page = frame.page) {
        is ClockScreenPage.Alarm -> buildList {
            field(ALARM_LABEL_FIELD) { value -> apply(ALARM_LABEL_FIELD) { updateAlarmDraftLabel(page.draft.visit, value) } }?.let(::add)
            button(CANCEL_ALARM_LABEL) { apply { closeAlarmDraft(page.draft.visit) } }?.let(::add)
            for (increase in listOf(true, false)) {
                for (unit in AlarmDraftUnit.entries) {
                    val label = unit.controlLabel(increase)
                    button(label) {
                        val (hour, minute) = unit.adjust(page.draft, increase)
                        apply(label) { updateAlarmDraftTime(page.draft.visit, hour, minute) }
                    }?.let(::add)
                }
            }
        }
        is ClockScreenPage.TimerDraft -> buildList {
            field(TIMER_LABEL_FIELD) { value -> apply(TIMER_LABEL_FIELD) { updateTimerCreator(label = value) } }?.let(::add)
            button(BACK_TO_TIMERS_LABEL) { apply { closeTimerCreator() } }?.let(::add)
            for (unit in TimerDraftUnit.entries) {
                for (increase in listOf(true, false)) {
                    val label = unit.controlLabel(increase)
                    button(label) {
                        val adjusted = unit.adjusted(unit.value(page), increase)
                        apply(label) {
                            when (unit) {
                                TimerDraftUnit.HOURS -> updateTimerCreator(hours = adjusted)
                                TimerDraftUnit.MINUTES -> updateTimerCreator(minutes = adjusted)
                                TimerDraftUnit.SECONDS -> updateTimerCreator(seconds = adjusted)
                            }
                        }
                    }?.let(::add)
                }
            }
        }
        is ClockScreenPage.CityPicker -> listOfNotNull(
            field(SEARCH_CITY_LABEL) { value -> apply(SEARCH_CITY_LABEL) { updateCitySearch(value) } },
            button(CLEAR_SEARCH_LABEL) { apply(SEARCH_CITY_LABEL) { updateCitySearch("") } }?.takeIf { page.query.isNotEmpty() },
            button(CLOSE_CITY_PICKER_LABEL) { apply { closeAddCitySheet() } },
        )
        is ClockScreenPage.Overview -> buildList {
            for (tab in ClockTab.entries) {
                button(tab.label) { apply(tab.label) { selectTab(tab) } }?.let(::add)
            }
            val entry = when (page.tab) {
                ClockTab.ALARMS -> button(NEW_ALARM_LABEL) { apply { openNewAlarmDraft() } }
                ClockTab.TIMER -> button(NEW_TIMER_LABEL) { apply { openTimerCreator() } }
                ClockTab.WORLD -> button(ADD_CITY_LABEL) { apply { openAddCitySheet() } }
                ClockTab.STOPWATCH -> null
            }
            entry?.let(::add)
        }
    }
    return ScreenSurface("clock", frame.page.layer, controls).takeIf { controls.isNotEmpty() }
}

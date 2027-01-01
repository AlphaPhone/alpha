package ai.alphacompute.nativeapp.clock

import ai.alphacompute.nativeapp.common.screen.CLEAR_SEARCH_LABEL
import ai.alphacompute.nativeapp.common.screen.SCREEN_CONTROL_LIMIT
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

internal const val NEW_ALARM_LABEL = "New alarm"
internal const val CANCEL_ALARM_LABEL = "Cancel"
internal const val ALARM_LABEL_FIELD = "Alarm label"
internal const val EDIT_ALARM_OPTION = "Edit"
internal const val DISMISS_ALERT_LABEL = "Dismiss"
internal const val SNOOZE_ALERT_LABEL = "Snooze"
internal const val NEW_TIMER_LABEL = "New timer"
internal const val BACK_TO_TIMERS_LABEL = "Back to timers"
internal const val START_TIMER_LABEL = "Start timer"
internal const val TIMER_LABEL_FIELD = "Timer label"
internal const val RESUME_STOPWATCH_LABEL = "Resume"
internal const val SNOOZE_DURATION_LABEL = "Snooze duration"
internal const val CLOSE_SNOOZE_LABEL = "Close snooze duration"
internal const val MUTE_SOUND_LABEL = "Mute alarm sound"
internal const val SELECT_SOUND_LABEL = "Select sound"
internal const val VIBRATE_LABEL = "Vibrate"
internal const val START_STOPWATCH_LABEL = "Start"
internal const val PAUSE_STOPWATCH_LABEL = "Pause"
internal const val LAP_STOPWATCH_LABEL = "Lap"
internal const val RESET_STOPWATCH_LABEL = "Reset"
internal const val ADD_CITY_LABEL = "Add city"
internal const val CITY_OPTIONS_LABEL = "City options"
internal const val CLOSE_CITY_PICKER_LABEL = "Close add city"
internal const val SEARCH_CITY_LABEL = "Search cities"
private const val CLOCK_CONTROL_LIMIT = 16

internal val RepeatPresets: List<Pair<String, Int>> = listOf(
    "Weekdays" to AlarmScheduleCalculator.MASK_WEEKDAYS,
    "Weekends" to AlarmScheduleCalculator.MASK_WEEKENDS,
    "Every day" to AlarmScheduleCalculator.MASK_EVERY_DAY,
    "One-time" to 0,
)

internal val StopwatchState.toggleLabel: String
    get() = when {
        isRunning -> PAUSE_STOPWATCH_LABEL
        currentElapsedMs > 0L -> RESUME_STOPWATCH_LABEL
        else -> START_STOPWATCH_LABEL
    }

internal val StopwatchLap.rowLabel: String get() = "Lap $number"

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

    data class Overview(
        val tab: ClockTab,
        val revision: Long,
        val stopwatch: StopwatchState?,
        val cities: List<WorldCityRecord>,
        val alarms: List<AlarmRecord>,
        val timers: List<TimerRecord>,
    ) : ClockScreenPage {
        override val layer: String = "clock-${tab.name.lowercase()}"
    }

    data class Alarm(val draft: AlarmDraft) : ClockScreenPage {
        override val layer: String = if (draft.isEditing) "clock-edit-alarm" else "clock-new-alarm"
    }

    data class AlarmOptions(val row: AlarmRow) : ClockScreenPage {
        override val layer: String = "clock-alarm-options"
        val marker: String get() = "$layer:${row.page.revision}:${row.index}"
        fun visible(mounts: Map<String, Any>) =
            marker in mounts && EDIT_ALARM_OPTION in mounts && row.label in mounts && row.optionsLabel in mounts
    }

    data class Snooze(val visit: Long, val minutes: Int) : ClockScreenPage {
        override val layer: String = "clock-snooze"
    }

    data class TimerDraft(val visit: Long, val hours: Int, val minutes: Int, val seconds: Int, val label: String) : ClockScreenPage {
        override val layer: String = "clock-new-timer"
    }

    data class CityOptions(val visit: Long, val index: Int, val city: WorldCityRecord) : ClockScreenPage {
        override val layer: String = "clock-city-options"
        val marker: String get() = "clock-city-options:$visit:$index"
    }

    data class CityPicker(
        val visit: Long,
        val revision: Long,
        val query: String,
        val pinned: List<WorldCityRecord>,
    ) : ClockScreenPage {
        override val layer: String = "clock-add-city"

        fun results(): List<CityResult> = WorldClockCatalog.search(query).mapIndexed { index, city ->
            CityResult(this, index + 1, city)
        }
    }
}

internal sealed interface ClockRow {
    val page: ClockScreenPage
    val label: String
}

// spec/app/clock/world.md, "Moving a city places it immediately before or after another pinned city without changing the set of cities"
internal data class CityRow(override val page: ClockScreenPage.Overview, val index: Int) : ClockRow {
    val city: WorldCityRecord get() = page.cities[index]
    override val label: String get() = "$CITY_OPTIONS_LABEL in position ${index + 1}"
}

internal data class AlarmRow(override val page: ClockScreenPage.Overview, val index: Int) : ClockRow {
    val alarm: AlarmRecord get() = page.alarms[index]
    private val suffix: String get() = if (page.alarms.size == 1) "" else " in row ${index + 1}"
    override val label: String get() = "Edit alarm$suffix"
    val optionsLabel: String get() = "Alarm options$suffix"
}

internal val TimerStatus.buttonLabel: String
    get() = when (this) {
        TimerStatus.RUNNING -> "Pause"
        TimerStatus.PAUSED -> "Resume"
        TimerStatus.IDLE -> "Start"
        TimerStatus.RINGING -> "Stop"
    }

internal data class TimerPresetRow(override val page: ClockScreenPage.Overview, val minutes: Int) : ClockRow {
    val duration = "${minutes}m"
    override val label = "timer-preset:$duration"
}

internal fun ClockScreenPage.Overview.timerPresets(): List<TimerPresetRow> =
    if (tab == ClockTab.TIMER) listOf(1, 3, 5, 10, 15, 30).map { TimerPresetRow(this, it) } else emptyList()

internal data class TimerRow(override val page: ClockScreenPage.Overview, val index: Int) : ClockRow {
    val timer: TimerRecord get() = page.timers[index]
    val cardKey: String get() = "timer-card:$index"
    override val label: String get() {
        val verb = timer.status.buttonLabel
        return if (page.timers.count { it.status == timer.status } == 1) verb else "$verb timer in row ${index + 1}"
    }
}

internal fun ClockScreenPage.Overview.timerRow(index: Int): TimerRow? =
    when (timers.getOrNull(index)?.status) {
        TimerStatus.RUNNING, TimerStatus.PAUSED -> TimerRow(this, index)
        TimerStatus.IDLE, TimerStatus.RINGING, null -> null
    }

// spec/app/clock/world.md, "Adding a city appends it once while under the limit"
internal data class CityResult(override val page: ClockScreenPage.CityPicker, val position: Int, val city: WorldClockCatalog.CitySpec) : ClockRow {
    override val label: String get() = "Add city in result position $position"
    val pinned: Boolean get() = page.pinned.containsCity(city.city, city.timeZoneId)
    val enabled: Boolean get() = !pinned && page.pinned.size < MAX_WORLD_CITIES
}

internal val WorldCityRecord.cardKey: String get() = "world-card:$id"

internal fun ClockStore.selectCity(result: CityResult): WorldCityRecord? {
    if (uiState.value.screenPage() != result.page || !result.enabled) return null
    val city = WorldClockCatalog.search(result.page.query).getOrNull(result.position - 1) ?: return null
    if (city != result.city) return null
    return addWorldCity(city.city, city.region, city.timeZoneId)
}

internal val ClockUiState.alarmOptions: ClockScreenPage.AlarmOptions?
    get() = optionsIndex?.takeIf { canBrowseClock(ClockTab.ALARMS) && it in alarms.indices }?.let {
        ClockScreenPage.AlarmOptions(AlarmRow(overview, it))
    }

internal val ClockUiState.cityOptions: ClockScreenPage.CityOptions?
    get() = optionsIndex?.takeIf { canBrowseClock(ClockTab.WORLD) && it in worldCities.indices }?.let {
        ClockScreenPage.CityOptions(screenRevision, it, worldCities[it])
    }

internal val ClockUiState.cityPicker: ClockScreenPage.CityPicker?
    get() = cityPickerVisit?.takeIf { selectedTab == ClockTab.WORLD }?.let {
        ClockScreenPage.CityPicker(it, screenRevision, citySearchQuery, worldCities)
    }

internal val ClockUiState.overview: ClockScreenPage.Overview
    get() = ClockScreenPage.Overview(
        selectedTab,
        screenRevision,
        stopwatch.takeIf { selectedTab == ClockTab.STOPWATCH }?.let { if (it.isRunning) it.copy(currentElapsedMs = 0) else it },
        if (selectedTab == ClockTab.WORLD) worldCities else emptyList(),
        if (selectedTab == ClockTab.ALARMS) alarms else emptyList(),
        if (selectedTab == ClockTab.TIMER) timers.map { it.stable } else emptyList(),
    )

internal fun ClockUiState.screenPage(): ClockScreenPage? = when {
    ringingAlert != null -> null
    alarmDraft != null -> when {
        alarmDraft.isEditing && alarms.none { it == alarmDraft.original && canReviewAlarm(it) } -> null
        alarmDraft.snoozeVisit != null -> ClockScreenPage.Snooze(alarmDraft.snoozeVisit, alarmDraft.snoozeMinutes)
        else -> ClockScreenPage.Alarm(alarmDraft)
    }
    cityPickerVisit != null -> cityPicker
    optionsIndex != null -> alarmOptions ?: cityOptions
    selectedTab == ClockTab.TIMER && timerCreatorVisit != null -> ClockScreenPage.TimerDraft(
        timerCreatorVisit, timerCreatorHours, timerCreatorMinutes, timerCreatorSeconds, timerCreatorLabel,
    )
    else -> overview
}

@ConsistentCopyVisibility
data class ClockScreenFrame internal constructor(
    internal val page: ClockScreenPage,
    internal val revision: Long,
    internal val mounts: Map<String, Any>,
    internal val foreground: Any,
)

internal class ClockScreenFrames(
    private val now: () -> Long = System::currentTimeMillis,
    private val visible: (ClockScreenPage) -> Map<String, Any>,
) {
    private val drawn = MutableStateFlow<ClockScreenFrame?>(null)
    private var foreground = Any()

    fun rendered(state: ClockUiState) {
        drawn.value = state.screenPage()?.let { ClockScreenFrame(it, state.screenRevision, visible(it), foreground) }
    }

    fun clear() {
        foreground = Any()
        drawn.value = null
    }

    fun current(state: ClockUiState): ClockScreenFrame? {
        val frame = drawn.value ?: return null
        if (frame.revision != state.screenRevision || frame.page != state.screenPage()) return null
        if (frame.page is ClockScreenPage.Overview && frame.page.tab == ClockTab.TIMER) {
            val at = now()
            if (state.timers.any { it.status == TimerStatus.RUNNING && (it.remainingMs <= 0L || it.endEpochMs <= at) }) return null
        }
        return frame.takeIf { it.mounts == visible(it.page) }
    }

    suspend fun confirm(
        before: ClockScreenFrame,
        expected: ClockUiState,
        label: String,
        card: String? = null,
        latest: () -> ClockUiState,
    ): Boolean? {
        if (expected.screenRevision != before.revision + 1) return null
        val expectedPage = expected.screenPage() ?: return null
        fun ClockScreenFrame.matches() = revision == expected.screenRevision && page == expectedPage &&
            label in mounts && (card == null || card in mounts) &&
            (page !is ClockScreenPage.AlarmOptions || page.visible(mounts))
        val settled = drawn.first { next ->
            next == null || next.foreground !== before.foreground ||
                (next.revision != before.revision && next.revision != expected.screenRevision) ||
                (next.page != before.page && next.page != expectedPage) ||
                next.matches()
        }
        return true.takeIf {
            settled != null && settled.foreground === before.foreground && settled.matches() && current(latest()) === settled
        }
    }
}

// spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front"
internal fun ClockStore.clockScreenSurface(frame: ClockScreenFrame, frames: ClockScreenFrames): ScreenSurface? {
    suspend fun changeAndConfirm(receiptLabel: String, change: () -> Unit): Boolean? {
        if (frames.current(uiState.value) !== frame) return false
        change()
        return frames.confirm(frame, uiState.value, receiptLabel) { uiState.value }
    }

    fun button(label: String, action: suspend () -> Boolean?): ScreenControl.Button? =
        ScreenControl.Button(label, action).takeIf { label in frame.mounts }

    fun field(label: String, action: suspend (String) -> Boolean?): ScreenControl.Field? =
        ScreenControl.Field(label, fill = action).takeIf { label in frame.mounts }

    suspend fun edit(row: AlarmRow): Boolean? {
        if (frames.current(uiState.value) !== frame) return false
        val visit = openEditAlarmDraft(row.alarm.id, frame.page) ?: return false
        val after = uiState.value
        if (after.alarmDraft?.visit != visit || after.alarmDraft.original != row.alarm) return null
        return frames.confirm(frame, after, CANCEL_ALARM_LABEL) { uiState.value }
    }

    val controls: List<ScreenControl> = when (val page = frame.page) {
        is ClockScreenPage.AlarmOptions -> {
            if (!page.visible(frame.mounts) || !uiState.value.canReviewAlarm(page.row.alarm)) return null
            listOf(ScreenControl.Button(EDIT_ALARM_OPTION) { edit(page.row) })
        }
        is ClockScreenPage.Snooze -> buildList {
            if (CLOSE_SNOOZE_LABEL !in frame.mounts) return null
            fun choose(label: String, minutes: Int?) = ScreenControl.Button(label) {
                changeAndConfirm(SNOOZE_DURATION_LABEL) { finishSnooze(page.visit, minutes) }
            }
            add(choose(CLOSE_SNOOZE_LABEL, null))
            for (minutes in SnoozeChoices) {
                val label = "${minutes}m"
                if (label !in frame.mounts) continue
                add(if (minutes == page.minutes) ScreenControl.SelectedOption(label) else choose(label, minutes))
            }
        }
        is ClockScreenPage.Alarm -> buildList {
            val draft = page.draft
            field(ALARM_LABEL_FIELD) { value ->
                changeAndConfirm(ALARM_LABEL_FIELD) { updateAlarmDraftLabel(draft.visit, value) }
            }?.let(::add)
            button(CANCEL_ALARM_LABEL) {
                changeAndConfirm(uiState.value.selectedTab.label) { closeAlarmDraft(draft.visit) }
            }?.let(::add)
            for ((label, days) in RepeatPresets) {
                button(label) { changeAndConfirm(label) { setAlarmDraftDaysMask(draft.visit, days) } }?.let(::add)
            }
            for (day in AlarmScheduleCalculator.repeatDays) {
                if (day.label !in frame.mounts) continue
                add(ScreenControl.Toggle(day.label, (draft.daysMask and day.bit) != 0) {
                    if (frames.current(uiState.value) !== frame || !toggleAlarmDraftDay(draft.visit, day.bit)) return@Toggle false
                    val after = uiState.value
                    if (after.alarmDraft != draft.copy(daysMask = draft.daysMask xor day.bit)) return@Toggle null
                    frames.confirm(frame, after, day.label) { uiState.value }
                })
            }
            if (VIBRATE_LABEL in frame.mounts) {
                add(ScreenControl.Toggle(VIBRATE_LABEL, draft.vibrate) {
                    changeAndConfirm(VIBRATE_LABEL) { updateAlarmDraftVibrate(draft.visit, !draft.vibrate) }
                })
            }
            if (!draft.silent) button(MUTE_SOUND_LABEL) {
                changeAndConfirm(SELECT_SOUND_LABEL) { silenceAlarmDraft(draft.visit) }
            }?.let(::add)
            button(SNOOZE_DURATION_LABEL) {
                changeAndConfirm(CLOSE_SNOOZE_LABEL) { openSnooze(draft.visit) }
            }?.let(::add)
            val period = AlarmScheduleCalculator.formatAlarmTimeParts(draft.hour, draft.minute).second
            button(period) {
                changeAndConfirm(if (period == "AM") "PM" else "AM") {
                    updateAlarmDraftTime(draft.visit, (draft.hour + 12) % 24, draft.minute)
                }
            }?.let(::add)
            for (increase in listOf(true, false)) {
                for (unit in AlarmDraftUnit.entries) {
                    val label = unit.controlLabel(increase)
                    button(label) {
                        val (hour, minute) = unit.adjust(draft, increase)
                        changeAndConfirm(label) { updateAlarmDraftTime(draft.visit, hour, minute) }
                    }?.let(::add)
                }
            }
        }
        is ClockScreenPage.TimerDraft -> buildList {
            field(TIMER_LABEL_FIELD) { value -> changeAndConfirm(TIMER_LABEL_FIELD) { updateTimerCreator(label = value) } }?.let(::add)
            button(BACK_TO_TIMERS_LABEL) { changeAndConfirm(ClockTab.TIMER.label) { closeTimerCreator() } }?.let(::add)
            for (unit in TimerDraftUnit.entries) {
                for (increase in listOf(true, false)) {
                    val label = unit.controlLabel(increase)
                    button(label) {
                        val adjusted = unit.adjusted(unit.value(page), increase)
                        changeAndConfirm(label) {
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
        is ClockScreenPage.CityOptions -> {
            if (page.marker !in frame.mounts || page.city.cardKey !in frame.mounts) return null
            listOf(ScreenControl.Heading(CITY_OPTIONS_LABEL))
        }
        is ClockScreenPage.CityPicker -> buildList {
            field(SEARCH_CITY_LABEL) { value -> changeAndConfirm(SEARCH_CITY_LABEL) { updateCitySearch(value) } }?.let(::add)
            button(CLEAR_SEARCH_LABEL) { changeAndConfirm(SEARCH_CITY_LABEL) { updateCitySearch("") } }?.takeIf { page.query.isNotEmpty() }?.let(::add)
            button(CLOSE_CITY_PICKER_LABEL) { changeAndConfirm(ClockTab.WORLD.label) { closeAddCitySheet() } }?.let(::add)
            if (SEARCH_CITY_LABEL !in frame.mounts) return@buildList
            val world = frame.mounts[ClockTab.WORLD.label] ?: return@buildList
            for (result in page.results()) {
                if (size >= CLOCK_CONTROL_LIMIT) break
                if (!result.enabled) continue
                button(result.label) {
                    if (frames.current(uiState.value) !== frame) return@button false
                    val added = selectCity(result) ?: return@button false
                    val after = uiState.value
                    if (after.selectedTab != ClockTab.WORLD || after.showAddCitySheet || after.citySearchQuery.isNotEmpty() ||
                        after.worldCities != page.pinned + added
                    ) return@button null
                    frames.confirm(frame, after, added.cardKey) { uiState.value }?.takeIf {
                        frames.current(uiState.value)?.mounts?.get(ClockTab.WORLD.label) === world
                    }
                }?.let(::add)
            }
        }
        is ClockScreenPage.Overview -> buildList {
            for (tab in ClockTab.entries) {
                button(tab.label) { changeAndConfirm(tab.label) { selectTab(tab) } }?.let(::add)
            }
            val entry = when (page.tab) {
                ClockTab.ALARMS -> button(NEW_ALARM_LABEL) { changeAndConfirm(CANCEL_ALARM_LABEL) { openNewAlarmDraft() } }
                ClockTab.TIMER -> button(NEW_TIMER_LABEL) { changeAndConfirm(BACK_TO_TIMERS_LABEL) { openTimerCreator() } }
                ClockTab.WORLD -> button(ADD_CITY_LABEL) { changeAndConfirm(CLOSE_CITY_PICKER_LABEL) { openAddCitySheet() } }
                ClockTab.STOPWATCH -> page.stopwatch?.let { stopwatch ->
                    if (stopwatch.canLap) {
                        button(LAP_STOPWATCH_LABEL) {
                            if (frames.current(uiState.value) !== frame) return@button false
                            val lap = recordStopwatchLap() ?: return@button false
                            frames.confirm(frame, uiState.value, lap.rowLabel) { uiState.value }
                        }?.let(::add)
                    }
                    button(stopwatch.toggleLabel) {
                        if (frames.current(uiState.value) !== frame) return@button false
                        toggleStopwatch()
                        val expected = uiState.value
                        if (expected.stopwatch.isRunning == stopwatch.isRunning) return@button false
                        frames.confirm(frame, expected, expected.stopwatch.toggleLabel) { uiState.value }
                    }
                }
            }
            entry?.let(::add)
            for (index in page.cities.indices) {
                if (size >= CLOCK_CONTROL_LIMIT || index >= MAX_WORLD_CITIES) break
                val row = CityRow(page, index)
                if (row.city.cardKey !in frame.mounts) continue
                button(row.label) {
                    if (frames.current(uiState.value) !== frame || !openCityOptions(row)) return@button false
                    val after = uiState.value
                    val menu = after.cityOptions ?: return@button null
                    frames.confirm(frame, after, menu.marker, row.city.cardKey) { uiState.value }
                }?.let(::add)
            }
            for (preset in page.timerPresets()) {
                if (preset.label in frame.mounts) add(ScreenControl.ReadOnlyOption(preset.duration, disabled = page.timers.size >= MAX_TIMERS))
            }
            for (index in page.timers.indices) {
                if (index >= MAX_TIMERS) break
                val row = page.timerRow(index) ?: continue
                if (row.cardKey !in frame.mounts) continue
                button(row.label) {
                    if (frames.current(uiState.value) !== frame || !changeTimer(row)) return@button false
                    val after = uiState.value
                    val updated = after.overview.timerRow(index) ?: return@button null
                    if (updated.timer.id != row.timer.id || updated.timer.status == row.timer.status) return@button null
                    frames.confirm(frame, after, updated.label, updated.cardKey) { uiState.value }
                }?.let(::add)
            }
            for (index in page.alarms.indices) {
                if (size >= SCREEN_CONTROL_LIMIT || index >= MAX_ALARMS) break
                val row = AlarmRow(page, index)
                if (!uiState.value.canReviewAlarm(row.alarm)) continue
                button(row.label) { edit(row) }?.let(::add)
            }
            for (index in page.alarms.indices) {
                if (size >= SCREEN_CONTROL_LIMIT || index >= MAX_ALARMS) break
                val row = AlarmRow(page, index)
                if (row.label !in frame.mounts || !uiState.value.canReviewAlarm(row.alarm)) continue
                button(row.optionsLabel) {
                    if (frames.current(uiState.value) !== frame || !openAlarmOptions(row)) return@button false
                    val after = uiState.value
                    val menu = after.alarmOptions ?: return@button null
                    frames.confirm(frame, after, menu.marker) { uiState.value }
                }?.let(::add)
            }
        }
    }
    return ScreenSurface("clock", frame.page.layer, controls).takeIf { controls.isNotEmpty() }
}

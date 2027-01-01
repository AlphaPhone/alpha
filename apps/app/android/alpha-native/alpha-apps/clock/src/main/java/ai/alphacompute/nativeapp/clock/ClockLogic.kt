package ai.alphacompute.nativeapp.clock

import ai.alphacompute.nativeapp.common.ipc.AgentOpenTarget
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface ClockSyncEvent {
    data class UpsertAlarm(val alarmId: String) : ClockSyncEvent
    data class DeleteAlarm(val alarmId: String) : ClockSyncEvent
    data class SnoozeAlarm(val alarmId: String, val minutes: Int) : ClockSyncEvent
    data class DismissAlarm(val alarmId: String) : ClockSyncEvent
    data class CreateTimer(val timerId: String) : ClockSyncEvent
    data class UpdateTimer(val timerId: String, val action: String, val addMs: Long? = null) : ClockSyncEvent
    data class DeleteTimer(val timerId: String) : ClockSyncEvent
    data class AddWorldCity(val cityId: String) : ClockSyncEvent
    data class RemoveWorldCity(val cityId: String) : ClockSyncEvent
    data object SyncStopwatch : ClockSyncEvent
}

enum class ClockTab(val label: String) {
    ALARMS("Alarms"),
    TIMER("Timers"),
    STOPWATCH("Stopwatch"),
    WORLD("World"),
}

enum class TimerStatus {
    IDLE,
    RUNNING,
    PAUSED,
    RINGING,
}

data class AlarmRecord(
    val id: String,
    val hour: Int,
    val minute: Int,
    val daysMask: Int = 0,
    val label: String = "",
    val ringtoneUri: String? = null,
    val ringtoneTitle: String = "Default alarm",
    val vibrate: Boolean = true,
    val enabled: Boolean = true,
    val snoozeMinutes: Int = 10,
    val nextTriggerEpochMs: Long = 0L,
    val isRinging: Boolean = false,
    val createdAtMs: Long = 0L,
    val missed: Boolean = false,
) {
    internal fun timedOutAt(now: Long): Boolean =
        enabled && nextTriggerEpochMs > 0L && now - nextTriggerEpochMs >= ClockStore.MAX_RINGING_AGE_MS

    internal fun finishOccurrence(now: Long, zone: ZoneId, missed: Boolean): AlarmRecord {
        val next = if (daysMask == 0) 0L else {
            AlarmScheduleCalculator.computeNextTriggerEpochMs(hour, minute, daysMask, now, zone)
        }
        return copy(isRinging = false, enabled = daysMask != 0, nextTriggerEpochMs = next, missed = missed)
    }
}

internal val SnoozeChoices = listOf(5, 10, 15, 20, 30)

internal data class AlarmDeletion(val original: AlarmRecord, val visit: Long? = null)

data class AlarmDraft(
    val visit: Long,
    val editingAlarmId: String? = null,
    val hour: Int = 7,
    val minute: Int = 0,
    val daysMask: Int = 0,
    val label: String = "",
    val ringtoneUri: String? = null,
    val ringtoneTitle: String = "Default alarm",
    val vibrate: Boolean = true,
    val snoozeMinutes: Int = 10,
    internal val original: AlarmRecord? = null,
    internal val snoozeVisit: Long? = null,
) {
    val isEditing: Boolean
        get() = editingAlarmId != null

    val silent: Boolean
        get() = ringtoneUri == "silent" || ringtoneTitle.equals("Silent", ignoreCase = true)
}

data class TimerRecord(
    val id: String,
    val label: String = "",
    val durationMs: Long,
    val remainingMs: Long,
    val endEpochMs: Long = 0L,
    val status: TimerStatus = TimerStatus.IDLE,
    val createdAtMs: Long = 0L,
) {
    val progress: Float
        get() = if (durationMs <= 0L) 0f else (remainingMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)

    internal val stable: TimerRecord
        get() = if (status == TimerStatus.RUNNING) copy(remainingMs = 0L) else this

    internal fun at(now: Long): TimerRecord {
        if (status == TimerStatus.RINGING && endEpochMs <= 0L) {
            val computedEnd = createdAtMs + durationMs
            val occurrence = if (createdAtMs > 0L && computedEnd in 1L..now) computedEnd else now
            return copy(remainingMs = 0L, endEpochMs = occurrence)
        }
        if (status != TimerStatus.RUNNING || endEpochMs <= 0L) return this
        if (now >= endEpochMs) return copy(remainingMs = 0L, status = TimerStatus.RINGING)
        return copy(remainingMs = minOf(endEpochMs - now, remainingMs))
    }
}

data class StopwatchLap(
    val number: Int,
    val lapDurationMs: Long,
    val totalElapsedMs: Long,
)

data class StopwatchState(
    val isRunning: Boolean = false,
    val accumulatedMs: Long = 0L,
    val startedMonotonicMs: Long = 0L,
    val currentElapsedMs: Long = 0L,
    val laps: List<StopwatchLap> = emptyList(),
) {
    internal val canLap: Boolean
        get() = isRunning && laps.size < ClockJsonCodec.MAX_STOPWATCH_LAPS

    val fastestLapNumber: Int?
        get() = if (laps.size >= 2) laps.minByOrNull { it.lapDurationMs }?.number else null

    val slowestLapNumber: Int?
        get() = if (laps.size >= 2) laps.maxByOrNull { it.lapDurationMs }?.number else null
}

data class WorldCityRecord(
    val id: String,
    val city: String,
    val region: String,
    val timeZoneId: String,
    val sortOrder: Int = 0,
)

internal const val MAX_ALARMS = 64
internal const val MAX_TIMERS = 16
internal const val MAX_TIMER_DURATION_MS = 86_400_000L
internal const val MAX_CLOCK_WIRE_MS = 9_007_199_254_740_991L
internal const val MAX_WORLD_CITIES = 24

internal fun Collection<WorldCityRecord>.containsCity(city: String, timeZoneId: String): Boolean =
    any { it.city.equals(city, ignoreCase = true) && it.timeZoneId == timeZoneId }

data class RingingAlert(
    val kind: Kind,
    val id: String,
    val title: String,
    val subtitle: String,
    val ringtoneUri: String?,
    val vibrate: Boolean,
    val occurrenceMs: Long = 0L,
) {
    enum class Kind {
        ALARM,
        TIMER,
    }

    data class Occurrence(val id: String, val atMs: Long) {
        fun matchesAlarm(alarm: AlarmRecord): Boolean =
            alarm.isRinging && alarm.id == id && alarm.nextTriggerEpochMs == atMs

        fun matchesTimer(timer: TimerRecord): Boolean =
            timer.status == TimerStatus.RINGING && timer.id == id && timer.endEpochMs == atMs
    }
}

data class ClockUiState(
    val selectedTab: ClockTab = ClockTab.ALARMS,
    val alarms: List<AlarmRecord> = emptyList(),
    val timers: List<TimerRecord> = emptyList(),
    val stopwatch: StopwatchState = StopwatchState(),
    val worldCities: List<WorldCityRecord> = emptyList(),
    val alarmDraft: AlarmDraft? = null,
    val timerCreatorHours: Int = 0,
    val timerCreatorMinutes: Int = 5,
    val timerCreatorSeconds: Int = 0,
    val timerCreatorLabel: String = "",
    val timerCreatorVisit: Long? = null,
    val cityPickerVisit: Long? = null,
    val citySearchQuery: String = "",
    val canScheduleExactAlarms: Boolean = true,
    val nowEpochMs: Long = System.currentTimeMillis(),
    val statusBanner: String? = null,
    val agentLive: Boolean = false,
    val isSyncing: Boolean = false,
    internal val screenRevision: Long = 0,
    internal val optionsIndex: Int? = null,
    internal val snoozedAlarmIds: Set<String>? = emptySet(),
    internal val selectedAlarm: RingingAlert.Occurrence? = null,
    internal val selectedTimer: RingingAlert.Occurrence? = null,
) {
    val showAddCitySheet: Boolean get() = cityPickerVisit != null
    internal val hasOpenEditor: Boolean get() = alarmDraft != null || timerCreatorVisit != null || showAddCitySheet

    internal fun canBrowseClock(tab: ClockTab) = selectedTab == tab && ringingAlert == null &&
        alarmDraft == null && timerCreatorVisit == null && !showAddCitySheet

    // spec/app/clock/alarms.md, "Ask Alpha can review a saved alarm only while it is idle and its settings are loaded"
    internal fun canReviewAlarm(alarm: AlarmRecord) =
        !alarm.isRinging && (!alarm.enabled || snoozedAlarmIds?.contains(alarm.id) == false)

    internal fun isSelectedRing(id: String, kind: String?, occurrenceMs: Long): Boolean {
        val target = RingingAlert.Occurrence(id, occurrenceMs)
        return when (kind) {
            RingingAlert.Kind.ALARM.name -> target == selectedAlarm && alarms.any(target::matchesAlarm)
            RingingAlert.Kind.TIMER.name -> target == selectedTimer && timers.any(target::matchesTimer)
            else -> false
        }
    }

    internal val activeAlarm: AlarmRecord?
        get() = selectedAlarm?.let { target -> alarms.firstOrNull(target::matchesAlarm) }
            ?: alarms.firstOrNull { it.isRinging }

    val ringingAlert: RingingAlert?
        get() {
            val ringingAlarm = activeAlarm
            if (ringingAlarm != null) {
                return RingingAlert(
                    kind = RingingAlert.Kind.ALARM,
                    id = ringingAlarm.id,
                    occurrenceMs = ringingAlarm.nextTriggerEpochMs,
                    title = ringingAlarm.label.ifBlank { "Alarm" },
                    subtitle = AlarmScheduleCalculator.formatAlarmTime(ringingAlarm.hour, ringingAlarm.minute),
                    ringtoneUri = ringingAlarm.ringtoneUri,
                    vibrate = ringingAlarm.vibrate,
                )
            }
            val ringingTimer = selectedTimer?.let { target -> timers.firstOrNull(target::matchesTimer) }
                ?: timers.firstOrNull { it.status == TimerStatus.RINGING }
            if (ringingTimer != null) {
                return RingingAlert(
                    kind = RingingAlert.Kind.TIMER,
                    id = ringingTimer.id,
                    occurrenceMs = ringingTimer.endEpochMs,
                    title = ringingTimer.label.ifBlank { "Timer finished" },
                    subtitle = AlarmScheduleCalculator.formatTimerDuration(ringingTimer.durationMs),
                    ringtoneUri = null,
                    vibrate = true,
                )
            }
            return null
        }

    val nextScheduledAlarm: AlarmRecord?
        get() = alarms
            .filter { it.enabled && it.nextTriggerEpochMs > 0L }
            .minByOrNull { it.nextTriggerEpochMs }
}

object AlarmScheduleCalculator {
    const val MASK_SUN = 1 shl 0
    const val MASK_MON = 1 shl 1
    const val MASK_TUE = 1 shl 2
    const val MASK_WED = 1 shl 3
    const val MASK_THU = 1 shl 4
    const val MASK_FRI = 1 shl 5
    const val MASK_SAT = 1 shl 6
    const val MASK_WEEKDAYS = MASK_MON or MASK_TUE or MASK_WED or MASK_THU or MASK_FRI
    const val MASK_WEEKENDS = MASK_SUN or MASK_SAT
    const val MASK_EVERY_DAY = 0x7F

    internal data class RepeatDay(val bit: Int, val name: String) {
        val label = "Repeat on $name"
    }

    internal val repeatDays = listOf(
        RepeatDay(MASK_SUN, "Sunday"),
        RepeatDay(MASK_MON, "Monday"),
        RepeatDay(MASK_TUE, "Tuesday"),
        RepeatDay(MASK_WED, "Wednesday"),
        RepeatDay(MASK_THU, "Thursday"),
        RepeatDay(MASK_FRI, "Friday"),
        RepeatDay(MASK_SAT, "Saturday"),
    )

    private val time12Formatter = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private val time12DigitsFormatter = DateTimeFormatter.ofPattern("h:mm", Locale.US)
    private val time12SecondsDigitsFormatter = DateTimeFormatter.ofPattern("h:mm:ss", Locale.US)
    private val periodFormatter = DateTimeFormatter.ofPattern("a", Locale.US)
    private val worldTimeFormatter = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private val fullDateFormatter = DateTimeFormatter.ofPattern("EEEE, MMM d", Locale.US)
    private val heroDateFormatter = DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.US)
    private val zoneAbbrFormatter = DateTimeFormatter.ofPattern("zzz", Locale.US)

    fun dayBitForCalendarDay(calendarDayOfWeek: Int): Int {
        return when (calendarDayOfWeek) {
            1 -> MASK_SUN
            2 -> MASK_MON
            3 -> MASK_TUE
            4 -> MASK_WED
            5 -> MASK_THU
            6 -> MASK_FRI
            7 -> MASK_SAT
            else -> 0
        }
    }

    fun daysMaskFromCalendarDays(days: Collection<Int>?): Int {
        if (days.isNullOrEmpty()) return 0
        var mask = 0
        for (day in days) {
            mask = mask or dayBitForCalendarDay(day)
        }
        return mask and MASK_EVERY_DAY
    }

    fun computeNextTriggerEpochMs(
        hour: Int,
        minute: Int,
        daysMask: Int,
        afterEpochMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Long {
        val safeHour = hour.coerceIn(0, 23)
        val safeMinute = minute.coerceIn(0, 59)
        val normalizedMask = daysMask and MASK_EVERY_DAY
        val baseDate = Instant.ofEpochMilli(afterEpochMs).atZone(zone).toLocalDate()

        for (offset in 0L..7L) {
            val day = baseDate.plusDays(offset)
            val weekdayIdx = dayOfWeekToSunZero(day.dayOfWeek)
            if (normalizedMask != 0 && (normalizedMask and (1 shl weekdayIdx)) == 0) continue
            val first = day.atTime(safeHour, safeMinute).atZone(zone)
            val firstMs = first.toInstant().toEpochMilli()
            if (firstMs > afterEpochMs) return firstMs
            val secondMs = first.withLaterOffsetAtOverlap().toInstant().toEpochMilli()
            if (secondMs > afterEpochMs) return secondMs
        }
        return afterEpochMs + 86_400_000L
    }

    // spec/app/clock/alarms.md, "An alarm waiting to ring moves to its wall time in the phone's new time zone"
    internal fun matchesWall(hour: Int, minute: Int, daysMask: Int, atMs: Long, zone: ZoneId): Boolean {
        if (hour !in 0..23 || minute !in 0..59) return false
        val at = Instant.ofEpochMilli(atMs).atZone(zone)
        val bit = 1 shl dayOfWeekToSunZero(at.dayOfWeek)
        if (daysMask != 0 && (daysMask and bit) == 0) return false
        return (at.hour == hour && at.minute == minute) ||
            at.toLocalDate().atTime(hour, minute).atZone(zone).toInstant().toEpochMilli() == atMs
    }

    fun formatAlarmTime(hour: Int, minute: Int): String {
        val time = LocalTime.of(hour.coerceIn(0, 23), minute.coerceIn(0, 59))
        return time.format(time12Formatter)
    }

    fun formatAlarmTimeParts(hour: Int, minute: Int): Pair<String, String> {
        val time = LocalTime.of(hour.coerceIn(0, 23), minute.coerceIn(0, 59))
        return time.format(time12DigitsFormatter) to time.format(periodFormatter)
    }

    fun formatLocalHeroTimeParts(epochMs: Long, zone: ZoneId): Pair<String, String> {
        val localTime = Instant.ofEpochMilli(epochMs).atZone(zone).toLocalTime()
        return localTime.format(time12SecondsDigitsFormatter) to localTime.format(periodFormatter)
    }

    fun formatLocalHeroDateAndZone(epochMs: Long, zone: ZoneId): String {
        val zoned = Instant.ofEpochMilli(epochMs).atZone(zone)
        return "${zoned.format(heroDateFormatter)} \u00B7 ${zoned.format(zoneAbbrFormatter)}"
    }

    fun formatWorldTimeParts(epochMs: Long, zoneId: String): Pair<String, String> {
        val zone = runCatching { ZoneId.of(zoneId) }.getOrElse { ZoneId.systemDefault() }
        val localTime = Instant.ofEpochMilli(epochMs).atZone(zone).toLocalTime()
        return localTime.format(time12DigitsFormatter) to localTime.format(periodFormatter)
    }

    fun isDaytimeInZone(epochMs: Long, zoneId: String): Boolean {
        val zone = runCatching { ZoneId.of(zoneId) }.getOrElse { ZoneId.systemDefault() }
        val hour = Instant.ofEpochMilli(epochMs).atZone(zone).hour
        return hour in 6..17
    }

    fun formatWorldZoneAbbr(epochMs: Long, zoneId: String): String {
        val zone = runCatching { ZoneId.of(zoneId) }.getOrElse { ZoneId.systemDefault() }
        return Instant.ofEpochMilli(epochMs).atZone(zone).format(zoneAbbrFormatter)
    }

    fun formatRepeatSummary(daysMask: Int): String {
        val clean = daysMask and MASK_EVERY_DAY
        return when (clean) {
            0 -> "Once"
            MASK_EVERY_DAY -> "Every day"
            MASK_WEEKDAYS -> "Weekdays"
            MASK_WEEKENDS -> "Weekends"
            else -> repeatDays.filter { (clean and it.bit) != 0 }.joinToString(", ") { it.name.take(3) }
        }
    }

    fun formatCountdownUntil(targetEpochMs: Long, nowEpochMs: Long): String {
        val deltaMs = (targetEpochMs - nowEpochMs).coerceAtLeast(0L)
        val totalMinutes = (deltaMs + 59_999L) / 60_000L
        val days = totalMinutes / (24L * 60L)
        val hours = (totalMinutes % (24L * 60L)) / 60L
        val minutes = totalMinutes % 60L
        return when {
            days > 0L && hours > 0L -> "in ${days}d ${hours}h"
            days > 0L -> "in ${days}d"
            hours > 0L && minutes > 0L -> "in ${hours}h ${minutes}m"
            hours > 0L -> "in ${hours}h"
            minutes > 1L -> "in ${minutes}m"
            else -> "in less than 1 min"
        }
    }

    fun formatTimerDuration(durationMs: Long): String {
        val clamped = durationMs.coerceAtLeast(0L)
        val totalSeconds = clamped / 1000L + if (clamped % 1000L == 0L) 0L else 1L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    fun formatStopwatch(elapsedMs: Long): String {
        val clamped = elapsedMs.coerceAtLeast(0L)
        val totalCentis = clamped / 10L
        val centis = totalCentis % 100L
        val totalSeconds = totalCentis / 100L
        val seconds = totalSeconds % 60L
        val minutes = (totalSeconds / 60L) % 60L
        val hours = totalSeconds / 3600L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d.%02d", hours, minutes, seconds, centis)
        } else {
            String.format(Locale.US, "%02d:%02d.%02d", minutes, seconds, centis)
        }
    }

    fun formatWorldTime(epochMs: Long, zoneId: String): String {
        val zone = runCatching { ZoneId.of(zoneId) }.getOrElse { ZoneId.systemDefault() }
        return Instant.ofEpochMilli(epochMs).atZone(zone).toLocalTime().format(worldTimeFormatter)
    }

    fun formatLocalDate(epochMs: Long, zone: ZoneId): String {
        return Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate().format(fullDateFormatter)
    }

    fun formatWorldOffsetRelative(epochMs: Long, targetZoneId: String, localZone: ZoneId): String {
        val targetZone = runCatching { ZoneId.of(targetZoneId) }.getOrElse { localZone }
        val instant = Instant.ofEpochMilli(epochMs)
        val localZoned = instant.atZone(localZone)
        val targetZoned = instant.atZone(targetZone)
        val diffSeconds = targetZoned.offset.totalSeconds - localZoned.offset.totalSeconds
        val dayDelta = Duration.between(
            localZoned.toLocalDate().atStartOfDay(),
            targetZoned.toLocalDate().atStartOfDay(),
        ).toDays()
        val dayLabel = when (dayDelta) {
            -1L -> "Yesterday"
            1L -> "Tomorrow"
            else -> "Today"
        }
        val offsetPart = when {
            diffSeconds == 0 -> "Same time"
            diffSeconds % 3600 == 0 -> {
                val hrs = diffSeconds / 3600
                if (hrs > 0) "+${hrs}h" else "${hrs}h"
            }
            else -> {
                val sign = if (diffSeconds > 0) "+" else "-"
                val absSec = kotlin.math.abs(diffSeconds)
                val hrs = absSec / 3600
                val mins = (absSec % 3600) / 60
                "${sign}${hrs}h ${mins}m"
            }
        }
        return "$dayLabel | $offsetPart"
    }

    private fun dayOfWeekToSunZero(dayOfWeek: DayOfWeek): Int = dayOfWeek.value % 7
}

object WorldClockCatalog {
    data class CitySpec(
        val city: String,
        val region: String,
        val timeZoneId: String,
    )

    val allCities: List<CitySpec> = listOf(
        CitySpec("San Francisco", "United States", "America/Los_Angeles"),
        CitySpec("New York", "United States", "America/New_York"),
        CitySpec("Chicago", "United States", "America/Chicago"),
        CitySpec("Denver", "United States", "America/Denver"),
        CitySpec("Anchorage", "United States", "America/Anchorage"),
        CitySpec("Honolulu", "United States", "Pacific/Honolulu"),
        CitySpec("Toronto", "Canada", "America/Toronto"),
        CitySpec("Vancouver", "Canada", "America/Vancouver"),
        CitySpec("Mexico City", "Mexico", "America/Mexico_City"),
        CitySpec("Sao Paulo", "Brazil", "America/Sao_Paulo"),
        CitySpec("Buenos Aires", "Argentina", "America/Argentina/Buenos_Aires"),
        CitySpec("London", "United Kingdom", "Europe/London"),
        CitySpec("Dublin", "Ireland", "Europe/Dublin"),
        CitySpec("Lisbon", "Portugal", "Europe/Lisbon"),
        CitySpec("Paris", "France", "Europe/Paris"),
        CitySpec("Berlin", "Germany", "Europe/Berlin"),
        CitySpec("Zurich", "Switzerland", "Europe/Zurich"),
        CitySpec("Amsterdam", "Netherlands", "Europe/Amsterdam"),
        CitySpec("Madrid", "Spain", "Europe/Madrid"),
        CitySpec("Rome", "Italy", "Europe/Rome"),
        CitySpec("Stockholm", "Sweden", "Europe/Stockholm"),
        CitySpec("Athens", "Greece", "Europe/Athens"),
        CitySpec("Istanbul", "Turkey", "Europe/Istanbul"),
        CitySpec("Cairo", "Egypt", "Africa/Cairo"),
        CitySpec("Johannesburg", "South Africa", "Africa/Johannesburg"),
        CitySpec("Dubai", "UAE", "Asia/Dubai"),
        CitySpec("Riyadh", "Saudi Arabia", "Asia/Riyadh"),
        CitySpec("Mumbai", "India", "Asia/Kolkata"),
        CitySpec("Bengaluru", "India", "Asia/Kolkata"),
        CitySpec("Bangkok", "Thailand", "Asia/Bangkok"),
        CitySpec("Singapore", "Singapore", "Asia/Singapore"),
        CitySpec("Hong Kong", "China", "Asia/Hong_Kong"),
        CitySpec("Shanghai", "China", "Asia/Shanghai"),
        CitySpec("Taipei", "Taiwan", "Asia/Taipei"),
        CitySpec("Seoul", "South Korea", "Asia/Seoul"),
        CitySpec("Tokyo", "Japan", "Asia/Tokyo"),
        CitySpec("Sydney", "Australia", "Australia/Sydney"),
        CitySpec("Melbourne", "Australia", "Australia/Melbourne"),
        CitySpec("Auckland", "New Zealand", "Pacific/Auckland"),
        CitySpec("UTC", "Coordinated Universal Time", "UTC"),
    )

    fun search(query: String): List<CitySpec> {
        val clean = query.trim().lowercase(Locale.ROOT)
        if (clean.isEmpty()) return allCities
        return allCities.filter {
            it.city.lowercase(Locale.ROOT).contains(clean) ||
                it.region.lowercase(Locale.ROOT).contains(clean) ||
                it.timeZoneId.lowercase(Locale.ROOT).contains(clean)
        }
    }
}

sealed interface ParsedClockIntent {
    data class SetAlarm(
        val hour: Int?,
        val minute: Int?,
        val message: String,
        val daysMask: Int,
        val vibrate: Boolean,
        val ringtoneUri: String?,
        val skipUi: Boolean,
    ) : ParsedClockIntent

    data class SetTimer(
        val lengthSeconds: Int?,
        val message: String,
        val skipUi: Boolean,
    ) : ParsedClockIntent

    data object ShowAlarms : ParsedClockIntent

    data object ShowTimers : ParsedClockIntent

    data class ShowTab(val tab: ClockTab) : ParsedClockIntent

    data class DismissAlarm(
        val message: String?,
        val hour: Int?,
        val minute: Int?,
    ) : ParsedClockIntent

    data class SnoozeAlarm(
        val snoozeMinutes: Int?,
        val hour: Int? = null,
        val minute: Int? = null,
        val message: String? = null,
    ) : ParsedClockIntent
}

private fun AgentOpenTarget.isClockRoute(): Boolean =
    pathSegments.size <= 1 && AlphaAgentOpenRouter.hostMatchesView(host, "clock")

object ClockIntentParser {
    const val ACTION_SET_ALARM = "android.intent.action.SET_ALARM"
    const val ACTION_SET_TIMER = "android.intent.action.SET_TIMER"
    const val ACTION_SHOW_ALARMS = "android.intent.action.SHOW_ALARMS"
    const val ACTION_SHOW_TIMERS = "android.intent.action.SHOW_TIMERS"
    const val ACTION_DISMISS_ALARM = "android.intent.action.DISMISS_ALARM"
    const val ACTION_SNOOZE_ALARM = "android.intent.action.SNOOZE_ALARM"
    const val ACTION_VIEW = "android.intent.action.VIEW"

    fun resolveTabFromUri(rawUri: String?, payloadJson: String? = null): ClockTab? {
        val target = AlphaAgentOpenRouter.parse(rawUri, payloadJson) ?: return null
        if (!target.isClockRoute()) return null
        val segment = target.firstSegment()?.lowercase(Locale.ROOT)
        return when (segment) {
            null, "" -> {
                val hint = (
                    target.query("tab", "clockTab", "section", "view")
                        ?: target.payloadString("tab", "clockTab", "section")
                    )?.lowercase(Locale.ROOT)
                when (hint) {
                    null, "", "clock", "alarms", "alarm" -> ClockTab.ALARMS
                    "timer", "timers" -> ClockTab.TIMER
                    "stopwatch" -> ClockTab.STOPWATCH
                    "world", "world_clock" -> ClockTab.WORLD
                    else -> null
                }
            }
            "alarms", "alarm", "set_alarm", "new_alarm" -> ClockTab.ALARMS
            "timer", "timers" -> ClockTab.TIMER
            "stopwatch" -> ClockTab.STOPWATCH
            "world", "world_clock" -> ClockTab.WORLD
            else -> null
        }
    }

    fun parse(
        action: String?,
        hour: Int? = null,
        minute: Int? = null,
        message: String? = null,
        days: Collection<Int>? = null,
        vibrate: Boolean = true,
        ringtoneUri: String? = null,
        skipUi: Boolean = false,
        lengthSeconds: Int? = null,
        snoozeMinutes: Int? = null,
        dataUri: String? = null,
    ): ParsedClockIntent? {
        if (action == ACTION_SET_ALARM || action == ACTION_DISMISS_ALARM || action == ACTION_SNOOZE_ALARM) {
            if (hour != null && hour !in 0..23 || minute != null && minute !in 0..59) return null
        }
        if (action == ACTION_SET_ALARM && days?.any { it !in 1..7 } == true) return null
        if (action == ACTION_SET_TIMER && lengthSeconds != null && lengthSeconds !in 1..86_400) return null
        if (action == ACTION_SNOOZE_ALARM && snoozeMinutes != null && snoozeMinutes !in 1..60) return null
        return when (action) {
            ACTION_SET_ALARM -> ParsedClockIntent.SetAlarm(
                hour = hour,
                minute = minute,
                message = message?.trim().orEmpty(),
                daysMask = AlarmScheduleCalculator.daysMaskFromCalendarDays(days),
                vibrate = vibrate,
                ringtoneUri = ringtoneUri?.takeIf { it.isNotBlank() },
                skipUi = skipUi,
            )
            ACTION_SET_TIMER -> ParsedClockIntent.SetTimer(
                lengthSeconds = lengthSeconds,
                message = message?.trim().orEmpty(),
                skipUi = skipUi,
            )
            ACTION_SHOW_ALARMS -> ParsedClockIntent.ShowAlarms
            ACTION_SHOW_TIMERS -> ParsedClockIntent.ShowTimers
            ACTION_DISMISS_ALARM -> ParsedClockIntent.DismissAlarm(
                message = message?.trim()?.takeIf { it.isNotEmpty() },
                hour = hour,
                minute = minute,
            )
            ACTION_SNOOZE_ALARM -> ParsedClockIntent.SnoozeAlarm(
                snoozeMinutes = snoozeMinutes,
                hour = hour,
                minute = minute,
                message = message?.trim()?.takeIf { it.isNotEmpty() },
            )
            ACTION_VIEW -> {
                resolveTabFromUri(dataUri)?.let { ParsedClockIntent.ShowTab(it) }
            }
            else -> null
        }
    }
}

internal fun snoozeKey(id: String) = "clock_snooze:$id"
internal fun alarmSoundKey(id: String) = "clock_sound:$id"

internal fun alarmScheduleKey(id: String) = "clock_schedule:$id"
private const val ALARM_ZONE = "clock_alarm_zone"
private const val ALARM_ZONE_CHECKED = "clock_alarm_zone_checked"

// spec/app/clock/alarms.md, "An alarm waiting to ring moves to its wall time in the phone's new time zone"
internal fun ClockPersistence.loadAlarmsInZone(
    now: Long, zone: ZoneId, scheduler: ClockAlertScheduler = NoOpClockAlertScheduler,
    onMoved: (AlarmRecord) -> Unit = {},
): List<AlarmRecord> {
    val previous = loadMeta(ALARM_ZONE)
    val rows = loadAlarms()
    if (previous == zone.id) return rows
    val checked = loadMeta(ALARM_ZONE_CHECKED)?.toLongOrNull() ?: 0L
    val since = scheduler.zoneChangedAt(zone)?.takeIf { it > checked && it <= now } ?: now
    var complete = true
    val updated = if (previous == null) rows else rows.mapNotNull { alarm ->
        val at = maxOf(since, alarm.createdAtMs.coerceAtMost(now))
        if (!alarm.enabled || alarm.isRinging || alarm.nextTriggerEpochMs <= at ||
            AlarmScheduleCalculator.matchesWall(alarm.hour, alarm.minute, alarm.daysMask, alarm.nextTriggerEpochMs, zone) ||
            loadMeta(snoozeKey(alarm.id))?.toLongOrNull() == alarm.nextTriggerEpochMs
        ) return@mapNotNull alarm
        val next = AlarmScheduleCalculator.computeNextTriggerEpochMs(alarm.hour, alarm.minute, alarm.daysMask, at, zone)
        val moved = alarm.copy(nextTriggerEpochMs = next)
        val written = commitRecord(alarm.id, RingingAlert.Kind.ALARM) {
            if (loadAlarms().firstOrNull { it.id == alarm.id } != alarm ||
                loadMeta(snoozeKey(alarm.id))?.toLongOrNull() == alarm.nextTriggerEpochMs
            ) return@commitRecord false
            upsertAlarm(moved)
            true
        }
        if (written) {
            onMoved(moved)
            moved
        } else {
            complete = false
            loadAlarms().firstOrNull { it.id == alarm.id }
        }
    }
    if (complete) {
        putMeta(ALARM_ZONE, zone.id)
        putMeta(ALARM_ZONE_CHECKED, now.toString())
    }
    return updated
}

interface ClockPersistence {
    fun loadAlarms(): List<AlarmRecord>
    fun upsertAlarm(alarm: AlarmRecord)
    fun deleteAlarm(alarmId: String)
    fun commitRecord(id: String, kind: RingingAlert.Kind, edit: ClockPersistence.() -> Boolean): Boolean = edit()

    fun loadTimers(): List<TimerRecord>
    fun upsertTimer(timer: TimerRecord)
    fun deleteTimer(timerId: String)

    fun loadWorldCities(): List<WorldCityRecord>
    fun upsertWorldCity(city: WorldCityRecord)
    fun deleteWorldCity(cityId: String)

    fun loadMeta(key: String): String? = null
    fun loadMeta(requested: List<String>): Map<String, String>? = buildMap {
        for (key in requested) loadMeta(key)?.let { put(key, it) }
    }
    fun putMeta(key: String, value: String) = Unit
}

class InMemoryClockPersistence : ClockPersistence {
    private val alarms = LinkedHashMap<String, AlarmRecord>()
    private val timers = LinkedHashMap<String, TimerRecord>()
    private val cities = LinkedHashMap<String, WorldCityRecord>()
    private val meta = LinkedHashMap<String, String>()

    override fun loadAlarms(): List<AlarmRecord> = alarms.values.toList()
    override fun upsertAlarm(alarm: AlarmRecord) { alarms[alarm.id] = alarm }
    override fun deleteAlarm(alarmId: String) {
        alarms.remove(alarmId)
        meta.remove(snoozeKey(alarmId))
        meta.remove(alarmSoundKey(alarmId))
        meta.remove(alarmScheduleKey(alarmId))
    }

    override fun loadTimers(): List<TimerRecord> = timers.values.toList()
    override fun upsertTimer(timer: TimerRecord) { timers[timer.id] = timer }
    override fun deleteTimer(timerId: String) { timers.remove(timerId) }

    override fun loadWorldCities(): List<WorldCityRecord> = cities.values.sortedBy { it.sortOrder }
    override fun upsertWorldCity(city: WorldCityRecord) { cities[city.id] = city }
    override fun deleteWorldCity(cityId: String) { cities.remove(cityId) }

    override fun loadMeta(key: String): String? = meta[key]
    override fun putMeta(key: String, value: String) { meta[key] = value }
}

interface ClockAlertScheduler {
    fun zoneChangedAt(zone: ZoneId): Long? = null
    fun canScheduleExactAlarms(): Boolean = true
    fun scheduleAlarm(alarm: AlarmRecord)
    fun cancelAlarm(alarmId: String)
    fun scheduleTimer(timer: TimerRecord)
    fun cancelTimer(timerId: String)
}

object NoOpClockAlertScheduler : ClockAlertScheduler {
    override fun scheduleAlarm(alarm: AlarmRecord) = Unit
    override fun cancelAlarm(alarmId: String) = Unit
    override fun scheduleTimer(timer: TimerRecord) = Unit
    override fun cancelTimer(timerId: String) = Unit
}

// spec/app/clock/alarms.md, "A deletion on either side stays deleted through a sync, and the phone remembers the newest 128 deletions as the agent does"
private class ClockDeletions(saved: String?, outstanding: String?) {
    private fun newest(older: Set<String>, newer: Set<String>) =
        ((older - newer) + newer).toList().takeLast(128).toSet()

    val pending = LinkedHashSet(ClockJsonCodec.decodeStringSet(outstanding).toList().takeLast(128))
    var history = newest(ClockJsonCodec.decodeStringSet(saved), pending)
        private set

    fun remember(id: String, sent: Boolean) {
        if (sent) {
            pending.add(id)
            if (pending.size > 128) pending.remove(pending.first())
        }
        history = newest(newest(history, setOf(id)), pending)
    }

    fun reconcile(rows: Set<String>, removed: Set<String>): Boolean {
        val nextPending = newest(history.intersect(rows) - removed, pending - removed)
        val nextHistory = newest(newest(history, removed), nextPending)
        val changed = history.toList() != nextHistory.toList() || pending.toList() != nextPending.toList()
        pending.clear()
        pending.addAll(nextPending)
        history = nextHistory
        return changed
    }
}

class ClockStore(
    private val persistence: ClockPersistence = InMemoryClockPersistence(),
    private val scheduler: ClockAlertScheduler = NoOpClockAlertScheduler,
    private val wallClockMs: () -> Long = { System.currentTimeMillis() },
    private val monotonicClockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val zoneProvider: () -> ZoneId = { ZoneId.systemDefault() },
    private val agentClient: ClockAgentClient? = null,
    advanceTimersOnOpen: Boolean = true,
    private val onSyncEvent: ((ClockSyncEvent) -> Unit)? = null,
) {
    // spec/app/clock/timers.md, "Adding time extends a running or paused timer and restarts a ringing timer"
    private class PendingEdit(val direct: ClockSyncEvent? = null)
    private val pendingEdit = AtomicReference<PendingEdit?>(null)
    private val syncMutex = Mutex()
    private val metaLock = Any()
    private val syncedAlarmIds = LinkedHashSet<String>()
    private val syncedTimerIds = LinkedHashSet<String>()
    private val syncedWorldCityIds = LinkedHashSet<String>()
    private val dirtyAlarmIds = LinkedHashSet<String>()
    private val dirtyTimerIds = LinkedHashSet<String>()
    private val alarmDeletions = ClockDeletions(persistence.loadMeta(META_ALARM_HISTORY), persistence.loadMeta(META_DEL_ALARMS))
    private val timerDeletions = ClockDeletions(persistence.loadMeta(META_TIMER_HISTORY), persistence.loadMeta(META_DEL_TIMERS))
    private val pendingDeletedAlarmIds = alarmDeletions.pending
    private val pendingDeletedTimerIds = timerDeletions.pending
    private val pendingDeletedWorldIds = LinkedHashSet<String>()
    private val alarmRevisions = LinkedHashMap<String, Int>()
    private val timerRevisions = LinkedHashMap<String, Int>()
    private var dirtyWorld = false
    private var worldSyncBlocked = false // Under syncMutex. Retry on the next snapshot.
    private var dirtyStopwatch = false
    private var stopwatchRevision = 0
    private var stopwatchUpdatedAtMs = 0L
    private var stopwatchStartedWallMs: Long? = null
    private var remoteVersion = 0
    private var reconciledDeadlines = false
    private var checkedNotificationEdit = latestNotificationEdit
    private var notificationEdit = persistence.loadMeta(META_NOTIFICATION_EDIT)

    private var loadedAlarmZone: ZoneId? = null
    private val _uiState = MutableStateFlow(loadInitialState(advanceTimersOnOpen).withSavedSnoozes())
    val uiState: StateFlow<ClockUiState> = _uiState.asStateFlow()

    private var nextDraftVisit = 1L

    init {
        synchronized(metaLock) {
            syncedAlarmIds += ClockJsonCodec.decodeStringSet(persistence.loadMeta(META_SYNCED_ALARMS))
            syncedTimerIds += ClockJsonCodec.decodeStringSet(persistence.loadMeta(META_SYNCED_TIMERS))
            syncedWorldCityIds += ClockJsonCodec.decodeStringSet(persistence.loadMeta(META_SYNCED_WORLD))
            dirtyAlarmIds += ClockJsonCodec.decodeStringSet(persistence.loadMeta(META_DIRTY_ALARMS))
            dirtyTimerIds += ClockJsonCodec.decodeStringSet(persistence.loadMeta(META_DIRTY_TIMERS))
            pendingDeletedWorldIds += ClockJsonCodec.decodeStringSet(persistence.loadMeta(META_DEL_WORLD))
            dirtyWorld = persistence.loadMeta(META_DIRTY_WORLD) == "1"
            dirtyStopwatch = persistence.loadMeta(META_DIRTY_STOPWATCH) == "1"
            if (hasDirtyDataLocked()) pendingEdit.set(PendingEdit())
            ClockJsonCodec.parseStopwatch(persistence.loadMeta(META_STOPWATCH_STATE))?.let { saved ->
                stopwatchRevision = saved.revision
                stopwatchUpdatedAtMs = saved.updatedAtMs
                stopwatchStartedWallMs = if (saved.status == "running") saved.startedAtMs else null
            }
            remoteVersion = persistence.loadMeta(META_REMOTE_VERSION)?.toIntOrNull() ?: 0
        }
        _uiState.update { it.copy(agentLive = agentClient?.isLive == true) }
    }

    fun setAgentLive(live: Boolean) {
        _uiState.update { it.copy(agentLive = live) }
    }

    private fun loadInitialState(advanceTimers: Boolean = true): ClockUiState {
        val now = wallClockMs()
        val zone = zoneProvider()
        val rows = if (advanceTimers) {
            loadedAlarmZone = zone
            persistence.loadAlarmsInZone(now, zone, scheduler) { moved ->
                if (!moved.timedOutAt(now)) scheduler.scheduleAlarm(moved)
            }
        } else persistence.loadAlarms()
        val loadedAlarms = rows.map { alarm -> settleStaleLoadedAlarm(alarm, now, zone) }
            .sortedWith(compareBy<AlarmRecord> { it.hour }.thenBy { it.minute })
        val loadedTimers = persistence.loadTimers().map { timer ->
            val current = if (advanceTimers) timer.at(now) else timer
            if (current.status == TimerStatus.RINGING && current != timer) persistence.upsertTimer(current)
            current
        }
        val loadedCities = persistence.loadWorldCities()
        val loadedStopwatch = ClockJsonCodec.parseStopwatch(persistence.loadMeta(META_STOPWATCH_STATE))
            ?.let { fromRemoteStopwatch(it, now, monotonicClockMs()) }
            ?: StopwatchState()
        return ClockUiState(
            selectedTab = loadPersistedTab(),
            alarms = loadedAlarms,
            timers = loadedTimers,
            stopwatch = loadedStopwatch,
            worldCities = loadedCities,
            canScheduleExactAlarms = scheduler.canScheduleExactAlarms(),
            nowEpochMs = now,
        )
    }

    private fun settleStaleLoadedAlarm(alarm: AlarmRecord, now: Long, zone: ZoneId): AlarmRecord {
        val staleWithoutTrigger = alarm.isRinging && alarm.nextTriggerEpochMs <= 0L &&
            (alarm.createdAtMs <= 0L || now - alarm.createdAtMs >= MAX_RINGING_AGE_MS)
        val settled = when {
            alarm.isRinging && !alarm.enabled -> alarm.copy(isRinging = false, nextTriggerEpochMs = 0L)
            alarm.timedOutAt(now) || staleWithoutTrigger -> alarm.finishOccurrence(now, zone, missed = true)
            else -> return alarm
        }
        saveUnsnoozedAlarm(settled)
        scheduler.cancelAlarm(settled.id)
        if (settled.enabled) scheduler.scheduleAlarm(settled)
        return settled
    }

    private fun loadPersistedTab(): ClockTab {
        val raw = persistence.loadMeta(META_SELECTED_TAB) ?: return ClockTab.ALARMS
        return ClockTab.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
            ?: ClockTab.ALARMS
    }

    private fun persistSelectedTab(tab: ClockTab) {
        synchronized(metaLock) {
            persistence.putMeta(META_SELECTED_TAB, tab.name)
        }
    }

    private fun ClockUiState.nextScreen(optionsIndex: Int? = null) =
        copy(screenRevision = screenRevision + 1, optionsIndex = optionsIndex)

    private fun ClockUiState.withSavedSnoozes(): ClockUiState {
        val active = alarms.filter { it.enabled && !it.isRinging && it.nextTriggerEpochMs > 0L }
        if (active.isEmpty()) return copy(snoozedAlarmIds = emptySet())
        val markers = persistence.loadMeta(active.map { snoozeKey(it.id) }) ?: return copy(snoozedAlarmIds = null)
        return copy(snoozedAlarmIds = active.mapNotNullTo(mutableSetOf()) { alarm ->
            alarm.id.takeIf { markers[snoozeKey(it)]?.toLongOrNull() == alarm.nextTriggerEpochMs }
        })
    }

    private inline fun changeRows(change: (ClockUiState) -> ClockUiState) {
        _uiState.update { before ->
            val next = change(before)
            val after = if (next.alarms === before.alarms) next else next.withSavedSnoozes()
            val changed = before.selectedTab != after.selectedTab || when (before.selectedTab) {
                ClockTab.ALARMS -> before.alarms != after.alarms || before.snoozedAlarmIds != after.snoozedAlarmIds
                ClockTab.WORLD -> before.worldCities != after.worldCities
                ClockTab.TIMER -> before.timers.map { it.stable } != after.timers.map { it.stable }
                ClockTab.STOPWATCH -> false
            }
            if (changed || (before.optionsIndex != null && after.ringingAlert != null)) after.nextScreen() else after
        }
    }

    internal fun noteNotificationEdit() {
        val edit = UUID.randomUUID().toString()
        persistence.putMeta(META_NOTIFICATION_EDIT, edit)
        notificationEdit = edit
    }

    internal fun publishNotificationEdit() {
        latestNotificationEdit = notificationEdit
    }

    private fun mergeNotificationEdits() = synchronized(metaLock) {
        val edit = persistence.loadMeta(META_NOTIFICATION_EDIT) ?: return@synchronized
        if (notificationEdit == edit) return@synchronized
        val alarmIds = ClockJsonCodec.decodeStringSet(persistence.loadMeta(META_DIRTY_ALARMS)) - alarmDeletions.history
        val timerIds = ClockJsonCodec.decodeStringSet(persistence.loadMeta(META_DIRTY_TIMERS)) - timerDeletions.history
        val alarms = persistence.loadAlarms().filter { it.id in alarmIds }.associateBy { it.id }
        val timers = persistence.loadTimers().filter {
            it.id in timerIds && it.status == TimerStatus.IDLE
        }.associateBy { it.id }
        dirtyAlarmIds += alarms.keys
        dirtyTimerIds += timers.keys
        notificationEdit = edit
        pendingEdit.set(PendingEdit())
        changeRows { state ->
            state.copy(
                alarms = state.alarms.map { alarms[it.id] ?: it },
                timers = state.timers.map { timers[it.id] ?: it },
            )
        }
    }

    fun reloadFromPersistence() {
        mergeNotificationEdits()
        val fresh = loadInitialState()
        changeRows { current ->
            current.copy(
                alarms = fresh.alarms,
                timers = fresh.timers,
                worldCities = fresh.worldCities,
                canScheduleExactAlarms = fresh.canScheduleExactAlarms,
                nowEpochMs = fresh.nowEpochMs,
            )
        }
    }

    private inline fun changeScreen(change: (ClockUiState) -> ClockUiState) {
        _uiState.update { before -> change(before).nextScreen() }
    }

    fun selectTab(tab: ClockTab) {
        persistSelectedTab(tab)
        changeScreen {
            it.copy(selectedTab = tab, statusBanner = null, timerCreatorVisit = it.timerCreatorVisit.takeIf { tab == ClockTab.TIMER })
        }
    }

    internal fun openRingingAlert(id: String, kind: String?, occurrenceMs: Long): Boolean {
        if (id.isBlank() || occurrenceMs <= 0L) return false
        val target = RingingAlert.Occurrence(id, occurrenceMs)
        val state = _uiState.value
        val selected = when (kind) {
            RingingAlert.Kind.ALARM.name -> {
                if (state.alarms.none(target::matchesAlarm) || persistence.loadAlarms().none(target::matchesAlarm)) return false
                state.copy(selectedTab = ClockTab.ALARMS, selectedAlarm = target)
            }
            RingingAlert.Kind.TIMER.name -> {
                if (state.timers.none(target::matchesTimer) || persistence.loadTimers().none(target::matchesTimer)) return false
                state.copy(selectedTab = ClockTab.TIMER, selectedTimer = target)
            }
            else -> return false
        }
        val next = selected.copy(
            selectedTab = if (state.hasOpenEditor) state.selectedTab else selected.selectedTab,
            statusBanner = null,
        ).nextScreen()
        if (!_uiState.compareAndSet(state, next)) return false
        persistSelectedTab(next.selectedTab)
        return true
    }

    fun applyParsedIntent(parsed: ParsedClockIntent): Boolean {
        return when (parsed) {
            is ParsedClockIntent.SetAlarm -> {
                if (parsed.hour != null) {
                    createAlarmDirectly(
                        hour = parsed.hour,
                        minute = parsed.minute ?: 0,
                        label = parsed.message,
                        daysMask = parsed.daysMask,
                        vibrate = parsed.vibrate,
                        ringtoneUri = parsed.ringtoneUri,
                    ) ?: return false
                    closeAddCitySheet()
                    parsed.skipUi
                } else {
                    closeAddCitySheet()
                    selectTab(ClockTab.ALARMS)
                    openNewAlarmDraft()
                    false
                }
            }
            is ParsedClockIntent.SetTimer -> {
                if (parsed.lengthSeconds != null) {
                    createAndStartTimer(parsed.lengthSeconds * 1000L, parsed.message) ?: return false
                    closeAlarmDraft()
                    closeAddCitySheet()
                    parsed.skipUi
                } else {
                    closeAlarmDraft()
                    closeAddCitySheet()
                    selectTab(ClockTab.TIMER)
                    openTimerCreator()
                    if (parsed.message.isNotBlank()) {
                        updateTimerCreator(label = parsed.message)
                    }
                    false
                }
            }
            ParsedClockIntent.ShowAlarms -> {
                closeAlarmDraft()
                closeAddCitySheet()
                selectTab(ClockTab.ALARMS)
                false
            }
            ParsedClockIntent.ShowTimers -> {
                closeAlarmDraft()
                closeAddCitySheet()
                selectTab(ClockTab.TIMER)
                false
            }
            is ParsedClockIntent.ShowTab -> {
                closeAlarmDraft()
                closeAddCitySheet()
                selectTab(parsed.tab)
                false
            }
            is ParsedClockIntent.DismissAlarm -> {
                if (!_uiState.value.hasOpenEditor) selectTab(ClockTab.ALARMS)
                dismissAlarm(
                    matchHour = parsed.hour,
                    matchMinute = parsed.minute,
                    matchLabel = parsed.message,
                )
                false
            }
            is ParsedClockIntent.SnoozeAlarm -> {
                if (!_uiState.value.hasOpenEditor) selectTab(ClockTab.ALARMS)
                val target = matchingOccurrence(null, parsed.hour, parsed.minute, parsed.message, allowSnoozed = false)
                if (target != null) snoozeAlarm(target.id, parsed.snoozeMinutes)
                false
            }
        }
    }

    fun openNewAlarmDraft(hour: Int = 7, minute: Int = 0): Long {
        val visit = nextDraftVisit++
        changeScreen {
            it.copy(
                alarmDraft = AlarmDraft(
                    visit = visit,
                    hour = hour.coerceIn(0, 23),
                    minute = minute.coerceIn(0, 59),
                ),
            )
        }
        return visit
    }

    internal fun openAlarmOptions(row: AlarmRow): Boolean {
        val before = _uiState.value
        if (before.screenPage() != row.page || row.index !in row.page.alarms.indices) return false
        return _uiState.compareAndSet(before, before.nextScreen(optionsIndex = row.index))
    }

    internal fun closeAlarmOptions(menu: ClockScreenPage.AlarmOptions): Boolean {
        changeScreen { state ->
            if (state.alarmOptions != menu) return false
            state
        }
        return true
    }

    internal fun openEditAlarmDraft(alarmId: String, page: ClockScreenPage = _uiState.value.overview): Long? {
        val alarm = when (page) {
            is ClockScreenPage.Overview -> page.alarms.singleOrNull { it.id == alarmId }
            is ClockScreenPage.AlarmOptions -> page.row.alarm.takeIf { it.id == alarmId }
            else -> null
        } ?: return null
        val visit = nextDraftVisit++
        changeScreen { state ->
            if (state.screenPage() != page) return null
            state.copy(
                alarmDraft = AlarmDraft(
                    visit = visit,
                    editingAlarmId = alarm.id,
                    original = alarm,
                    hour = alarm.hour,
                    minute = alarm.minute,
                    daysMask = alarm.daysMask,
                    label = alarm.label,
                    ringtoneUri = alarm.ringtoneUri,
                    ringtoneTitle = alarm.ringtoneTitle,
                    vibrate = alarm.vibrate,
                    snoozeMinutes = alarm.snoozeMinutes,
                ),
            )
        }
        return visit
    }

    fun updateAlarmDraftTime(visit: Long, hour: Int, minute: Int): Boolean {
        val draft = _uiState.value.alarmDraft ?: return false
        if (draft.visit != visit || draft.snoozeVisit != null) return false
        changeScreen {
            it.copy(
                alarmDraft = draft.copy(
                    hour = hour.mod(24),
                    minute = minute.mod(60),
                ),
            )
        }
        return true
    }

    fun toggleAlarmDraftDay(visit: Long, dayBit: Int): Boolean {
        val draft = _uiState.value.alarmDraft ?: return false
        if (draft.visit != visit || draft.snoozeVisit != null) return false
        changeScreen {
            it.copy(alarmDraft = draft.copy(daysMask = draft.daysMask xor dayBit))
        }
        return true
    }

    fun setAlarmDraftDaysMask(visit: Long, daysMask: Int): Boolean {
        val draft = _uiState.value.alarmDraft ?: return false
        if (draft.visit != visit || draft.snoozeVisit != null) return false
        val normalized = daysMask and AlarmScheduleCalculator.MASK_EVERY_DAY
        changeScreen {
            it.copy(alarmDraft = draft.copy(daysMask = normalized))
        }
        return true
    }

    fun updateAlarmDraftLabel(visit: Long, label: String): Boolean {
        val draft = _uiState.value.alarmDraft ?: return false
        if (draft.visit != visit || draft.snoozeVisit != null) return false
        changeScreen { it.copy(alarmDraft = draft.copy(label = label)) }
        return true
    }

    fun updateAlarmDraftVibrate(visit: Long, vibrate: Boolean): Boolean {
        val draft = _uiState.value.alarmDraft ?: return false
        if (draft.visit != visit || draft.snoozeVisit != null) return false
        changeScreen { it.copy(alarmDraft = draft.copy(vibrate = vibrate)) }
        return true
    }

    fun updateAlarmDraftRingtone(visit: Long, uri: String?, title: String): Boolean {
        val draft = _uiState.value.alarmDraft ?: return false
        if (draft.visit != visit || draft.snoozeVisit != null) return false
        changeScreen {
            it.copy(alarmDraft = draft.copy(ringtoneUri = uri, ringtoneTitle = title))
        }
        return true
    }

    fun silenceAlarmDraft(visit: Long) = updateAlarmDraftRingtone(visit, "silent", "Silent")

    fun openSnooze(visit: Long): Boolean {
        val draft = _uiState.value.alarmDraft ?: return false
        if (draft.visit != visit || draft.snoozeVisit != null) return false
        val picker = nextDraftVisit++
        changeScreen { it.copy(alarmDraft = draft.copy(snoozeVisit = picker)) }
        return true
    }

    fun finishSnooze(picker: Long, minutes: Int?): Boolean {
        val draft = _uiState.value.alarmDraft ?: return false
        if (draft.snoozeVisit != picker || (minutes != null && minutes !in SnoozeChoices)) return false
        changeScreen {
            it.copy(alarmDraft = draft.copy(snoozeVisit = null, snoozeMinutes = minutes ?: draft.snoozeMinutes))
        }
        return true
    }

    fun closeAlarmDraft(visit: Long? = null): Boolean {
        val draft = _uiState.value.alarmDraft ?: return false
        if (visit != null && draft.visit != visit) return false
        changeScreen { it.copy(alarmDraft = null) }
        return true
    }

    fun saveAlarmDraft(visit: Long): AlarmRecord? {
        val state = _uiState.value
        val draft = state.alarmDraft ?: return null
        if (draft.visit != visit || draft.snoozeVisit != null || state.ringingAlert != null) return null
        if (draft.original?.id != draft.editingAlarmId) return null
        val saved = upsertAlarmInternal(
            original = draft.original,
            hour = draft.hour,
            minute = draft.minute,
            daysMask = draft.daysMask,
            label = draft.label.trim(),
            ringtoneUri = draft.ringtoneUri,
            ringtoneTitle = draft.ringtoneTitle,
            vibrate = draft.vibrate,
            snoozeMinutes = draft.snoozeMinutes,
        ) ?: return null
        _uiState.update {
            it.copy(
                alarmDraft = null,
                statusBanner = if (saved.enabled) {
                    "Alarm set ${AlarmScheduleCalculator.formatCountdownUntil(saved.nextTriggerEpochMs, wallClockMs())}"
                } else "Alarm saved and still off",
            )
        }
        return saved
    }

    fun createAlarmDirectly(
        hour: Int,
        minute: Int,
        label: String = "",
        daysMask: Int = 0,
        vibrate: Boolean = true,
        ringtoneUri: String? = null,
    ): AlarmRecord? {
        val saved = upsertAlarmInternal(
            original = null,
            hour = hour,
            minute = minute,
            daysMask = daysMask,
            label = label.trim(),
            ringtoneUri = ringtoneUri,
            ringtoneTitle = if (ringtoneUri.isNullOrBlank()) "Default alarm" else "Custom ringtone",
            vibrate = vibrate,
            snoozeMinutes = 10,
        ) ?: return null
        persistSelectedTab(ClockTab.ALARMS)
        changeRows {
            it.copy(
                selectedTab = ClockTab.ALARMS,
                timerCreatorVisit = null,
                statusBanner = "Alarm set for ${AlarmScheduleCalculator.formatAlarmTime(saved.hour, saved.minute)}",
            )
        }
        return saved
    }

    fun acknowledgeMissedAlarm(reviewed: AlarmRecord): Boolean {
        if (!reviewed.missed || reviewed !in _uiState.value.alarms || reviewed !in persistence.loadAlarms()) return false
        val cleared = reviewed.copy(missed = false)
        persistence.upsertAlarm(cleared)
        markAlarmDirty(reviewed.id)
        changeRows { state ->
            state.copy(alarms = state.alarms.map { if (it == reviewed) cleared else it })
        }
        queueEdit()
        return true
    }

    fun toggleAlarm(alarmId: String): Boolean {
        val current = _uiState.value.alarms.firstOrNull { it.id == alarmId } ?: return false
        return toggleAlarm(current)
    }

    internal fun toggleAlarm(current: AlarmRecord): Boolean {
        val alarmId = current.id
        val now = wallClockMs()
        val nextEnabled = !current.enabled
        val updated = if (nextEnabled) {
            val trigger = AlarmScheduleCalculator.computeNextTriggerEpochMs(
                hour = current.hour,
                minute = current.minute,
                daysMask = current.daysMask,
                afterEpochMs = now,
                zone = zoneProvider(),
            )
            current.copy(enabled = true, nextTriggerEpochMs = trigger, isRinging = false, missed = false)
        } else {
            current.copy(enabled = false, nextTriggerEpochMs = 0L, isRinging = false, missed = false)
        }
        if (!changeAlarm(current, updated)) return false
        if (current.isRinging || !updated.enabled) scheduler.cancelAlarm(updated.id)
        if (updated.enabled) scheduler.scheduleAlarm(updated)
        markAlarmDirty(updated.id)
        changeRows { state ->
            state.copy(
                alarms = state.alarms.map { if (it.id == alarmId) updated else it },
                statusBanner = if (updated.enabled) {
                    "Alarm set ${AlarmScheduleCalculator.formatCountdownUntil(updated.nextTriggerEpochMs, now)}"
                } else {
                    "Alarm off"
                },
            )
        }
        queueEdit(ClockSyncEvent.UpsertAlarm(updated.id))
        return true
    }

    fun deleteAlarm(alarmId: String): Boolean {
        val current = _uiState.value.alarms.firstOrNull { it.id == alarmId } ?: return false
        return deleteAlarm(AlarmDeletion(current))
    }

    internal fun deleteAlarm(request: AlarmDeletion): Boolean {
        val state = _uiState.value
        val draft = state.alarmDraft
        if (draft?.visit != request.visit || draft?.snoozeVisit != null || state.ringingAlert != null) return false
        if (draft != null && draft.original != request.original) return false
        if (!changeAlarm(request.original, null)) return false
        val alarmId = request.original.id
        scheduler.cancelAlarm(alarmId)
        val shouldSync = markAlarmDeleted(alarmId)
        changeRows { state ->
            state.copy(
                alarms = state.alarms.filterNot { it.id == alarmId },
                alarmDraft = if (state.alarmDraft?.editingAlarmId == alarmId) null else state.alarmDraft,
                statusBanner = "Alarm deleted",
            )
        }
        queueEdit(if (shouldSync) ClockSyncEvent.DeleteAlarm(alarmId) else null)
        return true
    }

    fun triggerAlarmRinging(alarmId: String): Boolean {
        val target = _uiState.value.alarms.firstOrNull { it.id == alarmId && it.enabled && !it.isRinging } ?: return false
        val ringing = target.copy(isRinging = true, missed = false)
        saveUnsnoozedAlarm(ringing)
        val tab = if (_uiState.value.hasOpenEditor) _uiState.value.selectedTab else ClockTab.ALARMS
        persistSelectedTab(tab)
        changeRows { state ->
            state.copy(
                selectedTab = tab,
                alarms = state.alarms.map { if (it.id == alarmId) ringing else it },
            )
        }
        return true
    }

    private fun saveUnsnoozedAlarm(alarm: AlarmRecord, target: ClockPersistence = persistence) {
        val key = snoozeKey(alarm.id)
        if (!target.loadMeta(key).isNullOrEmpty()) target.putMeta(key, "")
        target.upsertAlarm(alarm)
    }

    // spec/app/clock/alarms.md, "Editing an alarm replaces its wall settings, clears ringing or snooze state, and bumps its revision"
    private fun changeAlarm(original: AlarmRecord?, replacement: AlarmRecord?): Boolean {
        val id = original?.id ?: replacement?.id ?: return false
        val current = _uiState.value.alarms.firstOrNull { it.id == id }
        val committed = current == original && persistence.commitRecord(id, RingingAlert.Kind.ALARM) {
            if (loadAlarms().firstOrNull { it.id == id } != original) return@commitRecord false
            if (replacement == null) this.deleteAlarm(id) else saveUnsnoozedAlarm(replacement, this)
            loadAlarms().firstOrNull { it.id == id } == replacement
        }
        if (!committed) {
            _uiState.update { it.copy(statusBanner = "Clock couldn't change this alarm. Check the saved alarm and try again.") }
        }
        return committed
    }

    private fun matchingOccurrence(
        id: String?, hour: Int?, minute: Int?, label: String?, allowSnoozed: Boolean,
    ): AlarmRecord? {
        val target = _uiState.value.alarms.singleOrNull { alarm ->
            alarm.enabled && (id == null || alarm.id == id) &&
                (hour == null || alarm.hour == hour) && (minute == null || alarm.minute == minute) &&
                (label == null || alarm.label.equals(label, ignoreCase = true)) &&
                (alarm.isRinging || allowSnoozed && alarm.nextTriggerEpochMs > 0L &&
                    persistence.loadMeta(snoozeKey(alarm.id))?.toLongOrNull() == alarm.nextTriggerEpochMs)
        } ?: return null
        return target.takeIf { it in persistence.loadAlarms() }
    }

    fun snoozeAlarm(alarmId: String? = null, overrideMinutes: Int? = null): Boolean {
        if (overrideMinutes != null && overrideMinutes !in 1..60) return false
        val target = matchingOccurrence(alarmId, null, null, null, allowSnoozed = false) ?: return false
        val now = wallClockMs()
        val snoozeMins = (overrideMinutes ?: target.snoozeMinutes).coerceIn(1, 60)
        val nextTrigger = now + snoozeMins * 60_000L
        val snoozed = target.copy(
            enabled = true,
            isRinging = false,
            nextTriggerEpochMs = nextTrigger,
            missed = false,
        )
        persistence.putMeta(snoozeKey(snoozed.id), nextTrigger.toString())
        persistence.upsertAlarm(snoozed)
        scheduler.cancelAlarm(snoozed.id)
        scheduler.scheduleAlarm(snoozed)
        markAlarmDirty(snoozed.id)
        changeRows { state ->
            state.copy(
                alarms = state.alarms.map { if (it.id == target.id) snoozed else it },
                statusBanner = "Snoozed for $snoozeMins min",
            )
        }
        queueEdit(ClockSyncEvent.SnoozeAlarm(snoozed.id, snoozeMins))
        return true
    }

    fun dismissAlarm(alarmId: String? = null, matchHour: Int? = null, matchMinute: Int? = null, matchLabel: String? = null): Boolean {
        val target = matchingOccurrence(alarmId, matchHour, matchMinute, matchLabel, allowSnoozed = true) ?: return false
        val now = wallClockMs()
        val updated = target.finishOccurrence(now, zoneProvider(), missed = false)
        saveUnsnoozedAlarm(updated)
        if (target.isRinging || !updated.enabled) scheduler.cancelAlarm(updated.id)
        if (updated.enabled) scheduler.scheduleAlarm(updated)
        markAlarmDirty(updated.id)
        changeRows { state ->
            state.copy(
                alarms = state.alarms.map { if (it.id == target.id) updated else it },
                statusBanner = "Alarm dismissed",
            )
        }
        queueEdit(ClockSyncEvent.DismissAlarm(updated.id))
        return true
    }

    fun openTimerCreator(): Long {
        val visit = nextDraftVisit++
        changeScreen { it.copy(timerCreatorVisit = visit) }
        return visit
    }

    fun closeTimerCreator() {
        changeScreen { it.copy(timerCreatorVisit = null) }
    }

    fun updateTimerCreator(hours: Int? = null, minutes: Int? = null, seconds: Int? = null, label: String? = null) {
        changeScreen { state ->
            state.copy(
                timerCreatorHours = (hours ?: state.timerCreatorHours).coerceIn(0, 23),
                timerCreatorMinutes = (minutes ?: state.timerCreatorMinutes).coerceIn(0, 59),
                timerCreatorSeconds = (seconds ?: state.timerCreatorSeconds).coerceIn(0, 59),
                timerCreatorLabel = label ?: state.timerCreatorLabel,
            )
        }
    }

    fun startTimerFromCreator(): TimerRecord? {
        val state = _uiState.value
        val totalMs = (state.timerCreatorHours * 3600L + state.timerCreatorMinutes * 60L + state.timerCreatorSeconds) * 1000L
        if (totalMs <= 0L) return null
        return createAndStartTimer(totalMs, state.timerCreatorLabel.trim())
    }

    fun createAndStartTimer(durationMs: Long, label: String = ""): TimerRecord? {
        val now = wallClockMs()
        if (durationMs !in 1_000L..MAX_TIMER_DURATION_MS || now !in 0L..(MAX_CLOCK_WIRE_MS - durationMs)) {
            _uiState.update { it.copy(statusBanner = "Choose a timer between 1 second and 24 hours.") }
            return null
        }
        if (_uiState.value.timers.size >= MAX_TIMERS) {
            _uiState.update { it.copy(statusBanner = "Clock holds up to $MAX_TIMERS timers. Delete one to add another.") }
            return null
        }
        val record = TimerRecord(
            id = "timer-${UUID.randomUUID().toString().take(8)}",
            label = label.trim(),
            durationMs = durationMs,
            remainingMs = durationMs,
            endEpochMs = now + durationMs,
            status = TimerStatus.RUNNING,
            createdAtMs = now,
        )
        persistence.upsertTimer(record)
        scheduler.scheduleTimer(record)
        markTimerDirty(record.id)
        persistSelectedTab(ClockTab.TIMER)
        changeRows { state ->
            state.copy(
                selectedTab = ClockTab.TIMER,
                timers = listOf(record) + state.timers,
                timerCreatorLabel = "",
                timerCreatorVisit = null,
                statusBanner = "Timer started (${AlarmScheduleCalculator.formatTimerDuration(durationMs)})",
            )
        }
        queueEdit(ClockSyncEvent.CreateTimer(record.id))
        return record
    }

    fun pauseTimer(timerId: String): Boolean {
        val current = _uiState.value.timers.singleOrNull { it.id == timerId } ?: return false
        return current.status == TimerStatus.RUNNING && changeTimer(current)
    }

    fun resumeTimer(timerId: String): Boolean {
        val current = _uiState.value.timers.singleOrNull { it.id == timerId } ?: return false
        return (current.status == TimerStatus.PAUSED || current.status == TimerStatus.IDLE) && changeTimer(current)
    }

    internal fun changeTimer(row: TimerRow): Boolean {
        val state = _uiState.value
        if (state.screenPage() != row.page || row.page.timerRow(row.index) != row) return false
        return changeTimer(state.timers[row.index])
    }

    // spec/app/clock/timers.md, "Story: Run multiple countdown timers"
    private fun changeTimer(current: TimerRecord): Boolean {
        val timerId = current.id
        val now = wallClockMs()
        val next = when (current.status) {
            TimerStatus.RUNNING -> {
                val remaining = current.at(now).remainingMs
                if (now < 0L || now >= current.endEpochMs || remaining <= 0L) return false
                current.copy(remainingMs = remaining, endEpochMs = 0L, status = TimerStatus.PAUSED)
            }
            TimerStatus.PAUSED, TimerStatus.IDLE -> {
                val remaining = if (current.status == TimerStatus.IDLE) current.durationMs else current.remainingMs
                if (now !in 0L..MAX_CLOCK_WIRE_MS || remaining !in 1L..(MAX_CLOCK_WIRE_MS - now)) return timerTimeUnavailable()
                current.copy(remainingMs = remaining, endEpochMs = now + remaining, status = TimerStatus.RUNNING)
            }
            TimerStatus.RINGING -> return false
        }
        if (current.status == TimerStatus.IDLE) {
            persistence.upsertTimer(next)
        } else {
            val saved = persistence.commitRecord(timerId, RingingAlert.Kind.TIMER) {
                val stored = loadTimers().singleOrNull { it.id == timerId } ?: return@commitRecord false
                if (stored.stable != current.stable || stored.remainingMs < next.remainingMs) return@commitRecord false
                if (stored.status == TimerStatus.RUNNING && stored.endEpochMs <= wallClockMs()) return@commitRecord false
                upsertTimer(next)
                loadTimers().singleOrNull { it.id == timerId } == next
            }
            if (!saved) return false
        }
        if (next.status == TimerStatus.RUNNING) scheduler.scheduleTimer(next) else scheduler.cancelTimer(timerId)
        markTimerDirty(timerId)
        changeRows { state ->
            state.copy(timers = state.timers.map { if (it.id == timerId) next else it })
        }
        val action = when {
            current.status == TimerStatus.IDLE -> "start"
            next.status == TimerStatus.PAUSED -> "pause"
            else -> "resume"
        }
        queueEdit(ClockSyncEvent.UpdateTimer(timerId, action))
        return true
    }

    fun resetTimer(timerId: String): Boolean {
        val current = _uiState.value.timers.firstOrNull { it.id == timerId } ?: return false
        if (current.status == TimerStatus.IDLE) return false
        scheduler.cancelTimer(timerId)
        val reset = current.copy(
            remainingMs = current.durationMs,
            endEpochMs = 0L,
            status = TimerStatus.IDLE,
        )
        persistence.upsertTimer(reset)
        markTimerDirty(timerId)
        changeRows { state ->
            state.copy(timers = state.timers.map { if (it.id == timerId) reset else it })
        }
        queueEdit(ClockSyncEvent.UpdateTimer(timerId, "reset"))
        return true
    }

    private fun timerTimeUnavailable(): Boolean {
        _uiState.update { it.copy(statusBanner = "Clock can't schedule a timer that far ahead.") }
        return false
    }

    fun addMinuteToTimer(timerId: String): Boolean {
        val current = _uiState.value.timers.firstOrNull { it.id == timerId } ?: return false
        val now = wallClockMs()
        val extra = 60_000L
        if (now !in 0L..MAX_CLOCK_WIRE_MS) return timerTimeUnavailable()
        val deadline = if (current.status == TimerStatus.RUNNING) maxOf(current.endEpochMs, now) else now
        val remaining = when (current.status) {
            TimerStatus.IDLE -> return false
            TimerStatus.RUNNING -> minOf(current.remainingMs, deadline - now)
            TimerStatus.PAUSED -> current.remainingMs
            TimerStatus.RINGING -> 0L
        }
        if (deadline > MAX_CLOCK_WIRE_MS - extra || remaining !in 0L..(MAX_CLOCK_WIRE_MS - now - extra)) {
            return timerTimeUnavailable()
        }
        val extended = remaining + extra
        val updated = if (current.status == TimerStatus.PAUSED) {
            current.copy(remainingMs = extended)
        } else {
            current.copy(remainingMs = extended, endEpochMs = deadline + extra, status = TimerStatus.RUNNING)
        }
        persistence.upsertTimer(updated)
        if (current.status == TimerStatus.RINGING) scheduler.cancelTimer(timerId)
        if (updated.status == TimerStatus.RUNNING) scheduler.scheduleTimer(updated)
        markTimerDirty(timerId)
        changeRows { state ->
            state.copy(timers = state.timers.map { if (it.id == timerId) updated else it })
        }
        queueEdit(ClockSyncEvent.UpdateTimer(timerId, "add_time", extra))
        return true
    }

    fun dismissTimer(timerId: String): Boolean {
        val current = _uiState.value.timers.firstOrNull { it.id == timerId } ?: return false
        if (current.status != TimerStatus.RINGING) return false
        scheduler.cancelTimer(timerId)
        val reset = current.copy(
            remainingMs = current.durationMs,
            endEpochMs = 0L,
            status = TimerStatus.IDLE,
        )
        persistence.upsertTimer(reset)
        markTimerDirty(timerId)
        changeRows { state ->
            state.copy(timers = state.timers.map { if (it.id == timerId) reset else it })
        }
        queueEdit(ClockSyncEvent.UpdateTimer(timerId, "dismiss"))
        return true
    }

    fun deleteTimer(timerId: String): Boolean {
        if (_uiState.value.timers.none { it.id == timerId }) return false
        scheduler.cancelTimer(timerId)
        persistence.deleteTimer(timerId)
        val shouldSync = markTimerDeleted(timerId)
        changeRows { state ->
            state.copy(timers = state.timers.filterNot { it.id == timerId })
        }
        queueEdit(if (shouldSync) ClockSyncEvent.DeleteTimer(timerId) else null)
        return true
    }

    fun startStopwatch() {
        val sw = _uiState.value.stopwatch
        if (sw.isRunning) return
        val now = wallClockMs()
        val mono = monotonicClockMs()
        val updated = sw.copy(
            isRunning = true,
            startedMonotonicMs = mono,
        )
        changeScreen { state ->
            state.copy(stopwatch = updated)
        }
        markStopwatchMutated(updated, now, startedWall = now)
        queueEdit(ClockSyncEvent.SyncStopwatch)
    }

    fun pauseStopwatch() {
        val sw = _uiState.value.stopwatch
        if (!sw.isRunning) return
        val now = wallClockMs()
        val rawElapsed = sw.accumulatedMs + (monotonicClockMs() - sw.startedMonotonicMs).coerceAtLeast(0L)
        val maxLap = sw.laps.maxOfOrNull { it.totalElapsedMs } ?: 0L
        val elapsed = maxOf(rawElapsed, maxLap)
        val updated = sw.copy(
            isRunning = false,
            accumulatedMs = elapsed,
            currentElapsedMs = elapsed,
            startedMonotonicMs = 0L,
        )
        changeScreen { state ->
            state.copy(stopwatch = updated)
        }
        markStopwatchMutated(updated, now, startedWall = null)
        queueEdit(ClockSyncEvent.SyncStopwatch)
    }

    fun toggleStopwatch() {
        if (_uiState.value.stopwatch.isRunning) pauseStopwatch() else startStopwatch()
    }

    fun recordStopwatchLap(): StopwatchLap? {
        val sw = _uiState.value.stopwatch
        if (!sw.canLap) return null
        val now = wallClockMs()
        val elapsed = (monotonicClockMs() - sw.startedMonotonicMs).coerceAtLeast(0L)
        val rawTotal = sw.accumulatedMs + elapsed
        val previousTotal = sw.laps.firstOrNull()?.totalElapsedMs ?: 0L
        val total = maxOf(rawTotal, previousTotal)
        val lapDuration = (total - previousTotal).coerceAtLeast(0L)
        val lap = StopwatchLap(
            number = sw.laps.size + 1,
            lapDurationMs = lapDuration,
            totalElapsedMs = total,
        )
        val updated = sw.copy(
            currentElapsedMs = total,
            laps = listOf(lap) + sw.laps,
        )
        changeScreen { state ->
            state.copy(stopwatch = updated)
        }
        val startedWall = synchronized(metaLock) { stopwatchStartedWallMs ?: (now - elapsed) }
        markStopwatchMutated(updated, now, startedWall = startedWall)
        queueEdit(ClockSyncEvent.SyncStopwatch)
        return lap
    }

    fun resetStopwatch() {
        val sw = _uiState.value.stopwatch
        if (!sw.isRunning && sw.accumulatedMs == 0L && sw.currentElapsedMs == 0L && sw.laps.isEmpty()) return
        val now = wallClockMs()
        val reset = StopwatchState()
        changeScreen { state ->
            state.copy(stopwatch = reset)
        }
        markStopwatchMutated(reset, now, startedWall = null)
        queueEdit(ClockSyncEvent.SyncStopwatch)
    }

    internal fun openCityOptions(row: CityRow): Boolean {
        val before = _uiState.value
        if (before.screenPage() != row.page || row.index !in row.page.cities.indices) return false
        return _uiState.compareAndSet(before, before.nextScreen(optionsIndex = row.index))
    }

    internal fun closeCityOptions(menu: ClockScreenPage.CityOptions) {
        _uiState.update { before -> if (before.cityOptions == menu) before.nextScreen() else before }
    }

    fun openAddCitySheet(): Long {
        val visit = nextDraftVisit++
        changeScreen { it.copy(cityPickerVisit = visit, citySearchQuery = "") }
        return visit
    }

    fun closeAddCitySheet() {
        changeScreen { it.copy(cityPickerVisit = null, citySearchQuery = "") }
    }

    fun updateCitySearch(query: String) {
        changeScreen { it.copy(citySearchQuery = query) }
    }

    fun addWorldCity(city: String, region: String, timeZoneId: String): WorldCityRecord? {
        val validZone = runCatching { ZoneId.of(timeZoneId) }.getOrNull() ?: return null
        val existing = _uiState.value.worldCities
        if (existing.size >= MAX_WORLD_CITIES || existing.containsCity(city.trim(), validZone.id)) return null
        val record = WorldCityRecord(
            id = "city-${UUID.randomUUID().toString().take(8)}",
            city = city.trim(),
            region = region.trim(),
            timeZoneId = validZone.id,
            sortOrder = existing.size,
        )
        persistence.upsertWorldCity(record)
        synchronized(metaLock) {
            dirtyWorld = true
            pendingDeletedWorldIds.remove(record.id)
            persistSyncMetaLocked()
        }
        changeScreen { state ->
            state.copy(
                worldCities = state.worldCities + record,
                cityPickerVisit = null,
                citySearchQuery = "",
                statusBanner = "Added ${record.city}",
            )
        }
        queueEdit(ClockSyncEvent.AddWorldCity(record.id))
        return record
    }

    fun removeWorldCity(cityId: String): Boolean {
        if (_uiState.value.worldCities.none { it.id == cityId }) return false
        persistence.deleteWorldCity(cityId)
        val shouldSync = synchronized(metaLock) {
            val isRemote = cityId in syncedWorldCityIds || dirtyWorld
            if (isRemote) {
                pendingDeletedWorldIds.add(cityId)
            }
            dirtyWorld = true
            persistSyncMetaLocked()
            isRemote
        }
        changeScreen { state ->
            state.copy(worldCities = state.worldCities.filterNot { it.id == cityId })
        }
        queueEdit(if (shouldSync) ClockSyncEvent.RemoveWorldCity(cityId) else null)
        return true
    }

    fun tick() {
        val latest = latestNotificationEdit
        if (checkedNotificationEdit != latest) {
            mergeNotificationEdits()
            checkedNotificationEdit = latest
        }
        val now = wallClockMs()
        if (_uiState.value.alarms.any { it.timedOutAt(now) }) {
            val zone = zoneProvider()
            val alarms = persistence.loadAlarms().map { settleStaleLoadedAlarm(it, now, zone) }
            changeRows { it.copy(alarms = alarms) }
        }
        val mono = monotonicClockMs()
        var newlyFinishedTimers: List<TimerRecord> = emptyList()
        changeRows { state ->
            val updatedTimers = state.timers.map { it.at(now) }
            newlyFinishedTimers = updatedTimers.filterIndexed { index, timer ->
                timer.status == TimerStatus.RINGING && state.timers[index].status == TimerStatus.RUNNING
            }
            val sw = state.stopwatch
            val updatedSw = if (sw.isRunning) {
                val elapsed = sw.accumulatedMs + (mono - sw.startedMonotonicMs).coerceAtLeast(0L)
                sw.copy(currentElapsedMs = elapsed)
            } else {
                sw
            }
            state.copy(
                timers = updatedTimers,
                stopwatch = updatedSw,
                nowEpochMs = now,
            )
        }
        newlyFinishedTimers.forEach(persistence::upsertTimer)
    }

    internal fun isCurrentRing(shown: RingingAlert): Boolean {
        if (_uiState.value.ringingAlert != shown) return false
        val occurrence = RingingAlert.Occurrence(shown.id, shown.occurrenceMs)
        val current = when (shown.kind) {
            RingingAlert.Kind.ALARM -> persistence.loadAlarms().any(occurrence::matchesAlarm)
            RingingAlert.Kind.TIMER -> persistence.loadTimers().any(occurrence::matchesTimer)
        }
        if (!current) reloadFromPersistence()
        return current
    }

    internal fun respondToRing(shown: RingingAlert?, snooze: Boolean): Boolean {
        if (shown == null || !isCurrentRing(shown)) return false
        return when (shown.kind) {
            RingingAlert.Kind.ALARM -> if (snooze) snoozeAlarm(shown.id) else dismissAlarm(shown.id)
            RingingAlert.Kind.TIMER -> if (snooze) addMinuteToTimer(shown.id) else dismissTimer(shown.id)
        }
    }

    fun clearStatusBanner() {
        _uiState.update { it.copy(statusBanner = null) }
    }

    private fun upsertAlarmInternal(
        original: AlarmRecord?,
        hour: Int,
        minute: Int,
        daysMask: Int,
        label: String,
        ringtoneUri: String?,
        ringtoneTitle: String,
        vibrate: Boolean,
        snoozeMinutes: Int,
    ): AlarmRecord? {
        val id = original?.id ?: "alarm-${UUID.randomUUID().toString().take(8)}"
        val enabled = original?.enabled ?: true
        if (hour !in 0..23 || minute !in 0..59 || daysMask !in 0..127 || snoozeMinutes !in 1..60) {
            _uiState.update { it.copy(statusBanner = "Check the alarm time, repeat days and snooze duration.") }
            return null
        }
        val alarms = _uiState.value.alarms
        if (alarms.size >= MAX_ALARMS && alarms.none { it.id == id }) {
            _uiState.update { it.copy(statusBanner = "Clock holds up to $MAX_ALARMS alarms. Delete one to add another.") }
            return null
        }
        val now = wallClockMs()
        val trigger = if (enabled) {
            AlarmScheduleCalculator.computeNextTriggerEpochMs(
                hour = hour,
                minute = minute,
                daysMask = daysMask,
                afterEpochMs = now,
                zone = zoneProvider(),
            )
        } else {
            0L
        }
        val record = AlarmRecord(
            id = id,
            hour = hour,
            minute = minute,
            daysMask = daysMask,
            label = label,
            ringtoneUri = ringtoneUri,
            ringtoneTitle = ringtoneTitle,
            vibrate = vibrate,
            enabled = enabled,
            snoozeMinutes = snoozeMinutes,
            nextTriggerEpochMs = trigger,
            isRinging = false,
            createdAtMs = now,
        )
        if (!changeAlarm(original, record)) return null
        if (enabled) scheduler.scheduleAlarm(record) else scheduler.cancelAlarm(record.id)
        markAlarmDirty(record.id)
        changeRows { state ->
            val exists = state.alarms.any { it.id == id }
            val nextList = if (exists) {
                state.alarms.map { if (it.id == id) record else it }
            } else {
                state.alarms + record
            }.sortedWith(compareBy<AlarmRecord> { it.hour }.thenBy { it.minute })
            state.copy(alarms = nextList)
        }
        queueEdit(ClockSyncEvent.UpsertAlarm(record.id))
        return record
    }

    internal fun canFollowStopwatch(shown: ClockUiState, keepDevice: Boolean): Boolean {
        val current = uiState.value
        if (keepDevice || agentClient != null || !shown.canBrowseClock(ClockTab.STOPWATCH) ||
            !current.canBrowseClock(ClockTab.STOPWATCH) || current.screenRevision != shown.screenRevision ||
            shown.stopwatch != StopwatchState() || current.stopwatch != StopwatchState()
        ) return false
        return runCatching {
            val saved = persistence.loadMeta(META_STOPWATCH_STATE)
            saved == null || ClockJsonCodec.parseStopwatch(saved)?.status == "reset"
        }.getOrDefault(false)
    }

    private fun queueEdit(event: ClockSyncEvent? = null) {
        pendingEdit.updateAndGet { prior -> PendingEdit(if (prior == null) event else null) }
        if (event != null) onSyncEvent?.invoke(event)
    }

    suspend fun syncWithAgent(): Boolean = syncWithAgent(queued = null)

    internal suspend fun syncWithAgent(initial: ClockRemoteSnapshot?): Boolean {
        if (initial == null) return syncWithAgent()
        val client = agentClient ?: return false
        // Opening a running account stopwatch reuses the verified read. The next regular sync
        // must still reconcile every queued edit and deletion, even after a restart.
        return syncMutex.withLock {
            if (!client.isLive || initial.isFreshClock || initial.version < remoteVersion) return@withLock false
            applyRemoteSnapshotLocked(initial, clearLocalDirty = false) && !worldSyncBlocked
        }
    }

    private suspend fun syncWithAgent(queued: PendingEdit?): Boolean {
        val client = agentClient ?: return false
        if (!client.isLive) {
            _uiState.update { it.copy(agentLive = false, isSyncing = false) }
            return false
        }
        return syncMutex.withLock {
            if (queued != null && pendingEdit.get() !== queued) return@withLock pendingEdit.get() == null
            _uiState.update { it.copy(isSyncing = true, agentLive = true) }
            val remote = client.fetchSnapshot()
            if (remote == null) {
                _uiState.update { it.copy(isSyncing = false, agentLive = client.isLive) }
                return@withLock false
            }
            mergeNotificationEdits()
            val restore = remote.isFreshClock && synchronized(metaLock) {
                syncedAlarmIds.isNotEmpty() || syncedTimerIds.isNotEmpty() || syncedWorldCityIds.isNotEmpty() ||
                    alarmDeletions.history.isNotEmpty() || timerDeletions.history.isNotEmpty() || stopwatchRevision > 0
            }
            if (!restore && !applyRemoteSnapshotLocked(remote, clearLocalDirty = false)) return@withLock false
            val needsPush = restore || hasPendingLocalChangesLocked(remote)
            if (needsPush) {
                val sending = PendingEdit()
                pendingEdit.set(sending)
                val now = wallClockMs()
                val mergedState = _uiState.value
                val remoteAlarmRevById = remote.alarms.associate { it.id to it.revision }
                val remoteTimerRevById = remote.timers.associate { it.id to it.revision }
                val push = synchronized(metaLock) {
                    val v = maxOf(remoteVersion, remote.version) + 1
                    val resolvedAlarmRevs = HashMap(alarmRevisions)
                    for (dirtyId in dirtyAlarmIds) {
                        val localRev = resolvedAlarmRevs[dirtyId] ?: 0
                        val remoteRev = remoteAlarmRevById[dirtyId] ?: 0
                        val bumped = maxOf(localRev, remoteRev + 1)
                        resolvedAlarmRevs[dirtyId] = bumped
                        alarmRevisions[dirtyId] = bumped
                    }
                    val resolvedTimerRevs = HashMap(timerRevisions)
                    for (dirtyId in dirtyTimerIds) {
                        val localRev = resolvedTimerRevs[dirtyId] ?: 0
                        val remoteRev = remoteTimerRevById[dirtyId] ?: 0
                        val bumped = maxOf(localRev, remoteRev + 1)
                        resolvedTimerRevs[dirtyId] = bumped
                        timerRevisions[dirtyId] = bumped
                    }
                    val swPayload = if (dirtyStopwatch) {
                        val remoteSwRev = remote.stopwatch?.revision ?: 0
                        stopwatchRevision = maxOf(stopwatchRevision, remoteSwRev + 1)
                        buildRemoteStopwatchLocked(mergedState.stopwatch, now, stopwatchRevision)
                    } else if (
                        stopwatchRevision > 0 ||
                        mergedState.stopwatch.isRunning ||
                        mergedState.stopwatch.currentElapsedMs > 0L ||
                        mergedState.stopwatch.laps.isNotEmpty()
                    ) {
                        buildRemoteStopwatchLocked(mergedState.stopwatch, now, stopwatchRevision)
                    } else {
                        null
                    }
                    SyncPushBundle(
                        version = v,
                        deletedAlarms = if (restore) alarmDeletions.history else pendingDeletedAlarmIds.toSet(),
                        deletedTimers = if (restore) timerDeletions.history else pendingDeletedTimerIds.toSet(),
                        alarms = mergedState.alarms.filter { it.id in dirtyAlarmIds || it.id !in remoteAlarmRevById },
                        timers = mergedState.timers.filter { it.id in dirtyTimerIds || it.id !in remoteTimerRevById },
                        worldCities = mergedState.worldCities.takeIf { cities ->
                            !worldSyncBlocked && (dirtyWorld || pendingDeletedWorldIds.isNotEmpty() ||
                                cities.any { restore || it.id !in syncedWorldCityIds })
                        },
                        alarmRevs = resolvedAlarmRevs,
                        timerRevs = resolvedTimerRevs,
                        stopwatch = swPayload,
                    )
                }
                val body = ClockJsonCodec.encodeSyncSnapshotBody(
                    version = push.version,
                    alarms = push.alarms,
                    timers = push.timers,
                    worldCities = push.worldCities,
                    worldBaseVersion = remote.version,
                    deletedAlarmIds = push.deletedAlarms,
                    deletedTimerIds = push.deletedTimers,
                    alarmRevisions = push.alarmRevs,
                    timerRevisions = push.timerRevs,
                    nowMs = now,
                    stopwatch = push.stopwatch,
                    sounds = push.alarms.associate { it.id to persistence.loadMeta(alarmSoundKey(it.id)) },
                    snoozes = push.alarms.associate { it.id to persistence.loadMeta(snoozeKey(it.id))?.toLongOrNull() },
                )
                val acked = client.syncSnapshot(body)
                mergeNotificationEdits()
                if (pendingEdit.get() !== sending) {
                    _uiState.update { it.copy(isSyncing = false) }
                    return@withLock false
                }
                if (acked == null || acked.version < push.version || !acked.covers(mergedState) ||
                    (dirtyStopwatch && acked.stopwatch != push.stopwatch)
                ) {
                    _uiState.update { it.copy(isSyncing = false, statusBanner = "Clock couldn't confirm the changes. Check sync and try again.") }
                    return@withLock false
                }
                if (!applyRemoteSnapshotLocked(acked, clearLocalDirty = true)) return@withLock false
                if (!worldSyncBlocked) pendingEdit.compareAndSet(sending, null)
            } else if (!worldSyncBlocked) {
                pendingEdit.set(null)
            }
            _uiState.update { it.copy(isSyncing = false, agentLive = true) }
            !worldSyncBlocked
        }
    }

    private fun ClockRemoteSnapshot.covers(sent: ClockUiState): Boolean {
        val acceptedAlarms = alarms.mapTo(mutableSetOf()) { it.id } + deletedAlarmIds
        val acceptedTimers = timers.mapTo(mutableSetOf()) { it.id } + deletedTimerIds
        return version > 0 && sent.alarms.all { it.id in acceptedAlarms } && sent.timers.all { it.id in acceptedTimers }
    }

    suspend fun pushSyncEvent(event: ClockSyncEvent): Boolean {
        val client = agentClient ?: return false
        if (!client.isLive) return false
        val queued = pendingEdit.get() ?: return true
        if (queued.direct == null) return syncWithAgent(queued)
        if (queued.direct !== event) return false
        var missingAlarmId: String? = null
        var repair: PendingEdit? = null
        val applied = syncMutex.withLock {
            mergeNotificationEdits()
            val sending = PendingEdit()
            if (!pendingEdit.compareAndSet(queued, sending)) return@withLock pendingEdit.get() == null
            val snapshot: ClockRemoteSnapshot? = when (event) {
                is ClockSyncEvent.UpsertAlarm -> {
                    val alarm = _uiState.value.alarms.firstOrNull { it.id == event.alarmId } ?: return@withLock false
                    val isKnownRemote = synchronized(metaLock) { event.alarmId in syncedAlarmIds }
                    if (isKnownRemote) {
                        client.updateAlarm(alarm) { missingAlarmId = alarm.id }
                    } else {
                        client.createAlarm(alarm)
                    }
                }
                is ClockSyncEvent.DeleteAlarm -> client.deleteAlarm(event.alarmId)
                is ClockSyncEvent.SnoozeAlarm -> client.snoozeAlarm(event.alarmId, event.minutes)
                is ClockSyncEvent.DismissAlarm -> client.dismissAlarm(event.alarmId)
                is ClockSyncEvent.CreateTimer -> {
                    val timer = _uiState.value.timers.firstOrNull { it.id == event.timerId } ?: return@withLock false
                    client.createTimer(timer)
                }
                is ClockSyncEvent.UpdateTimer -> client.updateTimer(event.timerId, event.action, event.addMs)
                is ClockSyncEvent.DeleteTimer -> client.deleteTimer(event.timerId)
                is ClockSyncEvent.AddWorldCity -> {
                    val city = _uiState.value.worldCities.firstOrNull { it.id == event.cityId } ?: return@withLock false
                    client.addWorldCity(city)
                }
                is ClockSyncEvent.RemoveWorldCity -> client.removeWorldCity(event.cityId)
                ClockSyncEvent.SyncStopwatch -> {
                    val now = wallClockMs()
                    val sw = _uiState.value.stopwatch
                    val (version, wire) = synchronized(metaLock) {
                        (remoteVersion + 1) to buildRemoteStopwatchLocked(sw, now)
                    }
                    val firstAck = client.syncStopwatch(version, wire) ?: return@withLock false
                    mergeNotificationEdits()
                    if (pendingEdit.get() !== sending || firstAck.version < version) return@withLock false
                    val ackedSw = firstAck.stopwatch ?: return@withLock false
                    if (ackedSw.revision > wire.revision) {
                        val (retryVersion, retryWire) = synchronized(metaLock) {
                            stopwatchRevision = maxOf(stopwatchRevision, ackedSw.revision + 1)
                            stopwatchUpdatedAtMs = now.coerceAtLeast(0L)
                            val bumped = buildRemoteStopwatchLocked(sw, now, stopwatchRevision)
                            persistence.putMeta(META_STOPWATCH_STATE, ClockJsonCodec.encodeStopwatch(bumped))
                            persistSyncMetaLocked()
                            (maxOf(remoteVersion, firstAck.version) + 1) to bumped
                        }
                        client.syncStopwatch(retryVersion, retryWire)?.takeIf {
                            it.version >= retryVersion && it.stopwatch == retryWire
                        }
                    } else {
                        firstAck.takeIf { ackedSw == wire }
                    }
                }
            }
            mergeNotificationEdits()
            if (snapshot == null || pendingEdit.get() !== sending) return@withLock false
            val worldEvent = event is ClockSyncEvent.AddWorldCity || event is ClockSyncEvent.RemoveWorldCity
            if (!applyRemoteSnapshotLocked(snapshot, clearLocalDirty = false, acknowledged = event.takeUnless { worldEvent })) {
                return@withLock false
            }
            if (worldEvent) {
                if (worldSyncBlocked) return@withLock false
                clearEventDirtyFlagsLocked(event)
            }
            if (hasPendingLocalChangesLocked(snapshot)) {
                repair = sending
                return@withLock false
            }
            pendingEdit.compareAndSet(sending, null)
        }
        repair?.let { return syncWithAgent(it) }
        val id = missingAlarmId ?: return applied
        return syncWithAgent() && synchronized(metaLock) { id in syncedAlarmIds && id !in alarmDeletions.history }
    }

    private data class SyncPushBundle(
        val version: Int,
        val deletedAlarms: Set<String>,
        val deletedTimers: Set<String>,
        val alarms: List<AlarmRecord>,
        val timers: List<TimerRecord>,
        val worldCities: List<WorldCityRecord>?,
        val alarmRevs: Map<String, Int>,
        val timerRevs: Map<String, Int>,
        val stopwatch: ClockRemoteStopwatch?,
    )

    private fun hasDirtyDataLocked(): Boolean =
        dirtyAlarmIds.isNotEmpty() || dirtyTimerIds.isNotEmpty() ||
            pendingDeletedAlarmIds.isNotEmpty() || pendingDeletedTimerIds.isNotEmpty() ||
            (!worldSyncBlocked && (pendingDeletedWorldIds.isNotEmpty() || dirtyWorld)) ||
            dirtyStopwatch

    private fun hasPendingLocalChangesLocked(remote: ClockRemoteSnapshot): Boolean {
        val state = _uiState.value
        val remoteAlarmIds = remote.alarms.map { it.id }.toSet()
        val remoteTimerIds = remote.timers.map { it.id }.toSet()
        val remoteDeletedAlarms = remote.deletedAlarmIds.toSet()
        val remoteDeletedTimers = remote.deletedTimerIds.toSet()
        return synchronized(metaLock) {
            hasDirtyDataLocked() ||
                (!worldSyncBlocked && state.worldCities.any { it.id !in syncedWorldCityIds }) ||
                state.alarms.any { it.id !in remoteAlarmIds && it.id !in remoteDeletedAlarms && it.id !in syncedAlarmIds } ||
                state.timers.any { it.id !in remoteTimerIds && it.id !in remoteDeletedTimers && it.id !in syncedTimerIds }
        }
    }

    private fun clearEventDirtyFlagsLocked(event: ClockSyncEvent) {
        synchronized(metaLock) {
            when (event) {
                is ClockSyncEvent.UpsertAlarm -> {
                    dirtyAlarmIds.remove(event.alarmId)
                    syncedAlarmIds.add(event.alarmId)
                }
                is ClockSyncEvent.DeleteAlarm -> {
                    pendingDeletedAlarmIds.remove(event.alarmId)
                    syncedAlarmIds.remove(event.alarmId)
                }
                is ClockSyncEvent.SnoozeAlarm -> {
                    dirtyAlarmIds.remove(event.alarmId)
                    syncedAlarmIds.add(event.alarmId)
                }
                is ClockSyncEvent.DismissAlarm -> {
                    dirtyAlarmIds.remove(event.alarmId)
                    syncedAlarmIds.add(event.alarmId)
                }
                is ClockSyncEvent.CreateTimer -> {
                    dirtyTimerIds.remove(event.timerId)
                    syncedTimerIds.add(event.timerId)
                }
                is ClockSyncEvent.UpdateTimer -> {
                    dirtyTimerIds.remove(event.timerId)
                    syncedTimerIds.add(event.timerId)
                }
                is ClockSyncEvent.DeleteTimer -> {
                    pendingDeletedTimerIds.remove(event.timerId)
                    syncedTimerIds.remove(event.timerId)
                }
                is ClockSyncEvent.AddWorldCity -> {
                    syncedWorldCityIds.add(event.cityId)
                    dirtyWorld = false
                }
                is ClockSyncEvent.RemoveWorldCity -> {
                    pendingDeletedWorldIds.remove(event.cityId)
                    syncedWorldCityIds.remove(event.cityId)
                    dirtyWorld = false
                }
                ClockSyncEvent.SyncStopwatch -> {
                    dirtyStopwatch = false
                }
            }
            persistSyncMetaLocked()
        }
    }

    // spec/app/clock/world.md, "Syncing from the resident agent admits only valid, unique, bounded city lists"
    private fun mergeWorldCities(
        remote: List<ClockRemoteWorldCity>,
        local: List<WorldCityRecord>,
        meta: SyncMetaView,
    ): List<WorldCityRecord>? {
        if (remote.size > MAX_WORLD_CITIES) return null
        val cities = LinkedHashMap<String, WorldCityRecord>()
        for (city in remote.sortedBy { it.order }) {
            if (city.id in meta.pendingDelWorld) continue
            val zone = runCatching { ZoneId.of(city.timeZone) }.getOrNull() ?: return null
            if (cities.values.containsCity(city.city, zone.id)) return null
            cities[city.id] = WorldCityRecord(city.id, city.city, city.region, zone.id, cities.size)
        }
        for (city in local.sortedBy { it.sortOrder }) {
            if (city.id in cities || (city.id in meta.knownWorld && !meta.isWorldDirty)) continue
            if (cities.values.containsCity(city.city, city.timeZoneId)) continue
            if (cities.size == MAX_WORLD_CITIES) return null
            cities[city.id] = city.copy(sortOrder = cities.size)
        }
        return cities.values.toList()
    }

    private fun applyRemoteSnapshotLocked(
        remote: ClockRemoteSnapshot,
        clearLocalDirty: Boolean,
        acknowledged: ClockSyncEvent? = null,
    ): Boolean {
        val now = wallClockMs()
        val mono = monotonicClockMs()
        val zone = zoneProvider()
        val currentState = _uiState.value
        val changedZone = loadedAlarmZone != null && loadedAlarmZone != zone
        val refreshed = when {
            changedZone -> persistence.loadAlarmsInZone(now, zone, scheduler, scheduler::scheduleAlarm)
            currentState.alarms.any { it.enabled && !it.isRinging && it.nextTriggerEpochMs in 1L..now } ->
                persistence.loadAlarms()
            else -> null
        }?.associateBy { it.id }
        val existingAlarmsById = currentState.alarms.associate { it.id to (refreshed?.get(it.id) ?: it) }
        val existingTimersById = currentState.timers.associateBy { it.id }
        val clearWorldDirty = clearLocalDirty && !worldSyncBlocked
        val remoteDeletedAlarms = remote.deletedAlarmIds.toSet()
        val remoteDeletedTimers = remote.deletedTimerIds.toSet()

        val keepMissing = !clearLocalDirty && remote.version <= remoteVersion
        val conflict = synchronized(metaLock) {
            val alarmIds = remote.alarms.mapTo(mutableSetOf()) { it.id }
            val timerIds = remote.timers.mapTo(mutableSetOf()) { it.id }
            val missing = when (acknowledged) {
                is ClockSyncEvent.CreateTimer -> acknowledged.timerId !in timerIds
                is ClockSyncEvent.UpdateTimer -> acknowledged.timerId !in timerIds
                is ClockSyncEvent.UpsertAlarm -> acknowledged.alarmId !in alarmIds
                is ClockSyncEvent.SnoozeAlarm -> remote.alarms.none {
                    it.id == acknowledged.alarmId && it.enabled && it.phase == "snoozed" && (it.snoozeUntilMs ?: 0L) > 0L
                }
                is ClockSyncEvent.DismissAlarm -> remote.alarms.none { it.id == acknowledged.alarmId && it.phase == "idle" }
                is ClockSyncEvent.DeleteTimer -> acknowledged.timerId in timerIds
                is ClockSyncEvent.DeleteAlarm -> acknowledged.alarmId in alarmIds
                else -> clearLocalDirty && (!alarmIds.containsAll(dirtyAlarmIds - remoteDeletedAlarms) ||
                    !timerIds.containsAll(dirtyTimerIds - remoteDeletedTimers))
            }
            alarmIds.addAll(if (keepMissing) existingAlarmsById.keys else existingAlarmsById.keys - syncedAlarmIds)
            timerIds.addAll(if (keepMissing) existingTimersById.keys else existingTimersById.keys - syncedTimerIds)
            alarmIds.addAll(dirtyAlarmIds)
            timerIds.addAll(dirtyTimerIds)
            alarmIds.removeAll(alarmDeletions.history)
            timerIds.removeAll(timerDeletions.history)
            missing || (alarmIds - remoteDeletedAlarms).size > MAX_ALARMS || (timerIds - remoteDeletedTimers).size > MAX_TIMERS
        }
        if (conflict || now !in 0L..MAX_CLOCK_WIRE_MS || remote.timers.any { it.remainingMs > MAX_CLOCK_WIRE_MS - now }) {
            _uiState.update {
                it.copy(isSyncing = false, statusBanner = "Clock couldn't sync all alarms and timers. Changes stay on this device.")
            }
            return false
        }
        if (changedZone) loadedAlarmZone = zone
        if (acknowledged != null) clearEventDirtyFlagsLocked(acknowledged)
        val deletionsChanged = synchronized(metaLock) {
            val alarms = alarmDeletions.reconcile(remote.alarms.mapTo(mutableSetOf()) { it.id }, remoteDeletedAlarms)
            val timers = timerDeletions.reconcile(remote.timers.mapTo(mutableSetOf()) { it.id }, remoteDeletedTimers)
            val clearedAlarms = dirtyAlarmIds.removeAll(remoteDeletedAlarms)
            val clearedTimers = dirtyTimerIds.removeAll(remoteDeletedTimers)
            alarms || timers || clearedAlarms || clearedTimers
        }
        val metaView = synchronized(metaLock) {
            SyncMetaView(
                knownAlarms = syncedAlarmIds.toSet(),
                dirtyAlarms = if (clearLocalDirty) emptySet() else dirtyAlarmIds.toSet(),
                pendingDelAlarms = alarmDeletions.history,
                knownTimers = syncedTimerIds.toSet(),
                dirtyTimers = if (clearLocalDirty) emptySet() else dirtyTimerIds.toSet(),
                pendingDelTimers = timerDeletions.history,
                knownWorld = syncedWorldCityIds.toSet(),
                pendingDelWorld = if (clearWorldDirty) emptySet() else pendingDeletedWorldIds.toSet(),
                isWorldDirty = keepMissing || (!clearWorldDirty && dirtyWorld),
                isStopwatchDirty = !clearLocalDirty && dirtyStopwatch,
                localStopwatchRev = stopwatchRevision,
                localStopwatchUpdatedAtMs = stopwatchUpdatedAtMs,
                localStopwatchStartedWallMs = stopwatchStartedWallMs,
            )
        }
        val knownAlarms = metaView.knownAlarms
        val dirtyAlarms = metaView.dirtyAlarms
        val pendingDelAlarms = metaView.pendingDelAlarms
        val knownTimers = metaView.knownTimers
        val dirtyTimers = metaView.dirtyTimers
        val pendingDelTimers = metaView.pendingDelTimers
        val knownWorld = metaView.knownWorld
        val isStopwatchDirty = metaView.isStopwatchDirty

        val mergedAlarms = LinkedHashMap<String, AlarmRecord>()
        for (remoteAlarm in remote.alarms) {
            if (remoteAlarm.id in pendingDelAlarms || remoteAlarm.id in remoteDeletedAlarms) continue
            val local = existingAlarmsById[remoteAlarm.id]
            val keepEdit = local != null && remoteAlarm.id in dirtyAlarms
            val scheduleKey = alarmScheduleKey(remoteAlarm.id)
            val schedule = if (remoteAlarm.enabled && remoteAlarm.phase == "idle") {
                "${remoteAlarm.revision}:${remoteAlarm.fireAtMs ?: 0L}"
            } else ""
            val prior = if (keepEdit) null else persistence.loadMeta(scheduleKey)
            val sameSchedule = schedule.isNotEmpty() && local != null &&
                local.hour == remoteAlarm.hour && local.minute == remoteAlarm.minute && local.daysMask == remoteAlarm.daysMask &&
                (schedule == prior || (prior == null && local.id in knownAlarms && local.enabled && !local.isRinging &&
                    local.nextTriggerEpochMs > now && local.nextTriggerEpochMs == remoteAlarm.fireAtMs))
            val merged = if (local != null && keepEdit) {
                local
            } else {
                fromRemoteAlarm(remoteAlarm, local, now, zone, sameSchedule)
            }
            val resolved = when {
                local?.isRinging == true && remoteAlarm.phase == "idle" && merged.enabled && !merged.isRinging &&
                    merged.nextTriggerEpochMs == local.nextTriggerEpochMs && merged.nextTriggerEpochMs <= now ->
                    merged.finishOccurrence(now, zone, missed = remoteAlarm.missed)
                merged.timedOutAt(now) -> merged.finishOccurrence(now, zone, missed = true)
                merged.enabled && !merged.isRinging && merged.nextTriggerEpochMs <= 0L ->
                    merged.copy(nextTriggerEpochMs = AlarmScheduleCalculator.computeNextTriggerEpochMs(
                        merged.hour, merged.minute, merged.daysMask, now, zone,
                    ))
                else -> merged
            }
            mergedAlarms[resolved.id] = resolved
            val soundKey = alarmSoundKey(resolved.id)
            if (persistence.loadMeta(soundKey) != remoteAlarm.sound) persistence.putMeta(soundKey, remoteAlarm.sound)
            if (!keepEdit) {
                val snooze = remoteAlarm.snoozeUntilMs?.takeIf {
                    remoteAlarm.phase == "snoozed" && resolved.enabled && !resolved.isRinging && it == resolved.nextTriggerEpochMs
                }
                val key = snoozeKey(resolved.id)
                if (persistence.loadMeta(key)?.toLongOrNull() != snooze) persistence.putMeta(key, snooze?.toString().orEmpty())
            }
            persistence.upsertAlarm(resolved)
            if (!keepEdit && prior.orEmpty() != schedule) persistence.putMeta(scheduleKey, schedule)
            if (!resolved.isRinging) {
                if (local?.isRinging == true ||
                    (!resolved.enabled && (!reconciledDeadlines || local?.enabled != false))
                ) scheduler.cancelAlarm(resolved.id)
                if (resolved.enabled) scheduler.scheduleAlarm(resolved)
            }
        }
        for (local in existingAlarmsById.values) {
            if (local.id in mergedAlarms) continue
            val keepLocal = (keepMissing || local.id !in knownAlarms || local.id in dirtyAlarms) &&
                local.id !in remoteDeletedAlarms && local.id !in pendingDelAlarms
            if (keepLocal) {
                mergedAlarms[local.id] = local
            } else {
                scheduler.cancelAlarm(local.id)
                persistence.deleteAlarm(local.id)
            }
        }

        val mergedTimers = LinkedHashMap<String, TimerRecord>()
        for (remoteTimer in remote.timers) {
            if (remoteTimer.id in pendingDelTimers || remoteTimer.id in remoteDeletedTimers) continue
            val local = existingTimersById[remoteTimer.id]
            val resolved = if (local != null && remoteTimer.id in dirtyTimers) {
                local
            } else {
                fromRemoteTimer(remoteTimer, local, now)
            }
            mergedTimers[resolved.id] = resolved
            persistence.upsertTimer(resolved)
            if (resolved.status != TimerStatus.RINGING) {
                val running = resolved.status == TimerStatus.RUNNING && resolved.endEpochMs > now
                if (local?.status == TimerStatus.RINGING ||
                    (!running && (!reconciledDeadlines || local == null || local.status == TimerStatus.RUNNING))
                ) scheduler.cancelTimer(resolved.id)
                if (running) scheduler.scheduleTimer(resolved)
            }
        }
        for (local in currentState.timers) {
            if (local.id in mergedTimers) continue
            val keepLocal = (keepMissing || local.id !in knownTimers || local.id in dirtyTimers) &&
                local.id !in remoteDeletedTimers && local.id !in pendingDelTimers
            if (keepLocal) {
                mergedTimers[local.id] = local
            } else {
                scheduler.cancelTimer(local.id)
                persistence.deleteTimer(local.id)
            }
        }

        reconciledDeadlines = true
        val mergedCities = mergeWorldCities(remote.world, currentState.worldCities, metaView)
        val reportConflict = mergedCities == null && !worldSyncBlocked
        worldSyncBlocked = mergedCities == null
        if (mergedCities != null && mergedCities != currentState.worldCities) {
            val retained = mergedCities.mapTo(mutableSetOf()) { it.id }
            currentState.worldCities.filterNot { it.id in retained }.forEach { persistence.deleteWorldCity(it.id) }
            mergedCities.forEach(persistence::upsertWorldCity)
        }

        val sortedAlarms = mergedAlarms.values.sortedWith(compareBy<AlarmRecord> { it.hour }.thenBy { it.minute })
        val sortedTimers = mergedTimers.values.sortedByDescending { it.createdAtMs }
        val remoteStopwatch = remote.stopwatch
        val shouldApplyRemoteStopwatch = remoteStopwatch != null && !isStopwatchDirty && (
            clearLocalDirty ||
                metaView.localStopwatchRev == 0 ||
                remoteStopwatch.revision > metaView.localStopwatchRev ||
                (remoteStopwatch.revision == metaView.localStopwatchRev && remoteStopwatch.updatedAtMs >= metaView.localStopwatchUpdatedAtMs)
            )
        val mergedStopwatch = if (shouldApplyRemoteStopwatch) {
            val sameRunningStopwatch = currentState.stopwatch.isRunning &&
                remoteStopwatch.status == "running" &&
                remoteStopwatch.revision == metaView.localStopwatchRev &&
                remoteStopwatch.updatedAtMs == metaView.localStopwatchUpdatedAtMs &&
                remoteStopwatch.startedAtMs == metaView.localStopwatchStartedWallMs &&
                remoteStopwatch.accumulatedMs == currentState.stopwatch.accumulatedMs &&
                remoteStopwatch.laps.size == currentState.stopwatch.laps.size
            if (sameRunningStopwatch) {
                currentState.stopwatch
            } else {
                fromRemoteStopwatch(remoteStopwatch, now, mono)
            }
        } else {
            currentState.stopwatch
        }

        synchronized(metaLock) {
            syncedAlarmIds.clear()
            syncedAlarmIds.addAll(remote.alarms.map { it.id })
            syncedTimerIds.clear()
            syncedTimerIds.addAll(remote.timers.map { it.id })
            if (mergedCities != null) {
                syncedWorldCityIds.clear()
                syncedWorldCityIds.addAll(remote.world.map { it.id })
            }
            remote.alarms.forEach { remoteAlarm ->
                if (!clearLocalDirty && remoteAlarm.id in dirtyAlarmIds) {
                    val localRev = alarmRevisions[remoteAlarm.id] ?: 0
                    alarmRevisions[remoteAlarm.id] = maxOf(localRev, remoteAlarm.revision) + 1
                } else {
                    alarmRevisions[remoteAlarm.id] = remoteAlarm.revision
                }
            }
            remote.timers.forEach { remoteTimer ->
                if (!clearLocalDirty && remoteTimer.id in dirtyTimerIds) {
                    val localRev = timerRevisions[remoteTimer.id] ?: 0
                    timerRevisions[remoteTimer.id] = maxOf(localRev, remoteTimer.revision) + 1
                } else {
                    timerRevisions[remoteTimer.id] = remoteTimer.revision
                }
            }
            if (remoteStopwatch != null) {
                if (!clearLocalDirty && dirtyStopwatch) {
                    stopwatchRevision = maxOf(stopwatchRevision, remoteStopwatch.revision + 1)
                } else if (shouldApplyRemoteStopwatch) {
                    stopwatchRevision = remoteStopwatch.revision
                    stopwatchUpdatedAtMs = remoteStopwatch.updatedAtMs
                    stopwatchStartedWallMs = if (remoteStopwatch.status == "running") remoteStopwatch.startedAtMs else null
                    persistence.putMeta(META_STOPWATCH_STATE, ClockJsonCodec.encodeStopwatch(remoteStopwatch))
                }
            }
            val changed = remote.version > remoteVersion || syncedAlarmIds != knownAlarms ||
                syncedTimerIds != knownTimers || syncedWorldCityIds != knownWorld
            remoteVersion = maxOf(remoteVersion, remote.version)
            if (clearLocalDirty) {
                dirtyAlarmIds.clear()
                dirtyTimerIds.clear()
                dirtyStopwatch = false
            }
            if (clearWorldDirty && mergedCities != null) {
                pendingDeletedWorldIds.clear()
                dirtyWorld = false
            }
            if (changed || clearLocalDirty || deletionsChanged) persistSyncMetaLocked()
        }

        changeRows { state ->
            state.copy(
                alarms = sortedAlarms,
                timers = sortedTimers,
                stopwatch = mergedStopwatch,
                worldCities = mergedCities ?: state.worldCities,
                statusBanner = if (reportConflict) {
                    "World Clock couldn't sync. Check for duplicate cities, invalid time zones or more than $MAX_WORLD_CITIES cities."
                } else state.statusBanner,
                nowEpochMs = now,
            )
        }
        return true
    }

    // spec/app/clock/alarms.md, "An alarm waiting to ring moves to its wall time in the phone's new time zone"
    private fun fromRemoteAlarm(
        remote: ClockRemoteAlarm,
        existingLocal: AlarmRecord?,
        now: Long,
        zone: ZoneId,
        sameSchedule: Boolean,
    ): AlarmRecord {
        val kept = existingLocal?.takeIf { sameSchedule }
        val ringing = kept?.isRinging ?: (remote.enabled && remote.phase == "ringing")
        val nextTrigger = when {
            kept != null -> kept.nextTriggerEpochMs
            !remote.enabled -> 0L
            remote.phase == "snoozed" && remote.snoozeUntilMs != null && remote.snoozeUntilMs > 0L -> remote.snoozeUntilMs
            remote.fireAtMs != null && remote.fireAtMs > 0L && (
                ringing || remote.fireAtMs <= now || AlarmScheduleCalculator.matchesWall(
                    remote.hour, remote.minute, remote.daysMask, remote.fireAtMs, zone,
                )
            ) -> remote.fireAtMs
            ringing -> remote.updatedAtMs.takeIf { it > 0L } ?: now
            else -> AlarmScheduleCalculator.computeNextTriggerEpochMs(remote.hour, remote.minute, remote.daysMask, now, zone)
        }
        return AlarmRecord(
            id = remote.id,
            hour = remote.hour,
            minute = remote.minute,
            daysMask = remote.daysMask,
            label = remote.label,
            ringtoneUri = existingLocal?.ringtoneUri,
            ringtoneTitle = existingLocal?.ringtoneTitle ?: "Default alarm",
            vibrate = remote.vibrate,
            enabled = kept?.enabled ?: remote.enabled,
            missed = kept?.missed ?: (remote.missed && !ringing),
            snoozeMinutes = remote.snoozeMinutes,
            nextTriggerEpochMs = nextTrigger,
            isRinging = ringing,
            createdAtMs = existingLocal?.createdAtMs?.takeIf { it > 0L }
                ?: remote.updatedAtMs.takeIf { it > 0L }
                ?: now,
        )
    }

    // spec/app/clock/timers.md, "Story: Run multiple countdown timers"
    private fun fromRemoteTimer(remote: ClockRemoteTimer, existingLocal: TimerRecord?, now: Long): TimerRecord {
        val createdAtMs = existingLocal?.createdAtMs ?: remote.updatedAtMs.takeIf { it > 0L } ?: now
        val status = when (remote.status) {
            "running" -> TimerStatus.RUNNING
            "paused" -> TimerStatus.PAUSED
            "ringing" -> TimerStatus.RINGING
            else -> TimerStatus.IDLE
        }
        return when (status) {
            TimerStatus.RUNNING -> {
                val endAt = remote.endAtMs ?: (now + remote.remainingMs)
                TimerRecord(
                    id = remote.id,
                    label = remote.label,
                    durationMs = remote.durationMs,
                    remainingMs = remote.remainingMs,
                    endEpochMs = endAt,
                    status = TimerStatus.RUNNING,
                    createdAtMs = createdAtMs,
                ).at(now)
            }
            TimerStatus.PAUSED -> TimerRecord(
                id = remote.id,
                label = remote.label,
                durationMs = remote.durationMs,
                remainingMs = remote.remainingMs,
                endEpochMs = 0L,
                status = TimerStatus.PAUSED,
                createdAtMs = createdAtMs,
            )
            TimerStatus.RINGING -> TimerRecord(
                id = remote.id,
                label = remote.label,
                durationMs = remote.durationMs,
                remainingMs = 0L,
                endEpochMs = remote.ringStartedAtMs?.takeIf { it > 0L }
                    ?: remote.endAtMs?.takeIf { it > 0L }
                    ?: remote.updatedAtMs.takeIf { it > 0L }
                    ?: now,
                status = TimerStatus.RINGING,
                createdAtMs = createdAtMs,
            )
            TimerStatus.IDLE -> TimerRecord(
                id = remote.id,
                label = remote.label,
                durationMs = remote.durationMs,
                remainingMs = remote.durationMs,
                endEpochMs = 0L,
                status = TimerStatus.IDLE,
                createdAtMs = createdAtMs,
            )
        }
    }

    private fun fromRemoteStopwatch(
        remote: ClockRemoteStopwatch,
        now: Long,
        mono: Long,
    ): StopwatchState {
        if (remote.status == "reset") return StopwatchState()
        val lapsDesc = remote.laps
            .sortedByDescending { it.number }
            .map { lap ->
                StopwatchLap(
                    number = lap.number,
                    lapDurationMs = lap.splitMs,
                    totalElapsedMs = lap.totalMs,
                )
            }
        val acc = remote.accumulatedMs.coerceAtLeast(0L)
        return if (remote.status == "running") {
            val startedWall = remote.startedAtMs ?: now
            val delta = (now - startedWall).coerceAtLeast(0L)
            StopwatchState(
                isRunning = true,
                accumulatedMs = acc,
                startedMonotonicMs = mono - delta,
                currentElapsedMs = acc + delta,
                laps = lapsDesc,
            )
        } else {
            val maxLap = lapsDesc.maxOfOrNull { it.totalElapsedMs } ?: 0L
            val settled = maxOf(acc, maxLap)
            StopwatchState(
                isRunning = false,
                accumulatedMs = settled,
                startedMonotonicMs = 0L,
                currentElapsedMs = settled,
                laps = lapsDesc,
            )
        }
    }

    private fun buildRemoteStopwatchLocked(
        sw: StopwatchState,
        now: Long,
        revisionOverride: Int? = null,
    ): ClockRemoteStopwatch {
        val rev = (revisionOverride ?: stopwatchRevision).coerceAtLeast(0)
        val updated = if (stopwatchUpdatedAtMs > 0L) stopwatchUpdatedAtMs else now.coerceAtLeast(0L)
        val sortedLaps = sw.laps.sortedBy { it.number }.take(ClockJsonCodec.MAX_STOPWATCH_LAPS)
        val wireLaps = ArrayList<ClockRemoteStopwatchLap>(sortedLaps.size)
        var prevTotal = 0L
        sortedLaps.forEachIndexed { idx, lap ->
            val total = maxOf(lap.totalElapsedMs.coerceAtLeast(0L), prevTotal)
            val split = (total - prevTotal).coerceAtLeast(0L)
            wireLaps += ClockRemoteStopwatchLap(number = idx + 1, totalMs = total, splitMs = split)
            prevTotal = total
        }
        if (sw.isRunning) {
            val monoDelta = (monotonicClockMs() - sw.startedMonotonicMs).coerceAtLeast(0L)
            val startedWall = (stopwatchStartedWallMs ?: (now - monoDelta)).coerceAtLeast(0L)
            return ClockRemoteStopwatch(
                status = "running",
                startedAtMs = startedWall,
                accumulatedMs = sw.accumulatedMs.coerceAtLeast(0L),
                laps = wireLaps,
                revision = rev,
                updatedAtMs = updated,
            )
        }
        val maxLap = wireLaps.lastOrNull()?.totalMs ?: 0L
        if (sw.accumulatedMs > 0L || sw.currentElapsedMs > 0L || wireLaps.isNotEmpty()) {
            val acc = maxOf(sw.accumulatedMs, sw.currentElapsedMs, maxLap).coerceAtLeast(0L)
            return ClockRemoteStopwatch(
                status = "paused",
                startedAtMs = null,
                accumulatedMs = acc,
                laps = wireLaps,
                revision = rev,
                updatedAtMs = updated,
            )
        }
        return ClockRemoteStopwatch(
            status = "reset",
            startedAtMs = null,
            accumulatedMs = 0L,
            laps = emptyList(),
            revision = rev,
            updatedAtMs = updated,
        )
    }

    private fun markStopwatchMutated(
        sw: StopwatchState,
        now: Long,
        startedWall: Long?,
    ) {
        synchronized(metaLock) {
            stopwatchRevision += 1
            stopwatchUpdatedAtMs = now.coerceAtLeast(0L)
            stopwatchStartedWallMs = if (sw.isRunning) (startedWall ?: now).coerceAtLeast(0L) else null
            dirtyStopwatch = true
            persistence.putMeta(
                META_STOPWATCH_STATE,
                ClockJsonCodec.encodeStopwatch(buildRemoteStopwatchLocked(sw, now)),
            )
            persistSyncMetaLocked()
        }
    }

    private data class SyncMetaView(
        val knownAlarms: Set<String>,
        val dirtyAlarms: Set<String>,
        val pendingDelAlarms: Set<String>,
        val knownTimers: Set<String>,
        val dirtyTimers: Set<String>,
        val pendingDelTimers: Set<String>,
        val knownWorld: Set<String>,
        val pendingDelWorld: Set<String>,
        val isWorldDirty: Boolean,
        val isStopwatchDirty: Boolean,
        val localStopwatchRev: Int,
        val localStopwatchUpdatedAtMs: Long,
        val localStopwatchStartedWallMs: Long?,
    )

    private fun markAlarmDirty(alarmId: String) {
        synchronized(metaLock) {
            mergeNotificationEdits()
            dirtyAlarmIds.add(alarmId)
            if (pendingDeletedAlarmIds.remove(alarmId)) {
                persistence.putMeta(META_DEL_ALARMS, ClockJsonCodec.encodeStringSet(pendingDeletedAlarmIds))
            }
            alarmRevisions[alarmId] = (alarmRevisions[alarmId] ?: 0) + 1
            persistence.putMeta(META_DIRTY_ALARMS, ClockJsonCodec.encodeStringSet(dirtyAlarmIds))
        }
    }

    private fun markAlarmDeleted(alarmId: String): Boolean {
        return synchronized(metaLock) {
            val wasDirty = dirtyAlarmIds.remove(alarmId)
            val isRemote = alarmId in syncedAlarmIds || wasDirty
            alarmDeletions.remember(alarmId, isRemote)
            persistSyncMetaLocked()
            isRemote
        }
    }

    private fun markTimerDirty(timerId: String) {
        synchronized(metaLock) {
            mergeNotificationEdits()
            dirtyTimerIds.add(timerId)
            if (pendingDeletedTimerIds.remove(timerId)) {
                persistence.putMeta(META_DEL_TIMERS, ClockJsonCodec.encodeStringSet(pendingDeletedTimerIds))
            }
            timerRevisions[timerId] = (timerRevisions[timerId] ?: 0) + 1
            persistence.putMeta(META_DIRTY_TIMERS, ClockJsonCodec.encodeStringSet(dirtyTimerIds))
        }
    }

    private fun markTimerDeleted(timerId: String): Boolean {
        return synchronized(metaLock) {
            val wasDirty = dirtyTimerIds.remove(timerId)
            val isRemote = timerId in syncedTimerIds || wasDirty
            timerDeletions.remember(timerId, isRemote)
            persistSyncMetaLocked()
            isRemote
        }
    }

    private fun persistSyncMetaLocked() {
        mergeNotificationEdits()
        persistence.putMeta(META_SYNCED_ALARMS, ClockJsonCodec.encodeStringSet(syncedAlarmIds))
        persistence.putMeta(META_SYNCED_TIMERS, ClockJsonCodec.encodeStringSet(syncedTimerIds))
        persistence.putMeta(META_SYNCED_WORLD, ClockJsonCodec.encodeStringSet(syncedWorldCityIds))
        persistence.putMeta(META_DIRTY_ALARMS, ClockJsonCodec.encodeStringSet(dirtyAlarmIds))
        persistence.putMeta(META_DIRTY_TIMERS, ClockJsonCodec.encodeStringSet(dirtyTimerIds))
        persistence.putMeta(META_ALARM_HISTORY, ClockJsonCodec.encodeStringSet(alarmDeletions.history))
        persistence.putMeta(META_TIMER_HISTORY, ClockJsonCodec.encodeStringSet(timerDeletions.history))
        persistence.putMeta(META_DEL_ALARMS, ClockJsonCodec.encodeStringSet(pendingDeletedAlarmIds))
        persistence.putMeta(META_DEL_TIMERS, ClockJsonCodec.encodeStringSet(pendingDeletedTimerIds))
        persistence.putMeta(META_DEL_WORLD, ClockJsonCodec.encodeStringSet(pendingDeletedWorldIds))
        persistence.putMeta(META_DIRTY_WORLD, if (dirtyWorld) "1" else "0")
        persistence.putMeta(META_DIRTY_STOPWATCH, if (dirtyStopwatch) "1" else "0")
        persistence.putMeta(META_REMOTE_VERSION, remoteVersion.toString())
    }

    companion object {
        const val MAX_RINGING_AGE_MS = 600_000L
        private const val META_SYNCED_ALARMS = "clock_synced_alarms"
        private const val META_SYNCED_TIMERS = "clock_synced_timers"
        private const val META_SYNCED_WORLD = "clock_synced_world"
        private const val META_DIRTY_ALARMS = "clock_dirty_alarms"
        private const val META_DIRTY_TIMERS = "clock_dirty_timers"
        private const val META_ALARM_HISTORY = "clock_alarm_history"
        private const val META_TIMER_HISTORY = "clock_timer_history"
        private const val META_DEL_ALARMS = "clock_del_alarms"
        private const val META_DEL_TIMERS = "clock_del_timers"
        private const val META_DEL_WORLD = "clock_del_world"
        private const val META_DIRTY_WORLD = "clock_dirty_world"
        private const val META_DIRTY_STOPWATCH = "clock_dirty_stopwatch"
        private const val META_STOPWATCH_STATE = "clock_stopwatch_state"
        private const val META_REMOTE_VERSION = "clock_remote_version"
        private const val META_SELECTED_TAB = "clock_selected_tab"
        private const val META_NOTIFICATION_EDIT = "clock_notification_edit"
        @Volatile private var latestNotificationEdit: String? = null

        internal fun hasAccountItems(
            tab: ClockTab,
            stored: ClockAccountStorageSnapshot?,
            snapshot: ClockRemoteSnapshot?,
        ): Boolean {
            fun pending(key: String) = ClockJsonCodec.decodeStringSet(stored?.meta?.get(key))
            // Mirror the sync rules without opening the owner's writable database.
            val version = stored?.meta?.get(META_REMOTE_VERSION)?.toIntOrNull() ?: 0
            val keepMissing = snapshot == null || snapshot.version <= version
            fun deletions(history: String, outstanding: String) =
                ClockDeletions(stored?.meta?.get(history), stored?.meta?.get(outstanding)).history
            fun absent(synced: String, dirty: String) =
                if (keepMissing) emptySet() else pending(synced) - pending(dirty)
            return when (tab) {
                ClockTab.ALARMS -> {
                    val removed = deletions(META_ALARM_HISTORY, META_DEL_ALARMS) + snapshot?.deletedAlarmIds.orEmpty()
                    val synced = absent(META_SYNCED_ALARMS, META_DIRTY_ALARMS)
                    snapshot?.alarms?.any { it.id !in removed } == true ||
                        stored?.alarmIds?.any { it !in removed && it !in synced } == true
                }
                ClockTab.TIMER -> {
                    val removed = deletions(META_TIMER_HISTORY, META_DEL_TIMERS) + snapshot?.deletedTimerIds.orEmpty()
                    val synced = absent(META_SYNCED_TIMERS, META_DIRTY_TIMERS)
                    snapshot?.timers?.any { it.id !in removed } == true ||
                        stored?.timerIds?.any { it !in removed && it !in synced } == true
                }
                ClockTab.WORLD -> stored?.worldCityIds?.isNotEmpty() == true || snapshot?.let { remote ->
                    val removed = pending(META_DEL_WORLD)
                    remote.world.any { it.id !in removed }
                } == true
                ClockTab.STOPWATCH -> listOfNotNull(
                    ClockJsonCodec.parseStopwatch(stored?.meta?.get(META_STOPWATCH_STATE)),
                    snapshot?.stopwatch,
                ).any { it.status == "running" || it.accumulatedMs > 0L || it.laps.isNotEmpty() }
            }
        }

        internal suspend fun discoverAccountItems(
            tab: ClockTab,
            hasResident: Boolean,
            fetchRemoteSnapshot: suspend () -> ClockRemoteSnapshot?,
            readStoredAccount: suspend () -> ClockAccountStorageSnapshot?,
            onRunningStopwatch: (ClockRemoteSnapshot) -> Unit = {},
        ): Boolean {
            val snapshot = if (hasResident) {
                try {
                    fetchRemoteSnapshot() ?: return true
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    return true
                }
            } else {
                null
            }
            val stored = try {
                readStoredAccount()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return true
            }
            if (tab == ClockTab.STOPWATCH && snapshot != null && confirmedRunning(stored, snapshot)) {
                onRunningStopwatch(snapshot)
            }
            return hasAccountItems(tab, stored, snapshot)
        }

        private fun confirmedRunning(stored: ClockAccountStorageSnapshot?, snapshot: ClockRemoteSnapshot): Boolean {
            val watch = snapshot.stopwatch ?: return false
            val started = watch.startedAtMs ?: return false
            if (watch.status != "running" || started !in 1L..System.currentTimeMillis()) return false
            val meta = stored?.meta ?: return true
            if (meta[META_DIRTY_STOPWATCH] == "1" || snapshot.version < (meta[META_REMOTE_VERSION]?.toIntOrNull() ?: 0)) return false
            val raw = meta[META_STOPWATCH_STATE] ?: return true
            val local = ClockJsonCodec.parseStopwatch(raw) ?: return false
            return watch == local || watch.revision > local.revision ||
                (watch.revision == local.revision && watch.updatedAtMs > local.updatedAtMs)
        }
    }
}

object ClockContextBuilder {
    fun fromState(state: ClockUiState): ForegroundContextSnapshot {
        val ringing = state.ringingAlert
        val activeAlarmCount = state.alarms.count { it.enabled }
        val runningTimerCount = state.timers.count { it.status == TimerStatus.RUNNING }
        return when {
            ringing != null -> ForegroundContextSnapshot(
                view = "clock",
                route = "alpha://clock/ringing",
                screen = "ringing_alert",
                sensitive = true,
            )
            state.alarmDraft != null -> ForegroundContextSnapshot(
                view = "clock",
                route = "alpha://clock/alarm-editor",
                screen = "alarm_editor",
                summary = "Editing alarm",
                sensitive = false,
            )
            else -> ForegroundContextSnapshot(
                view = "clock",
                route = "alpha://clock/${state.selectedTab.name.lowercase(Locale.ROOT)}",
                screen = state.selectedTab.name.lowercase(Locale.ROOT),
                summary = buildString {
                    append(if (activeAlarmCount == 1) "1 active alarm" else "$activeAlarmCount active alarms")
                    if (runningTimerCount > 0) {
                        append(if (runningTimerCount == 1) ", 1 running timer" else ", $runningTimerCount running timers")
                    }
                },
                sensitive = false,
                metadata = mapOf(
                    "tab" to state.selectedTab.name.lowercase(Locale.ROOT),
                    "activeAlarms" to activeAlarmCount.toString(),
                    "runningTimers" to runningTimerCount.toString(),
                    "stopwatchRunning" to state.stopwatch.isRunning.toString(),
                    "worldCities" to state.worldCities.size.toString(),
                ),
            )
        }
    }
}

object ClockAgentOpenHandler {
    fun apply(
        current: ClockStore,
        verified: VerifiedAgentOpen,
        openTarget: () -> ClockStore? = { current },
    ): Boolean {
        fun refuse(): Boolean {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        val target = verified.parseTarget()
        val shown = current.uiState.value
        if (target == null || !target.isClockRoute() || shown.hasOpenEditor) {
            return refuse()
        }
        val segment = target.firstSegment()?.lowercase(Locale.ROOT)
        val effectiveRoute = if (segment.isNullOrEmpty()) {
            (
                target.query("tab", "clockTab", "section", "view")
                    ?: target.payloadString("tab", "clockTab", "section")
                )?.lowercase(Locale.ROOT)
        } else {
            segment
        }
        val tab = when (effectiveRoute) {
            null, "", "clock", "alarms", "alarm", "new_alarm", "set_alarm" -> ClockTab.ALARMS
            "timer", "timers" -> ClockTab.TIMER
            "stopwatch" -> ClockTab.STOPWATCH
            "world", "world_clock" -> ClockTab.WORLD
            else -> return refuse()
        }
        val newAlarm = effectiveRoute == "new_alarm" || effectiveRoute == "set_alarm"
        val hour = if (newAlarm) target.queryOrPayload("hour")?.let {
            it.toIntOrNull()?.takeIf { value -> value in 0..23 } ?: return refuse()
        } else null
        val minute = if (newAlarm) target.queryOrPayload("minute")?.let {
            it.toIntOrNull()?.takeIf { value -> value in 0..59 } ?: return refuse()
        } else null
        if (minute != null && hour == null) return refuse()
        val seconds = if (tab == ClockTab.TIMER) target.queryOrPayload("seconds", "length")?.let {
            it.toLongOrNull()?.takeIf { value -> value in 1..86_400L } ?: return refuse()
        } else null
        val action = target.queryOrPayload("action", "op")?.lowercase(Locale.ROOT)
        if (tab == ClockTab.STOPWATCH && action != null &&
            action !in setOf("start", "resume", "stop", "pause", "lap", "reset")
        ) return refuse()
        var city: WorldClockCatalog.CitySpec? = null
        if (tab == ClockTab.WORLD) {
            val fields = target.payloadJson?.takeIf(String::isNotBlank)?.let {
                (ClockJsonParser.parse(it) as? CJsonValue.Obj)?.entries ?: return refuse()
            }
            for (key in listOf("city", "q")) {
                val payload = fields?.get(key)?.let { (it as? CJsonValue.Str)?.value ?: return refuse() }
                for (raw in listOfNotNull(target.queryParams[key], payload)) {
                    val query = raw.trim()
                    val candidate = if (key == "q") {
                        WorldClockCatalog.search(query).singleOrNull()
                    } else {
                        WorldClockCatalog.allCities.singleOrNull {
                            it.city.equals(query, ignoreCase = true) || it.timeZoneId.equals(query, ignoreCase = true)
                        }
                    }
                    if (candidate == null || (city != null && city != candidate)) return refuse()
                    city = candidate
                }
            }
        }
        val label = target.queryOrPayload("label", "message").orEmpty()
        val store = openTarget()
        if (store == null) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
            return false
        }
        when (tab) {
            ClockTab.ALARMS -> if (newAlarm) {
                if (hour == null) {
                    store.selectTab(tab)
                    store.openNewAlarmDraft()
                } else {
                    store.createAlarmDirectly(hour = hour, minute = minute ?: 0, label = label) ?: return refuse()
                }
            } else store.selectTab(tab)
            ClockTab.TIMER -> if (seconds == null) {
                store.selectTab(tab)
            } else {
                store.createAndStartTimer(seconds * 1000L, label) ?: return refuse()
            }
            ClockTab.STOPWATCH -> {
                when (action) {
                    "start", "resume" -> store.startStopwatch()
                    "stop", "pause" -> store.pauseStopwatch()
                    "lap" -> store.recordStopwatchLap() ?: return refuse()
                    "reset" -> store.resetStopwatch()
                }
                store.selectTab(tab)
            }
            ClockTab.WORLD -> {
                city?.let { store.addWorldCity(it.city, it.region, it.timeZoneId) ?: return refuse() }
                store.selectTab(tab)
            }
        }
        val resultJson = """{"view":"clock","route":"${BinderJsonCodec.escape(verified.uri)}"}"""
        verified.reply(true, resultJson, null)
        return true
    }
}

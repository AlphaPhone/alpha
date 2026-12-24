package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.nativeapp.common.ipc.CalendarReminderRequest
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.CalendarSnoozeRequest
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.PublicWebLink
import ai.alphacompute.nativeapp.common.ipc.SelectedObjectContext
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

private const val RELOAD_SAVED_EVENT = "Saved, but the event could not be reloaded. Refresh Calendar."

enum class CalendarViewMode(val label: String) {
    MONTH("Month"),
    AGENDA("Schedule"),
    DAY("Day"),
}

enum class CalendarSource(val label: String) {
    DEVICE("Device"),
    AGENT("Alpha"),
    GOOGLE_CLOUD("Google"),
}

enum class CalendarDataSource {
    PERMISSION_REQUIRED,
    READY,
}

data class CalendarOrigin(val provider: String, val side: String, val connectorAccountId: String)

data class CalendarAccount(
    val id: String,
    val displayName: String,
    val accountName: String,
    val source: CalendarSource,
    val writable: Boolean,
    val isPrimary: Boolean = false,
    val grantId: String? = null,
    val origin: CalendarOrigin? = null,
    val detailsVisible: Boolean = true,
) {
    val selectionKey: String = listOf(
        source.name, id, grantId.orEmpty(),
        if (grantId.isNullOrBlank()) accountName.trim().lowercase(Locale.ROOT) else "",
        origin?.provider.orEmpty(), origin?.side.orEmpty(), origin?.connectorAccountId.orEmpty(),
    ).joinToString("") { "${it.length}:$it" }

    internal val pickerName: String
        get() = displayName.trim().ifEmpty { accountName.trim().ifEmpty { source.label } }

    internal val destinationLabel: String
        get() = listOf(source.label, displayName, accountName).filter { it.isNotBlank() }.distinct().joinToString(" · ")
}

internal fun dedupeCalendars(calendars: List<CalendarAccount>): List<CalendarAccount> {
    val merged = linkedMapOf<String, CalendarAccount>()
    for (calendar in calendars) {
        val existing = merged[calendar.selectionKey]
        merged[calendar.selectionKey] = when {
            existing == null -> calendar
            !existing.detailsVisible || !calendar.detailsVisible -> existing.copy(writable = false, detailsVisible = false)
            existing.writable != calendar.writable && (calendar.origin != null || calendar.source == CalendarSource.DEVICE) ->
                existing.copy(writable = false)
            existing.writable != calendar.writable -> if (calendar.writable) calendar else existing
            calendar.isPrimary && !existing.isPrimary -> calendar
            else -> existing
        }
    }
    val scoped = merged.values.filter { it.source == CalendarSource.DEVICE || !it.grantId.isNullOrBlank() }
    val counts = scoped.groupingBy { Triple(it.source, it.id, it.grantId) }.eachCount()
    return merged.values.map {
        if (it.writable && (counts[Triple(it.source, it.id, it.grantId)] ?: 0) > 1) it.copy(writable = false) else it
    }
}

internal fun formatCalendarPickerLabel(calendar: CalendarAccount, calendars: List<CalendarAccount>): String {
    val name = calendar.pickerName
    val duplicates = calendars.filter { it.pickerName.equals(name, ignoreCase = true) }
    if (duplicates.size < 2) return name
    val account = calendar.accountName.trim()
    val detail = account.takeIf { it.isNotEmpty() && !it.equals(name, ignoreCase = true) } ?: calendar.source.label
    val sameAccount = duplicates.filter { it.accountName.trim().equals(account, ignoreCase = true) }
    if (sameAccount.size < 2) return "$name ($detail)"
    val position = sameAccount.indexOfFirst { it.selectionKey == calendar.selectionKey } + 1
    val scope = listOf(detail, calendar.source.label).distinct().joinToString(" · ")
    return "$name ($scope $position)"
}

// spec/app/calendar/index.md, "Story: See reminders among my events"
sealed interface CalendarEntry {
    val id: String
    val title: String
}

// spec/app/calendar/reminderReopen.md, "The review holds one complete selection and one attempt"
data class CalendarReopen(
    val item: CalendarReminder,
    val dueAtMs: Long,
    val zone: ZoneId,
    val sending: Boolean = false,
)

// spec/app/reminders/alerts.md, "Snoozing the selected reminder in Calendar reserves one attempt and re-arms only after that exact item revision was saved"
class CalendarSnooze(val item: CalendarReminder, val untilMs: Long)

// spec/app/calendar/index.md, "Only the owner can complete or reschedule a selected reminder"
data class ReminderChange(
    val item: CalendarReminder,
    val zone: ZoneId,
    val target: Long? = null,
    val undo: CalendarReminderRequest.Receipt? = null,
    val sending: Boolean = false,
    val error: String? = null,
) {
    fun chosen(date: String, time: String): Long? = runCatching {
        require(date.length == 10 && time.length == 5)
        val local = LocalDateTime.parse("${date}T$time")
        require(local.year in 1970..9999 && zone.rules.getValidOffsets(local).size == 1)
        local.atZone(zone).toInstant().toEpochMilli()
    }.getOrNull()

    fun future(ms: Long, now: Long) = ms != item.dueAt(zone) && ms in 1L..253402300799999L &&
        ms % 60_000L == 0L && ms - (item.alertMinutes ?: 0) * 60_000L > now &&
        zone.rules.getValidOffsets(Instant.ofEpochMilli(ms).atZone(zone).toLocalDateTime()).size == 1
}

data class CalendarReminderCompletion(
    val dueAtMs: Long,
    val completedAtMs: Long,
    val skippedDates: Int = 0,
)

data class CalendarReminder(
    override val id: String,
    override val title: String,
    val dueDate: LocalDate,
    val dueMinute: Int?,
    val completedAtMs: Long? = null,
    val alertMinutes: Int? = null,
    val recurrence: String? = null,
    val history: List<CalendarReminderCompletion> = emptyList(),
    val revision: Long = 0L,
    val snoozedUntilMs: Long? = null,
) : CalendarEntry {
    // spec/app/reminders/index.md, "A dated reminder with no time comes due at nine in the morning of its date"
    internal val minute: Int get() = dueMinute ?: 540

    internal val canSnooze: Boolean
        get() = completedAtMs == null && alertMinutes != null && alertMinutes in 0..1440 &&
            revision in 1L until Int.MAX_VALUE.toLong() && CalendarSnoozeRequest.supports(id)

    internal val offersChange: Boolean
        get() = (completedAtMs == null || canReopen) && revision in 1L until Int.MAX_VALUE.toLong() &&
            CalendarSnoozeRequest.supports(id) && recurrence != null

    internal val canReopen: Boolean
        get() = completedAtMs != null && recurrence == "none" && revision > 0

    internal fun status(today: LocalDate, nowMinute: Int, zone: ZoneId): String {
        if (completedAtMs != null) return "Completed"
        val now = today.atStartOfDay().plusMinutes(nowMinute.toLong()).atZone(zone).toInstant().toEpochMilli()
        if (snoozedUntilMs != null && snoozedUntilMs > now) return "Snoozed"
        return if (dueDate < today || (dueDate == today && dueMinute != null && dueMinute < nowMinute)) {
            "Overdue"
        } else "Scheduled"
    }

    internal fun coversHour(day: LocalDate, hour: Int): Boolean =
        dueDate == day && minute < (hour + 1) * 60 && minute + 50 > hour * 60

    internal fun dueAt(zone: ZoneId): Long =
        dueDate.atStartOfDay().plusMinutes(minute.toLong()).atZone(zone).toInstant().toEpochMilli()

    internal fun completions(zone: ZoneId): List<CalendarReminderCompletion> {
        val done = completedAtMs ?: return history
        return if (history.any { it.completedAtMs == done }) history
            else history.takeLast(31) + CalendarReminderCompletion(dueAt(zone), done)
    }
}

internal fun CalendarEntry.start(zone: ZoneId): Long = when (this) {
    is CalendarEvent -> startEpochMs
    is CalendarReminder -> dueAt(zone)
}

data class CalendarEvent(
    override val id: String,
    val eventId: String,
    val calendarId: String,
    val calendarName: String,
    val source: CalendarSource,
    override val title: String,
    val description: String = "",
    val location: String = "",
    val startEpochMs: Long,
    val endEpochMs: Long,
    val isAllDay: Boolean = false,
    val recurrenceRule: String? = null,
    val editable: Boolean = true,
    val providerVersion: String? = null,
    val grantId: String? = null,
    val cancellationMode: String = DEFAULT_CANCELLATION_MODE,
    val backedByAgent: Boolean = source == CalendarSource.AGENT,
    val conferenceUrl: String? = null,
    val repeating: Boolean = !recurrenceRule.isNullOrBlank(),
    val providerTitle: String? = null,
    val iCalUid: String? = null,
    val origin: CalendarOrigin? = null,
    val providerEndMs: Long? = null,
) : CalendarEntry {
    /** The end its calendar holds, which [endEpochMs] pads for display when it is not after the start. */
    internal val storedEndMs: Long get() = providerEndMs ?: endEpochMs

    internal fun sameProviderEvent(other: CalendarEvent): Boolean =
        source == other.source && origin == other.origin && grantId == other.grantId &&
            calendarId == other.calendarId && eventId == other.eventId

    val fromProvider: Boolean
        get() = source == CalendarSource.DEVICE && !id.startsWith("local-ev-")

    internal val canWriteRemote: Boolean
        get() = backedByAgent && editable && origin != null && !grantId.isNullOrBlank() && !repeating

    internal val deletion: CalendarMutation
        get() = if (cancellationMode == DECLINE_CANCELLATION_MODE) CalendarMutation.DECLINE else CalendarMutation.DELETE

    val supportsEditing: Boolean
        get() = editable && !repeating && (!backedByAgent || cancellationMode != DECLINE_CANCELLATION_MODE)

    // spec/app/calendar/writing.md, "An existing event whose timing cannot be shown as a wall-clock span keeps its original time"
    internal fun wallTimes(zone: ZoneId): Pair<LocalDateTime, LocalDateTime>? {
        if (isAllDay) return null
        fun minute(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).toLocalDateTime().withSecond(0).withNano(0)
        return minute(startEpochMs) to minute(storedEndMs)
    }

    val numericEventId: Long?
        get() = eventId.removePrefix("dev-").toLongOrNull()

    companion object {
        const val DEFAULT_CANCELLATION_MODE = "organizer_cancel"
        const val DECLINE_CANCELLATION_MODE = "decline_invitation"
        const val REMOVE_COPY_CANCELLATION_MODE = "remove_private_copy"
    }
}

data class CalendarPermissionsSnapshot(
    val readCalendar: Boolean = false,
    val writeCalendar: Boolean = false,
)

data class CalendarDraft(
    val visit: Long,
    val editingEvent: CalendarEvent? = null,
    val title: String = "",
    val location: String = "",
    val description: String = "",
    val startDate: LocalDate,
    val startHour: Int = 9,
    val startMinute: Int = 0,
    val endDate: LocalDate,
    val endHour: Int = 10,
    val endMinute: Int = 0,
    val isAllDay: Boolean = false,
    val targetCalendarId: String? = null,
    val targetGrantId: String? = null,
    val targetSource: CalendarSource = CalendarSource.DEVICE,
    val errorMessage: String? = null,
    val targetOrigin: CalendarOrigin? = null,
    val targetCalendarKey: String? = null,
    val writeNonce: String = UUID.randomUUID().toString(),
    val unconfirmedKey: String? = null,
    val approvalPending: Boolean = false,
    internal val agentEdit: Boolean = false,
    internal val originalTimes: Pair<LocalDateTime, LocalDateTime>? = null,
) {
    // spec/app/calendar/writing.md, "An existing event whose timing cannot be shown as a wall-clock span keeps its original time"
    internal val timingLocked: Boolean get() = originalTimes?.let { it.second <= it.first } == true

    fun matchesCalendar(calendar: CalendarAccount): Boolean =
        calendar.selectionKey == targetCalendarKey &&
            calendar.id == targetCalendarId && calendar.source == targetSource &&
            calendar.grantId == targetGrantId && calendar.origin == targetOrigin

    val requiresProviderWrite: Boolean
        get() = editingEvent?.fromProvider ?: (targetSource == CalendarSource.DEVICE && targetCalendarId != null)

    val isEditing: Boolean
        get() = editingEvent != null

    val canSave: Boolean
        get() = !approvalPending && title.trim().isNotEmpty()

    val canSelectCalendar: Boolean
        get() = !isEditing && !approvalPending && unconfirmedKey == null

    internal fun destination(calendars: List<CalendarAccount>): String? =
        if (targetSource == CalendarSource.DEVICE && !requiresProviderWrite) "On this device"
        else calendars.singleOrNull(::matchesCalendar)?.destinationLabel

    internal fun hasOtherDestination(calendars: List<CalendarAccount>): Boolean =
        canSelectCalendar && calendars.any { !matchesCalendar(it) }

    internal fun quickDates(today: LocalDate): List<LocalDate> {
        if (timingLocked) return emptyList()
        val first = minOf(today, startDate)
        return (0L until 14L).map(first::plusDays)
    }

    internal fun shiftedBy(days: Long): CalendarDraft? {
        if (timingLocked) return null
        val start = runCatching { startDate.plusDays(days) }.getOrNull() ?: return null
        val end = runCatching { endDate.plusDays(days) }.getOrNull() ?: return null
        if (!CalendarDateMath.supports(start) || !CalendarDateMath.supports(end)) return null
        return copy(startDate = start, endDate = end)
    }
}

sealed interface CalendarDraftControl {
    val label: String

    data object AllDay : CalendarDraftControl {
        override val label = "All day"
    }

    data class QuickDate(val date: LocalDate) : CalendarDraftControl {
        override val label = "Choose date $date"
    }

    data class Destination(val position: Int, val account: CalendarAccount) : CalendarDraftControl {
        override val label = "Select calendar in position $position"
    }

    data object DestinationSummary : CalendarDraftControl {
        override val label = "Calendar"
    }
}

enum class CalendarDraftField(override val label: String) : CalendarDraftControl {
    TITLE("Title"),
    LOCATION("Location"),
    NOTES("Notes"),
}

private const val LATEST_DRAFT_END = 23 * 60 + 45

enum class CalendarTimeStep(override val label: String, val minutes: Int) : CalendarDraftControl {
    EARLIER("Earlier start", -15),
    LATER("Later start", 15),
    SHORTER("Shorter duration", -15),
    LONGER("Longer duration", 15);

    fun available(draft: CalendarDraft): Boolean {
        if (draft.isAllDay || draft.approvalPending || draft.timingLocked) return false
        if (draft.endDate.isAfter(draft.startDate)) {
            val start = draft.startDate.atTime(draft.startHour, draft.startMinute)
            val end = draft.endDate.atTime(draft.endHour, draft.endMinute)
            return when (this) {
                EARLIER -> CalendarDateMath.supports(start.plusMinutes(minutes.toLong()).toLocalDate())
                SHORTER -> end.isAfter(start.plusMinutes(15))
                LATER, LONGER -> CalendarDateMath.supports(end.plusMinutes(minutes.toLong()).toLocalDate())
            }
        }
        val start = draft.startHour * 60 + draft.startMinute
        val end = draft.endHour * 60 + draft.endMinute
        return when (this) {
            EARLIER, LATER -> start + minutes in 0..(LATEST_DRAFT_END - 15)
            SHORTER -> start + 15 <= LATEST_DRAFT_END && end > start + 15
            LONGER -> start + 15 <= LATEST_DRAFT_END && end < LATEST_DRAFT_END
        }
    }
}

data class CalendarSyncStatus(
    val agentConnected: Boolean = false,
    val cloudConnected: Boolean = false,
    val cloudAccountEmail: String? = null,
    val isSyncing: Boolean = false,
    val lastSyncedLabel: String? = null,
    val incomplete: Boolean = false,
    val deviceIncomplete: Boolean = false,
    val remindersIncomplete: Boolean = false,
) {
    val readNotice: String?
        get() = when {
            isSyncing -> "Checking calendars…"
            (incomplete || deviceIncomplete) && remindersIncomplete -> "Some events and reminders may be missing."
            incomplete || deviceIncomplete -> "Some events may be missing."
            remindersIncomplete -> "Reminders unavailable."
            else -> null
        }
}

enum class CalendarDeleteScope { EVENT, OCCURRENCE, SERIES }

enum class CalendarDeleteOutcome { REMOVED, CONFLICT, UNKNOWN }

data class CalendarDeletionReview(
    val event: CalendarEvent,
    val revision: String? = null,
    val sourceRevision: String? = null,
    val occurrenceChange: String? = null,
    val originalStart: Long = -1L,
    val allowSeries: Boolean = false,
) {
    fun allows(scope: CalendarDeleteScope): Boolean = when (scope) {
        CalendarDeleteScope.EVENT -> !event.repeating
        CalendarDeleteScope.OCCURRENCE -> event.repeating && occurrenceChange != null && originalStart >= 0
        CalendarDeleteScope.SERIES -> event.repeating && allowSeries
    }
}

sealed interface CalendarPanel {
    data object Closed : CalendarPanel
    data object Month : CalendarPanel
    data class Search(val query: String = "") : CalendarPanel
}

data class CalendarUiState(
    val viewMode: CalendarViewMode = CalendarViewMode.DAY,
    val panel: CalendarPanel = CalendarPanel.Closed,
    val selectedDate: LocalDate = LocalDate.now(),
    val today: LocalDate = selectedDate,
    val visibleMonth: YearMonth = YearMonth.from(selectedDate),
    val calendars: List<CalendarAccount> = emptyList(),
    val events: List<CalendarEvent> = emptyList(),
    val selectedEventId: String? = null,
    val draft: CalendarDraft? = null,
    val pendingDeletion: CalendarDeletionReview? = null,
    val permissions: CalendarPermissionsSnapshot = CalendarPermissionsSnapshot(),
    val dataSource: CalendarDataSource = CalendarDataSource.PERMISSION_REQUIRED,
    val syncStatus: CalendarSyncStatus = CalendarSyncStatus(),
    val statusBanner: String? = null,
    val screenRevision: Long = 0L,
    internal val navigationRevision: Long = 0L,
    val reminders: List<CalendarReminder> = emptyList(),
    val selectedReminder: CalendarReminder? = null,
    val reopening: CalendarReopen? = null,
    val snoozing: CalendarSnooze? = null,
    val changing: ReminderChange? = null,
    internal val creating: Long? = null,
) {
    internal val reminderBusy: Boolean get() = reopening != null || snoozing != null || changing != null || creating != null

    internal val snoozeLabel: String?
        get() = when {
            snoozing != null -> "Saving snooze…"
            selectedReminder?.canSnooze == true -> "Snooze reminder 10 minutes"
            else -> null
        }

    private val disconnected: Boolean
        get() = !permissions.readCalendar && !syncStatus.agentConnected && !syncStatus.cloudConnected && events.isEmpty()

    internal val emptyNotice: String?
        get() = syncStatus.readNotice ?: if (disconnected) "Connect a calendar to see your schedule." else null

    internal val scheduleNotice: String?
        get() = if (disconnected) "Not connected" else syncStatus.readNotice

    internal fun searchEntries(query: String, zone: ZoneId): List<CalendarEntry> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        return (events.filter { it.title.contains(q, true) || it.location.contains(q, true) || it.description.contains(q, true) } +
            reminders.filter { it.title.contains(q, true) }).sortedBy { it.start(zone) }
    }

    val selectedEvent: CalendarEvent?
        get() = selectedEventId?.let { id -> events.firstOrNull { it.id == id } }

    val pendingDeleteEvent: CalendarEvent?
        get() = pendingDeletion?.event

    val pendingDeleteEventId: String?
        get() = pendingDeleteEvent?.id

    val writableCalendars: List<CalendarAccount>
        get() = dedupeCalendars(calendars).filter { it.writable && it.detailsVisible }
}

interface DayWidgetBroadcaster {
    fun notifyDayChanged()
}

object NoOpDayWidgetBroadcaster : DayWidgetBroadcaster {
    override fun notifyDayChanged() = Unit
}

data class CalendarMeetingLink(
    val url: String,
    val providerLabel: String,
)

object CalendarMeetingLinkExtractor {
    private val httpsUrlRegex = Regex("""(?<![\w:/?=#%])https://[^\s<>"'\x60]+""", RegexOption.IGNORE_CASE)
    private val trailingPunctuation = charArrayOf('.', ',', ';', ':', ')', ']', '}', '>', '!', '?', '\'', '"')

    private val providerRules: List<Pair<String, String>> = listOf(
        "meet.google.com" to "Google Meet",
        "zoom.us" to "Zoom",
        "zoom.com" to "Zoom",
        "zoomgov.com" to "Zoom",
        "teams.microsoft.com" to "Microsoft Teams",
        "teams.live.com" to "Microsoft Teams",
        "webex.com" to "Webex",
        "meet.jit.si" to "Jitsi Meet",
        "meet.ffmuc.net" to "Jitsi Meet",
        "whereby.com" to "Whereby",
        "facetime.apple.com" to "FaceTime",
        "chime.aws" to "Amazon Chime",
        "gotomeeting.com" to "GoTo Meeting",
        "gotomeet.me" to "GoTo Meeting",
        "bluejeans.com" to "BlueJeans",
        "around.co" to "Around",
        "gather.town" to "Gather",
    )

    fun extract(event: CalendarEvent): CalendarMeetingLink? {
        PublicWebLink.parse(event.conferenceUrl)?.let { link ->
            return CalendarMeetingLink(link.url, matchProviderLabel(link.host) ?: "Video meeting")
        }
        return extractFromText(event.location) ?: extractFromText(event.description)
    }

    fun sanitizeMeetingUrl(raw: String?): String? = PublicWebLink.parse(raw)?.url

    private fun extractFromText(raw: String?): CalendarMeetingLink? {
        if (raw.isNullOrBlank()) return null
        for (match in httpsUrlRegex.findAll(raw)) {
            val link = PublicWebLink.parse(match.value.trimEnd(*trailingPunctuation)) ?: continue
            val provider = matchProviderLabel(link.host) ?: continue
            return CalendarMeetingLink(link.url, provider)
        }
        return null
    }

    private fun matchProviderLabel(host: String): String? {
        for ((domain, label) in providerRules) {
            if (host == domain || host.endsWith(".$domain")) {
                return label
            }
        }
        return null
    }
}

object CalendarDateMath {
    private val monthOnlyFormatter = DateTimeFormatter.ofPattern("MMMM", Locale.US)
    private val monthTitleFormatter = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.US)
    private val dayHeaderFormatter = DateTimeFormatter.ofPattern("EEEE, MMM d", Locale.US)
    private val shortDateFormatter = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US)
    private val numericDateFormatter = DateTimeFormatter.ofPattern("MM/dd/yyyy", Locale.US)
    private val timeFormatter = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private val compactTimeFormatter = DateTimeFormatter.ofPattern("h:mm", Locale.US)

    fun monthTitle(month: YearMonth): String = month.format(monthTitleFormatter)

    fun monthHeaderLabel(month: YearMonth, today: LocalDate): String {
        return if (month.year == today.year) {
            month.format(monthOnlyFormatter)
        } else {
            month.format(monthTitleFormatter)
        }
    }

    fun numericDate(date: LocalDate): String = date.format(numericDateFormatter)

    fun formatCompactTime(epochMs: Long, zone: ZoneId): String {
        return Instant.ofEpochMilli(epochMs).atZone(zone).toLocalTime().format(compactTimeFormatter)
    }

    fun dayHeader(date: LocalDate, today: LocalDate): String {
        val formatted = date.format(dayHeaderFormatter)
        return when (date) {
            today -> "Today - $formatted"
            today.plusDays(1) -> "Tomorrow - $formatted"
            today.minusDays(1) -> "Yesterday - $formatted"
            else -> formatted
        }
    }

    fun shortDate(date: LocalDate): String = date.format(shortDateFormatter)

    fun formatTime(epochMs: Long, zone: ZoneId): String {
        return Instant.ofEpochMilli(epochMs).atZone(zone).toLocalTime().format(timeFormatter)
    }

    internal fun formatWallTime(hour: Int, minute: Int): String =
        if (hour in 0..23 && minute in 0..59) LocalTime.of(hour, minute).format(timeFormatter) else "Invalid time"

    internal fun durationLabel(startMs: Long, endMs: Long): String {
        val minutes = (endMs - startMs) / 60_000
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h > 0 && m > 0 -> "$h h $m m"
            h > 0 -> "$h h"
            else -> "$m m"
        }
    }

    fun formatEventTimeRange(event: CalendarEvent, zone: ZoneId): String {
        if (event.isAllDay) return "All day"
        val start = formatTime(event.startEpochMs, zone)
        val end = formatTime(event.endEpochMs, zone)
        return "$start - $end"
    }

    fun buildMonthGridMondayFirst(month: YearMonth): List<LocalDate> {
        val firstOfMonth = month.atDay(1)
        val leadingDays = firstOfMonth.dayOfWeek.value - 1
        val gridStart = firstOfMonth.minusDays(leadingDays.toLong())
        return (0 until 42).map { offset -> gridStart.plusDays(offset.toLong()) }
    }

    fun buildWeekDays(date: LocalDate): List<LocalDate> {
        val leadingDays = date.dayOfWeek.value - 1
        val weekStart = date.minusDays(leadingDays.toLong())
        return (0 until 7).map { offset -> weekStart.plusDays(offset.toLong()) }
    }

    fun formatTimelineHour(hour: Int): String {
        val safe = hour.coerceIn(0, 23)
        return when {
            safe == 0 -> "12 AM"
            safe < 12 -> "$safe AM"
            safe == 12 -> "12 PM"
            else -> "${safe - 12} PM"
        }
    }

    /** Calendar requests accept four-digit civil years. The month grid also needs space on both sides of a date. */
    internal fun supports(date: LocalDate) = date.year in 1..9999

    internal fun supportsEpoch(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).year in 1..9999

    fun queryWindowForMonth(month: YearMonth, zone: ZoneId): Pair<Long, Long> {
        val start = month.minusMonths(1).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val end = month.plusMonths(2).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return start to end
    }

    fun startDate(event: CalendarEvent, zone: ZoneId): LocalDate =
        Instant.ofEpochMilli(event.startEpochMs).atZone(if (event.isAllDay) ZoneOffset.UTC else zone).toLocalDate()

    fun eventOccursOnDate(event: CalendarEvent, date: LocalDate, zone: ZoneId): Boolean {
        return if (event.isAllDay) {
            val startDate = startDate(event, zone)
            val rawEndDate = Instant.ofEpochMilli(event.endEpochMs).atZone(ZoneOffset.UTC).toLocalDate()
            val exclusiveEnd = if (rawEndDate.isAfter(startDate)) rawEndDate else startDate.plusDays(1)
            !date.isBefore(startDate) && date.isBefore(exclusiveEnd)
        } else {
            val dayStart = date.atStartOfDay(zone).toInstant().toEpochMilli()
            val dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val effectiveEnd = maxOf(event.endEpochMs, event.startEpochMs + 1L)
            event.startEpochMs < dayEnd && effectiveEnd > dayStart
        }
    }

    fun eventsOnDate(events: List<CalendarEvent>, date: LocalDate, zone: ZoneId): List<CalendarEvent> {
        return events
            .filter { eventOccursOnDate(it, date, zone) }
            .sortedWith(
                compareByDescending<CalendarEvent> { it.isAllDay }
                    .thenBy { it.startEpochMs }
                    .thenBy { it.title.lowercase(Locale.ROOT) },
            )
    }

    fun datesWithEventsInMonth(
        events: List<CalendarEvent>,
        month: YearMonth,
        zone: ZoneId,
    ): Set<LocalDate> {
        val result = HashSet<LocalDate>()
        val days = buildMonthGridMondayFirst(month)
        for (day in days) {
            if (events.any { eventOccursOnDate(it, day, zone) }) {
                result += day
            }
        }
        return result
    }

    // spec/app/calendar/presentation.md, "Schedule shows upcoming events and reminders through the end of next month"
    internal fun scheduleLast(start: LocalDate): LocalDate =
        YearMonth.from(start).plusMonths(1).atEndOfMonth().coerceAtMost(LocalDate.of(9999, 12, 31))

    internal fun schedule(
        events: List<CalendarEvent>,
        reminders: List<CalendarReminder>,
        start: LocalDate,
        zone: ZoneId,
    ): List<Pair<LocalDate, List<CalendarEntry>>> {
        val days = scheduleLast(start).toEpochDay() - start.toEpochDay() + 1
        if (reminders.isEmpty()) return groupAgendaEvents(events, start, days.toInt(), zone)
        val byDate = reminders.groupBy { it.dueDate }
        return (0L until days).mapNotNull { offset ->
            val date = start.plusDays(offset)
            val rows = eventsOnDate(events, date, zone) + byDate[date].orEmpty()
            if (rows.isEmpty()) null else date to rows.sortedBy {
                if (it is CalendarEvent && it.isAllDay) Long.MIN_VALUE else it.start(zone)
            }
        }
    }

    fun groupAgendaEvents(
        events: List<CalendarEvent>,
        startDate: LocalDate,
        dayCount: Int,
        zone: ZoneId,
    ): List<Pair<LocalDate, List<CalendarEvent>>> {
        val result = mutableListOf<Pair<LocalDate, List<CalendarEvent>>>()
        for (offset in 0 until dayCount) {
            val date = startDate.plusDays(offset.toLong())
            val matching = eventsOnDate(events, date, zone)
            if (matching.isNotEmpty()) {
                result += date to matching
            }
        }
        return result
    }

    // spec/app/calendar/writing.md, "A missing or repeated wall time is refused, and nothing is saved"
    // spec/app/calendar/writing.md, "An existing event whose timing cannot be shown as a wall-clock span keeps its original time"
    // spec/app/calendar/writing.md, "The duration is at least one minute, and an end at or before the start is refused"
    fun computeDraftEpochRange(draft: CalendarDraft, zone: ZoneId): Pair<Long, Long>? {
        if (draft.isAllDay) {
            if (draft.timingLocked) return null
            val startUtc = draft.startDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            val endsAtMidnight = draft.endHour == 0 && draft.endMinute == 0
            val endDay = maxOf(draft.startDate, if (endsAtMidnight) draft.endDate.minusDays(1) else draft.endDate)
            val endUtc = endDay.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            return startUtc to endUtc
        }
        if (draft.startHour !in 0..23 || draft.endHour !in 0..23 || draft.startMinute !in 0..59 || draft.endMinute !in 0..59) return null
        val startDt = draft.startDate.atTime(draft.startHour, draft.startMinute)
        val rawEndDt = draft.endDate.atTime(draft.endHour, draft.endMinute)
        val event = draft.editingEvent
        val original = draft.originalTimes
        if (event != null && !event.isAllDay && original != null && original.first == startDt && original.second == rawEndDt) {
            return event.startEpochMs to event.storedEndMs
        }
        if (draft.timingLocked || rawEndDt <= startDt) return null
        val rules = zone.rules
        val startOffset = rules.getValidOffsets(startDt).singleOrNull() ?: return null
        val endOffset = rules.getValidOffsets(rawEndDt).singleOrNull() ?: return null
        val startMs = startDt.toInstant(startOffset).toEpochMilli()
        val endMs = rawEndDt.toInstant(endOffset).toEpochMilli()
        return (startMs to endMs).takeIf { it.second > it.first }
    }

    fun mergeEvents(
        deviceEvents: List<CalendarEvent>,
        remoteEvents: List<CalendarEvent>,
    ): List<CalendarEvent> {
        val merged = LinkedHashMap<String, CalendarEvent>()
        val occurrences = mutableSetOf<Triple<String, Long, Boolean>>()
        val sources = mutableSetOf<SourceOccurrence>()
        for (event in deviceEvents + remoteEvents) {
            val source = SourceOccurrence(event.source, event.origin, event.grantId, event.calendarId, event.eventId, event.startEpochMs)
            if (!sources.add(source)) continue
            val uid = event.iCalUid?.takeIf { it.isNotBlank() }
            if (uid != null && !occurrences.add(Triple(uid, event.startEpochMs, event.isAllDay))) continue
            merged[event.id] = event
        }
        return merged.values.sortedWith(
            compareBy<CalendarEvent> { it.startEpochMs }
                .thenByDescending { it.isAllDay }
                .thenBy { it.title.lowercase(Locale.ROOT) },
        )
    }

    private data class SourceOccurrence(
        val source: CalendarSource,
        val origin: CalendarOrigin?,
        val grant: String?,
        val calendar: String,
        val event: String,
        val start: Long,
    )

    internal fun distinctRemoteIds(events: List<CalendarEvent>): List<CalendarEvent> {
        val counts = events.groupingBy { it.id }.eachCount()
        if (counts.values.none { it > 1 }) return events
        return events.map { event ->
            if (counts[event.id] == 1) event else {
                val fields = listOf(event.id, event.source.name, event.origin.toString(), event.grantId.orEmpty(),
                    event.calendarId, event.startEpochMs.toString())
                val key = fields.joinToString("") { it.length.toString() + ":" + it }
                event.copy(id = "occurrence-" + UUID.nameUUIDFromBytes(key.toByteArray()))
            }
        }
    }
}

data class CalendarTimelineBlock(
    val event: CalendarEntry,
    val startHours: Float,
    val durationHours: Float,
    val lane: Int,
    val laneCount: Int,
)

object CalendarTimelineLayout {
    fun assignLanes(
        events: List<CalendarEvent>,
        date: LocalDate,
        zone: ZoneId,
        reminders: List<CalendarReminder> = emptyList(),
    ): List<CalendarTimelineBlock> {
        val dayStartMs = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val dayEndMs = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val timed = events
            .filterNot { it.isAllDay }
            .map { event ->
                val clampedStart = maxOf(event.startEpochMs, dayStartMs)
                val clampedEnd = minOf(maxOf(event.endEpochMs, clampedStart + 15 * 60_000L), dayEndMs)
                fun hour(ms: Long) = if (ms >= dayEndMs) 24f else
                    Instant.ofEpochMilli(ms).atZone(zone).toLocalTime().toSecondOfDay() / 3600f
                val startH = hour(clampedStart)
                Triple<CalendarEntry, Float, Float>(event, startH, (hour(clampedEnd) - startH).coerceAtLeast(0.83f))
            }
            .plus(reminders.filter { it.dueDate == date }.map { Triple(it, it.minute / 60f, 0.83f) })
            .sortedWith(compareBy<Triple<CalendarEntry, Float, Float>> { it.second }.thenByDescending { it.third })

        if (timed.isEmpty()) return emptyList()

        val result = mutableListOf<CalendarTimelineBlock>()
        val cluster = mutableListOf<Triple<CalendarEntry, Float, Float>>()
        var clusterEnd = 0f

        fun flushCluster() {
            if (cluster.isEmpty()) return
            val laneEnds = mutableListOf<Float>()
            val assigned = mutableListOf<Pair<Triple<CalendarEntry, Float, Float>, Int>>()
            for (item in cluster) {
                val laneIndex = laneEnds.indexOfFirst { it <= item.second + 0.001f }
                val chosenLane = if (laneIndex >= 0) {
                    laneEnds[laneIndex] = item.second + item.third
                    laneIndex
                } else {
                    laneEnds.add(item.second + item.third)
                    laneEnds.lastIndex
                }
                assigned += item to chosenLane
            }
            val lanes = laneEnds.size.coerceAtLeast(1)
            for ((item, lane) in assigned) {
                result += CalendarTimelineBlock(
                    event = item.first,
                    startHours = item.second,
                    durationHours = item.third,
                    lane = lane,
                    laneCount = lanes,
                )
            }
            cluster.clear()
        }

        for (item in timed) {
            if (cluster.isNotEmpty() && item.second >= clusterEnd - 0.001f) {
                flushCluster()
            }
            cluster += item
            clusterEnd = maxOf(clusterEnd, item.second + item.third)
        }
        flushCluster()
        return result
    }
}

data class ParsedCalendarIntent(
    val mode: Mode,
    val epochMs: Long? = null,
    val title: String = "",
    val location: String = "",
    val description: String = "",
    val endEpochMs: Long? = null,
    val isAllDay: Boolean = false,
) {
    enum class Mode {
        VIEW_DATE,
        INSERT_EVENT,
    }
}

object CalendarIntentParser {
    const val ACTION_VIEW = "android.intent.action.VIEW"
    const val ACTION_INSERT = "android.intent.action.INSERT"

    fun parse(
        action: String?,
        dataUri: String?,
        beginTimeExtra: Long?,
        endTimeExtra: Long?,
        titleExtra: String?,
        locationExtra: String?,
        descriptionExtra: String?,
        allDayExtra: Boolean,
    ): ParsedCalendarIntent? {
        if (beginTimeExtra != null && !CalendarDateMath.supportsEpoch(beginTimeExtra)) return null
        if (endTimeExtra != null && !CalendarDateMath.supportsEpoch(endTimeExtra)) return null
        return when (action) {
            ACTION_INSERT -> ParsedCalendarIntent(
                mode = ParsedCalendarIntent.Mode.INSERT_EVENT,
                epochMs = beginTimeExtra?.takeIf { it > 0L },
                endEpochMs = endTimeExtra?.takeIf { it > 0L },
                title = titleExtra?.trim().orEmpty(),
                location = locationExtra?.trim().orEmpty(),
                description = descriptionExtra?.trim().orEmpty(),
                isAllDay = allDayExtra,
            )
            ACTION_VIEW -> {
                val fromUri = extractEpochFromUri(dataUri)
                val targetMs = fromUri ?: beginTimeExtra?.takeIf { it > 0L }
                if (targetMs != null) {
                    ParsedCalendarIntent(
                        mode = ParsedCalendarIntent.Mode.VIEW_DATE,
                        epochMs = targetMs,
                    )
                } else {
                    null
                }
            }
            else -> null
        }
    }

    fun extractEpochFromUri(rawUri: String?): Long? {
        val cleaned = rawUri?.trim().orEmpty()
        if (cleaned.isEmpty()) return null
        val segments = cleaned.substringBefore('?').substringBefore('#').split('/').filter { it.isNotEmpty() }
        val last = segments.lastOrNull() ?: return null
        return last.toLongOrNull()?.takeIf { it > 0L && CalendarDateMath.supportsEpoch(it) }
    }
}

class CalendarStore(
    private val systemProvider: CalendarSystemProvider = NoOpCalendarSystemProvider(),
    remoteSyncClient: CalendarRemoteSyncClient = NoOpCalendarRemoteSyncClient,
    private val widgetBroadcaster: DayWidgetBroadcaster = NoOpDayWidgetBroadcaster,
    private val localEventStore: LocalCalendarEventStore = InMemoryLocalCalendarEventStore(),
    private val zoneProvider: () -> ZoneId = { ZoneId.systemDefault() },
    private val todayProvider: () -> LocalDate = { LocalDate.now(zoneProvider()) },
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val requestSnooze: suspend (CalendarReminder, Long) -> Boolean = { _, _ -> false },
) {
    private val _uiState = MutableStateFlow(CalendarUiState(selectedDate = todayProvider()))
    val uiState: StateFlow<CalendarUiState> = _uiState.asStateFlow()

    private var deviceEventsCache: List<CalendarEvent> = emptyList()
    private var remoteEventsCache: List<CalendarEvent> = emptyList()
    private var deviceMonth: YearMonth? = null
    private var deviceCalendarsCache: List<CalendarAccount> = emptyList()
    private var remoteCalendarsCache: List<CalendarAccount> = emptyList()
    private var nextDraftVisit = 1L
    private var remoteSyncClient = remoteSyncClient
    private var remoteRequest = 0L
    private val savingVisits = mutableSetOf<Long>()
    private val deletingEvents = mutableSetOf<String>()
    private var deletionRequest = 0L

    private fun invalidateSnapshot(kind: ScreenUpdate = ScreenUpdate.CHANGE) {
        ++remoteRequest
        updateScreen(kind) {
            it.copy(
                reminders = emptyList(), selectedReminder = null, creating = null,
                syncStatus = it.syncStatus.copy(isSyncing = false, remindersIncomplete = !phoneOnly || it.syncStatus.remindersIncomplete),
            )
        }
    }

    internal fun leaveCalendar() {
        if (!phoneOnly || uiState.value.reminders.isNotEmpty()) invalidateSnapshot()
    }

    internal fun setRemoteClient(client: CalendarRemoteSyncClient) {
        if (remoteSyncClient === client) return
        invalidateSnapshot()
        val changedOwner = remoteSyncClient !== NoOpCalendarRemoteSyncClient
        remoteSyncClient = client
        remoteCalendarsCache = emptyList()
        remoteEventsCache = emptyList()
        updateScreen(ScreenUpdate.REFRESH) { state ->
            state.copy(
                calendars = deviceCalendarsCache,
                events = deviceEventsCache,
                panel = if (changedOwner && state.panel is CalendarPanel.Search) CalendarPanel.Closed else state.panel,
                draft = state.draft?.takeIf { it.targetSource == CalendarSource.DEVICE && !it.agentEdit },
                selectedEventId = state.selectedEventId?.takeIf { id -> deviceEventsCache.any { it.id == id } },
                pendingDeletion = null,
                statusBanner = null,
                syncStatus = CalendarSyncStatus(deviceIncomplete = state.syncStatus.deviceIncomplete, remindersIncomplete = true),
            )
        }
    }

    private enum class ScreenUpdate { CHANGE, REFRESH, FEED }

    private inline fun updateScreen(kind: ScreenUpdate = ScreenUpdate.CHANGE, change: (CalendarUiState) -> CalendarUiState) {
        _uiState.update { current ->
            val changed = change(current)
            val selected = if (changed.selectedReminder != null &&
                (changed.selectedDate != current.selectedDate || changed.panel != CalendarPanel.Closed ||
                    changed.selectedEventId != null || changed.draft != null || changed.pendingDeletion != null)
            ) changed.copy(selectedReminder = null) else changed
            val next = when {
                selected.creating != null && (selected.selectedReminder != null || selected.selectedEventId != null ||
                    selected.draft != null || selected.pendingDeletion != null || selected.panel != CalendarPanel.Closed ||
                    selected.selectedDate != current.selectedDate) -> selected.copy(creating = null)
                selected.changing != null && selected.changing.item !== selected.selectedReminder -> selected.copy(changing = null)
                selected.reopening != null && selected.reopening.item !== selected.selectedReminder -> selected.copy(reopening = null)
                selected.snoozing != null && selected.snoozing.item !== selected.selectedReminder -> selected.copy(snoozing = null)
                else -> selected
            }
            if (next == current && kind != ScreenUpdate.REFRESH) current else next.copy(
                screenRevision = current.screenRevision + 1,
                navigationRevision = if (kind == ScreenUpdate.FEED) current.navigationRevision else current.screenRevision + 1,
            )
        }
    }

    internal val phoneOnly: Boolean get() = remoteSyncClient === NoOpCalendarRemoteSyncClient

    internal fun canReadCalendar(state: CalendarUiState): Boolean =
        state.permissions.readCalendar == systemProvider.permissionsSnapshot().readCalendar &&
            (state.permissions.readCalendar || (!phoneOnly && (state.syncStatus.agentConnected || state.syncStatus.cloudConnected)))

    internal suspend fun refreshCalendar(): CalendarUiState? {
        val before = uiState.value
        refreshLocalCalendar()
        val local = uiState.value
        if (phoneOnly) return local
        val fresh = syncRemoteSources() ?: return null
        val status = fresh.syncStatus
        return fresh.takeIf {
            it.navigationRevision == local.navigationRevision && (status.agentConnected || status.cloudConnected) &&
                (!before.syncStatus.agentConnected || status.agentConnected) &&
                (!before.syncStatus.cloudConnected || status.cloudConnected)
        }
    }

    fun refreshLocalCalendar() {
        refreshLocalCalendar(_uiState.value.visibleMonth)
    }

    private fun showDeviceMonth(month: YearMonth) {
        if (deviceMonth != month) refreshLocalCalendar(month)
    }

    private fun refreshLocalCalendar(month: YearMonth) {
        deviceMonth = month
        val (start, end) = CalendarDateMath.queryWindowForMonth(month, zoneProvider())
        val local = localEventStore.readEvents(start, end)
        val granted = systemProvider.permissionsSnapshot().readCalendar
        val calendars = if (granted) systemProvider.readCalendars() else emptyList()
        val provider = if (calendars.isNullOrEmpty()) emptyList() else systemProvider.readEvents(start, end, calendars)
        val perms = systemProvider.permissionsSnapshot()
        val limit = CalendarProviderMappers.VISIBLE_EVENT_LIMIT
        val incomplete = local == null || (perms.readCalendar &&
            (!granted || calendars == null || provider == null || provider.size > limit))
        deviceCalendarsCache = if (perms.readCalendar) dedupeCalendars(calendars.orEmpty()) else emptyList()
        val visible = if (perms.readCalendar) provider.orEmpty().take(limit) else emptyList()
        deviceEventsCache = CalendarDateMath.mergeEvents(visible, local.orEmpty())
        val combinedEvents = CalendarDateMath.mergeEvents(deviceEventsCache, remoteEventsCache)
        updateScreen(ScreenUpdate.REFRESH) { state ->
            val keepSelected = state.selectedEvent?.takeIf { before ->
                combinedEvents.any { it.id == before.id && it.sameProviderEvent(before) }
            }?.id
            state.copy(
                permissions = perms,
                dataSource = if (perms.readCalendar || combinedEvents.isNotEmpty()) {
                    CalendarDataSource.READY
                } else {
                    CalendarDataSource.PERMISSION_REQUIRED
                },
                calendars = deviceCalendarsCache + remoteCalendarsCache,
                events = combinedEvents,
                selectedEventId = keepSelected,
                pendingDeletion = state.pendingDeletion?.takeIf { it.event in combinedEvents },
                draft = state.draft?.takeUnless { draft ->
                    val edited = draft.editingEvent
                    edited?.fromProvider == true && (!perms.readCalendar || (calendars != null &&
                        calendars.none { it.id == edited.calendarId && it.detailsVisible }))
                },
                syncStatus = state.syncStatus.copy(deviceIncomplete = incomplete),
                statusBanner = state.statusBanner?.takeUnless { !incomplete && it == RELOAD_SAVED_EVENT },
            )
        }
    }

    suspend fun syncRemoteSources(): CalendarUiState? = syncRemoteSources(null)

    private suspend fun syncRemoteSources(hold: CalendarSnooze?): CalendarUiState? {
        val request = ++remoteRequest
        val month = _uiState.value.visibleMonth
        val zone = zoneProvider()
        val (windowStart, windowEnd) = CalendarDateMath.queryWindowForMonth(_uiState.value.visibleMonth, zone)
        updateScreen(ScreenUpdate.FEED) {
            val pending = it.copy(syncStatus = it.syncStatus.copy(isSyncing = true))
            if (hold != null && it.snoozing === hold) pending else pending.copy(reminders = emptyList(), selectedReminder = null)
        }
        val result = try {
            remoteSyncClient.fetchRemoteSnapshot(windowStart, windowEnd, zone).also { currentCoroutineContext().ensureActive() }
        } catch (e: CancellationException) {
            if (request == remoteRequest) invalidateSnapshot(ScreenUpdate.FEED)
            throw e
        } catch (_: Exception) {
            CalendarRemoteSnapshot(incomplete = true, remindersIncomplete = true)
        }
        if (request != remoteRequest) return null
        if (month != _uiState.value.visibleMonth || zone != zoneProvider()) {
            invalidateSnapshot(ScreenUpdate.FEED)
            return null
        }
        return publishSnapshot(result)
    }

    internal suspend fun refreshForEdit(day: LocalDate, zone: ZoneId, isCurrent: () -> Boolean): CalendarUiState? {
        val initial = uiState.value
        val client = remoteSyncClient
        val month = YearMonth.from(day)
        val (start, end) = CalendarDateMath.queryWindowForMonth(month, zone)
        val snapshot = client.fetchRemoteSnapshot(start, end, zone)
        currentCoroutineContext().ensureActive()
        if (!isCurrent() || client !== remoteSyncClient || zone != zoneProvider() ||
            uiState.value.navigationRevision != initial.navigationRevision || !stillOnPage(initial) ||
            snapshot.incomplete || !snapshot.sourcesChecked ||
            (!phoneOnly && !snapshot.agentConnected && !snapshot.cloudConnected) ||
            (initial.syncStatus.agentConnected && !snapshot.agentConnected) ||
            (initial.syncStatus.cloudConnected && !snapshot.cloudConnected)
        ) return null
        invalidateSnapshot()
        selectDate(day)
        if (initial.visibleMonth == month) refreshLocalCalendar()
        return publishSnapshot(snapshot).takeUnless { it.syncStatus.deviceIncomplete }
    }

    private fun publishSnapshot(result: CalendarRemoteSnapshot): CalendarUiState {
        val perms = systemProvider.permissionsSnapshot()
        if (perms != _uiState.value.permissions) refreshLocalCalendar()
        remoteCalendarsCache = dedupeCalendars(result.calendars)
        remoteEventsCache = CalendarDateMath.distinctRemoteIds(result.events)
        val combinedCalendars = deviceCalendarsCache + remoteCalendarsCache
        val combinedEvents = CalendarDateMath.mergeEvents(deviceEventsCache, remoteEventsCache)
        val month = uiState.value.visibleMonth
        val first = month.minusMonths(1).atDay(1)
        val end = month.plusMonths(2).atDay(1)
        val seen = hashSetOf<String>()
        val invalid = result.remindersIncomplete || (phoneOnly && result.reminders.isNotEmpty()) ||
            result.reminders.any {
                it.revision <= 0 || it.id.isBlank() || !seen.add(it.id) || it.title.isBlank() ||
                    it.dueDate < first || it.dueDate >= end || !CalendarDateMath.supports(it.dueDate) ||
                    it.minute !in 0..1439 || (it.alertMinutes != null && it.alertMinutes < 0) ||
                    it.snoozedUntilMs?.let { time -> !CalendarDateMath.supportsEpoch(time) } == true ||
                    it.completedAtMs?.let { time -> !CalendarDateMath.supportsEpoch(time) } == true ||
                    it.history.any { row -> row.skippedDates < 0 || !CalendarDateMath.supportsEpoch(row.dueAtMs) ||
                        !CalendarDateMath.supportsEpoch(row.completedAtMs) }
            }
        updateScreen(ScreenUpdate.FEED) { state ->
            val keepSelected = state.selectedEvent?.takeIf { before ->
                combinedEvents.any { it.id == before.id && it.sameProviderEvent(before) }
            }?.id
            state.copy(
                calendars = combinedCalendars,
                events = combinedEvents,
                reminders = if (invalid) emptyList() else result.reminders,
                selectedReminder = null,
                selectedEventId = keepSelected,
                pendingDeletion = state.pendingDeletion?.takeIf { it.event in combinedEvents },
                dataSource = if (perms.readCalendar || combinedEvents.isNotEmpty() || result.agentConnected || result.cloudConnected) {
                    CalendarDataSource.READY
                } else {
                    CalendarDataSource.PERMISSION_REQUIRED
                },
                syncStatus = CalendarSyncStatus(
                    agentConnected = result.agentConnected,
                    cloudConnected = result.cloudConnected,
                    cloudAccountEmail = result.cloudAccountEmail,
                    isSyncing = false,
                    incomplete = result.incomplete,
                    remindersIncomplete = invalid,
                    deviceIncomplete = state.syncStatus.deviceIncomplete,
                    lastSyncedLabel = if (!invalid && !result.incomplete && (result.agentConnected || result.cloudConnected)) "Synced" else null,
                ),
            )
        }
        return uiState.value
    }

    fun selectViewMode(mode: CalendarViewMode) {
        if (mode == CalendarViewMode.AGENDA && uiState.value.viewMode != mode) selectDate(uiState.value.today)
        updateScreen {
            it.copy(
                viewMode = mode,
                panel = if (mode == CalendarViewMode.MONTH) CalendarPanel.Month else CalendarPanel.Closed,
                statusBanner = null,
            )
        }
    }

    fun selectDate(date: LocalDate) {
        if (!CalendarDateMath.supports(date)) return
        val targetMonth = YearMonth.from(date)
        val monthChanged = targetMonth != _uiState.value.visibleMonth
        updateScreen {
            it.copy(
                selectedDate = date,
                visibleMonth = targetMonth,
                statusBanner = null,
            )
        }
        if (monthChanged) {
            invalidateSnapshot()
            refreshLocalCalendar()
        }
    }

    fun jumpToToday() {
        selectDate(today())
        if (_uiState.value.panel == CalendarPanel.Month) closeCalendarPanel()
    }

    internal fun today(): LocalDate = todayProvider()

    internal fun currentZone(): ZoneId = zoneProvider()

    // spec/app/calendar/index.md, "When the date changes, a calendar on today moves to the new today, and any other day stays the same date"
    /** Returns true when a change of civil day needs a fresh feed for the new anchor. */
    internal fun refreshDate(forceRead: Boolean = false): Boolean {
        val date = today()
        val before = uiState.value
        val changed = date != before.today
        val follow = changed && (before.selectedDate == before.today || before.viewMode == CalendarViewMode.AGENDA)
        if (follow) invalidateSnapshot()
        if (changed) {
            updateScreen { state ->
                if (follow) {
                    state.copy(today = date, selectedDate = date, visibleMonth = YearMonth.from(date))
                } else state.copy(today = date)
            }
        }
        if (follow || forceRead) refreshLocalCalendar()
        return follow
    }

    fun openMonthPicker() {
        updateScreen { it.copy(panel = CalendarPanel.Month) }
    }

    fun closeCalendarPanel() {
        updateScreen {
            val mode = if (it.viewMode == CalendarViewMode.MONTH) CalendarViewMode.DAY else it.viewMode
            it.copy(viewMode = mode, panel = CalendarPanel.Closed)
        }
    }

    fun openCalendarSearch() {
        updateScreen { it.copy(panel = CalendarPanel.Search()) }
    }

    fun updateCalendarSearch(query: String) {
        updateScreen { if (it.panel is CalendarPanel.Search) it.copy(panel = CalendarPanel.Search(query)) else it }
    }

    fun chooseMonthDay(date: LocalDate) {
        selectDate(date)
        selectViewMode(CalendarViewMode.DAY)
    }

    fun shiftMonthPicker(delta: Int) {
        val next = runCatching { _uiState.value.selectedDate.plusMonths(delta.toLong()) }.getOrNull() ?: return
        selectDate(next)
    }

    // spec/app/calendar/index.md, "Opening a reminder shows that reminder by itself until I go back"
    internal fun openReminder(shown: CalendarUiState, item: CalendarReminder): Boolean {
        if (uiState.value !== shown || shown.selectedReminder != null || shown.selectedEventId != null ||
            shown.pendingDeletion != null || shown.draft != null || shown.syncStatus.isSyncing ||
            shown.syncStatus.remindersIncomplete || shown.reminders.none { it === item }
        ) return false
        val visible = when (val panel = shown.panel) {
            CalendarPanel.Month -> false
            is CalendarPanel.Search -> panel.query.isNotBlank() && item.title.contains(panel.query.trim(), true)
            CalendarPanel.Closed -> if (shown.viewMode == CalendarViewMode.AGENDA) {
                item.dueDate in shown.selectedDate..CalendarDateMath.scheduleLast(shown.selectedDate)
            } else item.dueDate == shown.selectedDate
        }
        if (!visible) return false
        updateScreen { it.copy(selectedReminder = item, panel = CalendarPanel.Closed, statusBanner = null) }
        return true
    }

    // spec/app/reminders/alerts.md, "Snoozing the selected reminder in Calendar reserves one attempt and re-arms only after that exact item revision was saved"
    internal suspend fun snoozeReminder(shown: CalendarUiState): Boolean {
        val item = shown.selectedReminder ?: return false
        if (uiState.value !== shown || shown.reminderBusy || phoneOnly || !item.canSnooze ||
            shown.syncStatus.remindersIncomplete || shown.syncStatus.isSyncing || shown.reminders.none { it === item }
        ) return false
        val client = remoteSyncClient
        val now = nowMs()
        val until = now + 600_000L
        if (until <= now || until <= 0L || !CalendarDateMath.supportsEpoch(until)) return false
        val attempt = CalendarSnooze(item, until)
        updateScreen { it.copy(snoozing = attempt, statusBanner = null) }
        val navigation = uiState.value.navigationRevision
        fun current() = client === remoteSyncClient && uiState.value.snoozing === attempt
        val accepted = try {
            currentCoroutineContext().ensureActive()
            requestSnooze(item, until).also { currentCoroutineContext().ensureActive() }
        } catch (cancelled: CancellationException) {
            if (current()) invalidateSnapshot()
            throw cancelled
        } catch (_: Exception) {
            false
        }
        if (!current()) return false
        val fresh = syncRemoteSources(attempt) ?: return false
        if (client !== remoteSyncClient || fresh.navigationRevision != navigation || uiState.value !== fresh) return false
        val expected = if (accepted) item.copy(revision = item.revision + 1, snoozedUntilMs = until) else item
        val row = fresh.reminders.singleOrNull { it.id == item.id }
        if (accepted && row != null && row.revision <= expected.revision && row != expected) invalidateSnapshot()
        updateScreen {
            it.copy(
                selectedReminder = row?.takeIf { candidate -> candidate == expected },
                statusBanner = if (accepted) "Snooze saved for 10 minutes."
                    else "Couldn’t confirm snooze. Check Reminders before trying again.",
            )
        }
        return accepted
    }

    // spec/app/calendar/index.md, "Only the owner can complete or reschedule a selected reminder"
    internal fun startChange(shown: CalendarUiState): Boolean {
        val item = shown.selectedReminder ?: return false
        if (uiState.value !== shown || shown.reminderBusy || phoneOnly || !item.offersChange ||
            shown.syncStatus.remindersIncomplete || shown.syncStatus.isSyncing || shown.reminders.none { it === item }
        ) return false
        updateScreen { it.copy(changing = ReminderChange(item, zoneProvider()), statusBanner = null) }
        return true
    }

    internal fun reviewTime(shown: CalendarUiState, target: Long?) {
        val change = shown.changing ?: return
        if (shown !== uiState.value || change.sending || !change.item.canReopen || change.target != null) return
        val valid = target != null && change.zone == zoneProvider() && change.future(target, nowMs())
        updateScreen {
            it.copy(changing = if (valid) change.copy(target = target, error = null)
                else change.copy(error = "Choose a different valid time with the reminder and alert in the future."))
        }
    }

    // spec/app/calendar/editor.md, "A private quick reminder is sent once, then checked by its own identity"
    internal fun startCreation(shown: CalendarUiState): Boolean {
        if (shown !== uiState.value || shown.reminderBusy || phoneOnly || shown.draft != null ||
            shown.selectedReminder != null || shown.selectedEventId != null || shown.panel != CalendarPanel.Closed ||
            shown.pendingDeletion != null || savingVisits.isNotEmpty() || deletingEvents.isNotEmpty()) return false
        updateScreen { it.copy(creating = shown.screenRevision + 1, statusBanner = null) }
        return true
    }

    internal fun endCreation(visit: Long, confirmed: Boolean) {
        if (uiState.value.creating != visit) return
        updateScreen { it.copy(creating = null, statusBanner = if (confirmed) "Reminder saved." else null) }
    }

    internal fun retireChange() {
        uiState.value.creating?.let { endCreation(it, false) }
        val change = uiState.value.changing ?: return
        if (change.sending || change.undo != null) invalidateSnapshot()
        else updateScreen { it.copy(changing = null) }
    }

    internal suspend fun cancelChange(shown: CalendarUiState) {
        val change = shown.changing ?: return
        if (shown !== uiState.value || change.sending) return
        when {
            change.undo != null -> syncRemoteSources()
            change.target != null -> updateScreen { it.copy(changing = change.copy(target = null)) }
            else -> retireChange()
        }
    }

    internal suspend fun submitChange(
        shown: CalendarUiState, session: ResidentSession, elapsed: Long,
        send: suspend (CalendarReminderRequest, ReminderChange) -> String?,
    ): Boolean {
        val review = shown.changing ?: return false
        val item = review.item
        if (shown !== uiState.value || review.sending || phoneOnly || shown.selectedReminder !== item ||
            !item.offersChange || shown.reminders.none { it === item } || shown.syncStatus.isSyncing ||
            shown.syncStatus.remindersIncomplete || review.zone != zoneProvider() ||
            (item.completedAtMs != null && review.target == null)
        ) return false
        val now = nowMs()
        if (review.target != null && !review.future(review.target, now)) {
            updateScreen { it.copy(changing = review.copy(target = null, error = "Time passed. Choose a new time.")) }
            return false
        }
        val request = CalendarReminderRequest.create(session, item.id, item.revision, item.dueAt(review.zone),
            review.target, review.undo, review.zone, now, elapsed)
        if (request == null) {
            updateScreen { it.copy(statusBanner = "Review the current reminder again.") }
            syncRemoteSources()
            return false
        }
        val client = remoteSyncClient
        val attempt = review.copy(sending = true)
        updateScreen { it.copy(changing = attempt) }
        fun current() = client === remoteSyncClient && uiState.value.changing === attempt
        val answer = try {
            currentCoroutineContext().ensureActive()
            request.answer(send(request, attempt)).also { currentCoroutineContext().ensureActive() }
        } catch (cancelled: CancellationException) {
            if (current()) invalidateSnapshot()
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (!current()) return false
        if (zoneProvider() != request.zone) {
            invalidateSnapshot()
            return false
        }
        if (answer?.reversible == true) {
            updateScreen { it.copy(changing = review.copy(undo = answer)) }
            return true
        }
        val notice = when {
            answer == null -> "Couldn’t confirm the change. Check Reminders before trying again."
            request.undo != null -> "Completion undone."
            request.target != null -> "Reminder rescheduled."
            else -> "Completed. Undo unavailable."
        }
        updateScreen { it.copy(statusBanner = notice) }
        syncRemoteSources()
        return answer != null && client === remoteSyncClient
    }

    // spec/app/calendar/reminderReopen.md, "The review holds one complete selection and one attempt"
    internal fun startReopen(shown: CalendarUiState): Boolean {
        val item = shown.selectedReminder ?: return false
        if (uiState.value !== shown || shown.reminderBusy || phoneOnly || !item.canReopen ||
            shown.syncStatus.remindersIncomplete || shown.syncStatus.isSyncing || shown.reminders.none { it === item }
        ) return false
        val zone = zoneProvider()
        val now = nowMs()
        val original = item.dueAt(zone)
        val due = if (original > now) original else ((now + 119_999L) / 60_000L) * 60_000L
        val local = Instant.ofEpochMilli(due).atZone(zone)
        if (due <= now || local.year !in 1970..9999 || zone.rules.getValidOffsets(local.toLocalDateTime()).size != 1 ||
            (original > now && (local.toLocalDate() != item.dueDate || local.hour * 60 + local.minute != item.minute))
        ) return false
        updateScreen { it.copy(reopening = CalendarReopen(item, due, zone), statusBanner = null) }
        return true
    }

    // spec/app/calendar/reminderReopen.md, "A cancelled review has no effect, and only the current answer can retire a sent review"
    internal fun cancelReopen(shown: CalendarUiState): Boolean {
        if (uiState.value !== shown || shown.reopening?.sending != false) return false
        updateScreen { it.copy(reopening = null) }
        return true
    }

    // spec/app/calendar/reminderReopen.md, "Confirm submits only the same reviewed reminder once"
    internal suspend fun confirmReopen(shown: CalendarUiState): Boolean {
        val review = shown.reopening ?: return false
        if (uiState.value !== shown || review.sending || shown.selectedReminder !== review.item || phoneOnly) return false
        if (zoneProvider() != review.zone || nowMs() >= review.dueAtMs) {
            updateScreen { it.copy(reopening = null, statusBanner = "Review the reminder again to check the new time.") }
            return false
        }
        val client = remoteSyncClient
        val attempt = review.copy(sending = true)
        updateScreen { it.copy(reopening = attempt) }
        fun current() = client === remoteSyncClient && uiState.value.reopening === attempt
        val accepted = try {
            currentCoroutineContext().ensureActive()
            client.reopenReminder(attempt).also { currentCoroutineContext().ensureActive() }
        } catch (cancelled: CancellationException) {
            if (current()) invalidateSnapshot()
            throw cancelled
        } catch (_: Exception) {
            false
        }
        if (!current()) return false
        if (zoneProvider() != review.zone) {
            invalidateSnapshot()
            return false
        }
        updateScreen { it.copy(statusBanner = if (accepted) "Reminder reopened without an alert."
            else "Couldn’t confirm the change. Check Reminders before trying again.") }
        syncRemoteSources()
        return accepted && client === remoteSyncClient
    }

    internal fun closeReminder(shown: CalendarUiState): Boolean {
        if (shown.reminderBusy) return false
        if (uiState.value !== shown || shown.selectedReminder == null) return false
        updateScreen { it.copy(selectedReminder = null) }
        return true
    }

    // spec/app/calendar/index.md, "Schedule and Search open an event in the loaded window without changing the selected day"
    fun openEvent(eventId: String): Boolean = openEvent(eventId, followDate = false)

    private fun openEvent(eventId: String, followDate: Boolean): Boolean {
        if (uiState.value.selectedReminder != null) return false
        val events = _uiState.value.events
        val target = events.singleOrNull { it.id == eventId } ?: events.singleOrNull { it.eventId == eventId }
            ?: return false
        if (!CalendarDateMath.supportsEpoch(target.startEpochMs) || !CalendarDateMath.supportsEpoch(target.endEpochMs)) return false
        val eventDate = if (followDate) CalendarDateMath.startDate(target, zoneProvider()) else null
        updateScreen {
            it.copy(
                selectedDate = eventDate ?: it.selectedDate,
                visibleMonth = if (eventDate == null) it.visibleMonth else YearMonth.from(eventDate),
                selectedEventId = target.id,
                draft = null,
                pendingDeletion = null,
            )
        }
        if (eventDate != null) showDeviceMonth(YearMonth.from(eventDate))
        return uiState.value.selectedEventId == target.id
    }

    internal fun stillOnPage(initial: CalendarUiState, allowExistingDraft: Boolean = false): Boolean {
        val state = _uiState.value
        val unchanged = if (allowExistingDraft) {
            state.draft === initial.draft && state.pendingDeletion === initial.pendingDeletion
        } else state.draft == null && state.pendingDeletion == null
        return unchanged && state.selectedReminder == null && initial.selectedReminder == null &&
            state.selectedDate == initial.selectedDate &&
            state.selectedEventId == initial.selectedEventId && state.viewMode == initial.viewMode && state.panel == initial.panel
    }

    suspend fun openEventEnsuringLoaded(
        eventId: String,
        brokerWaitTimeoutMs: Long = COLD_OPEN_BROKER_WAIT_MS,
        syncTimeoutMs: Long = COLD_OPEN_SYNC_TIMEOUT_MS,
        dateHint: LocalDate? = null,
        isCurrent: () -> Boolean = { true },
    ): Boolean {
        val cleaned = eventId.trim()
        val initial = _uiState.value
        val client = remoteSyncClient
        val zone = zoneProvider()
        fun current() = client === remoteSyncClient && zone == zoneProvider() && isCurrent() && stillOnPage(initial)
        if (cleaned.isEmpty() || !current()) return false
        fun CalendarEvent.matches() = id == cleaned || this.eventId == cleaned ||
            (fromProvider && !repeating && "dev-${this.eventId}" == cleaned)
        val loaded = initial.events.filter { it.matches() }
        if (loaded.isNotEmpty()) return loaded.singleOrNull()?.let { openEvent(it.id, followDate = true) } == true
        val local = localEventStore.readEventById(cleaned) ?: systemProvider.readEventById(cleaned)
        if (local != null) {
            return current() && local.matches() && local.source == CalendarSource.DEVICE && adoptAndOpenEvent(local)
        }

        suspend fun lookup(): CalendarEvent? {
            if (brokerWaitTimeoutMs > 0 && withTimeoutOrNull(brokerWaitTimeoutMs) {
                    client.awaitConnected(brokerWaitTimeoutMs)
                } != true
            ) return null
            val today = todayProvider()
            val split = today.plusDays(335).atStartOfDay(zone).toInstant().toEpochMilli()
            val windows = listOf(
                CalendarDateMath.queryWindowForMonth(YearMonth.from(dateHint ?: initial.selectedDate), zone),
                today.minusDays(30).atStartOfDay(zone).toInstant().toEpochMilli() to split,
                split to today.plusDays(365).atStartOfDay(zone).toInstant().toEpochMilli(),
            )
            for ((start, end) in windows) {
                if (!current()) return null
                val snapshot = client.fetchRemoteSnapshot(start, end, zone)
                currentCoroutineContext().ensureActive()
                if (!current()) return null
                val matches = CalendarDateMath.distinctRemoteIds(snapshot.events).filter { it.matches() }
                if (matches.isNotEmpty()) return matches.singleOrNull()?.takeUnless { it.source == CalendarSource.DEVICE }
            }
            return null
        }

        val match = try {
            if (syncTimeoutMs > 0) withTimeoutOrNull(syncTimeoutMs) { lookup() } else lookup()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        return match != null && current() && adoptAndOpenEvent(match)
    }

    private fun adoptAndOpenEvent(event: CalendarEvent): Boolean {
        if (!CalendarDateMath.supportsEpoch(event.startEpochMs) || !CalendarDateMath.supportsEpoch(event.endEpochMs)) return false
        val eventDate = CalendarDateMath.startDate(event, zoneProvider())
        if (!CalendarDateMath.supports(eventDate)) return false
        val existing = _uiState.value.events.singleOrNull { it.id == event.id }
        if (existing != null && !existing.sameProviderEvent(event)) return false
        if (event.fromProvider && !systemProvider.permissionsSnapshot().readCalendar) return false
        selectDate(eventDate)
        if (event.source == CalendarSource.DEVICE) {
            if (event.fromProvider && deviceCalendarsCache.none { it.id == event.calendarId }) return false
            if (deviceEventsCache.none { it.id == event.id }) deviceEventsCache = deviceEventsCache + event
        } else {
            if (remoteEventsCache.none { it.id == event.id }) remoteEventsCache = remoteEventsCache + event
        }
        val merged = CalendarDateMath.mergeEvents(deviceEventsCache, remoteEventsCache)
        if (merged.none { it.id == event.id && it.sameProviderEvent(event) }) return false
        updateScreen { state -> state.copy(events = merged, dataSource = CalendarDataSource.READY) }
        return openEvent(event.id)
    }

    fun closeEventDetail() {
        updateScreen { it.copy(selectedEventId = null, pendingDeletion = null) }
    }

    fun openInsertDraft(parsed: ParsedCalendarIntent): Long? {
        if (parsed.epochMs != null && !CalendarDateMath.supportsEpoch(parsed.epochMs)) return null
        if (parsed.endEpochMs != null && !CalendarDateMath.supportsEpoch(parsed.endEpochMs)) return null
        val zone = if (parsed.isAllDay) ZoneOffset.UTC else zoneProvider()
        val start = parsed.epochMs?.let { Instant.ofEpochMilli(it).atZone(zone) }
        val end = parsed.endEpochMs?.let { Instant.ofEpochMilli(it).atZone(zone) }
        val date = start?.toLocalDate() ?: _uiState.value.selectedDate
        val endDay = end?.toLocalDate() ?: date
        val startTime = if (parsed.isAllDay) null else start?.toLocalTime()
        val endTime = if (parsed.isAllDay) null else end?.toLocalTime()
        return openNewEventDraft(
            date = date,
            startHour = startTime?.hour ?: 9,
            startMinute = startTime?.minute ?: 0,
            endDate = if (parsed.isAllDay && endDay.isAfter(date)) endDay.minusDays(1) else endDay,
            endHour = endTime?.hour ?: ((startTime?.hour ?: 9) + 1),
            endMinute = endTime?.minute ?: startTime?.minute ?: 0,
            prefillTitle = parsed.title,
            prefillLocation = parsed.location,
            prefillDescription = parsed.description,
            isAllDay = parsed.isAllDay,
        )
    }

    fun openNewEventDraft(
        date: LocalDate = _uiState.value.selectedDate,
        startHour: Int = 9,
        startMinute: Int = 0,
        endDate: LocalDate = date,
        endHour: Int = startHour + 1,
        endMinute: Int = startMinute,
        prefillTitle: String = "",
        prefillLocation: String = "",
        prefillDescription: String = "",
        isAllDay: Boolean = false,
    ): Long {
        val visit = nextDraftVisit++
        val preferredCal = _uiState.value.writableCalendars.firstOrNull { it.isPrimary }
            ?: _uiState.value.writableCalendars.firstOrNull()
        updateScreen {
            it.copy(
                draft = CalendarDraft(
                    visit = visit,
                    title = prefillTitle,
                    location = prefillLocation,
                    description = prefillDescription,
                    startDate = date,
                    startHour = startHour.coerceIn(0, 23),
                    startMinute = startMinute.coerceIn(0, 59),
                    endDate = maxOf(endDate, date).let { if (!isAllDay && endHour == 24) it.plusDays(1) else it },
                    endHour = if (endHour == 24) 0 else endHour.coerceIn(0, 23),
                    endMinute = endMinute.coerceIn(0, 59),
                    isAllDay = isAllDay,
                    targetCalendarId = preferredCal?.id,
                    targetCalendarKey = preferredCal?.selectionKey,
                    targetGrantId = preferredCal?.grantId,
                    targetOrigin = preferredCal?.origin,
                    targetSource = preferredCal?.source ?: CalendarSource.DEVICE,
                ),
                pendingDeletion = null,
                statusBanner = null,
            )
        }
        return visit
    }

    fun openEditEventDraft(eventId: String): Long? {
        val event = _uiState.value.events.firstOrNull { it.id == eventId && it.supportsEditing } ?: return null
        val draft = editDraft(event) ?: return null
        updateScreen { it.copy(draft = draft, pendingDeletion = null, statusBanner = null) }
        return draft.visit
    }

    internal fun showAgentEdit(expected: CalendarUiState, draft: CalendarDraft): Boolean {
        updateScreen {
            if (it !== expected || it.draft != null || it.pendingDeletion != null) it
            else it.copy(draft = draft, panel = CalendarPanel.Closed, selectedEventId = null, statusBanner = null)
        }
        return uiState.value.draft === draft
    }

    internal fun editDraft(event: CalendarEvent): CalendarDraft? {
        if (!CalendarDateMath.supportsEpoch(event.startEpochMs) || !CalendarDateMath.supportsEpoch(event.endEpochMs)) return null
        val zone = zoneProvider()
        val visit = nextDraftVisit++
        val startDate: LocalDate
        val endDate: LocalDate
        val startHour: Int
        val startMinute: Int
        val endHour: Int
        val endMinute: Int
        val original = event.wallTimes(zone)
        if (original == null) {
            startDate = CalendarDateMath.startDate(event, zone)
            val exclusiveEnd = Instant.ofEpochMilli(event.endEpochMs).atZone(ZoneOffset.UTC).toLocalDate()
            endDate = if (exclusiveEnd.isAfter(startDate)) exclusiveEnd.minusDays(1) else startDate
            startHour = 9
            startMinute = 0
            endHour = 10
            endMinute = 0
        } else {
            val (s, e) = original
            startDate = s.toLocalDate()
            endDate = e.toLocalDate()
            startHour = s.hour
            startMinute = s.minute
            endHour = e.hour
            endMinute = e.minute
        }
        val account = _uiState.value.calendars.singleOrNull {
            it.id == event.calendarId && it.source == event.source && it.origin == event.origin && it.grantId == event.grantId
        }
        return CalendarDraft(
            visit = visit,
            editingEvent = event,
            originalTimes = original,
            title = (event.providerTitle ?: event.title).trim(),
            location = event.location,
            description = event.description,
            startDate = startDate,
            startHour = startHour,
            startMinute = startMinute,
            endDate = endDate,
            endHour = endHour,
            endMinute = endMinute,
            isAllDay = event.isAllDay,
            targetCalendarId = event.calendarId,
            targetCalendarKey = account?.selectionKey,
            targetGrantId = event.grantId,
            targetOrigin = event.origin,
            targetSource = event.source,
        )
    }

    private fun editableDraft(visit: Long): CalendarDraft? = _uiState.value.draft?.takeIf {
        it.visit == visit && !it.approvalPending && visit !in savingVisits
    }

    fun updateDraftField(visit: Long, field: CalendarDraftField, value: String): Boolean {
        val current = editableDraft(visit) ?: return false
        val notice = current.errorMessage?.takeIf { current.unconfirmedKey != null }
        val updated = when (field) {
            CalendarDraftField.TITLE -> current.copy(title = value, errorMessage = notice)
            CalendarDraftField.LOCATION -> current.copy(location = value, errorMessage = notice)
            CalendarDraftField.NOTES -> current.copy(description = value, errorMessage = notice)
        }
        updateScreen { it.copy(draft = updated) }
        return true
    }

    fun setDraftAllDay(visit: Long, allDay: Boolean): Boolean {
        val current = editableDraft(visit) ?: return false
        if (current.timingLocked) return false
        updateScreen { it.copy(draft = current.copy(isAllDay = allDay)) }
        return true
    }

    fun shiftDraftStartDate(visit: Long, deltaDays: Long): Boolean {
        val shifted = editableDraft(visit)?.shiftedBy(deltaDays) ?: return false
        updateScreen { it.copy(draft = shifted) }
        return true
    }

    fun stepDraftTime(visit: Long, step: CalendarTimeStep): Boolean {
        val draft = editableDraft(visit) ?: return false
        if (!step.available(draft)) return false
        return when (step) {
            CalendarTimeStep.EARLIER, CalendarTimeStep.LATER -> adjustDraftStartTime(visit, step.minutes)
            CalendarTimeStep.SHORTER, CalendarTimeStep.LONGER -> adjustDraftDuration(visit, step.minutes)
        }
    }

    fun adjustDraftStartTime(visit: Long, deltaMinutes: Int): Boolean {
        val current = editableDraft(visit) ?: return false
        if (current.timingLocked) return false
        val start = current.startDate.atTime(current.startHour, current.startMinute)
        val end = current.endDate.atTime(current.endHour, current.endMinute)
        val duration = java.time.Duration.between(start, end).toMinutes().takeIf { it > 0 } ?: 60L
        val nextStart = start.plusMinutes(deltaMinutes.toLong())
        val nextEnd = nextStart.plusMinutes(duration)
        if (!CalendarDateMath.supports(nextStart.toLocalDate()) || !CalendarDateMath.supports(nextEnd.toLocalDate())) return false
        updateScreen {
            it.copy(
                draft = current.copy(
                    startDate = nextStart.toLocalDate(),
                    startHour = nextStart.hour,
                    startMinute = nextStart.minute,
                    endDate = nextEnd.toLocalDate(),
                    endHour = nextEnd.hour,
                    endMinute = nextEnd.minute,
                ),
            )
        }
        return true
    }

    fun adjustDraftDuration(visit: Long, deltaMinutes: Int): Boolean {
        val current = editableDraft(visit) ?: return false
        if (current.timingLocked) return false
        val start = current.startDate.atTime(current.startHour, current.startMinute)
        val end = current.endDate.atTime(current.endHour, current.endMinute)
        val duration = java.time.Duration.between(start, end).toMinutes().takeIf { it > 0 } ?: 60L
        val nextEnd = start.plusMinutes((duration + deltaMinutes).coerceAtLeast(15L))
        if (!CalendarDateMath.supports(nextEnd.toLocalDate())) return false
        updateScreen {
            it.copy(draft = current.copy(endDate = nextEnd.toLocalDate(), endHour = nextEnd.hour, endMinute = nextEnd.minute))
        }
        return true
    }

    fun selectDraftCalendar(visit: Long, calendar: CalendarAccount): Boolean {
        val current = editableDraft(visit) ?: return false
        if (!current.canSelectCalendar || calendar !in _uiState.value.writableCalendars) return false
        updateScreen {
            it.copy(
                draft = current.copy(
                    targetCalendarId = calendar.id,
                    targetCalendarKey = calendar.selectionKey,
                    targetGrantId = calendar.grantId,
                    targetOrigin = calendar.origin,
                    targetSource = calendar.source,
                    errorMessage = null,
                ),
            )
        }
        return true
    }

    fun closeDraft(visit: Long? = null): Boolean {
        val current = _uiState.value.draft ?: return false
        if (visit != null && current.visit != visit) return false
        updateScreen { it.copy(draft = null) }
        return true
    }

    suspend fun saveDraft(visit: Long): CalendarEvent? {
        if (!savingVisits.add(visit)) return null
        return try {
            persistDraft(visit)
        } finally {
            savingVisits.remove(visit)
        }
    }

    private suspend fun persistDraft(visit: Long): CalendarEvent? {
        val current = _uiState.value.draft ?: return null
        if (current.visit != visit) return null
        if (current.approvalPending) return null
        if (!current.canSave) {
            updateScreen {
                it.copy(draft = current.copy(errorMessage = "Enter an event title."))
            }
            return null
        }

        val zone = zoneProvider()
        if (!CalendarDateMath.supports(current.startDate) || !CalendarDateMath.supports(current.endDate)) {
            updateScreen { it.copy(draft = current.copy(errorMessage = "Choose a valid event date.")) }
            return null
        }
        val (startMs, endMs) = CalendarDateMath.computeDraftEpochRange(current, zone) ?: return null
        if (!CalendarDateMath.supportsEpoch(startMs) || !CalendarDateMath.supportsEpoch(endMs)) {
            updateScreen { it.copy(draft = current.copy(errorMessage = "Choose a valid event time.")) }
            return null
        }
        val editing = current.editingEvent
        val state = _uiState.value
        val selectedAccount = state.writableCalendars.singleOrNull(current::matchesCalendar)
        val editingLocal = editing?.source == CalendarSource.DEVICE && !editing.fromProvider
        if ((editing != null && editing !in state.events) ||
            (!editingLocal && current.targetCalendarId != null && selectedAccount == null)
        ) {
            updateScreen {
                it.copy(draft = current.copy(errorMessage = "This event or calendar changed. Review it before saving."))
            }
            return null
        }
        val calId = current.targetCalendarId ?: selectedAccount?.id ?: "local-primary"
        val calName = selectedAccount?.displayName ?: editing?.calendarName ?: "Device Calendar"

        val isRemoteBacked = editing?.backedByAgent
            ?: (current.targetSource == CalendarSource.AGENT || current.targetSource == CalendarSource.GOOGLE_CLOUD)
        if (isRemoteBacked) {
            val wireId = CalendarSyncJsonParser.wireCalendarId(calId, current.targetOrigin) ?: "primary"
            val destinations = state.calendars.count {
                it.source != CalendarSource.DEVICE &&
                    (CalendarSyncJsonParser.wireCalendarId(it.id, it.origin) ?: "primary") == wireId &&
                    (current.targetGrantId.isNullOrBlank() || current.targetGrantId == it.grantId)
            }
            if (destinations != 1) {
                updateScreen { it.copy(draft = current.copy(errorMessage = "Choose a calendar with a unique account.")) }
                return null
            }
        }
        val localUid = current.writeNonce
        val candidate = CalendarEvent(
            id = editing?.id ?: "local-ev-$localUid",
            eventId = editing?.eventId ?: "local-$localUid",
            calendarId = calId,
            calendarName = calName,
            source = current.targetSource,
            title = current.title.trim(),
            description = current.description.trim(),
            location = current.location.trim(),
            startEpochMs = startMs,
            endEpochMs = endMs,
            isAllDay = current.isAllDay,
            recurrenceRule = editing?.recurrenceRule,
            editable = true,
            providerVersion = editing?.providerVersion,
            grantId = current.targetGrantId,
            cancellationMode = editing?.cancellationMode ?: CalendarEvent.DEFAULT_CANCELLATION_MODE,
            backedByAgent = isRemoteBacked,
            conferenceUrl = editing?.conferenceUrl,
            iCalUid = editing?.iCalUid,
            origin = current.targetOrigin,
        )

        var persistedEvent: CalendarEvent? = null
        if (isRemoteBacked) {
            val client = remoteSyncClient
            val key = (if (editing == null) CalendarMutation.CREATE else CalendarMutation.EDIT).key(candidate, zone)
            fun unresolved(notice: CalendarWriteUnconfirmed) {
                if (client !== remoteSyncClient) return
                updateScreen { latest ->
                    val draft = latest.draft
                    if (draft?.visit != visit) latest else latest.copy(
                        draft = draft.copy(errorMessage = notice.message, approvalPending = notice.approval, unconfirmedKey = key),
                    )
                }
            }
            if (current.unconfirmedKey != null && current.unconfirmedKey != key) {
                updateScreen { it.copy(draft = current.copy(errorMessage =
                    "An earlier save is unconfirmed. Check Calendar before starting a different change.")) }
                return null
            }
            val remoteSaved = try {
                if (editing != null) client.updateAgentEvent(candidate, zone) else client.createAgentEvent(candidate, zone)
            } catch (notice: CalendarWriteUnconfirmed) {
                unresolved(notice)
                return null
            } catch (e: CancellationException) {
                unresolved(CalendarWriteUnconfirmed())
                throw e
            } catch (_: Exception) {
                null
            }
            if (client !== remoteSyncClient) return null
            if (remoteSaved == null) {
                updateScreen {
                    if (it.draft !== current) return@updateScreen it
                    it.copy(
                        draft = current.copy(
                            errorMessage = if (editing != null) {
                                "Could not update event on Alpha Calendar."
                            } else {
                                "Could not save event to Alpha Calendar."
                            },
                        ),
                    )
                }
                return null
            }
            invalidateSnapshot()
            persistedEvent = remoteSaved
            remoteEventsCache = if (editing != null) {
                remoteEventsCache.map { if (it == editing) remoteSaved else it }
            } else {
                remoteEventsCache + remoteSaved
            }
        } else if (systemProvider.permissionsSnapshot().let { it.readCalendar && it.writeCalendar } && !editingLocal) {
            if (editing != null) {
                if (systemProvider.updateEvent(editing, candidate, zone)) {
                    persistedEvent = candidate
                }
            } else {
                val createdId = systemProvider.insertEvent(candidate, zone)
                if (createdId != null) {
                    persistedEvent = candidate.copy(id = "dev-$createdId", eventId = createdId)
                }
            }
        }

        var finalEvent = persistedEvent ?: candidate
        if (!isRemoteBacked && current.targetSource == CalendarSource.DEVICE) {
            if (persistedEvent == null) {
                val localOnly = editing?.id?.startsWith("local-ev-") ?: (current.targetCalendarId == null)
                if (!localOnly) {
                    updateScreen { state ->
                        if (state.draft !== current) state else state.copy(
                            draft = current.copy(errorMessage = "Could not save to the selected calendar."),
                        )
                    }
                    return null
                }
                if (localEventStore.upsertEvent(finalEvent) == null) {
                    updateScreen { state ->
                        if (state.draft !== current) state else state.copy(
                            draft = current.copy(errorMessage = "Could not save on this device. Check storage and try again."),
                        )
                    }
                    return null
                }
            }
            refreshLocalCalendar(YearMonth.from(current.startDate))
            if (persistedEvent != null) {
                val readback = deviceEventsCache.singleOrNull {
                    it.fromProvider && it.eventId == persistedEvent.eventId && it.startEpochMs == persistedEvent.startEpochMs &&
                        (current.targetCalendarId == null || it.calendarId == current.targetCalendarId)
                }
                if (readback != null) finalEvent = readback
            }
        }

        showDeviceMonth(_uiState.value.let { if (it.draft === current) YearMonth.from(current.startDate) else it.visibleMonth })
        val merged = CalendarDateMath.mergeEvents(deviceEventsCache, remoteEventsCache)
        updateScreen { state ->
            if (state.draft !== current) {
                val draft = state.draft
                return@updateScreen state.copy(
                    events = merged,
                    draft = if (draft?.visit == visit) draft.copy(
                        editingEvent = finalEvent,
                        originalTimes = finalEvent.wallTimes(zone),
                        targetCalendarId = finalEvent.calendarId,
                        targetCalendarKey = current.targetCalendarKey,
                        targetGrantId = finalEvent.grantId,
                        targetOrigin = finalEvent.origin,
                        targetSource = finalEvent.source,
                    ) else draft,
                )
            }
            val visible = merged.any { it.id == finalEvent.id && it.sameProviderEvent(finalEvent) }
            state.copy(
                events = merged,
                selectedDate = current.startDate,
                visibleMonth = YearMonth.from(current.startDate),
                selectedEventId = finalEvent.id.takeIf { visible },
                draft = null,
                dataSource = CalendarDataSource.READY,
                statusBanner = if (visible) null else RELOAD_SAVED_EVENT,
            )
        }
        widgetBroadcaster.notifyDayChanged()
        return finalEvent
    }

    suspend fun requestDeleteEvent(eventId: String): Boolean {
        val state = _uiState.value
        val target = state.events.singleOrNull { it.id == eventId && it.editable } ?: return false
        if (eventId in deletingEvents) return false
        val ticket = ++deletionRequest
        val review = if (target.fromProvider) systemProvider.inspectDeletion(target) else CalendarDeletionReview(target)
        val current = _uiState.value
        if (ticket != deletionRequest || target !in current.events || current.selectedEvent != state.selectedEvent) return false
        if (review == null || review.event != target || CalendarDeleteScope.entries.none(review::allows)) {
            updateScreen { it.copy(statusBanner = "Could not verify this event. Refresh your calendar and try again.") }
            return false
        }
        updateScreen { it.copy(pendingDeletion = review, statusBanner = null) }
        return true
    }

    fun cancelDeleteEvent() {
        ++deletionRequest
        updateScreen { it.copy(pendingDeletion = null) }
    }

    suspend fun confirmDeleteEvent(
        eventId: String,
        reviewed: CalendarDeletionReview? = _uiState.value.pendingDeletion,
        scope: CalendarDeleteScope = CalendarDeleteScope.EVENT,
    ): Boolean {
        val state = _uiState.value
        val review = state.pendingDeletion ?: return false
        val target = review.event
        if (review !== reviewed || !review.allows(scope) || target.id != eventId || !target.editable || target !in state.events) {
            return false
        }
        if (!deletingEvents.add(eventId)) return false
        return try {
            deleteEvent(review, scope)
        } finally {
            deletingEvents.remove(eventId)
        }
    }

    private suspend fun deleteEvent(review: CalendarDeletionReview, scope: CalendarDeleteScope): Boolean {
        val target = review.event
        val eventId = target.id
        when {
            target.backedByAgent || target.source == CalendarSource.AGENT || target.source == CalendarSource.GOOGLE_CLOUD -> {
                val client = remoteSyncClient
                val deleted = try {
                    client.deleteAgentEvent(target)
                } catch (notice: CalendarWriteUnconfirmed) {
                    if (client === remoteSyncClient) {
                        updateScreen { state ->
                            if (state.pendingDeletion !== review) state else state.copy(
                                pendingDeletion = null, statusBanner = notice.message,
                            )
                        }
                    }
                    return false
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
                if (client !== remoteSyncClient) return false
                if (!deleted) {
                    updateScreen { state ->
                        state.copy(
                            pendingDeletion = state.pendingDeletion?.takeUnless { it === review },
                            statusBanner = "Could not delete ${target.title}",
                        )
                    }
                    return false
                }
                invalidateSnapshot()
                remoteEventsCache = remoteEventsCache.filterNot { it == target }
            }
            target.source == CalendarSource.DEVICE -> {
                val result = when {
                    target.fromProvider -> systemProvider.deleteReviewed(review, scope)
                    localEventStore.deleteEvent(target.id) -> CalendarDeleteOutcome.REMOVED
                    else -> CalendarDeleteOutcome.CONFLICT
                }
                if (result != CalendarDeleteOutcome.REMOVED) {
                    updateScreen { state ->
                        if (state.pendingDeletion !== review) return@updateScreen state
                        state.copy(
                            pendingDeletion = null,
                            statusBanner = if (result == CalendarDeleteOutcome.UNKNOWN) {
                                "Deletion could not be confirmed. Refresh before trying again."
                            } else "Could not delete this event. Review the latest calendar and permissions.",
                        )
                    }
                    return false
                }
                if (target.fromProvider) refreshLocalCalendar()
                deviceEventsCache = deviceEventsCache.filterNot {
                    it == target || (scope == CalendarDeleteScope.SERIES && it.eventId == target.eventId &&
                        it.calendarId == target.calendarId && it.source == target.source)
                }
            }
        }
        val merged = CalendarDateMath.mergeEvents(deviceEventsCache, remoteEventsCache)
        updateScreen { state ->
            state.copy(
                events = merged,
                selectedEventId = state.selectedEventId?.takeIf { id -> merged.any { it.id == id } },
                pendingDeletion = state.pendingDeletion?.takeUnless { it === review },
                statusBanner = null,
            )
        }
        widgetBroadcaster.notifyDayChanged()
        return true
    }

    fun clearStatusBanner() {
        updateScreen { it.copy(statusBanner = null) }
    }

    companion object {
        const val COLD_OPEN_BROKER_WAIT_MS = 2_500L
        const val COLD_OPEN_SYNC_TIMEOUT_MS = 12_000L
    }
}

object CalendarContextBuilder {
    fun fromState(state: CalendarUiState, zone: ZoneId = ZoneId.systemDefault()): ForegroundContextSnapshot {
        val draft = state.draft
        val selected = state.selectedEvent
        val dayEvents = CalendarDateMath.eventsOnDate(state.events, state.selectedDate, zone)
        return when {
            state.reminderBusy -> ForegroundContextSnapshot(
                view = "calendar",
                route = "alpha://calendar",
                screen = "review",
                summary = "Calendar",
                sensitive = true,
            )
            state.selectedReminder != null -> ForegroundContextSnapshot(
                view = "calendar",
                route = "alpha://calendar/reminder",
                screen = "reminder",
                summary = "Reminder",
            )
            draft?.approvalPending == true -> ForegroundContextSnapshot(
                view = "calendar",
                route = "alpha://calendar/approval",
                screen = "approval_pending",
                summary = "Calendar change awaiting approval",
                sensitive = false,
                metadata = emptyMap(),
            )
            draft != null -> ForegroundContextSnapshot(
                view = "calendar",
                route = if (draft.isEditing) "alpha://calendar/edit" else "alpha://calendar/new",
                screen = if (draft.isEditing) "edit_event" else "new_event",
                summary = if (draft.isEditing) "Editing calendar event" else "Creating calendar event",
            )
            selected != null -> {
                val calendar = state.calendars.singleOrNull {
                    it.id == selected.calendarId && it.source == selected.source &&
                        it.grantId == selected.grantId && it.origin == selected.origin
                }
                val uniqueEvent = state.events.singleOrNull { it.id == selected.id }
                val selectedObject = if (calendar?.detailsVisible == true && uniqueEvent != null &&
                    selected.eventId.isNotBlank() && state.pendingDeletion == null
                ) {
                    SelectedObjectContext(
                        kind = "calendar-event",
                        id = selected.eventId,
                        revision = selected.providerVersion,
                        accountId = selected.grantId,
                    )
                } else null
                ForegroundContextSnapshot(
                    view = "calendar",
                    route = "alpha://calendar/event",
                    screen = "event_detail",
                    summary = "Calendar event details",
                    selectedObject = selectedObject,
                )
            }
            state.panel == CalendarPanel.Month -> ForegroundContextSnapshot(
                view = "calendar",
                route = "alpha://calendar/month",
                screen = "month",
                summary = "Calendar month picker",
                sensitive = false,
            )
            state.panel is CalendarPanel.Search -> ForegroundContextSnapshot(
                view = "calendar",
                route = "alpha://calendar/search",
                screen = "search",
                summary = "Calendar search",
                sensitive = false,
            )
            else -> ForegroundContextSnapshot(
                view = "calendar",
                route = "alpha://calendar/${state.viewMode.name.lowercase(Locale.ROOT)}?date=${state.selectedDate}",
                screen = state.viewMode.name.lowercase(Locale.ROOT),
                summary = if (dayEvents.isEmpty() && (state.reminders.isNotEmpty() || state.emptyNotice != null)) "Calendar · ${state.selectedDate}"
                    else "${state.selectedDate}: ${state.syncStatus.readNotice ?: formatCalendarEventCount(dayEvents.size)}",
                sensitive = false,
                metadata = mapOf(
                    "viewMode" to state.viewMode.name.lowercase(Locale.ROOT),
                    "selectedDate" to state.selectedDate.toString(),
                    "dayEventCount" to dayEvents.size.toString(),
                    "agentSynced" to (state.syncStatus.agentConnected && state.syncStatus.readNotice == null).toString(),
                    "cloudSynced" to (state.syncStatus.cloudConnected && state.syncStatus.readNotice == null).toString(),
                    "incomplete" to (state.syncStatus.incomplete || state.syncStatus.deviceIncomplete || state.syncStatus.remindersIncomplete).toString(),
                ),
            )
        }
    }
}

object CalendarAgentOpenHandler {
    suspend fun apply(
        store: CalendarStore,
        verified: VerifiedAgentOpen,
        zone: ZoneId = ZoneId.systemDefault(),
        brokerWaitTimeoutMs: Long = CalendarStore.COLD_OPEN_BROKER_WAIT_MS,
        syncTimeoutMs: Long = CalendarStore.COLD_OPEN_SYNC_TIMEOUT_MS,
        confirmDraft: suspend (CalendarDraft) -> Boolean = { false },
        isCurrent: () -> Boolean = { true },
    ): Boolean {
        if (store.uiState.value.selectedReminder != null) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        if (verified.uri == ai.alphacompute.ipc.AlphaCalendarEdit.URI) {
            return CalendarAgentEdit.open(store, verified, zone, syncTimeoutMs, confirmDraft, isCurrent)
        }
        fun refuse(): Boolean {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        val target = verified.parseTarget()
        val state = store.uiState.value
        if (!isCurrent() || state.draft != null || state.pendingDeletion != null ||
            target == null || !AlphaAgentOpenRouter.hostMatchesView(target.host, "calendar")
        ) return refuse()
        val segment = target.firstSegment()?.lowercase(Locale.ROOT)
        val parsedDate = target.queryOrPayload("date")?.let { raw ->
            runCatching { LocalDate.parse(raw) }.getOrNull()?.takeIf(CalendarDateMath::supports) ?: return refuse()
        }
        val handled = when (segment) {
            null, "", "month" -> {
                store.closeEventDetail()
                store.selectViewMode(CalendarViewMode.MONTH)
                parsedDate?.let(store::selectDate)
                true
            }
            "agenda" -> {
                store.closeEventDetail()
                store.selectViewMode(CalendarViewMode.AGENDA)
                parsedDate?.let(store::selectDate)
                true
            }
            "day", "today" -> {
                store.closeEventDetail()
                store.selectViewMode(CalendarViewMode.DAY)
                if (segment == "today") {
                    store.jumpToToday()
                } else {
                    parsedDate?.let(store::selectDate)
                }
                true
            }
            "new", "create" -> {
                fun readTime(value: String) = value.toLongOrNull()?.takeIf(CalendarDateMath::supportsEpoch)
                    ?.let { Instant.ofEpochMilli(it).atZone(zone) }
                val startZoned = target.queryOrPayload("startMs", "begin")?.let { readTime(it) ?: return refuse() }
                val endZoned = target.queryOrPayload("endMs", "end")?.let { readTime(it) ?: return refuse() }
                val date = parsedDate ?: startZoned?.toLocalDate() ?: store.uiState.value.selectedDate
                store.openNewEventDraft(
                    date = date,
                    startHour = startZoned?.hour ?: 9,
                    startMinute = startZoned?.minute ?: 0,
                    endDate = endZoned?.toLocalDate() ?: date,
                    endHour = endZoned?.hour ?: ((startZoned?.hour ?: 9) + 1),
                    endMinute = endZoned?.minute ?: (startZoned?.minute ?: 0),
                    prefillTitle = target.queryOrPayload("title").orEmpty(),
                    prefillLocation = target.queryOrPayload("location", "place").orEmpty(),
                    prefillDescription = target.queryOrPayload("description", "notes").orEmpty(),
                )
                true
            }
            "event", "view" -> {
                val id = target.secondSegment() ?: target.queryOrPayload("id", "eventId")
                if (id == null) {
                    false
                } else {
                    try {
                        store.openEventEnsuringLoaded(
                            eventId = id,
                            brokerWaitTimeoutMs = brokerWaitTimeoutMs,
                            syncTimeoutMs = syncTimeoutMs,
                            dateHint = parsedDate,
                            isCurrent = isCurrent,
                        )
                    } catch (e: CancellationException) {
                        verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                        throw e
                    }
                }
            }
            else -> false
        }
        if (handled) {
            val resultJson = """{"view":"calendar","route":"${BinderJsonCodec.escape(verified.uri)}"}"""
            verified.reply(true, resultJson, null)
        } else return refuse()
        return true
    }
}

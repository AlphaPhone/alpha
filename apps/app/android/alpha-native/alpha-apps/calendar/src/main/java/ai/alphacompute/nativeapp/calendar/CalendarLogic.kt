package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.net.URI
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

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

data class CalendarAccount(
    val id: String,
    val displayName: String,
    val accountName: String,
    val source: CalendarSource,
    val writable: Boolean,
    val isPrimary: Boolean = false,
    val grantId: String? = null,
) {
    val selectionKey: String
        get() = buildCalendarSelectionKey(
            source = source,
            grantId = grantId,
            accountName = accountName,
            calendarId = id,
        )
}

internal fun buildCalendarSelectionKey(
    source: CalendarSource,
    grantId: String?,
    accountName: String?,
    calendarId: String,
): String {
    val normalizedGrant = grantId?.trim()?.takeIf { it.isNotEmpty() }
    val normalizedAccount = accountName?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
    val scope = when {
        normalizedGrant != null -> "grant:$normalizedGrant"
        normalizedAccount != null -> "acct:$normalizedAccount"
        else -> ""
    }
    return "${source.name}|$scope|${calendarId.trim()}"
}

internal fun dedupeCalendars(calendars: List<CalendarAccount>): List<CalendarAccount> {
    val merged = LinkedHashMap<String, CalendarAccount>()
    for (calendar in calendars) {
        val key = calendar.selectionKey
        val existing = merged[key]
        if (existing == null) {
            merged[key] = calendar
        } else {
            val preferIncoming = (!existing.writable && calendar.writable) ||
                (existing.writable == calendar.writable && !existing.isPrimary && calendar.isPrimary)
            if (preferIncoming) {
                merged[key] = calendar
            }
        }
    }
    return merged.values.toList()
}

internal fun formatCalendarPickerLabel(
    calendar: CalendarAccount,
    allCalendars: List<CalendarAccount>,
): String {
    val baseName = calendar.displayName.trim().ifEmpty {
        calendar.accountName.trim().ifEmpty { calendar.source.label }
    }
    val hasDuplicateName = allCalendars.count { other ->
        val otherName = other.displayName.trim().ifEmpty {
            other.accountName.trim().ifEmpty { other.source.label }
        }
        otherName.equals(baseName, ignoreCase = true)
    } > 1
    if (!hasDuplicateName) return baseName
    val acct = calendar.accountName.trim()
    if (acct.isNotEmpty() && !acct.equals(baseName, ignoreCase = true)) {
        return "$baseName ($acct)"
    }
    val grant = calendar.grantId?.trim().orEmpty()
    if (grant.isNotEmpty()) {
        return "$baseName (${calendar.source.label} - ${grant.take(8)})"
    }
    return "$baseName (${calendar.source.label})"
}

data class CalendarEvent(
    val id: String,
    val eventId: String,
    val calendarId: String,
    val calendarName: String,
    val source: CalendarSource,
    val title: String,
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
    val backedByLifeOps: Boolean = source == CalendarSource.AGENT,
    val conferenceUrl: String? = null,
) {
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
    val targetSource: CalendarSource = CalendarSource.DEVICE,
    val targetGrantId: String? = null,
    val targetAccountName: String? = null,
    val targetCalendarKey: String? = null,
    val errorMessage: String? = null,
) {
    val isEditing: Boolean
        get() = editingEvent != null

    val canSave: Boolean
        get() = title.trim().isNotEmpty()

    fun matchesCalendar(calendar: CalendarAccount): Boolean {
        val explicitKey = targetCalendarKey?.takeIf { it.isNotBlank() }
        if (explicitKey != null) {
            return calendar.selectionKey == explicitKey
        }
        val targetId = targetCalendarId ?: return false
        if (calendar.id != targetId || calendar.source != targetSource) return false
        val expectedGrant = targetGrantId?.trim()?.takeIf { it.isNotEmpty() }
        if (expectedGrant != null) {
            return calendar.grantId?.trim() == expectedGrant
        }
        val expectedAccount = targetAccountName?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        if (expectedAccount != null) {
            return calendar.accountName.trim().lowercase(Locale.ROOT) == expectedAccount
        }
        return true
    }
}

sealed interface CalendarDraftControl {
    val label: String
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
        if (draft.isAllDay) return false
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
)

sealed interface CalendarPanel {
    data object Closed : CalendarPanel
    data object Month : CalendarPanel
    data class Search(val query: String = "") : CalendarPanel
}

data class CalendarUiState(
    val viewMode: CalendarViewMode = CalendarViewMode.DAY,
    val panel: CalendarPanel = CalendarPanel.Closed,
    val selectedDate: LocalDate = LocalDate.now(),
    val visibleMonth: YearMonth = YearMonth.now(),
    val calendars: List<CalendarAccount> = emptyList(),
    val events: List<CalendarEvent> = emptyList(),
    val selectedEventId: String? = null,
    val draft: CalendarDraft? = null,
    val pendingDeleteEventId: String? = null,
    val permissions: CalendarPermissionsSnapshot = CalendarPermissionsSnapshot(),
    val dataSource: CalendarDataSource = CalendarDataSource.PERMISSION_REQUIRED,
    val syncStatus: CalendarSyncStatus = CalendarSyncStatus(),
    val statusBanner: String? = null,
    val screenRevision: Long = 0L,
) {
    val selectedEvent: CalendarEvent?
        get() = selectedEventId?.let { id -> events.firstOrNull { it.id == id } }

    val pendingDeleteEvent: CalendarEvent?
        get() = pendingDeleteEventId?.let { id -> events.firstOrNull { it.id == id } }

    val writableCalendars: List<CalendarAccount>
        get() = dedupeCalendars(calendars).filter { it.writable }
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
    private const val MAX_URL_LENGTH = 2_048
    private val httpsUrlRegex = Regex("""https://[^\s<>"'`]+""", RegexOption.IGNORE_CASE)
    private val ipv4Regex = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")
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
        extractFromText(event.conferenceUrl, requireKnownHost = false)?.let { return it }
        extractFromText(event.location, requireKnownHost = true)?.let { return it }
        extractFromText(event.description, requireKnownHost = true)?.let { return it }
        return null
    }

    fun sanitizeMeetingUrl(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty().trimEnd(*trailingPunctuation)
        if (trimmed.isEmpty() || trimmed.length > MAX_URL_LENGTH) return null
        if (trimmed.any { it.isISOControl() || it.isWhitespace() }) return null
        val uri = try {
            URI(trimmed)
        } catch (_: Throwable) {
            return null
        }
        if (!"https".equals(uri.scheme, ignoreCase = true)) return null
        if (!uri.rawUserInfo.isNullOrEmpty() || !uri.userInfo.isNullOrEmpty()) return null
        val host = uri.host?.trim()?.trimEnd('.')?.lowercase(Locale.ROOT).orEmpty()
        if (host.isEmpty() || !host.contains('.') || host == "localhost" || host.endsWith(".local")) return null
        if (ipv4Regex.matches(host) || host.contains(':')) return null
        return uri.toASCIIString()
    }

    private fun extractFromText(raw: String?, requireKnownHost: Boolean): CalendarMeetingLink? {
        if (raw.isNullOrBlank()) return null
        for (match in httpsUrlRegex.findAll(raw)) {
            val safeUrl = sanitizeMeetingUrl(match.value) ?: continue
            val host = try {
                URI(safeUrl).host?.trim()?.trimEnd('.')?.lowercase(Locale.ROOT).orEmpty()
            } catch (_: Throwable) {
                continue
            }
            val knownProvider = matchProviderLabel(host)
            if (knownProvider != null) {
                return CalendarMeetingLink(url = safeUrl, providerLabel = knownProvider)
            }
            if (!requireKnownHost) {
                return CalendarMeetingLink(url = safeUrl, providerLabel = "Video meeting")
            }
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

    fun formatHourMinute(hour: Int, minute: Int): String {
        val safeHour = hour.coerceIn(0, 23)
        val safeMinute = minute.coerceIn(0, 59)
        return LocalTime.of(safeHour, safeMinute).format(timeFormatter)
    }

    fun formatEventTimeRange(event: CalendarEvent, zone: ZoneId): String {
        if (event.isAllDay) return "All day"
        val start = formatTime(event.startEpochMs, zone)
        val end = formatTime(event.endEpochMs, zone)
        return "$start - $end"
    }

    fun buildMonthGrid(month: YearMonth): List<LocalDate> {
        val firstOfMonth = month.atDay(1)
        val leadingDays = firstOfMonth.dayOfWeek.value % 7
        val gridStart = firstOfMonth.minusDays(leadingDays.toLong())
        return (0 until 42).map { offset -> gridStart.plusDays(offset.toLong()) }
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

    fun queryWindowForMonth(month: YearMonth, zone: ZoneId): Pair<Long, Long> {
        val start = month.minusMonths(1).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val end = month.plusMonths(2).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return start to end
    }

    fun eventOccursOnDate(event: CalendarEvent, date: LocalDate, zone: ZoneId): Boolean {
        return if (event.isAllDay) {
            val startDate = Instant.ofEpochMilli(event.startEpochMs).atZone(ZoneOffset.UTC).toLocalDate()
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
        val days = buildMonthGrid(month)
        for (day in days) {
            if (events.any { eventOccursOnDate(it, day, zone) }) {
                result += day
            }
        }
        return result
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

    fun computeDraftEpochRange(draft: CalendarDraft, zone: ZoneId): Pair<Long, Long> {
        if (draft.isAllDay) {
            val startUtc = draft.startDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            val endDay = if (draft.endDate.isBefore(draft.startDate)) draft.startDate else draft.endDate
            val endUtc = endDay.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            return startUtc to endUtc
        }
        val startDt = LocalDateTime.of(
            draft.startDate,
            LocalTime.of(draft.startHour.coerceIn(0, 23), draft.startMinute.coerceIn(0, 59)),
        )
        val rawEndDt = LocalDateTime.of(
            draft.endDate,
            LocalTime.of(draft.endHour.coerceIn(0, 23), draft.endMinute.coerceIn(0, 59)),
        )
        val startMs = startDt.atZone(zone).toInstant().toEpochMilli()
        val rawEndMs = rawEndDt.atZone(zone).toInstant().toEpochMilli()
        val endMs = if (rawEndMs > startMs) rawEndMs else startMs + 3_600_000L
        return startMs to endMs
    }

    fun mergeEvents(
        deviceEvents: List<CalendarEvent>,
        remoteEvents: List<CalendarEvent>,
    ): List<CalendarEvent> {
        val merged = LinkedHashMap<String, CalendarEvent>()
        val signatures = HashSet<String>()
        for (ev in deviceEvents) {
            merged[ev.id] = ev
            signatures += dedupeSignature(ev)
        }
        for (ev in remoteEvents) {
            val sig = dedupeSignature(ev)
            if (!merged.containsKey(ev.id) && !signatures.contains(sig)) {
                merged[ev.id] = ev
                signatures += sig
            }
        }
        return merged.values.sortedWith(
            compareBy<CalendarEvent> { it.startEpochMs }
                .thenByDescending { it.isAllDay }
                .thenBy { it.title.lowercase(Locale.ROOT) },
        )
    }

    private fun dedupeSignature(event: CalendarEvent): String {
        val startBucket = event.startEpochMs / 60_000L
        return "${event.title.trim().lowercase(Locale.ROOT)}|$startBucket|${event.isAllDay}"
    }
}

data class CalendarTimelineBlock(
    val event: CalendarEvent,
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
    ): List<CalendarTimelineBlock> {
        val dayStartMs = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val dayEndMs = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val timed = events
            .filterNot { it.isAllDay }
            .map { event ->
                val clampedStart = maxOf(event.startEpochMs, dayStartMs)
                val clampedEnd = minOf(maxOf(event.endEpochMs, clampedStart + 15 * 60_000L), dayEndMs)
                val startH = ((clampedStart - dayStartMs) / 3_600_000.0).toFloat().coerceIn(0f, 23.75f)
                val durH = ((clampedEnd - clampedStart) / 3_600_000.0).toFloat().coerceAtLeast(0.5f)
                Triple(event, startH, durH)
            }
            .sortedWith(compareBy<Triple<CalendarEvent, Float, Float>> { it.second }.thenByDescending { it.third })

        if (timed.isEmpty()) return emptyList()

        val result = mutableListOf<CalendarTimelineBlock>()
        val cluster = mutableListOf<Triple<CalendarEvent, Float, Float>>()
        var clusterEnd = 0f

        fun flushCluster() {
            if (cluster.isEmpty()) return
            val laneEnds = mutableListOf<Float>()
            val assigned = mutableListOf<Pair<Triple<CalendarEvent, Float, Float>, Int>>()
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
        return last.toLongOrNull()?.takeIf { it > 0L }
    }
}

class CalendarStore(
    private val systemProvider: CalendarSystemProvider = NoOpCalendarSystemProvider(),
    private val remoteSyncClient: CalendarRemoteSyncClient = NoOpCalendarRemoteSyncClient,
    private val widgetBroadcaster: DayWidgetBroadcaster = NoOpDayWidgetBroadcaster,
    private val localEventStore: LocalCalendarEventStore = InMemoryLocalCalendarEventStore(),
    private val zoneProvider: () -> ZoneId = { ZoneId.systemDefault() },
    private val todayProvider: () -> LocalDate = { LocalDate.now(zoneProvider()) },
) {
    private val initialDate = todayProvider()
    private val _uiState = MutableStateFlow(
        CalendarUiState(
            selectedDate = initialDate,
            visibleMonth = YearMonth.from(initialDate),
        ),
    )
    val uiState: StateFlow<CalendarUiState> = _uiState.asStateFlow()

    private var deviceEventsCache: List<CalendarEvent> = emptyList()
    private var remoteEventsCache: List<CalendarEvent> = emptyList()
    private var deviceCalendarsCache: List<CalendarAccount> = emptyList()
    private var remoteCalendarsCache: List<CalendarAccount> = emptyList()
    private var nextDraftVisit = 1L

    private inline fun updateScreen(change: (CalendarUiState) -> CalendarUiState) {
        _uiState.update { current ->
            val next = change(current)
            if (next == current) current else next.copy(screenRevision = current.screenRevision + 1)
        }
    }

    fun refreshLocalCalendar() {
        val zone = zoneProvider()
        val perms = systemProvider.permissionsSnapshot()
        val (windowStart, windowEnd) = CalendarDateMath.queryWindowForMonth(_uiState.value.visibleMonth, zone)
        val localStoredEvents = localEventStore.readEvents(windowStart, windowEnd)
        if (!perms.readCalendar) {
            deviceEventsCache = localStoredEvents
            val combinedCalendars = dedupeCalendars(remoteCalendarsCache)
            val combinedEvents = CalendarDateMath.mergeEvents(deviceEventsCache, remoteEventsCache)
            updateScreen { state ->
                state.copy(
                    permissions = perms,
                    dataSource = if (combinedEvents.isNotEmpty()) CalendarDataSource.READY else CalendarDataSource.PERMISSION_REQUIRED,
                    calendars = combinedCalendars,
                    events = combinedEvents,
                    draft = reconcileDraftTarget(state.draft, combinedCalendars),
                )
            }
            return
        }
        deviceCalendarsCache = systemProvider.readCalendars().orEmpty()
        val providerEvents = systemProvider.readEvents(windowStart, windowEnd).orEmpty()
        deviceEventsCache = CalendarDateMath.mergeEvents(providerEvents, localStoredEvents)
        val combinedCalendars = dedupeCalendars(deviceCalendarsCache + remoteCalendarsCache)
        val combinedEvents = CalendarDateMath.mergeEvents(deviceEventsCache, remoteEventsCache)
        updateScreen { state ->
            val keepSelected = state.selectedEventId?.takeIf { id -> combinedEvents.any { it.id == id } }
            state.copy(
                permissions = perms,
                dataSource = CalendarDataSource.READY,
                calendars = combinedCalendars,
                events = combinedEvents,
                selectedEventId = keepSelected,
                draft = reconcileDraftTarget(state.draft, combinedCalendars),
            )
        }
    }

    suspend fun syncRemoteSources() {
        val zone = zoneProvider()
        val (windowStart, windowEnd) = CalendarDateMath.queryWindowForMonth(_uiState.value.visibleMonth, zone)
        updateScreen { it.copy(syncStatus = it.syncStatus.copy(isSyncing = true)) }
        val result = try {
            remoteSyncClient.fetchRemoteSnapshot(windowStart, windowEnd, zone)
        } catch (e: CancellationException) {
            updateScreen { it.copy(syncStatus = it.syncStatus.copy(isSyncing = false)) }
            throw e
        } catch (_: Throwable) {
            null
        }
        if (result == null) {
            updateScreen { it.copy(syncStatus = it.syncStatus.copy(isSyncing = false)) }
            return
        }
        remoteCalendarsCache = result.calendars
        remoteEventsCache = result.events
        val combinedCalendars = dedupeCalendars(deviceCalendarsCache + remoteCalendarsCache)
        val combinedEvents = CalendarDateMath.mergeEvents(deviceEventsCache, remoteEventsCache)
        val perms = systemProvider.permissionsSnapshot()
        updateScreen { state ->
            val keepSelected = state.selectedEventId?.takeIf { id -> combinedEvents.any { it.id == id } }
            state.copy(
                calendars = combinedCalendars,
                events = combinedEvents,
                selectedEventId = keepSelected,
                draft = reconcileDraftTarget(state.draft, combinedCalendars),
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
                    lastSyncedLabel = when {
                        result.agentConnected || result.cloudConnected -> "Synced"
                        else -> null
                    },
                ),
            )
        }
    }

    fun selectViewMode(mode: CalendarViewMode) {
        updateScreen {
            it.copy(
                viewMode = mode,
                panel = if (mode == CalendarViewMode.MONTH) CalendarPanel.Month else CalendarPanel.Closed,
                statusBanner = null,
            )
        }
    }

    fun selectDate(date: LocalDate) {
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
            refreshLocalCalendar()
        }
    }

    fun jumpToToday() {
        selectDate(today())
        if (_uiState.value.panel == CalendarPanel.Month) closeCalendarPanel()
    }

    internal fun today(): LocalDate = todayProvider()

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
        closeCalendarPanel()
    }

    fun shiftMonthPicker(delta: Int) {
        selectDate(_uiState.value.selectedDate.plusMonths(delta.toLong()))
    }

    fun openEvent(eventId: String): Boolean {
        val target = _uiState.value.events.firstOrNull { it.id == eventId || it.eventId == eventId }
            ?: return false
        val eventDate = if (target.isAllDay) {
            Instant.ofEpochMilli(target.startEpochMs).atZone(ZoneOffset.UTC).toLocalDate()
        } else {
            Instant.ofEpochMilli(target.startEpochMs).atZone(zoneProvider()).toLocalDate()
        }
        updateScreen {
            it.copy(
                selectedDate = eventDate,
                visibleMonth = YearMonth.from(eventDate),
                selectedEventId = target.id,
                draft = null,
                pendingDeleteEventId = null,
            )
        }
        return true
    }

    suspend fun openEventEnsuringLoaded(
        eventId: String,
        brokerWaitTimeoutMs: Long = COLD_OPEN_BROKER_WAIT_MS,
        syncTimeoutMs: Long = COLD_OPEN_SYNC_TIMEOUT_MS,
    ): Boolean {
        val cleaned = eventId.trim()
        if (cleaned.isEmpty()) return false
        if (openEvent(cleaned)) return true

        val localMatch = localEventStore.readEventById(cleaned) ?: systemProvider.readEventById(cleaned)
        if (localMatch != null) {
            adoptAndOpenEvent(localMatch, isRemote = false)
            return true
        }

        val waitMs = brokerWaitTimeoutMs.coerceAtLeast(0L)
        if (waitMs > 0L) {
            withTimeoutOrNull(waitMs) {
                remoteSyncClient.awaitConnected(waitMs)
            }
        }
        val syncMs = syncTimeoutMs.coerceAtLeast(0L)
        if (syncMs > 0L) {
            withTimeoutOrNull(syncMs) {
                syncRemoteSources()
            }
        } else {
            syncRemoteSources()
        }
        if (openEvent(cleaned)) return true

        val zone = zoneProvider()
        val today = todayProvider()
        val wideStart = today.minusDays(30).atStartOfDay(zone).toInstant().toEpochMilli()
        val wideEnd = today.plusDays(365).atStartOfDay(zone).toInstant().toEpochMilli()
        val wideSnapshot = try {
            if (syncMs > 0L) {
                withTimeoutOrNull(syncMs) {
                    remoteSyncClient.fetchRemoteSnapshot(wideStart, wideEnd, zone)
                }
            } else {
                remoteSyncClient.fetchRemoteSnapshot(wideStart, wideEnd, zone)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        val wideMatch = wideSnapshot?.events?.firstOrNull { it.id == cleaned || it.eventId == cleaned }
            ?: return false
        adoptAndOpenEvent(wideMatch, isRemote = true)
        return true
    }

    private fun adoptAndOpenEvent(event: CalendarEvent, isRemote: Boolean) {
        val eventDate = if (event.isAllDay) {
            Instant.ofEpochMilli(event.startEpochMs).atZone(ZoneOffset.UTC).toLocalDate()
        } else {
            Instant.ofEpochMilli(event.startEpochMs).atZone(zoneProvider()).toLocalDate()
        }
        selectDate(eventDate)
        if (isRemote) {
            if (remoteEventsCache.none { it.id == event.id }) {
                remoteEventsCache = remoteEventsCache + event
            }
        } else {
            if (deviceEventsCache.none { it.id == event.id }) {
                deviceEventsCache = deviceEventsCache + event
            }
        }
        val merged = CalendarDateMath.mergeEvents(deviceEventsCache, remoteEventsCache)
        _uiState.update { state ->
            state.copy(
                selectedDate = eventDate,
                visibleMonth = YearMonth.from(eventDate),
                events = merged,
                selectedEventId = event.id,
                draft = null,
                pendingDeleteEventId = null,
                dataSource = CalendarDataSource.READY,
            )
        }
    }

    fun closeEventDetail() {
        updateScreen { it.copy(selectedEventId = null, pendingDeleteEventId = null) }
    }

    fun openNewEventDraft(
        date: LocalDate = _uiState.value.selectedDate,
        startHour: Int = 9,
        startMinute: Int = 0,
        endDate: LocalDate = date,
        endHour: Int = (startHour + 1).coerceAtMost(23),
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
                    endDate = if (endDate.isBefore(date)) date else endDate,
                    endHour = endHour.coerceIn(0, 23),
                    endMinute = endMinute.coerceIn(0, 59),
                    isAllDay = isAllDay,
                    targetCalendarId = preferredCal?.id,
                    targetSource = preferredCal?.source ?: CalendarSource.DEVICE,
                    targetGrantId = preferredCal?.grantId,
                    targetAccountName = preferredCal?.accountName,
                    targetCalendarKey = preferredCal?.selectionKey,
                ),
                pendingDeleteEventId = null,
                statusBanner = null,
            )
        }
        return visit
    }

    fun openEditEventDraft(eventId: String): Long? {
        val event = _uiState.value.events.firstOrNull { it.id == eventId && it.editable } ?: return null
        val zone = zoneProvider()
        val visit = nextDraftVisit++
        val startDate: LocalDate
        val endDate: LocalDate
        val startHour: Int
        val startMinute: Int
        val endHour: Int
        val endMinute: Int
        if (event.isAllDay) {
            startDate = Instant.ofEpochMilli(event.startEpochMs).atZone(ZoneOffset.UTC).toLocalDate()
            val exclusiveEnd = Instant.ofEpochMilli(event.endEpochMs).atZone(ZoneOffset.UTC).toLocalDate()
            endDate = if (exclusiveEnd.isAfter(startDate)) exclusiveEnd.minusDays(1) else startDate
            startHour = 9
            startMinute = 0
            endHour = 10
            endMinute = 0
        } else {
            val s = Instant.ofEpochMilli(event.startEpochMs).atZone(zone)
            val e = Instant.ofEpochMilli(event.endEpochMs).atZone(zone)
            startDate = s.toLocalDate()
            endDate = e.toLocalDate()
            startHour = s.hour
            startMinute = s.minute
            endHour = e.hour
            endMinute = e.minute
        }
        val matchedAccount = findCalendarAccountForEvent(event, _uiState.value.calendars)
        val fallbackKey = event.grantId?.trim()?.takeIf { it.isNotEmpty() }?.let { grant ->
            buildCalendarSelectionKey(
                source = event.source,
                grantId = grant,
                accountName = null,
                calendarId = event.calendarId,
            )
        }
        updateScreen {
            it.copy(
                draft = CalendarDraft(
                    visit = visit,
                    editingEvent = event,
                    title = event.title,
                    location = event.location,
                    description = event.description,
                    startDate = startDate,
                    startHour = startHour,
                    startMinute = startMinute,
                    endDate = endDate,
                    endHour = endHour,
                    endMinute = endMinute,
                    isAllDay = event.isAllDay,
                    targetCalendarId = matchedAccount?.id ?: event.calendarId,
                    targetSource = matchedAccount?.source ?: event.source,
                    targetGrantId = matchedAccount?.grantId ?: event.grantId,
                    targetAccountName = matchedAccount?.accountName,
                    targetCalendarKey = matchedAccount?.selectionKey ?: fallbackKey,
                ),
                pendingDeleteEventId = null,
                statusBanner = null,
            )
        }
        return visit
    }

    fun updateDraftField(visit: Long, field: CalendarDraftField, value: String): Boolean {
        val current = _uiState.value.draft ?: return false
        if (current.visit != visit) return false
        val updated = when (field) {
            CalendarDraftField.TITLE -> current.copy(title = value, errorMessage = null)
            CalendarDraftField.LOCATION -> current.copy(location = value, errorMessage = null)
            CalendarDraftField.NOTES -> current.copy(description = value, errorMessage = null)
        }
        updateScreen { it.copy(draft = updated) }
        return true
    }

    fun setDraftAllDay(visit: Long, allDay: Boolean): Boolean {
        val current = _uiState.value.draft ?: return false
        if (current.visit != visit) return false
        updateScreen { it.copy(draft = current.copy(isAllDay = allDay)) }
        return true
    }

    fun shiftDraftStartDate(visit: Long, deltaDays: Long): Boolean {
        val current = _uiState.value.draft ?: return false
        if (current.visit != visit) return false
        val newStart = current.startDate.plusDays(deltaDays)
        val newEnd = current.endDate.plusDays(deltaDays)
        updateScreen { it.copy(draft = current.copy(startDate = newStart, endDate = newEnd)) }
        return true
    }

    fun stepDraftTime(visit: Long, step: CalendarTimeStep): Boolean {
        val draft = _uiState.value.draft ?: return false
        if (draft.visit != visit || !step.available(draft)) return false
        return when (step) {
            CalendarTimeStep.EARLIER, CalendarTimeStep.LATER -> adjustDraftStartTime(visit, step.minutes)
            CalendarTimeStep.SHORTER, CalendarTimeStep.LONGER -> adjustDraftDuration(visit, step.minutes)
        }
    }

    private fun adjustDraftStartTime(visit: Long, deltaMinutes: Int): Boolean {
        val current = _uiState.value.draft ?: return false
        if (current.visit != visit) return false
        val startTotal = current.startHour * 60 + current.startMinute + deltaMinutes
        val duration = ((current.endHour * 60 + current.endMinute) - (current.startHour * 60 + current.startMinute))
            .let { if (it in 15..720) it else 60 }
        val endTotal = (startTotal + duration).coerceAtMost(LATEST_DRAFT_END)
        updateScreen {
            it.copy(
                draft = current.copy(
                    startHour = startTotal / 60,
                    startMinute = startTotal % 60,
                    endHour = endTotal / 60,
                    endMinute = endTotal % 60,
                ),
            )
        }
        return true
    }

    fun adjustDraftDuration(visit: Long, deltaMinutes: Int): Boolean {
        val current = _uiState.value.draft ?: return false
        if (current.visit != visit) return false
        val startTotal = current.startHour * 60 + current.startMinute
        val currentEnd = current.endHour * 60 + current.endMinute
        if (startTotal + 15 > LATEST_DRAFT_END) return false
        val nextEnd = (currentEnd + deltaMinutes).coerceIn(startTotal + 15, LATEST_DRAFT_END)
        updateScreen {
            it.copy(
                draft = current.copy(
                    endHour = nextEnd / 60,
                    endMinute = nextEnd % 60,
                ),
            )
        }
        return true
    }

    fun selectDraftCalendar(visit: Long, calendar: CalendarAccount): Boolean {
        val current = _uiState.value.draft ?: return false
        if (current.visit != visit || current.isEditing || !calendar.writable) return false
        if (_uiState.value.writableCalendars.none { it.selectionKey == calendar.selectionKey }) return false
        updateScreen {
            it.copy(
                draft = current.copy(
                    targetCalendarId = calendar.id,
                    targetSource = calendar.source,
                    targetGrantId = calendar.grantId,
                    targetAccountName = calendar.accountName,
                    targetCalendarKey = calendar.selectionKey,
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
        val current = _uiState.value.draft ?: return null
        if (current.visit != visit) return null
        if (!current.canSave) {
            updateScreen {
                it.copy(draft = current.copy(errorMessage = "Enter an event title."))
            }
            return null
        }

        val zone = zoneProvider()
        val (startMs, endMs) = CalendarDateMath.computeDraftEpochRange(current, zone)
        val editing = current.editingEvent
        val calendars = _uiState.value.calendars
        val selectedAccount = resolveDraftCalendarAccount(current, calendars)
        val localDefault = current.targetSource == CalendarSource.DEVICE &&
            (current.targetCalendarId == null || current.targetCalendarId == "local-primary")
        if (!localDefault && selectedAccount?.writable != true) {
            updateScreen { it.copy(draft = current.copy(errorMessage = "The selected calendar is unavailable or read-only.")) }
            return null
        }
        val calId = selectedAccount?.id ?: current.targetCalendarId ?: "local-primary"
        val resolvedSource = selectedAccount?.source ?: current.targetSource
        val resolvedGrantId = selectedAccount?.grantId ?: current.targetGrantId ?: editing?.grantId
        val calName = selectedAccount?.displayName ?: editing?.calendarName ?: "Device Calendar"

        val isRemoteBacked = editing?.backedByLifeOps
            ?: (resolvedSource == CalendarSource.AGENT || resolvedSource == CalendarSource.GOOGLE_CLOUD)
        if (isRemoteBacked) {
            val wireId = CalendarSyncJsonParser.normalizeLifeOpsCalendarId(calId) ?: "primary"
            val destinations = calendars.count {
                it.source != CalendarSource.DEVICE &&
                    (CalendarSyncJsonParser.normalizeLifeOpsCalendarId(it.id) ?: "primary") == wireId &&
                    (resolvedGrantId.isNullOrBlank() || resolvedGrantId == it.grantId)
            }
            if (destinations != 1) {
                updateScreen { it.copy(draft = current.copy(errorMessage = "Choose a calendar with a unique account.")) }
                return null
            }
        }
        val localUid = UUID.randomUUID().toString()
        val candidate = CalendarEvent(
            id = editing?.id ?: "local-ev-$localUid",
            eventId = editing?.eventId ?: "local-$localUid",
            calendarId = calId,
            calendarName = calName,
            source = resolvedSource,
            title = current.title.trim(),
            description = current.description.trim(),
            location = current.location.trim(),
            startEpochMs = startMs,
            endEpochMs = endMs,
            isAllDay = current.isAllDay,
            recurrenceRule = editing?.recurrenceRule,
            editable = true,
            providerVersion = editing?.providerVersion,
            grantId = resolvedGrantId,
            cancellationMode = editing?.cancellationMode ?: CalendarEvent.DEFAULT_CANCELLATION_MODE,
            backedByLifeOps = isRemoteBacked,
        )

        var persistedEvent: CalendarEvent? = null
        if (isRemoteBacked) {
            val remoteSaved = if (editing != null) {
                remoteSyncClient.updateAgentEvent(candidate, zone)
            } else {
                remoteSyncClient.createAgentEvent(candidate, zone)
            }
            if (remoteSaved == null) {
                updateScreen {
                    if (it.draft != current) return@updateScreen it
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
            persistedEvent = remoteSaved
            remoteEventsCache = if (editing != null) {
                remoteEventsCache.map { if (it.id == editing.id) remoteSaved else it }
            } else {
                remoteEventsCache + remoteSaved
            }
        } else if (systemProvider.permissionsSnapshot().writeCalendar) {
            if (editing != null) {
                if (systemProvider.updateEvent(candidate, zone)) {
                    persistedEvent = candidate
                }
            } else {
                val createdId = systemProvider.insertEvent(candidate, zone)
                if (createdId != null) {
                    persistedEvent = candidate.copy(id = "dev-$createdId", eventId = createdId)
                }
            }
        }

        if (persistedEvent == null && !localDefault) {
            updateScreen { it.copy(draft = current.copy(errorMessage = "Could not save to the selected calendar.")) }
            return null
        }
        val finalEvent = persistedEvent ?: candidate
        if (!isRemoteBacked && resolvedSource == CalendarSource.DEVICE) {
            val perms = systemProvider.permissionsSnapshot()
            val (windowStart, windowEnd) = CalendarDateMath.queryWindowForMonth(YearMonth.from(current.startDate), zone)
            if (persistedEvent == null) {
                localEventStore.upsertEvent(finalEvent)
            } else if (editing != null) {
                localEventStore.deleteEvent(editing.id)
            }
            val localStored = localEventStore.readEvents(windowStart, windowEnd)
            val providerEvents = if (perms.readCalendar) {
                systemProvider.readEvents(windowStart, windowEnd).orEmpty()
            } else {
                emptyList()
            }
            val refreshed = CalendarDateMath.mergeEvents(providerEvents, localStored)
            deviceEventsCache = if (refreshed.any { it.id == finalEvent.id || it.title == finalEvent.title }) {
                refreshed
            } else {
                replaceOrAppend(refreshed, editing?.id, finalEvent)
            }
        }

        val merged = CalendarDateMath.mergeEvents(deviceEventsCache, remoteEventsCache)
        updateScreen { state ->
            // The save succeeded, but only the unchanged draft that started it may be dismissed.
            if (state.draft != current) return@updateScreen state.copy(events = merged)
            state.copy(
                events = merged,
                selectedDate = current.startDate,
                visibleMonth = YearMonth.from(current.startDate),
                selectedEventId = finalEvent.id,
                draft = null,
                dataSource = CalendarDataSource.READY,
                statusBanner = null,
            )
        }
        widgetBroadcaster.notifyDayChanged()
        return finalEvent
    }

    fun requestDeleteEvent(eventId: String): Boolean {
        if (_uiState.value.events.none { it.id == eventId }) return false
        updateScreen { it.copy(pendingDeleteEventId = eventId) }
        return true
    }

    fun cancelDeleteEvent() {
        updateScreen { it.copy(pendingDeleteEventId = null) }
    }

    suspend fun confirmDeleteEvent(eventId: String): Boolean {
        val target = _uiState.value.events.firstOrNull { it.id == eventId } ?: return false
        when {
            target.backedByLifeOps || target.source == CalendarSource.AGENT || target.source == CalendarSource.GOOGLE_CLOUD -> {
                val deleted = remoteSyncClient.deleteAgentEvent(target)
                if (!deleted) {
                    updateScreen { state ->
                        state.copy(
                            pendingDeleteEventId = null,
                            statusBanner = "Could not delete ${target.title}",
                        )
                    }
                    return false
                }
                remoteEventsCache = remoteEventsCache.filterNot { it.id == eventId }
            }
            target.source == CalendarSource.DEVICE -> {
                if (systemProvider.permissionsSnapshot().writeCalendar) {
                    systemProvider.deleteEvent(target.eventId)
                }
                localEventStore.deleteEvent(target.id)
                localEventStore.deleteEvent(target.eventId)
                deviceEventsCache = deviceEventsCache.filterNot { it.id == eventId }
            }
        }
        val merged = CalendarDateMath.mergeEvents(deviceEventsCache, remoteEventsCache)
        updateScreen { state ->
            state.copy(
                events = merged,
                selectedEventId = if (state.selectedEventId == eventId) null else state.selectedEventId,
                pendingDeleteEventId = null,
                statusBanner = null,
            )
        }
        widgetBroadcaster.notifyDayChanged()
        return true
    }

    fun clearStatusBanner() {
        updateScreen { it.copy(statusBanner = null) }
    }

    private fun reconcileDraftTarget(
        draft: CalendarDraft?,
        calendars: List<CalendarAccount>,
    ): CalendarDraft? {
        if (draft == null || calendars.isEmpty()) return draft
        val explicitKey = draft.targetCalendarKey?.takeIf { it.isNotBlank() }
        if (explicitKey != null) return draft
        val matched = resolveDraftCalendarAccount(draft, calendars)
            ?: draft.editingEvent?.let { findCalendarAccountForEvent(it, calendars) }
        if (matched != null) {
            return draft.copy(
                targetCalendarId = matched.id,
                targetSource = matched.source,
                targetGrantId = matched.grantId,
                targetAccountName = matched.accountName,
                targetCalendarKey = matched.selectionKey,
            )
        }
        if (!draft.isEditing && draft.targetCalendarId == null) {
            val writable = calendars.filter { it.writable }
            val preferred = writable.firstOrNull { it.isPrimary } ?: writable.firstOrNull()
            if (preferred != null) {
                return draft.copy(
                    targetCalendarId = preferred.id,
                    targetSource = preferred.source,
                    targetGrantId = preferred.grantId,
                    targetAccountName = preferred.accountName,
                    targetCalendarKey = preferred.selectionKey,
                )
            }
        }
        return draft
    }

    private fun resolveDraftCalendarAccount(
        draft: CalendarDraft,
        calendars: List<CalendarAccount>,
    ): CalendarAccount? {
        val explicitKey = draft.targetCalendarKey?.takeIf { it.isNotBlank() }
        if (explicitKey != null) {
            return calendars.singleOrNull { it.selectionKey == explicitKey }
        }
        val targetId = draft.targetCalendarId ?: return null
        val sameSourceAndId = calendars.filter { it.id == targetId && it.source == draft.targetSource }
        if (sameSourceAndId.isEmpty()) return null
        if (draft.isEditing) return sameSourceAndId.singleOrNull { it.grantId == draft.editingEvent?.grantId }
        val expectedGrant = draft.targetGrantId?.trim()?.takeIf { it.isNotEmpty() }
        if (expectedGrant != null) {
            return sameSourceAndId.firstOrNull { it.grantId?.trim() == expectedGrant }
        }
        val expectedAccount = draft.targetAccountName?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        if (expectedAccount != null) {
            return sameSourceAndId.firstOrNull { it.accountName.trim().lowercase(Locale.ROOT) == expectedAccount }
        }
        return sameSourceAndId.singleOrNull()
    }

    private fun findCalendarAccountForEvent(
        event: CalendarEvent,
        calendars: List<CalendarAccount>,
    ): CalendarAccount? {
        val sameSourceAndId = calendars.filter { it.id == event.calendarId && it.source == event.source }
        if (sameSourceAndId.isEmpty()) return null
        return sameSourceAndId.singleOrNull { it.grantId == event.grantId }
    }

    private fun replaceOrAppend(
        list: List<CalendarEvent>,
        replaceId: String?,
        item: CalendarEvent,
    ): List<CalendarEvent> {
        return if (replaceId != null) {
            list.map { if (it.id == replaceId) item else it }
        } else {
            list + item
        }
    }

    companion object {
        const val COLD_OPEN_BROKER_WAIT_MS = 2_500L
        const val COLD_OPEN_SYNC_TIMEOUT_MS = 5_000L
    }
}

object CalendarContextBuilder {
    fun fromState(state: CalendarUiState, zone: ZoneId = ZoneId.systemDefault()): ForegroundContextSnapshot {
        val draft = state.draft
        val selected = state.selectedEvent
        val dayEvents = CalendarDateMath.eventsOnDate(state.events, state.selectedDate, zone)
        return when {
            draft != null -> ForegroundContextSnapshot(
                view = "calendar",
                route = if (draft.isEditing) "alpha://calendar/edit" else "alpha://calendar/new",
                screen = if (draft.isEditing) "edit_event" else "new_event",
                focusedEntityId = draft.editingEvent?.id,
                summary = if (draft.isEditing) "Editing calendar event" else "Creating calendar event on ${draft.startDate}",
                sensitive = false,
                metadata = mapOf(
                    "date" to draft.startDate.toString(),
                    "allDay" to draft.isAllDay.toString(),
                ),
            )
            selected != null -> ForegroundContextSnapshot(
                view = "calendar",
                route = "alpha://calendar/event/${selected.id}",
                screen = "event_detail",
                focusedEntityId = selected.id,
                summary = "${selected.title} (${CalendarDateMath.formatEventTimeRange(selected, zone)})",
                sensitive = false,
                metadata = mapOf(
                    "source" to selected.source.name.lowercase(Locale.ROOT),
                    "allDay" to selected.isAllDay.toString(),
                    "date" to state.selectedDate.toString(),
                ),
            )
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
                summary = "${state.selectedDate}: ${formatCalendarEventCount(dayEvents.size)}",
                sensitive = false,
                metadata = mapOf(
                    "viewMode" to state.viewMode.name.lowercase(Locale.ROOT),
                    "selectedDate" to state.selectedDate.toString(),
                    "dayEventCount" to dayEvents.size.toString(),
                    "agentSynced" to state.syncStatus.agentConnected.toString(),
                    "cloudSynced" to state.syncStatus.cloudConnected.toString(),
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
    ): Boolean {
        val target = verified.parseTarget()
        if (target == null || !AlphaAgentOpenRouter.hostMatchesView(target.host, "calendar")) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        val segment = target.firstSegment()?.lowercase(Locale.ROOT)
        val parsedDate = target.queryOrPayload("date")?.let { raw ->
            runCatching { LocalDate.parse(raw) }.getOrNull()
        }
        val handled = when (segment) {
            null, "", "month" -> {
                store.closeEventDetail()
                store.closeDraft()
                store.selectViewMode(CalendarViewMode.MONTH)
                parsedDate?.let(store::selectDate)
                true
            }
            "agenda" -> {
                store.closeEventDetail()
                store.closeDraft()
                store.selectViewMode(CalendarViewMode.AGENDA)
                parsedDate?.let(store::selectDate)
                true
            }
            "day", "today" -> {
                store.closeEventDetail()
                store.closeDraft()
                store.selectViewMode(CalendarViewMode.DAY)
                if (segment == "today") {
                    store.jumpToToday()
                } else {
                    parsedDate?.let(store::selectDate)
                }
                true
            }
            "new", "create" -> {
                val startMs = target.queryOrPayload("startMs", "begin")?.toLongOrNull()
                val endMs = target.queryOrPayload("endMs", "end")?.toLongOrNull()
                val startZoned = startMs?.let { Instant.ofEpochMilli(it).atZone(zone) }
                val endZoned = endMs?.let { Instant.ofEpochMilli(it).atZone(zone) }
                val date = parsedDate ?: startZoned?.toLocalDate() ?: store.uiState.value.selectedDate
                store.openNewEventDraft(
                    date = date,
                    startHour = startZoned?.hour ?: 9,
                    startMinute = startZoned?.minute ?: 0,
                    endDate = endZoned?.toLocalDate() ?: date,
                    endHour = endZoned?.hour ?: ((startZoned?.hour ?: 9) + 1).coerceAtMost(23),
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
                    parsedDate?.let(store::selectDate)
                    try {
                        store.openEventEnsuringLoaded(
                            eventId = id,
                            brokerWaitTimeoutMs = brokerWaitTimeoutMs,
                            syncTimeoutMs = syncTimeoutMs,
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
        } else {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
        }
        return handled
    }
}

package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.ipc.AlphaCalendarEdit
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatterBuilder
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

// spec/app/calendar/sharing.md, "A change the owner asked for opens the one event they pointed at in its form, and otherwise says why not"
internal object CalendarAgentEdit {
    private val timestamp = DateTimeFormatterBuilder().appendInstant(3).toFormatter()
    private val spaces = Regex("""\s+""")

    private fun fold(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC).trim().replace(spaces, " ").lowercase(Locale.ROOT)

    private fun matches(
        events: List<CalendarEvent>, edit: AlphaCalendarEdit, today: LocalDate, zone: ZoneId,
    ): List<CalendarEvent> {
        val day = edit.eventDate()
        val clock = edit.eventTime()
        val title = edit.eventTitle()?.let(::fold)
        val timed = events.filter { row ->
            val start = CalendarDateMath.startDate(row, zone)
            (CalendarDateMath.eventOccursOnDate(row, day ?: today, zone) || (day == null && start > today)) &&
                (clock == null || (!row.isAllDay && (day == null || day == start) &&
                    Instant.ofEpochMilli(row.startEpochMs).atZone(zone).toLocalTime().truncatedTo(ChronoUnit.MINUTES) == clock))
        }
        val titled = if (title == null) timed else timed.filter { fold(it.title) == title }
            .ifEmpty { timed.filter { title in fold(it.title) } }
        if (day != null) return titled
        fun date(row: CalendarEvent) = maxOf(today, CalendarDateMath.startDate(row, zone))
        val first = titled.minOfOrNull(::date) ?: return emptyList()
        return titled.filter { date(it) == first }
    }

    private fun eligible(event: CalendarEvent, draft: CalendarDraft, state: CalendarUiState): Boolean {
        if (!event.supportsEditing || event !in state.events) return false
        if (event.fromProvider && (event.isAllDay || !state.permissions.writeCalendar)) return false
        if (event.source == CalendarSource.DEVICE && !event.fromProvider) return true
        if (state.writableCalendars.singleOrNull(draft::matchesCalendar) == null) return false
        if (event.fromProvider) return true
        if (!event.canWriteRemote || event.providerVersion.isNullOrBlank()) return false
        val wire = CalendarSyncJsonParser.wireCalendarId(event.calendarId, event.origin) ?: "primary"
        return state.calendars.count {
            it.source != CalendarSource.DEVICE && it.grantId == event.grantId &&
                (CalendarSyncJsonParser.wireCalendarId(it.id, it.origin) ?: "primary") == wire
        } == 1
    }

    private fun changed(base: CalendarDraft, edit: AlphaCalendarEdit, zone: ZoneId): CalendarDraft? {
        val event = base.editingEvent ?: return null
        val date = edit.changeDate() ?: base.startDate
        val draft = base.copy(
            title = edit.changeTitle() ?: base.title,
            location = edit.changeLocation() ?: base.location,
            description = edit.changeDescription() ?: base.description,
            agentEdit = true,
        )
        if (base.isAllDay) {
            if (edit.changeTime() != null || edit.changeDurationMinutes() != null) return null
            return draft.shiftedBy(ChronoUnit.DAYS.between(base.startDate, date))
        }
        val clock = edit.changeTime() ?: LocalTime.of(base.startHour, base.startMinute)
        val wall = date.atTime(clock)
        val offset = zone.rules.getValidOffsets(wall).singleOrNull() ?: return null
        val length = edit.changeDurationMinutes()?.times(60_000L) ?: (event.storedEndMs - event.startEpochMs)
        val from = wall.toInstant(offset).toEpochMilli()
        val until = from + length
        if (length < 0 || !CalendarDateMath.supportsEpoch(from) || !CalendarDateMath.supportsEpoch(until)) return null
        if (edit.changeTime() == null && edit.changeDate() == null && from != event.startEpochMs) return null
        val end = Instant.ofEpochMilli(until).atZone(zone)
        if (zone.rules.getValidOffsets(end.toLocalDateTime()).size != 1) return null
        val result = draft.copy(
            startDate = date, startHour = clock.hour, startMinute = clock.minute,
            endDate = end.toLocalDate(), endHour = end.hour, endMinute = end.minute,
        )
        return result.takeIf {
            CalendarDateMath.supports(it.endDate) && CalendarDateMath.computeDraftEpochRange(it, zone) == (from to until)
        }
    }

    private fun summary(title: String, start: Long, end: Long, allDay: Boolean): JSONObject =
        JSONObject().put("title", title.take(1000)).put("allDay", allDay)
            .put("start", timestamp.format(Instant.ofEpochMilli(start)))
            .put("end", timestamp.format(Instant.ofEpochMilli(end)))

    suspend fun open(
        store: CalendarStore,
        verified: VerifiedAgentOpen,
        zone: ZoneId,
        timeoutMs: Long,
        confirm: suspend (CalendarDraft) -> Boolean,
        isCurrent: () -> Boolean,
    ): Boolean {
        var staged: CalendarDraft? = null
        fun refuse(): Boolean {
            val draft = staged
            if (draft != null && store.uiState.value.draft === draft) store.closeDraft(draft.visit)
            verified.reply(false, null, if (draft == null) AlphaAgentOpenContract.FAIL_ROUTE_REFUSED else "Unconfirmed")
            return false
        }
        if (!verified.expectsReceipt || !isCurrent() || verified.parseTarget() == null) return refuse()
        val edit = AlphaCalendarEdit.parse(verified.payload) ?: return refuse()
        val today = store.today()
        val day = edit.eventDate() ?: today
        if (!CalendarDateMath.supports(day) || edit.changeDate()?.let { !CalendarDateMath.supports(it) } == true) return refuse()
        fun current() = isCurrent() && store.currentZone() == zone && store.today() == today
        fun answer(status: String, rows: List<CalendarEvent> = emptyList(), shown: CalendarDraft? = null): Boolean {
            val events = JSONArray()
            rows.take(5).forEach { events.put(summary(it.title, it.startEpochMs, it.endEpochMs, it.isAllDay)) }
            val result = JSONObject().put("version", 1).put("kind", "calendar_edit_local").put("status", status)
                .put("timeZone", if (zone.id == "Z") "UTC" else zone.id).put("events", events)
            if (shown != null) {
                val (start, end) = CalendarDateMath.computeDraftEpochRange(shown, zone) ?: return refuse()
                val displayEnd = shown.editingEvent?.takeIf { end <= start }?.endEpochMs ?: end
                result.put("shown", summary(shown.title, start, displayEnd, shown.isAllDay))
            }
            if (!current()) return refuse()
            return verified.reply(true, result.toString(), null)
        }
        try {
            val before = store.uiState.value
            if (before.draft != null || before.pendingDeletion != null) return answer("draft-open")
            val state = withTimeoutOrNull(timeoutMs) { store.refreshForEdit(day, zone, ::current) } ?: return refuse()
            if (!current()) return refuse()
            if (!store.canReadCalendar(state)) return answer("permission-required")
            val found = matches(state.events, edit, today, zone)
            if (found.isEmpty()) return answer("no-match")
            val row = found.singleOrNull() ?: return answer("several", found)
            val base = store.editDraft(row)
            if (base == null || !eligible(row, base, state)) return answer("read-only", found)
            val draft = changed(base, edit, zone) ?: return refuse()
            currentCoroutineContext().ensureActive()
            if (!current() || !store.showAgentEdit(state, draft)) return refuse()
            staged = draft
            val confirmed = withTimeoutOrNull(1_500L) { confirm(draft) }
            currentCoroutineContext().ensureActive()
            val live = store.uiState.value
            if (confirmed != true || live.draft !== draft || !eligible(row, draft, live) ||
                !store.canReadCalendar(live) || live.syncStatus.incomplete || live.syncStatus.deviceIncomplete ||
                matches(live.events, edit, today, zone).singleOrNull() != row
            ) return refuse()
            return answer("opened", found, draft)
        } catch (cancelled: CancellationException) {
            refuse()
            throw cancelled
        } catch (_: Exception) {
            return refuse()
        }
    }
}

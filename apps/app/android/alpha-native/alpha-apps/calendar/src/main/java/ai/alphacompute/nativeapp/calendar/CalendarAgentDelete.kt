package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.ipc.AlphaCalendarDelete
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

// spec/app/calendar/sharing.md, "An event the owner named with nothing open is the one event Calendar shows under that title, opened before it is changed or deleted"
internal object CalendarAgentDelete {
    private val spaces = Regex("""\s+""")

    private fun fold(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC).trim().replace(spaces, " ").lowercase(Locale.ROOT)

    private fun matchesEvent(
        row: CalendarEvent,
        request: AlphaCalendarDelete,
        today: LocalDate,
        zone: ZoneId,
    ): Boolean {
        if (fold(row.title) != fold(request.name())) return false
        val day = request.date()
        val clock = request.time()
        val start = CalendarDateMath.startDate(row, zone)
        if (day != null) {
            if (!CalendarDateMath.eventOccursOnDate(row, day, zone)) return false
            if (clock != null) {
                if (row.isAllDay || start != day) return false
                val startTime = Instant.ofEpochMilli(row.startEpochMs).atZone(zone).toLocalTime()
                    .truncatedTo(ChronoUnit.MINUTES)
                if (startTime != clock) return false
            }
            return true
        }
        if (!CalendarDateMath.eventOccursOnDate(row, today, zone) && start <= today) return false
        if (clock != null) {
            if (row.isAllDay) return false
            val startTime = Instant.ofEpochMilli(row.startEpochMs).atZone(zone).toLocalTime()
                .truncatedTo(ChronoUnit.MINUTES)
            if (startTime != clock) return false
        }
        return true
    }

    internal fun findMatches(
        events: List<CalendarEvent>,
        request: AlphaCalendarDelete,
        today: LocalDate,
        zone: ZoneId,
    ): List<CalendarEvent> {
        val matching = events.filter { matchesEvent(it, request, today, zone) }
        if (request.date() != null) return matching
        fun effectiveDate(row: CalendarEvent) = maxOf(today, CalendarDateMath.startDate(row, zone))
        val firstDay = matching.minOfOrNull(::effectiveDate) ?: return emptyList()
        return matching.filter { effectiveDate(it) == firstDay }
    }

    private fun eligibleForDeletion(event: CalendarEvent, state: CalendarUiState): Boolean {
        if (!event.editable || event !in state.events) return false
        if (event.fromProvider && !state.permissions.writeCalendar) return false
        return true
    }

    private fun buildOwnerChosenReceipt(request: AlphaCalendarDelete, event: CalendarEvent): String? {
        val sourceId = AlphaCalendarDelete.safeIdentifier("cal", event.calendarId)
        val eventId = AlphaCalendarDelete.safeIdentifier("ev", event.id)
        val sourceRevision = AlphaCalendarDelete.sha256Hex(
            "calendar-source:${event.source.name}:${event.calendarId}:${event.calendarName}"
        )
        val revision = AlphaCalendarDelete.sha256Hex(
            "calendar-event:${event.id}:${event.eventId}:${event.title}:${event.startEpochMs}:${event.endEpochMs}:${event.isAllDay}:${event.providerVersion.orEmpty()}"
        )
        val receipt = request.ownerChosenResult(sourceId, sourceRevision, eventId, revision) ?: return null
        return receipt.takeIf { request.checkedResult(it) != null }
    }

    suspend fun openAndAwaitConfirmation(
        store: CalendarStore,
        verified: VerifiedAgentOpen,
        zone: ZoneId,
        syncTimeoutMs: Long,
        awaitTimeoutMs: Long = 30_500L,
        isCurrent: () -> Boolean,
    ): Boolean {
        var stagedReview: CalendarDeletionReview? = null
        fun refuse(code: String = AlphaAgentOpenContract.FAIL_ROUTE_REFUSED): Boolean {
            val review = stagedReview
            if (review != null && store.uiState.value.pendingDeletion === review) {
                store.cancelDeleteEvent()
            }
            verified.reply(false, null, code)
            return false
        }
        if (!verified.expectsReceipt || !isCurrent()) return refuse()
        val request = AlphaCalendarDelete.parse(verified.payload) ?: return refuse()
        val today = store.today()
        val day = request.date() ?: today
        if (!CalendarDateMath.supports(day)) return refuse()
        fun current() = isCurrent() && store.currentZone() == zone && store.today() == today
        try {
            val before = store.uiState.value
            if (before.draft != null || before.pendingDeletion != null || before.selectedReminder != null) {
                return refuse()
            }
            // spec/app/calendar/sharing.md, "A change or deletion of an event the owner named is asked only for the open event, and only when its title is that name"
            fun named(open: CalendarEvent) = matchesEvent(open, request, CalendarDateMath.startDate(open, zone), zone)
            val openEvent = before.selectedEvent
            if (openEvent != null && !named(openEvent)) return refuse()
            val shownDay = if (openEvent == null) day else before.selectedDate
            val state = withTimeoutOrNull(syncTimeoutMs) { store.refreshForEdit(shownDay, zone, ::current) }
                ?: return refuse()
            if (!current() || !store.canReadCalendar(state)) return refuse()

            val target = if (openEvent != null) {
                state.selectedEvent?.takeIf(::named) ?: return refuse()
            } else {
                val found = findMatches(state.events, request, today, zone)
                if (found.isEmpty()) {
                    if (!current()) return refuse()
                    return verified.reply(true, request.noMatchResult(), null)
                }
                found.singleOrNull() ?: return refuse()
            }

            if (!eligibleForDeletion(target, state)) return refuse()
            currentCoroutineContext().ensureActive()
            if (!current()) return refuse()

            if (state.selectedEvent?.id != target.id) {
                val focusDay = request.date() ?: maxOf(today, CalendarDateMath.startDate(target, zone))
                if (YearMonth.from(focusDay) == state.visibleMonth) {
                    store.selectDate(focusDay)
                }
                if (target !in store.uiState.value.events) return refuse()
                store.openEvent(target.id)
            }
            val requested = store.requestDeleteEvent(target.id)
            val review = store.uiState.value.pendingDeletion
            if (!requested || review == null || review.event.id != target.id) return refuse()
            stagedReview = review

            // Wait for the owner to Confirm or Cancel inside Calendar's native delete dialog.
            val settled = withTimeoutOrNull(awaitTimeoutMs) {
                store.uiState.first { it.pendingDeletion !== review || !current() }
            } ?: return refuse()
            currentCoroutineContext().ensureActive()
            if (settled.pendingDeletion === review) return refuse()

            val deleted = settled.events.none { it == target || it.id == target.id } &&
                settled.statusBanner == null
            if (!deleted || !current()) return refuse()

            val receipt = buildOwnerChosenReceipt(request, target) ?: return refuse()
            return verified.reply(true, receipt, null)
        } catch (cancelled: CancellationException) {
            refuse(AlphaAgentOpenContract.FAIL_NOT_READY)
            throw cancelled
        } catch (_: Exception) {
            return refuse()
        }
    }
}

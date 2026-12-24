package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import androidx.compose.ui.unit.LayoutDirection
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject

class CalendarLogicTest {

    private val utc: ZoneId = ZoneOffset.UTC
    private val fixedToday: LocalDate = LocalDate.of(2026, 12, 8)

    // spec/app/calendar/index.md, "Story: See reminders among my events"
    // spec/app/calendar/presentation.md, "Schedule shows upcoming events and reminders through the end of next month"
    @Test fun scheduleIncludesTheNamedLastDayButNoDayOfTheFollowingMonth() {
        for ((start, last) in listOf(
            LocalDate.of(2027, 1, 31) to LocalDate.of(2027, 2, 28),
            LocalDate.of(2028, 1, 1) to LocalDate.of(2028, 2, 29),
            LocalDate.of(2028, 12, 1) to LocalDate.of(2029, 1, 31),
            LocalDate.of(9999, 12, 1) to LocalDate.of(9999, 12, 31),
        )) {
            assertEquals(last, CalendarDateMath.scheduleLast(start))
            val row = CalendarReminder("one", "Call", last, 1439, revision = 1)
            val later = row.copy(id = "other", dueDate = last.plusDays(1))
            val groups = CalendarDateMath.schedule(emptyList(), listOf(later, row), start, utc)
            assertEquals(listOf(last to listOf(row)), groups)
        }
    }

    @Test
    fun aDatedReminderSharesTheTimelineButNeverAnEventOrStorageIdentity() = runTest {
        val due = CalendarReminder("same", "Private call", fixedToday, 575, revision = 4)
        val morning = due.copy(id = "untimed", dueMinute = null)
        val future = due.copy(id = "tomorrow", dueDate = fixedToday.plusDays(1))
        val after = due.copy(id = "after", dueDate = CalendarDateMath.scheduleLast(fixedToday))
        val start = fixedToday.atTime(9, 30).toInstant(ZoneOffset.UTC).toEpochMilli()
        val meeting = CalendarEvent(
            "same", "provider", "1", "Home", CalendarSource.DEVICE, "Private meeting",
            startEpochMs = start, endEpochMs = start + 3_600_000L,
        )
        val source = object : CalendarRemoteSyncClient by NoOpCalendarRemoteSyncClient {
            override suspend fun fetchRemoteSnapshot(windowStartMs: Long, windowEndMs: Long, zone: ZoneId) =
                CalendarRemoteSnapshot(reminders = listOf(future, due, morning, after), sourcesChecked = false, incomplete = true)
        }
        val store = CalendarStore(FakeCalendarSystemProvider(events = mutableListOf(meeting)), source,
            zoneProvider = { utc }, todayProvider = { fixedToday })
        store.refreshLocalCalendar()
        val state = requireNotNull(store.syncRemoteSources())
        val timeline = CalendarTimelineLayout.assignLanes(state.events, fixedToday, utc, state.reminders)
        assertEquals(listOf(morning, meeting, due), timeline.map { it.event })
        assertEquals(9f, timeline.first().startHours, 0f)
        assertEquals(3, timeline.map { it.lane }.distinct().size)
        assertTrue(due.coversHour(fixedToday, 9))
        assertTrue(due.coversHour(fixedToday, 10))
        assertFalse(due.coversHour(fixedToday.plusDays(1), 9))
        val schedule = CalendarDateMath.schedule(state.events, state.reminders, fixedToday, utc)
        assertEquals(listOf(fixedToday, future.dueDate, after.dueDate), schedule.map { it.first })
        assertEquals(listOf(morning, meeting, due), schedule.first().second)
        assertEquals(listOf(future), schedule[1].second)
        assertEquals(listOf(after), schedule.last().second)
        assertEquals(listOf(morning, meeting, due, future, after), state.searchEntries("private", utc))
        assertFalse(store.openReminder(state, future))
        assertFalse(store.openReminder(state, due.copy()))
        assertTrue(store.openReminder(state, due))
        val detail = store.uiState.value
        assertNull(detail.selectedEvent)
        assertFalse(detail.canOpenVisibleEventRows())
        assertFalse(store.openEvent(meeting.id))
        assertFalse(store.stillOnPage(state))
        val context = CalendarContextBuilder.fromState(detail)
        assertTrue(context.metadata.isEmpty())
        assertNull(context.focusedEntityId)
        assertFalse(context.toString().contains("Private"))
        assertFalse(context.toString().contains(fixedToday.toString()))
        val caller = Any()
        fun frame(vararg labels: String) = CalendarScreenFrame(store.uiState.value, fixedToday, emptySet(), labels.toSet())
        val actions = ScreenActions<Any, CalendarScreenFrame> { rendered ->
            store.calendarScreenSurface(rendered) { matches ->
                true.takeIf { matches(frame(fixedToday.toString())) }
            }
        }
        assertNull(actions.offer(caller, frame()))
        val mounted = frame(CLOSE_REMINDER_LABEL, "Edit event", "Delete", "Dismiss")
        val action = requireNotNull(actions.offer(caller, mounted)).targets.single()
        assertEquals(CLOSE_REMINDER_LABEL, action.label)
        assertEquals(true, actions.perform(caller, mounted, action.id, ScreenInput.Press))
        assertEquals(fixedToday, store.uiState.value.selectedDate)
        assertNull(store.uiState.value.selectedReminder)
        assertFalse(store.openReminder(state, due))
        store.selectViewMode(CalendarViewMode.AGENDA)
        assertTrue(store.openReminder(store.uiState.value, after))
        assertTrue(store.closeReminder(store.uiState.value))
        assertTrue(store.openReminder(store.uiState.value, future))
        assertFalse(store.closeReminder(detail))
        assertTrue(store.closeReminder(store.uiState.value))
        store.openCalendarSearch()
        store.updateCalendarSearch("meeting")
        assertFalse(store.openReminder(store.uiState.value, due))
        store.updateCalendarSearch("Call")
        assertTrue(store.openReminder(store.uiState.value, due))
        assertEquals(CalendarPanel.Closed, store.uiState.value.panel)
        store.leaveCalendar()
        assertNull(store.uiState.value.selectedReminder)
        assertTrue(store.uiState.value.reminders.isEmpty())
    }

    @Test
    fun aPartialReminderSourceOrChangedSessionNeverLeavesDetailsOrAnEmptyDay() = runTest {
        val due = CalendarReminder("same", "First owner", fixedToday, 480, revision = 1)
        var snapshot = CalendarRemoteSnapshot(agentConnected = true, reminders = listOf(due))
        var delayed: CompletableDeferred<CalendarRemoteSnapshot>? = null
        val client = object : CalendarRemoteSyncClient by NoOpCalendarRemoteSyncClient {
            override suspend fun fetchRemoteSnapshot(windowStartMs: Long, windowEndMs: Long, zone: ZoneId) =
                delayed?.await() ?: snapshot
        }
        val store = CalendarStore(remoteSyncClient = client, zoneProvider = { utc }, todayProvider = { fixedToday })
        val state = requireNotNull(store.syncRemoteSources())
        assertFalse(CalendarContextBuilder.fromState(state).summary.contains("No events"))
        assertTrue(store.openReminder(state, due))
        for (bad in listOf(
            snapshot.copy(remindersIncomplete = true),
            snapshot.copy(reminders = listOf(due, due)),
            snapshot.copy(reminders = listOf(due.copy(revision = 0L))),
            snapshot.copy(reminders = listOf(due.copy(dueMinute = 1440))),
            snapshot.copy(reminders = listOf(due.copy(dueDate = fixedToday.minusMonths(2)))),
        )) {
            snapshot = bad
            val next = requireNotNull(store.syncRemoteSources())
            assertNull(next.selectedReminder)
            assertTrue(next.reminders.isEmpty())
            assertNotNull(next.emptyNotice)
            assertFalse(CalendarContextBuilder.fromState(next).summary.contains("No events"))
        }
        snapshot = CalendarRemoteSnapshot(agentConnected = true, reminders = listOf(due))
        assertTrue(store.openReminder(requireNotNull(store.syncRemoteSources()), due))
        val old = CompletableDeferred<CalendarRemoteSnapshot>()
        delayed = old
        val reading = async(start = CoroutineStart.UNDISPATCHED) { store.syncRemoteSources() }
        assertNull(store.uiState.value.selectedReminder)
        assertNotNull(store.uiState.value.emptyNotice)
        store.setRemoteClient(NoOpCalendarRemoteSyncClient)
        assertNotNull(store.uiState.value.emptyNotice)
        val replacement = due.copy(title = "Second owner")
        store.setRemoteClient(object : CalendarRemoteSyncClient by NoOpCalendarRemoteSyncClient {
            override suspend fun fetchRemoteSnapshot(windowStartMs: Long, windowEndMs: Long, zone: ZoneId) =
                CalendarRemoteSnapshot(reminders = listOf(replacement))
        })
        val fresh = requireNotNull(store.syncRemoteSources())
        old.complete(snapshot)
        assertNull(reading.await())
        assertFalse(store.openReminder(fresh, due))
        assertTrue(store.openReminder(fresh, replacement))
        store.selectDate(fixedToday.plusMonths(1))
        assertNull(store.uiState.value.selectedReminder)
        assertTrue(store.uiState.value.reminders.isEmpty())
        assertNotNull(store.uiState.value.emptyNotice)
    }

    @Test
    fun completionHistoryKeepsOriginalTimesAndAvoidsRepeatingTheLatestCompletion() {
        val day = LocalDate.of(2026, 3, 8)
        val zone = ZoneId.of("America/New_York")
        val row = CalendarReminder("1", "Private", day, null, revision = 4)
        val due = day.atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
        assertEquals(due, row.dueAt(zone))
        assertEquals("Scheduled", row.status(day, 720, zone))
        assertEquals("Overdue", row.status(day.plusDays(1), 0, zone))
        val timed = row.copy(dueMinute = 540)
        assertEquals("Overdue", timed.status(day, 600, zone))
        assertEquals("Snoozed", timed.copy(snoozedUntilMs = due + 7_200_000).status(day, 600, zone))
        assertEquals("Completed", timed.copy(completedAtMs = due).status(day, 600, zone))
        val previous = CalendarReminderCompletion(due - 86_400_000, due - 60_000, skippedDates = 2)
        val latest = CalendarReminderCompletion(due, due + 180_000)
        val completed = row.copy(completedAtMs = latest.completedAtMs, history = listOf(previous))
        assertEquals(listOf(previous, latest), completed.completions(zone))
        val saved = completed.copy(history = listOf(previous, latest))
        assertEquals(saved.history, saved.completions(zone))
        assertEquals(saved.history, saved.completions(ZoneId.of("Asia/Kathmandu")))
        val full = (32L downTo 1L).map { prior ->
            CalendarReminderCompletion(due - prior * 86_400_000L, due - prior * 86_400_000L + 1_000L)
        }
        assertEquals(full.drop(1) + latest, completed.copy(history = full).completions(zone))
        assertEquals(listOf(previous), completed.copy(completedAtMs = null).completions(zone))
    }

    // spec/app/calendar/editor.md, "A note or a scan opens a new event already filled in, as edits to review, only when no other draft is kept"
    @Test
    fun calendarDraftReplyMatchesTheOpenedRouteAndRefusesToReplaceIt() = runTest {
        val store = CalendarStore(zoneProvider = { utc }, todayProvider = { fixedToday })
        val replies = mutableListOf<Triple<Boolean, String?, String?>>()
        fun open(url: String, ticket: Int) = VerifiedAgentOpen(
            uri = url, claimId = "test-$ticket", ticket = ticket, nonce = "nonce-$ticket", payload = null,
            replySink = AgentOpenReplySink { _, ok, result, error -> replies += Triple(ok, result, error) },
        )
        val start = fixedToday.atTime(15, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val url = "alpha://calendar/new?title=QA%20Check&startMs=$start&endMs=" + (start + 3_600_000L)
        assertTrue(CalendarAgentOpenHandler.apply(store, open(url, 1), utc))
        val draft = requireNotNull(store.uiState.value.draft)
        assertEquals("QA Check", draft.title)
        assertEquals(15, draft.startHour)
        assertEquals(16, draft.endHour)
        assertTrue(replies.single().first)
        assertNull(replies.single().third)
        val result = JSONObject(requireNotNull(replies.single().second))
        assertEquals("calendar", result.getString("view"))
        assertEquals(url, result.getString("route"))
        assertFalse(store.stillOnPage(store.uiState.value))
        assertFalse(CalendarAgentOpenHandler.apply(store, open("alpha://calendar/new?title=Other", 2), utc))
        assertEquals(2, replies.size)
        assertFalse(replies.last().first)
        assertNull(replies.last().second)
        assertEquals(AlphaAgentOpenContract.FAIL_ROUTE_REFUSED, replies.last().third)
        assertEquals(draft, store.uiState.value.draft)
        assertTrue(store.uiState.value.events.isEmpty())
    }

    private fun standup(id: String = "1", date: LocalDate = fixedToday): CalendarEvent {
        val start = date.atTime(9, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        return CalendarEvent(
            id = id, eventId = id, calendarId = "1", calendarName = "Personal", source = CalendarSource.DEVICE,
            title = "Standup", location = "Owner's office", description = "Private details",
            startEpochMs = start, endEpochMs = start + 1_800_000L,
        )
    }

    private suspend fun requestEdit(
        store: CalendarStore,
        change: JSONObject = JSONObject().put("time", "10:00"),
        asked: JSONObject = JSONObject().put("title", "ＳＴＡＮＤＵＰ"),
        confirm: suspend (CalendarDraft) -> Boolean = { true },
        current: () -> Boolean = { true },
    ): JSONObject? {
        val replies = mutableListOf<Triple<Boolean, String?, String?>>()
        val operation = JSONObject().put("type", "calendar_edit_local").put("event", asked).put("change", change)
        val request = VerifiedAgentOpen(
            "alpha://calendar/edit", "edit", 1, "nonce", operation.toString(),
            AgentOpenReplySink { _, ok, result, error -> replies += Triple(ok, result, error) },
        )
        val handled = CalendarAgentOpenHandler.apply(store, request, store.currentZone(), confirmDraft = confirm, isCurrent = current)
        val (ok, json, error) = replies.single()
        assertEquals(handled, ok)
        assertEquals(ok, error == null)
        assertEquals(ok, json != null)
        return json?.let { JSONObject(it) }
    }

    // spec/app/calendar/sharing.md, "A change the owner asked for opens the one event they pointed at in its form, and otherwise says why not"
    @Test
    fun calendarEditMatchesFreshRowsAndAcknowledgesTheUnsavedDisplayedDraftOnly() = runTest {
        val event = standup(date = fixedToday.plusDays(1))
        val rows = mutableListOf(standup("2").copy(title = "Standup notes"))
        val provider = FakeCalendarSystemProvider(events = rows)
        val store = CalendarStore(provider, zoneProvider = { utc }, todayProvider = { fixedToday })
        store.refreshLocalCalendar()
        rows += event
        val change = JSONObject().put("time", "23:50").put("date", "2026-12-17").put("durationMinutes", 20)
            .put("location", "").put("description", "Owner only").put("title", "Review")
        var displayed: CalendarDraft? = null
        val receipt = requireNotNull(requestEdit(store, change, confirm = { displayed = it; true }))
        val draft = requireNotNull(store.uiState.value.draft)
        assertTrue(displayed === draft)
        assertEquals(event, draft.editingEvent)
        assertEquals("Review", draft.title)
        assertEquals("", draft.location)
        assertEquals("Owner only", draft.description)
        assertEquals("opened", receipt.getString("status"))
        assertEquals("2026-12-09T09:00:00.000Z", receipt.getJSONArray("events").getJSONObject(0).getString("start"))
        assertEquals("2026-12-17T23:50:00.000Z", receipt.getJSONObject("shown").getString("start"))
        assertEquals("2026-12-18T00:10:00.000Z", receipt.getJSONObject("shown").getString("end"))
        assertFalse(receipt.toString().contains("Owner"))
        assertEquals("draft-open", requestEdit(store)?.getString("status"))
        assertTrue(store.uiState.value.draft === draft)
        assertTrue(store.closeDraft(draft.visit))
        assertEquals("opened", requestEdit(store)?.getString("status"))
        val moved = requireNotNull(store.uiState.value.draft)
        assertEquals(event.description, moved.description)
        assertEquals(event.location, moved.location)
        assertEquals(10, moved.endHour)
        assertEquals(30, moved.endMinute)
        assertTrue(store.closeDraft(moved.visit))
        assertEquals(event, rows.last())
        assertEquals(2, rows.size)
        assertEquals(50L, provider.nextId)
        assertTrue(provider.deletedIds.isEmpty())
    }

    // spec/app/calendar/sharing.md, "A change the owner asked for opens the one event they pointed at in its form, and otherwise says why not"
    @Test
    fun calendarEditRequiresUnambiguousLocalStartAndEndTimes() = runTest {
        val zone = ZoneId.of("America/Los_Angeles")
        val rows = mutableListOf(standup())
        val store = CalendarStore(FakeCalendarSystemProvider(events = rows), zoneProvider = { zone }, todayProvider = { fixedToday })
        suspend fun move(date: String, time: String, minutes: Int) = requestEdit(
            store, JSONObject().put("date", date).put("time", time).put("durationMinutes", minutes),
        )
        assertNull(move("2027-03-14", "02:15", 15))
        assertNull(move("2027-11-07", "01:30", 15))
        assertNull(move("2027-11-07", "00:50", 20))
        assertNull(store.uiState.value.draft)
        val shown = requireNotNull(move("2027-03-14", "01:50", 20)).getJSONObject("shown")
        assertEquals("2027-03-14T09:50:00.000Z", shown.getString("start"))
        assertEquals("2027-03-14T10:10:00.000Z", shown.getString("end"))
        assertEquals(listOf(standup()), rows)
    }

    // spec/app/calendar/sharing.md, "A change the owner asked for opens the one event they pointed at in its form, and otherwise says why not"
    @Test
    fun calendarEditRechecksTheOriginalMatchWhenTheEditorAppears() = runTest {
        val rows = mutableListOf(standup())
        val store = CalendarStore(FakeCalendarSystemProvider(events = rows), zoneProvider = { utc }, todayProvider = { fixedToday })
        val late = standup("2").copy(editable = false)
        assertNull(requestEdit(store, confirm = {
            rows += late
            store.refreshLocalCalendar()
            true
        }))
        assertNull(store.uiState.value.draft)
        rows.remove(late)
        val receipt = requestEdit(store, confirm = {
            rows += late.copy(title = "Standup notes")
            store.refreshLocalCalendar()
            true
        })
        assertEquals("opened", receipt?.getString("status"))
        assertEquals(rows.first(), store.uiState.value.draft?.editingEvent)
    }

    @Test
    fun calendarEditCountsReadOnlyMatchesIncludingOtherSourcesAndNeverFallsBackToDeviceOnFailure() = runTest {
        val rows = mutableListOf(standup())
        var snapshot = CalendarRemoteSnapshot(
            agentConnected = true,
            events = (2..7).map { standup(it.toString()).copy(source = CalendarSource.AGENT, editable = false) },
        )
        val client = object : CalendarRemoteSyncClient by NoOpCalendarRemoteSyncClient {
            override suspend fun fetchRemoteSnapshot(windowStartMs: Long, windowEndMs: Long, zone: ZoneId) = snapshot
        }
        val store = CalendarStore(FakeCalendarSystemProvider(events = rows), client,
            zoneProvider = { utc }, todayProvider = { fixedToday })
        val several = requireNotNull(requestEdit(store))
        assertEquals("several", several.getString("status"))
        assertEquals(5, several.getJSONArray("events").length())
        assertFalse(several.has("shown"))
        snapshot = CalendarRemoteSnapshot(agentConnected = true, incomplete = true)
        assertNull(requestEdit(store))
        snapshot = CalendarRemoteSnapshot(agentConnected = true, sourcesChecked = false)
        assertNull(requestEdit(store))
        snapshot = CalendarRemoteSnapshot(agentConnected = true)
        assertEquals("no-match", requestEdit(store, asked = JSONObject().put("time", "12:00"))?.getString("status"))
        for (readOnly in listOf(standup().copy(repeating = true), standup().copy(isAllDay = true), standup().copy(editable = false))) {
            rows[0] = readOnly
            assertEquals("read-only", requestEdit(store)?.getString("status"))
        }
        assertNull(store.uiState.value.draft)
        val denied = CalendarStore(FakeCalendarSystemProvider(CalendarPermissionsSnapshot()),
            zoneProvider = { utc }, todayProvider = { fixedToday })
        assertEquals("permission-required", requestEdit(denied)?.getString("status"))
    }

    @Test
    fun calendarEditRefusesLateReadOwnerLossAndUnconfirmedOrManuallyChangedDrafts() = runTest {
        val deferred = CompletableDeferred<CalendarRemoteSnapshot>()
        val client = object : CalendarRemoteSyncClient by NoOpCalendarRemoteSyncClient {
            override suspend fun fetchRemoteSnapshot(windowStartMs: Long, windowEndMs: Long, zone: ZoneId) = deferred.await()
        }
        val rows = mutableListOf(standup())
        val store = CalendarStore(FakeCalendarSystemProvider(events = rows), client,
            zoneProvider = { utc }, todayProvider = { fixedToday })
        val delayed = async(start = CoroutineStart.UNDISPATCHED) { requestEdit(store) }
        store.setRemoteClient(NoOpCalendarRemoteSyncClient)
        deferred.complete(CalendarRemoteSnapshot(agentConnected = true))
        assertNull(delayed.await())
        assertNull(store.uiState.value.draft)
        assertNull(requestEdit(store, confirm = { false }))
        assertNull(store.uiState.value.draft)
        var current = true
        assertNull(requestEdit(store, confirm = { current = false; true }, current = { current }))
        assertNull(store.uiState.value.draft)
        assertNull(requestEdit(store, confirm = {
            store.updateDraftField(it.visit, CalendarDraftField.TITLE, "Owner edit")
        }))
        assertEquals("Owner edit", store.uiState.value.draft?.title)
        store.setRemoteClient(client)
        assertNull(store.uiState.value.draft)
        assertEquals("opened", requestEdit(store)?.getString("status"))
        store.setRemoteClient(NoOpCalendarRemoteSyncClient)
        assertNull(store.uiState.value.draft)
        assertEquals(listOf(standup()), rows)
    }

    private class FakeCalendarSystemProvider(
        private val perms: CalendarPermissionsSnapshot = CalendarPermissionsSnapshot(true, true),
        private val calendars: MutableList<CalendarAccount> = mutableListOf(
            CalendarAccount(
                id = "1",
                displayName = "Personal",
                accountName = "owner@device",
                source = CalendarSource.DEVICE,
                writable = true,
                isPrimary = true,
            ),
        ),
        private val events: MutableList<CalendarEvent> = mutableListOf(),
    ) : CalendarSystemProvider {
        var nextId = 50L
        val deletedIds = mutableListOf<String>()

        override fun permissionsSnapshot(): CalendarPermissionsSnapshot = perms
        override fun readCalendars(): List<CalendarAccount>? = if (perms.readCalendar) calendars.toList() else null
        override fun readEvents(windowStartMs: Long, windowEndMs: Long, calendars: List<CalendarAccount>): List<CalendarEvent>? {
            return if (perms.readCalendar) events.toList() else null
        }

        override fun insertEvent(event: CalendarEvent, zone: ZoneId): String? {
            if (!perms.writeCalendar) return null
            val assigned = (nextId++).toString()
            events += event.copy(id = "dev-$assigned", eventId = assigned)
            return assigned
        }

        override suspend fun updateEvent(original: CalendarEvent, event: CalendarEvent, zone: ZoneId): Boolean {
            if (!perms.writeCalendar) return false
            val idx = events.indexOfFirst { it.id == event.id || it.eventId == event.eventId }
            if (idx < 0) return false
            events[idx] = event
            return true
        }

        override suspend fun inspectDeletion(event: CalendarEvent): CalendarDeletionReview? =
            if (perms.writeCalendar && event in events && !event.repeating) CalendarDeletionReview(event) else null

        override suspend fun deleteReviewed(review: CalendarDeletionReview, scope: CalendarDeleteScope): CalendarDeleteOutcome {
            if (!perms.writeCalendar || !review.allows(scope) || !events.remove(review.event)) return CalendarDeleteOutcome.CONFLICT
            deletedIds += review.event.eventId
            return CalendarDeleteOutcome.REMOVED
        }
    }

    private class CountingDayBroadcaster : DayWidgetBroadcaster {
        var count = 0
        override fun notifyDayChanged() {
            count += 1
        }
    }

    // spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front"
    @Test
    fun allDayInsertPreservesUtcDateAndExclusiveEndAcrossZones() {
        val start = fixedToday.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val end = fixedToday.plusDays(2).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        for (zone in listOf(ZoneId.of("America/Los_Angeles"), ZoneId.of("Asia/Kolkata"))) {
            val store = CalendarStore(zoneProvider = { zone })
            store.openInsertDraft(ParsedCalendarIntent(
                mode = ParsedCalendarIntent.Mode.INSERT_EVENT,
                epochMs = start,
                endEpochMs = end,
                isAllDay = true,
            ))
            val draft = requireNotNull(store.uiState.value.draft)
            assertEquals(fixedToday, draft.startDate)
            assertEquals(fixedToday.plusDays(1), draft.endDate)
            assertEquals(start to end, CalendarDateMath.computeDraftEpochRange(draft, zone))
        }
    }

    @Test
    fun dateAccessibilityIncludesCalendarContextAndEventPresence() {
        val label = calendarDateLabel(fixedToday, fixedToday, true)
        assertTrue(label.contains("today"))
        assertTrue(label.contains("has events"))
        assertFalse(calendarDateLabel(fixedToday, fixedToday.plusDays(1), false).contains("today"))
        assertFalse(calendarDateLabel(fixedToday, fixedToday, false).contains("has events"))
    }

    @Test
    fun startsEmptyWithoutFakeEventsWhenPermissionMissingOrProviderEmpty() = runTest {
        val ungranted = CalendarStore(
            systemProvider = NoOpCalendarSystemProvider(),
            zoneProvider = { utc },
            todayProvider = { fixedToday },
        )
        ungranted.refreshLocalCalendar()
        assertTrue(ungranted.uiState.value.events.isEmpty())
        assertEquals(CalendarDataSource.PERMISSION_REQUIRED, ungranted.uiState.value.dataSource)

        var drawn: CalendarScreenFrame? = null
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            ungranted.uiState.collect { drawn = CalendarScreenFrame(it, fixedToday, emptySet()) }
        }
        fun current() = drawn?.takeIf { it.state === ungranted.uiState.value }
        val caller = Any()
        val actions = ScreenActions<Any, CalendarScreenFrame> { frame ->
            ungranted.calendarScreenSurface(frame) { matches ->
                yield()
                current()?.let(matches)
            }
        }
        fun newEvent() = requireNotNull(actions.offer(caller, current())).targets.single { it.label == NEW_EVENT_LABEL }
        val denied = newEvent()
        ungranted.refreshLocalCalendar()
        assertNull(current())
        yield()
        assertEquals(false, actions.perform(caller, current(), denied.id, ScreenInput.Press))
        val stale = newEvent()
        ungranted.syncRemoteSources()
        assertNull(current())
        yield()
        assertEquals(false, actions.perform(caller, current(), stale.id, ScreenInput.Press))
        val fresh = newEvent()
        assertEquals(true, actions.perform(caller, current(), fresh.id, ScreenInput.Press))
        assertNotNull(ungranted.uiState.value.draft)

        val grantedEmpty = CalendarStore(
            systemProvider = FakeCalendarSystemProvider(),
            zoneProvider = { utc },
            todayProvider = { fixedToday },
        )
        grantedEmpty.refreshLocalCalendar()
        assertTrue(grantedEmpty.uiState.value.events.isEmpty())
        assertEquals(CalendarDataSource.READY, grantedEmpty.uiState.value.dataSource)
    }

    @Test
    fun monthGridAndDateQueriesHandleAllDayAndTimedEvents() {
        val month = YearMonth.of(2026, 12)
        val grid = CalendarDateMath.buildMonthGridMondayFirst(month)
        assertEquals(42, grid.size)
        assertEquals(LocalDate.of(2026, 11, 30), grid.first())

        val allDayStart = LocalDate.of(2026, 12, 8).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val allDayEnd = LocalDate.of(2026, 12, 9).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val timedStart = LocalDate.of(2026, 12, 8).atTime(14, 0).atZone(utc).toInstant().toEpochMilli()
        val timedEnd = LocalDate.of(2026, 12, 8).atTime(15, 0).atZone(utc).toInstant().toEpochMilli()

        val events = listOf(
            CalendarEvent(
                id = "e-timed",
                eventId = "1",
                calendarId = "1",
                calendarName = "Personal",
                source = CalendarSource.DEVICE,
                title = "Design Review",
                startEpochMs = timedStart,
                endEpochMs = timedEnd,
                isAllDay = false,
            ),
            CalendarEvent(
                id = "e-allday",
                eventId = "2",
                calendarId = "1",
                calendarName = "Personal",
                source = CalendarSource.DEVICE,
                title = "Launch Day",
                startEpochMs = allDayStart,
                endEpochMs = allDayEnd,
                isAllDay = true,
            ),
        )

        val dec8Events = CalendarDateMath.eventsOnDate(events, LocalDate.of(2026, 12, 8), utc)
        assertEquals(listOf("Launch Day", "Design Review"), dec8Events.map { it.title })
        val west = ZoneId.of("America/Los_Angeles")
        val allDay = dec8Events.first()
        val sameInstant = allDay.copy(isAllDay = false)
        assertEquals(LocalDate.of(2026, 12, 8), CalendarDateMath.startDate(allDay, west))
        assertEquals(LocalDate.of(2026, 12, 7), CalendarDateMath.startDate(sameInstant, west))
        assertTrue(CalendarDateMath.eventsOnDate(events, LocalDate.of(2026, 12, 9), utc).isEmpty())
        assertEquals(setOf(LocalDate.of(2026, 12, 8)), CalendarDateMath.datesWithEventsInMonth(events, month, utc))
    }

    // spec/app/calendar/index.md, "Story: Move through the days"
    @Test
    fun swipingTowardTheStartAdvancesOneWeekInEitherLayout() {
        val thursday = LocalDate.of(2026, 12, 31)
        for ((direction, forward) in listOf(LayoutDirection.Ltr to -120f, LayoutDirection.Rtl to 120f)) {
            val store = CalendarStore(zoneProvider = { utc }, todayProvider = { thursday })
            fun swipe(dragPx: Float) {
                weekSwipeDate(store.uiState.value.selectedDate, dragPx, direction)?.let(store::selectDate)
            }
            swipe(8f)
            assertEquals(thursday, store.uiState.value.selectedDate)
            swipe(forward)
            assertEquals(LocalDate.of(2027, 1, 7), store.uiState.value.selectedDate)
            assertEquals(YearMonth.of(2027, 1), store.uiState.value.visibleMonth)
            swipe(-forward)
            assertEquals(thursday, store.uiState.value.selectedDate)
            assertEquals(YearMonth.of(2026, 12), store.uiState.value.visibleMonth)
        }
    }

    // spec/app/calendar/index.md, "Picking a day in the week strip or the month dialog shows that day's timeline"
    @Test
    fun eventMarkerStaysOnSaturdayWhenTheNextMonthStartsOnSunday() {
        val saturday = LocalDate.of(2026, 10, 31)
        val sunday = saturday.plusDays(1)
        val event = CalendarEvent(
            id = "october-event",
            eventId = "1",
            calendarId = "1",
            calendarName = "Personal",
            source = CalendarSource.DEVICE,
            title = "Appointment",
            startEpochMs = saturday.atStartOfDay(utc).toInstant().toEpochMilli(),
            endEpochMs = sunday.atStartOfDay(utc).toInstant().toEpochMilli(),
            isAllDay = true,
        )

        assertTrue(saturday in CalendarDateMath.buildWeekDays(sunday))
        for (selected in listOf(saturday, sunday)) {
            val marked = CalendarDateMath.datesWithEventsInMonth(listOf(event), YearMonth.from(selected), utc)
            assertEquals(setOf(saturday), marked)
            assertTrue(calendarDateLabel(saturday, sunday, saturday in marked).endsWith(", has events"))
        }
    }

    @Test
    fun createEditAndDeleteEventsBroadcastDayWidgetRefreshEveryTime() = runTest {
        val provider = FakeCalendarSystemProvider()
        val broadcaster = CountingDayBroadcaster()
        val store = CalendarStore(
            systemProvider = provider,
            widgetBroadcaster = broadcaster,
            zoneProvider = { utc },
            todayProvider = { fixedToday },
        )
        store.refreshLocalCalendar()

        val createVisit = store.openNewEventDraft(date = fixedToday, startHour = 10, startMinute = 0)
        assertTrue(requireNotNull(store.uiState.value.draft).requiresProviderWrite)
        assertTrue(store.updateDraftField(createVisit, CalendarDraftField.TITLE, "Kernel Sync"))
        assertTrue(store.updateDraftField(createVisit, CalendarDraftField.LOCATION, "Room 4B"))
        assertTrue(store.updateDraftField(createVisit, CalendarDraftField.NOTES, "Review boot timing"))
        val created = requireNotNull(store.saveDraft(createVisit))
        assertEquals("Kernel Sync", created.title)
        assertEquals(1, broadcaster.count)
        assertEquals(1, store.uiState.value.events.size)
        assertNull(store.uiState.value.statusBanner)

        val editVisit = requireNotNull(store.openEditEventDraft(created.id))
        assertTrue(store.updateDraftField(editVisit, CalendarDraftField.TITLE, "Kernel Sync v2"))
        assertTrue(store.adjustDraftDuration(editVisit, 30))
        val owner = Any()
        val tomorrow = CalendarDraftControl.QuickDate(fixedToday.plusDays(1))
        val steps = CalendarTimeStep.entries.toSet<CalendarDraftControl>() + tomorrow
        val frame = CalendarScreenFrame(store.uiState.value, fixedToday, steps)
        val actions = ScreenActions<Any, CalendarScreenFrame> {
            store.calendarScreenSurface(it) { matches ->
                matches(CalendarScreenFrame(store.uiState.value, fixedToday, steps))
            }
        }
        val editing = requireNotNull(actions.offer(owner, frame))
        assertEquals("calendar-edit-event", editing.layer)
        val later = editing.targets.single { it.label == "Later start" }
        assertEquals(true, actions.perform(owner, frame, later.id, ScreenInput.Press))
        assertEquals(15, store.uiState.value.draft?.startMinute)
        assertEquals(45, store.uiState.value.draft?.endMinute)
        val editDay = CalendarScreenFrame(store.uiState.value, fixedToday, setOf(tomorrow))
        val date = requireNotNull(actions.offer(owner, editDay)).targets.single { it.label == "Choose date 2026-12-09" }
        assertEquals(true, actions.perform(owner, editDay, date.id, ScreenInput.Press))
        assertEquals(fixedToday.plusDays(1), store.uiState.value.draft?.startDate)
        assertEquals(fixedToday.plusDays(1), store.uiState.value.draft?.endDate)
        assertEquals(1, broadcaster.count)
        val updated = requireNotNull(store.saveDraft(editVisit))
        assertEquals("Kernel Sync v2", updated.title)
        assertEquals(2, broadcaster.count)
        assertNull(store.uiState.value.statusBanner)

        assertTrue(store.requestDeleteEvent(updated.id))
        assertTrue(store.confirmDeleteEvent(updated.id))
        assertTrue(store.uiState.value.events.isEmpty())
        assertEquals(3, broadcaster.count)
        assertNull(store.uiState.value.statusBanner)
        assertEquals(listOf(created.eventId), provider.deletedIds)
    }

    @Test
    fun binderRemoteSyncParsesAgentAndGoogleCloudFeedsAndMergesWithoutDuplicates() = runTest {
        val agentProbe = object : BinderBrokerProbe {
            override val isConnected: Boolean = true
            override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean {
                onConnected("""{"model":"Gemma 4 E2B"}""")
                return true
            }

            override fun unbind() = Unit

            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                return when {
                    frame.path.startsWith(CalendarRemoteRoutes.AGENT_CALENDAR_FEED) -> BrokerResponseFrame(
                        callId = frame.callId,
                        status = 200,
                        bodyJson = """{"state":"complete","events":[{"id":"ag-1","metadata":{"iCalUID":"standup@example.org"},"calendarId":"eliza","calendarSummary":"Alpha Agent","provider":"eliza","title":"Agent Standup","location":"HQ","description":"Daily sync","startAt":"2026-12-08T16:00:00Z","endAt":"2026-12-08T16:30:00Z","isAllDay":false}]}""",
                    )
                    frame.path.startsWith(CalendarRemoteRoutes.AGENT_CALENDAR_LIST) -> BrokerResponseFrame(
                        callId = frame.callId,
                        status = 200,
                        bodyJson = """{"calendars":[{"id":"eliza","summary":"Alpha Agent","provider":"eliza","primary":false}]}""",
                    )
                    else -> BrokerResponseFrame(frame.callId, 404, "{}")
                }
            }
        }

        val capturedCloudQueries = mutableListOf<String>()
        val cloudProbe = object : CloudBrokerProbe {
            override val isConnected: Boolean = true
            override fun connect() = Unit
            override fun disconnect() = Unit
            override suspend fun request(frame: CloudRequestFrame, timeoutMs: Long): CloudResponseFrame {
                return when (frame.path) {
                    CalendarRemoteRoutes.CLOUD_GOOGLE_STATUS -> CloudResponseFrame(
                        frame.callId,
                        200,
                        """{"connected":true}""",
                    )
                    CalendarRemoteRoutes.CLOUD_GOOGLE_ACCOUNTS -> CloudResponseFrame(
                        frame.callId,
                        200,
                        """{"accounts":[{"email":"nubs@alpha.example"}]}""",
                    )
                    CalendarRemoteRoutes.CLOUD_GOOGLE_CALENDAR_FEED -> {
                        capturedCloudQueries += frame.queryJson
                        CloudResponseFrame(
                            frame.callId,
                            200,
                            """{"items":[{"id":"g-99","summary":"Board Call","start":{"dateTime":"2026-12-08T18:00:00Z"},"end":{"dateTime":"2026-12-08T19:00:00Z"}},{"id":"g-dup","iCalUID":"standup@example.org","summary":"Agent Standup","start":{"dateTime":"2026-12-08T16:00:00Z"},"end":{"dateTime":"2026-12-08T16:30:00Z"}}]}""",
                        )
                    }
                    else -> CloudResponseFrame(frame.callId, 404, "{}")
                }
            }
        }

        val syncClient = BinderCalendarRemoteSyncClient(agentProbe, cloudProbe)
        syncClient.connect()
        val store = CalendarStore(
            systemProvider = FakeCalendarSystemProvider(),
            remoteSyncClient = syncClient,
            zoneProvider = { utc },
            todayProvider = { fixedToday },
        )
        store.refreshLocalCalendar()
        store.syncRemoteSources()

        val state = store.uiState.value
        assertTrue(state.syncStatus.agentConnected)
        assertTrue(state.syncStatus.cloudConnected)
        assertEquals("nubs@alpha.example", state.syncStatus.cloudAccountEmail)
        assertEquals(2, state.events.size)
        assertEquals(setOf("Agent Standup", "Board Call"), state.events.map { it.title }.toSet())
        assertEquals(1, capturedCloudQueries.size)
        assertTrue(capturedCloudQueries.single().contains("\"timeZone\":\"Z\""))
    }

    // spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front"
    @Test
    fun extremeExtraAndUriEpochsCannotOverflowCalendarWindowsOrDraftRendering() {
        fun insert(begin: Long?, end: Long?) = CalendarIntentParser.parse(
            CalendarIntentParser.ACTION_INSERT, null, begin, end, null, null, null, false,
        )
        val store = CalendarStore(zoneProvider = { utc }, todayProvider = { fixedToday })
        for (epoch in listOf(Long.MIN_VALUE, Long.MAX_VALUE)) {
            assertNull(CalendarIntentParser.extractEpochFromUri("content://com.android.calendar/time/$epoch"))
            assertNull(insert(epoch, null))
            assertNull(insert(null, epoch))
            assertNull(store.openInsertDraft(ParsedCalendarIntent(ParsedCalendarIntent.Mode.INSERT_EVENT, epoch)))
        }
        store.selectDate(LocalDate.MAX)
        store.selectDate(LocalDate.MIN)
        assertEquals(fixedToday, store.uiState.value.selectedDate)
        assertNull(store.uiState.value.draft)
        val visit = store.openNewEventDraft()
        assertFalse(store.shiftDraftStartDate(visit, Long.MAX_VALUE))
        assertFalse(store.shiftDraftStartDate(visit, Long.MIN_VALUE))
        assertEquals(fixedToday, store.uiState.value.draft?.startDate)
    }

    @Test
    fun invalidAgentDatesRefuseExactlyOnceWithoutNavigatingOrStartingADraft() = runTest {
        val store = CalendarStore(zoneProvider = { utc }, todayProvider = { fixedToday })
        val initial = store.uiState.value
        for (path in listOf(
            "month?date=%2B999999999-12-31", "agenda?date=-999999999-01-01", "day?date=2026-02-31",
            "new?startMs=${Long.MAX_VALUE}", "create?end=${Long.MIN_VALUE}", "create?begin=bad",
        )) {
            val replies = mutableListOf<Pair<Boolean, String?>>()
            val verified = VerifiedAgentOpen("alpha://calendar/$path", "cal", 1, "nonce", null,
                AgentOpenReplySink { _, switched, _, error -> replies += switched to error })
            assertFalse(CalendarAgentOpenHandler.apply(store, verified, utc))
            assertEquals(false to AlphaAgentOpenContract.FAIL_ROUTE_REFUSED, replies.single())
            assertEquals(initial, store.uiState.value)
        }
    }

    // spec/app/calendar/index.md, "An event opens from the rows shown, with what it offers"
    // spec/app/calendar/index.md, "A read the phone cut short, or Google gave only in part, is shown as limited, never as complete"
    @Test
    fun numberedActionsRequireCompleteReadsAndCountOwnerOnlyRowsWithoutOfferingThem() = runTest {
        val start = fixedToday.atTime(9, 0).atZone(utc).toInstant().toEpochMilli()
        val phone = CalendarEvent("device", "1", "1", "Personal", CalendarSource.DEVICE, "Private",
            startEpochMs = start, endEpochMs = start + 3_600_000L)
        val series = phone.copy(id = "series", eventId = "2", repeating = true,
            startEpochMs = start - 3_600_000L, endEpochMs = start)
        val cloud = phone.copy(id = "cloud", eventId = "3", source = CalendarSource.GOOGLE_CLOUD,
            startEpochMs = start - 7_200_000L, endEpochMs = start - 3_600_000L)
        var remote = CalendarRemoteSnapshot(cloudConnected = true, events = listOf(cloud), incomplete = true)
        val store = CalendarStore(
            systemProvider = FakeCalendarSystemProvider(events = mutableListOf(series, phone)),
            remoteSyncClient = object : CalendarRemoteSyncClient by NoOpCalendarRemoteSyncClient {
                override suspend fun fetchRemoteSnapshot(windowStartMs: Long, windowEndMs: Long, zone: ZoneId) = remote
            },
            zoneProvider = { utc },
            todayProvider = { fixedToday },
        )
        val caller = Any()
        val actions = ScreenActions<Any, CalendarScreenFrame> { store.calendarScreenSurface(it) { null } }
        fun labels(): List<String> {
            val state = store.uiState.value
            val rows = state.events.mapIndexed { index, event -> CalendarEventRow(index + 1, event, Any()) }
            val frame = CalendarScreenFrame(state, fixedToday, emptySet(), visibleEventRows = rows, drawnEvent = state.selectedEvent)
            return requireNotNull(actions.offer(caller, frame)).targets.map { it.label }
        }
        store.refreshLocalCalendar()
        store.syncRemoteSources()
        assertEquals(3, store.uiState.value.events.size)
        assertTrue(labels().none { it.startsWith("Open event in position ") })
        val cloudId = store.uiState.value.events.first().id
        assertTrue(store.openEvent(cloudId))
        assertFalse(EDIT_EVENT_LABEL in labels())
        store.closeEventDetail()
        remote = remote.copy(incomplete = false)
        store.syncRemoteSources()
        assertEquals(listOf("Open event in position 3"), labels().filter { it.startsWith("Open event in position ") })
    }

    // spec/app/calendar/index.md, "Schedule and Search open an event in the loaded window without changing the selected day"
    @Test
    fun listRowsKeepTheDayAndMonthWhileADirectLinkFollowsTheEvent() = runTest {
        val otherDay = fixedToday.plusMonths(1)
        val event = standup(date = otherDay)
        val store = CalendarStore(
            systemProvider = FakeCalendarSystemProvider(events = mutableListOf(event)),
            zoneProvider = { utc },
            todayProvider = { fixedToday },
        )
        store.refreshLocalCalendar()
        store.selectViewMode(CalendarViewMode.AGENDA)
        fun openAndReturn() {
            val before = store.uiState.value
            assertTrue(store.openEvent(event.id))
            assertEquals(event.id, store.uiState.value.selectedEventId)
            assertEquals(fixedToday, store.uiState.value.selectedDate)
            store.closeEventDetail()
            val after = store.uiState.value
            assertEquals(fixedToday, after.selectedDate)
            assertEquals(YearMonth.from(fixedToday), after.visibleMonth)
            assertEquals(CalendarViewMode.AGENDA, after.viewMode)
            assertEquals(before.panel, after.panel)
        }
        openAndReturn()
        store.openCalendarSearch()
        store.updateCalendarSearch("Standup")
        openAndReturn()
        assertEquals(CalendarPanel.Search("Standup"), store.uiState.value.panel)
        store.closeCalendarPanel()
        assertTrue(store.openEventEnsuringLoaded(event.id))
        assertEquals(otherDay, store.uiState.value.selectedDate)
        assertEquals(YearMonth.from(otherDay), store.uiState.value.visibleMonth)
    }

    // spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front"
    @Test
    fun dayScheduleAndSearchOpenOnlyTheRenderedEventOccurrence() = runTest {
        val start = fixedToday.atTime(9, 0).atZone(utc).toInstant().toEpochMilli()
        val morning = CalendarEvent(
            id = "device-morning",
            eventId = "morning",
            calendarId = "1",
            calendarName = "Personal",
            source = CalendarSource.DEVICE,
            title = "Private morning appointment",
            startEpochMs = start,
            endEpochMs = start + 3_600_000L,
        )
        val afternoon = morning.copy(
            id = "device-afternoon",
            eventId = "afternoon",
            title = "Private afternoon appointment",
            startEpochMs = start + 14_400_000L,
            endEpochMs = start + 18_000_000L,
        )
        val store = CalendarStore(
            systemProvider = FakeCalendarSystemProvider(events = mutableListOf(morning, afternoon)),
            zoneProvider = { utc },
            todayProvider = { fixedToday },
        )
        store.refreshLocalCalendar()
        val caller = Any()
        var visible = emptyList<CalendarEventRow>()
        var drawDetail = true
        var drawDayChip = false
        fun rendered(): CalendarScreenFrame {
            val state = store.uiState.value
            val navigation = if (drawDayChip && state.viewMode == CalendarViewMode.AGENDA && state.panel == CalendarPanel.Closed) {
                setOf(CalendarViewMode.DAY.label)
            } else emptySet()
            return CalendarScreenFrame(state, fixedToday, emptySet(), navigation, visible,
                drawnEvent = state.selectedEvent.takeIf { drawDetail })
        }
        var mounted = rendered()
        val actions = ScreenActions<Any, CalendarScreenFrame> {
            store.calendarScreenSurface(it) { matches ->
                mounted = rendered()
                true.takeIf { matches(mounted) }
            }
        }
        fun offer() = requireNotNull(actions.offer(caller, mounted))
        fun rows() = offer().targets.filter { it.label.startsWith("Open event in position ") }
        suspend fun press(label: String) = actions.perform(caller, mounted,
            offer().targets.single { it.label == label && it.role == "button" }.id, ScreenInput.Press)

        assertTrue(rows().isEmpty())
        visible = listOf(CalendarEventRow(2, afternoon, Any()))
        mounted = rendered()
        val beforeScroll = rows().single()
        assertEquals("Open event in position 2", beforeScroll.label)
        assertFalse(offer().toString().contains(afternoon.title))
        visible = emptyList()
        mounted = rendered()
        assertEquals(false, actions.perform(caller, mounted, beforeScroll.id, ScreenInput.Press))
        assertNull(store.uiState.value.selectedEvent)
        assertTrue(rows().isEmpty())

        visible = listOf(CalendarEventRow(2, afternoon, Any()))
        mounted = rendered()
        assertEquals(true, press("Open event in position 2"))
        assertEquals(afternoon.id, store.uiState.value.selectedEvent?.id)
        assertEquals("calendar-event-detail", offer().layer)
        assertTrue(rows().isEmpty())
        assertEquals(true, press(CLOSE_EVENT_LABEL))
        assertEquals(true, press(OPEN_MONTH_PICKER_LABEL))
        assertTrue(rows().isEmpty())
        assertEquals(true, press(CalendarViewMode.AGENDA.label))
        assertEquals("calendar-agenda", offer().layer)
        visible = listOf(CalendarEventRow(1, morning, Any()), CalendarEventRow(2, afternoon, Any()))
        mounted = rendered()
        assertEquals(true, press("Open event in position 1"))
        assertEquals(morning.id, store.uiState.value.selectedEvent?.id)
        assertEquals(true, press(CLOSE_EVENT_LABEL))
        assertEquals("calendar-agenda", offer().layer)
        assertEquals(true, press(OPEN_MONTH_PICKER_LABEL))
        assertEquals(true, press(SEARCH_EVENTS_LABEL))
        val search = offer().targets.single { it.label == SEARCH_EVENTS_LABEL && it.role == "field" }
        visible = emptyList()
        assertEquals(true, actions.perform(caller, mounted, search.id, ScreenInput.Fill("morning")))
        assertTrue(rows().isEmpty())

        visible = listOf(CalendarEventRow(1, morning, Any()), CalendarEventRow(1, afternoon, Any()))
        mounted = rendered()
        assertTrue(rows().isEmpty())
        visible = listOf(CalendarEventRow(1, morning, Any()))
        mounted = rendered()
        drawDetail = false
        assertNull(press("Open event in position 1"))
        assertEquals(morning.id, store.uiState.value.selectedEvent?.id)
        assertEquals(CalendarPanel.Search("morning"), store.uiState.value.panel)
        assertEquals(true, press(CLOSE_EVENT_LABEL))
        drawDetail = true
        visible = listOf(CalendarEventRow(1, morning, Any()))
        mounted = rendered()
        assertEquals(true, press("Open event in position 1"))
        assertEquals(morning.id, store.uiState.value.selectedEvent?.id)
        assertEquals(true, press(CLOSE_EVENT_LABEL))
        assertEquals(CalendarPanel.Search("morning"), store.uiState.value.panel)
        assertEquals(true, press(CLOSE_SEARCH_LABEL))
        assertEquals("calendar-agenda", offer().layer)
        assertFalse(offer().targets.any { it.label == CalendarViewMode.DAY.label })
        drawDayChip = true
        mounted = rendered()
        assertEquals(true, press(CalendarViewMode.DAY.label))
        assertEquals("calendar-day", offer().layer)
        assertEquals(fixedToday, store.uiState.value.selectedDate)
    }

    @Test
    fun intentParserDirectActionsContextAndAgentOpenWorkTogether() = runTest {
        val viewIntent = requireNotNull(
            CalendarIntentParser.parse(
                action = CalendarIntentParser.ACTION_VIEW,
                dataUri = "content://com.android.calendar/time/1796688000000",
                beginTimeExtra = null,
                endTimeExtra = null,
                titleExtra = null,
                locationExtra = null,
                descriptionExtra = null,
                allDayExtra = false,
            ),
        )
        assertEquals(ParsedCalendarIntent.Mode.VIEW_DATE, viewIntent.mode)
        assertEquals(1796688000000L, viewIntent.epochMs)

        val insertIntent = requireNotNull(
            CalendarIntentParser.parse(
                action = CalendarIntentParser.ACTION_INSERT,
                dataUri = null,
                beginTimeExtra = 1796688000000L,
                endTimeExtra = 1796691600000L,
                titleExtra = "Flight",
                locationExtra = "SFO",
                descriptionExtra = "Gate B12",
                allDayExtra = false,
            ),
        )
        assertEquals(ParsedCalendarIntent.Mode.INSERT_EVENT, insertIntent.mode)
        assertEquals("Flight", insertIntent.title)

        val store = CalendarStore(
            systemProvider = FakeCalendarSystemProvider(),
            zoneProvider = { utc },
            todayProvider = { fixedToday },
        )
        store.refreshLocalCalendar()
        val caller = Any()
        var visibleControls = emptySet<CalendarDraftControl>()
        var days = emptySet<LocalDate>()
        var hours = emptySet<String>()
        fun rendered() = CalendarScreenFrame(store.uiState.value, fixedToday, visibleControls, days.map { it.toString() }.toSet() + hours)
        var mounted = rendered()
        val actions = ScreenActions<Any, CalendarScreenFrame> {
            store.calendarScreenSurface(it) { matches ->
                mounted = rendered()
                if (matches(mounted)) true else null
            }
        }
        fun offer() = requireNotNull(actions.offer(caller, mounted))
        suspend fun press(label: String) =
            actions.perform(caller, mounted, offer().targets.single { it.role == "button" && it.label == label }.id, ScreenInput.Press)
        suspend fun fill(label: String, value: String) =
            actions.perform(caller, mounted, offer().targets.single { it.role == "field" && it.label == label }.id, ScreenInput.Fill(value))

        val dayOffer = offer()
        assertEquals("calendar-day", dayOffer.layer)
        assertFalse(dayOffer.targets.any { it.label == CalendarViewMode.AGENDA.label || it.label == NEXT_PERIOD_LABEL })
        hours = setOf("New event at 23:00", "11 PM", "New event at 22:00", "12 AM")
        mounted = rendered()
        val late = offer().targets.single { it.label.startsWith("New event at ") }
        hours = emptySet()
        mounted = rendered()
        assertEquals(false, actions.perform(caller, mounted, late.id, ScreenInput.Press))
        assertNull(store.uiState.value.draft)
        hours = setOf("New event at 23:00", "11 PM")
        mounted = rendered()
        visibleControls = setOf(CalendarDraftField.TITLE)
        assertEquals(true, press("New event at 23:00"))
        val overnight = requireNotNull(store.uiState.value.draft)
        assertEquals(23, overnight.startHour)
        assertEquals(0, overnight.endHour)
        assertEquals(fixedToday.plusDays(1), overnight.endDate)
        val lastDate = fixedToday.plusDays(13)
        val chip = CalendarDraftControl.QuickDate(lastDate)
        visibleControls = setOf(chip, CalendarDraftControl.QuickDate(fixedToday), CalendarDraftControl.QuickDate(lastDate.plusDays(1)))
        mounted = rendered()
        val day = offer().targets.single { it.label.startsWith("Choose date ") }
        visibleControls = emptySet()
        mounted = rendered()
        assertEquals(false, actions.perform(caller, mounted, day.id, ScreenInput.Press))
        assertEquals(overnight, store.uiState.value.draft)
        visibleControls = setOf(chip)
        mounted = rendered()
        assertEquals(true, press("Choose date 2026-12-21"))
        assertEquals(overnight.copy(startDate = lastDate, endDate = lastDate.plusDays(1)), store.uiState.value.draft)
        assertFalse(offer().targets.any { it.label.startsWith("Choose date ") })
        hours = emptySet()
        visibleControls = emptySet()
        assertEquals(true, press(CANCEL_EVENT_DRAFT_LABEL))
        assertTrue(store.uiState.value.events.isEmpty())
        val yearEnd = LocalDate.of(2026, 12, 31)
        val nextYear = yearEnd.plusDays(1)
        store.selectDate(yearEnd)
        days = setOf(yearEnd, nextYear, nextYear.plusWeeks(1))
        mounted = rendered()
        assertEquals(listOf("Choose date 2027-01-01"), offer().targets.map { it.label }.filter { it.startsWith("Choose date ") })
        val hiddenDate = offer().targets.single { it.label == "Choose date 2027-01-01" }.id
        days = emptySet()
        mounted = rendered()
        assertEquals(false, actions.perform(caller, mounted, hiddenDate, ScreenInput.Press))
        days = setOf(yearEnd, nextYear)
        mounted = rendered()
        assertEquals(true, press("Choose date 2027-01-01"))
        assertEquals(nextYear, store.uiState.value.selectedDate)
        assertFalse(offer().targets.any { it.label == "Choose date 2027-01-01" })
        days = emptySet()
        assertNull(press("Choose date 2026-12-31"))
        store.selectDate(fixedToday)
        mounted = rendered()
        days = setOf(fixedToday, fixedToday.plusDays(1), fixedToday.withDayOfMonth(1).minusDays(1))
        assertEquals(true, press(OPEN_MONTH_PICKER_LABEL))
        assertEquals("calendar-month", offer().layer)
        assertFalse(offer().targets.any { it.label == NEW_EVENT_LABEL })
        assertEquals(listOf("Choose day 9"), offer().targets.map { it.label }.filter { it.startsWith("Choose day ") })
        val hiddenDay = offer().targets.single { it.label == "Choose day 9" }.id
        days = emptySet()
        mounted = rendered()
        assertEquals(false, actions.perform(caller, mounted, hiddenDay, ScreenInput.Press))
        assertFalse(offer().targets.any { it.label == "Choose day 9" })
        days = setOf(fixedToday.plusDays(1))
        mounted = rendered()
        val oldMonth = offer().targets.single { it.label == "Choose day 9" }.id
        days = setOf(fixedToday.plusMonths(1).plusDays(1))
        assertEquals(true, press(NEXT_PERIOD_LABEL))
        assertEquals(false, actions.perform(caller, mounted, oldMonth, ScreenInput.Press))
        assertEquals(fixedToday.plusMonths(1), store.uiState.value.selectedDate)
        days = setOf(fixedToday.plusDays(1))
        assertEquals(true, press(PREV_PERIOD_LABEL))
        assertEquals(fixedToday, store.uiState.value.selectedDate)
        days = setOf(fixedToday.plusMonths(1).plusDays(1))
        assertEquals(true, press(NEXT_PERIOD_LABEL))
        val beforeManualChange = offer().targets.single { it.label == "Choose day 9" }.id
        store.shiftMonthPicker(-1)
        assertEquals(false, actions.perform(caller, mounted, beforeManualChange, ScreenInput.Press))
        assertEquals(fixedToday, store.uiState.value.selectedDate)
        store.shiftMonthPicker(1)
        mounted = rendered()
        val priorVisit = offer().targets.single { it.label == "Choose day 9" }.id
        store.closeCalendarPanel()
        store.openMonthPicker()
        assertEquals(false, actions.perform(caller, mounted, priorVisit, ScreenInput.Press))
        mounted = rendered()
        assertEquals(true, press("Choose day 9"))
        assertEquals(LocalDate.of(2027, 1, 9), store.uiState.value.selectedDate)
        assertEquals("calendar-day", offer().layer)
        assertFalse(offer().targets.any { it.label == "Choose day 9" })
        assertEquals(true, press(OPEN_MONTH_PICKER_LABEL))
        assertEquals(true, press(SEARCH_EVENTS_LABEL))
        assertEquals("calendar-search", offer().layer)
        assertEquals(true, fill(SEARCH_EVENTS_LABEL, "Dental office"))
        assertEquals(CalendarPanel.Search("Dental office"), store.uiState.value.panel)
        val searchContext = CalendarContextBuilder.fromState(store.uiState.value, utc)
        assertEquals("search", searchContext.screen)
        assertFalse(searchContext.toString().contains("Dental office"))
        assertEquals(true, press(CLOSE_SEARCH_LABEL))
        assertEquals(CalendarPanel.Closed, store.uiState.value.panel)
        assertEquals(true, press(OPEN_MONTH_PICKER_LABEL))
        assertEquals(true, press(CalendarViewMode.AGENDA.label))
        assertEquals(CalendarViewMode.AGENDA, store.uiState.value.viewMode)

        assertEquals(fixedToday, store.uiState.value.selectedDate)
        days = setOf(fixedToday.plusDays(1))
        assertEquals(true, press(OPEN_MONTH_PICKER_LABEL))
        assertEquals(true, press("Choose day 9"))
        days = setOf(LocalDate.of(2027, 1, 8))
        assertEquals(true, press(OPEN_MONTH_PICKER_LABEL))
        assertEquals(true, press(NEXT_PERIOD_LABEL))
        assertEquals(true, press("Choose day 8"))
        assertEquals(fixedToday.plusMonths(1), store.uiState.value.selectedDate)
        assertEquals(CalendarPanel.Closed, store.uiState.value.panel)
        assertEquals("calendar-day", offer().layer)
        assertEquals(true, press(OPEN_MONTH_PICKER_LABEL))
        assertEquals(true, press(CalendarViewMode.AGENDA.label))
        visibleControls = setOf(CalendarDraftField.TITLE)
        assertEquals(true, press(NEW_EVENT_LABEL))
        val initialDraft = requireNotNull(store.uiState.value.draft)

        val draftOffer = offer()
        assertEquals("calendar-new-event", draftOffer.layer)
        assertFalse(draftOffer.targets.any { it.label in setOf(CalendarDraftField.LOCATION.label, CalendarDraftField.NOTES.label, "Save") })
        val titleField = draftOffer.targets.single { it.label == CalendarDraftField.TITLE.label }.id
        assertEquals(false, actions.perform(Any(), mounted, titleField, ScreenInput.Fill("Other caller")))
        assertEquals(true, fill(CalendarDraftField.TITLE.label, "Dentist"))
        assertEquals(initialDraft.visit, store.uiState.value.draft?.visit)
        assertEquals("Dentist", store.uiState.value.draft?.title)
        assertEquals(false, actions.perform(caller, mounted, titleField, ScreenInput.Fill("Stale field")))
        assertFalse(offer().targets.any { it.label == "Earlier start" })
        visibleControls = CalendarTimeStep.entries.toSet()
        mounted = CalendarScreenFrame(store.uiState.value, fixedToday, visibleControls)
        val staleStep = offer().targets.single { it.label == "Later start" }.id
        assertEquals(true, press("Earlier start"))
        assertEquals(initialDraft.copy(title = "Dentist", startHour = 8, startMinute = 45, endHour = 9, endMinute = 45),
            store.uiState.value.draft)
        assertEquals(false, actions.perform(caller, mounted, staleStep, ScreenInput.Press))
        assertEquals(true, press("Later start"))
        assertEquals(initialDraft.copy(title = "Dentist"), store.uiState.value.draft)
        assertEquals(true, press("Shorter duration"))
        assertEquals(initialDraft.copy(title = "Dentist", endHour = 9, endMinute = 45), store.uiState.value.draft)
        visibleControls = emptySet()
        assertNull(press("Longer duration"))
        assertEquals(initialDraft.copy(title = "Dentist"), store.uiState.value.draft)
        visibleControls = CalendarTimeStep.entries.toSet<CalendarDraftControl>() + CalendarDraftControl.AllDay
        mounted = CalendarScreenFrame(store.uiState.value, fixedToday, visibleControls)
        val oldTime = offer().targets.single { it.label == "Earlier start" }
        assertEquals(true, press("All day"))
        assertEquals(initialDraft.copy(title = "Dentist", isAllDay = true), store.uiState.value.draft)
        assertEquals(false, actions.perform(caller, mounted, oldTime.id, ScreenInput.Press))
        assertFalse(offer().targets.any { it.label == "Earlier start" })
        visibleControls = CalendarTimeStep.entries.toSet()
        assertEquals(true, press("All day"))
        assertEquals(initialDraft.copy(title = "Dentist"), store.uiState.value.draft)
        assertTrue(store.setDraftAllDay(initialDraft.visit, true))
        mounted = CalendarScreenFrame(store.uiState.value, fixedToday, CalendarTimeStep.entries.toSet())
        assertEquals(listOf(CANCEL_EVENT_DRAFT_LABEL), offer().targets.map { it.label })
        assertTrue(store.setDraftAllDay(initialDraft.visit, false))
        mounted = CalendarScreenFrame(store.uiState.value, fixedToday, setOf(CalendarDraftField.LOCATION))
        visibleControls = emptySet()
        assertNull(fill(CalendarDraftField.LOCATION.label, "Clinic"))
        assertEquals("Clinic", store.uiState.value.draft?.location)
        assertFalse(offer().targets.any { it.label == CalendarDraftField.LOCATION.label })
        visibleControls = setOf(CalendarDraftField.NOTES)
        mounted = CalendarScreenFrame(store.uiState.value, fixedToday, visibleControls)
        assertEquals(true, fill(CalendarDraftField.NOTES.label, "First line\nSecond line"))
        assertEquals("First line\nSecond line", store.uiState.value.draft?.description)

        assertEquals(true, press(CANCEL_EVENT_DRAFT_LABEL))
        assertNull(store.uiState.value.draft)
        assertTrue(store.uiState.value.events.isEmpty())
        assertEquals("calendar-agenda", offer().layer)

        visibleControls = CalendarTimeStep.entries.toSet()
        for (minute in listOf(30, 45)) {
            store.openNewEventDraft(startHour = 23, startMinute = minute, endHour = 23, endMinute = 45)
            mounted = CalendarScreenFrame(store.uiState.value, fixedToday, visibleControls)
            assertEquals(setOf("Earlier start", CANCEL_EVENT_DRAFT_LABEL), offer().targets.map { it.label }.toSet())
            assertEquals(true, press(CANCEL_EVENT_DRAFT_LABEL))
        }

        val replies = mutableListOf<Pair<Boolean, String?>>()
        val openDay = VerifiedAgentOpen(
            uri = "alpha://calendar/day?date=2026-12-15",
            claimId = "cal-1",
            ticket = 1,
            nonce = "nc-1",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies += switched to err },
        )
        val activeDraft = store.openNewEventDraft(prefillTitle = "Keep")
        assertFalse(CalendarAgentOpenHandler.apply(store, VerifiedAgentOpen(openDay.uri, "cal-2", 2, "nc-2", null), utc))
        assertEquals("Keep", store.uiState.value.draft?.title)
        assertTrue(store.closeDraft(activeDraft))
        assertTrue(CalendarAgentOpenHandler.apply(store, openDay, utc))
        assertEquals(CalendarViewMode.DAY, store.uiState.value.viewMode)
        assertEquals(LocalDate.of(2026, 12, 15), store.uiState.value.selectedDate)
        assertEquals(true to null, replies.last())

        val snapshot = CalendarContextBuilder.fromState(store.uiState.value, utc)
        assertEquals("calendar", snapshot.view)
        assertEquals("day", snapshot.screen)
        assertTrue(snapshot.summary.contains("2026-12-15"))
        assertFalse(snapshot.sensitive)
    }

    // spec/app/calendar/index.md, "Story: Look at an event"
    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun contextNamesTheCalendarScreenWithoutEventOrDraftContents() {
        val event = CalendarEvent(
            id = "private-event", eventId = "42", calendarId = "1", calendarName = "Personal",
            source = CalendarSource.DEVICE, title = "Appointment", startEpochMs = 1_800_000L, endEpochMs = 3_600_000L,
        )
        val detail = CalendarUiState(selectedDate = fixedToday, events = listOf(event), selectedEventId = event.id)
        val draft = CalendarDraft(visit = 1L, startDate = fixedToday, endDate = fixedToday, title = event.title)
        val contexts = listOf(
            CalendarContextBuilder.fromState(detail, utc),
            CalendarContextBuilder.fromState(detail.copy(draft = draft.copy(editingEvent = event)), utc),
            CalendarContextBuilder.fromState(CalendarUiState(draft = draft), utc),
        )
        assertEquals(listOf("event_detail", "edit_event", "new_event"), contexts.map { it.screen })
        assertEquals(listOf("Calendar event details", "Editing calendar event", "Creating calendar event"), contexts.map { it.summary })
        for (context in contexts) {
            assertNull(context.focusedEntityId)
            assertFalse(context.route.contains(event.id))
            assertTrue(context.metadata.isEmpty())
        }
    }

    @Test
    fun providerMappersMapAccessLevelsAndExpandAgendaGroupsCleanly() {
        val calendars = CalendarProviderMappers.mapCalendars(
            listOf(
                RawCalendarRow(1L, "Work", "work@alpha.example", CalendarProviderMappers.ACCESS_CONTRIBUTOR, true),
                RawCalendarRow(2L, "Holidays", "us@holidays", 200, false),
            ),
        )
        assertEquals(2, calendars.size)
        assertTrue(calendars[0].writable)
        assertFalse(calendars[1].writable)

        val day1Start = LocalDate.of(2026, 12, 8).atTime(9, 0).atZone(utc).toInstant().toEpochMilli()
        val day2Start = LocalDate.of(2026, 12, 10).atTime(11, 0).atZone(utc).toInstant().toEpochMilli()
        val mapped = CalendarProviderMappers.mapInstances(
            rows = listOf(
                RawCalendarInstanceRow(1L, 10L, 1L, "Sprint Kickoff", "Agenda", "Room A", day1Start, day1Start + 3_600_000L, false, null, 500),
                RawCalendarInstanceRow(2L, 11L, 2L, "", null, null, day2Start, day2Start, false, "FREQ=YEARLY", 200),
            ),
            calendars = calendars,
        )
        assertEquals("Sprint Kickoff", mapped[0].title)
        assertTrue(mapped[0].editable)
        assertEquals("(No title)", mapped[1].title)
        assertFalse(mapped[1].editable)
        assertEquals(day2Start + 3_600_000L, mapped[1].endEpochMs)

        val agenda = CalendarDateMath.groupAgendaEvents(mapped, LocalDate.of(2026, 12, 8), 5, utc)
        assertEquals(2, agenda.size)
        assertEquals(LocalDate.of(2026, 12, 8), agenda[0].first)
        assertEquals(LocalDate.of(2026, 12, 10), agenda[1].first)
    }

    @Test
    fun hiddenAndRevokedCalendarsAreExcludedAndFreeBusyEventsDoNotExposeDetails() {
        val calendars = CalendarProviderMappers.mapCalendars(listOf(
            RawCalendarRow(1, "Work", "owner", 500, true),
            RawCalendarRow(2, "Busy", "other", 100, false),
            RawCalendarRow(3, "Revoked", "other", 0, false),
        ))
        assertEquals(listOf("1", "2"), calendars.map { it.id })
        val raw = RawCalendarInstanceRow(1, 10, 1, "Private", "Agenda", "Conf A", 10, 20, false, "FREQ=DAILY", 500)
        val events = CalendarProviderMappers.mapInstances(listOf(
            raw.copy(accessLevel = 100),
            raw.copy(calendarId = 2),
            raw.copy(calendarId = 3),
            raw.copy(calendarId = 99),
            raw.copy(accessLevel = 0),
        ), calendars)
        assertEquals(listOf("1", "2"), events.map { it.calendarId })
        for (event in events) {
            assertEquals("Busy", event.title)
            assertNull(event.providerTitle)
            assertEquals("", event.location)
            assertEquals("", event.description)
            assertNull(event.recurrenceRule)
            assertFalse(event.editable)
        }
    }

    @Test
    fun disappearingCalendarRemovesSelectedEventAndProviderEdit() = runTest {
        val calendars = mutableListOf(CalendarAccount("1", "Work", "owner", CalendarSource.DEVICE, true))
        val provider = FakeCalendarSystemProvider(calendars = calendars)
        val store = CalendarStore(provider, zoneProvider = { utc }, todayProvider = { fixedToday })
        store.refreshLocalCalendar()
        val created = requireNotNull(store.saveDraft(store.openNewEventDraft(prefillTitle = "Private")))
        val edit = requireNotNull(store.openEditEventDraft(created.id))
        calendars.clear()
        store.refreshLocalCalendar()
        assertNull(store.uiState.value.selectedEvent)
        assertNull(store.uiState.value.draft)
        assertTrue(store.uiState.value.events.isEmpty())
        assertNull(store.saveDraft(edit))
    }

    @Test
    fun failedOrTruncatedDeviceReadsStayIncompleteAcrossRemoteRefreshUntilRecovery() = runTest {
        val raw = FakeCalendarSystemProvider()
        var calendarsAvailable = false
        var permitted = true
        var events: List<CalendarEvent>? = null
        var instanceQueries = 0
        val provider = object : CalendarSystemProvider by raw {
            override fun permissionsSnapshot() = CalendarPermissionsSnapshot(permitted, permitted)
            override fun readCalendars() = if (calendarsAvailable) raw.readCalendars() else null
            override fun readEvents(windowStartMs: Long, windowEndMs: Long, calendars: List<CalendarAccount>): List<CalendarEvent>? {
                instanceQueries++
                return events
            }
        }
        val store = CalendarStore(provider, zoneProvider = { utc }, todayProvider = { fixedToday })
        store.refreshLocalCalendar()
        assertEquals(0, instanceQueries)
        assertTrue(store.uiState.value.syncStatus.deviceIncomplete)
        calendarsAvailable = true
        store.refreshLocalCalendar()
        assertEquals(1, instanceQueries)
        assertNotNull(store.uiState.value.syncStatus.readNotice)
        val limit = CalendarProviderMappers.VISIBLE_EVENT_LIMIT
        events = (0..limit).map { index ->
            CalendarEvent("dev-$index", "$index", "1", "Personal", CalendarSource.DEVICE, "Busy",
                startEpochMs = 100, endEpochMs = 200)
        }
        store.refreshLocalCalendar()
        store.syncRemoteSources()
        assertEquals(limit, store.uiState.value.events.size)
        assertNotNull(store.uiState.value.syncStatus.readNotice)
        assertEquals("true", CalendarContextBuilder.fromState(store.uiState.value).metadata["incomplete"])
        val caller = Any()
        var visible = setOf(RETRY_CALENDAR_LABEL, fixedToday.toString())
        fun draw() = CalendarScreenFrame(store.uiState.value, fixedToday, emptySet(), visible)
        var mounted = draw()
        val actions = ScreenActions<Any, CalendarScreenFrame> {
            store.calendarScreenSurface(it) { matches ->
                mounted = draw()
                if (matches(mounted)) true else null
            }
        }
        fun offer() = requireNotNull(actions.offer(caller, mounted))
        suspend fun press(label: String) =
            actions.perform(caller, mounted, offer().targets.single { it.label == label }.id, ScreenInput.Press)

        assertNull(press(RETRY_CALENDAR_LABEL))
        mounted = draw()
        events = emptyList()
        visible = setOf(fixedToday.toString())
        assertEquals(true, press(RETRY_CALENDAR_LABEL))
        assertTrue(store.uiState.value.events.isEmpty())
        assertNull(store.uiState.value.syncStatus.readNotice)
        assertFalse(offer().targets.any { it.label == RETRY_CALENDAR_LABEL })

        store.openMonthPicker()
        visible = setOf(REFRESH_CALENDAR_LABEL)
        mounted = draw()
        val reads = instanceQueries
        assertEquals(true, press(REFRESH_CALENDAR_LABEL))
        assertEquals(reads + 1, instanceQueries)
        assertEquals(CalendarPanel.Month, store.uiState.value.panel)
        val oldOwner = offer().targets.single { it.label == REFRESH_CALENDAR_LABEL }.id
        var remote = CalendarRemoteSnapshot(agentConnected = true)
        store.setRemoteClient(object : CalendarRemoteSyncClient by NoOpCalendarRemoteSyncClient {
            override suspend fun fetchRemoteSnapshot(windowStartMs: Long, windowEndMs: Long, zone: ZoneId) = remote
        })
        assertEquals(false, actions.perform(caller, mounted, oldOwner, ScreenInput.Press))
        mounted = draw()
        assertEquals(true, press(REFRESH_CALENDAR_LABEL))
        remote = CalendarRemoteSnapshot(agentConnected = true, incomplete = true)
        assertNull(press(REFRESH_CALENDAR_LABEL))
        mounted = draw()
        val revoked = offer().targets.single { it.label == REFRESH_CALENDAR_LABEL }.id
        permitted = false
        assertEquals(false, actions.perform(caller, mounted, revoked, ScreenInput.Press))
    }

    @Test
    fun failedLocalWritesRetainDraftAndOriginalUntilRetryCommits() = runTest {
        val db = InMemoryLocalCalendarEventStore()
        var fail = true
        val local = object : LocalCalendarEventStore by db {
            override fun upsertEvent(event: CalendarEvent) = if (fail) null else db.upsertEvent(event)
        }
        val widgets = CountingDayBroadcaster()
        val store = CalendarStore(localEventStore = local, widgetBroadcaster = widgets,
            zoneProvider = { utc }, todayProvider = { fixedToday })
        val create = store.openNewEventDraft(prefillTitle = "Private")
        assertNull(store.saveDraft(create))
        assertTrue(store.uiState.value.events.isEmpty())
        assertNotNull(store.uiState.value.draft?.errorMessage)
        assertEquals(0, widgets.count)
        fail = false
        val saved = requireNotNull(store.saveDraft(create))
        val edit = requireNotNull(store.openEditEventDraft(saved.id))
        assertTrue(store.updateDraftField(edit, CalendarDraftField.TITLE, "Updated"))
        fail = true
        assertNull(store.saveDraft(edit))
        assertEquals("Updated", store.uiState.value.draft?.title)
        assertEquals("Private", store.uiState.value.events.single().title)
        assertEquals(1, widgets.count)
        fail = false
        assertEquals("Updated", store.saveDraft(edit)?.title)
        assertEquals("Updated", db.readEvents(0L, Long.MAX_VALUE).single().title)
        assertEquals(2, widgets.count)
    }

    @Test
    fun failedReadbackAfterLocalCommitDoesNotResubmitOrFabricateAnEvent() = runTest {
        val db = InMemoryLocalCalendarEventStore()
        var available = false
        val local = object : LocalCalendarEventStore by db {
            override fun readEvents(windowStartMs: Long, windowEndMs: Long) =
                if (available) db.readEvents(windowStartMs, windowEndMs) else null
        }
        val store = CalendarStore(localEventStore = local, zoneProvider = { utc }, todayProvider = { fixedToday })
        val create = store.openNewEventDraft(prefillTitle = "Saved")
        assertNotNull(store.saveDraft(create))
        assertNull(store.uiState.value.draft)
        assertNull(store.saveDraft(create))
        assertTrue(store.uiState.value.events.isEmpty())
        assertNotNull(store.uiState.value.statusBanner)
        assertNotNull(store.uiState.value.syncStatus.readNotice)
        available = true
        store.refreshLocalCalendar()
        assertEquals("Saved", store.uiState.value.events.single().title)
        assertNull(store.uiState.value.syncStatus.readNotice)
        assertNull(store.uiState.value.statusBanner)
    }

    @Test
    fun agentAndGoogleEditAndDeleteSendExpectedProviderVersionNotesAndCancellationMode() = runTest {
        val requests = mutableListOf<BrokerRequestFrame>()
        var failNextDelete = false
        val original = CalendarReceipts.original()
        val invite = CalendarReceipts.invited()
        val updatedRow = CalendarReceipts.updated()
        val agentProbe = object : BinderBrokerProbe {
            override val isConnected: Boolean = true
            override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean {
                onConnected("""{"model":"Gemma 4 E2B"}""")
                return true
            }

            override fun unbind() = Unit

            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                requests += frame
                return when {
                    frame.method == "GET" && frame.path.startsWith(CalendarRemoteRoutes.AGENT_CALENDAR_FEED) -> BrokerResponseFrame(
                        callId = frame.callId,
                        status = 200,
                        bodyJson = """{"state":"complete","events":[$original,$invite]}""",
                    )
                    frame.method == "GET" && frame.path.startsWith(CalendarRemoteRoutes.AGENT_CALENDAR_LIST) -> BrokerResponseFrame(
                        callId = frame.callId,
                        status = 200,
                        bodyJson = """{"calendars":[${CalendarReceipts.calendar()}]}""",
                    )
                    frame.method == "PATCH" && frame.path == "${CalendarRemoteRoutes.AGENT_CALENDAR_EVENTS}/g-ev-1" -> {
                        val body = frame.bodyJson.orEmpty()
                        assertTrue(body.contains("\"expectedProviderVersion\":\"etag-g-1\""))
                        assertTrue(body.contains("\"notes\":\"Updated agenda notes\""))
                        assertFalse(body.contains("\"description\":"))
                        assertTrue(body.contains("\"idempotencyKey\":\""))
                        assertTrue(body.contains("\"grantId\":\"grant-42\""))
                        assertTrue(body.contains("\"calendarId\":\"primary\""))
                        BrokerResponseFrame(
                            callId = frame.callId,
                            status = 200,
                            bodyJson = CalendarReceipts.checked("modify_event", original, updatedRow).toString(),
                        )
                    }
                    frame.method == "DELETE" && frame.path.startsWith("${CalendarRemoteRoutes.AGENT_CALENDAR_EVENTS}/") -> {
                        if (failNextDelete) {
                            BrokerResponseFrame(frame.callId, 409, """{"code":"CALENDAR_TARGET_CHANGED"}""")
                        } else {
                            val reply = if (frame.path.contains("g-inv-2")) {
                                CalendarReceipts.checked("respond_invitation", invite, CalendarReceipts.invited("declined"))
                            } else {
                                CalendarReceipts.checked("cancel_event", updatedRow, null)
                            }
                            BrokerResponseFrame(frame.callId, 200, reply.toString())
                        }
                    }
                    else -> BrokerResponseFrame(frame.callId, 404, "{}")
                }
            }
        }

        val syncClient = BinderCalendarRemoteSyncClient(agentProbe, NoOpCloudBrokerProbe)
        syncClient.connect()
        val store = CalendarStore(
            systemProvider = FakeCalendarSystemProvider(),
            remoteSyncClient = syncClient,
            zoneProvider = { utc },
            todayProvider = { fixedToday },
        )
        store.refreshLocalCalendar()
        store.syncRemoteSources()

        val googleEvent = store.uiState.value.events.single { it.eventId == "g-ev-1" }
        assertEquals(CalendarSource.GOOGLE_CLOUD, googleEvent.source)
        assertTrue(googleEvent.editable)
        assertTrue(googleEvent.backedByAgent)
        assertEquals("etag-g-1", googleEvent.providerVersion)
        assertEquals("grant-42", googleEvent.grantId)
        assertEquals(CalendarEvent.DEFAULT_CANCELLATION_MODE, googleEvent.cancellationMode)

        val invitedEvent = store.uiState.value.events.single { it.eventId == "g-inv-2" }
        assertEquals("2026-12-08T11:00:00Z", invitedEvent.providerVersion)
        assertEquals(CalendarEvent.DECLINE_CANCELLATION_MODE, invitedEvent.cancellationMode)

        val editVisit = requireNotNull(store.openEditEventDraft(googleEvent.id))
        assertTrue(store.updateDraftField(editVisit, CalendarDraftField.TITLE, "Product Sync v2"))
        assertTrue(store.updateDraftField(editVisit, CalendarDraftField.NOTES, "Updated agenda notes"))
        val updated = requireNotNull(store.saveDraft(editVisit))
        assertEquals("etag-g-2", updated.providerVersion)
        assertEquals("Product Sync v2", updated.title)
        assertEquals("https://meet.google.com/team", updated.conferenceUrl)

        failNextDelete = true
        assertTrue(store.requestDeleteEvent(updated.id))
        assertFalse(store.confirmDeleteEvent(updated.id))
        assertTrue(store.uiState.value.events.any { it.id == updated.id })

        failNextDelete = false
        assertTrue(store.requestDeleteEvent(updated.id))
        assertTrue(store.confirmDeleteEvent(updated.id))
        assertFalse(store.uiState.value.events.any { it.id == updated.id })
        val deleteOwnReq = requests.last { it.method == "DELETE" }
        assertTrue(deleteOwnReq.path.contains("expectedProviderVersion=etag-g-2"))
        assertTrue(deleteOwnReq.path.contains("cancellationMode=organizer_cancel"))
        assertTrue(deleteOwnReq.path.contains("idempotencyKey="))
        assertTrue(deleteOwnReq.path.contains("calendarId=primary"))
        assertTrue(deleteOwnReq.path.contains("grantId=grant-42"))

        assertTrue(store.requestDeleteEvent(invitedEvent.id))
        assertTrue(store.confirmDeleteEvent(invitedEvent.id))
        val deleteInviteReq = requests.last { it.method == "DELETE" }
        assertTrue(deleteInviteReq.path.contains("expectedProviderVersion=2026-12-08T11%3A00%3A00Z"))
        assertTrue(deleteInviteReq.path.contains("cancellationMode=decline_invitation"))
    }

    @Test
    fun calendarEventCountAndDockClearanceUseNaturalCopyAndFullDockHeight() {
        assertEquals("No events", formatCalendarEventCount(0))
        assertEquals("1 event", formatCalendarEventCount(1))
        assertEquals("3 events", formatCalendarEventCount(3))
        assertTrue(CALENDAR_ASK_ALPHA_DOCK_CLEARANCE.value >= 104f)
    }

    @Test
    fun weekStripAndTimelineLaneLayoutPlaceOverlappingEventsSideBySide() {
        val week = CalendarDateMath.buildWeekDays(LocalDate.of(2026, 12, 2))
        assertEquals(7, week.size)
        assertEquals(LocalDate.of(2026, 11, 30), week.first())
        assertEquals(LocalDate.of(2026, 12, 6), week.last())
        val mondayMonth = CalendarDateMath.buildMonthGridMondayFirst(YearMonth.of(2026, 12))
        assertEquals(42, mondayMonth.size)
        assertEquals(LocalDate.of(2026, 11, 30), mondayMonth.first())
        assertEquals("December", CalendarDateMath.monthHeaderLabel(YearMonth.of(2026, 12), LocalDate.of(2026, 12, 10)))
        assertEquals("January 2027", CalendarDateMath.monthHeaderLabel(YearMonth.of(2027, 1), LocalDate.of(2026, 12, 10)))
        assertEquals("12 AM", CalendarDateMath.formatTimelineHour(0))
        assertEquals("9 AM", CalendarDateMath.formatTimelineHour(9))
        assertEquals("12 PM", CalendarDateMath.formatTimelineHour(12))
        assertEquals("3 PM", CalendarDateMath.formatTimelineHour(15))

        val day = LocalDate.of(2026, 12, 10)
        val t9 = day.atTime(9, 0).atZone(utc).toInstant().toEpochMilli()
        val t930 = day.atTime(9, 30).atZone(utc).toInstant().toEpochMilli()
        val t10 = day.atTime(10, 0).atZone(utc).toInstant().toEpochMilli()
        val t1030 = day.atTime(10, 30).atZone(utc).toInstant().toEpochMilli()
        val t14 = day.atTime(14, 0).atZone(utc).toInstant().toEpochMilli()
        val t15 = day.atTime(15, 0).atZone(utc).toInstant().toEpochMilli()

        val blocks = CalendarTimelineLayout.assignLanes(
            events = listOf(
                CalendarEvent("e1", "1", "1", "Personal", CalendarSource.DEVICE, "Standup", "", "", t9, t10, false, null, true),
                CalendarEvent("e2", "2", "1", "Personal", CalendarSource.DEVICE, "Design Review", "", "", t930, t1030, false, null, true),
                CalendarEvent("e3", "3", "1", "Personal", CalendarSource.DEVICE, "Deep Work", "", "", t14, t15, false, null, true),
            ),
            date = day,
            zone = utc,
        )
        assertEquals(3, blocks.size)
        val first = blocks.single { it.event.id == "e1" }
        val second = blocks.single { it.event.id == "e2" }
        val third = blocks.single { it.event.id == "e3" }
        assertEquals(2, first.laneCount)
        assertEquals(2, second.laneCount)
        assertEquals(0, first.lane)
        assertEquals(1, second.lane)
        assertEquals(1, third.laneCount)
        assertEquals(0, third.lane)
    }

    @Test
    fun localFallbackStorePersistsEventsAcrossRelaunchWhenSystemProviderHasNoWritableCalendar() = runTest {
        val emptySystemProvider = FakeCalendarSystemProvider(
            perms = CalendarPermissionsSnapshot(readCalendar = true, writeCalendar = true),
            calendars = mutableListOf(),
            events = mutableListOf(),
        )
        val noCalendarProvider = object : CalendarSystemProvider by emptySystemProvider {
            override fun insertEvent(event: CalendarEvent, zone: ZoneId): String? = null
            override suspend fun updateEvent(original: CalendarEvent, event: CalendarEvent, zone: ZoneId): Boolean = false
            override suspend fun deleteReviewed(review: CalendarDeletionReview, scope: CalendarDeleteScope) = CalendarDeleteOutcome.CONFLICT
        }
        val explicit = CalendarStore(
            systemProvider = object : CalendarSystemProvider by noCalendarProvider {
                override fun readCalendars() = listOf(CalendarAccount("8", "Work", "owner", CalendarSource.DEVICE, true))
            },
            zoneProvider = { utc },
            todayProvider = { fixedToday },
        )
        explicit.refreshLocalCalendar()
        val blocked = explicit.openNewEventDraft(prefillTitle = "Keep draft")
        assertNull(explicit.saveDraft(blocked))
        explicit.refreshLocalCalendar()
        assertTrue(explicit.uiState.value.events.isEmpty())
        assertEquals("Keep draft", explicit.uiState.value.draft?.title)

        val persistentStore = InMemoryLocalCalendarEventStore()

        val firstLaunch = CalendarStore(
            systemProvider = noCalendarProvider,
            localEventStore = persistentStore,
            zoneProvider = { utc },
            todayProvider = { fixedToday },
        )
        firstLaunch.refreshLocalCalendar()
        val visit = firstLaunch.openNewEventDraft(date = fixedToday, startHour = 11, startMinute = 0)
        assertFalse(requireNotNull(firstLaunch.uiState.value.draft).requiresProviderWrite)
        assertTrue(firstLaunch.updateDraftField(visit, CalendarDraftField.TITLE, "Alpha E2E Sync"))
        assertTrue(firstLaunch.updateDraftField(visit, CalendarDraftField.LOCATION, "Lab"))
        val saved = requireNotNull(firstLaunch.saveDraft(visit))

        val relaunched = CalendarStore(
            systemProvider = noCalendarProvider,
            localEventStore = persistentStore,
            zoneProvider = { utc },
            todayProvider = { fixedToday },
        )
        relaunched.refreshLocalCalendar()
        assertEquals(listOf("Alpha E2E Sync"), relaunched.uiState.value.events.map { it.title })
        assertEquals("Lab", relaunched.uiState.value.events.single().location)

        val editVisit = requireNotNull(relaunched.openEditEventDraft(saved.id))
        assertTrue(relaunched.updateDraftField(editVisit, CalendarDraftField.TITLE, "Alpha E2E Sync v2"))
        requireNotNull(relaunched.saveDraft(editVisit))

        val thirdLaunch = CalendarStore(
            systemProvider = noCalendarProvider,
            localEventStore = persistentStore,
            zoneProvider = { utc },
            todayProvider = { fixedToday },
        )
        thirdLaunch.refreshLocalCalendar()
        assertEquals(listOf("Alpha E2E Sync v2"), thirdLaunch.uiState.value.events.map { it.title })

        assertTrue(thirdLaunch.requestDeleteEvent(saved.id))
        assertTrue(thirdLaunch.confirmDeleteEvent(saved.id))
        val fourthLaunch = CalendarStore(
            systemProvider = noCalendarProvider,
            localEventStore = persistentStore,
            zoneProvider = { utc },
            todayProvider = { fixedToday },
        )
        fourthLaunch.refreshLocalCalendar()
        assertTrue(fourthLaunch.uiState.value.events.isEmpty())
    }

    @Test
    fun googleCloudFeedPassesGrantIdAndParsesExternalIdEventCards() = runTest {
        val capturedFeedQueries = mutableListOf<String>()
        var accountsJson = """[{"connected":true,"connectionId":"conn-99","identity":{"email":"nubs@elizaresearch.ai"},"grantedCapabilities":["google.calendar.read","google.calendar.write"]}]"""
        val cloudProbe = object : CloudBrokerProbe {
            override val isConnected: Boolean = true
            override fun connect() = Unit
            override fun disconnect() = Unit
            override suspend fun request(frame: CloudRequestFrame, timeoutMs: Long): CloudResponseFrame {
                return when (frame.path) {
                    CalendarRemoteRoutes.CLOUD_GOOGLE_ACCOUNTS -> CloudResponseFrame(
                        frame.callId,
                        200,
                        accountsJson,
                    )
                    CalendarRemoteRoutes.CLOUD_GOOGLE_STATUS -> CloudResponseFrame(
                        frame.callId, 200, """{"connected": true, "email":"stale@example.org"}""",
                    )
                    CalendarRemoteRoutes.CLOUD_GOOGLE_CALENDAR_FEED -> {
                        capturedFeedQueries += frame.queryJson
                        CloudResponseFrame(
                            frame.callId,
                            200,
                            """{"calendarId":"primary","events":[{"externalId":"ext-42","calendarId":"primary","title":"Investor Review","location":"SF","description":"Deck","startAt":"2026-12-08T18:00:00Z","endAt":"2026-12-08T19:00:00Z","isAllDay":false,"etag":"v7"}]}""",
                        )
                    }
                    else -> CloudResponseFrame(frame.callId, 404, "{}")
                }
            }
        }

        val syncClient = BinderCalendarRemoteSyncClient(
            agentProbe = object : BinderBrokerProbe {
                override val isConnected: Boolean = false
                override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean = false
                override fun unbind() = Unit
                override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame? = null
            },
            cloudProbe = cloudProbe,
        )
        val store = CalendarStore(
            systemProvider = FakeCalendarSystemProvider(),
            remoteSyncClient = syncClient,
            zoneProvider = { utc },
            todayProvider = { fixedToday },
        )
        store.syncRemoteSources()

        assertTrue(store.uiState.value.syncStatus.cloudConnected)
        assertEquals("nubs@elizaresearch.ai", store.uiState.value.syncStatus.cloudAccountEmail)
        assertEquals(1, capturedFeedQueries.size)
        assertTrue(capturedFeedQueries.single().contains(""""grantId":"conn-99""""))
        assertTrue(capturedFeedQueries.single().contains(""""calendarId":"primary""""))
        val ev = store.uiState.value.events.single()
        assertEquals("cloud-ext-42", ev.id)
        assertEquals("Investor Review", ev.title)
        assertEquals("nubs@elizaresearch.ai", ev.calendarName)
        assertEquals("conn-99", ev.grantId)
        assertEquals("v7", ev.providerVersion)

        listOf(
            """[{"connected":true, "connectionId":"conn-99", "grantedCapabilities":[]}]""",
            """[{"connected": false, "connectionId":"conn-99", "identity":{"email":"stale@example.org"}}]""",
            """[{"connected":true,"grantId":"conn-99","grantedCapabilities":"invalid"}]""",
            """[{"connected":true,"email":"a@example.org"},{"connected":true,"email":"b@example.org"}]""",
        ).forEach {
            accountsJson = it
            val snapshot = syncClient.fetchRemoteSnapshot(0L, 1L, utc)
            assertFalse(snapshot.cloudConnected)
            assertNull(snapshot.cloudAccountEmail)
            assertTrue(snapshot.events.isEmpty())
            assertEquals(1, capturedFeedQueries.size)
        }
    }

    @Test
    fun agentOpenEventMatchesRawEventIdAndSyncFailureClearsIsSyncing() = runTest {
        val targetDate = LocalDate.of(2026, 12, 18)
        val startMs = targetDate.atTime(14, 0).atZone(utc).toInstant().toEpochMilli()
        val provider = FakeCalendarSystemProvider(
            events = mutableListOf(
                CalendarEvent(
                    id = "dev-42",
                    eventId = "42",
                    calendarId = "1",
                    calendarName = "Primary",
                    source = CalendarSource.DEVICE,
                    title = "Release Review",
                    startEpochMs = startMs,
                    endEpochMs = startMs + 3_600_000L,
                ),
            ),
        )
        val failingRemote = object : CalendarRemoteSyncClient {
            override fun connect() = Unit
            override fun disconnect() = Unit
            override suspend fun fetchRemoteSnapshot(
                windowStartMs: Long,
                windowEndMs: Long,
                zone: ZoneId,
            ): CalendarRemoteSnapshot {
                error("transient broker error")
            }
        }
        val store = CalendarStore(
            systemProvider = provider,
            remoteSyncClient = failingRemote,
            zoneProvider = { utc },
            todayProvider = { fixedToday },
        )
        store.refreshLocalCalendar()
        store.syncRemoteSources()
        assertFalse(store.uiState.value.syncStatus.isSyncing)

        var replied = false
        val openRawEvent = VerifiedAgentOpen(
            uri = "alpha://calendar/event?id=42",
            claimId = "cal-raw-42",
            ticket = 1,
            nonce = "nc-raw-42",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, _ -> replied = switched },
        )
        assertTrue(CalendarAgentOpenHandler.apply(store, openRawEvent, utc))
        assertTrue(replied)
        assertEquals("dev-42", store.uiState.value.selectedEventId)
        assertEquals(targetDate, store.uiState.value.selectedDate)
    }

    // spec/app/calendar/index.md, "When the date changes, a calendar on today moves to the new today, and any other day stays the same date"
    @Test
    fun midnightAndResumeFollowTodayWithoutRewritingDraftsOrAPickedDay() {
        val yearEnd = LocalDate.of(2026, 12, 31)
        var today = yearEnd
        val store = CalendarStore(zoneProvider = { utc }, todayProvider = { today })
        val initial = store.uiState.value
        assertFalse(store.refreshDate())
        assertTrue(initial === store.uiState.value)

        val visit = store.openNewEventDraft(prefillTitle = "Tonight")
        today = yearEnd.plusDays(1)
        assertTrue(store.refreshDate())
        val afterMidnight = store.uiState.value
        assertEquals(today, afterMidnight.today)
        assertEquals(today, afterMidnight.selectedDate)
        assertEquals(YearMonth.of(2027, 1), afterMidnight.visibleMonth)
        assertEquals(yearEnd, afterMidnight.draft?.startDate)
        assertTrue(store.closeDraft(visit))

        today = yearEnd
        assertTrue(store.refreshDate(forceRead = true))
        assertEquals(yearEnd, store.uiState.value.selectedDate)
        assertEquals(YearMonth.of(2026, 12), store.uiState.value.visibleMonth)
        store.selectDate(fixedToday)
        today = yearEnd.plusDays(1)
        assertFalse(store.refreshDate(forceRead = true))
        assertEquals(today, store.uiState.value.today)
        assertEquals(fixedToday, store.uiState.value.selectedDate)
        assertEquals(YearMonth.from(fixedToday), store.uiState.value.visibleMonth)
        store.selectViewMode(CalendarViewMode.AGENDA)
        today = today.plusDays(1)
        assertTrue(store.refreshDate())
        assertEquals(today, store.uiState.value.selectedDate)
    }

    @Test
    fun dayChangeRetiresAnOldReadEvenWithinTheSameMonth() = runTest {
        val reply = CompletableDeferred<CalendarRemoteSnapshot>()
        val remote = object : CalendarRemoteSyncClient by NoOpCalendarRemoteSyncClient {
            override suspend fun fetchRemoteSnapshot(windowStartMs: Long, windowEndMs: Long, zone: ZoneId) = reply.await()
        }
        var today = fixedToday
        val store = CalendarStore(remoteSyncClient = remote, zoneProvider = { utc }, todayProvider = { today })
        val old = async(start = CoroutineStart.UNDISPATCHED) { store.syncRemoteSources() }
        today = today.plusDays(1)
        store.refreshDate()
        reply.complete(CalendarRemoteSnapshot(cloudAccountEmail = "previous@example.org"))
        assertNull(old.await())
        assertFalse(store.uiState.value.syncStatus.isSyncing)
        assertNull(store.uiState.value.syncStatus.cloudAccountEmail)
        assertEquals(today, store.uiState.value.selectedDate)
    }

    @Test
    fun lateSnapshotAfterMonthChangeOrSignOutDoesNotReplaceCurrentState() = runTest {
        val first = CompletableDeferred<CalendarRemoteSnapshot>()
        val second = CompletableDeferred<CalendarRemoteSnapshot>()
        var calls = 0
        val remote = object : CalendarRemoteSyncClient by NoOpCalendarRemoteSyncClient {
            override suspend fun fetchRemoteSnapshot(windowStartMs: Long, windowEndMs: Long, zone: ZoneId) =
                if (++calls == 1) first.await() else second.await()
        }
        val store = CalendarStore(remoteSyncClient = remote, zoneProvider = { utc }, todayProvider = { fixedToday })
        val old = async(start = CoroutineStart.UNDISPATCHED) { store.syncRemoteSources() }
        store.selectDate(fixedToday.plusMonths(1))
        val latest = async(start = CoroutineStart.UNDISPATCHED) { store.syncRemoteSources() }
        first.complete(CalendarRemoteSnapshot(cloudAccountEmail = "previous@example.org"))
        old.await()
        assertTrue(store.uiState.value.syncStatus.isSyncing)
        assertNull(store.uiState.value.syncStatus.cloudAccountEmail)
        store.setRemoteClient(NoOpCalendarRemoteSyncClient)
        second.complete(CalendarRemoteSnapshot(cloudAccountEmail = "another@example.org"))
        latest.await()
        assertFalse(store.uiState.value.syncStatus.isSyncing)
        assertNull(store.uiState.value.syncStatus.cloudAccountEmail)
    }

    @Test
    fun sameCalendarIdAcrossAccountsKeepsTheChosenGrantAndStopsAfterRevocation() = runTest {
        val first = CalendarAccount("primary", "Primary", "First", CalendarSource.GOOGLE_CLOUD, true, grantId = "a")
        val second = first.copy(grantId = "b", accountName = "Second")
        var calendars = listOf(first, second)
        val saves = mutableListOf<CalendarEvent>()
        val remote = object : CalendarRemoteSyncClient by NoOpCalendarRemoteSyncClient {
            override suspend fun fetchRemoteSnapshot(windowStartMs: Long, windowEndMs: Long, zone: ZoneId) =
                CalendarRemoteSnapshot(calendars = calendars)
            override suspend fun createAgentEvent(event: CalendarEvent, zone: ZoneId): CalendarEvent {
                saves += event
                return event.copy(id = "remote-id")
            }
        }
        val store = CalendarStore(remoteSyncClient = remote, zoneProvider = { utc }, todayProvider = { fixedToday })
        store.syncRemoteSources()
        val creating = store.openNewEventDraft(prefillTitle = "Chosen")
        val caller = Any()
        val choices = setOf(CalendarDraftControl.Destination(1, first), CalendarDraftControl.Destination(2, second),
            CalendarDraftControl.Destination(3, second), CalendarDraftControl.Destination(2, first))
        fun frame() = CalendarScreenFrame(store.uiState.value, fixedToday, choices)
        val actions = ScreenActions<Any, CalendarScreenFrame> {
            store.calendarScreenSurface(it) { matches -> true.takeIf { matches(frame()) } }
        }
        val visible = frame()
        val destinations = requireNotNull(actions.offer(caller, visible)).targets
        assertEquals(setOf("Select calendar in position 2", CANCEL_EVENT_DRAFT_LABEL), destinations.map { it.label }.toSet())
        val choose = destinations.single { it.label == "Select calendar in position 2" }
        assertEquals(true, actions.perform(caller, visible, choose.id, ScreenInput.Press))
        assertTrue(requireNotNull(store.uiState.value.draft).matchesCalendar(second))
        assertTrue(saves.isEmpty())
        assertTrue(store.selectDraftCalendar(creating, first))
        assertTrue(store.selectDraftCalendar(creating, second))
        assertFalse(requireNotNull(store.uiState.value.draft).requiresProviderWrite)
        assertTrue(requireNotNull(store.uiState.value.draft).matchesCalendar(second))
        assertFalse(requireNotNull(store.uiState.value.draft).matchesCalendar(first))
        assertEquals("b", store.saveDraft(creating)?.grantId)
        assertEquals("b", saves.single().grantId)
        val edit = requireNotNull(store.openEditEventDraft("remote-id"))
        assertFalse(store.selectDraftCalendar(edit, first))
        assertTrue(requireNotNull(actions.offer(caller, frame())).targets.none { it.label.startsWith("Select calendar") })
        val lost = store.openNewEventDraft(prefillTitle = "Keep draft")
        val before = frame()
        val revoked = requireNotNull(actions.offer(caller, before)).targets.single { it.label == choose.label }
        assertTrue(store.selectDraftCalendar(lost, second))
        calendars = listOf(first)
        store.syncRemoteSources()
        assertEquals(false, actions.perform(caller, before, revoked.id, ScreenInput.Press))
        assertTrue(requireNotNull(actions.offer(caller, frame())).targets.none { it.label == choose.label })
        assertNull(store.saveDraft(lost))
        assertEquals(1, saves.size)
        assertNotNull(store.uiState.value.draft?.errorMessage)
        assertEquals("Keep draft", store.uiState.value.draft?.title)
    }

    @Test
    fun deletionAndEditingRequireAnUnchangedWritableEventAndAnExplicitDecision() = runTest {
        val start = fixedToday.atStartOfDay(utc).toInstant().toEpochMilli()
        val event = CalendarEvent(
            id = "dev-11", eventId = "11", calendarId = "1", calendarName = "Personal",
            source = CalendarSource.DEVICE, title = "Original", startEpochMs = start, endEpochMs = start + 3_600_000L,
        )
        val events = mutableListOf(event)
        val provider = FakeCalendarSystemProvider(events = events)
        val store = CalendarStore(provider, zoneProvider = { utc }, todayProvider = { fixedToday })
        store.refreshLocalCalendar()
        assertFalse(store.confirmDeleteEvent(event.id))
        assertTrue(store.requestDeleteEvent(event.id))
        val stale = store.uiState.value.pendingDeletion
        events[0] = event.copy(title = "Changed")
        store.refreshLocalCalendar()
        assertNull(store.uiState.value.pendingDeleteEvent)
        assertFalse(store.confirmDeleteEvent(event.id))
        assertTrue(store.requestDeleteEvent(event.id))
        assertFalse(store.confirmDeleteEvent(event.id, stale))
        assertTrue(provider.deletedIds.isEmpty())
        val edit = requireNotNull(store.openEditEventDraft(event.id))
        events[0] = event.copy(editable = false)
        store.refreshLocalCalendar()
        assertNull(store.saveDraft(edit))
        assertNotNull(store.uiState.value.draft?.errorMessage)
        assertFalse(store.requestDeleteEvent(event.id))
        assertFalse(store.confirmDeleteEvent(event.id))
        assertTrue(provider.deletedIds.isEmpty())
    }

    @Test
    fun savesSelectTheExactReadbackWhenTheProviderInstanceIdChanges() = runTest {
        val raw = FakeCalendarSystemProvider()
        val provider = object : CalendarSystemProvider by raw {
            override fun readEvents(windowStartMs: Long, windowEndMs: Long, calendars: List<CalendarAccount>) =
                raw.readEvents(windowStartMs, windowEndMs, calendars)?.map { it.copy(id = "dev-${it.eventId}-${it.startEpochMs}") }
        }
        val store = CalendarStore(provider, zoneProvider = { utc }, todayProvider = { fixedToday })
        store.refreshLocalCalendar()
        val created = requireNotNull(store.saveDraft(store.openNewEventDraft(prefillTitle = "Moved")))
        assertEquals("dev-${created.eventId}-${created.startEpochMs}", created.id)
        assertEquals(created, store.uiState.value.selectedEvent)
        val edit = requireNotNull(store.openEditEventDraft(created.id))
        assertTrue(store.adjustDraftStartTime(edit, 30))
        val moved = requireNotNull(store.saveDraft(edit))
        assertFalse(moved.id == created.id)
        assertEquals(moved, store.uiState.value.selectedEvent)
        assertEquals(moved, store.uiState.value.events.single())
    }

    @Test
    fun recurringDeletionRequiresAnExplicitSupportedScopeAndAReviewedRevision() = runTest {
        val start = fixedToday.atStartOfDay(utc).toInstant().toEpochMilli()
        val event = CalendarEvent(
            id = "dev-15-1", eventId = "15", calendarId = "1", calendarName = "Work",
            source = CalendarSource.DEVICE, title = "Sync", startEpochMs = start, endEpochMs = start + 3_600_000L,
            recurrenceRule = "FREQ=WEEKLY",
        )
        val evidence = JSONObject()
            .put("sourceCurrent", true).put("bounded", true).put("otherExceptions", false)
            .put("instances", 1).put("begin", start).put("finish", event.endEpochMs)
            .put("selectedRow", "ParentRow").put("liveException", "NoLiveException").put("sync", "LocalUnsynced")
        fun inspect() = CalendarProviderMappers.deletionReview(event, "r1", "s1", "rule", evidence)
        val local = requireNotNull(inspect())
        assertFalse(local.allows(CalendarDeleteScope.EVENT))
        assertTrue(local.allows(CalendarDeleteScope.OCCURRENCE))
        assertTrue(local.allows(CalendarDeleteScope.SERIES))
        assertEquals("ExcludeOccurrence", local.occurrenceChange)
        val calls = mutableListOf<CalendarDeleteScope>()
        val events = mutableListOf(event)
        val provider = object : CalendarSystemProvider by FakeCalendarSystemProvider(events = events) {
            override suspend fun inspectDeletion(event: CalendarEvent) = inspect()
            override suspend fun deleteReviewed(review: CalendarDeletionReview, scope: CalendarDeleteScope): CalendarDeleteOutcome {
                calls += scope
                if (review != inspect()) return CalendarDeleteOutcome.CONFLICT
                events.clear()
                return CalendarDeleteOutcome.REMOVED
            }
        }
        val store = CalendarStore(provider, zoneProvider = { utc }, todayProvider = { fixedToday })
        store.refreshLocalCalendar()
        assertTrue(store.openEvent(event.id))
        val actions = ScreenActions<Any, CalendarScreenFrame> { store.calendarScreenSurface(it) { null } }
        val offer = actions.offer(Any(), CalendarScreenFrame(store.uiState.value, fixedToday, emptySet()))
        assertTrue(requireNotNull(offer).targets.none { it.label == EDIT_EVENT_LABEL })
        assertNull(store.openEditEventDraft(event.id))
        assertTrue(store.requestDeleteEvent(event.id))
        assertFalse(store.confirmDeleteEvent(event.id))
        assertTrue(calls.isEmpty())
        val initial = store.uiState.value.pendingDeletion
        store.cancelDeleteEvent()
        assertTrue(store.requestDeleteEvent(event.id))
        assertFalse(store.confirmDeleteEvent(event.id, initial, CalendarDeleteScope.SERIES))
        assertTrue(calls.isEmpty())
        evidence.put("otherExceptions", true)
        assertFalse(store.confirmDeleteEvent(event.id, scope = CalendarDeleteScope.OCCURRENCE))
        assertTrue(store.uiState.value.events.contains(event))
        val seriesOnly = requireNotNull(inspect())
        assertFalse(seriesOnly.allows(CalendarDeleteScope.OCCURRENCE))
        assertTrue(seriesOnly.allows(CalendarDeleteScope.SERIES))
        evidence.put("sync", "SyncedSeries")
        assertEquals("InsertCancelledOccurrence", inspect()?.occurrenceChange)
        evidence.put("selectedRow", "ExceptionRow").put("liveException", "SelectedException")
            .put("exceptionOriginal", start - 60_000L)
        assertEquals("CancelOccurrence", inspect()?.occurrenceChange)
        assertFalse(requireNotNull(inspect()).allows(CalendarDeleteScope.SERIES))
        assertTrue(store.requestDeleteEvent(event.id))
        assertTrue(store.confirmDeleteEvent(event.id, scope = CalendarDeleteScope.OCCURRENCE))
        assertEquals(listOf(CalendarDeleteScope.OCCURRENCE, CalendarDeleteScope.OCCURRENCE), calls)
        assertTrue(store.uiState.value.events.isEmpty())
        evidence.put("bounded", false)
        assertNull(inspect())
        evidence.put("bounded", true).put("instances", 2)
        assertNull(inspect())
    }

    @Test
    fun deletionReadbackRequiresUnambiguousProviderEvidence() {
        val readback = JSONObject().put("instanceRemains", false).put("parentAfter", "ParentLive")
        assertFalse(CalendarProviderMappers.removalConfirmed("DeleteRow", readback))
        assertFalse(CalendarProviderMappers.removalConfirmed("ExcludeOccurrence", readback))
        assertFalse(CalendarProviderMappers.removalConfirmed("CancelOccurrence", readback))
        readback.put("cancelledAtStart", 1).put("exclusionExact", true)
        assertTrue(CalendarProviderMappers.removalConfirmed("ExcludeOccurrence", readback))
        assertTrue(CalendarProviderMappers.removalConfirmed("InsertCancelledOccurrence", readback))
        readback.put("cancelledAtStart", 2)
        assertFalse(CalendarProviderMappers.removalConfirmed("CancelOccurrence", readback))
        readback.put("parentAfter", "ParentGone")
        assertTrue(CalendarProviderMappers.removalConfirmed("DeleteRow", readback))
        readback.put("instanceRemains", true)
        assertFalse(CalendarProviderMappers.removalConfirmed("DeleteRow", readback))
    }

    @Test
    fun duplicatedSaveCannotCreateTwiceOrCloseAReplacementDraft() = runTest {
        val gate = CompletableDeferred<Unit>()
        var saves = 0
        val remote = object : CalendarRemoteSyncClient by NoOpCalendarRemoteSyncClient {
            override suspend fun fetchRemoteSnapshot(windowStartMs: Long, windowEndMs: Long, zone: ZoneId) =
                CalendarRemoteSnapshot(
                    calendars = listOf(CalendarAccount("remote", "Agent", "owner", CalendarSource.AGENT, true)),
                )
            override suspend fun createAgentEvent(event: CalendarEvent, zone: ZoneId): CalendarEvent {
                saves++
                gate.await()
                return event.copy(id = "remote-id")
            }
        }
        val store = CalendarStore(remoteSyncClient = remote, zoneProvider = { utc }, todayProvider = { fixedToday })
        store.syncRemoteSources()
        val first = store.openNewEventDraft(prefillTitle = "First event")
        val saving = async(start = CoroutineStart.UNDISPATCHED) { store.saveDraft(first) }
        assertNull(store.saveDraft(first))
        assertFalse(store.updateDraftField(first, CalendarDraftField.TITLE, "Change while saving"))
        val second = store.openNewEventDraft(prefillTitle = "Second event")
        gate.complete(Unit)
        assertEquals("First event", saving.await()?.title)
        assertEquals(1, saves)
        assertEquals(second, store.uiState.value.draft?.visit)
        assertEquals("Second event", store.uiState.value.draft?.title)
    }

    @Test
    fun failedProviderWritesPreserveDraftAndOriginalWithoutShadowCopy() = runTest {
        val provider = object : CalendarSystemProvider by FakeCalendarSystemProvider() {
            override suspend fun updateEvent(original: CalendarEvent, event: CalendarEvent, zone: ZoneId) = false
            override suspend fun deleteReviewed(review: CalendarDeletionReview, scope: CalendarDeleteScope) = CalendarDeleteOutcome.CONFLICT
        }
        val cache = InMemoryLocalCalendarEventStore()
        val store = CalendarStore(provider, localEventStore = cache, zoneProvider = { utc }, todayProvider = { fixedToday })
        store.refreshLocalCalendar()
        val created = requireNotNull(store.saveDraft(store.openNewEventDraft(prefillTitle = "Original")))
        val edit = requireNotNull(store.openEditEventDraft(created.id))
        assertTrue(store.updateDraftField(edit, CalendarDraftField.TITLE, "Revised"))
        assertNull(store.saveDraft(edit))
        assertEquals("Revised", store.uiState.value.draft?.title)
        assertNotNull(store.uiState.value.draft?.errorMessage)
        assertTrue(cache.readEvents(0L, Long.MAX_VALUE).isEmpty())
        val caller = Any()
        fun frame(visible: Boolean) = CalendarScreenFrame(store.uiState.value, fixedToday, emptySet(),
            if (visible) setOf(DISMISS_CALENDAR_STATUS_LABEL) else emptySet())
        val actions = ScreenActions<Any, CalendarScreenFrame> {
            store.calendarScreenSurface(it) { matches -> true.takeIf { matches(frame(false)) } }
        }
        assertTrue(store.requestDeleteEvent(created.id))
        assertNull(actions.offer(caller, frame(true)))
        assertFalse(store.confirmDeleteEvent(created.id))
        assertTrue(store.closeDraft(edit))
        assertNotNull(store.uiState.value.statusBanner)
        assertTrue(requireNotNull(actions.offer(caller, frame(false))).targets.none { it.label == DISMISS_CALENDAR_STATUS_LABEL })
        val shown = frame(true)
        val dismiss = requireNotNull(actions.offer(caller, shown)).targets.single { it.label == DISMISS_CALENDAR_STATUS_LABEL }
        assertEquals(true, actions.perform(caller, shown, dismiss.id, ScreenInput.Press))
        assertNull(store.uiState.value.statusBanner)
        assertEquals("Original", store.uiState.value.events.single().title)
    }

    @Test
    fun newDraftShowsLocalTargetUntilTheUserPicksALateCalendar() = runTest {
        val calendar = CalendarAccount("primary", "Family", "person@example.org", CalendarSource.GOOGLE_CLOUD,
            writable = true, grantId = "a")
        val remote = object : CalendarRemoteSyncClient by NoOpCalendarRemoteSyncClient {
            override suspend fun fetchRemoteSnapshot(windowStartMs: Long, windowEndMs: Long, zone: ZoneId) =
                CalendarRemoteSnapshot(calendars = listOf(calendar))
        }
        val store = CalendarStore(remoteSyncClient = remote, zoneProvider = { utc }, todayProvider = { fixedToday })
        val visit = store.openNewEventDraft(prefillTitle = "Trip")
        store.syncRemoteSources()
        val choices = store.uiState.value.writableCalendars
        val device = requireNotNull(store.uiState.value.draft)
        assertEquals("On this device", device.destination(choices))
        assertTrue(device.hasOtherDestination(choices))
        val owner = Any()
        val picker = CalendarScreenFrame(store.uiState.value, fixedToday, setOf(CalendarDraftControl.Destination(1, calendar)))
        val actions = ScreenActions<Any, CalendarScreenFrame> {
            store.calendarScreenSurface(it) { matches ->
                true.takeIf { matches(CalendarScreenFrame(store.uiState.value, fixedToday, setOf(CalendarDraftControl.DestinationSummary))) }
            }
        }
        val choose = requireNotNull(actions.offer(owner, picker)).targets.single { it.label == "Select calendar in position 1" }
        assertEquals(true, actions.perform(owner, picker, choose.id, ScreenInput.Press))
        assertTrue(requireNotNull(store.uiState.value.draft).matchesCalendar(calendar))
        assertTrue(store.selectDraftCalendar(visit, calendar))
        val selected = requireNotNull(store.uiState.value.draft)
        assertEquals("Google · Family · person@example.org", selected.destination(choices))
        assertFalse(selected.hasOtherDestination(choices))
        assertNull(selected.destination(listOf(calendar.copy(grantId = "other"))))
        assertFalse(selected.copy(unconfirmedKey = "sent").hasOtherDestination(listOf(calendar.copy(grantId = "other"))))
    }

    // spec/app/calendar/writing.md, "A missing or repeated wall time is refused, and nothing is saved"
    // spec/app/calendar/writing.md, "The duration is at least one minute, and an end at or before the start is refused"
    @Test
    fun ownerDraftRejectsSkippedRepeatedAndReversedTimesBeforeAnyWrite() = runTest {
        val zone = ZoneId.of("America/Los_Angeles")
        val spring = LocalDate.of(2027, 3, 14)
        val autumn = LocalDate.of(2027, 11, 7)
        val rows = mutableListOf<CalendarEvent>()
        val store = CalendarStore(FakeCalendarSystemProvider(events = rows), zoneProvider = { zone }, todayProvider = { spring })
        store.refreshLocalCalendar()
        for ((date, start, end) in listOf(
            Triple(spring, 2, 3), Triple(spring, 1, 2), Triple(autumn, 1, 2), Triple(autumn, 0, 1),
            Triple(spring, 4, 4), Triple(spring, 4, 3),
        )) {
            val visit = store.openNewEventDraft(date, start, 15, date, end, 15, prefillTitle = "Check timing")
            val draft = requireNotNull(store.uiState.value.draft)
            assertNull(CalendarDateMath.computeDraftEpochRange(draft, zone))
            assertNull(store.saveDraft(visit))
            assertTrue(store.uiState.value.draft === draft)
            assertTrue(rows.isEmpty())
            assertTrue(store.closeDraft(visit))
        }
        val visit = store.openNewEventDraft(spring, 1, 15, spring, 2, 15, prefillTitle = "Corrected")
        assertTrue(store.adjustDraftDuration(visit, 60))
        val saved = requireNotNull(store.saveDraft(visit))
        assertEquals(3_600_000L, saved.endEpochMs - saved.startEpochMs)
        assertEquals(1, rows.size)
        val day = store.openNewEventDraft(autumn, 1, 15, prefillTitle = "All day", isAllDay = true)
        assertTrue(requireNotNull(store.saveDraft(day)).isAllDay)
    }

    // spec/app/calendar/writing.md, "An existing event whose timing cannot be shown as a wall-clock span keeps its original time"
    @Test
    fun fallBackEventKeepsItsOriginalInstantsAndOffersNoTimingChanges() = runTest {
        val zone = ZoneId.of("America/Los_Angeles")
        val day = LocalDate.of(2027, 11, 7)
        val event = standup(date = day).copy(
            startEpochMs = day.atTime(8, 45).toInstant(ZoneOffset.UTC).toEpochMilli(),
            endEpochMs = day.atTime(9, 15).toInstant(ZoneOffset.UTC).toEpochMilli(),
        )
        val rows = mutableListOf(event)
        val store = CalendarStore(FakeCalendarSystemProvider(events = rows), zoneProvider = { zone }, todayProvider = { day })
        store.refreshLocalCalendar()
        val visit = requireNotNull(store.openEditEventDraft(event.id))
        val draft = requireNotNull(store.uiState.value.draft)
        assertTrue(draft.timingLocked)
        val controls = CalendarTimeStep.entries.toSet<CalendarDraftControl>() + CalendarDraftControl.AllDay +
            CalendarDraftControl.QuickDate(day.plusDays(1)) + CalendarDraftField.TITLE
        val frame = CalendarScreenFrame(store.uiState.value, day, controls)
        val actions = ScreenActions<Any, CalendarScreenFrame> { store.calendarScreenSurface(it) { false } }
        val offered = requireNotNull(actions.offer(Any(), frame))
        assertEquals(setOf("Title", CANCEL_EVENT_DRAFT_LABEL), offered.targets.map { it.label }.toSet())
        assertFalse(store.shiftDraftStartDate(visit, 1))
        assertFalse(store.setDraftAllDay(visit, true))
        assertFalse(store.adjustDraftStartTime(visit, 15))
        assertFalse(store.adjustDraftDuration(visit, 15))
        assertTrue(store.updateDraftField(visit, CalendarDraftField.TITLE, "New title"))
        val saved = requireNotNull(store.saveDraft(visit))
        assertEquals("New title", saved.title)
        assertEquals(event.startEpochMs, saved.startEpochMs)
        assertEquals(event.endEpochMs, saved.endEpochMs)
        assertEquals(saved, rows.single())
    }

    // spec/app/calendar/writing.md, "An existing event whose timing cannot be shown as a wall-clock span keeps its original time"
    // spec/app/calendar/sharing.md, "A change the owner asked for opens the one event they pointed at in its form, and otherwise says why not"
    @Test
    fun calendarEditChangesAZeroLengthEventsPlaceButNeverItsTime() = runTest {
        val event = standup().let { it.copy(providerEndMs = it.startEpochMs) }
        val store = CalendarStore(FakeCalendarSystemProvider(events = mutableListOf(event)), zoneProvider = { utc }, todayProvider = { fixedToday })
        assertNull(requestEdit(store))
        val shown = requireNotNull(requestEdit(store, JSONObject().put("location", "Room A"))).getJSONObject("shown")
        assertTrue(shown.getString("start") < shown.getString("end"))
        val saved = requireNotNull(store.saveDraft(requireNotNull(store.uiState.value.draft).visit))
        assertEquals("Room A", saved.location)
        assertEquals(event.startEpochMs, saved.endEpochMs)
    }

    // spec/app/calendar/editor.md, "Story: Write an event"
    @Test
    fun allDayCoversOnlyTheDayOfATimedEventThatEndsAtMidnight() = runTest {
        val store = CalendarStore(FakeCalendarSystemProvider(), zoneProvider = { utc }, todayProvider = { fixedToday })
        store.refreshLocalCalendar()
        val visit = store.openNewEventDraft(startHour = 23, prefillTitle = "Night shift")
        val timed = store.uiState.value.draft
        assertTrue(store.setDraftAllDay(visit, true))
        assertTrue(store.setDraftAllDay(visit, false))
        assertEquals(timed, store.uiState.value.draft)
        assertTrue(store.setDraftAllDay(visit, true))
        val saved = requireNotNull(store.saveDraft(visit))
        assertEquals(fixedToday.atStartOfDay(utc).toInstant().toEpochMilli(), saved.startEpochMs)
        assertEquals(fixedToday.plusDays(1).atStartOfDay(utc).toInstant().toEpochMilli(), saved.endEpochMs)
    }

    // spec/app/calendar/index.md, "A source Calendar may read was last asked for the day it is anchored to"
    @Test
    fun savingAnAgentEventInAnotherMonthShowsThatMonthsPhoneEvents() = runTest {
        val day = LocalDate.of(2027, 3, 10)
        val phoneEvent = standup(date = day)
        val raw = FakeCalendarSystemProvider(
            calendars = mutableListOf(CalendarAccount("1", "Personal", "owner@device", CalendarSource.DEVICE, true)),
            events = mutableListOf(phoneEvent),
        )
        val provider = object : CalendarSystemProvider by raw {
            override fun readEvents(windowStartMs: Long, windowEndMs: Long, calendars: List<CalendarAccount>) =
                raw.readEvents(windowStartMs, windowEndMs, calendars)?.filter { it.startEpochMs in windowStartMs until windowEndMs }
        }
        val client = object : CalendarRemoteSyncClient by NoOpCalendarRemoteSyncClient {
            override suspend fun fetchRemoteSnapshot(windowStartMs: Long, windowEndMs: Long, zone: ZoneId) = CalendarRemoteSnapshot(
                calendars = listOf(CalendarAccount("primary", "Work", "one", CalendarSource.AGENT, true, true, "resident")),
                agentConnected = true,
            )
            override suspend fun createAgentEvent(event: CalendarEvent, zone: ZoneId) = event
        }
        val store = CalendarStore(provider, client, zoneProvider = { utc }, todayProvider = { fixedToday })
        store.refreshLocalCalendar()
        store.syncRemoteSources()
        val saved = requireNotNull(store.saveDraft(store.openNewEventDraft(date = day, startHour = 14, prefillTitle = "Review")))
        assertEquals(CalendarSource.AGENT, saved.source)
        assertEquals(listOf(phoneEvent, saved), store.uiState.value.events)
        assertEquals(saved, store.uiState.value.selectedEvent)
        assertEquals(day, store.uiState.value.selectedDate)
    }

    @Test
    fun durationUsesSavedDatesIncludingShortEventsAndClockChanges() {
        fun duration(draft: CalendarDraft, zone: ZoneId = utc): String {
            val (start, end) = requireNotNull(CalendarDateMath.computeDraftEpochRange(draft, zone))
            return CalendarDateMath.durationLabel(start, end)
        }
        val overnight = CalendarDraft(1L, startDate = fixedToday, endDate = fixedToday.plusDays(1),
            startHour = 23, startMinute = 45, endHour = 0, endMinute = 45)
        assertEquals("1 h", duration(overnight))
        assertEquals("1 h 15 m", duration(overnight.copy(endHour = 1, endMinute = 0)))
        assertEquals("25 h", duration(overnight.copy(endDate = fixedToday.plusDays(2))))
        assertEquals("5 m", duration(overnight.copy(startMinute = 59, endMinute = 4)))
        val spring = LocalDate.of(2026, 3, 8)
        val change = overnight.copy(startDate = spring, endDate = spring, startHour = 1, endHour = 3)
        assertEquals("1 h", duration(change, ZoneId.of("America/New_York")))
    }

    @Test
    fun adjustingLateNightDurationRollsIntoNextDate() {
        val store = CalendarStore(zoneProvider = { utc }, todayProvider = { fixedToday })
        val visit = store.openNewEventDraft(startHour = 23, startMinute = 45)
        assertEquals(fixedToday.plusDays(1), store.uiState.value.draft?.endDate)
        assertEquals(0, store.uiState.value.draft?.endHour)
        assertEquals(45, store.uiState.value.draft?.endMinute)
        assertTrue(store.stepDraftTime(visit, CalendarTimeStep.LONGER))
        assertEquals(fixedToday.plusDays(1), store.uiState.value.draft?.endDate)
        assertEquals(1, store.uiState.value.draft?.endHour)
        assertTrue(store.stepDraftTime(visit, CalendarTimeStep.LATER))
        assertEquals(fixedToday.plusDays(1), store.uiState.value.draft?.startDate)
        assertEquals(15, store.uiState.value.draft?.endMinute)
    }

    @Test
    fun delayedColdOpenCannotOverrideANewDraftOrFollowAnOwnerSwitch() = runTest {
        val start = fixedToday.atStartOfDay(utc).toInstant().toEpochMilli()
        val target = CalendarEvent("agent-target", "target", "primary", "Remote", CalendarSource.AGENT, "Private",
            startEpochMs = start, endEpochMs = start + 60_000L)
        for (switch in listOf(true, false)) {
            val delayed = CompletableDeferred<CalendarRemoteSnapshot>()
            val client = object : CalendarRemoteSyncClient by NoOpCalendarRemoteSyncClient {
                override suspend fun fetchRemoteSnapshot(windowStartMs: Long, windowEndMs: Long, zone: ZoneId) = delayed.await()
            }
            val store = CalendarStore(remoteSyncClient = client, zoneProvider = { utc }, todayProvider = { fixedToday })
            val pending = async(start = CoroutineStart.UNDISPATCHED) { store.openEventEnsuringLoaded("target") }
            if (switch) store.setRemoteClient(NoOpCalendarRemoteSyncClient)
            else store.openNewEventDraft(prefillTitle = "Keep this draft")
            delayed.complete(CalendarRemoteSnapshot(events = listOf(target)))
            assertFalse(pending.await())
            assertNull(store.uiState.value.selectedEvent)
            assertTrue(store.uiState.value.events.isEmpty())
            if (!switch) assertEquals("Keep this draft", store.uiState.value.draft?.title)
        }
    }

    @Test
    fun ambiguousRemoteEventIdAndWrongLocalLookupCannotPickAnArbitraryRow() = runTest {
        val start = fixedToday.atStartOfDay(utc).toInstant().toEpochMilli()
        val target = CalendarEvent("agent-target", "target", "primary", "Remote", CalendarSource.AGENT, "Private",
            startEpochMs = start, endEpochMs = start + 60_000L)
        val client = object : CalendarRemoteSyncClient by NoOpCalendarRemoteSyncClient {
            override suspend fun fetchRemoteSnapshot(windowStartMs: Long, windowEndMs: Long, zone: ZoneId) =
                CalendarRemoteSnapshot(events = listOf(target, target.copy(grantId = "other")))
        }
        val store = CalendarStore(remoteSyncClient = client, zoneProvider = { utc }, todayProvider = { fixedToday })
        assertFalse(store.openEventEnsuringLoaded("target"))
        assertFalse(store.openEventEnsuringLoaded("agent-target"))
        assertTrue(store.uiState.value.events.isEmpty())
        val provider = object : CalendarSystemProvider by NoOpCalendarSystemProvider() {
            override fun readEventById(eventId: String) = target.copy(source = CalendarSource.DEVICE, id = "dev-41", eventId = "41")
        }
        val local = CalendarStore(provider, zoneProvider = { utc }, todayProvider = { fixedToday })
        assertFalse(local.openEventEnsuringLoaded("42"))
        assertFalse(local.openEventEnsuringLoaded("41"))
        assertTrue(local.uiState.value.events.isEmpty())
    }

    @Test
    fun coldOpenEventAwaitsRemoteSyncFindsCrossMonthEventsAndSearchBackPolicyWorks() = runTest {
        assertTrue(shouldCalendarHomeConsumeBack(searchOpen = true))
        assertFalse(shouldCalendarHomeConsumeBack(searchOpen = false))

        val remoteDate = LocalDate.of(2026, 12, 22)
        val remoteStartMs = remoteDate.atTime(15, 0).atZone(utc).toInstant().toEpochMilli()
        val futureRemoteDate = LocalDate.of(2027, 2, 14)
        val futureRemoteStartMs = futureRemoteDate.atTime(10, 0).atZone(utc).toInstant().toEpochMilli()
        val futureLocalDate = LocalDate.of(2027, 3, 5)
        val futureLocalStartMs = futureLocalDate.atTime(11, 0).atZone(utc).toInstant().toEpochMilli()

        val remoteEvent = CalendarEvent(
            id = "cloud-ext-77",
            eventId = "ext-77",
            calendarId = "google-primary",
            calendarName = "Google Calendar",
            source = CalendarSource.GOOGLE_CLOUD,
            title = "Board Sync",
            startEpochMs = remoteStartMs,
            endEpochMs = remoteStartMs + 3_600_000L,
        )
        val futureRemoteEvent = CalendarEvent(
            id = "agent-future-88",
            eventId = "future-88",
            calendarId = "agent-primary",
            calendarName = "Alpha Calendar",
            source = CalendarSource.AGENT,
            title = "Q1 Summit",
            startEpochMs = futureRemoteStartMs,
            endEpochMs = futureRemoteStartMs + 3_600_000L,
            backedByAgent = true,
        )
        val futureLocalEvent = CalendarEvent(
            id = "dev-909",
            eventId = "909",
            calendarId = "1",
            calendarName = "Primary",
            source = CalendarSource.DEVICE,
            title = "Dentist Followup",
            startEpochMs = futureLocalStartMs,
            endEpochMs = futureLocalStartMs + 3_600_000L,
        )

        val localProvider = object : CalendarSystemProvider by NoOpCalendarSystemProvider() {
            override fun permissionsSnapshot() = CalendarPermissionsSnapshot(readCalendar = true, writeCalendar = true)
            override fun readCalendars() = listOf(CalendarAccount("1", "Primary", "local", CalendarSource.DEVICE, true, true))
            override fun readEvents(windowStartMs: Long, windowEndMs: Long, calendars: List<CalendarAccount>): List<CalendarEvent> =
                listOf(futureLocalEvent).filter { it.startEpochMs < windowEndMs && it.endEpochMs > windowStartMs }
            override fun readEventById(eventId: String): CalendarEvent? =
                if (eventId == "909" || eventId == "dev-909") futureLocalEvent else null
        }

        var connected = false
        var awaitCalls = 0
        val remoteClient = object : CalendarRemoteSyncClient {
            override fun connect() {
                connected = true
            }
            override fun disconnect() {
                connected = false
            }
            override suspend fun awaitConnected(timeoutMs: Long): Boolean {
                awaitCalls += 1
                connected = true
                return true
            }
            override suspend fun fetchRemoteSnapshot(
                windowStartMs: Long,
                windowEndMs: Long,
                zone: ZoneId,
            ): CalendarRemoteSnapshot {
                if (!connected) return CalendarRemoteSnapshot()
                assertTrue(windowEndMs - windowStartMs in 1..370L * 86_400_000L)
                val all = listOf(remoteEvent, futureRemoteEvent)
                val inWindow = all.filter { it.startEpochMs < windowEndMs && it.endEpochMs > windowStartMs }
                return CalendarRemoteSnapshot(
                    events = inWindow,
                    agentConnected = true,
                    cloudConnected = true,
                )
            }
        }

        val store = CalendarStore(
            systemProvider = localProvider,
            remoteSyncClient = remoteClient,
            zoneProvider = { utc },
            todayProvider = { fixedToday },
        )
        store.refreshLocalCalendar()
        assertTrue(store.uiState.value.events.isEmpty())

        val remoteReplies = mutableListOf<Pair<Boolean, String?>>()
        val openColdRemote = VerifiedAgentOpen(
            uri = "alpha://calendar/event?id=ext-77",
            claimId = "cal-cold-remote",
            ticket = 1,
            nonce = "n-cold-1",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> remoteReplies += switched to err },
        )
        assertTrue(CalendarAgentOpenHandler.apply(store, openColdRemote, utc))
        assertEquals(1, awaitCalls)
        assertEquals("cloud-ext-77", store.uiState.value.selectedEventId)
        assertEquals(remoteDate, store.uiState.value.selectedDate)
        assertEquals(true to null, remoteReplies.single())

        val futureRemoteReplies = mutableListOf<Pair<Boolean, String?>>()
        val openFutureRemote = VerifiedAgentOpen(
            uri = "alpha://calendar/event?id=future-88",
            claimId = "cal-future-remote",
            ticket = 2,
            nonce = "n-cold-2",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> futureRemoteReplies += switched to err },
        )
        assertTrue(CalendarAgentOpenHandler.apply(store, openFutureRemote, utc))
        assertEquals("agent-future-88", store.uiState.value.selectedEventId)
        assertEquals(futureRemoteDate, store.uiState.value.selectedDate)
        assertEquals(true to null, futureRemoteReplies.single())

        val futureLocalReplies = mutableListOf<Pair<Boolean, String?>>()
        val openFutureLocal = VerifiedAgentOpen(
            uri = "alpha://calendar/event?id=909",
            claimId = "cal-future-local",
            ticket = 3,
            nonce = "n-cold-3",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> futureLocalReplies += switched to err },
        )
        assertTrue(CalendarAgentOpenHandler.apply(store, openFutureLocal, utc))
        assertEquals("dev-909", store.uiState.value.selectedEventId)
        assertEquals(futureLocalDate, store.uiState.value.selectedDate)
        assertEquals(true to null, futureLocalReplies.single())

        val missingReplies = mutableListOf<Pair<Boolean, String?>>()
        val openMissing = VerifiedAgentOpen(
            uri = "alpha://calendar/event?id=nonexistent-999",
            claimId = "cal-missing",
            ticket = 4,
            nonce = "n-cold-4",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> missingReplies += switched to err },
        )
        assertFalse(CalendarAgentOpenHandler.apply(store, openMissing, utc))
        assertEquals(false to AlphaAgentOpenContract.FAIL_ROUTE_REFUSED, missingReplies.single())
    }

    // spec/app/calendar/editor.md, "Story: Keep each account's draft with that account"
    @Test
    fun delayedRemoteSaveLeavesTheNewDraftAndSelectionAlone() = runTest {
        for (succeeds in listOf(false, true)) {
            val release = CompletableDeferred<Unit>()
            val account = CalendarAccount("primary", "Work", "one", CalendarSource.AGENT, true, true, "resident")
            val client = object : CalendarRemoteSyncClient by NoOpCalendarRemoteSyncClient {
                override suspend fun fetchRemoteSnapshot(windowStartMs: Long, windowEndMs: Long, zone: ZoneId) =
                    CalendarRemoteSnapshot(calendars = listOf(account), agentConnected = true)

                override suspend fun createAgentEvent(event: CalendarEvent, zone: ZoneId): CalendarEvent? {
                    release.await()
                    return if (succeeds) event else null
                }
            }
            val broadcaster = CountingDayBroadcaster()
            val store = CalendarStore(
                remoteSyncClient = client, widgetBroadcaster = broadcaster,
                zoneProvider = { utc }, todayProvider = { fixedToday },
            )
            store.syncRemoteSources()
            val before = broadcaster.count
            val visit = store.openNewEventDraft(date = fixedToday.plusDays(1), prefillTitle = "First")
            val pending = async(start = CoroutineStart.UNDISPATCHED) { store.saveDraft(visit) }
            assertFalse(pending.isCompleted)
            assertTrue(store.closeDraft(visit))
            store.openNewEventDraft(prefillTitle = "Second")
            val replacement = store.uiState.value
            release.complete(Unit)
            val saved = pending.await()
            val after = store.uiState.value
            assertEquals(replacement.draft, after.draft)
            assertEquals(replacement.selectedDate, after.selectedDate)
            assertEquals(replacement.selectedEventId, after.selectedEventId)
            if (succeeds) {
                assertEquals("First", requireNotNull(saved).title)
                assertEquals(saved, after.events.single())
                assertEquals(before + 1, broadcaster.count)
            } else {
                assertNull(saved)
                assertTrue(after.events.isEmpty())
                assertEquals(before, broadcaster.count)
            }
        }
    }

    // spec/app/calendar/editor.md, "Story: Keep each account's draft with that account"
    @Test
    fun staleAndUnqualifiedCalendarsCannotRedirectASave() = runTest {
        val rows = CalendarSyncJsonParser.parseAgentCalendars(
            """{"calendars":[
                {"id":"primary","provider":"google","accessRole":"owner","grantId":"one","side":"owner","connectorAccountId":"work"},
                {"id":"primary","provider":"google","accessRole":"writer","grantId":"two","side":"owner","connectorAccountId":"other"},
                {"id":"primary","provider":"eliza"},
                {"id":"reader","provider":"google","accessRole":"reader","grantId":"read","side":"owner","connectorAccountId":"home"}
            ]}""",
        )
        val first = rows[0]
        val second = rows[1]
        val writes = mutableListOf<CalendarEvent>()
        val unqualified = rows[2].copy(id = "agent-primary", writable = true)
        var available = rows + unqualified
        val client = object : CalendarRemoteSyncClient by NoOpCalendarRemoteSyncClient {
            override suspend fun fetchRemoteSnapshot(windowStartMs: Long, windowEndMs: Long, zone: ZoneId) =
                CalendarRemoteSnapshot(calendars = available, events = writes.toList(), agentConnected = true)

            override suspend fun createAgentEvent(event: CalendarEvent, zone: ZoneId): CalendarEvent {
                writes += event
                return event
            }

            override suspend fun updateAgentEvent(event: CalendarEvent, zone: ZoneId): CalendarEvent {
                writes += event
                return event
            }
        }
        val store = CalendarStore(remoteSyncClient = client, zoneProvider = { utc }, todayProvider = { fixedToday })
        store.syncRemoteSources()
        val visit = store.openNewEventDraft(prefillTitle = "Account test")
        assertFalse(store.selectDraftCalendar(visit, rows[3]))
        assertFalse(store.selectDraftCalendar(visit, rows[2]))
        assertTrue(store.selectDraftCalendar(visit, unqualified))
        assertNull(store.saveDraft(visit))
        assertTrue(store.selectDraftCalendar(visit, first))
        available = listOf(second)
        store.syncRemoteSources()
        assertNull(store.saveDraft(visit))
        assertTrue(writes.isEmpty())
        assertTrue(requireNotNull(store.uiState.value.draft).matchesCalendar(first))
        assertTrue(store.selectDraftCalendar(visit, second))
        val saved = requireNotNull(store.saveDraft(visit))
        assertEquals("two", writes.single().grantId)

        available = listOf(first)
        store.syncRemoteSources()
        val edit = requireNotNull(store.openEditEventDraft(saved.id))
        assertFalse(requireNotNull(store.uiState.value.draft).matchesCalendar(first))
        assertNull(store.saveDraft(edit))
        assertEquals(1, writes.size)
    }

    @Test
    fun duplicatePrimaryCalendarsAcrossGrantsUseUniqueCompositeKeysAndSaveToChosenGrant() = runTest {
        val createdBodies = mutableListOf<String>()
        fun calendar(owner: String) = CalendarReceipts.calendar().put("summary", "Primary")
            .put("accountEmail", "$owner@example.com").put("grantId", "grant-$owner").put("connectorAccountId", owner)
        val work = calendar("work")
        val event = CalendarReceipts.original().put("id", "ev-work-1").put("calendarSummary", "Primary")
            .put("grantId", "grant-work").put("connectorAccountId", "work")
            .put("title", "Tomorrow Sync").put("description", "").put("location", "")
            .put("startAt", "2026-12-09T09:00:00Z").put("endAt", "2026-12-09T10:00:00Z")
        val response = CalendarReceipts.checked("schedule_event", null, event)
        response.getJSONObject("receipt").put("source", work)
        val agentProbe = object : BinderBrokerProbe {
            override val isConnected: Boolean = true
            override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean {
                onConnected("""{"model":"Gemma 4 E2B"}""")
                return true
            }

            override fun unbind() = Unit

            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                return when {
                    frame.method == "GET" && frame.path.startsWith(CalendarRemoteRoutes.AGENT_CALENDAR_FEED) -> BrokerResponseFrame(
                        callId = frame.callId,
                        status = 200,
                        bodyJson = """{"state":"complete","events":[]}""",
                    )
                    frame.method == "GET" && frame.path.startsWith(CalendarRemoteRoutes.AGENT_CALENDAR_LIST) -> BrokerResponseFrame(
                        callId = frame.callId,
                        status = 200,
                        bodyJson = """{"calendars":[${calendar("personal")},$work,$work]}""",
                    )
                    frame.method == "POST" && frame.path == CalendarRemoteRoutes.AGENT_CALENDAR_EVENTS -> {
                        val body = frame.bodyJson.orEmpty()
                        createdBodies += body
                        BrokerResponseFrame(
                            callId = frame.callId,
                            status = 200,
                            bodyJson = response.toString(),
                        )
                    }
                    else -> BrokerResponseFrame(frame.callId, 404, "{}")
                }
            }
        }

        val syncClient = BinderCalendarRemoteSyncClient(agentProbe, NoOpCloudBrokerProbe)
        syncClient.connect()
        val store = CalendarStore(
            systemProvider = FakeCalendarSystemProvider(),
            remoteSyncClient = syncClient,
            zoneProvider = { utc },
            todayProvider = { fixedToday },
        )

        val tomorrow = fixedToday.plusDays(1)
        val visit = store.openNewEventDraft(date = tomorrow, prefillTitle = "Tomorrow Sync")
        assertNull(store.uiState.value.draft?.targetCalendarId)
        store.refreshLocalCalendar()

        store.syncRemoteSources()

        val writable = store.uiState.value.writableCalendars
        val primaryCalendars = writable.filter { it.id == "primary" }
        assertEquals(3, writable.size)
        assertEquals(2, primaryCalendars.size)
        assertEquals(writable.size, writable.map { it.selectionKey }.toSet().size)

        val personalCal = primaryCalendars.single { it.grantId == "grant-personal" }
        val workCal = primaryCalendars.single { it.grantId == "grant-work" }
        assertEquals("Primary (personal@example.com)", formatCalendarPickerLabel(personalCal, writable))
        assertEquals("Primary (work@example.com)", formatCalendarPickerLabel(workCal, writable))

        assertEquals("On this device", store.uiState.value.draft?.destination(writable))
        assertTrue(store.selectDraftCalendar(visit, personalCal))
        val personalDraft = requireNotNull(store.uiState.value.draft)
        assertTrue(personalDraft.matchesCalendar(personalCal))
        assertFalse(personalDraft.matchesCalendar(workCal))

        assertTrue(store.selectDraftCalendar(visit, workCal))
        val selectedDraft = requireNotNull(store.uiState.value.draft)
        assertFalse(selectedDraft.matchesCalendar(personalCal))
        assertTrue(selectedDraft.matchesCalendar(workCal))
        assertEquals("grant-work", selectedDraft.targetGrantId)

        val saved = requireNotNull(store.saveDraft(visit))
        assertEquals("grant-work", saved.grantId)
        assertEquals("primary", saved.calendarId)
        assertEquals(1, createdBodies.size)
        assertTrue(createdBodies.single().contains(""""grantId":"grant-work""""))
        assertTrue(createdBodies.single().contains(""""calendarId":"primary""""))

        val editVisit = requireNotNull(store.openEditEventDraft(saved.id))
        val editDraft = requireNotNull(store.uiState.value.draft)
        assertEquals(editVisit, editDraft.visit)
        assertTrue(editDraft.matchesCalendar(workCal))
        assertFalse(editDraft.matchesCalendar(personalCal))
    }

    @Test
    fun grantOriginAndRoleConflictsNeverRetargetAnExistingChoice() {
        val calendar = CalendarReceipts.calendar().put("email", "owner@example.org")
        val owner = CalendarSyncJsonParser.parseAgentCalendars("""{"calendars":[$calendar]}""").single()
        assertEquals("owner@example.org", owner.accountName)
        val original = requireNotNull(owner.origin)
        val replacement = owner.copy(origin = original.copy(connectorAccountId = "replacement"))
        val draft = CalendarDraft(
            visit = 1L,
            startDate = fixedToday,
            endDate = fixedToday,
            targetCalendarId = owner.id,
            targetCalendarKey = owner.selectionKey,
            targetGrantId = owner.grantId,
            targetSource = owner.source,
            targetOrigin = original,
        )
        assertTrue(draft.matchesCalendar(owner))
        assertFalse(draft.matchesCalendar(replacement))
        assertTrue(CalendarUiState(calendars = listOf(owner, replacement)).writableCalendars.isEmpty())
        assertNull(draft.destination(listOf(replacement)))
        val reader = owner.copy(writable = false)
        assertTrue(CalendarUiState(calendars = listOf(owner, reader, owner)).writableCalendars.isEmpty())
        val scoped = owner.copy(grantId = "a|b", id = "c")
        assertFalse(scoped.selectionKey == owner.copy(grantId = "a", id = "b|c").selectionKey)
        assertFalse(formatCalendarPickerLabel(owner, listOf(owner, replacement)).contains("grant-42"))
    }

    @Test
    fun duplicatePrimaryCalendarsWithoutGrantIdDistinguishByAccountNameAndSource() = runTest {
        val devicePrimary = CalendarAccount(
            id = "primary",
            displayName = "Calendar",
            accountName = "owner@device",
            source = CalendarSource.DEVICE,
            writable = true,
            isPrimary = true,
        )
        val agentPrimaryA = CalendarAccount(
            id = "primary",
            displayName = "Calendar",
            accountName = "alpha@example.com",
            source = CalendarSource.AGENT,
            writable = true,
            isPrimary = true,
        )
        val agentPrimaryB = CalendarAccount(
            id = "primary",
            displayName = "Calendar",
            accountName = "beta@example.com",
            source = CalendarSource.AGENT,
            writable = true,
            isPrimary = false,
        )
        val duplicateAgentB = agentPrimaryB.copy(writable = false)
        val deduped = dedupeCalendars(listOf(devicePrimary, agentPrimaryA, duplicateAgentB, agentPrimaryB))
        assertEquals(3, deduped.size)
        assertEquals(3, deduped.map { it.selectionKey }.toSet().size)
        assertTrue(deduped.single { it.accountName == "beta@example.com" }.writable)

        val state = CalendarUiState(
            calendars = listOf(devicePrimary, agentPrimaryA, agentPrimaryB, duplicateAgentB),
        )
        assertEquals(3, state.writableCalendars.size)
        assertEquals(3, state.writableCalendars.map { it.selectionKey }.toSet().size)
        assertEquals("Calendar (owner@device)", formatCalendarPickerLabel(devicePrimary, state.writableCalendars))
        assertEquals("Calendar (alpha@example.com)", formatCalendarPickerLabel(agentPrimaryA, state.writableCalendars))
        assertEquals("Calendar (beta@example.com)", formatCalendarPickerLabel(agentPrimaryB, state.writableCalendars))
    }

    @Test
    fun contextPublishesSelectedObjectForVisibleEventDetailAndOmitsHiddenOrDraftEvents() {
        val visibleCal = CalendarAccount(
            id = "cal-1",
            displayName = "Work",
            accountName = "work@example.com",
            source = CalendarSource.AGENT,
            writable = true,
            grantId = "grant-work",
            origin = CalendarOrigin("google", "remote", "work"),
            detailsVisible = true,
        )
        val hiddenCal = visibleCal.copy(id = "cal-hidden", detailsVisible = false)
        val visibleEvent = CalendarEvent(
            id = "ev-1",
            eventId = "remote-1",
            calendarId = "cal-1",
            calendarName = "Work",
            source = CalendarSource.AGENT,
            title = "Design sync",
            startEpochMs = 1_800_000L,
            endEpochMs = 3_600_000L,
            providerVersion = "v3",
            grantId = "grant-work",
            origin = visibleCal.origin,
            backedByAgent = true,
        )
        val hiddenEvent = visibleEvent.copy(id = "ev-2", eventId = "remote-2", calendarId = "cal-hidden")
        val detailState = CalendarUiState(
            selectedDate = fixedToday,
            calendars = listOf(visibleCal, hiddenCal),
            events = listOf(visibleEvent, hiddenEvent),
            selectedEventId = visibleEvent.id,
        )
        val detailCtx = CalendarContextBuilder.fromState(detailState, utc)
        assertEquals("calendar-event", detailCtx.selectedObject?.kind)
        assertEquals("remote-1", detailCtx.selectedObject?.id)
        assertEquals("v3", detailCtx.selectedObject?.revision)
        assertEquals("grant-work", detailCtx.selectedObject?.accountId)

        val hiddenCtx = CalendarContextBuilder.fromState(detailState.copy(selectedEventId = hiddenEvent.id), utc)
        assertNull(hiddenCtx.selectedObject)

        for (accounts in listOf(
            emptyList(),
            listOf(visibleCal.copy(grantId = "grant-personal")),
            listOf(visibleCal.copy(origin = null)),
            listOf(visibleCal, visibleCal.copy(detailsVisible = false)),
        )) {
            assertNull(CalendarContextBuilder.fromState(detailState.copy(calendars = accounts), utc).selectedObject)
        }
        val ambiguous = detailState.copy(events = listOf(visibleEvent, hiddenEvent.copy(id = visibleEvent.id)))
        assertNull(CalendarContextBuilder.fromState(ambiguous, utc).selectedObject)

        val draftCtx = CalendarContextBuilder.fromState(
            detailState.copy(draft = CalendarDraft(visit = 1L, editingEvent = visibleEvent, startDate = fixedToday, endDate = fixedToday)),
            utc,
        )
        assertNull(draftCtx.selectedObject)
    }

    // spec/app/calendar/sharing.md, "A change the owner asked for opens the one event they pointed at in its form, and otherwise says why not"
    @Test
    fun cancelledRemoteFeedSyncDoesNotBreakAgentEditRefresh() = runTest {
        val zone = utc
        val startMs = fixedToday.atTime(17, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val endMs = fixedToday.atTime(18, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val phoneCal = CalendarAccount(
            id = "device-1",
            displayName = "Phone Calendar",
            accountName = "owner@device",
            source = CalendarSource.DEVICE,
            writable = true,
            isPrimary = true,
        )
        val event = CalendarEvent(
            id = "provider-3",
            eventId = "3",
            calendarId = phoneCal.id,
            calendarName = phoneCal.displayName,
            source = CalendarSource.DEVICE,
            title = "test event",
            startEpochMs = startMs,
            endEpochMs = endMs,
            editable = true,
        )
        val firstFeedStarted = CompletableDeferred<Unit>()
        val firstFeedGate = CompletableDeferred<CalendarRemoteSnapshot>()
        val editFetchStarted = CompletableDeferred<Unit>()
        val editFetchGate = CompletableDeferred<CalendarRemoteSnapshot>()
        var calls = 0
        val client = object : CalendarRemoteSyncClient by NoOpCalendarRemoteSyncClient {
            override suspend fun fetchRemoteSnapshot(windowStartMs: Long, windowEndMs: Long, zone: ZoneId): CalendarRemoteSnapshot {
                return when (++calls) {
                    1 -> {
                        firstFeedStarted.complete(Unit)
                        firstFeedGate.await()
                    }
                    else -> {
                        editFetchStarted.complete(Unit)
                        editFetchGate.await()
                    }
                }
            }
        }
        val store = CalendarStore(
            systemProvider = FakeCalendarSystemProvider(
                calendars = mutableListOf(phoneCal),
                events = mutableListOf(event),
            ),
            remoteSyncClient = client,
            zoneProvider = { zone },
            todayProvider = { fixedToday },
        )
        store.refreshLocalCalendar()
        val navBefore = store.uiState.value.navigationRevision

        // Start a background feed read, then start CalendarAgentEdit.open(), then cancel the background feed read
        // while refreshForEdit() is suspended (mirroring cloudProbe reconnect cancelling feedRead #1).
        val bgFeed = launch(start = CoroutineStart.UNDISPATCHED) { store.syncRemoteSources() }
        firstFeedStarted.await()
        assertTrue(store.uiState.value.syncStatus.isSyncing)

        var replyOk: Boolean? = null
        var replyPayload: String? = null
        val verified = VerifiedAgentOpen(
            uri = ai.alphacompute.ipc.AlphaCalendarEdit.URI,
            claimId = "claim-edit-1",
            ticket = 1,
            nonce = "nonce-edit-1",
            payload = """{"type":"calendar_edit_local","event":{"title":"test event"},"change":{"time":"18:00"}}""",
            replySink = AgentOpenReplySink { _, switched, resultJson, _ ->
                replyOk = switched
                replyPayload = resultJson
            },
        )
        val editJob = async(start = CoroutineStart.UNDISPATCHED) {
            CalendarAgentEdit.open(
                store = store,
                verified = verified,
                zone = zone,
                timeoutMs = 5_000L,
                confirm = { true },
                isCurrent = { true },
            )
        }
        editFetchStarted.await()

        bgFeed.cancel()
        yield()
        assertEquals(navBefore, store.uiState.value.navigationRevision)

        editFetchGate.complete(
            CalendarRemoteSnapshot(
                sourcesChecked = true,
                agentConnected = true,
                cloudConnected = true,
                incomplete = false,
                remindersIncomplete = false,
            ),
        )
        assertTrue(editJob.await())
        assertEquals(true, replyOk)
        assertEquals("opened", JSONObject(requireNotNull(replyPayload)).getString("status"))
        val draft = requireNotNull(store.uiState.value.draft)
        assertEquals("test event", draft.title)
        assertEquals(18, draft.startHour)
        assertEquals(0, draft.startMinute)
        assertEquals(19, draft.endHour)
        assertEquals(0, draft.endMinute)
    }

    // spec/app/calendar/sharing.md, "A change the owner asked for opens the one event they pointed at in its form, and otherwise says why not"
    @Test
    fun agentEditColdOpenToleratesSlowRemoteSyncAboveFiveSeconds() = runTest {
        val zone = utc
        val startMs = fixedToday.atTime(17, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val endMs = fixedToday.atTime(18, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val phoneCal = CalendarAccount(
            id = "device-1",
            displayName = "Phone Calendar",
            accountName = "owner@device",
            source = CalendarSource.DEVICE,
            writable = true,
            isPrimary = true,
        )
        val event = CalendarEvent(
            id = "provider-4",
            eventId = "4",
            calendarId = phoneCal.id,
            calendarName = phoneCal.displayName,
            source = CalendarSource.DEVICE,
            title = "test event",
            startEpochMs = startMs,
            endEpochMs = endMs,
            editable = true,
        )
        val slowClient = object : CalendarRemoteSyncClient by NoOpCalendarRemoteSyncClient {
            override suspend fun fetchRemoteSnapshot(windowStartMs: Long, windowEndMs: Long, zone: ZoneId): CalendarRemoteSnapshot {
                kotlinx.coroutines.delay(6_000L)
                return CalendarRemoteSnapshot(
                    sourcesChecked = true,
                    agentConnected = true,
                    cloudConnected = true,
                    incomplete = false,
                    remindersIncomplete = false,
                )
            }
        }
        val store = CalendarStore(
            systemProvider = FakeCalendarSystemProvider(
                calendars = mutableListOf(phoneCal),
                events = mutableListOf(event),
            ),
            remoteSyncClient = slowClient,
            zoneProvider = { zone },
            todayProvider = { fixedToday },
        )
        store.refreshLocalCalendar()

        var replyOk: Boolean? = null
        var replyPayload: String? = null
        val verified = VerifiedAgentOpen(
            uri = ai.alphacompute.ipc.AlphaCalendarEdit.URI,
            claimId = "claim-edit-slow",
            ticket = 1,
            nonce = "nonce-edit-slow",
            payload = """{"type":"calendar_edit_local","event":{"title":"test event"},"change":{"time":"18:00"}}""",
            replySink = AgentOpenReplySink { _, switched, resultJson, _ ->
                replyOk = switched
                replyPayload = resultJson
            },
        )
        val handled = CalendarAgentOpenHandler.apply(
            store = store,
            verified = verified,
            zone = zone,
            confirmDraft = { true },
            isCurrent = { true },
        )
        assertTrue(handled)
        assertEquals(true, replyOk)
        assertEquals("opened", JSONObject(requireNotNull(replyPayload)).getString("status"))
        val draft = requireNotNull(store.uiState.value.draft)
        assertEquals(18, draft.startHour)
        assertEquals(0, draft.startMinute)
    }
}

package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.ipc.AlphaCalendarDelete
import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarAgentDeleteTest {
    private val zone: ZoneId = ZoneId.of("America/Los_Angeles")
    private val fixedToday: LocalDate = LocalDate.of(2026, 12, 15)

    private class FakeDeleteSystemProvider(
        private val perms: CalendarPermissionsSnapshot,
        private val calendars: MutableList<CalendarAccount>,
        private val events: MutableList<CalendarEvent>,
    ) : CalendarSystemProvider {
        override fun permissionsSnapshot(): CalendarPermissionsSnapshot = perms
        override fun readCalendars(): List<CalendarAccount>? = if (perms.readCalendar) calendars.toList() else null
        override fun readEvents(windowStartMs: Long, windowEndMs: Long, calendars: List<CalendarAccount>): List<CalendarEvent>? =
            if (perms.readCalendar) events.filter { it.startEpochMs < windowEndMs && it.endEpochMs > windowStartMs } else null

        override fun insertEvent(event: CalendarEvent, zone: ZoneId): String? = null
        override suspend fun updateEvent(original: CalendarEvent, event: CalendarEvent, zone: ZoneId): Boolean = false

        override suspend fun inspectDeletion(event: CalendarEvent): CalendarDeletionReview? =
            if (perms.writeCalendar && event in events && !event.repeating) CalendarDeletionReview(event) else null

        override suspend fun deleteReviewed(review: CalendarDeletionReview, scope: CalendarDeleteScope): CalendarDeleteOutcome =
            if (perms.writeCalendar && review.allows(scope) && events.remove(review.event)) {
                CalendarDeleteOutcome.REMOVED
            } else {
                CalendarDeleteOutcome.CONFLICT
            }
    }

    private fun phoneEvent(
        id: String,
        title: String,
        date: LocalDate = fixedToday,
        hour: Int = 17,
        editable: Boolean = true,
    ): CalendarEvent {
        val start = date.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()
        val end = start + 3_600_000L
        return CalendarEvent(
            id = id,
            eventId = id,
            calendarId = "dev-cal-1",
            calendarName = "Phone",
            source = CalendarSource.DEVICE,
            title = title,
            startEpochMs = start,
            endEpochMs = end,
            editable = editable,
        )
    }

    private fun newStore(
        events: MutableList<CalendarEvent>,
        writable: Boolean = true,
    ): CalendarStore {
        val phoneCal = CalendarAccount(
            id = "dev-cal-1",
            displayName = "Phone",
            accountName = "owner@device",
            source = CalendarSource.DEVICE,
            writable = writable,
            isPrimary = true,
        )
        return CalendarStore(
            systemProvider = FakeDeleteSystemProvider(
                perms = CalendarPermissionsSnapshot(readCalendar = true, writeCalendar = writable),
                calendars = mutableListOf(phoneCal),
                events = events,
            ),
            remoteSyncClient = NoOpCalendarRemoteSyncClient,
            zoneProvider = { zone },
            todayProvider = { fixedToday },
        )
    }

    private fun deleteRequest(
        claimId: String,
        payload: String,
        onReply: (Boolean, String?, String?) -> Unit,
    ): VerifiedAgentOpen = VerifiedAgentOpen(
        uri = AlphaCalendarDelete.URI,
        claimId = claimId,
        ticket = 1,
        nonce = "nonce-$claimId",
        payload = payload,
        replySink = AgentOpenReplySink { _, switched, resultJson, error -> onReply(switched, resultJson, error) },
    )

    @Test
    fun confirmsSingleMatchedEventAndReturnsOwnerChosenReceipt() = runTest {
        val event = phoneEvent("dev-101", "Dentist Visit", fixedToday, 17)
        val store = newStore(mutableListOf(event))
        store.refreshLocalCalendar()

        var replyOk: Boolean? = null
        var replyJson: String? = null
        val payload = """{"type":"calendar_named","action":"delete","name":"  dentist   visit "}"""
        val request = AlphaCalendarDelete.parse(payload)!!
        val verified = deleteRequest("claim-del-1", payload) { switched, resultJson, _ ->
            replyOk = switched
            replyJson = resultJson
        }

        val job = async(start = CoroutineStart.UNDISPATCHED) {
            CalendarAgentDelete.openAndAwaitConfirmation(store, verified, zone, 5_000L, 5_000L) { true }
        }
        val review = store.uiState.first { it.pendingDeletion != null }.pendingDeletion!!
        assertEquals("dev-101", store.uiState.value.selectedEventId)
        assertEquals(event.id, review.event.id)

        assertTrue(store.confirmDeleteEvent(event.id, review))
        assertTrue(job.await())
        assertEquals(true, replyOk)
        assertNotNull(replyJson)
        val checked = request.checkedResult(replyJson)
        assertNotNull(checked)
        assertEquals("owner-chosen", checked!!.getString("basis"))
        assertEquals("calendar_delete", checked.getJSONObject("operation").getString("type"))
        assertTrue(store.uiState.value.events.none { it.id == "dev-101" })
    }

    @Test
    fun ownerCancelRefusesAndKeepsEvent() = runTest {
        val event = phoneEvent("dev-102", "Dentist", fixedToday, 18)
        val store = newStore(mutableListOf(event))
        store.refreshLocalCalendar()

        var replyOk: Boolean? = null
        val verified = deleteRequest(
            "claim-del-2",
            """{"type":"calendar_named","action":"delete","name":"Dentist"}""",
        ) { switched, _, _ -> replyOk = switched }

        val job = async(start = CoroutineStart.UNDISPATCHED) {
            CalendarAgentDelete.openAndAwaitConfirmation(store, verified, zone, 5_000L, 5_000L) { true }
        }
        store.uiState.first { it.pendingDeletion != null }
        store.cancelDeleteEvent()

        assertFalse(job.await())
        assertEquals(false, replyOk)
        assertTrue(store.uiState.value.events.any { it.id == "dev-102" })
    }

    @Test
    fun noMatchReturnsNoMatchReceiptWithoutOpeningAnyEvent() = runTest {
        val event = phoneEvent("dev-103", "Lunch", fixedToday, 12)
        val store = newStore(mutableListOf(event))
        store.refreshLocalCalendar()

        var replyOk: Boolean? = null
        var replyJson: String? = null
        val verified = deleteRequest(
            "claim-del-3",
            """{"type":"calendar_named","action":"delete","name":"Dentist"}""",
        ) { switched, resultJson, _ ->
            replyOk = switched
            replyJson = resultJson
        }

        assertTrue(CalendarAgentDelete.openAndAwaitConfirmation(store, verified, zone, 5_000L, 5_000L) { true })
        assertEquals(true, replyOk)
        assertNull(store.uiState.value.selectedEventId)
        assertNull(store.uiState.value.pendingDeletion)
        assertEquals("no-match", JSONObject(replyJson!!).getString("basis"))
    }

    @Test
    fun severalMatchesOnFirstDayRefuseWithoutOpeningAnyEvent() = runTest {
        val first = phoneEvent("dev-104", "Sync", fixedToday, 10)
        val second = phoneEvent("dev-105", "Sync", fixedToday, 15)
        val store = newStore(mutableListOf(first, second))
        store.refreshLocalCalendar()

        var replyOk: Boolean? = null
        val verified = deleteRequest(
            "claim-del-4",
            """{"type":"calendar_named","action":"delete","name":"Sync"}""",
        ) { switched, _, _ -> replyOk = switched }

        assertFalse(CalendarAgentDelete.openAndAwaitConfirmation(store, verified, zone, 5_000L, 5_000L) { true })
        assertEquals(false, replyOk)
        assertNull(store.uiState.value.selectedEventId)
        assertNull(store.uiState.value.pendingDeletion)
    }

    @Test
    fun datedFollowUpDeletesOnlyEventAtSpecifiedDayAndTime() = runTest {
        val earlier = phoneEvent("dev-106", "Sync", fixedToday, 10)
        val targeted = phoneEvent("dev-107", "Sync", fixedToday.plusDays(1), 18)
        val store = newStore(mutableListOf(earlier, targeted))
        store.refreshLocalCalendar()

        var replyOk: Boolean? = null
        var replyJson: String? = null
        val verified = deleteRequest(
            "claim-del-5",
            """{"type":"calendar_named","action":"delete","name":"Sync","date":"2026-12-16","time":"18:00"}""",
        ) { switched, resultJson, _ ->
            replyOk = switched
            replyJson = resultJson
        }

        val job = async(start = CoroutineStart.UNDISPATCHED) {
            CalendarAgentDelete.openAndAwaitConfirmation(store, verified, zone, 5_000L, 5_000L) { true }
        }
        val review = store.uiState.first { it.pendingDeletion != null }.pendingDeletion!!
        assertEquals("dev-107", review.event.id)
        assertTrue(store.confirmDeleteEvent("dev-107", review))

        assertTrue(job.await())
        assertEquals(true, replyOk)
        assertEquals("owner-chosen", JSONObject(replyJson!!).getString("basis"))
        assertTrue(store.uiState.value.events.any { it.id == "dev-106" })
        assertTrue(store.uiState.value.events.none { it.id == "dev-107" })
    }

    @Test
    fun openEventIsNeverReplacedByDifferentNamedEvent() = runTest {
        val open = phoneEvent("dev-108", "Lunch", fixedToday, 12)
        val other = phoneEvent("dev-109", "Dentist", fixedToday, 15)
        val store = newStore(mutableListOf(open, other))
        store.refreshLocalCalendar()
        store.openEvent("dev-108")

        var replyOk: Boolean? = null
        val verified = deleteRequest(
            "claim-del-6",
            """{"type":"calendar_named","action":"delete","name":"Dentist"}""",
        ) { switched, _, _ -> replyOk = switched }

        assertFalse(CalendarAgentDelete.openAndAwaitConfirmation(store, verified, zone, 5_000L, 5_000L) { true })
        assertEquals(false, replyOk)
        assertEquals("dev-108", store.uiState.value.selectedEventId)
        assertNull(store.uiState.value.pendingDeletion)
    }

    // spec/app/calendar/sharing.md, "An event the owner named with nothing open is the one event Calendar shows under that title, opened before it is changed or deleted"
    @Test
    fun openEventInAnotherMonthOrAlreadyPastIsTheOneDeleted() = runTest {
        for (date in listOf(LocalDate.of(2027, 3, 15), fixedToday.minusDays(3))) {
            val open = phoneEvent("dev-110", "Dentist", date)
            val upcoming = phoneEvent("dev-111", "Dentist", fixedToday.plusDays(1))
            val rows = mutableListOf(open, upcoming)
            val store = newStore(rows)
            store.selectDate(date)
            store.refreshLocalCalendar()
            assertTrue(store.openEvent(open.id))

            val verified = deleteRequest(
                "claim-del-open-$date",
                """{"type":"calendar_named","action":"delete","name":"Dentist"}""",
            ) { _, _, _ -> }
            val job = async(start = CoroutineStart.UNDISPATCHED) {
                CalendarAgentDelete.openAndAwaitConfirmation(store, verified, zone, 5_000L, 5_000L) { true }
            }
            val review = requireNotNull(store.uiState.value.pendingDeletion)
            assertEquals(open, review.event)
            assertEquals(date, store.uiState.value.selectedDate)
            assertTrue(store.confirmDeleteEvent(open.id, review))
            assertTrue(job.await())
            assertEquals(listOf(upcoming), rows)
        }
    }

    @Test
    fun multiDayEventStartingInPriorMonthDeletesWithoutCrossMonthInvalidation() = runTest {
        val firstOfMonth = LocalDate.of(2026, 12, 1)
        val priorMonthStart = LocalDate.of(2026, 11, 30).atTime(10, 0).atZone(zone).toInstant().toEpochMilli()
        val endMs = LocalDate.of(2026, 12, 2).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val multiDay = CalendarEvent(
            id = "dev-201",
            eventId = "dev-201",
            calendarId = "dev-cal-1",
            calendarName = "Phone",
            source = CalendarSource.DEVICE,
            title = "Conference",
            startEpochMs = priorMonthStart,
            endEpochMs = endMs,
            editable = true,
        )
        val phoneCal = CalendarAccount(
            id = "dev-cal-1",
            displayName = "Phone",
            accountName = "owner@device",
            source = CalendarSource.DEVICE,
            writable = true,
            isPrimary = true,
        )
        val rows = mutableListOf(multiDay)
        var readCalls = 0
        val provider = object : CalendarSystemProvider {
            override fun permissionsSnapshot() = CalendarPermissionsSnapshot(readCalendar = true, writeCalendar = true)
            override fun readCalendars() = listOf(phoneCal)
            override fun readEvents(windowStartMs: Long, windowEndMs: Long, calendars: List<CalendarAccount>): List<CalendarEvent> {
                readCalls += 1
                // Return only events whose window covers the requested month; simulate a cross-month reread dropping it if shifted.
                return rows.toList()
            }
            override fun insertEvent(event: CalendarEvent, zone: ZoneId): String? = null
            override suspend fun updateEvent(original: CalendarEvent, event: CalendarEvent, zone: ZoneId): Boolean = false
            override suspend fun inspectDeletion(event: CalendarEvent) =
                if (event in rows) CalendarDeletionReview(event) else null
            override suspend fun deleteReviewed(review: CalendarDeletionReview, scope: CalendarDeleteScope) =
                if (rows.remove(review.event)) CalendarDeleteOutcome.REMOVED else CalendarDeleteOutcome.CONFLICT
        }
        val store = CalendarStore(
            systemProvider = provider,
            remoteSyncClient = NoOpCalendarRemoteSyncClient,
            zoneProvider = { zone },
            todayProvider = { firstOfMonth },
        )
        store.refreshLocalCalendar()
        val readsAfterInitial = readCalls

        var replyOk: Boolean? = null
        var replyJson: String? = null
        val verified = deleteRequest(
            "claim-del-7",
            """{"type":"calendar_named","action":"delete","name":"Conference"}""",
        ) { switched, resultJson, _ ->
            replyOk = switched
            replyJson = resultJson
        }

        val job = async(start = CoroutineStart.UNDISPATCHED) {
            CalendarAgentDelete.openAndAwaitConfirmation(store, verified, zone, 5_000L, 5_000L) { true }
        }
        val review = store.uiState.first { it.pendingDeletion != null }.pendingDeletion!!
        assertEquals("dev-201", review.event.id)
        // Must remain in December (no cross-month selectDate jump to November).
        assertEquals(java.time.YearMonth.of(2026, 12), store.uiState.value.visibleMonth)
        // Only the single refreshForEdit read occurred — no extra cross-month reread from selectDate!
        assertEquals(readsAfterInitial + 1, readCalls)

        assertTrue(store.confirmDeleteEvent("dev-201", review))
        assertTrue(job.await())
        assertEquals(true, replyOk)
        assertEquals("owner-chosen", JSONObject(replyJson!!).getString("basis"))
        assertTrue(store.uiState.value.events.none { it.id == "dev-201" })
    }

    @Test
    fun deleteConfirmationToleratesSlowRemoteSyncAboveFiveSeconds() = runTest {
        val event = phoneEvent("dev-slow", "test event", fixedToday, 17)
        val events = mutableListOf(event)
        val phoneCal = CalendarAccount(
            id = "dev-cal-1",
            displayName = "Phone",
            accountName = "owner@device",
            source = CalendarSource.DEVICE,
            writable = true,
            isPrimary = true,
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
            systemProvider = FakeDeleteSystemProvider(
                perms = CalendarPermissionsSnapshot(readCalendar = true, writeCalendar = true),
                calendars = mutableListOf(phoneCal),
                events = events,
            ),
            remoteSyncClient = slowClient,
            zoneProvider = { zone },
            todayProvider = { fixedToday },
        )
        store.refreshLocalCalendar()

        var replyOk: Boolean? = null
        var replyJson: String? = null
        val payload = """{"type":"calendar_named","action":"delete","name":"test event","date":"2026-12-15"}"""
        val request = AlphaCalendarDelete.parse(payload)!!
        val verified = deleteRequest("claim-del-slow", payload) { switched, resultJson, _ ->
            replyOk = switched
            replyJson = resultJson
        }

        val job = async(start = CoroutineStart.UNDISPATCHED) {
            CalendarAgentDelete.openAndAwaitConfirmation(
                store = store,
                verified = verified,
                zone = zone,
                syncTimeoutMs = CalendarStore.COLD_OPEN_SYNC_TIMEOUT_MS,
            ) { true }
        }
        val review = store.uiState.first { it.pendingDeletion != null }.pendingDeletion!!
        assertEquals(event.id, review.event.id)
        assertTrue(store.confirmDeleteEvent(event.id, review, CalendarDeleteScope.EVENT))

        assertTrue(job.await())
        assertEquals(true, replyOk)
        assertNotNull(request.checkedResult(replyJson))
        assertTrue(events.isEmpty())
    }
}

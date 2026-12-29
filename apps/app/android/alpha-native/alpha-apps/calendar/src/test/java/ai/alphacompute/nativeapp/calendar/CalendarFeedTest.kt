package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.forSession
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotNull
import org.junit.Test

internal fun emptyReminderDays(frame: BrokerRequestFrame): String {
    assertEquals("GET", frame.method)
    assertNull(frame.bodyJson)
    val from = frame.path.substringAfter("?from=").substringBefore('&')
    val until = frame.path.substringAfter("&until=")
    assertEquals(CalendarReminderDays.path(LocalDate.parse(from), LocalDate.parse(until)), frame.path)
    return """{"version":1,"from":"$from","until":"$until","items":[]}"""
}

class CalendarFeedTest {
    private val row = """{"id":"rem_1","title":"Call","dueDate":"2028-02-29","dueMinute":930,
        "completedAtMs":null,"alertMinutes":30,"recurrence":"daily","revision":3,"snoozedUntilMs":1835438400000,
        "history":[{"dueAtMs":1835352000000,"completedAtMs":1835352600000,"skippedDates":0}]}"""
    private fun page(rows: String) = """{"version":1,"from":"2028-02-01","until":"2028-05-01","items":[$rows]}"""

    // spec/app/calendar/index.md, "Calendar shows the reminders it is told of for the day it shows, among that day's events"
    @Test fun calendarReadsCivilReminderDaysWithoutACloudConnection() = runTest {
        val zone = ZoneId.of("Asia/Kathmandu")
        val start = LocalDate.of(2028, 2, 1).atStartOfDay(zone).toInstant().toEpochMilli()
        val end = LocalDate.of(2028, 5, 1).atStartOfDay(zone).toInstant().toEpochMilli()
        var code = 200
        var body = page(row)
        val queries = mutableListOf<String>()
        val probe = Agent(reply = {
            if (!it.path.startsWith(CalendarRemoteRoutes.REMINDER_DAYS)) null else {
                assertEquals("GET", it.method)
                assertNull(it.bodyJson)
                queries += it.path
                BrokerResponseFrame(it.callId, code, body)
            }
        }, isConnected = true)
        val client = BinderCalendarRemoteSyncClient(probe, NoOpCloudBrokerProbe)
        val data = client.fetchRemoteSnapshot(start, end, zone)
        assertEquals(listOf("/api/alpha/calendar/reminder-days?from=2028-02-01&until=2028-05-01"), queries)
        assertFalse(data.remindersIncomplete)
        val reminder = data.reminders.single()
        assertEquals(LocalDate.of(2028, 2, 29), reminder.dueDate)
        assertEquals(930, reminder.dueMinute)
        assertEquals(1835438400000L, reminder.snoozedUntilMs)
        assertEquals(1835352600000L, reminder.history.single().completedAtMs)
        assertFalse(data.cloudConnected)
        body = page("")
        val empty = client.fetchRemoteSnapshot(start, end, zone)
        assertTrue(empty.reminders.isEmpty())
        assertFalse(empty.remindersIncomplete)
        code = 206
        val partial = client.fetchRemoteSnapshot(start, end, zone)
        assertTrue(partial.remindersIncomplete)
        assertTrue(partial.reminders.isEmpty())
        code = 413
        assertTrue(client.fetchRemoteSnapshot(start, end, zone).remindersIncomplete)
        code = 200
        body = page("$row,$row")
        val bad = client.fetchRemoteSnapshot(start, end, zone)
        assertTrue(bad.reminders.isEmpty())
        assertTrue(bad.remindersIncomplete)
    }

    // spec/app/calendar/index.md, "A day is empty only when every source it may read answered whole with nothing, no calendar is hidden, and there are no reminders"
    @Test fun partialOrDifferentReminderPagesCannotProveAnEmptyDay() {
        val from = LocalDate.of(2028, 2, 1)
        val until = from.plusMonths(3)
        val good = page(row)
        for (bad in listOf(
            "{}", good.replace("2028-02-01", "2028-01-31"), good.replace("2028-02-29", "2028-05-01"),
            good.replace("2028-02-29", "2028-02-31"), good.replace("930", "1440"), good.replace("930", "\"930\""),
            good.replace("daily", "unknown"), good.replace("930", "930.3"), good.replace("930", "930,\"notes\":1"),
            good.replace("\"revision\":3", "\"revision\":0"), good.replace("1835352000000", "-1"),
            good.replace("\"version\":1", "\"version\":2"), good.replace("Call", " "), page("$row,null"),
            page(List(257) { row.replace("rem_1", "rem_$it") }.joinToString(",")),
        )) assertNull(CalendarReminderDays.read(bad, from, until))
        assertNull(CalendarReminderDays.path(from, from))
        assertNull(CalendarReminderDays.path(from, from.plusDays(93)))
        assertNotNull(CalendarReminderDays.path(from, from.plusDays(92)))
    }

    private val one = """{"accounts":[{"grantId":"one","email":"one@example.org"}]}"""
    private val two = """{"accounts":[{"grantId":"one","email":"one@example.org"},{"grantId":"two"}]}"""
    private val sameEvent = """{"calendarId":"primary","events":[{
        "id":"same","title":"Review","startAt":"2026-12-08T16:00:00Z","endAt":"2026-12-08T16:30:00Z"
    }]}"""

    private class Agent(
        private val reply: (BrokerRequestFrame) -> BrokerResponseFrame? = { null },
        override val isConnected: Boolean = false,
    ) : BinderBrokerProbe {
        override val ownerSession = MutableStateFlow<ResidentSession?>(null)
        override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit) = false
        override fun unbind() = Unit
        override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long) = reply(frame)
    }

    private class Cloud(
        var accounts: String,
        val reply: (String) -> Pair<Int, String>,
    ) : CloudBrokerProbe {
        var accountStatus = 200
        override var isConnected = true
        override fun connect() = Unit
        override fun disconnect() = Unit
        override suspend fun request(frame: CloudRequestFrame, timeoutMs: Long): CloudResponseFrame {
            val (code, body) = when (frame.path) {
                CalendarRemoteRoutes.CLOUD_GOOGLE_ACCOUNTS -> accountStatus to accounts
                CalendarRemoteRoutes.CLOUD_GOOGLE_STATUS -> 200 to """{"connected":true,"grantId":"stored"}"""
                CalendarRemoteRoutes.CLOUD_GOOGLE_CALENDAR_FEED -> reply(JSONObject(frame.queryJson).getString("grantId"))
                else -> error("unexpected route")
            }
            return CloudResponseFrame(frame.callId, code, body)
        }
    }

    @Test
    fun onlyACompleteCurrentFeedCanReportSyncedOrNoEvents() = runTest {
        var response = 200 to """{"events":[]}"""
        val cloud = Cloud(one) { response }
        val disconnected = CalendarStore(remoteSyncClient = BinderCalendarRemoteSyncClient(Agent(), cloud))
        disconnected.syncRemoteSources()
        assertTrue(disconnected.uiState.value.syncStatus.remindersIncomplete)
        assertNull(disconnected.uiState.value.syncStatus.lastSyncedLabel)
        assertFalse(CalendarContextBuilder.fromState(disconnected.uiState.value).summary.contains("No events"))
        val agent = Agent(reply = { frame ->
            val reply = when {
                frame.path.startsWith(CalendarRemoteRoutes.REMINDER_DAYS) -> emptyReminderDays(frame)
                frame.path.startsWith(CalendarRemoteRoutes.AGENT_CALENDAR_FEED) -> """{"state":"complete","events":[]}"""
                frame.path == CalendarRemoteRoutes.AGENT_CALENDAR_LIST -> """{"calendars":[]}"""
                else -> error("unexpected route")
            }
            BrokerResponseFrame(frame.callId, 200, reply)
        }, isConnected = true)
        val store = CalendarStore(remoteSyncClient = BinderCalendarRemoteSyncClient(agent, cloud))
        store.syncRemoteSources()
        assertEquals("Synced", store.uiState.value.syncStatus.lastSyncedLabel)
        for (bad in listOf(
            503 to "{}",
            202 to """{"events":[]}""",
            200 to """{"error":"unavailable","events":[]}""",
            200 to "{}",
            200 to """{"state":"unavailable","events":[]}""",
            200 to """{"events":[{"id":"broken"}]}""",
            200 to """{"calendarId":"wrong","events":[]}""",
            200 to """{"grantId":"other","events":[]}""",
        )) {
            response = bad
            store.syncRemoteSources()
            val state = store.uiState.value
            assertTrue(state.syncStatus.incomplete)
            assertFalse(state.syncStatus.cloudConnected)
            assertNull(state.syncStatus.lastSyncedLabel)
            assertNull(state.syncStatus.cloudAccountEmail)
            assertFalse(CalendarContextBuilder.fromState(state).summary.contains("No events"))
        }
        response = 200 to sameEvent
        store.syncRemoteSources()
        assertEquals("Synced", store.uiState.value.syncStatus.lastSyncedLabel)
        assertNull(store.uiState.value.syncStatus.readNotice)
        assertEquals("Review", store.uiState.value.events.single().title)

        cloud.isConnected = false
        store.syncRemoteSources()
        assertTrue(store.uiState.value.syncStatus.incomplete)
        assertNull(store.uiState.value.syncStatus.lastSyncedLabel)

        store.setRemoteClient(BinderCalendarRemoteSyncClient(agent))
        store.syncRemoteSources()
        val local = store.uiState.value
        assertTrue(local.syncStatus.agentConnected)
        assertFalse(local.syncStatus.cloudConnected)
        assertNull(local.syncStatus.readNotice)
        assertTrue(local.events.isEmpty())
        suspend fun refreshed() = store.refreshForEdit(store.today(), store.currentZone()) { true }
        assertNull(refreshed())
        val status = JSONObject().put("state", "running").put("ownerScope", "a".repeat(64)).put("epoch", 3)
        val session = requireNotNull(ResidentSession.read(status.put("calendarDeviceOnly", true).toString()))
        agent.ownerSession.value = session
        store.setRemoteClient(BinderCalendarRemoteSyncClient(agent.forSession(session)))
        assertNotNull(refreshed())
        agent.ownerSession.value = ResidentSession.read(status.put("calendarDeviceOnly", false).toString(), session)
        assertNull(refreshed())
    }

    // spec/app/calendar/index.md, "A read the phone cut short, or Google gave only in part, is shown as limited, never as complete"
    @Test
    fun partialTransportPreservesRowsButCannotProveAnEmptyWindowOrAuthorizeAnEdit() = runTest {
        var feedCode = 206
        var listCode = 200
        val calendars = """{"calendars":[${CalendarReceipts.calendar()}]}"""
        var listBody = calendars
        val agent = Agent(reply = { frame ->
            val (code, body) = when {
                frame.path.startsWith(CalendarRemoteRoutes.REMINDER_DAYS) -> 200 to emptyReminderDays(frame)
                frame.path.startsWith(CalendarRemoteRoutes.AGENT_CALENDAR_FEED) ->
                    feedCode to """{"state":"complete","events":[${CalendarReceipts.original()}]}"""
                frame.path == CalendarRemoteRoutes.AGENT_CALENDAR_LIST -> listCode to listBody
                else -> error("Unexpected read")
            }
            BrokerResponseFrame(frame.callId, code, body)
        }, isConnected = true)
        var cloudReply = 200 to sameEvent
        val client = BinderCalendarRemoteSyncClient(agent, Cloud(one) { cloudReply })
        suspend fun read() = client.fetchRemoteSnapshot(0L, 1L, ZoneOffset.UTC)
        val limited = read()
        assertTrue(limited.incomplete)
        assertEquals(setOf("same", "g-ev-1"), limited.events.map { it.eventId }.toSet())
        assertFalse(limited.events.any { it.canWriteRemote })
        feedCode = 200
        cloudReply = 206 to """{"events":[]}"""
        assertTrue(read().incomplete)
        cloudReply = 206 to sameEvent
        val partialCloud = read()
        assertTrue(partialCloud.incomplete)
        assertTrue(partialCloud.events.any { it.eventId == "same" })
        cloudReply = 200 to sameEvent
        listCode = 206
        assertFalse(read().events.any { it.canWriteRemote })
        listCode = 200
        listBody = JSONObject(calendars).put("error", "unavailable").toString()
        val stale = read()
        assertTrue(stale.incomplete)
        assertFalse(stale.calendars.any { it.writable })
        assertFalse(stale.events.any { it.canWriteRemote })
        listBody = calendars
        val complete = read()
        assertFalse(complete.incomplete)
        assertTrue(complete.events.single { it.eventId == "g-ev-1" }.canWriteRemote)
    }

    // spec/app/calendar/index.md, "Only the newest answer for each source is shown, and only while it may still be read"
    @Test
    fun contradictoryAccountEvidenceNeverStartsAFeedRead() = runTest {
        val queried = mutableListOf<String>()
        val cloud = Cloud(one) {
            queried += it
            200 to sameEvent
        }
        val client = BinderCalendarRemoteSyncClient(Agent(), cloud)
        for (body in listOf(
            JSONObject(one).put("error", "expired").toString(),
            JSONObject(one).put("truncated", true).toString(),
            """[{"grantId":"one","error":"revoked"}]""",
        )) {
            cloud.accounts = body
            val result = client.fetchRemoteSnapshot(0L, 1L, ZoneOffset.UTC)
            assertTrue(result.incomplete)
            assertTrue(result.events.isEmpty())
            assertTrue(queried.isEmpty())
        }
        cloud.accounts = """{"data":[{"grantId":"one"}],"error":null}"""
        cloud.accountStatus = 206
        assertTrue(client.fetchRemoteSnapshot(0L, 1L, ZoneOffset.UTC).incomplete)
        assertTrue(queried.isEmpty())
        cloud.accountStatus = 200
        assertTrue(client.fetchRemoteSnapshot(0L, 1L, ZoneOffset.UTC).cloudConnected)
        cloud.accountStatus = 404
        assertTrue(client.fetchRemoteSnapshot(0L, 1L, ZoneOffset.UTC).cloudConnected)
        assertEquals(listOf("one", "stored"), queried)
    }

    @Test
    fun successfulAccountsRemainVisibleWhenAnotherFailedAndEmailsAreNeverBorrowed() = runTest {
        val cloud = Cloud(two) { if (it == "one") 503 to "{}" else 200 to sameEvent }
        val store = CalendarStore(remoteSyncClient = BinderCalendarRemoteSyncClient(Agent(), cloud))
        store.syncRemoteSources()
        val state = store.uiState.value
        assertTrue(state.syncStatus.incomplete)
        assertNull(state.syncStatus.lastSyncedLabel)
        assertNull(state.syncStatus.cloudAccountEmail)
        assertEquals("Google Calendar", state.events.single().calendarName)
        assertEquals("two", state.events.single().grantId)
        assertEquals("two", state.calendars.single().grantId)
    }

    @Test
    fun truncatedOrPagedResultsDoNotClaimACompleteSchedule() = runTest {
        for (marker in listOf(""""state":"partial"""", """"truncated":true""", """"nextPageToken":"after"""")) {
            val cloud = Cloud(one) { 200 to """{$marker,"events":[]}""" }
            val result = BinderCalendarRemoteSyncClient(Agent(), cloud).fetchRemoteSnapshot(0L, 1L, ZoneOffset.UTC)
            assertTrue(marker, result.incomplete)
        }
    }

    @Test
    fun identicalTimesTitlesAndExternalIdsCannotCollapseDifferentAccountsOrRetargetAnOpenEvent() = runTest {
        val cloud = Cloud(two) { 200 to sameEvent }
        val store = CalendarStore(remoteSyncClient = BinderCalendarRemoteSyncClient(Agent(), cloud))
        store.syncRemoteSources()
        val events = store.uiState.value.events
        assertEquals(2, events.size)
        assertEquals(2, events.map { it.id }.distinct().size)
        assertFalse(store.openEvent("same"))
        assertTrue(store.openEvent(events.first { it.grantId == "two" }.id))
        assertEquals("Google Calendar", store.uiState.value.selectedEvent?.calendarName)
        cloud.accounts = one
        store.syncRemoteSources()
        assertNull(store.uiState.value.selectedEvent)
        assertEquals("one", store.uiState.value.events.single().grantId)
    }

    @Test
    fun cancellationStopsBeforeAnotherAccountOrAgentRequestAndClearsBusyState() = runTest {
        val requested = mutableListOf<String>()
        val cloud = Cloud(two) {
            requested += it
            throw CancellationException("closed")
        }
        val store = CalendarStore(remoteSyncClient = BinderCalendarRemoteSyncClient(Agent(), cloud))
        assertTrue(runCatching { store.syncRemoteSources() }.exceptionOrNull() is CancellationException)
        assertEquals(listOf("one"), requested)
        assertFalse(store.uiState.value.syncStatus.isSyncing)
        val agent = Agent({
            requested += it.method
            throw CancellationException("closed")
        }, isConnected = true)
        val client = BinderCalendarRemoteSyncClient(agent, cloud)
        val error = runCatching { client.fetchRemoteSnapshot(0, 1, ZoneOffset.UTC) }.exceptionOrNull()
        assertTrue(error is CancellationException)
        assertEquals(listOf("one", "GET"), requested)
    }

    @Test
    fun providerVersionCannotBeBorrowedFromAnotherGrantForDelete() = runTest {
        val requests = mutableListOf<String>()
        val agent = Agent({
            requests += it.method
            BrokerResponseFrame(it.callId, 200, """{"events":[{
                "id":"same","provider":"google","calendarId":"primary","grantId":"other",
                "startAt":"2026-12-08T16:00:00Z","metadata":{"etag":"other-version"}
            }]}""")
        }, isConnected = true)
        val target = CalendarSyncJsonParser.parseGoogleCloudEvents(sameEvent, null, "one").single()
        assertFalse(BinderCalendarRemoteSyncClient(agent).deleteAgentEvent(target))
        assertTrue(requests.isEmpty())
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun fetchRemoteSnapshotRunsIndependentAgentAndCloudRequestsConcurrently() = runTest {
        val zone = ZoneOffset.UTC
        val start = LocalDate.of(2026, 12, 1).atStartOfDay(zone).toInstant().toEpochMilli()
        val end = LocalDate.of(2027, 2, 1).atStartOfDay(zone).toInstant().toEpochMilli()
        val agent = object : BinderBrokerProbe {
            override val isConnected: Boolean = true
            override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit) = true
            override fun unbind() = Unit
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                return when {
                    frame.path.startsWith(CalendarRemoteRoutes.REMINDER_DAYS) -> {
                        delay(50L)
                        BrokerResponseFrame(frame.callId, 200, emptyReminderDays(frame))
                    }
                    frame.path.startsWith(CalendarRemoteRoutes.AGENT_CALENDAR_FEED) -> {
                        delay(3_200L)
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"state":"complete","events":[{"id":"a1","title":"Agent Sync","startAt":"2026-12-15T17:00:00Z","endAt":"2026-12-15T18:00:00Z"}]}""",
                        )
                    }
                    frame.path == CalendarRemoteRoutes.AGENT_CALENDAR_LIST -> {
                        delay(2_200L)
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"calendars":[{"id":"agent-primary","summary":"Eliza Calendar","provider":"eliza"}]}""",
                        )
                    }
                    else -> error("unexpected agent route ${frame.path}")
                }
            }
        }
        val cloud = object : CloudBrokerProbe {
            override val isConnected: Boolean = true
            override fun connect() = Unit
            override fun disconnect() = Unit
            override suspend fun request(frame: CloudRequestFrame, timeoutMs: Long): CloudResponseFrame {
                return when (frame.path) {
                    CalendarRemoteRoutes.CLOUD_GOOGLE_ACCOUNTS -> {
                        delay(1_000L)
                        CloudResponseFrame(frame.callId, 200, one)
                    }
                    CalendarRemoteRoutes.CLOUD_GOOGLE_CALENDAR_FEED -> {
                        delay(1_500L)
                        CloudResponseFrame(frame.callId, 200, sameEvent)
                    }
                    else -> error("unexpected cloud route ${frame.path}")
                }
            }
        }

        val startTime = currentTime
        val snapshot = BinderCalendarRemoteSyncClient(agent, cloud).fetchRemoteSnapshot(start, end, zone)
        val elapsedMs = currentTime - startTime

        assertTrue("Expected concurrent remote sync (<4s virtual), took ${elapsedMs}ms", elapsedMs < 4_000L)
        assertTrue(snapshot.agentConnected)
        assertTrue(snapshot.cloudConnected)
        assertTrue(snapshot.sourcesChecked)
        assertFalse(snapshot.incomplete)
        assertFalse(snapshot.remindersIncomplete)
        assertEquals(2, snapshot.events.size)
        assertEquals(2, snapshot.calendars.size)
    }
}

package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarFeedTest {
    private val one = """{"accounts":[{"grantId":"one","email":"one@example.org"}]}"""
    private val two = """{"accounts":[{"grantId":"one","email":"one@example.org"},{"grantId":"two"}]}"""
    private val sameEvent = """{"calendarId":"primary","events":[{
        "id":"same","title":"Review","startAt":"2026-12-08T16:00:00Z","endAt":"2026-12-08T16:30:00Z"
    }]}"""

    private class Agent(
        private val reply: (BrokerRequestFrame) -> BrokerResponseFrame? = { null },
        override val isConnected: Boolean = false,
    ) : BinderBrokerProbe {
        override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit) = false
        override fun unbind() = Unit
        override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long) = reply(frame)
    }

    private class Cloud(
        var accounts: String,
        val reply: (String) -> Pair<Int, String>,
    ) : CloudBrokerProbe {
        override val isConnected = true
        override fun connect() = Unit
        override fun disconnect() = Unit
        override suspend fun request(frame: CloudRequestFrame, timeoutMs: Long): CloudResponseFrame {
            val (code, body) = when (frame.path) {
                CalendarRemoteRoutes.CLOUD_GOOGLE_ACCOUNTS -> 200 to accounts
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
        val store = CalendarStore(remoteSyncClient = BinderCalendarRemoteSyncClient(Agent(), cloud))
        store.syncRemoteSources()
        assertEquals("Synced", store.uiState.value.syncStatus.lastSyncedLabel)
        for (bad in listOf(
            503 to "{}",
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
        assertEquals(listOf("GET"), requests)
    }
}

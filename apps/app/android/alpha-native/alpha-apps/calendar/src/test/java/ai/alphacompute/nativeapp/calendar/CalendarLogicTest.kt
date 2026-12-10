package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarLogicTest {

    private val utc: ZoneId = ZoneOffset.UTC
    private val fixedToday: LocalDate = LocalDate.of(2026, 12, 8)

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
        override fun readEvents(windowStartMs: Long, windowEndMs: Long): List<CalendarEvent>? {
            return if (perms.readCalendar) events.toList() else null
        }

        override fun insertEvent(event: CalendarEvent, zone: ZoneId): String? {
            if (!perms.writeCalendar) return null
            val assigned = (nextId++).toString()
            events += event.copy(id = "dev-$assigned", eventId = assigned)
            return assigned
        }

        override fun updateEvent(event: CalendarEvent, zone: ZoneId): Boolean {
            if (!perms.writeCalendar) return false
            val idx = events.indexOfFirst { it.id == event.id || it.eventId == event.eventId }
            if (idx < 0) return false
            events[idx] = event
            return true
        }

        override fun deleteEvent(eventId: String): Boolean {
            if (!perms.writeCalendar) return false
            val removed = events.removeAll { it.eventId == eventId || it.id == "dev-$eventId" }
            if (removed) deletedIds += eventId
            return removed
        }
    }

    private class CountingDayBroadcaster : DayWidgetBroadcaster {
        var count = 0
        override fun notifyDayChanged() {
            count += 1
        }
    }

    @Test
    fun startsEmptyWithoutFakeEventsWhenPermissionMissingOrProviderEmpty() {
        val ungranted = CalendarStore(
            systemProvider = NoOpCalendarSystemProvider(),
            zoneProvider = { utc },
            todayProvider = { fixedToday },
        )
        ungranted.refreshLocalCalendar()
        assertTrue(ungranted.uiState.value.events.isEmpty())
        assertEquals(CalendarDataSource.PERMISSION_REQUIRED, ungranted.uiState.value.dataSource)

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
        val grid = CalendarDateMath.buildMonthGrid(month)
        assertEquals(42, grid.size)
        assertEquals(LocalDate.of(2026, 11, 29), grid.first())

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
        assertTrue(CalendarDateMath.eventsOnDate(events, LocalDate.of(2026, 12, 9), utc).isEmpty())
        assertEquals(setOf(LocalDate.of(2026, 12, 8)), CalendarDateMath.datesWithEventsInMonth(events, month, utc))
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
        assertTrue(store.updateDraftField(createVisit, CalendarDraftField.TITLE, "Kernel Sync"))
        assertTrue(store.updateDraftField(createVisit, CalendarDraftField.LOCATION, "Room 4B"))
        assertTrue(store.updateDraftField(createVisit, CalendarDraftField.NOTES, "Review boot timing"))
        val created = requireNotNull(store.saveDraft(createVisit))
        assertEquals("Kernel Sync", created.title)
        assertEquals(1, broadcaster.count)
        assertEquals(1, store.uiState.value.events.size)

        val editVisit = requireNotNull(store.openEditEventDraft(created.id))
        assertTrue(store.updateDraftField(editVisit, CalendarDraftField.TITLE, "Kernel Sync v2"))
        assertTrue(store.adjustDraftDuration(editVisit, 30))
        val updated = requireNotNull(store.saveDraft(editVisit))
        assertEquals("Kernel Sync v2", updated.title)
        assertEquals(2, broadcaster.count)

        assertTrue(store.requestDeleteEvent(updated.id))
        assertTrue(store.confirmDeleteEvent(updated.id))
        assertTrue(store.uiState.value.events.isEmpty())
        assertEquals(3, broadcaster.count)
        assertEquals(listOf(created.eventId), provider.deletedIds)
    }

    @Test
    fun binderRemoteSyncParsesLifeOpsAndGoogleCloudFeedsAndMergesWithoutDuplicates() = runTest {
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
                        bodyJson = """{"state":"complete","events":[{"id":"ag-1","calendarId":"eliza","calendarSummary":"Alpha Agent","provider":"eliza","title":"Agent Standup","location":"HQ","description":"Daily sync","startAt":"2026-12-08T16:00:00Z","endAt":"2026-12-08T16:30:00Z","isAllDay":false}]}""",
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
                            """{"items":[{"id":"g-99","summary":"Board Call","start":{"dateTime":"2026-12-08T18:00:00Z"},"end":{"dateTime":"2026-12-08T19:00:00Z"}},{"id":"g-dup","summary":"Agent Standup","start":{"dateTime":"2026-12-08T16:00:00Z"},"end":{"dateTime":"2026-12-08T16:30:00Z"}}]}""",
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
        val actions = ScreenActions<Any, CalendarUiState> { store.calendarScreenSurface(it) }
        val offer = requireNotNull(actions.offer(caller, store.uiState.value))
        assertEquals("calendar-month", offer.layer)
        val agendaBtn = offer.targets.single { it.label == CalendarViewMode.AGENDA.label }.id
        assertEquals(true, actions.perform(caller, store.uiState.value, agendaBtn, ScreenInput.Press))
        assertEquals(CalendarViewMode.AGENDA, store.uiState.value.viewMode)

        val newOffer = requireNotNull(actions.offer(caller, store.uiState.value))
        val newBtn = newOffer.targets.single { it.label == NEW_EVENT_LABEL }.id
        assertEquals(true, actions.perform(caller, store.uiState.value, newBtn, ScreenInput.Press))
        assertNotNull(store.uiState.value.draft)

        val draftOffer = requireNotNull(actions.offer(caller, store.uiState.value))
        val titleField = draftOffer.targets.single { it.label == CalendarDraftField.TITLE.label }.id
        assertEquals(true, actions.perform(caller, store.uiState.value, titleField, ScreenInput.Fill("Dentist")))
        assertEquals("Dentist", store.uiState.value.draft?.title)

        val cancelOffer = requireNotNull(actions.offer(caller, store.uiState.value))
        val cancelBtn = cancelOffer.targets.single { it.label == CANCEL_EVENT_DRAFT_LABEL }.id
        assertEquals(true, actions.perform(caller, store.uiState.value, cancelBtn, ScreenInput.Press))
        assertNull(store.uiState.value.draft)

        val replies = mutableListOf<Pair<Boolean, String?>>()
        val openDay = VerifiedAgentOpen(
            uri = "alpha://calendar/day?date=2026-12-15",
            claimId = "cal-1",
            ticket = 1,
            nonce = "nc-1",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies += switched to err },
        )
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
                RawCalendarInstanceRow(1L, 10L, 1L, "Sprint Kickoff", "Agenda", "Room A", day1Start, day1Start + 3_600_000L, false, null),
                RawCalendarInstanceRow(2L, 11L, 2L, "", null, null, day2Start, day2Start, false, "FREQ=YEARLY"),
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
    fun lifeOpsGoogleAndAgentEditAndDeleteSendExpectedProviderVersionNotesAndCancellationMode() = runTest {
        val requests = mutableListOf<BrokerRequestFrame>()
        var failNextDelete = false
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
                        bodyJson = """{"state":"complete","events":[{"id":"g-ev-1","calendarId":"primary","calendarSummary":"Primary Google","provider":"google","grantId":"grant-42","title":"Product Sync","location":"Conf A","description":"Initial notes","startAt":"2026-12-08T15:00:00Z","endAt":"2026-12-08T16:00:00Z","isAllDay":false,"updatedAt":"2026-12-08T10:00:00Z","metadata":{"etag":"etag-g-1"},"organizer":{"self":true}},{"id":"g-inv-2","calendarId":"primary","calendarSummary":"Primary Google","provider":"google","grantId":"grant-42","title":"Vendor Demo","location":"","description":"","startAt":"2026-12-08T17:00:00Z","endAt":"2026-12-08T18:00:00Z","isAllDay":false,"updatedAt":"2026-12-08T11:00:00Z","metadata":{},"organizer":{"email":"host@vendor.example","self":false}}]}""",
                    )
                    frame.method == "GET" && frame.path.startsWith(CalendarRemoteRoutes.AGENT_CALENDAR_LIST) -> BrokerResponseFrame(
                        callId = frame.callId,
                        status = 200,
                        bodyJson = """{"calendars":[{"id":"primary","summary":"Primary Google","provider":"google","grantId":"grant-42","primary":true}]}""",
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
                            bodyJson = """{"event":{"id":"g-ev-1","calendarId":"primary","calendarSummary":"Primary Google","provider":"google","grantId":"grant-42","title":"Product Sync v2","location":"Conf A","description":"Updated agenda notes","startAt":"2026-12-08T15:00:00Z","endAt":"2026-12-08T16:00:00Z","isAllDay":false,"updatedAt":"2026-12-08T12:00:00Z","metadata":{"etag":"etag-g-2"}}}""",
                        )
                    }
                    frame.method == "DELETE" && frame.path.startsWith("${CalendarRemoteRoutes.AGENT_CALENDAR_EVENTS}/") -> {
                        if (failNextDelete) {
                            BrokerResponseFrame(frame.callId, 409, """{"code":"CALENDAR_TARGET_CHANGED"}""")
                        } else {
                            BrokerResponseFrame(frame.callId, 200, """{"deleted":true}""")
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
        assertTrue(googleEvent.backedByLifeOps)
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

        failNextDelete = true
        assertFalse(store.confirmDeleteEvent(updated.id))
        assertTrue(store.uiState.value.events.any { it.id == updated.id })

        failNextDelete = false
        assertTrue(store.confirmDeleteEvent(updated.id))
        assertFalse(store.uiState.value.events.any { it.id == updated.id })
        val deleteOwnReq = requests.last { it.method == "DELETE" }
        assertTrue(deleteOwnReq.path.contains("expectedProviderVersion=etag-g-2"))
        assertTrue(deleteOwnReq.path.contains("cancellationMode=organizer_cancel"))
        assertTrue(deleteOwnReq.path.contains("idempotencyKey="))
        assertTrue(deleteOwnReq.path.contains("calendarId=primary"))
        assertTrue(deleteOwnReq.path.contains("grantId=grant-42"))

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
}

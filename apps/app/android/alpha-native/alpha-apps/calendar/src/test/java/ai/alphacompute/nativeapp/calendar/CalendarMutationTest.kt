package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

internal object CalendarReceipts {
    private fun source() = JSONObject("""{
        "calendarId":"primary","provider":"google","side":"owner",
        "connectorAccountId":"owner-1","grantId":"grant-42"
    }""")

    fun calendar() = source().put("summary", "Primary Google").put("accessRole", "owner").put("primary", true)

    fun original() = source()
        .put("id", "g-ev-1").put("calendarSummary", "Primary Google")
        .put("title", "Product Sync").put("location", "Conf A").put("description", "Initial notes")
        .put("conferenceLink", "https://meet.google.com/team")
        .put("startAt", "2026-12-08T15:00:00Z").put("endAt", "2026-12-08T16:00:00Z").put("isAllDay", false)
        .put("updatedAt", "2026-12-08T10:00:00Z").put("metadata", JSONObject().put("etag", "etag-g-1"))
        .put("organizer", JSONObject().put("self", true))

    fun updated() = original().put("title", "Product Sync v2").put("description", "Updated agenda notes")
        .put("metadata", JSONObject().put("etag", "etag-g-2")).put("updatedAt", "2026-12-08T12:00:00Z")

    fun invited(answer: String = "needsAction") = source()
        .put("id", "g-inv-2").put("calendarSummary", "Primary Google")
        .put("title", "Vendor Demo").put("location", "").put("description", "")
        .put("startAt", "2026-12-08T17:00:00Z").put("endAt", "2026-12-08T18:00:00Z").put("isAllDay", false)
        .put("updatedAt", if (answer == "declined") "2026-12-08T12:00:00Z" else "2026-12-08T11:00:00Z")
        .put("organizer", JSONObject().put("self", false))
        .put("attendees", org.json.JSONArray().put(JSONObject().put("self", true).put("responseStatus", answer)))

    fun checked(operation: String, before: JSONObject?, after: JSONObject?): JSONObject {
        val row = requireNotNull(after ?: before)
        val revision = row.optJSONObject("metadata")?.getString("etag") ?: row.getString("updatedAt")
        val receipt = JSONObject().put("operation", operation).put("eventId", row.getString("id"))
            .put("source", source()).put("event", after ?: JSONObject.NULL).put("target", before ?: JSONObject.NULL)
            .put("providerVersion", if (after == null) "deleted:$revision" else revision)
            .put("acceptedAt", "2026-12-08T12:00:00Z")
        val response = JSONObject().put("event", row).put("receipt", receipt)
        if (after == null) response.put("deleted", true)
        return response
    }
}

class CalendarMutationTest {
    private class Agent(
        val row: JSONObject = CalendarReceipts.original(),
        val handler: (BrokerRequestFrame) -> BrokerResponseFrame?,
    ) : BinderBrokerProbe {
        override val isConnected = true
        override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit) = true
        override fun unbind() = Unit
        override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame? {
            val reply = when {
                frame.path.startsWith(CalendarRemoteRoutes.REMINDER_DAYS) -> emptyReminderDays(frame)
                frame.path.startsWith(CalendarRemoteRoutes.AGENT_CALENDAR_FEED) ->
                    """{"state":"complete","events":[$row]}"""
                frame.path == CalendarRemoteRoutes.AGENT_CALENDAR_LIST ->
                    """{"calendars":[${CalendarReceipts.calendar()}]}"""
                else -> return handler(frame)
            }
            return BrokerResponseFrame(frame.callId, 200, reply)
        }
    }

    private suspend fun store(agent: Agent) = CalendarStore(
        systemProvider = object : CalendarSystemProvider by NoOpCalendarSystemProvider() {
            override fun permissionsSnapshot() = CalendarPermissionsSnapshot(true, true)
            override fun readCalendars() = listOf(CalendarAccount("device", "Phone", "local", CalendarSource.DEVICE, true))
        },
        remoteSyncClient = BinderCalendarRemoteSyncClient(agent),
        zoneProvider = { ZoneOffset.UTC },
        todayProvider = { LocalDate.of(2026, 12, 8) },
    ).also { it.syncRemoteSources() }

    private fun CalendarStore.createVisit() = openNewEventDraft(
        startHour = 15, endHour = 16, prefillTitle = "Product Sync",
        prefillLocation = "Conf A", prefillDescription = "Initial notes",
    )

    @Test
    fun ambiguousCreateKeepsTheDraftAndReplaysTheSameLedgerRequest() = runTest {
        val keys = mutableListOf<String>()
        val store = store(Agent { request ->
            keys += JSONObject(requireNotNull(request.bodyJson)).getString("idempotencyKey")
            if (keys.size == 1) null else {
                val event = CalendarReceipts.original().put("id", "created")
                BrokerResponseFrame(request.callId, 200, CalendarReceipts.checked("schedule_event", null, event).toString())
            }
        })
        val visit = store.createVisit()
        assertNull(store.saveDraft(visit))
        assertTrue(store.uiState.value.draft?.errorMessage?.contains("confirm") == true)
        assertEquals("created", store.saveDraft(visit)?.eventId)
        assertEquals(2, keys.size)
        assertEquals(1, keys.distinct().size)
        assertNull(store.uiState.value.draft)
        assertNull(store.saveDraft(visit))
        assertEquals(2, keys.size)
        val fresh = store.createVisit()
        store.saveDraft(fresh)
        assertNotEquals(keys.first(), keys.last())
    }

    // spec/app/calendar/writing.md, "An existing event whose timing cannot be shown as a wall-clock span keeps its original time"
    @Test
    fun anUntitledZeroLengthEventTheAgentRefusesIsNeverStretchedAndKeepsItsDraft() = runTest {
        val row = CalendarReceipts.original().put("title", "").put("endAt", "2026-12-08T15:00:00Z")
        val sent = mutableListOf<JSONObject>()
        val store = store(Agent(row) { request ->
            sent += JSONObject(requireNotNull(request.bodyJson))
            BrokerResponseFrame(request.callId, 400, """{"code":"CALENDAR_FIELDS_INVALID","error":"The event needs a title and a start before its end."}""")
        })
        val event = store.uiState.value.events.single()
        val visit = requireNotNull(store.openEditEventDraft(event.id))
        assertTrue(store.updateDraftField(visit, CalendarDraftField.LOCATION, "Conf B"))
        assertNull(store.saveDraft(visit))
        assertTrue(sent.isEmpty())
        assertTrue(store.updateDraftField(visit, CalendarDraftField.TITLE, "Check in"))
        assertNull(store.saveDraft(visit))
        assertEquals(row.getString("startAt"), sent.single().getString("endAt"))
        assertEquals(event, store.uiState.value.events.single())
        val kept = requireNotNull(store.uiState.value.draft)
        assertEquals(listOf("Check in", "Conf B", null), listOf(kept.title, kept.location, kept.unconfirmedKey))
        assertTrue(kept.errorMessage != null && kept.canSave)
    }

    @Test
    fun changedRetryAfterInterruptedCreateCannotSendADifferentRequest() = runTest {
        var saves = 0
        val store = store(Agent {
            saves++
            throw CancellationException("rotation")
        })
        val visit = store.createVisit()
        assertTrue(runCatching { store.saveDraft(visit) }.exceptionOrNull() is CancellationException)
        val device = store.uiState.value.writableCalendars.single { it.source == CalendarSource.DEVICE }
        assertFalse(requireNotNull(store.uiState.value.draft).canSelectCalendar)
        assertFalse(store.selectDraftCalendar(visit, device))
        assertEquals(CalendarSource.GOOGLE_CLOUD, store.uiState.value.draft?.targetSource)
        assertTrue(store.updateDraftField(visit, CalendarDraftField.TITLE, "Different"))
        assertTrue(store.uiState.value.draft?.errorMessage?.contains("confirm") == true)
        assertNull(store.saveDraft(visit))
        assertEquals(1, saves)
        assertEquals("Different", store.uiState.value.draft?.title)
    }

    @Test
    fun approvalIsNotAnAppliedChangeAndDoesNotRepeatOnSave() = runTest {
        var requests = 0
        val store = store(Agent { request ->
            requests++
            BrokerResponseFrame(request.callId, 202, """{"approvalRequestId":"pending"}""")
        })
        val event = store.uiState.value.events.single()
        val visit = requireNotNull(store.openEditEventDraft(event.id))
        store.updateDraftField(visit, CalendarDraftField.TITLE, "Edited")
        assertNull(store.saveDraft(visit))
        val pending = requireNotNull(store.uiState.value.draft)
        assertTrue(pending.approvalPending)
        assertFalse(pending.canSave)
        assertFalse(store.updateDraftField(visit, CalendarDraftField.TITLE, "Different"))
        assertFalse(store.setDraftAllDay(visit, true))
        assertFalse(store.shiftDraftStartDate(visit, 1))
        assertFalse(store.adjustDraftStartTime(visit, 15))
        assertFalse(store.adjustDraftDuration(visit, 15))
        assertEquals(pending, store.uiState.value.draft)
        assertFalse(store.stepDraftTime(visit, CalendarTimeStep.LONGER))
        val actions = ScreenActions<Any, CalendarScreenFrame> { store.calendarScreenSurface(it) { null } }
        val frame = CalendarScreenFrame(store.uiState.value, pending.startDate, CalendarTimeStep.entries.toSet())
        assertNull(actions.offer(Any(), frame))
        assertEquals("approval_pending", CalendarContextBuilder.fromState(store.uiState.value).screen)
        assertNull(store.saveDraft(visit))
        assertEquals(1, requests)
        assertEquals(event, store.uiState.value.events.single())
        store.closeDraft()
        assertTrue(store.requestDeleteEvent(event.id))
        assertFalse(store.confirmDeleteEvent(event.id))
        assertTrue(store.uiState.value.statusBanner?.contains("Approval") == true)
        assertEquals(event, store.uiState.value.events.single())
    }

    @Test
    fun updateAndDeleteWithoutMatchingReceiptPreserveTheOriginalEvent() = runTest {
        val store = store(Agent { request ->
            val result = if (request.method == "DELETE") """{"deleted":true}""" else """{"confirmed":true}"""
            BrokerResponseFrame(request.callId, 200, result)
        })
        val event = store.uiState.value.events.single()
        val visit = requireNotNull(store.openEditEventDraft(event.id))
        assertNull(store.saveDraft(visit))
        store.closeDraft()
        assertTrue(store.requestDeleteEvent(event.id))
        assertFalse(store.confirmDeleteEvent(event.id))
        assertEquals(event, store.uiState.value.events.single())
    }

    @Test
    fun mismatchedSourceVersionOperationOrIdentityCannotSupplyAReceipt() {
        val before = CalendarReceipts.original()
        val expected = requireNotNull(CalendarSyncJsonParser.parseAgentEventObject(before))
        val corruptions: List<(JSONObject) -> Unit> = listOf(
            { it.put("operation", "modify_event") },
            { it.put("eventId", "other") },
            { it.put("providerVersion", "deleted:other") },
            { it.getJSONObject("source").put("grantId", "foreign") },
            { it.getJSONObject("source").put("connectorAccountId", "foreign") },
            { it.getJSONObject("source").put("side", "agent") },
            { it.put("event", before) },
            { it.put("acceptedAt", "bad") },
        )
        for (corrupt in corruptions) {
            val json = CalendarReceipts.checked("cancel_event", before, null)
            corrupt(json.getJSONObject("receipt"))
            assertThrows(CalendarWriteUnconfirmed::class.java) {
                CalendarMutation.DELETE.checked(BrokerResponseFrame("delete", 200, json.toString()), expected)
            }
        }
        val invite = CalendarReceipts.invited()
        val receipt = CalendarReceipts.checked("respond_invitation", invite, CalendarReceipts.invited("accepted"))
        assertThrows(CalendarWriteUnconfirmed::class.java) {
            CalendarMutation.DECLINE.checked(BrokerResponseFrame("delete", 200, receipt.toString()),
                requireNotNull(CalendarSyncJsonParser.parseAgentEventObject(invite)))
        }
    }

    // spec/app/calendar/editor.md, "A save in doubt holds its form until a read or the receipts show what happened"
    @Test
    fun conflictingErrorsCannotConfirmEvenAMatchingCreate() = runTest {
        for (field in listOf("frame", "receipt", "source", "event")) {
            val store = store(Agent { request ->
                val event = CalendarReceipts.original().put("id", "created")
                val body = CalendarReceipts.checked("schedule_event", null, event)
                val receipt = body.getJSONObject("receipt")
                if (field == "receipt") receipt.put("error", "unknown")
                if (field == "source") receipt.getJSONObject("source").put("error", "revoked")
                if (field == "event") body.getJSONObject("event").put("error", "changed")
                BrokerResponseFrame(request.callId, 200, body.toString(), errorMessage = "unconfirmed".takeIf { field == "frame" })
            })
            val visit = store.createVisit()
            assertNull(field, store.saveDraft(visit))
            assertTrue(field, store.uiState.value.draft?.errorMessage?.contains("confirm") == true)
        }
    }

    @Test
    fun receiptCannotUseFeedFallbacksOrDropTheSelectedCalendar() {
        val original = CalendarReceipts.original()
        val event = requireNotNull(CalendarSyncJsonParser.parseAgentEventObject(original))
        for (key in listOf("title", "description", "location", "startAt", "endAt", "isAllDay", "calendarId")) {
            val broken = CalendarReceipts.original().apply { remove(key) }
            val response = CalendarReceipts.checked("schedule_event", null, broken)
            assertThrows(CalendarWriteUnconfirmed::class.java) {
                CalendarMutation.CREATE.checked(BrokerResponseFrame("create", 200, response.toString()), event)
            }
        }
        val explicit = event.copy(calendarId = "agent-primary")
        val create = CalendarSyncJsonParser.buildCreateEventBody(explicit, ZoneOffset.UTC)
        val edit = CalendarSyncJsonParser.buildUpdateEventBody(explicit, ZoneOffset.UTC, "before")
        val delete = CalendarSyncJsonParser.buildDeleteEventQuery(explicit, "before")
        assertEquals(explicit.calendarId, JSONObject(create).getString("calendarId"))
        assertEquals(explicit.calendarId, JSONObject(edit).getString("calendarId"))
        assertTrue("calendarId=agent-primary" in delete.split('&'))
    }

    @Test
    fun readOnlyRolesUnknownTargetsAndRecurringEventsCannotOfferUnscopedWrites() {
        for (role in listOf("reader", "freeBusyReader", "none", "unexpected")) {
            val calendar = CalendarReceipts.calendar().put("accessRole", role)
            assertFalse(CalendarSyncJsonParser.parseAgentCalendars("""{"calendars":[$calendar]}""").single().writable)
        }
        val invite = requireNotNull(CalendarSyncJsonParser.parseAgentEventObject(CalendarReceipts.invited()))
        assertTrue(invite.editable)
        assertFalse(invite.supportsEditing)
        val unknown = CalendarReceipts.invited().put("attendees", org.json.JSONArray())
        assertFalse(requireNotNull(CalendarSyncJsonParser.parseAgentEventObject(unknown)).editable)
        for (raw in listOf(
            CalendarReceipts.original().put("recurringEventId", "parent"),
            CalendarReceipts.original().put("recurrence", org.json.JSONArray().put("RRULE:FREQ=DAILY")),
        )) {
            val event = requireNotNull(CalendarSyncJsonParser.parseAgentEventObject(raw))
            assertTrue(event.repeating)
            assertFalse(event.supportsEditing)
            assertFalse(event.editable)
        }
    }
}

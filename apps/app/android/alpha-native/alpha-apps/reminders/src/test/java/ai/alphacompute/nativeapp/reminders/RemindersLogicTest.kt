package ai.alphacompute.nativeapp.reminders

import ai.alphacompute.nativeapp.common.ipc.CalendarCreateRequest
import ai.alphacompute.nativeapp.common.ipc.CalendarCreation
import ai.alphacompute.nativeapp.common.ipc.CalendarReminderRequest
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import androidx.compose.ui.geometry.Rect
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RemindersLogicTest {
    private val utcZone: ZoneId = ZoneId.of("UTC")
    private val fixedNowMs: Long = Instant.parse("2026-12-08T14:00:00Z").toEpochMilli()

    private class RecordingAlarmScheduler : ReminderAlarmScheduler {
        val scheduled = LinkedHashMap<String, Long>()
        val cancelled = mutableListOf<String>()
        val retired = mutableListOf<ReminderItem>()

        override fun cancel(item: ReminderItem) {
            retired += item
            cancel(item.id)
        }

        override fun schedule(item: ReminderItem, triggerAtMs: Long) {
            scheduled[item.id] = triggerAtMs
        }

        override fun cancel(itemId: String) {
            scheduled.remove(itemId)
            cancelled += itemId
        }
    }

    private class FakeRemindersProbe(
        var connected: Boolean = true,
        private val responder: (BrokerRequestFrame) -> BrokerResponseFrame? = { null },
    ) : BinderBrokerProbe {
        val requests = mutableListOf<BrokerRequestFrame>()
        override val isConnected: Boolean get() = connected

        override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean = connected
        override fun unbind() = Unit

        override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame? {
            requests += frame
            return responder(frame)
        }
    }

    private fun newStore(
        persistence: RemindersPersistence = InMemoryRemindersPersistence(),
        probe: BinderBrokerProbe = FakeRemindersProbe(connected = false),
        scheduler: RecordingAlarmScheduler = RecordingAlarmScheduler(),
        nowProvider: () -> Long = { fixedNowMs },
        owner: String? = null,
        current: () -> Boolean = { true },
    ): RemindersStore = RemindersStore(
        persistence = persistence,
        agentClient = RemindersAgentClient(probe),
        alarmScheduler = scheduler,
        nowProvider = nowProvider,
        zoneProvider = { utcZone },
        ownerScope = owner,
        sourceCurrent = current,
    )

    @Test
    fun malformedAndIncompleteSnapshotsAreNeverTreatedAsAnEmptyList() {
        val invalid = listOf(
            "{}",
            """{"snapshot":{"version":1,"updatedAtMs":1,"lists":[]}}""",
            """{"version":1,"updatedAtMs":1,"lists":[],"items":[{}]}""",
            """{"version":1,"updatedAtMs":1,"lists":[],"items":[{"id":"x","title":"a"},{"id":"x","title":"b"}]}""",
        )
        invalid.forEach { assertNull(RemindersJsonCodec.parseSnapshot(it)) }
        assertNull(RemindersJsonCodec.parseItemResponse("""{"snapshot":{}}""").second)
    }

    // spec/app/reminders/index.md, "Story: Sync with the resident agent and recover across restarts"
    @Test
    fun staleSnapshotsCannotReplaceOfflineCreationsOrResurrectLocalDeletesAfterRestart() = runTest {
        val persistence = InMemoryRemindersPersistence()
        val offline = newStore(persistence)
        val list = offline.createList("Waiting", "blue", "list")!!
        val local = offline.createReminder(title = "Created offline", listId = list.id)
        var version = 4
        var storeCreatedAt = 5L
        var items = """[{"id":"known","title":"Confirmed","revision":3}]"""
        val probe = FakeRemindersProbe { frame ->
            when {
                frame.path == RemindersApiRoutes.complete(local.id) ->
                    BrokerResponseFrame(frame.callId, 404, """{"error":"reminder_not_found"}""")
                frame.method != "GET" || frame.path != RemindersApiRoutes.BASE -> null
                else -> BrokerResponseFrame(frame.callId, 200, """{"version":$version,"updatedAtMs":1999999999999,"lists":[{"id":"default","name":"Reminders","createdAtMs":$storeCreatedAt}],"items":$items}""")
            }
        }
        val store = newStore(persistence, probe)
        assertTrue(store.syncWithAgent())
        assertTrue(store.uiState.value.lists.any { it.id == list.id })
        assertTrue(store.uiState.value.items.any { it.id == local.id })
        assertTrue(store.deleteReminder("known"))
        val reopened = newStore(persistence, probe)
        assertTrue(reopened.syncWithAgent())
        assertEquals(listOf(local.id), reopened.uiState.value.items.map { it.id })
        version = 3
        items = """[{"id":"stale","title":"Stale","revision":1}]"""
        reopened.syncWithAgent()
        assertEquals(listOf(local.id), reopened.uiState.value.items.map { it.id })
        version = 5
        items = """[{"id":"fresh","title":"New","revision":1}]"""
        reopened.syncWithAgent()
        assertTrue(reopened.uiState.value.items.any { it.id == "fresh" })
        version = 6
        items = "[]"
        reopened.syncWithAgent()
        assertEquals(listOf(local.id), reopened.uiState.value.items.map { it.id })
        assertTrue(reopened.toggleComplete(local.id))
        assertTrue(reopened.uiState.value.items.single().completed)
        assertNull(reopened.uiState.value.completionProblem)
        assertTrue(reopened.undoCompletion(requireNotNull(reopened.uiState.value.completionOffer)))
        version = 1
        storeCreatedAt = 9L
        items = """[{"id":"after-reset","title":"From the new store","revision":1}]"""
        reopened.syncWithAgent()
        assertEquals(setOf(local.id, "after-reset"), reopened.uiState.value.items.map { it.id }.toSet())
        assertEquals(1, persistence.loadRevisions().version)
    }

    // spec/app/reminders/index.md, "Story: Organize reminders across smart views and custom lists"
    @Test
    fun theOpenListRemovedByTheAgentReturnsToTheOverview() = runTest {
        var version = 1
        var lists = """[{"id":"default","name":"Reminders"},{"id":"groceries","name":"Groceries"}]"""
        val store = newStore(probe = FakeRemindersProbe { frame ->
            if (frame.path != RemindersApiRoutes.BASE) null
            else BrokerResponseFrame(frame.callId, 200, """{"version":$version,"updatedAtMs":1,"lists":$lists,"items":[]}""")
        })
        assertTrue(store.syncWithAgent())
        store.openCustomList("groceries")
        version = 2
        lists = """[{"id":"default","name":"Reminders"}]"""
        assertTrue(store.syncWithAgent())
        assertEquals(ReminderNavView.Overview, store.uiState.value.navView)
        assertNull(store.uiState.value.selectedListId)
        store.updateQuickTitle("Milk")
        assertEquals(DEFAULT_REMINDER_LIST_ID, store.quickCreateFromInput()?.listId)
    }

    // spec/app/reminders/index.md, "Undo within five seconds restores a hidden deletion or reverts the completed reminder's exact prior state"
    @Test
    fun undoingADeleteTheAgentIsStillAnsweringKeepsTheReminderOnBothSides() = runTest {
        val disk = bannerDisk()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val probe = object : BinderBrokerProbe by FakeRemindersProbe() {
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                if (frame.method == "DELETE") {
                    started.complete(Unit)
                    release.await()
                    return BrokerResponseFrame(frame.callId, 200, """{"snapshot":{"version":3,"updatedAtMs":1,"lists":[],"items":[]}}""")
                }
                assertEquals(RemindersApiRoutes.restore(banner.id), frame.path)
                return if (release.isCompleted) calendarReply(frame, banner.copy(revision = 5), version = 4)
                else BrokerResponseFrame(frame.callId, 409, """{"error":"reminder_completion_changed"}""")
            }
        }
        val store = newStore(disk, probe)
        val deleting = async { store.deleteReminder(banner.id) }
        started.await()
        val undoing = async { store.undoDelete() }
        yield()
        assertEquals(listOf(banner), store.uiState.value.items)
        release.complete(Unit)
        assertTrue(deleting.await() && undoing.await())
        assertEquals(listOf(banner.copy(revision = 5)), store.uiState.value.items)
        assertEquals(store.uiState.value.items, disk.loadItems())
        val unanswered = newStore(bannerDisk(), FakeRemindersProbe())
        assertTrue(unanswered.deleteReminder(banner.id))
        assertFalse(unanswered.undoDelete())
        assertEquals(listOf(banner), unanswered.uiState.value.items)
        assertNotNull(unanswered.uiState.value.completionProblem)
    }

    // spec/app/reminders/index.md, "Story: Sync with the resident agent and recover across restarts"
    @Test
    fun aCompletionRefusedForANewerAgentRowShowsThatRowAndTheNextTapCompletesIt() = runTest {
        val disk = InMemoryRemindersPersistence()
        var held = banner
        val probe = FakeRemindersProbe { frame ->
            when {
                frame.path == RemindersApiRoutes.BASE -> calendarReply(frame, held, version = held.revision)
                frame.path != RemindersApiRoutes.complete(banner.id) -> null
                """"expectedRevision":${held.revision},""" !in frame.bodyJson.orEmpty() ->
                    BrokerResponseFrame(frame.callId, 409, """{"error":"reminder_revision_changed"}""")
                else -> {
                    held = ReminderAlarmContract.complete(held, fixedNowMs, utcZone)
                    calendarReply(frame, held, version = held.revision)
                }
            }
        }
        disk.upsertItem(banner)
        held = banner.copy(revision = 5, agentTaskId = "linked")
        val store = newStore(disk, probe)
        assertFalse(store.toggleComplete(banner.id))
        assertEquals(listOf(held), store.uiState.value.items)
        assertNotNull(store.uiState.value.completionProblem)
        assertTrue(store.toggleComplete(banner.id))
        assertTrue(held.completed)
        assertEquals(listOf(held), store.uiState.value.items)
    }

    @Test
    fun freshStoreStartsEmptyWithDefaultList() {
        val persistence = InMemoryRemindersPersistence()
        val store = newStore(persistence = persistence)
        assertTrue(store.uiState.value.items.isEmpty())
        assertEquals(1, store.uiState.value.lists.size)
        assertEquals(DEFAULT_REMINDER_LIST_ID, store.uiState.value.lists.first().id)
        assertEquals(RemindersTabCounts(0, 0, 0, 0), store.uiState.value.tabCounts)
    }

    @Test
    fun sqliteSchemaAndSubtaskCodecRoundTripEscapedText() {
        assertTrue(RemindersDbSchema.CREATE_LISTS_TABLE_SQL.contains("CREATE TABLE IF NOT EXISTS reminder_lists"))
        assertTrue(RemindersDbSchema.CREATE_ITEMS_TABLE_SQL.contains("CREATE TABLE IF NOT EXISTS reminder_items"))
        val subtasks = listOf(
            ReminderSubtask("s1", "Confirm \"flight\" time", done = false),
            ReminderSubtask("s2", "Line 1\nLine 2", done = true),
        )
        val encoded = RemindersJsonCodec.serializeSubtasks(subtasks)
        val decoded = RemindersJsonCodec.deserializeSubtasks(encoded)
        assertEquals(subtasks, decoded)
    }

    @Test
    fun tabsPartitionTodayOverdueUpcomingAndCompletedAccurately() = runTest {
        val store = newStore()
        store.createReminder(title = "Overdue yesterday", dueDate = "2026-12-07", dueMinute = 9 * 60)
        store.createReminder(title = "Overdue earlier today", dueDate = "2026-12-08", dueMinute = 10 * 60)
        store.createReminder(title = "Due later today", dueDate = "2026-12-08", dueMinute = 16 * 60)
        store.createReminder(title = "Due tomorrow", dueDate = "2026-12-09", dueMinute = 9 * 60)
        val done = store.createReminder(title = "Already finished", dueDate = "2026-12-08", dueMinute = 17 * 60)
        store.toggleComplete(done.id)

        val state = store.uiState.value
        assertEquals(1, state.tabCounts.today)
        assertEquals(2, state.tabCounts.overdue)
        assertEquals(1, state.tabCounts.upcoming)
        assertEquals(1, state.tabCounts.completed)

        val overdue = RemindersOrganizer.filterForTab(state.items, ReminderTab.OVERDUE, null, "", fixedNowMs, utcZone)
        assertEquals(2, overdue.size)
        val today = RemindersOrganizer.filterForTab(state.items, ReminderTab.TODAY, null, "", fixedNowMs, utcZone)
        assertEquals(listOf("Due later today"), today.map { it.title })
        val upcoming = RemindersOrganizer.filterForTab(state.items, ReminderTab.UPCOMING, null, "", fixedNowMs, utcZone)
        assertEquals(listOf("Due tomorrow"), upcoming.map { it.title })
        val completed = RemindersOrganizer.filterForTab(state.items, ReminderTab.COMPLETED, null, "", fixedNowMs, utcZone)
        assertEquals(listOf("Already finished"), completed.map { it.title })
    }

    @Test
    fun createCompleteSnoozeDeleteUndoScheduleAndCancelAlarms() = runTest {
        val scheduler = RecordingAlarmScheduler()
        val persistence = InMemoryRemindersPersistence()
        val store = newStore(persistence = persistence, scheduler = scheduler)

        val created = store.createReminder(
            title = "Submit Q4 report",
            notes = "Attach finance sheet",
            dueDate = "2026-12-08",
            dueMinute = 16 * 60,
            alertMinutes = 15,
            priority = ReminderPriority.HIGH,
        )
        val expectedTrigger = Instant.parse("2026-12-08T15:45:00Z").toEpochMilli()
        assertEquals(expectedTrigger, scheduler.scheduled[created.id])

        store.snoozeReminder(created.id, 30)
        assertEquals(fixedNowMs + 30 * 60_000L, scheduler.scheduled[created.id])

        store.toggleComplete(created.id)
        assertNull(scheduler.scheduled[created.id])
        assertTrue(store.uiState.value.items.single().completed)

        store.toggleComplete(created.id)
        assertFalse(store.uiState.value.items.single().completed)

        store.deleteReminder(created.id)
        assertTrue(store.uiState.value.items.isEmpty())
        assertEquals(created.id, store.uiState.value.recentlyDeleted?.id)

        store.undoDelete()
        assertEquals(1, store.uiState.value.items.size)
        assertNull(store.uiState.value.recentlyDeleted)
    }

    @Test
    fun recurringReminderAdvancesToNextWeekdayOnCompletion() = runTest {
        val store = newStore()
        val created = store.createReminder(
            title = "Standup prep",
            dueDate = "2026-12-11",
            dueMinute = 9 * 60,
            recurrence = ReminderRecurrence.WEEKDAYS,
        )
        store.toggleComplete(created.id)
        val updated = store.uiState.value.items.single { it.id == created.id }
        assertFalse(updated.completed)
        assertEquals("2026-12-14", updated.dueDate)
        val due = requireNotNull(ReminderTimeMath.alertTriggerMs(updated, utcZone))
        val scheduler = RecordingAlarmScheduler()
        scheduler.sync(updated, due + 1, utcZone)
        assertEquals(due + 1, scheduler.scheduled[updated.id])
        assertFalse(ReminderAlarmContract.canFire(updated, due - 1, utcZone))
        assertTrue(ReminderAlarmContract.canFire(updated, due, utcZone))
        val ringing = updated.copy(notifiedAtMs = due)
        assertFalse(ReminderAlarmContract.canFire(ringing, due + 1, utcZone))
        assertTrue(ReminderAlarmContract.matchesBanner(ringing, ringing.revision, due))
        assertFalse(ReminderAlarmContract.matchesBanner(ringing, ringing.revision, due - 1))
        val rolled = ReminderAlarmContract.complete(ringing, due + 2)
        assertEquals("2026-12-15", rolled.dueDate)
        assertFalse(ReminderAlarmContract.matchesBanner(rolled, ringing.revision, due))
        val snoozed = ReminderAlarmContract.snooze(ringing, due, 15)
        assertFalse(ReminderAlarmContract.matchesBanner(snoozed, ringing.revision, due))
        assertFalse(ReminderAlarmContract.canFire(snoozed, due + 1, utcZone))
        assertTrue(ReminderAlarmContract.canFire(snoozed, due + 900_000L, utcZone))
    }

    private val banner = ReminderItem(
        id = "reviewed", title = "Call", dueDate = "2026-12-08", dueMinute = 840,
        notifiedAtMs = fixedNowMs, revision = 4,
    )

    // spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"
    @Test
    fun anOldWakeAfterMovingWestRearmsTheLaterWallTimeAndKeepsSnoozesAbsolute() {
        val waiting = banner.copy(notifiedAtMs = null)
        val west = ZoneId.of("America/Los_Angeles")
        val later = Instant.parse("2026-12-08T22:00:00Z").toEpochMilli()
        val scheduler = RecordingAlarmScheduler()
        assertTrue(ReminderAlarmContract.canFire(waiting, fixedNowMs, utcZone))
        assertFalse(ReminderAlarmContract.dueOrRearm(waiting, fixedNowMs, west, scheduler))
        assertEquals(mapOf(waiting.id to later), scheduler.scheduled)
        scheduler.scheduled.clear()
        assertTrue(ReminderAlarmContract.dueOrRearm(waiting, later, west, scheduler))
        for (retired in listOf(banner, waiting.copy(completed = true), waiting.copy(alertMinutes = null))) {
            assertFalse(ReminderAlarmContract.dueOrRearm(retired, fixedNowMs, west, scheduler))
        }
        assertTrue(scheduler.scheduled.isEmpty())
        assertTrue(scheduler.cancelled.isEmpty())
        val snoozed = ReminderAlarmContract.snooze(banner, fixedNowMs, 15)
        assertFalse(ReminderAlarmContract.dueOrRearm(snoozed, fixedNowMs, west, scheduler))
        assertEquals(mapOf(waiting.id to fixedNowMs + 900_000L), scheduler.scheduled)
    }

    // spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"
    @Test
    fun aLatePermissionResultAndOwnerActivationUseTheSavedRowsWithoutLosingAnEditor() {
        val waiting = banner.copy(notifiedAtMs = null)
        val disk = bannerDisk().apply { upsertItem(waiting) }
        val scheduler = RecordingAlarmScheduler()
        var live = true
        val store = newStore(disk, scheduler = scheduler, owner = "a".repeat(64), current = { live })
        store.openNewEditor(initialTitle = "Keep this draft")
        val draft = requireNotNull(store.uiState.value.editorDraft)
        scheduler.scheduled.clear()
        assertTrue(disk.replaceCurrentItem(waiting, banner))
        store.retryDueAlerts()
        store.startAlerts()
        assertTrue(scheduler.scheduled.isEmpty())
        val snoozed = ReminderAlarmContract.snooze(banner, fixedNowMs, 15)
        assertTrue(disk.replaceCurrentItem(banner, snoozed))
        val due = waiting.copy(id = "another")
        disk.upsertItem(due)
        store.retryDueAlerts()
        assertEquals(mapOf(due.id to fixedNowMs), scheduler.scheduled)
        scheduler.scheduled.clear()
        assertTrue(disk.deleteCurrentItem(due))
        store.startAlerts()
        assertEquals(mapOf(snoozed.id to fixedNowMs + 900_000L), scheduler.scheduled)
        assertEquals(draft, store.uiState.value.editorDraft)
        assertTrue(scheduler.cancelled.isEmpty())
        scheduler.scheduled.clear()
        disk.upsertItem(due)
        live = false
        store.retryDueAlerts()
        store.startAlerts()
        assertTrue(scheduler.scheduled.isEmpty())
    }

    private fun bannerDisk() = InMemoryRemindersPersistence().apply {
        commitSnapshot(emptyList(), listOf(banner), ReminderRevisions(2, mapOf(banner.id to banner.revision)))
    }

    private fun bannerReply(request: BrokerRequestFrame, item: ReminderItem): BrokerResponseFrame {
        val row = RemindersJsonCodec.encodeRestoreBody(item).substringAfter(':').dropLast(1)
        val body = """{"item":$row,"snapshot":{"version":3,"updatedAtMs":$fixedNowMs,"lists":[],"items":[$row]}}"""
        return BrokerResponseFrame(request.callId, 200, body)
    }

    // spec/app/reminders/alerts.md, "Snoozing the selected reminder in Calendar reserves one attempt and re-arms only after that exact item revision was saved"
    @Test
    fun calendarSnoozesOnlyTheAcknowledgedRevisionAndArmsAfterCommit() = runTest {
        val until = fixedNowMs + 600_000L
        val disk = bannerDisk()
        val other = banner.copy(id = "same-title", notifiedAtMs = null)
        disk.upsertItem(other)
        val next = banner.copy(revision = 5, notifiedAtMs = null, snoozedUntilMs = until, updatedAtMs = fixedNowMs + 1)
        var armed = 0
        val scheduler = object : ReminderAlarmScheduler {
            override fun schedule(item: ReminderItem, triggerAtMs: Long) {
                assertEquals(next, disk.loadItems().single { it.id == banner.id })
                assertEquals(next, item)
                assertEquals(5, disk.loadRevisions().items[item.id])
                assertEquals(until, triggerAtMs)
                armed++
            }
            override fun cancel(itemId: String) = throw AssertionError(itemId)
        }
        val probe = FakeRemindersProbe { request ->
            assertEquals(0, armed)
            assertEquals(banner, disk.loadItems().single { it.id == banner.id })
            assertEquals("POST", request.method)
            assertEquals(RemindersApiRoutes.snooze(banner.id), request.path)
            assertTrue(request.bodyJson.orEmpty().contains(""""expectedRevision":4"""))
            assertTrue(request.bodyJson.orEmpty().contains(""""untilMs":$until"""))
            bannerReply(request, next)
        }
        suspend fun send() = snoozeFromCalendar(banner.id, 4, until, disk, RemindersAgentClient(probe), scheduler, { fixedNowMs }, { true })
        assertTrue(send())
        assertFalse(send())
        assertEquals(1, armed)
        assertEquals(1, probe.requests.size)
        assertEquals(other, disk.loadItems().single { it.id == other.id })
        assertEquals(until, newStore(disk).uiState.value.items.single { it.id == banner.id }.snoozedUntilMs)
    }

    // spec/app/reminders/alerts.md, "Snoozing the selected reminder in Calendar reserves one attempt and re-arms only after that exact item revision was saved"
    @Test
    fun firstCalendarSnoozeImportsJustTheConfirmedScheduledRowAndNeverResurrectsADelete() = runTest {
        val until = fixedNowMs + 600_000L
        val scheduled = banner.copy(listId = "work", dueMinute = 945, notifiedAtMs = null, alertMinutes = 15)
        val next = scheduled.copy(revision = 5, snoozedUntilMs = until, updatedAtMs = fixedNowMs)
        val other = scheduled.copy(id = "other")
        val row = RemindersJsonCodec.encodeRestoreBody(scheduled).substringAfter(':').dropLast(1)
        val extra = RemindersJsonCodec.encodeRestoreBody(other).substringAfter(':').dropLast(1)
        val snapshot = """{"version":2,"updatedAtMs":$fixedNowMs,"lists":[{"id":"work","name":"Work"}],"items":[$row,$extra]}"""
        for (outcome in listOf("saved", "partial", "deleted", "declined", "edited")) {
            val disk = InMemoryRemindersPersistence()
            if (outcome == "deleted") disk.commitSnapshot(emptyList(), emptyList(), ReminderRevisions(2, mapOf(banner.id to 4)))
            val offline = other.copy(title = "Offline")
            disk.upsertItem(offline)
            val scheduler = RecordingAlarmScheduler()
            val probe = FakeRemindersProbe { request ->
                assertTrue(scheduler.scheduled.isEmpty())
                if (request.method == "GET") {
                    assertEquals(RemindersApiRoutes.BASE, request.path)
                    if (outcome == "edited") disk.upsertItem(scheduled.copy(title = "Local"))
                    BrokerResponseFrame(request.callId, if (outcome == "partial") 206 else 200, snapshot)
                } else {
                    assertEquals("POST", request.method)
                    if (outcome == "declined") null else bannerReply(request, next)
                }
            }
            val result = snoozeFromCalendar(banner.id, 4, until, disk, RemindersAgentClient(probe), scheduler, { fixedNowMs }, { true })
            assertEquals(outcome == "saved", result)
            assertEquals(offline, disk.loadItems().single { it.id == offline.id })
            if (result) {
                assertEquals(next, disk.loadItems().single { it.id == next.id })
                assertEquals(mapOf(next.id to 5), disk.loadRevisions().items)
                assertEquals("Work", disk.loadLists().single { it.id == "work" }.name)
                assertEquals(mapOf(next.id to until), scheduler.scheduled)
            } else {
                assertTrue(scheduler.scheduled.isEmpty())
                assertTrue(disk.loadItems().none { it.snoozedUntilMs != null })
            }
            assertEquals(if (outcome == "saved" || outcome == "declined") 1 else 0, probe.requests.count { it.method == "POST" })
        }
    }

    // spec/app/reminders/alerts.md, "Snoozing the selected reminder in Calendar reserves one attempt and re-arms only after that exact item revision was saved"
    @Test
    fun calendarRefusesUnacknowledgedIneligibleAndStaleSelectionsWithoutSending() = runTest {
        val probe = FakeRemindersProbe()
        val scheduler = RecordingAlarmScheduler()
        for (item in listOf(
            banner.copy(revision = 5), banner.copy(completed = true), banner.copy(alertMinutes = null),
            banner.copy(dueDate = null), banner.copy(notifiedAtMs = fixedNowMs + 600_000L),
        )) {
            val disk = bannerDisk().apply { upsertItem(item) }
            assertFalse(snoozeFromCalendar(item.id, item.revision, fixedNowMs + 600_000L, disk, RemindersAgentClient(probe), scheduler, { fixedNowMs }, { true }))
        }
        assertFalse(snoozeFromCalendar(banner.id, 3, fixedNowMs + 600_000L, bannerDisk(), RemindersAgentClient(probe), scheduler, { fixedNowMs }, { true }))
        assertTrue(probe.requests.isEmpty())
        assertTrue(scheduler.scheduled.isEmpty())
    }

    // spec/app/reminders/alerts.md, "Snoozing the selected reminder in Calendar reserves one attempt and re-arms only after that exact item revision was saved"
    @Test
    fun lateOrMismatchedCalendarReceiptsNeverRearmOrReplaceAnotherEdit() = runTest {
        val until = fixedNowMs + 600_000L
        val next = banner.copy(revision = 5, snoozedUntilMs = until, notifiedAtMs = null)
        val edited = banner.copy(title = "Changed", revision = 5)
        for (outcome in listOf(
            "owner", "edit", "expired", "partial", "revision", "fraction", "missing", "day", "snooze", "refused",
            "persistence", "frame-error", "root-error", "snapshot-error", "incomplete",
        )) {
            val backing = bannerDisk()
            val disk = object : RemindersPersistence by backing {
                override fun replaceCurrentItem(before: ReminderItem, after: ReminderItem, confirmedVersion: Int?) =
                    outcome != "persistence" && backing.replaceCurrentItem(before, after, confirmedVersion)
            }
            var active = true
            var clock = fixedNowMs
            val scheduler = RecordingAlarmScheduler()
            val probe = FakeRemindersProbe { request ->
                when (outcome) {
                    "owner" -> active = false
                    "edit" -> disk.upsertItem(edited)
                    "expired" -> clock = until
                }
                when (outcome) {
                    "partial" -> bannerReply(request, next).copy(status = 206)
                    "frame-error" -> bannerReply(request, next).copy(errorMessage = "Unconfirmed")
                    "root-error", "snapshot-error", "incomplete" -> bannerReply(request, next).let { reply ->
                        val body = when (outcome) {
                            "root-error" -> reply.bodyJson.replaceFirst("{", "{\"error\":\"unconfirmed\",")
                            "snapshot-error" -> reply.bodyJson.replaceFirst("\"snapshot\":{", "\"snapshot\":{\"error\":\"stale\",")
                            else -> reply.bodyJson.replace("\"notes\":\"\",", "")
                        }
                        assertTrue(reply.bodyJson != body)
                        reply.copy(bodyJson = body)
                    }
                    "revision" -> bannerReply(request, next.copy(revision = 6))
                    "fraction", "missing" -> bannerReply(request, next).let {
                        val raw = if (outcome == "fraction") it.bodyJson.replace("\"revision\":5", "\"revision\":5.5")
                            else it.bodyJson.replace("\"completed\":false,", "")
                        it.copy(bodyJson = raw)
                    }
                    "day" -> bannerReply(request, next.copy(dueDate = "2026-12-09"))
                    "snooze" -> bannerReply(request, next.copy(snoozedUntilMs = until + 1))
                    "refused" -> BrokerResponseFrame(request.callId, 409, "{}")
                    else -> bannerReply(request, next)
                }
            }
            assertFalse(snoozeFromCalendar(banner.id, 4, until, disk, RemindersAgentClient(probe), scheduler, { clock }, { active }))
            assertEquals(1, probe.requests.size)
            assertEquals(if (outcome == "edit") edited else banner, disk.loadItems().single())
            assertTrue(scheduler.scheduled.isEmpty())
            assertTrue(scheduler.cancelled.isEmpty())
        }
    }

    // spec/app/reminders/index.md, "Completing a reminder holds a five-second Undo snapshot and advances a repeating reminder to its next due day"
    @Test
    fun missedDatesUseEachClampedDayAndSkipOnlyElapsedAlertInstants() {
        fun next(start: String, repeat: ReminderRecurrence, at: String): String? =
            ReminderTimeMath.nextFutureDate(
                banner.copy(dueDate = start, recurrence = repeat), Instant.parse(at).toEpochMilli(), utcZone,
            )
        assertEquals("2025-03-28", next("2025-01-31", ReminderRecurrence.MONTHLY, "2025-03-01T00:00:00Z"))
        assertEquals("2024-03-29", next("2024-01-31", ReminderRecurrence.MONTHLY, "2024-03-01T00:00:00Z"))
        assertEquals("2026-07-30", next("2026-01-31", ReminderRecurrence.QUARTERLY, "2026-05-01T00:00:00Z"))
        assertEquals("2027-08-28", next("2026-08-31", ReminderRecurrence.HALFYEARLY, "2027-04-01T00:00:00Z"))
        assertEquals("2028-02-28", next("2024-02-29", ReminderRecurrence.YEARLY, "2027-12-01T00:00:00Z"))
        assertEquals("2026-12-14", next("2026-11-02", ReminderRecurrence.BIWEEKLY, "2026-12-08T14:00:00Z"))
        assertEquals("2026-12-12", next("2026-11-02", ReminderRecurrence.WEEKENDS, "2026-12-08T14:00:00Z"))
        assertEquals("2026-12-09", next("2026-11-02", ReminderRecurrence.WEEKDAYS, "2026-12-08T14:00:00Z"))
        val daily = banner.copy(
            dueDate = "1970-01-01", dueMinute = 870, alertMinutes = 30, recurrence = ReminderRecurrence.DAILY,
        )
        assertEquals("2026-12-08", ReminderTimeMath.nextFutureDate(daily, fixedNowMs - 1, utcZone))
        assertEquals("2026-12-09", ReminderTimeMath.nextFutureDate(daily, fixedNowMs, utcZone))
        assertEquals("2026-12-08", ReminderTimeMath.nextFutureDate(daily.copy(alertMinutes = null), fixedNowMs, utcZone))
    }

    // spec/app/reminders/index.md, "Completing a reminder holds a five-second Undo snapshot and advances a repeating reminder to its next due day"
    @Test
    fun appAndShadeCompleteOverdueRepeatsOnceInThePhoneZoneAndResetSubtasks() = runTest {
        val zone = ZoneId.of("America/New_York")
        val now = Instant.parse("2026-03-08T07:00:00Z").toEpochMilli()
        val original = banner.copy(
            dueDate = "2026-02-01", dueMinute = 150, recurrence = ReminderRecurrence.DAILY,
            notifiedAtMs = now - 1000, snoozedUntilMs = now - 1000,
            subtasks = listOf(ReminderSubtask("step", "Prepare", done = true)),
        )
        val disk = bannerDisk().apply { upsertItem(original) }
        val scheduler = RecordingAlarmScheduler()
        val probe = FakeRemindersProbe { request -> bannerReply(request, disk.loadItems().single()) }
        val store = RemindersStore(disk, RemindersAgentClient(probe), scheduler, { now }, { zone })
        assertTrue(store.toggleComplete(original.id))
        assertTrue(probe.requests.single().bodyJson.orEmpty().contains(""""expectedRevision":4"""))
        val next = disk.loadItems().single()
        assertEquals("2026-03-08", next.dueDate)
        assertFalse(next.subtasks.single().done)
        assertNull(next.snoozedUntilMs)
        assertNull(next.notifiedAtMs)
        assertEquals(5, next.revision)
        val at = Instant.parse("2026-03-08T07:30:00Z").toEpochMilli()
        assertEquals(at, scheduler.scheduled[next.id])
        val fromShade = bannerDisk().apply { upsertItem(original) }
        val shadeScheduler = RecordingAlarmScheduler()
        val elapsedReceipt = FakeRemindersProbe { request -> bannerReply(request, next.copy(dueDate = "2026-02-02")) }
        ReminderAlarmContract.applyBanner(
            ReminderBannerAction.COMPLETE, original, 4, now - 1000, now, zone, fromShade, shadeScheduler,
            RemindersAgentClient(elapsedReceipt),
        )
        assertEquals(1, elapsedReceipt.requests.size)
        assertEquals(4, fromShade.loadRevisions().items[next.id])
        assertEquals(next, fromShade.loadItems().single())
        assertEquals(at, shadeScheduler.scheduled[next.id])
    }

    // spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"
    @Test
    fun delayedSnapshotCannotRollBackAConfirmedBannerRevisionOrForgetItsSnooze() = runTest {
        val disk = bannerDisk()
        val scheduler = RecordingAlarmScheduler()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val pending = object : BinderBrokerProbe by FakeRemindersProbe() {
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame? {
                if (frame.path != RemindersApiRoutes.BASE) return null
                started.complete(Unit)
                release.await()
                return BrokerResponseFrame(frame.callId, 200, """{"version":2,"updatedAtMs":1,"lists":[],"items":[]}""")
            }
        }
        val store = newStore(disk, pending, scheduler)
        val sync = async { store.syncWithAgent() }
        started.await()
        val probe = FakeRemindersProbe { request -> bannerReply(request, disk.loadItems().single()) }
        ReminderAlarmContract.applyBanner(
            ReminderBannerAction.SNOOZE, banner, 4, fixedNowMs, fixedNowMs, utcZone, disk, scheduler,
            RemindersAgentClient(probe),
        )
        release.complete(Unit)
        sync.await()
        assertEquals(disk.loadItems(), store.uiState.value.items)
        assertEquals(3, disk.loadRevisions().version)
        assertEquals(5, disk.loadRevisions().items[banner.id])
        assertEquals(fixedNowMs + 900_000L, disk.loadItems().single().snoozedUntilMs)
        assertEquals(fixedNowMs + 900_000L, scheduler.scheduled[banner.id])
        assertTrue(scheduler.cancelled.isEmpty())
    }

    // spec/app/reminders/index.md, "Story: Create, update, move, complete and delete reminders with Undo"
    @Test
    fun aBulkDeleteDoesNotAlsoDeleteAChangeThatArrivedAfterReview() = runTest {
        for (mode in listOf(ListDeleteMode.REASSIGN_TO_DEFAULT, ListDeleteMode.CASCADE_ITEMS, null)) {
            val list = ReminderList("work", "Work", order = 1)
            val member = banner.copy(listId = list.id)
            val done = member.copy(id = "done", completed = true, notifiedAtMs = null)
            val disk = bannerDisk().apply {
                upsertList(list)
                upsertItem(member)
                upsertItem(done)
            }
            val probe = FakeRemindersProbe()
            val scheduler = RecordingAlarmScheduler()
            val store = newStore(disk, probe, scheduler)
            val completed = ReminderAlarmContract.complete(member, fixedNowMs, utcZone)
            assertTrue(disk.replaceCurrentItem(member, completed))
            val cancellations = scheduler.cancelled.toList()
            if (mode == null) assertEquals(0, store.clearCompleted())
            else assertFalse(store.deleteList(list.id, mode))
            assertTrue(list in disk.loadLists())
            assertEquals(setOf(completed, done), disk.loadItems().toSet())
            assertEquals(disk.loadItems(), store.uiState.value.items)
            assertEquals(cancellations, scheduler.cancelled)
            assertTrue(probe.requests.isEmpty())
        }
    }

    // spec/app/reminders/index.md, "Completing a reminder holds a five-second Undo snapshot and advances a repeating reminder to its next due day"
    @Test
    fun historyKeepsDueInstantsSeparateFromSnoozeAndCountsSkippedWeekdaysAndMonths() {
        val old = banner.copy(
            dueDate = "2026-12-04", recurrence = ReminderRecurrence.WEEKDAYS, snoozedUntilMs = fixedNowMs,
        )
        val completed = ReminderAlarmContract.complete(old, fixedNowMs, utcZone)
        val due = Instant.parse("2026-12-04T14:00:00Z").toEpochMilli()
        assertEquals(listOf(ReminderCompletion(4, due, fixedNowMs, 2)), completed.history)
        val monthly = old.copy(dueDate = "2025-01-31", recurrence = ReminderRecurrence.MONTHLY)
        val march = Instant.parse("2025-03-01T00:00:00Z").toEpochMilli()
        assertEquals(1, ReminderAlarmContract.complete(monthly, march, utcZone).history.single().skippedDates)
        var item = completed
        repeat(32) { item = ReminderAlarmContract.complete(item, fixedNowMs, utcZone) }
        assertEquals((5..36).toList(), item.history.map { it.revision })
        val encoded = RemindersJsonCodec.encodeRestoreBody(item)
        assertEquals(item, RemindersJsonCodec.parseItemResponse(encoded).first)
        assertNull(RemindersJsonCodec.parseItemResponse(encoded.replaceFirst("\"skippedDates\":0", "\"skippedDates\":-1")).first)
    }

    // spec/app/reminders/index.md, "Undo within five seconds restores a hidden deletion or reverts the completed reminder's exact prior state"
    @Test
    fun completionUndoSurvivesSameOwnerReopenButCannotCrossOwnersTimeOrASecondWrite() = runTest {
        for (change in listOf("same", "expiry", "rollback", "edit", "next")) {
            val before = banner.copy(
                recurrence = ReminderRecurrence.DAILY, subtasks = listOf(ReminderSubtask("s", "Prepare", true)),
                history = listOf(ReminderCompletion(3, fixedNowMs - 86_400_000, fixedNowMs - 1000)),
            )
            val disk = bannerDisk().apply { upsertItem(before) }
            val scheduler = RecordingAlarmScheduler()
            var wall = fixedNowMs
            var elapsed = 100L
            fun open(owner: String) = RemindersStore(
                disk, RemindersAgentClient(FakeRemindersProbe(false)), scheduler,
                { wall }, { utcZone }, ownerScope = owner, elapsedProvider = { elapsed },
            )
            val store = open("a")
            assertTrue(store.toggleComplete(before.id))
            val offer = requireNotNull(store.uiState.value.completionOffer)
            assertNull(open("b").uiState.value.completionOffer)
            val resumed = open("a")
            assertEquals(offer, resumed.uiState.value.completionOffer)
            when (change) {
                "expiry" -> elapsed += 5000
                "rollback" -> wall--
                "edit" -> assertTrue(open("a").toggleFlag(before.id))
                "next" -> open("a").createReminder("Another")
                else -> elapsed += 4999
            }
            assertEquals(change == "same", resumed.undoCompletion(offer))
            val saved = disk.loadItems().single { it.id == before.id }
            if (change == "same") {
                assertEquals(before.copy(updatedAtMs = wall, revision = 6), saved)
                assertTrue(scheduler.scheduled.isEmpty())
                assertFalse(resumed.undoCompletion(offer))
            } else {
                assertEquals(2, saved.history.size)
                assertNotNull(resumed.uiState.value.completionProblem)
            }
        }
    }

    // spec/agent/index.md, "Standalone Reminders can undo only its exact confirmed completion within five seconds"
    @Test
    fun onlyABoundAcknowledgementCanRestoreOnlineAndAnUnknownResultIsNeverReplayed() = runTest {
        val key = "fd10547a-7b00-4db5-912e-1d8aaa78c2e4"
        for (answer in listOf("confirmed", "old-agent", "unknown", "refused", "changed", "epoch")) {
            val disk = bannerDisk()
            val probe = FakeRemindersProbe { frame ->
                if (frame.path == RemindersApiRoutes.complete(banner.id)) {
                    assertTrue(frame.bodyJson.orEmpty().contains(""""offerUndo":true"""))
                    if (answer == "refused") {
                        BrokerResponseFrame(frame.callId, 409, """{"error":"reminder_revision_changed"}""")
                    } else {
                        val reply = bannerReply(frame, disk.loadItems().single())
                        if (answer == "old-agent") reply else reply.copy(
                            bodyJson = reply.bodyJson.dropLast(1) + ""","undoCompletion":"$key"}""",
                        )
                    }
                } else {
                    assertEquals(RemindersApiRoutes.restore(banner.id), frame.path)
                    assertEquals("""{"expectedRevision":5,"undoCompletion":"$key"}""", frame.bodyJson)
                    if (answer == "changed") disk.upsertItem(banner.copy(revision = 7, title = "Newer edit"))
                    if (answer == "unknown") null else bannerReply(frame, banner.copy(revision = 6))
                }
            }
            fun open(epoch: Long) = RemindersStore(
                disk, RemindersAgentClient(probe), RecordingAlarmScheduler(), { fixedNowMs }, { utcZone },
                ownerScope = "a", epoch = epoch, elapsedProvider = { 100L },
            )
            val store = open(7)
            assertEquals(answer != "refused", store.toggleComplete(banner.id))
            if (answer == "refused" || answer == "old-agent") {
                assertNull(store.uiState.value.completionOffer)
                assertEquals(answer == "old-agent", disk.loadItems().single().completed)
                if (answer == "refused") assertNotNull(store.uiState.value.completionProblem)
                assertEquals(1, probe.requests.size)
                continue
            }
            val offer = requireNotNull(store.uiState.value.completionOffer)
            if (answer == "epoch") {
                assertNull(open(8).uiState.value.completionOffer)
                assertNull(open(7).uiState.value.completionOffer)
                assertFalse(store.undoCompletion(offer))
                assertEquals(1, probe.requests.size)
                continue
            }
            val resumed = open(7)
            assertEquals(answer == "confirmed", resumed.undoCompletion(offer))
            assertFalse(resumed.undoCompletion(offer))
            assertNull(open(7).uiState.value.completionOffer)
            assertEquals(2, probe.requests.size)
            when (answer) {
                "confirmed" -> assertEquals(banner.copy(revision = 6), disk.loadItems().single())
                "changed" -> assertEquals("Newer edit", disk.loadItems().single().title)
                else -> assertTrue(disk.loadItems().single().completed)
            }
            if (answer != "confirmed") assertNotNull(resumed.uiState.value.completionProblem)
        }
    }

    // spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"
    @Test
    fun staleVisibleRowsCannotUndoOrRescheduleAnActionFromTheShade() = runTest {
        val changes = listOf<suspend RemindersStore.() -> Boolean>(
            { toggleFlag(banner.id) },
            { toggleComplete(banner.id) },
            { snoozeReminder(banner.id, 30) },
            { toggleSubtask(banner.id, "step") },
            { deleteReminder(banner.id) },
        )
        for (action in ReminderBannerAction.entries) for (change in changes) {
            val saved = banner.copy(subtasks = listOf(ReminderSubtask("step", "Prepare")))
            val disk = bannerDisk().apply { upsertItem(saved) }
            val scheduler = RecordingAlarmScheduler()
            val probe = FakeRemindersProbe()
            val store = newStore(disk, probe, scheduler)
            ReminderAlarmContract.applyBanner(
                action, saved, 4, fixedNowMs, fixedNowMs, utcZone, disk, scheduler, null,
            )
            val committed = disk.loadItems().single()
            assertEquals(5, committed.revision)
            val scheduled = scheduler.scheduled.toMap()
            val cancelled = scheduler.cancelled.toList()
            assertFalse(store.change())
            assertEquals(committed, disk.loadItems().single())
            assertEquals(committed, store.uiState.value.items.single())
            assertNotNull(store.uiState.value.statusNotice)
            assertNull(store.uiState.value.recentlyDeleted)
            assertEquals(scheduled, scheduler.scheduled)
            assertEquals(cancelled, scheduler.cancelled)
            assertTrue(probe.requests.isEmpty())
        }
    }

    // spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"
    @Test
    fun snoozeBetweenReviewAndCommitKeepsTheEditorAndBlocksStaleDeleteAfterReload() = runTest {
        val disk = bannerDisk()
        val snoozed = ReminderAlarmContract.snooze(banner, fixedNowMs, 15)
        val persistence = object : RemindersPersistence by disk {
            override fun replaceCurrentItem(before: ReminderItem, after: ReminderItem, confirmedVersion: Int?): Boolean {
                assertTrue(disk.replaceCurrentItem(banner, snoozed))
                return disk.replaceCurrentItem(before, after, confirmedVersion)
            }
        }
        val scheduler = RecordingAlarmScheduler()
        val probe = FakeRemindersProbe()
        val store = newStore(persistence, probe, scheduler)
        assertTrue(store.openEditEditor(banner.id))
        store.updateEditorDraft { it.copy(notes = "Unsaved") }
        assertNull(store.saveEditorDraft())
        assertEquals(snoozed, store.uiState.value.items.single())
        assertFalse(store.deleteReminder(banner.id))
        assertEquals("Unsaved", store.uiState.value.editorDraft?.notes)
        assertNotNull(store.uiState.value.editorDraft?.error)
        assertEquals(snoozed, disk.loadItems().single())
        assertTrue(scheduler.cancelled.isEmpty())
        assertTrue(scheduler.scheduled.isEmpty())
        assertTrue(probe.requests.isEmpty())
    }

    // spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"
    @Test
    fun syncingAReplacementRetiresOldControlsAndLeavesTheSameOccurrenceAlone() = runTest {
        val disk = bannerDisk()
        val scheduler = RecordingAlarmScheduler()
        var item = banner
        val probe = FakeRemindersProbe { request ->
            if (request.path == RemindersApiRoutes.BASE) bannerReply(request, item) else null
        }
        val store = newStore(disk, probe, scheduler)
        assertTrue(store.syncWithAgent())
        assertTrue(scheduler.cancelled.isEmpty())
        item = banner.copy(revision = 5, notifiedAtMs = fixedNowMs + 1)
        assertTrue(store.syncWithAgent())
        assertEquals(listOf(banner.id), scheduler.cancelled)
        assertTrue(scheduler.scheduled.isEmpty())
    }

    // spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"
    @Test
    fun agentRenameRetiresTheBannerWithoutReplayingItAndReschedulingStillRings() = runTest {
        val disk = bannerDisk()
        val scheduler = RecordingAlarmScheduler()
        var item = banner.copy(revision = 5, title = "Call Sam", notifiedAtMs = null)
        val probe = FakeRemindersProbe { request ->
            if (request.path == RemindersApiRoutes.BASE) bannerReply(request, item) else null
        }
        val store = newStore(disk, probe, scheduler)
        assertTrue(store.syncWithAgent())
        val saved = disk.loadItems().single()
        assertEquals(item.copy(notifiedAtMs = fixedNowMs), saved)
        assertFalse(ReminderAlarmContract.matchesBanner(saved, banner.revision, fixedNowMs))
        assertEquals(listOf(saved), scheduler.retired)
        assertEquals(listOf(banner.id), scheduler.cancelled)
        val restarted = newStore(disk, probe, scheduler)
        assertTrue(restarted.syncWithAgent())
        assertTrue(scheduler.scheduled.isEmpty())

        item = item.copy(revision = 6, dueMinute = 855)
        assertTrue(restarted.syncWithAgent())
        assertNull(disk.loadItems().single().notifiedAtMs)
        assertEquals(mapOf(banner.id to fixedNowMs + 900_000L), scheduler.scheduled)
    }

    // spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"
    @Test
    fun firstCreateReceiptKeepsAnAlertThatRangDuringThePostButANewOccurrenceStillRings() = runTest {
        val disk = InMemoryRemindersPersistence()
        val scheduler = RecordingAlarmScheduler()
        val probe = FakeRemindersProbe { frame ->
            val saved = disk.loadItems().single()
            when (frame.path) {
                RemindersApiRoutes.ITEMS -> {
                    assertEquals(fixedNowMs, scheduler.scheduled.remove(saved.id))
                    assertTrue(disk.replaceCurrentItem(saved, saved.copy(notifiedAtMs = fixedNowMs)))
                    val linked = saved.copy(revision = 2, agentTaskId = "first",
                        createdAtMs = fixedNowMs + 1, updatedAtMs = fixedNowMs + 2)
                    calendarReply(frame, linked).copy(status = 201)
                }
                RemindersApiRoutes.BASE -> calendarReply(frame, saved.copy(revision = 3, agentTaskId = "replacement",
                    createdAtMs = fixedNowMs + 3, updatedAtMs = fixedNowMs + 4, notifiedAtMs = null), version = 4)
                else -> null
            }
        }
        val store = newStore(disk, probe, scheduler)
        val linked = store.createReminder(title = "Call", dueDate = banner.dueDate, dueMinute = 839)
        assertEquals("first", linked.agentTaskId)
        assertEquals(fixedNowMs, linked.notifiedAtMs)
        assertEquals(2, disk.loadRevisions().items[linked.id])
        assertEquals(listOf(linked), scheduler.retired)
        assertTrue(scheduler.scheduled.isEmpty())
        assertTrue(store.syncWithAgent())
        assertEquals("replacement", disk.loadItems().single().agentTaskId)
        assertNull(disk.loadItems().single().notifiedAtMs)
        assertEquals(mapOf(linked.id to fixedNowMs), scheduler.scheduled)
    }

    // spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"
    @Test
    fun delayedCreateCannotRetireAReplacementOrTrustAnotherCallsReceipt() = runTest {
        for (outcome in listOf("replaced", "other-call", "replayed", "different-row", "acknowledged")) {
            val disk = InMemoryRemindersPersistence()
            val scheduler = RecordingAlarmScheduler()
            val probe = FakeRemindersProbe { frame ->
                val item = disk.loadItems().single()
                assertEquals(fixedNowMs, scheduler.scheduled.remove(item.id))
                val ringing = item.copy(notifiedAtMs = fixedNowMs)
                val saved = if (outcome == "replaced") ringing.copy(title = "Another", createdAtMs = fixedNowMs + 3) else ringing
                if (outcome == "acknowledged") {
                    disk.commitSnapshot(emptyList(), listOf(saved), ReminderRevisions(2, mapOf(item.id to 1)))
                } else disk.upsertItem(saved)
                val remote = item.copy(revision = 2, agentTaskId = "first", createdAtMs = fixedNowMs + 1,
                    updatedAtMs = fixedNowMs + 2, dueMinute = if (outcome == "different-row") 900 else item.dueMinute)
                calendarReply(frame, remote).copy(
                    callId = if (outcome == "other-call") "other" else frame.callId,
                    status = if (outcome == "replayed") 200 else 201,
                )
            }
            newStore(disk, probe, scheduler).createReminder(title = "Call", dueDate = banner.dueDate, dueMinute = 839)
            val saved = disk.loadItems().single()
            assertEquals(if (outcome == "replaced") "Another" else "Call", saved.title)
            assertEquals(1, saved.revision)
            assertEquals(fixedNowMs, saved.notifiedAtMs)
            assertTrue(scheduler.scheduled.isEmpty() && scheduler.cancelled.isEmpty())
        }
    }

    // spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"
    @Test
    fun editingAnAlertedRowRetiresItsOldControlsWithoutRingingTwice() = runTest {
        val disk = bannerDisk()
        val scheduler = RecordingAlarmScheduler()
        val store = newStore(disk, scheduler = scheduler)
        assertTrue(store.toggleFlag(banner.id))
        assertEquals(listOf(banner.id), scheduler.cancelled)
        assertEquals(fixedNowMs, disk.loadItems().single().notifiedAtMs)
        val restarted = newStore(disk, scheduler = scheduler)
        assertTrue(scheduler.scheduled.isEmpty())
        assertTrue(restarted.openEditEditor(banner.id))
        assertTrue(restarted.deleteReminder(banner.id))
        assertNull(restarted.uiState.value.editorDraft)
        assertEquals(banner.id, restarted.uiState.value.recentlyDeleted?.id)
    }

    // spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"
    @Test
    fun bannerCommitsOnceBeforeSendingOnlyTheReviewedChange() = runTest {
        val attempts = mutableSetOf<String>()
        for (action in ReminderBannerAction.entries) {
            val disk = bannerDisk()
            val scheduler = RecordingAlarmScheduler()
            val probe = FakeRemindersProbe { request ->
                val changed = disk.loadItems().single()
                assertEquals(5, changed.revision)
                assertTrue(attempts.add(request.callId))
                val body = request.bodyJson.orEmpty()
                assertTrue(body.contains(""""expectedRevision":4"""))
                assertTrue(body.contains(""""idempotencyKey":"${request.callId}""""))
                assertFalse(body.contains(banner.title))
                when (action) {
                    ReminderBannerAction.COMPLETE -> {
                        assertTrue(changed.completed)
                        assertEquals("POST", request.method)
                        assertEquals(RemindersApiRoutes.complete(banner.id), request.path)
                        assertEquals(listOf(banner.id), scheduler.cancelled)
                    }
                    ReminderBannerAction.SNOOZE -> {
                        val until = fixedNowMs + 15 * 60_000L
                        assertEquals(until, scheduler.scheduled[banner.id])
                        assertEquals("POST", request.method)
                        assertEquals(RemindersApiRoutes.snooze(banner.id), request.path)
                        assertTrue(body.contains(""""untilMs":$until"""))
                    }
                    ReminderBannerAction.DISMISS -> {
                        assertFalse(changed.completed)
                        assertEquals(listOf(banner.id), scheduler.cancelled)
                        assertEquals("PATCH", request.method)
                        assertEquals(RemindersApiRoutes.item(banner.id), request.path)
                        assertTrue(body.contains(""""notifiedAtMs":$fixedNowMs"""))
                    }
                }
                bannerReply(request, changed.copy(updatedAtMs = fixedNowMs + 1L))
            }
            repeat(2) {
                ReminderAlarmContract.applyBanner(
                    action, banner, 4, fixedNowMs, fixedNowMs - 1L,
                    utcZone, disk, scheduler, RemindersAgentClient(probe),
                )
            }
            assertEquals(1, probe.requests.size)
            assertEquals(5, disk.loadRevisions().items[banner.id])
            assertEquals(fixedNowMs + 1L, disk.loadItems().single().updatedAtMs)
        }
    }

    // spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"
    @Test
    fun bannerIgnoresStaleTapsAndNeverSendsDeviceOrUnacknowledgedRows() = runTest {
        val scheduler = RecordingAlarmScheduler()
        val disk = bannerDisk()
        val probe = FakeRemindersProbe()
        suspend fun act(revision: Int, occurrence: Long, client: RemindersAgentClient?) {
            ReminderAlarmContract.applyBanner(
                ReminderBannerAction.COMPLETE, banner, revision, occurrence, fixedNowMs, utcZone, disk, scheduler, client,
            )
        }
        val agent = RemindersAgentClient(probe)
        act(3, fixedNowMs, agent)
        act(4, fixedNowMs - 1L, agent)
        assertEquals(banner, disk.loadItems().single())
        assertTrue(scheduler.cancelled.isEmpty())
        act(4, fixedNowMs, null)
        assertTrue(disk.loadItems().single().completed)
        disk.commitSnapshot(emptyList(), listOf(banner), ReminderRevisions())
        act(4, fixedNowMs, agent)
        assertTrue(disk.loadItems().single().completed)
        assertTrue(probe.requests.isEmpty())
    }

    // spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"
    @Test
    fun lateBannerReplyCannotCrossAnOwnerChangeOrReplaceANewerEdit() = runTest {
        for (changeOwner in listOf(true, false)) {
            val disk = bannerDisk()
            lateinit var probe: FakeRemindersProbe
            probe = FakeRemindersProbe { request ->
                val claimed = disk.loadItems().single()
                if (changeOwner) probe.connected = false
                else disk.upsertItem(claimed.copy(title = "Newer edit", revision = 6))
                bannerReply(request, claimed.copy(title = "Late reply"))
            }
            ReminderAlarmContract.applyBanner(
                ReminderBannerAction.COMPLETE, banner, 4, fixedNowMs, fixedNowMs,
                utcZone, disk, RecordingAlarmScheduler(), RemindersAgentClient(probe),
            )
            assertEquals(1, probe.requests.size)
            assertEquals(if (changeOwner) banner.title else "Newer edit", disk.loadItems().single().title)
            assertEquals(4, disk.loadRevisions().items[banner.id])
        }
    }

    // spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"
    @Test
    fun unknownBannerDeliveryDoesNotReplayWhenReopening() = runTest {
        val disk = bannerDisk()
        val probe = FakeRemindersProbe { request ->
            bannerReply(request, disk.loadItems().single()).copy(callId = "unrelated-attempt")
        }
        val scheduler = RecordingAlarmScheduler()
        ReminderAlarmContract.applyBanner(
            ReminderBannerAction.SNOOZE, banner, 4, fixedNowMs, fixedNowMs,
            utcZone, disk, scheduler, RemindersAgentClient(probe),
        )
        scheduler.scheduled.clear()
        newStore(disk, probe, scheduler, owner = "a".repeat(64))
        assertEquals(4, disk.loadRevisions().items[banner.id])
        assertEquals(5, disk.loadItems().single().revision)
        assertEquals(fixedNowMs + 900_000L, scheduler.scheduled[banner.id])
        assertEquals(1, probe.requests.size)
    }

    @Test
    fun agentSyncReconcilesSnapshotAndScheduledTasksAndMirrorsMutations() = runTest {
        val probe = FakeRemindersProbe(connected = true) { frame ->
            when {
                frame.method == "GET" && frame.path == "/api/alpha/reminders" -> BrokerResponseFrame(
                    callId = frame.callId,
                    status = 200,
                    bodyJson = """
                        {
                          "version": 4,
                          "updatedAtMs": 1796738000000,
                          "lists": [
                            {"id":"default","name":"Reminders","color":"accent","icon":"list","isDefault":true,"order":0,"createdAtMs":1,"updatedAtMs":1},
                            {"id":"work","name":"Work","color":"blue","icon":"work","isDefault":false,"order":1,"createdAtMs":1,"updatedAtMs":1}
                          ],
                          "items": [
                            {
                              "id":"rem-agent-1",
                              "listId":"work",
                              "title":"Call counsel",
                              "notes":"Review clause 4",
                              "dueDate":"2026-12-08",
                              "dueMinute":960,
                              "alertMinutes":0,
                              "recurrence":"none",
                              "priority":"high",
                              "flagged":true,
                              "subtasks":[],
                              "completed":false,
                              "completedAtMs":null,
                              "snoozedUntilMs":null,
                              "notifiedAtMs":null,
                              "agentTaskId":"task-1",
                              "revision":2,
                              "createdAtMs":1,
                              "updatedAtMs":1796738000000
                            }
                          ],
                          "deletedAgentTaskIds": []
                        }
                    """.trimIndent(),
                )
                frame.method == "GET" && frame.path == "/api/scheduled-tasks?ownerVisibleOnly=1" -> BrokerResponseFrame(
                    callId = frame.callId,
                    status = 200,
                    bodyJson = """
                        {
                          "tasks": [
                            {
                              "taskId":"orphan",
                              "kind":"personal-assistant.reminder",
                              "ownerVisible":true,
                              "state":{"status":"scheduled"},
                              "promptInstructions":"Do not recreate the removed row",
                              "metadata":{"alphaReminderId":"deleted-row"}
                            },
                            {
                              "taskId":"ambiguous",
                              "kind":"personal-assistant.reminder",
                              "state":{"status":"scheduled"},
                              "promptInstructions":"Missing visibility"
                            },
                            {
                              "taskId":"failed",
                              "kind":"personal-assistant.reminder",
                              "ownerVisible":true,
                              "state":{"status":"failed"},
                              "promptInstructions":"Failed task"
                            },
                            {
                              "taskId":"invalid-trigger",
                              "state":{"status":"scheduled"},
                              "kind":"personal-assistant.reminder",
                              "ownerVisible":true,
                              "promptInstructions":"Out of range",
                              "trigger":{"kind":"once","atIso":"+1000000000-12-31T23:59:59.999999999Z"}
                            },
                            {
                              "taskId":"task-2",
                              "kind":"personal-assistant.reminder",
                              "ownerVisible":true,
                              "promptInstructions":"Pick up passport",
                              "state":{"status":"scheduled"},
                              "trigger":{"kind":"once","atIso":"2026-12-09T15:30:00Z"},
                              "metadata":{"title":"Pick up passport","body":"Bring receipt","priority":"medium"}
                            }
                          ]
                        }
                    """.trimIndent(),
                )
                frame.method == "POST" && frame.path == "/api/alpha/reminders/items" -> BrokerResponseFrame(
                    callId = frame.callId,
                    status = 201,
                    bodyJson = """{"item":{"id":"rem-local","title":"Book train"}}""",
                )
                frame.method == "POST" && frame.path.endsWith("/snooze") -> BrokerResponseFrame(
                    callId = frame.callId,
                    status = 200,
                    bodyJson = """{"item":{"id":"rem-agent-1","title":"Call counsel"}}""",
                )
                else -> BrokerResponseFrame(frame.callId, 200, "{}")
            }
        }
        val scheduler = RecordingAlarmScheduler()
        val store = newStore(probe = probe, scheduler = scheduler)

        assertTrue(store.syncWithAgent())
        assertEquals(2, store.uiState.value.lists.size)
        assertEquals(2, store.uiState.value.items.size)
        assertTrue(store.uiState.value.items.any { it.id == "rem-agent-1" && it.flagged })
        assertTrue(store.uiState.value.items.any { it.agentTaskId == "task-2" && it.title == "Pick up passport" && it.dueDate == "2026-12-09" })
        assertTrue(scheduler.scheduled.containsKey("rem-agent-1"))

        store.createReminder(title = "Book train", dueDate = "2026-12-09", dueMinute = 600)
        assertTrue(probe.requests.any { it.method == "POST" && it.path == "/api/alpha/reminders/items" && it.bodyJson!!.contains("Book train") })

        store.snoozeReminder("rem-agent-1", 15)
        assertTrue(probe.requests.any { it.method == "POST" && it.path == "/api/alpha/reminders/items/rem-agent-1/snooze" })
    }

    // spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front"
    @Test
    fun listChoiceRetiresBehindTheDockOrWhenItsOwnerChanges() = runTest {
        val disk = InMemoryRemindersPersistence()
        disk.replaceAllLists(disk.loadLists() + ReminderList(id = "other", name = "Private list", order = 1))
        var current = true
        val store = newStore(disk, owner = "a".repeat(64), current = { current })
        store.openNewEditor()
        store.setEditorPage(ReminderEditorPage.LIST)
        val state = store.uiState.value
        val frames = RemindersScreenFrames()
        val assistant = Any()
        val actions = ScreenActions<Any, RemindersScreenFrame> { frame ->
            store.remindersScreenSurface(frame) { error("A stale choice must not reach confirmation") }
        }
        val second = "Select list in position 2"
        val viewport = Rect(0f, 80f, 320f, 616f)
        fun frame(bottom: Float): RemindersScreenFrame {
            val row = Rect(16f, bottom - 58f, 304f, bottom)
            val visible = buildSet {
                add(REMINDERS_BACK_LABEL)
                if (row.insideReminderEditor(viewport, 528f)) add(second)
            }
            return requireNotNull(frames.capture(state, visible, store.editorToday()))
        }
        val offered = requireNotNull(actions.offer(assistant, frame(528f))).targets.single { it.label == second }
        val covered = frame(529f)
        assertEquals(false, actions.perform(assistant, covered, offered.id, ScreenInput.Press))
        assertFalse(requireNotNull(actions.offer(assistant, covered)).targets.any { it.label == second })
        val shown = frame(528f)
        val restored = requireNotNull(actions.offer(assistant, shown)).targets.single { it.label == second }
        current = false
        assertEquals(false, actions.perform(assistant, shown, restored.id, ScreenInput.Press))
        assertSame(state, store.uiState.value)
    }

    // spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front"
    @Test
    fun screenActionsContextAndAgentOpenWorkEndToEnd() = runTest {
        val scheduler = RecordingAlarmScheduler()
        val persistence = InMemoryRemindersPersistence()
        var now = fixedNowMs
        val store = newStore(persistence, scheduler = scheduler, nowProvider = { now })
        val assistant = Any()
        val frames = RemindersScreenFrames()
        val overview = setOf(
            REMINDERS_SEARCH_LABEL, REMINDERS_NEW_LABEL, REMINDERS_NEW_LIST_LABEL, ReminderSmartView.TODAY.label,
            DEFAULT_REMINDER_LIST_NAME,
        )
        var visibleAfter = overview
        var rowsAfter = emptyList<ReminderRow>()
        var rendered = requireNotNull(frames.capture(store.uiState.value, visibleAfter, store.editorToday()))
        val actions = ScreenActions<Any, RemindersScreenFrame> { frame ->
            store.remindersScreenSurface(frame) { matches ->
                rendered = requireNotNull(frames.capture(store.uiState.value, visibleAfter, store.editorToday(), rowsAfter))
                if (matches(rendered)) true else null
            }
        }
        fun offer() = requireNotNull(actions.offer(assistant, rendered))
        suspend fun press(label: String) =
            actions.perform(assistant, rendered, offer().targets.single { it.role == "button" && it.label == label }.id, ScreenInput.Press)
        suspend fun fill(label: String, value: String) =
            actions.perform(assistant, rendered, offer().targets.single { it.role == "field" && it.label == label }.id, ScreenInput.Fill(value))

        assertEquals("reminders-overview", offer().layer)
        assertFalse(offer().targets.any { it.label == REMINDERS_QUICK_ADD_LABEL || it.label == "Add quick reminder" })
        val originalLists = store.uiState.value.lists
        val defaultList = originalLists.single()
        val offscreen = offer().targets.single { it.label == DEFAULT_REMINDER_LIST_NAME }
        rendered = requireNotNull(frames.capture(store.uiState.value, overview - DEFAULT_REMINDER_LIST_NAME, store.editorToday()))
        assertEquals(false, actions.perform(assistant, rendered, offscreen.id, ScreenInput.Press))
        assertFalse(offer().targets.any { it.label == DEFAULT_REMINDER_LIST_NAME })
        rendered = requireNotNull(frames.capture(store.uiState.value, overview, store.editorToday()))
        val staleList = offer().targets.single { it.label == DEFAULT_REMINDER_LIST_NAME }
        for (lists in listOf(
            listOf(defaultList, defaultList.copy(id = "other", name = " reminders ", isDefault = false)),
            listOf(defaultList.copy(name = "Private errands")),
            listOf(defaultList.copy(isDefault = false)),
        )) {
            persistence.replaceAllLists(lists)
            store.reloadLocal()
            assertEquals(false, actions.perform(assistant, rendered, staleList.id, ScreenInput.Press))
            rendered = requireNotNull(frames.capture(store.uiState.value, overview + "Private errands", store.editorToday()))
            assertFalse(offer().targets.any { it.label == DEFAULT_REMINDER_LIST_NAME || it.label == "Private errands" })
        }
        persistence.replaceAllLists(originalLists)
        store.reloadLocal()
        rendered = requireNotNull(frames.capture(store.uiState.value, overview, store.editorToday()))
        assertEquals(false, actions.perform(assistant, rendered, staleList.id, ScreenInput.Press))
        assertEquals(ReminderNavView.Overview, store.uiState.value.navView)
        val newList = setOf(REMINDERS_LIST_NAME_LABEL, REMINDERS_CLOSE_LIST_LABEL)
        visibleAfter = newList + overview + "Create list"
        assertEquals(true, press(REMINDERS_NEW_LIST_LABEL))
        assertEquals("reminders-new-list", offer().layer)
        assertEquals(newList, offer().targets.map { it.label }.toSet())
        assertEquals(true, fill(REMINDERS_LIST_NAME_LABEL, "Private errands"))
        val unsaved = requireNotNull(rendered.state.listDraft)
        assertEquals("Private errands", unsaved.name)
        val listContext = RemindersContextBuilder.fromState(rendered.state)
        assertEquals("New list", listContext.summary)
        assertTrue(listContext.metadata.isEmpty())
        val staleClose = offer().targets.single { it.label == REMINDERS_CLOSE_LIST_LABEL }
        store.updateListDraft(unsaved.visit) { it.copy(color = "green") }
        rendered = requireNotNull(frames.capture(store.uiState.value, newList, store.editorToday()))
        assertEquals(false, actions.perform(assistant, rendered, staleClose.id, ScreenInput.Press))
        val staleName = offer().targets.single { it.label == REMINDERS_LIST_NAME_LABEL }
        visibleAfter = overview
        assertEquals(true, press(REMINDERS_CLOSE_LIST_LABEL))
        assertNull(store.uiState.value.listDraft)
        visibleAfter = newList
        assertEquals(true, press(REMINDERS_NEW_LIST_LABEL))
        assertEquals(false, actions.perform(assistant, rendered, staleName.id, ScreenInput.Fill("Stale")))
        assertEquals("", store.uiState.value.listDraft?.name)
        visibleAfter = overview
        assertEquals(true, press(REMINDERS_CLOSE_LIST_LABEL))
        assertEquals(originalLists, store.uiState.value.lists)
        visibleAfter = visibleAfter + REMINDERS_CLEAR_SEARCH_LABEL
        assertNull(fill(REMINDERS_SEARCH_LABEL, "unmounted"))
        visibleAfter = visibleAfter + REMINDERS_NO_MATCHES
        assertEquals(true, fill(REMINDERS_SEARCH_LABEL, "espresso"))
        assertEquals("reminders-search", offer().layer)
        assertFalse(offer().targets.any { it.label == DEFAULT_REMINDER_LIST_NAME })
        assertEquals("espresso", store.uiState.value.searchQuery)
        assertEquals(true, press(REMINDERS_CLEAR_SEARCH_LABEL))

        val listControls = setOf(REMINDERS_BACK_LABEL, REMINDERS_NEW_LABEL, REMINDERS_FILTERS_LABEL, REMINDERS_QUICK_ADD_LABEL, "Today", "Tomorrow")
        visibleAfter = listControls - REMINDERS_BACK_LABEL
        assertNull(press(DEFAULT_REMINDER_LIST_NAME))
        rendered = requireNotNull(frames.capture(store.uiState.value, listControls, store.editorToday()))
        visibleAfter = overview
        assertEquals(true, press(REMINDERS_BACK_LABEL))
        visibleAfter = listControls
        assertEquals(true, press(DEFAULT_REMINDER_LIST_NAME))
        assertEquals(ReminderNavView.CustomList(DEFAULT_REMINDER_LIST_ID), store.uiState.value.navView)
        assertEquals(DEFAULT_REMINDER_LIST_ID, store.uiState.value.selectedListId)
        assertEquals("reminders-list", offer().layer)
        assertEquals(originalLists, store.uiState.value.lists)
        val originalList = store.uiState.value
        val menu = setOf("Due date", "Priority", "All priorities", "High priority", "Clear completed")
        visibleAfter = menu + "Show completed"
        assertEquals(true, press(REMINDERS_FILTERS_LABEL))
        val choices = offer().targets
        assertEquals(setOf("Due date", "All priorities"), choices.filter { it.role == "selected" }.map { it.label }.toSet())
        assertEquals(setOf("Priority", "High priority", "Show completed"), choices.filter { it.role == "button" }.map { it.label }.toSet())
        for (row in choices.filter { it.role == "selected" }) {
            assertEquals(false, actions.perform(assistant, rendered, row.id, ScreenInput.Press))
        }
        val show = choices.single { it.label == "Show completed" }
        visibleAfter = listControls
        assertEquals(true, press("Show completed"))
        assertEquals(originalList.copy(showCompleted = true), store.uiState.value)
        visibleAfter = menu + "Hide completed"
        assertEquals(true, press(REMINDERS_FILTERS_LABEL))
        assertEquals(false, actions.perform(assistant, rendered, show.id, ScreenInput.Press))
        assertFalse(offer().targets.any { it.label == "Show completed" })
        visibleAfter = listControls
        assertEquals(true, press("Hide completed"))
        assertEquals(originalList, store.uiState.value)
        visibleAfter = menu
        assertEquals(true, press(REMINDERS_FILTERS_LABEL))
        assertFalse(offer().targets.any { it.label == "Show completed" })
        visibleAfter = listControls
        assertEquals(true, press("High priority"))
        assertEquals(originalList.copy(priorityFilter = ReminderPriority.HIGH), store.uiState.value)
        visibleAfter = menu
        assertEquals(true, press(REMINDERS_FILTERS_LABEL))
        assertEquals("selected", offer().targets.single { it.label == "High priority" }.role)
        visibleAfter = listControls
        assertEquals(true, press("All priorities"))
        assertEquals(originalList, store.uiState.value)
        visibleAfter = overview
        assertEquals(true, press(REMINDERS_BACK_LABEL))
        visibleAfter = listControls
        assertEquals(true, press(ReminderSmartView.TODAY.label))
        assertEquals("reminders-list", offer().layer)
        visibleAfter = setOf(ReminderSortKey.TITLE.label, "High priority", "Clear completed", "Show completed")
        assertEquals(true, press(REMINDERS_FILTERS_LABEL))
        assertEquals("reminders-filters", offer().layer)
        assertEquals(setOf(ReminderSortKey.TITLE.label, "High priority"), offer().targets.map { it.label }.toSet())
        visibleAfter = listControls
        assertEquals(true, press(ReminderSortKey.TITLE.label))
        assertEquals(ReminderSortKey.TITLE, store.uiState.value.sortKey)

        assertEquals(true, fill(REMINDERS_QUICK_ADD_LABEL, "Buy espresso beans"))
        assertEquals("Buy espresso beans", store.uiState.value.quickTitle)
        suspend fun switchAndClearQuickDay() {
            val quick = store.uiState.value
            fun day(label: String, on: Boolean) =
                offer().targets.single { it.label == label && it.role == (if (on) "toggle-on" else "toggle-off") }
            val clippedDay = day("Tomorrow", false)
            rendered = requireNotNull(frames.capture(quick, listControls - "Tomorrow", store.editorToday()))
            assertEquals(false, actions.perform(assistant, rendered, clippedDay.id, ScreenInput.Press))
            assertFalse(offer().targets.any { it.label == "Tomorrow" })
            val yesterday = day("Today", false)
            now += 86_400_000L
            assertEquals(false, actions.perform(assistant, rendered, yesterday.id, ScreenInput.Press))
            assertSame(quick, store.uiState.value)
            now = fixedNowMs
            rendered = requireNotNull(frames.capture(quick, listControls, store.editorToday()))
            val tomorrow = day("Tomorrow", false)
            assertEquals(true, actions.perform(assistant, rendered, tomorrow.id, ScreenInput.Press))
            assertEquals(quick.copy(quickPreset = QuickReminderDay.TOMORROW), store.uiState.value)
            assertEquals(false, actions.perform(assistant, rendered, tomorrow.id, ScreenInput.Press))
            val today = day("Today", false)
            assertEquals(true, actions.perform(assistant, rendered, today.id, ScreenInput.Press))
            assertEquals(quick.copy(quickPreset = QuickReminderDay.TODAY), store.uiState.value)
            val reset = day("Today", true)
            assertEquals(true, actions.perform(assistant, rendered, reset.id, ScreenInput.Press))
            assertEquals(quick, store.uiState.value)
            assertTrue(scheduler.scheduled.isEmpty())
            assertTrue(store.uiState.value.items.isEmpty())
            assertFalse(offer().targets.any { it.label == "Add" || it.label == "Add quick reminder" })
        }
        switchAndClearQuickDay()
        val seeded = requireNotNull(store.quickCreateFromInput(null))
        assertEquals(1, store.uiState.value.items.size)
        rendered = requireNotNull(frames.capture(store.uiState.value, listControls, store.editorToday()))

        val originalAlarms = scheduler.scheduled.toMap()
        val originalCancellations = scheduler.cancelled.toList()
        val timingControls = setOf(
            "Date", "Time", "Today", "Tomorrow", "Next week", "9:00 AM", "12:00 PM", "3:00 PM", "6:00 PM",
            "Pick date", "Pick time", "Save",
        )
        val editorControls = timingControls + setOf(
            REMINDERS_BACK_LABEL, REMINDERS_TITLE_LABEL, REMINDERS_NOTES_LABEL, ReminderEditorPage.PRIORITY.title,
            ReminderEditorPage.REPEAT.title, ReminderEditorPage.ALERT.title, ReminderEditorPage.LIST.title,
        )
        visibleAfter = editorControls
        assertEquals(true, press(REMINDERS_NEW_LABEL))
        val draft = requireNotNull(store.uiState.value.editorDraft)
        assertEquals("reminders-editor", offer().layer)
        assertFalse(draft.changed)
        visibleAfter = setOf(REMINDERS_BACK_LABEL, "Low")
        assertEquals(true, press(ReminderEditorPage.PRIORITY.title))
        visibleAfter = editorControls
        assertEquals(true, press("Low"))
        assertEquals(draft.copy(priority = ReminderPriority.LOW, changed = true), rendered.state.editorDraft)
        assertEquals(true, fill(REMINDERS_TITLE_LABEL, "A local draft"))
        assertFalse(offer().targets.any { it.label in setOf("Pick date", "Pick time", "Save", "Today", "9:00 AM") })
        val staleTime = offer().targets.single { it.label == "Time" }
        assertEquals(true, press("Tomorrow"))
        assertEquals("2026-12-09", store.uiState.value.editorDraft?.dueDate)
        assertEquals(false, actions.perform(assistant, rendered, staleTime.id, ScreenInput.Press))
        assertEquals(true, press("Next week"))
        assertEquals("2026-12-15", store.uiState.value.editorDraft?.dueDate)
        assertEquals(true, press("Time"))
        assertEquals(540, store.uiState.value.editorDraft?.dueMinute)
        assertFalse(offer().targets.any { it.label == "9:00 AM" })
        assertEquals(true, press("3:00 PM"))
        assertEquals(900, store.uiState.value.editorDraft?.dueMinute)
        assertEquals(true, press("Date"))
        assertNull(store.uiState.value.editorDraft?.dueDate)
        assertNull(store.uiState.value.editorDraft?.dueMinute)
        assertNull(store.uiState.value.editorDraft?.alertMinutes)
        assertFalse(offer().targets.any { it.label == "Next week" || it.label == "6:00 PM" })
        assertEquals(true, press("Time"))
        assertEquals("2026-12-08", store.uiState.value.editorDraft?.dueDate)
        assertEquals(0, store.uiState.value.editorDraft?.alertMinutes)
        assertEquals(true, press("Time"))
        assertNull(store.uiState.value.editorDraft?.dueMinute)
        val oldTitle = offer().targets.single { it.label == REMINDERS_TITLE_LABEL }
        visibleAfter = setOf(REMINDERS_BACK_LABEL)
        assertNull(fill(REMINDERS_NOTES_LABEL, "Line one\nLine two"))
        assertEquals("Line one\nLine two", store.uiState.value.editorDraft?.notes)
        assertEquals(false, actions.perform(assistant, rendered, oldTitle.id, ScreenInput.Fill("Stale")))

        rendered = requireNotNull(frames.capture(store.uiState.value, editorControls, store.editorToday()))
        assertEquals(true, press(ReminderEditorPage.PRIORITY.title))
        assertEquals("reminders-editor-priority", offer().layer)
        visibleAfter = editorControls
        assertEquals(true, press(REMINDERS_BACK_LABEL))
        assertEquals(draft.visit, store.uiState.value.editorDraft?.visit)
        assertEquals("A local draft", store.uiState.value.editorDraft?.title)

        val beforeChoices = requireNotNull(store.uiState.value.editorDraft)
        visibleAfter = setOf(REMINDERS_BACK_LABEL, "High", "Low", "Daily")
        assertEquals(true, press(ReminderEditorPage.PRIORITY.title))
        assertFalse(offer().targets.any { it.label == "Medium" || it.label == "Daily" })
        val stalePriority = offer().targets.single { it.label == "Low" }
        visibleAfter = editorControls
        assertEquals(true, press("High"))
        assertEquals(false, actions.perform(assistant, rendered, stalePriority.id, ScreenInput.Press))
        assertEquals(beforeChoices.copy(priority = ReminderPriority.HIGH), store.uiState.value.editorDraft)
        visibleAfter = setOf(REMINDERS_BACK_LABEL, "Every 3 months", "High")
        assertEquals(true, press(ReminderEditorPage.REPEAT.title))
        assertFalse(offer().targets.any { it.label == "High" })
        visibleAfter = editorControls
        assertEquals(true, press("Every 3 months"))
        visibleAfter = setOf(REMINDERS_BACK_LABEL, "15 minutes before")
        assertEquals(true, press(ReminderEditorPage.ALERT.title))
        visibleAfter = editorControls
        assertEquals(true, press("15 minutes before"))
        assertEquals(beforeChoices.copy(priority = ReminderPriority.HIGH, recurrence = ReminderRecurrence.QUARTERLY,
            alertMinutes = 15), store.uiState.value.editorDraft)
        visibleAfter = setOf(REMINDERS_BACK_LABEL, "High", "Private list")
        assertEquals(true, press(ReminderEditorPage.LIST.title))
        assertEquals(REMINDERS_BACK_LABEL, offer().targets.single().label)
        visibleAfter = editorControls
        assertEquals(true, press(REMINDERS_BACK_LABEL))

        visibleAfter = listControls
        assertEquals(true, press(REMINDERS_BACK_LABEL))
        assertNull(store.uiState.value.editorDraft)
        assertEquals(listOf(seeded), store.uiState.value.items)

        val saved = ReminderRow(1, seeded)
        val savedLabel = "Open reminder in position 1"
        assertFalse(offer().targets.any { it.label == savedLabel })
        store.updateQuickTitle("Still drafting")
        rendered = requireNotNull(frames.capture(store.uiState.value, listControls, store.editorToday(), listOf(saved)))
        visibleAfter = editorControls
        assertEquals(true, press(savedLabel))
        val opened = requireNotNull(rendered.state.editorDraft)
        assertEquals(seeded.id, opened.editingItemId)
        assertEquals(seeded.revision, opened.originalRevision)
        val snapshot = RemindersContextBuilder.fromState(rendered.state)
        assertNull(snapshot.focusedEntityId)
        assertFalse(snapshot.toBoundedSnapshotJson().contains(seeded.title))
        assertFalse(snapshot.toBoundedSnapshotJson().contains(seeded.id))
        visibleAfter = listControls
        rowsAfter = listOf(saved)
        assertEquals(true, press(REMINDERS_BACK_LABEL))
        assertEquals("Still drafting", rendered.state.quickTitle)
        visibleAfter = overview
        rowsAfter = emptyList()
        assertEquals(true, press(REMINDERS_BACK_LABEL))
        val results = setOf(REMINDERS_SEARCH_LABEL, REMINDERS_CLEAR_SEARCH_LABEL, REMINDERS_NEW_LABEL)
        visibleAfter = results
        assertNull(fill(REMINDERS_SEARCH_LABEL, "beans"))
        rowsAfter = listOf(saved)
        assertEquals(true, fill(REMINDERS_SEARCH_LABEL, "espresso"))
        val staleRow = offer().targets.single { it.label == savedLabel }
        store.updateSearch("beans")
        assertEquals(false, actions.perform(assistant, rendered, staleRow.id, ScreenInput.Press))
        assertNull(store.uiState.value.editorDraft)
        val outdated = saved.copy(item = seeded.copy(revision = seeded.revision + 1))
        rendered = requireNotNull(frames.capture(store.uiState.value, results, store.editorToday(), listOf(outdated, saved.copy(position = 2))))
        assertFalse(offer().targets.any { it.label.startsWith("Open reminder") })
        rendered = requireNotNull(frames.capture(store.uiState.value, results, store.editorToday(), listOf(saved)))
        assertEquals(results + savedLabel, offer().targets.map { it.label }.toSet())
        visibleAfter = editorControls
        rowsAfter = emptyList()
        assertEquals(true, press(savedLabel))
        assertEquals(seeded.id, rendered.state.editorDraft?.editingItemId)
        visibleAfter = results
        assertNull(press(REMINDERS_BACK_LABEL))
        rendered = requireNotNull(frames.capture(store.uiState.value, results, store.editorToday(), listOf(saved)))
        visibleAfter = editorControls
        assertEquals(true, press(savedLabel))
        visibleAfter = results
        rowsAfter = listOf(saved)
        assertEquals(true, press(REMINDERS_BACK_LABEL))
        assertEquals("beans", rendered.state.searchQuery)
        assertEquals(results + savedLabel, offer().targets.map { it.label }.toSet())
        visibleAfter = overview
        rowsAfter = emptyList()
        assertEquals(true, press(REMINDERS_CLEAR_SEARCH_LABEL))
        assertEquals(listOf(seeded), persistence.loadItems())

        val privateList = ReminderList(id = "other", name = "Private list", order = 1)
        val duplicate = privateList.copy(id = "another", order = 2)
        persistence.replaceAllLists(originalLists + privateList + duplicate)
        store.reloadLocal()
        rendered = requireNotNull(frames.capture(store.uiState.value, overview, store.editorToday()))
        visibleAfter = editorControls
        assertEquals(true, press(REMINDERS_NEW_LABEL))
        val undated = requireNotNull(rendered.state.editorDraft)
        assertNull(undated.dueDate)
        val second = "Select list in position 2"
        visibleAfter = setOf(REMINDERS_BACK_LABEL, second, "Private list")
        assertEquals(true, press(ReminderEditorPage.LIST.title))
        assertEquals(setOf(REMINDERS_BACK_LABEL, second), offer().targets.map { it.label }.toSet())
        val pickerContext = RemindersContextBuilder.fromState(rendered.state)
        assertEquals(offer().layer, pickerContext.screen)
        assertEquals("List", pickerContext.summary)
        val oldChoice = offer().targets.single { it.label == second }
        persistence.replaceAllLists(originalLists + privateList.copy(order = 2) + duplicate.copy(order = 1))
        store.reloadLocal()
        assertEquals(false, actions.perform(assistant, rendered, oldChoice.id, ScreenInput.Press))
        assertEquals(undated, store.uiState.value.editorDraft)
        rendered = requireNotNull(frames.capture(store.uiState.value, visibleAfter, store.editorToday()))
        visibleAfter = editorControls
        assertEquals(true, press(second))
        assertEquals(undated.copy(listId = duplicate.id, changed = true), rendered.state.editorDraft)
        assertEquals("reminders-editor", offer().layer)
        visibleAfter = overview
        assertEquals(true, press(REMINDERS_BACK_LABEL))
        assertEquals(listOf(seeded), persistence.loadItems())
        persistence.replaceAllLists(originalLists)
        store.reloadLocal()

        assertTrue(store.openEditEditor(seeded.id))
        visibleAfter = editorControls
        rendered = requireNotNull(frames.capture(store.uiState.value, editorControls, store.editorToday()))
        assertEquals("reminders-edit-editor", offer().layer)
        assertTrue(requireNotNull(store.uiState.value.editorDraft).visit != draft.visit)
        assertEquals(true, fill(REMINDERS_TITLE_LABEL, "Edited locally"))
        assertEquals("Edited locally", store.uiState.value.editorDraft?.title)
        assertEquals("Buy espresso beans", store.uiState.value.items.single().title)

        assertEquals(true, press("Time"))
        visibleAfter = editorControls - "6:00 PM"
        assertNull(press("6:00 PM"))
        assertEquals(1080, store.uiState.value.editorDraft?.dueMinute)
        assertEquals(true, press("Date"))
        assertEquals(true, press("Date"))
        assertEquals("2026-12-08", store.uiState.value.editorDraft?.dueDate)
        visibleAfter = setOf(REMINDERS_BACK_LABEL, "None", "High")
        assertEquals(true, press(ReminderEditorPage.PRIORITY.title))
        visibleAfter = editorControls
        assertEquals(true, press("None"))
        assertEquals("reminders-edit-editor", offer().layer)
        visibleAfter = setOf(REMINDERS_BACK_LABEL, "High")
        assertEquals(true, press(ReminderEditorPage.PRIORITY.title))
        visibleAfter = emptySet()
        assertNull(press("High"))
        assertEquals(ReminderPriority.HIGH, store.uiState.value.editorDraft?.priority)
        assertEquals(listOf(seeded), persistence.loadItems())
        assertEquals(originalAlarms, scheduler.scheduled)
        assertEquals(originalCancellations, scheduler.cancelled)

        val retained = store.uiState.value.editorDraft
        assertFalse(RemindersAgentOpenHandler.apply(store, VerifiedAgentOpen("alpha://reminders/tab/overdue", "c", 1, null, null)))
        assertEquals(retained, store.uiState.value.editorDraft)
        store.closeEditor()
        var replySwitched = false
        val verified = VerifiedAgentOpen(
            uri = "alpha://reminders/tab/overdue",
            claimId = "c-1",
            ticket = 1,
            nonce = "n-1",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, _ -> replySwitched = switched },
        )
        assertTrue(RemindersAgentOpenHandler.apply(store, verified))
        assertTrue(replySwitched)
        assertEquals(ReminderTab.OVERDUE, store.uiState.value.activeTab)
        assertNull(store.uiState.value.editorDraft)
    }

    @Test
    fun civilDateLimitsMatchTheReminderModelAndCannotOverflowAlarmsOrRepeat() {
        val item = ReminderItem(id = "r", title = "Boundary", recurrence = ReminderRecurrence.DAILY)
        for (date in listOf("+999999999-12-31", "-999999999-01-01", "1969-12-31", "2026-02-29", "+10000-01-01")) {
            val invalid = item.copy(dueDate = date)
            assertNull(ReminderTimeMath.parseCivilDate(date))
            assertNull(ReminderTimeMath.dueEpochMs(invalid, utcZone))
            assertFalse(ReminderAlarmContract.canFire(invalid, fixedNowMs, utcZone))
            assertFalse(ReminderTimeMath.isOverdue(invalid, fixedNowMs, utcZone))
            assertNull(ReminderTimeMath.advanceRecurrenceDate(date, ReminderRecurrence.DAILY))
        }
        assertNotNull(ReminderTimeMath.parseCivilDate("1970-01-01"))
        assertEquals("2028-02-29", ReminderTimeMath.addDays("2028-02-28", 1))
        assertEquals("2028-02-28", ReminderTimeMath.addDays("2028-02-28", Long.MAX_VALUE))
        assertEquals("9999-12-31", ReminderTimeMath.addDays("9999-12-31", 1))
        val last = item.copy(dueDate = "9999-12-31", dueMinute = 1439)
        assertEquals(Instant.parse("9999-12-31T23:59:00Z").toEpochMilli(), ReminderTimeMath.dueEpochMs(last, utcZone))
        assertTrue(ReminderAlarmContract.complete(last, fixedNowMs).completed)
        assertNull(ReminderTimeMath.alertTriggerMs(last.copy(snoozedUntilMs = Long.MAX_VALUE), utcZone))
        assertNull(ReminderTimeMath.alertTriggerMs(last.copy(dueMinute = -1), utcZone))
        assertNull(ReminderTimeMath.parseIsoToLocalDateAndMinute(Instant.MAX.toString(), utcZone))
        assertNull(ReminderTimeMath.parseIsoToLocalDateAndMinute(Instant.MIN.toString(), utcZone))
        assertNull(ReminderTimeMath.parseIsoToLocalDateAndMinute("9999-12-31T23:59:00Z", ZoneId.of("+01:00")))
    }

    @Test
    fun invalidTimingAndQuickAddPreserveDraftAndDatePresetsRespectNoAlert() = runTest {
        var now = fixedNowMs
        val store = newStore(nowProvider = { now })
        store.openNewEditor("Check", "2028-02-29", 900)
        store.updateEditorDraft { it.copy(recurrence = ReminderRecurrence.WEEKLY, alertMinutes = null) }
        val draft = requireNotNull(store.uiState.value.editorDraft)
        val today = store.editorToday()
        val cleared = draft.withDate(false, today)
        assertNull(cleared.dueDate)
        assertNull(cleared.dueMinute)
        assertNull(cleared.alertMinutes)
        assertEquals(ReminderRecurrence.NONE, cleared.recurrence)
        assertNull(draft.withTime(false, today).withTime(true, today).alertMinutes)
        val visible = setOf(REMINDERS_DATE_LABEL, "Due date (YYYY-MM-DD)")
        val frame = requireNotNull(RemindersScreenFrames().capture(store.uiState.value, visible, today))
        val surface = requireNotNull(store.remindersScreenSurface(frame) { true })
        assertEquals(listOf(REMINDERS_DATE_LABEL), surface.controls.map { it.label })
        store.updateEditorDraft { it.copy(dueDate = "+999999999-12-31") }
        assertNull(store.saveEditorDraft())
        assertNotNull(store.uiState.value.editorDraft?.error)
        store.closeEditor()
        store.updateQuickTitle("New")
        assertNull(store.quickCreateFromInput("2026-02-29"))
        assertEquals("New", store.uiState.value.quickTitle)
        assertTrue(store.uiState.value.items.isEmpty())
        store.openCustomList(DEFAULT_REMINDER_LIST_ID)
        store.updateQuickPreset(QuickReminderDay.TOMORROW)
        now = Instant.parse("2026-12-09T00:00:01Z").toEpochMilli()
        assertEquals("2026-12-10", store.quickCreateFromInput()?.dueDate)
        assertNull(store.uiState.value.quickPreset)
    }

    @Test
    fun invalidAgentDatesAndMinutesRefuseOpeningAndTimeUsesCivilHours() {
        val store = newStore()
        fun open(query: String) = RemindersAgentOpenHandler.apply(
            store,
            VerifiedAgentOpen("alpha://reminders/new?$query", "c", 1, null, null),
        )
        assertFalse(open("dueDate=%2B999999999-12-31"))
        assertFalse(open("dueDate=2026-02-29"))
        assertFalse(open("dueMinute=1440"))
        assertFalse(open("time=13pm"))
        assertNull(store.uiState.value.editorDraft)
        assertTrue(open("time=9"))
        assertEquals("2026-12-08", store.uiState.value.editorDraft?.dueDate)
        assertEquals(540, store.uiState.value.editorDraft?.dueMinute)
        store.closeEditor()
        assertTrue(open("dueDate=2028-02-29&dueMinute=9"))
        assertEquals("2028-02-29", store.uiState.value.editorDraft?.dueDate)
        assertEquals(9, store.uiState.value.editorDraft?.dueMinute)
    }

    @Test
    fun malformedSnapshotTimingNeverBecomesAnUndatedOrMistimedReminder() {
        fun snapshot(timing: String) = RemindersJsonCodec.parseSnapshot(
            """{"version":1,"updatedAtMs":1,"lists":[],"items":[{"id":"r","title":"Check",$timing}]}""",
        )
        for (timing in listOf(
            """"dueDate":"+999999999-12-31"""",
            """"dueDate":20281201""",
            """"dueDate":"2028-12-01","dueMinute":1440""",
            """"dueDate":"2028-12-01","dueMinute":3.5""",
            """"dueDate":null,"dueMinute":0""",
            """"snoozedUntilMs":9223372036854775807""",
        )) assertNull(snapshot(timing))
        assertNotNull(snapshot(""""dueDate":null,"dueMinute":null"""))
        assertNotNull(snapshot(""""dueDate":"2028-02-29","dueMinute":1439"""))
    }

    @Test
    fun timeParserAndFormattingHandleClockInputs() {
        assertEquals(14 * 60 + 30, ReminderTimeMath.parseTimeInput("2:30 PM"))
        assertEquals(9 * 60, ReminderTimeMath.parseTimeInput("09:00"))
        assertEquals(0, ReminderTimeMath.parseTimeInput("12:00 am"))
        assertNull(ReminderTimeMath.parseTimeInput("25:99"))
        assertNull(ReminderTimeMath.parseTimeInput("0:15 PM"))
        assertNull(ReminderTimeMath.parseTimeInput("13:15 AM"))
        assertEquals("2:30 PM", ReminderTimeMath.formatMinute(14 * 60 + 30))
    }

    @Test
    fun smartCountsAndViewsMatchRules() = runTest {
        val store = newStore()
        store.createReminder(title = "Past due", dueDate = "2026-12-07", dueMinute = 9 * 60)
        store.createReminder(title = "Today afternoon", dueDate = "2026-12-08", dueMinute = 16 * 60)
        store.createReminder(title = "Tomorrow task", dueDate = "2026-12-09", dueMinute = 9 * 60)
        store.createReminder(title = "Undated note", dueDate = null)
        val completed = store.createReminder(title = "Finished", dueDate = "2026-12-08", dueMinute = 17 * 60)
        store.toggleComplete(completed.id)

        val counts = store.uiState.value.smartCounts
        assertEquals(2, counts.today)
        assertEquals(3, counts.scheduled)
        assertEquals(4, counts.all)
        assertEquals(1, counts.overdue)
        assertEquals(1, counts.completed)

        val scheduledItems = RemindersOrganizer.selectViewItems(
            items = store.uiState.value.items,
            navView = ReminderNavView.Smart(ReminderSmartView.SCHEDULED),
            showCompleted = false,
            priorityFilter = ReminderPriority.NONE,
            sortKey = ReminderSortKey.DUE,
            nowMs = fixedNowMs,
            zone = utcZone,
        )
        val grouped = RemindersOrganizer.groupItemsForView(
            items = scheduledItems,
            navView = ReminderNavView.Smart(ReminderSmartView.SCHEDULED),
            lists = store.uiState.value.lists,
            nowMs = fixedNowMs,
            zone = utcZone,
        )
        assertEquals(listOf("Overdue", "Today", "Tomorrow"), grouped.map { it.heading })

        val due = Instant.parse("2026-12-08T17:00:00Z").toEpochMilli()
        val snoozedEarlyAlert = listOf(ReminderItem(
            id = "early", title = "Call", dueDate = "2026-12-08", dueMinute = 17 * 60, alertMinutes = 60,
            snoozedUntilMs = due - 45 * 60_000L,
        ))
        for ((at, overdue) in listOf(due - 44 * 60_000L to 0, due to 1)) {
            assertEquals(overdue, RemindersOrganizer.computeSmartCounts(snoozedEarlyAlert, at, utcZone).overdue)
            assertEquals(
                RemindersTabCounts(today = 1 - overdue, overdue = overdue),
                RemindersOrganizer.computeTabCounts(snoozedEarlyAlert, null, at, utcZone),
            )
        }
    }

    @Test
    fun customListCrudReassignCascadeAndClearCompletedWork() = runTest {
        val store = newStore()
        val work = requireNotNull(store.createList("Work", color = "green", icon = "work"))
        assertEquals("green", work.color)
        assertEquals("work", work.icon)

        store.openListEditor(work)
        val existing = requireNotNull(store.uiState.value.listDraft)
        val frame = RemindersScreenFrame(store.uiState.value, setOf(REMINDERS_LIST_NAME_LABEL, REMINDERS_CLOSE_LIST_LABEL), store.editorToday())
        assertNull(store.remindersScreenSurface(frame) { true })
        store.updateListDraft(existing.visit) { it.copy(name = "Office", color = "amber", icon = "star") }
        assertNull(store.saveListDraft(existing))
        val renamed = requireNotNull(store.saveListDraft(requireNotNull(store.uiState.value.listDraft)))
        assertEquals("Office", renamed.name)
        assertEquals("amber", renamed.color)

        val item = store.createReminder(title = "Quarterly review", listId = work.id)
        assertTrue(store.deleteList(work.id, ListDeleteMode.REASSIGN_TO_DEFAULT))
        assertEquals(1, store.uiState.value.lists.size)
        assertEquals(DEFAULT_REMINDER_LIST_ID, store.uiState.value.items.single { it.id == item.id }.listId)

        val personal = requireNotNull(store.createList("Personal", color = "rose", icon = "heart"))
        store.createReminder(title = "Buy flowers", listId = personal.id)
        assertTrue(store.deleteList(personal.id, ListDeleteMode.CASCADE_ITEMS))
        assertFalse(store.uiState.value.items.any { it.title == "Buy flowers" })

        assertFalse(store.deleteList(DEFAULT_REMINDER_LIST_ID, ListDeleteMode.CASCADE_ITEMS))

        store.toggleComplete(item.id)
        assertEquals(1, store.clearCompleted())
        assertTrue(store.uiState.value.items.isEmpty())
    }

    @Test
    fun sortKeyTogglesDirectionWhenReselected() = runTest {
        val store = newStore()
        store.createReminder(title = "Beta", dueDate = "2026-12-08")
        store.createReminder(title = "Alpha", dueDate = "2026-12-09")

        assertEquals(ReminderSortKey.DUE, store.uiState.value.sortKey)
        assertTrue(store.uiState.value.sortAscending)

        store.setSortKey(ReminderSortKey.TITLE)
        assertEquals(ReminderSortKey.TITLE, store.uiState.value.sortKey)
        assertTrue(store.uiState.value.sortAscending)
        val ascTitles = RemindersOrganizer.sortItems(
            store.uiState.value.items,
            store.uiState.value.sortKey,
            store.uiState.value.sortAscending,
            utcZone,
        ).map { it.title }
        assertEquals(listOf("Alpha", "Beta"), ascTitles)

        store.setSortKey(ReminderSortKey.TITLE)
        assertFalse(store.uiState.value.sortAscending)
        val descTitles = RemindersOrganizer.sortItems(
            store.uiState.value.items,
            store.uiState.value.sortKey,
            store.uiState.value.sortAscending,
            utcZone,
        ).map { it.title }
        assertEquals(listOf("Beta", "Alpha"), descTitles)
    }

    @Test
    fun syncWithAgentClearsIsSyncingWhenBrokerThrows() = runTest {
        val throwingProbe = FakeRemindersProbe(connected = true) {
            error("broker disconnected mid-call")
        }
        val store = newStore(probe = throwingProbe)
        assertFalse(store.syncWithAgent())
        assertFalse(store.uiState.value.isSyncing)
    }

    @Test
    fun accountListsUseReadOnlyDiscoveryAndPreserveAccessWhenTheResidentCannotConfirmEmptiness() = runTest {
        val probe = FakeRemindersProbe { req ->
            val json = if (req.path == RemindersApiRoutes.BASE) {
                """{"version":1,"updatedAtMs":1,"lists":[],"items":[]}"""
            } else """{"tasks":[]}"""
            BrokerResponseFrame(req.callId, 200, json)
        }
        val result = RemindersAgentClient(probe).fetchSnapshotAndTasks()
        assertEquals(listOf("GET", "GET"), probe.requests.map { it.method })
        assertFalse(result.offersAccountLists())
        assertTrue(result.copy(snapshot = null).offersAccountLists())
        assertTrue(result.copy(tasksAvailable = false).offersAccountLists())
        val account = requireNotNull(result.snapshot)
        assertTrue(result.copy(snapshot = account.copy(lists = listOf(ReminderList("work", "Work")))).offersAccountLists())
        assertTrue(result.copy(snapshot = account.copy(items = listOf(ReminderItem("item", title = "Trip")))).offersAccountLists())
        val task = ScheduledReminderTask("t", "reminder", true, "Trip", "", "scheduled", null, null, null, ReminderPriority.NONE)
        assertTrue(result.copy(scheduledTasks = listOf(task)).offersAccountLists())
        assertFalse(result.copy(scheduledTasks = listOf(task.copy(ownerVisible = false))).offersAccountLists())
    }

    @Test
    fun openingOtherListsRequiresTheCurrentIdleOverview() {
        var current = true
        val store = newStore(current = { current })
        val overview = store.uiState.value
        assertTrue(store.canOpenOtherLists(overview))
        store.openNewEditor()
        assertFalse(store.canOpenOtherLists(overview))
        assertFalse(store.canOpenOtherLists(store.uiState.value))
        store.closeEditor()
        store.openListEditor(null)
        assertFalse(store.canOpenOtherLists(store.uiState.value))
        store.closeListEditor(requireNotNull(store.uiState.value.listDraft))
        assertFalse(overview.copy(recentlyDeleted = ReminderItem("r", title = "Trip")).canLeaveReminderOverview())
        assertFalse(overview.copy(quickTitle = "Draft").canLeaveReminderOverview())
        assertFalse(overview.copy(searchQuery = "Trip").canLeaveReminderOverview())
        current = false
        assertFalse(store.canOpenOtherLists(store.uiState.value))
    }

    @Test
    fun sameSourceRetainsEditorNavigationAndQuickDraftAcrossRefreshAndRebind() = runTest {
        val owner = "a".repeat(64)
        val disk = InMemoryRemindersPersistence()
        val store = newStore(disk, owner = owner)
        val list = requireNotNull(store.createList("Later"))
        store.openCustomList(list.id)
        store.updateSearch("Travel")
        store.updateQuickTitle("Pack")
        store.updateQuickPreset(QuickReminderDay.TOMORROW)
        store.openNewEditor()
        store.updateEditorDraft {
            it.copy(title = "Board", notes = "Gate", flagged = true)
        }
        store.setEditorPage(ReminderEditorPage.PRIORITY)
        val before = store.uiState.value
        store.reloadLocal()
        val next = newStore(disk, owner = owner)
        next.restoreInteraction(store)
        next.reloadLocal()
        assertEquals(before.navView, next.uiState.value.navView)
        assertEquals(before.selectedListId, next.uiState.value.selectedListId)
        assertEquals(before.editorDraft, next.uiState.value.editorDraft)
        assertEquals(ReminderEditorPage.PRIORITY, next.uiState.value.editorPage)
        assertEquals("Travel", next.uiState.value.searchQuery)
        assertEquals("Pack", next.uiState.value.quickTitle)
        assertEquals(QuickReminderDay.TOMORROW, next.uiState.value.quickPreset)
        assertTrue(disk.loadItems().isEmpty())
        next.closeEditor()
        next.openListEditor(list)
        val editing = requireNotNull(next.uiState.value.listDraft)
        next.updateListDraft(editing.visit) { it.copy(name = "Later edits", color = "orange") }
        val returned = newStore(disk, owner = owner)
        returned.restoreInteraction(next)
        assertEquals(next.uiState.value.listDraft, returned.uiState.value.listDraft)
        assertNull(returned.uiState.value.editorDraft)
    }

    @Test
    fun retiredSourceCannotWriteScheduleTransferDraftOrReplaceWithAgentOpen() = runTest {
        val disk = InMemoryRemindersPersistence()
        val alarm = RecordingAlarmScheduler()
        var current = true
        val store = newStore(disk, scheduler = alarm, owner = "a".repeat(64), current = { current })
        store.openSmartView(ReminderSmartView.TODAY)
        store.openNewEditor()
        store.updateEditorDraft { it.copy(title = "Unsaved") }
        val handoff = VerifiedAgentOpen("alpha://reminders/new?title=Replace", "claim", 1, null, null) { _, _, _, _ -> }
        assertFalse(RemindersAgentOpenHandler.apply(store, handoff))
        assertEquals("Unsaved", store.uiState.value.editorDraft?.title)
        current = false
        assertNull(store.saveEditorDraft())
        assertNull(store.createList("Old list"))
        assertTrue(disk.loadItems().isEmpty())
        assertTrue(alarm.scheduled.isEmpty())
        for (otherOwner in listOf(null, "b".repeat(64))) {
            val replacement = newStore(owner = otherOwner)
            replacement.restoreInteraction(store)
            assertNull(replacement.uiState.value.editorDraft)
            assertEquals(ReminderNavView.Overview, replacement.uiState.value.navView)
            assertEquals("", replacement.uiState.value.quickTitle)
        }
    }

    @Test
    fun lateSyncCannotApplyToRetiredSource() = runTest {
        val disk = InMemoryRemindersPersistence()
        var current = true
        val broker = FakeRemindersProbe { frame ->
            current = false
            val snapshot = """{"version":3,"updatedAtMs":1,"lists":[],"items":[{"id":"stale","title":"Late"}]}"""
            BrokerResponseFrame(frame.callId, 200, snapshot)
        }
        val store = newStore(disk, broker, owner = "a".repeat(64), current = { current })
        assertFalse(store.syncWithAgent())
        assertTrue(disk.loadItems().isEmpty())
        assertEquals(ReminderRevisions(), disk.loadRevisions())
    }

    @Test
    fun failedStaleEditsKeepDraftAndExplicitNoAlertSurvivesSave() = runTest {
        val disk = InMemoryRemindersPersistence()
        val alarm = RecordingAlarmScheduler()
        val store = newStore(disk, scheduler = alarm)
        store.openNewEditor(initialDueDate = "2026-12-12")
        store.updateEditorDraft { it.copy(title = "Quiet reminder", alertMinutes = null) }
        val item = requireNotNull(store.saveEditorDraft())
        assertNull(item.alertMinutes)
        assertTrue(alarm.scheduled.isEmpty())
        assertNull(store.uiState.value.editorDraft)
        assertTrue(store.openEditEditor(item.id))
        store.updateEditorDraft { it.copy(notes = "My edits") }
        disk.upsertItem(item.copy(revision = item.revision + 1, title = "Changed elsewhere"))
        store.reloadLocal()
        assertNull(store.saveEditorDraft())
        assertEquals("My edits", store.uiState.value.editorDraft?.notes)
        assertNotNull(store.uiState.value.editorDraft?.error)
        assertEquals("Changed elsewhere", disk.loadItems().single().title)
    }

    @Test
    fun pendingUploadCannotRepeatSaveOrClearNewEditor() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val broker = object : BinderBrokerProbe by FakeRemindersProbe() {
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame? {
                started.complete(Unit)
                release.await()
                return null
            }
        }
        val store = newStore(probe = broker)
        store.openNewEditor("First")
        val save = async { store.saveEditorDraft() }
        started.await()
        assertNull(store.saveEditorDraft())
        store.openNewEditor("Second")
        release.complete(Unit)
        assertEquals("First", save.await()?.title)
        assertEquals(1, store.uiState.value.items.size)
        assertEquals("Second", store.uiState.value.editorDraft?.title)
    }

    @Test
    fun clearCompletedDeletesEachItemViaDeleteRouteAndStaysDeletedAcrossSync() = runTest {
        val serverItems = LinkedHashMap<String, ReminderItem>()

        fun encodeServerSnapshot(): String {
            val itemsJson = serverItems.values.joinToString(",") { item ->
                """{"id":"${item.id}","listId":"${item.listId}","title":"${item.title}","notes":"","dueDate":null,"dueMinute":null,"priority":"none","flagged":false,"recurrence":"none","completed":${item.completed},"completedAtMs":${item.completedAtMs ?: "null"},"subtasks":[],"createdAtMs":${item.createdAtMs},"updatedAtMs":${item.updatedAtMs},"revision":${item.revision}}"""
            }
            return """{"snapshot":{"version":2,"updatedAtMs":$fixedNowMs,"lists":[{"id":"default","name":"Reminders","color":"blue","icon":"list","isDefault":true,"order":0,"createdAtMs":$fixedNowMs,"updatedAtMs":$fixedNowMs}],"items":[$itemsJson],"deletedAgentTaskIds":[]}}"""
        }

        val probe = FakeRemindersProbe(connected = true) { req ->
            when {
                req.method == "POST" && req.path == RemindersApiRoutes.ITEMS -> {
                    BrokerResponseFrame(req.callId, 200, encodeServerSnapshot())
                }
                req.method == "POST" && req.path.endsWith("/complete") -> {
                    val id = req.path.removePrefix("${RemindersApiRoutes.ITEMS}/").removeSuffix("/complete")
                    serverItems[id]?.let { existing ->
                        serverItems[id] = existing.copy(completed = true, completedAtMs = fixedNowMs)
                    }
                    BrokerResponseFrame(req.callId, 200, encodeServerSnapshot())
                }
                req.method == "DELETE" && req.path.startsWith("${RemindersApiRoutes.ITEMS}/") -> {
                    val id = req.path.removePrefix("${RemindersApiRoutes.ITEMS}/")
                    serverItems.remove(id)
                    BrokerResponseFrame(req.callId, 200, encodeServerSnapshot())
                }
                req.method == "GET" && req.path == RemindersApiRoutes.BASE -> {
                    BrokerResponseFrame(req.callId, 200, encodeServerSnapshot())
                }
                req.method == "GET" && req.path == RemindersApiRoutes.SCHEDULED_TASKS -> {
                    BrokerResponseFrame(req.callId, 200, """{"tasks":[]}""")
                }
                else -> BrokerResponseFrame(req.callId, 404, """{"error":"not_found"}""")
            }
        }

        val persistence = InMemoryRemindersPersistence()
        val store = newStore(persistence = persistence, probe = probe)
        val openItem = ReminderItem(
            id = "rem-open",
            listId = DEFAULT_REMINDER_LIST_ID,
            title = "Keep open",
            createdAtMs = fixedNowMs,
            updatedAtMs = fixedNowMs,
        )
        val doneOne = ReminderItem(
            id = "rem-done-1",
            listId = DEFAULT_REMINDER_LIST_ID,
            title = "Done one",
            completed = true,
            completedAtMs = fixedNowMs,
            createdAtMs = fixedNowMs,
            updatedAtMs = fixedNowMs,
        )
        val doneTwo = ReminderItem(
            id = "rem-done-2",
            listId = DEFAULT_REMINDER_LIST_ID,
            title = "Done two",
            completed = true,
            completedAtMs = fixedNowMs,
            createdAtMs = fixedNowMs,
            updatedAtMs = fixedNowMs,
        )
        serverItems[openItem.id] = openItem
        serverItems[doneOne.id] = doneOne
        serverItems[doneTwo.id] = doneTwo
        persistence.replaceAllItems(listOf(openItem, doneOne, doneTwo))
        assertTrue(store.syncWithAgent())
        assertEquals(3, store.uiState.value.items.size)

        probe.requests.clear()
        assertEquals(2, store.clearCompleted())

        val deletePaths = probe.requests
            .filter { it.method == "DELETE" }
            .map { it.path }
            .toSet()
        assertEquals(
            setOf(
                RemindersApiRoutes.item(doneOne.id),
                RemindersApiRoutes.item(doneTwo.id),
            ),
            deletePaths,
        )
        assertFalse(probe.requests.any { it.path.contains("clear-completed") })
        assertEquals(listOf(openItem.id), store.uiState.value.items.map { it.id })

        assertTrue(store.syncWithAgent())
        assertEquals(listOf(openItem.id), store.uiState.value.items.map { it.id })
    }

    private fun calendarOwner(epoch: Long = 5L) = requireNotNull(ResidentSession.read(
        """{"state":"running","ownerScope":"${"a".repeat(64)}","epoch":$epoch}""",
    ))

    private fun calendarRequest(target: Long? = null, undo: CalendarReminderRequest.Receipt? = null) =
        requireNotNull(CalendarReminderRequest.create(
            calendarOwner(), banner.id, 4L, fixedNowMs, target, undo, utcZone, fixedNowMs, 1_000L,
        ))

    private fun calendarReply(
        request: BrokerRequestFrame, saved: ReminderItem, version: Int = 3, key: String? = null,
    ): BrokerResponseFrame {
        val row = RemindersJsonCodec.encodeRestoreBody(saved).substringAfter(':').dropLast(1)
        val offer = if (key == null) "" else ""","undoCompletion":"$key""""
        val body = """{"item":$row,"snapshot":{"version":$version,"updatedAtMs":$fixedNowMs,"lists":[],"items":[$row]}$offer}"""
        return BrokerResponseFrame(request.callId, 200, body)
    }

    // spec/app/calendar/index.md, "Only the owner can complete or reschedule a selected reminder"
    @Test fun calendarCompletionClearsTheAlarmAndUndoUsesOnlyTheBoundResidentKey() = runTest {
        val disk = bannerDisk()
        val alarms = RecordingAlarmScheduler()
        val done = ReminderAlarmContract.complete(banner, fixedNowMs, utcZone).copy(notifiedAtMs = banner.notifiedAtMs)
        val restored = banner.copy(revision = 6, updatedAtMs = fixedNowMs)
        val key = "11111111-1111-4111-8111-111111111111"
        val probe = FakeRemindersProbe { frame ->
            assertEquals("POST", frame.method)
            if (frame.path == RemindersApiRoutes.complete(banner.id)) {
                assertTrue(frame.bodyJson.orEmpty().contains(""""expectedRevision":4"""))
                calendarReply(frame, done, key = key)
            } else {
                assertEquals(RemindersApiRoutes.restore(banner.id), frame.path)
                assertTrue(frame.bodyJson.orEmpty().contains(""""expectedRevision":5"""))
                assertTrue(frame.bodyJson.orEmpty().contains(key))
                calendarReply(frame, restored, version = 4)
            }
        }
        suspend fun change(request: CalendarReminderRequest, elapsed: Long = 1_000L) = changeFromCalendar(
            request, disk, RemindersAgentClient(probe), alarms, { fixedNowMs }, { elapsed }, { utcZone }, { true },
        )
        val request = calendarRequest()
        val raw = requireNotNull(change(request))
        assertFalse(raw.contains(key))
        assertNull(disk.loadUndo())
        val stored = requireNotNull(disk.loadUndo(UndoSource.CALENDAR))
        val encoded = stored.encode()
        val hold = requireNotNull(CompletionUndo.decode(encoded))
        assertEquals(key, hold.key)
        disk.saveUndo(hold, UndoSource.CALENDAR)
        val reminders = RemindersStore(
            disk, RemindersAgentClient(probe), alarms, { fixedNowMs }, { utcZone },
            ownerScope = request.owner, epoch = request.epoch, elapsedProvider = { 1_000L }, scheduleOnCreate = false,
        )
        assertNull(reminders.uiState.value.completionOffer)
        assertFalse(reminders.undoCompletion(hold.offer))
        assertEquals(1, probe.requests.size)
        assertEquals(done, disk.loadItems().single())
        assertEquals(listOf(banner.id), alarms.cancelled)
        val offer = requireNotNull(request.answer(raw))
        assertTrue(offer.reversible)
        assertNull(CalendarReminderRequest.create(
            calendarOwner(6), banner.id, 4L, fixedNowMs, null, offer, utcZone, fixedNowMs, 1_000L,
        ))
        val undo = calendarRequest(undo = offer)
        assertNull(change(undo, 6_000L))
        for (epoch in listOf(4L, 6L)) {
            val mismatch = CompletionUndo.create(hold.offer, banner, done, request.owner, epoch, key)
            disk.saveUndo(mismatch, UndoSource.CALENDAR)
            assertNull(change(undo))
            assertSame(mismatch, disk.loadUndo(UndoSource.CALENDAR))
        }
        disk.saveUndo(hold, UndoSource.CALENDAR)
        assertNotNull(undo.answer(change(undo)))
        assertNull(disk.loadUndo(UndoSource.CALENDAR))
        assertEquals(restored, disk.loadItems().single())
        assertNull(change(undo))
        assertEquals(2, probe.requests.size)
    }

    // spec/app/calendar/index.md, "Only the owner can complete or reschedule a selected reminder"
    @Test fun aLostCalendarUndoReplyCannotReuseTheKeyOrTakeAnUnrelatedRemindersOffer() = runTest {
        val disk = bannerDisk()
        val alarms = RecordingAlarmScheduler()
        val owner = calendarOwner()
        val other = banner.copy(id = "other")
        disk.upsertItem(other)
        val offline = RemindersStore(
            disk, RemindersAgentClient(FakeRemindersProbe(false)), alarms, { fixedNowMs }, { utcZone },
            ownerScope = owner.ownerScope, elapsedProvider = { 1_000L }, scheduleOnCreate = false,
        )
        assertTrue(offline.toggleComplete(other.id))
        val original = requireNotNull(offline.uiState.value.completionOffer)
        val local = requireNotNull(disk.loadUndo())
        disk.saveUndo(requireNotNull(CompletionUndo.decode(local.encode())))
        val done = ReminderAlarmContract.complete(banner, fixedNowMs, utcZone).copy(notifiedAtMs = banner.notifiedAtMs)
        val key = "11111111-1111-4111-8111-111111111111"
        val probe = FakeRemindersProbe { frame ->
            if (frame.path == RemindersApiRoutes.complete(banner.id)) calendarReply(frame, done, key = key)
            else {
                assertEquals(RemindersApiRoutes.restore(banner.id), frame.path)
                assertNull(disk.loadUndo(UndoSource.CALENDAR))
                null
            }
        }
        suspend fun change(request: CalendarReminderRequest) = changeFromCalendar(
            request, disk, RemindersAgentClient(probe), alarms, { fixedNowMs }, { 1_000L }, { utcZone }, { true },
        )
        val request = calendarRequest()
        val offer = requireNotNull(request.answer(change(request)))
        val held = requireNotNull(disk.loadUndo(UndoSource.CALENDAR))
        for (invalid in listOf("5.5", "\"5\"", "0", "6,\"epoch\":5")) {
            assertNull(CompletionUndo.decode(held.encode().replace("\"epoch\":5", "\"epoch\":$invalid")))
        }
        val undo = calendarRequest(undo = offer)
        assertNull(change(undo))
        assertNull(change(undo))
        assertEquals(2, probe.requests.size)
        assertEquals(original, disk.loadUndo()?.offer)
        assertTrue(offline.undoCompletion(original))
        assertEquals(done, disk.loadItems().single { it.id == banner.id })
        assertFalse(disk.loadItems().single { it.id == other.id }.completed)
    }

    // spec/app/calendar/index.md, "Only the owner can complete or reschedule a selected reminder"
    @Test fun calendarReschedulesOnlyTheReviewedOneTimeItemEvenBeforeRemindersHasOpened() = runTest {
        val disk = InMemoryRemindersPersistence()
        val alarms = RecordingAlarmScheduler()
        val before = banner.copy(completed = true, completedAtMs = fixedNowMs - 1_000, notes = "Private", alertMinutes = 15)
        val saved = before.copy(
            completed = false, completedAtMs = null, updatedAtMs = fixedNowMs, dueMinute = 900,
            notifiedAtMs = null, revision = 6,
        )
        val probe = FakeRemindersProbe { frame ->
            if (frame.method == "GET") calendarReply(frame, before, version = 2) else {
                assertEquals("PATCH", frame.method)
                assertEquals(RemindersApiRoutes.item(before.id), frame.path)
                val body = frame.bodyJson.orEmpty()
                assertTrue(body.contains(""""expectedRevision":4"""))
                assertTrue(body.contains(""""rescheduleCompleted":true"""))
                assertTrue(body.contains(""""alertMinutes":15"""))
                assertTrue(body.contains(""""dueMinute":900"""))
                assertFalse(body.contains(before.notes))
                assertFalse(body.contains(before.title))
                calendarReply(frame, saved)
            }
        }
        val target = fixedNowMs + 3_600_000L
        val request = calendarRequest(target)
        val raw = changeFromCalendar(request, disk, RemindersAgentClient(probe), alarms,
            { fixedNowMs }, { 1_000L }, { utcZone }, { true })
        assertEquals(request.receipt(6, false), raw)
        assertEquals(2, probe.requests.size)
        assertEquals(saved, disk.loadItems().single())
        assertEquals(mapOf(banner.id to target - 900_000L), alarms.scheduled)
    }

    // spec/app/calendar/index.md, "Only the owner can complete or reschedule a selected reminder"
    @Test fun completingANewerRepeatingReminderImportsItsListAndArmsOnlyItsNextOccurrence() = runTest {
        val disk = InMemoryRemindersPersistence()
        val old = banner.copy(revision = 3)
        val offline = banner.copy(id = "other")
        disk.commitSnapshot(emptyList(), listOf(old, offline), ReminderRevisions(1, mapOf(old.id to 3)))
        val alarms = RecordingAlarmScheduler()
        val before = banner.copy(listId = "work", recurrence = ReminderRecurrence.DAILY,
            subtasks = listOf(ReminderSubtask("part", "Review", true)))
        val saved = ReminderAlarmContract.complete(before, fixedNowMs, utcZone)
        val probe = FakeRemindersProbe { frame ->
            val reply = if (frame.method == "GET") calendarReply(frame, before, version = 2)
                else calendarReply(frame, saved)
            reply.copy(bodyJson = reply.bodyJson.orEmpty().replace(""""lists":[]""",
                """"lists":[{"id":"work","name":"Work","updatedAtMs":37}]"""))
        }
        val request = calendarRequest()
        val raw = changeFromCalendar(request, disk, RemindersAgentClient(probe), alarms,
            { fixedNowMs }, { 1_000L }, { utcZone }, { true })
        assertEquals(request.receipt(5, false), raw)
        assertEquals("Work", disk.loadLists().single { it.id == saved.listId }.name)
        assertEquals(37L, disk.loadRevisions().lists[saved.listId])
        assertEquals(setOf(saved, offline), disk.loadItems().toSet())
        assertFalse(saved.subtasks.single().done)
        assertEquals(fixedNowMs, saved.history.single().dueAtMs)
        assertEquals(mapOf(saved.id to fixedNowMs + 86_400_000L), alarms.scheduled)
        assertTrue(alarms.cancelled.isEmpty())
    }

    // spec/app/calendar/index.md, "Only the owner can complete or reschedule a selected reminder"
    @Test fun calendarNeverAcknowledgesAnUnverifiedOrReplacedOccurrence() = runTest {
        for (fault in listOf("lost", "owner", "local", "identity", "history", "revision", "stale", "duplicate", "task", "partial")) {
            val disk = bannerDisk()
            val alarms = RecordingAlarmScheduler()
            val done = ReminderAlarmContract.complete(banner, fixedNowMs, utcZone).copy(notifiedAtMs = banner.notifiedAtMs)
            val newer = banner.copy(revision = 7, title = "Newer")
            var current = true
            val probe = FakeRemindersProbe { frame ->
                val good = calendarReply(frame, done)
                when (fault) {
                    "lost" -> null
                    "owner" -> good.also { current = false }
                    "local" -> good.also { disk.upsertItem(newer) }
                    "identity" -> calendarReply(frame, done.copy(notes = "Unexpected"))
                    "duplicate" -> good.copy(bodyJson = good.bodyJson.orEmpty().replace(
                        """"revision":5""", """"revision":9,"revision":5"""))
                    "task" -> calendarReply(frame, done.copy(agentTaskId = "retired")).let {
                        it.copy(bodyJson = it.bodyJson.orEmpty().replace(""""lists":[]""",
                            """"lists":[],"deletedAgentTaskIds":["retired"]"""))
                    }
                    "partial" -> good.copy(bodyJson = good.bodyJson.orEmpty().replace(""""subtasks":[],""", ""))
                    "history" -> calendarReply(frame, done.copy(history = emptyList()))
                    "revision" -> BrokerResponseFrame(frame.callId, 200,
                        good.bodyJson.orEmpty().replace(""""revision":5""", """"revision":5.0"""))
                    else -> calendarReply(frame, done, version = 2)
                }
            }
            assertNull(changeFromCalendar(calendarRequest(), disk, RemindersAgentClient(probe), alarms,
                { fixedNowMs }, { 1_000L }, { utcZone }, { current }))
            assertEquals(1, probe.requests.size)
            assertEquals(if (fault == "local") newer else banner, disk.loadItems().single())
            assertNull(disk.loadUndo())
            assertNull(disk.loadUndo(UndoSource.CALENDAR))
            assertTrue(alarms.cancelled.isEmpty() && alarms.scheduled.isEmpty())
        }
    }

    // spec/app/calendar/editor.md, "A private quick reminder is sent once, then checked by its own identity"
    @Test fun onlyAnExactNewReminderOrVerifiedLookupCanOwnTheAlarm() = runTest {
        val form = CalendarCreation("2026-12-08", "15:00", "Call", lead = 10, repeat = "weekly")
        val saved = ReminderItem(id = form.id, title = form.title, dueDate = form.day, dueMinute = 900,
            alertMinutes = 10, recurrence = ReminderRecurrence.WEEKLY, revision = 2, agentTaskId = "bound",
            createdAtMs = fixedNowMs, updatedAtMs = fixedNowMs)
        val reads = listOf("checked", "missing", "detached", "message", "rootError", "snapshotError", "conflict")
        for (outcome in reads + listOf("created", "newStore", "replay", "error", "lost", "wrong", "changed", "local")) {
            val checking = outcome in reads
            val request = requireNotNull(CalendarCreateRequest.create(calendarOwner(), form, checking, fixedNowMs, 1_000L, utcZone))
            val disk = InMemoryRemindersPersistence()
            if (outcome == "newStore") {
                disk.commitSnapshot(listOf(RemindersDbSchema.defaultList(5L)), emptyList(), ReminderRevisions(90))
            }
            val alarms = RecordingAlarmScheduler()
            var current = true
            val probe = FakeRemindersProbe { frame ->
                if (checking) {
                    assertEquals("GET", frame.method)
                    assertEquals(RemindersApiRoutes.BASE, frame.path)
                } else {
                    assertEquals("POST", frame.method)
                    assertEquals(RemindersApiRoutes.ITEMS, frame.path)
                    assertTrue(frame.bodyJson.orEmpty().contains(""""createOnly":true"""))
                    assertTrue(frame.bodyJson.orEmpty().contains(form.id))
                }
                assertTrue(alarms.scheduled.isEmpty())
                if (outcome == "changed") current = false
                if (outcome == "local") disk.upsertItem(saved.copy(title = "Local edit"))
                val item = when (outcome) {
                    "wrong" -> saved.copy(notes = "Different")
                    "missing" -> saved.copy(id = "other")
                    "detached" -> saved.copy(revision = 1, agentTaskId = null)
                    else -> saved
                }
                val reply = calendarReply(frame, item)
                val body = when (outcome) {
                    "rootError" -> reply.bodyJson.replaceFirst("{", "{\"error\":\"unavailable\",")
                    "snapshotError" -> reply.bodyJson.replace("\"snapshot\":{", "\"snapshot\":{\"error\":\"offline\",")
                    "newStore" -> reply.bodyJson.replace("\"lists\":[]",
                        "\"lists\":[{\"id\":\"default\",\"name\":\"Reminders\",\"createdAtMs\":9}]")
                    "conflict" -> reply.bodyJson.replaceFirst(form.title, "Another title")
                    else -> reply.bodyJson
                }
                if (outcome == "lost") null else reply.copy(
                    status = if (checking || outcome == "replay") 200 else 201, bodyJson = body,
                    errorCode = if (outcome == "error") "unconfirmed" else null,
                    errorMessage = if (outcome == "message") "Not confirmed" else null,
                )
            }
            val raw = createFromCalendar(request, disk, RemindersAgentClient(probe), alarms,
                { fixedNowMs }, { 1_000L }, { utcZone }, { current })
            assertEquals(1, probe.requests.size)
            if (outcome in listOf("created", "newStore", "checked")) {
                assertEquals(request.receipt, raw)
                assertEquals(saved, disk.loadItems().single())
                assertEquals(mapOf(form.id to fixedNowMs + 3_000_000L), alarms.scheduled)
            } else {
                assertNull(raw)
                assertTrue(alarms.scheduled.isEmpty())
                if (outcome == "local") assertEquals("Local edit", disk.loadItems().single().title)
                else assertTrue(disk.loadItems().isEmpty())
            }
        }
    }
}

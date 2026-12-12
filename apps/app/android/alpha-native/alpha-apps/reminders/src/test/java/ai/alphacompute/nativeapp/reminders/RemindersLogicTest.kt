package ai.alphacompute.nativeapp.reminders

import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemindersLogicTest {
    private val utcZone: ZoneId = ZoneId.of("UTC")
    private val fixedNowMs: Long = Instant.parse("2026-12-08T14:00:00Z").toEpochMilli()

    private class RecordingAlarmScheduler : ReminderAlarmScheduler {
        val scheduled = LinkedHashMap<String, Long>()
        val cancelled = mutableListOf<String>()

        override fun schedule(item: ReminderItem, triggerAtMs: Long) {
            scheduled[item.id] = triggerAtMs
        }

        override fun cancel(itemId: String) {
            scheduled.remove(itemId)
            cancelled += itemId
        }

        override fun syncAll(items: List<ReminderItem>, nowMs: Long, zone: ZoneId) {
            for (item in items) {
                val triggerAt = ReminderTimeMath.alertTriggerMs(item, zone)
                if (triggerAt != null && triggerAt > nowMs && !item.completed) {
                    schedule(item, triggerAt)
                } else {
                    cancel(item.id)
                }
            }
        }
    }

    private class FakeRemindersProbe(
        private val connected: Boolean = true,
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
        nowMs: Long = fixedNowMs,
    ): RemindersStore = RemindersStore(
        persistence = persistence,
        agentClient = RemindersAgentClient(probe),
        alarmScheduler = scheduler,
        nowProvider = { nowMs },
        zoneProvider = { utcZone },
    )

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
    fun screenActionsContextAndAgentOpenWorkEndToEnd() = runTest {
        val scheduler = RecordingAlarmScheduler()
        val persistence = InMemoryRemindersPersistence()
        val store = newStore(persistence, scheduler = scheduler)
        val assistant = Any()
        val frames = RemindersScreenFrames()
        val overview = setOf(REMINDERS_SEARCH_LABEL, REMINDERS_NEW_LABEL, REMINDERS_NEW_LIST_LABEL, ReminderSmartView.TODAY.label)
        var visibleAfter = overview
        var rendered = requireNotNull(frames.capture(store.uiState.value, visibleAfter, store.editorToday()))
        val actions = ScreenActions<Any, RemindersScreenFrame> { frame ->
            store.remindersScreenSurface(frame) { matches ->
                rendered = requireNotNull(frames.capture(store.uiState.value, visibleAfter, store.editorToday()))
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
        assertEquals(true, fill(REMINDERS_SEARCH_LABEL, "espresso"))
        assertEquals("reminders-search", offer().layer)
        assertEquals("espresso", store.uiState.value.searchQuery)
        assertEquals(true, press(REMINDERS_CLEAR_SEARCH_LABEL))

        val listControls = setOf(REMINDERS_BACK_LABEL, REMINDERS_NEW_LABEL, REMINDERS_FILTERS_LABEL, REMINDERS_QUICK_ADD_LABEL)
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
        assertTrue(store.uiState.value.items.isEmpty())
        assertFalse(offer().targets.any { it.label == "Add" || it.label == "Add quick reminder" })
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
    fun timeParserAndFormattingHandleClockInputs() {
        assertEquals(14 * 60 + 30, ReminderTimeMath.parseTimeInput("2:30 PM"))
        assertEquals(9 * 60, ReminderTimeMath.parseTimeInput("09:00"))
        assertEquals(0, ReminderTimeMath.parseTimeInput("12:00 am"))
        assertNull(ReminderTimeMath.parseTimeInput("25:99"))
        assertEquals("2:30 PM", ReminderTimeMath.formatMinute(14 * 60 + 30))
    }

    @Test
    fun smartCountsAndViewsMatchOgRules() = runTest {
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
}

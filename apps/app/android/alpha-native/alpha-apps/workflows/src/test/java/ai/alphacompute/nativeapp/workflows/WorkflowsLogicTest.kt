package ai.alphacompute.nativeapp.workflows

import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkflowsLogicTest {

    private class FakeWorkflowsProbe(
        override val isConnected: Boolean = true,
        private val responder: (BrokerRequestFrame) -> BrokerResponseFrame?,
    ) : BinderBrokerProbe {
        val requests = mutableListOf<BrokerRequestFrame>()

        override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean = isConnected
        override fun unbind() = Unit

        override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame? {
            requests += frame
            return responder(frame)
        }
    }

    @Test
    fun freshStoreStartsEmptyWithoutFakeRoutines() {
        val probe = FakeWorkflowsProbe(isConnected = false) { null }
        val store = WorkflowsStore(WorkflowsAgentClient(probe), InMemoryWorkflowsCachePersistence())
        assertTrue(store.uiState.value.routines.isEmpty())
        assertTrue(store.uiState.value.approvals.isEmpty())
        assertTrue(store.uiState.value.runLogs.isEmpty())
    }

    @Test
    fun scheduleCodecBuildsParsesAndDescribesCronExpressions() {
        assertEquals("30 8 * * 1-5", WorkflowScheduleCodec.buildCron(SchedulePreset.WEEKDAYS, 8, 30))
        assertEquals("0 9 * * *", WorkflowScheduleCodec.buildCron(SchedulePreset.DAILY, 9, 0))
        assertEquals("Weekdays at 8:30 AM", WorkflowScheduleCodec.describeCron("30 8 * * 1-5"))
        assertEquals("Daily at 9:00 AM", WorkflowScheduleCodec.describeCron("0 9 * * *"))
        assertEquals(18 to 45, WorkflowScheduleCodec.parseTimeText("6:45 PM"))
        assertEquals(7 to 5, WorkflowScheduleCodec.parseTimeText("07:05"))
    }

    @Test
    fun refreshLoadsWorkflowsTriggersTasksRunLogsAndPendingApprovals() = runTest {
        var workflowActive = false
        var triggerEnabled = true
        val probe = FakeWorkflowsProbe(isConnected = true) { frame ->
            when {
                frame.method == "GET" && frame.path == WorkflowsApiRoutes.WORKFLOWS -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """
                        {
                          "workflows": [
                            {
                              "id": "monthly-statement",
                              "versionId": "monthly-statement-v3",
                              "name": "Monthly statement",
                              "description": "Summarize statements each month.",
                              "active": $workflowActive,
                              "removed": false,
                              "steps": [{"label": "Read inbox"}, {"label": "Draft brief"}]
                            }
                          ]
                        }
                    """.trimIndent(),
                )
                frame.method == "GET" && frame.path == WorkflowsApiRoutes.TRIGGERS -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """
                        {
                          "triggers": [
                            {
                              "id": "desk-check",
                              "displayName": "Morning Brief",
                              "instructions": "Summarize today's calendar and urgent mail.",
                              "enabled": $triggerEnabled,
                              "revision": 2,
                              "triggerType": "cron",
                              "cronExpression": "0 8 * * 1-5",
                              "timezone": "UTC"
                            }
                          ]
                        }
                    """.trimIndent(),
                )
                frame.method == "GET" && frame.path == WorkflowsApiRoutes.SCHEDULED_TASKS -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """
                        {
                          "tasks": [
                            {
                              "taskId": "weekly-recap",
                              "kind": "recap",
                              "ownerVisible": true,
                              "promptInstructions": "Weekly review",
                              "state": {"status": "scheduled"},
                              "trigger": {"kind": "cron", "expression": "0 17 * * 5", "tz": "UTC"}
                            }
                          ]
                        }
                    """.trimIndent(),
                )
                frame.method == "GET" && frame.path == WorkflowsApiRoutes.APPROVALS_PENDING -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """
                        {
                          "proposals": [
                            {
                              "id": "prop-101",
                              "title": "Send weekly recap email",
                              "summary": "Send summary to team@example.com",
                              "operation": "gmail.send",
                              "target": "Inbox",
                              "state": "pending"
                            }
                          ]
                        }
                    """.trimIndent(),
                )
                frame.method == "GET" && frame.path == "/api/workflow/workflows/monthly-statement/executions" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """
                        {
                          "executions": [
                            {
                              "id": "run-1",
                              "workflowId": "monthly-statement",
                              "workflowVersionId": "monthly-statement-v3",
                              "status": "waiting-approval",
                              "startedAt": "2026-12-08T07:00:00Z",
                              "finished": false,
                              "output": "",
                              "events": [{"type": "NodeStarted", "timestamp": "2026-12-08T07:00:01Z", "nodeId": "preview"}]
                            }
                          ]
                        }
                    """.trimIndent(),
                )
                frame.method == "GET" && frame.path == "/api/workflow/executions/run-1/approvals" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """
                        {
                          "runId": "run-1",
                          "workflowId": "monthly-statement",
                          "workflowVersionId": "monthly-statement-v3",
                          "finished": false,
                          "cancellationRequested": false,
                          "approvals": [
                            {
                              "runId": "run-1",
                              "workflowId": "monthly-statement",
                              "workflowVersionId": "monthly-statement-v3",
                              "nodeId": "preview",
                              "iteration": 0,
                              "requestDigest": "digest-abc",
                              "status": "pending",
                              "title": "Approve statement preview",
                              "operation": "Show preview",
                              "summary": "Review statement output before saving.",
                              "target": "Monthly statement",
                              "supported": true
                            }
                          ]
                        }
                    """.trimIndent(),
                )
                frame.method == "GET" && frame.path == "/api/triggers/desk-check/runs" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """{"runs":[{"startedAt":1796713200000,"finishedAt":1796713210000,"status":"success"}]}""",
                )
                frame.method == "POST" && frame.path == "/api/workflow/workflows/monthly-statement/activate" -> {
                    workflowActive = true
                    BrokerResponseFrame(frame.callId, 200, """{"id":"monthly-statement","active":true}""")
                }
                frame.method == "POST" && frame.path == "/api/workflow/workflows/monthly-statement/run" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """{"submissionId":"sub-1","execution":{"id":"run-2","workflowId":"monthly-statement","workflowVersionId":"monthly-statement-v3","status":"running","startedAt":"2026-12-08T14:05:00Z","finished":false,"output":""}}""",
                )
                frame.method == "PUT" && frame.path == "/api/triggers/desk-check" -> {
                    triggerEnabled = false
                    BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"trigger":{"id":"desk-check","displayName":"Morning Brief","instructions":"Summarize today's calendar and urgent mail.","enabled":false,"revision":3,"triggerType":"cron","cronExpression":"0 8 * * 1-5","timezone":"UTC"}}""",
                    )
                }
                frame.method == "POST" && frame.path == "/api/workflow/executions/run-1/approvals/preview/0" -> BrokerResponseFrame(
                    frame.callId,
                    202,
                    """{"approvals":[]}""",
                )
                frame.method == "POST" && frame.path == "/api/approvals/prop-101/resolve" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """{"ok":true}""",
                )
                frame.method == "POST" && frame.path == "/api/workflow/executions/run-1/cancel" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """{"ok":true}""",
                )
                else -> BrokerResponseFrame(frame.callId, 200, "{}")
            }
        }
        val cache = InMemoryWorkflowsCachePersistence()
        val store = WorkflowsStore(WorkflowsAgentClient(probe), cache)

        assertTrue(store.refreshAll())
        assertEquals(3, store.uiState.value.routines.size)
        assertEquals(2, store.uiState.value.approvals.size)
        assertEquals(2, store.uiState.value.runLogs.size)
        assertEquals(3, cache.loadRoutines().size)

        assertTrue(store.toggleRoutineEnabled("monthly-statement"))
        assertTrue(probe.requests.any { it.method == "POST" && it.path == "/api/workflow/workflows/monthly-statement/activate" })

        assertTrue(store.toggleRoutineEnabled("desk-check"))
        assertTrue(probe.requests.any { it.method == "PUT" && it.path == "/api/triggers/desk-check" && it.bodyJson!!.contains("\"expectedRevision\":2") })

        assertTrue(store.runRoutineNow("monthly-statement"))
        assertTrue(probe.requests.any { it.method == "POST" && it.path == "/api/workflow/workflows/monthly-statement/run" })

        val wfApproval = store.uiState.value.approvals.first { it.source == ApprovalSource.WORKFLOW_EXECUTION }
        assertTrue(store.decideApproval(wfApproval.id, approve = true))
        assertTrue(probe.requests.any { it.path == "/api/workflow/executions/run-1/approvals/preview/0" && it.bodyJson!!.contains("\"approved\":true") })

        assertTrue(store.decideApproval("prop-101", approve = false))
        assertTrue(probe.requests.any { it.path == "/api/approvals/prop-101/resolve" && it.bodyJson!!.contains("\"verdict\":\"Denied\"") })

        assertTrue(store.stopExecution("run-1", "monthly-statement"))
        assertTrue(probe.requests.any { it.path == "/api/workflow/executions/run-1/cancel" })
    }

    @Test
    fun createEditAndDeleteScheduledWorkflowCallsTriggerEndpoints() = runTest {
        var currentTriggerJson: String? = null
        val probe = FakeWorkflowsProbe(isConnected = true) { frame ->
            when {
                frame.method == "POST" && frame.path == WorkflowsApiRoutes.TRIGGERS -> {
                    val triggerJson = """{"id":"evening-wrap","displayName":"Evening wrap","instructions":"Summarize unresolved tasks.","enabled":true,"revision":1,"triggerType":"cron","cronExpression":"0 19 * * *","timezone":"UTC"}"""
                    currentTriggerJson = triggerJson
                    BrokerResponseFrame(frame.callId, 201, """{"trigger":$triggerJson}""")
                }
                frame.method == "PUT" && frame.path == "/api/triggers/evening-wrap" -> {
                    val triggerJson = """{"id":"evening-wrap","displayName":"Evening wrap v2","instructions":"Summarize unresolved tasks and mail.","enabled":true,"revision":2,"triggerType":"cron","cronExpression":"30 19 * * 1-5","timezone":"UTC"}"""
                    currentTriggerJson = triggerJson
                    BrokerResponseFrame(frame.callId, 200, """{"trigger":$triggerJson}""")
                }
                frame.method == "DELETE" && frame.path == "/api/triggers/evening-wrap?expectedRevision=2" -> {
                    currentTriggerJson = null
                    BrokerResponseFrame(frame.callId, 200, """{"ok":true}""")
                }
                frame.method == "GET" && frame.path == WorkflowsApiRoutes.TRIGGERS -> {
                    val arr = currentTriggerJson?.let { "[$it]" } ?: "[]"
                    BrokerResponseFrame(frame.callId, 200, """{"triggers":$arr}""")
                }
                else -> BrokerResponseFrame(frame.callId, 200, """{"workflows":[],"triggers":[],"tasks":[],"proposals":[],"runs":[]}""")
            }
        }
        val store = WorkflowsStore(WorkflowsAgentClient(probe), InMemoryWorkflowsCachePersistence())
        store.openNewTriggerEditor()
        store.updateEditorDraft {
            it.copy(
                displayName = "Evening wrap",
                instructions = "Summarize unresolved tasks.",
                preset = SchedulePreset.DAILY,
                timeInput = "7:00 PM",
            )
        }
        val evening = requireNotNull(store.uiState.value.editorDraft)
        store.updateEditorDraft { it.copy(timeInput = "7:") }
        assertFalse(store.saveEditorDraft())
        store.updateEditorDraft { evening.copy(preset = SchedulePreset.ONCE, onceDate = "2030-02-29") }
        assertFalse(store.saveEditorDraft())
        assertTrue(probe.requests.isEmpty())
        store.updateEditorDraft { evening }
        assertTrue(store.saveEditorDraft())
        assertNull(store.uiState.value.editorDraft)
        assertTrue(probe.requests.any { it.method == "POST" && it.path == "/api/triggers" && it.bodyJson!!.contains("\"cronExpression\":\"0 19 * * *\"") })

        assertTrue(store.openEditTriggerEditor("evening-wrap"))
        store.updateEditorDraft {
            it.copy(
                displayName = "Evening wrap v2",
                instructions = "Summarize unresolved tasks and mail.",
                preset = SchedulePreset.WEEKDAYS,
                timeInput = "19:30",
            )
        }
        assertTrue(store.saveEditorDraft())
        assertTrue(probe.requests.any { it.method == "PUT" && it.path == "/api/triggers/evening-wrap" && it.bodyJson!!.contains("\"expectedRevision\":1") })

        assertTrue(store.deleteTrigger("evening-wrap"))
        assertTrue(probe.requests.any { it.method == "DELETE" && it.path == "/api/triggers/evening-wrap?expectedRevision=2" })
    }

    // spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front"
    @Test
    fun screenActionsContextAndAgentOpenSupportMountedPanelsAndLocalDrafts() = runTest {
        val probe = FakeWorkflowsProbe(isConnected = false) { null }
        val schedule = RoutineItem("quiet", AutomationKind.SCHEDULED_TASK, "Evening", "", enabled = false)
        val cache = InMemoryWorkflowsCachePersistence().apply {
            saveRoutines(listOf(schedule, schedule.copy(id = "active", enabled = true),
                schedule.copy(id = "prompt", kind = AutomationKind.TRIGGER)))
        }
        val store = WorkflowsStore(WorkflowsAgentClient(probe), cache)
        val assistant = Any()
        val frames = WorkflowsScreenFrames()
        val actions = ScreenActions<Any, WorkflowsScreenFrame> { store.workflowsScreenSurface(it, frames) }
        val home = setOf("Filter workflows", "Add to Workflows")
        val add = setOf("Back", "Automation", "Scheduled digest", "More options", "Alarm")
        val editor = setOf("Close editor", "Name", "Instructions", "Save workflow")
        var visible = home
        fun frame() = frames.capture(store.uiState.value, visible)
        fun offer() = requireNotNull(actions.offer(assistant, frame()))
        fun act(label: String, input: ScreenInput = ScreenInput.Press) = async(start = CoroutineStart.UNDISPATCHED) {
            val id = offer().targets.single { it.label == label }.id
            actions.perform(assistant, frame(), id, input)
        }
        fun render(labels: Set<String>) {
            visible = labels
            frame()
        }

        val list = offer()
        assertEquals(home, list.targets.map { it.label }.toSet())
        val stale = list.targets.single { it.label == "Add to Workflows" }.id
        val filters = act("Filter workflows")
        assertFalse(filters.isCompleted)
        render(setOf("Close filters"))
        assertEquals(true, filters.await())
        assertEquals("Close filters", offer().targets.single().label)
        assertEquals(false, actions.perform(assistant, frame(), stale, ScreenInput.Press))
        val close = act("Close filters")
        render(home)
        assertEquals(true, close.await())
        val choices = setOf(
            "Close filters", "All workflows", "Workflows", "Automations", "Schedules", "Approvals", "Run history",
            "All", "Active", "Paused", "Done", "Refresh workflows",
        )
        fun selected() = offer().targets.filter { it.role == "selected" }.map { it.label }.toSet()
        val reopen = act("Filter workflows")
        render(choices)
        assertEquals(true, reopen.await())
        val context = WorkflowsContextBuilder.fromState(store.uiState.value)
        assertEquals("/workflows/filters", context.route)
        assertEquals("workflows-filters", context.screen)
        assertEquals("Workflow filters", context.summary)
        assertTrue(context.metadata.isEmpty())
        assertNull(context.focusedEntityId)
        assertEquals(setOf("All workflows", "All"), selected())
        assertFalse(offer().targets.any { it.label == "Refresh workflows" })
        assertEquals(false, act("All workflows").await())
        val discardedClose = offer().targets.single { it.label == "Close filters" }.id
        val pick = act("Schedules")
        assertFalse(pick.isCompleted)
        render(choices - "Schedules")
        assertFalse(pick.isCompleted)
        render(choices)
        assertEquals(true, pick.await())
        assertEquals(setOf("Schedules", "All"), selected())
        assertFalse(offer().targets.any { it.label == "Close filters" })
        assertEquals(false, actions.perform(assistant, frame(), discardedClose, ScreenInput.Press))
        val paused = act("Paused")
        frames.leave()
        render(choices)
        assertNull(paused.await())
        assertEquals(setOf("Schedules", "Paused"), selected())
        assertEquals(WorkflowFilters(), store.uiState.value.filters)
        store.showPanel(WorkflowsPanel.ADD)
        render(add)
        assertFalse(offer().targets.any { it.label == "Done" })
        store.showPanel(WorkflowsPanel.FILTERS)
        render(choices)
        assertEquals(setOf("Schedules", "Paused"), selected())
        val approvals = act("Approvals")
        render(choices)
        assertEquals(true, approvals.await())
        assertEquals(setOf("Approvals"), selected())
        assertFalse(offer().targets.any { it.label in setOf("All", "Active", "Paused") })
        val restore = act("Schedules")
        render(choices)
        assertEquals(true, restore.await())
        assertEquals(setOf("Schedules", "Paused"), selected())
        val clippedDone = offer().targets.single { it.label == "Done" }.id
        render(choices - "Done")
        assertEquals(false, actions.perform(assistant, frame(), clippedDone, ScreenInput.Press))
        assertFalse(offer().targets.any { it.label == "Done" })
        render(choices)
        val doneId = offer().targets.single { it.label == "Done" }.id
        val done = act("Done")
        render(home - "Filter workflows")
        assertFalse(done.isCompleted)
        render(home)
        assertEquals(true, done.await())
        assertEquals(WorkflowFilters(kind = OgKindFilter.SCHEDULES, status = OgStatusFilter.PAUSED), store.uiState.value.filters)
        assertEquals(listOf(schedule), store.uiState.value.filteredRoutines)
        assertEquals("1", WorkflowsContextBuilder.fromState(store.uiState.value).metadata["routinesCount"])
        assertNull(store.uiState.value.filterDraft)
        assertEquals(false, actions.perform(assistant, frame(), doneId, ScreenInput.Press))
        assertTrue(probe.requests.isEmpty())

        val open = act("Add to Workflows")
        render(add)
        assertEquals(true, open.await())
        assertFalse(offer().targets.any { it.label == "Alarm" })
        val create = act("Automation")
        assertNotNull(store.uiState.value.editorDraft)
        assertFalse(create.isCompleted)
        render(editor)
        assertEquals(true, create.await())
        assertEquals(setOf("Name", "Instructions", "Close editor"), offer().targets.map { it.label }.toSet())
        val fill = act("Name", ScreenInput.Fill("Private routine"))
        assertFalse(fill.isCompleted)
        render(editor)
        assertEquals(true, fill.await())
        assertEquals("Private routine", store.uiState.value.editorDraft?.displayName)
        val beforeEdit = offer()
        val oldClose = beforeEdit.targets.single { it.label == "Close editor" }.id
        val rename = act("Name", ScreenInput.Fill("Revised routine"))
        render(editor)
        assertEquals(true, rename.await())
        assertEquals("Revised routine", store.uiState.value.editorDraft?.displayName)
        assertEquals(false, actions.perform(assistant, frame(), oldClose, ScreenInput.Press))
        val details = act("Instructions", ScreenInput.Fill("First line\nNext line"))
        render(editor)
        assertEquals(true, details.await())
        assertEquals("First line\nNext line", store.uiState.value.editorDraft?.instructions)
        assertEquals(setOf("Name", "Instructions", "Close editor"), offer().targets.map { it.label }.toSet())
        assertTrue(probe.requests.isEmpty())
        val date = "Date (YYYY-MM-DD)"
        val time = "Time (e.g. 09:00 or 8:30 AM)"
        val timing = editor + setOf(date, time)
        render(timing)
        assertEquals(setOf("Name", "Instructions", "Close editor", time), offer().targets.map { it.label }.toSet())
        val daily = requireNotNull(store.uiState.value.editorDraft)
        for (invalid in listOf("", "25:00", "12:60", "13:15 PM", "8:30\nAM")) {
            assertEquals(false, act(time, ScreenInput.Fill(invalid)).await())
            assertEquals(daily, store.uiState.value.editorDraft)
        }
        val timed = act(time, ScreenInput.Fill("8:30 AM"))
        assertFalse(timed.isCompleted)
        render(timing)
        assertEquals(true, timed.await())
        assertEquals(daily.copy(timeInput = "8:30 AM"), store.uiState.value.editorDraft)
        val staleTime = offer().targets.single { it.label == time }.id
        store.updateEditorDraft { it.copy(timeInput = "08:30") }
        render(timing)
        assertEquals(false, actions.perform(assistant, frame(), staleTime, ScreenInput.Fill("18:00")))
        store.updateEditorDraft { it.copy(preset = SchedulePreset.ONCE) }
        render(editor + time)
        assertFalse(offer().targets.any { it.label == date })
        render(timing)
        assertEquals(setOf("Name", "Instructions", "Close editor", date, time), offer().targets.map { it.label }.toSet())
        val once = requireNotNull(store.uiState.value.editorDraft)
        for (invalid in listOf("", "2030-02-29", "2030-3-1")) {
            assertEquals(false, act(date, ScreenInput.Fill(invalid)).await())
            assertEquals(once, store.uiState.value.editorDraft)
        }
        val dated = act(date, ScreenInput.Fill("2032-02-29"))
        assertFalse(dated.isCompleted)
        render(timing)
        assertEquals(true, dated.await())
        assertEquals(once.copy(onceDate = "2032-02-29"), store.uiState.value.editorDraft)
        val interrupted = act(time, ScreenInput.Fill("18:45"))
        frames.leave()
        render(timing)
        assertNull(interrupted.await())
        assertTrue(probe.requests.isEmpty())
        val ctx = WorkflowsContextBuilder.fromState(store.uiState.value)
        assertEquals("workflows", ctx.view)
        assertEquals("workflows-editor", ctx.screen)
        assertFalse(ctx.summary.contains("Revised routine"))
        assertFalse(ctx.toBoundedSnapshotJson().contains("2032-02-29"))
        assertFalse(ctx.toBoundedSnapshotJson().contains("18:45"))
        val discard = act("Close editor")
        render(home)
        assertEquals(true, discard.await())
        assertNull(store.uiState.value.editorDraft)
        assertTrue(probe.requests.isEmpty())

        assertTrue(store.openEditTriggerEditor("prompt"))
        render(timing)
        assertNull(actions.offer(assistant, frame()))
        store.closeEditor()
        render(home)

        var openedId: String? = null
        var replied = false
        val verified = VerifiedAgentOpen(
            uri = "alpha://workflows/routine/monthly-statement",
            claimId = "c-3",
            ticket = 3,
            nonce = "n-3",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, _ -> replied = switched },
        )
        assertTrue(WorkflowsAgentOpenHandler.apply(store, verified) { openedId = it })
        assertTrue(replied)
        assertEquals("monthly-statement", openedId)
        val beforeRoute = act("Filter workflows")
        render(choices)
        assertEquals(true, beforeRoute.await())
        val pending = act("Active")
        render(choices)
        assertEquals(true, pending.await())
        val oldDone = offer().targets.single { it.label == "Done" }.id
        val approvalsLink = VerifiedAgentOpen("alpha://workflows/approvals", null, 0, null, null)
        assertTrue(WorkflowsAgentOpenHandler.apply(store, approvalsLink) {})
        render(home)
        val afterRoute = act("Filter workflows")
        render(choices)
        assertEquals(true, afterRoute.await())
        assertEquals(setOf("Approvals"), selected())
        assertEquals(false, actions.perform(assistant, frame(), oldDone, ScreenInput.Press))
        assertFalse(WorkflowsAgentOpenHandler.apply(store, VerifiedAgentOpen("alpha://other/x", null, 0, null, null)) {})
    }

    @Test
    fun cancelExecutionEscapesSpecialCharactersInWorkflowIdJson() = runTest {
        val probe = FakeWorkflowsProbe(isConnected = true) { frame ->
            BrokerResponseFrame(frame.callId, 200, """{"ok":true}""")
        }
        val client = WorkflowsAgentClient(probe)
        val trickyId = "wf\"evil\\id\nnext"
        assertTrue(client.cancelExecution("run-9", trickyId))
        val sent = probe.requests.single()
        assertEquals("POST", sent.method)
        assertEquals(WorkflowsApiRoutes.executionCancel("run-9"), sent.path)
        val parsed = WJsonParser.parse(sent.bodyJson) as? WJson.Obj
        assertNotNull(parsed)
        assertEquals(trickyId, (parsed!!.entries["workflowId"] as? WJson.Str)?.value)
    }

    @Test
    fun workflowsDockClearanceClearsAskAlphaDock() {
        assertTrue(WORKFLOWS_ASK_ALPHA_DOCK_CLEARANCE.value >= 104f)
    }

    @Test
    fun storeClearsLoadingAndBusyFlagsWhenBrokerThrows() = runTest {
        val seeded = RoutineItem(
            id = "wf-1",
            kind = AutomationKind.WORKFLOW,
            name = "Morning Sync",
            description = "Sync notes and mail",
            enabled = true,
            status = "active",
        )
        val cache = InMemoryWorkflowsCachePersistence().apply { saveRoutines(listOf(seeded)) }
        val throwingProbe = FakeWorkflowsProbe(isConnected = true) {
            error("broker crashed")
        }
        val store = WorkflowsStore(WorkflowsAgentClient(throwingProbe), cache)

        assertFalse(store.refreshAll())
        assertFalse(store.uiState.value.isLoading)

        assertTrue(store.openRoutineDetail("wf-1"))
        assertFalse(store.uiState.value.isLoadingDetail)

        assertFalse(store.toggleRoutineEnabled("wf-1"))
        assertTrue(store.uiState.value.busyItemIds.isEmpty())

        assertFalse(store.runRoutineNow("wf-1"))
        assertTrue(store.uiState.value.busyItemIds.isEmpty())

        assertFalse(store.stopExecution("run-1", "wf-1"))
        assertTrue(store.uiState.value.busyItemIds.isEmpty())
    }
}

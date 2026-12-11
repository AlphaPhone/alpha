package ai.alphacompute.nativeapp.workflows

import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import kotlinx.coroutines.CompletableDeferred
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
        private val responder: suspend (BrokerRequestFrame) -> BrokerResponseFrame?,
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
                hour = 19,
                minute = 0,
            )
        }
        assertTrue(store.saveEditorDraft())
        assertNull(store.uiState.value.editorDraft)
        assertTrue(probe.requests.any { it.method == "POST" && it.path == "/api/triggers" && it.bodyJson!!.contains("\"cronExpression\":\"0 19 * * *\"") })

        assertTrue(store.openEditTriggerEditor("evening-wrap"))
        store.updateEditorDraft {
            it.copy(
                displayName = "Evening wrap v2",
                instructions = "Summarize unresolved tasks and mail.",
                preset = SchedulePreset.WEEKDAYS,
                hour = 19,
                minute = 30,
            )
        }
        assertTrue(store.saveEditorDraft())
        assertTrue(probe.requests.any { it.method == "PUT" && it.path == "/api/triggers/evening-wrap" && it.bodyJson!!.contains("\"expectedRevision\":1") })

        assertTrue(store.deleteTrigger("evening-wrap"))
        assertTrue(probe.requests.any { it.method == "DELETE" && it.path == "/api/triggers/evening-wrap?expectedRevision=2" })
    }

    @Test
    fun screenActionsContextAndAgentOpenSupportTabsAndEditor() = runTest {
        val probe = FakeWorkflowsProbe(isConnected = false) { null }
        val store = WorkflowsStore(WorkflowsAgentClient(probe), InMemoryWorkflowsCachePersistence())
        val assistant = Any()
        val actions = ScreenActions<Any, WorkflowsScreenFrame>(store::workflowsScreenSurface)
        val frames = WorkflowsScreenFrames()
        fun frame() = frames.capture(store.uiState.value)

        val listOffer = requireNotNull(actions.offer(assistant, frame()))
        val approvalsTab = listOffer.targets.single { it.label == "Tab Approvals" }
        assertTrue(actions.perform(assistant, frame(), approvalsTab.id, ScreenInput.Press) == true)
        assertEquals(WorkflowsTab.APPROVALS, store.uiState.value.activeTab)

        val nextOffer = requireNotNull(actions.offer(assistant, frame()))
        val newBtn = nextOffer.targets.single { it.label == "New scheduled workflow" }
        assertTrue(actions.perform(assistant, frame(), newBtn.id, ScreenInput.Press) == true)
        assertNotNull(store.uiState.value.editorDraft)

        val ctx = WorkflowsContextBuilder.fromState(store.uiState.value)
        assertEquals("workflows", ctx.view)
        assertEquals("workflows-editor", ctx.screen)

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
    fun closedDetailIgnoresLateExecutionsAndSkipsApprovalLookups() = runTest {
        val waitForReply = CompletableDeferred<Unit>()
        val probe = FakeWorkflowsProbe { frame ->
            waitForReply.await()
            BrokerResponseFrame(
                frame.callId,
                200,
                """{"executions":[{"id":"old","workflowId":"wf","status":"waiting-approval","finished":false}]}""",
            )
        }
        val cache = InMemoryWorkflowsCachePersistence().apply {
            saveRoutines(listOf(RoutineItem("wf", AutomationKind.WORKFLOW, "Sync", "Sync mail", enabled = true, status = "active")))
        }
        val store = WorkflowsStore(WorkflowsAgentClient(probe), cache)
        val request = async(start = CoroutineStart.UNDISPATCHED) { store.openRoutineDetail("wf") }
        assertTrue(store.uiState.value.isLoadingDetail)
        store.closeRoutineDetail()
        waitForReply.complete(Unit)
        assertFalse(request.await())
        assertNull(store.uiState.value.selectedRoutineId)
        assertTrue(store.uiState.value.selectedRoutineLogs.isEmpty())
        assertFalse(store.uiState.value.isLoadingDetail)
        assertEquals(1, probe.requests.size)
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

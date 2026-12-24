package ai.alphacompute.nativeapp.workflows

import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import java.time.Instant
import java.time.ZoneId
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

    private suspend fun WorkflowsStore.reviewAndConfirm(action: RoutineAction, id: String? = null): Boolean {
        if (id != null && !openRoutineDetail(id)) return false
        if (!reviewRoutine(uiState.value, action)) return false
        return confirmRoutine(requireNotNull(uiState.value.routineReview))
    }

    private fun agentApprovals(
        id: String = "prop-101",
        owner: String = "owner",
        reason: String = "Scheduled on your request",
        expiration: String = "2099-01-01T00:00:00.000Z",
    ): String {
        val updated = "2026-12-08T07:00:00.000Z"
        val payload = """{"title":"Lunch","start":"2027-01-01T12:00:00Z"}"""
        val revision = """["$id","person","pending","schedule_event",$payload,"$reason","$expiration","$updated"]"""
        return """{"ownerEntityId":"$owner","approvals":[{
            "id":"$id","subjectUserId":"person","action":"schedule_event","payload":$payload,
            "reason":"$reason","expiresAt":"$expiration","state":"pending","updatedAt":"$updated",
            "createdAt":"$updated","revision":"${BinderJsonCodec.escape(revision)}"
        }]}"""
    }

    private fun executionApprovals(
        status: String = "pending",
        digest: String = "a".repeat(64),
        run: String = "run-1",
        expires: Long = 4070908800000L,
        supported: Boolean = true,
    ): String {
        val identity = """"runId":"$run","workflowId":"monthly-statement","workflowVersionId":"monthly-statement-v3""""
        return """{$identity,"finished":false,"cancellationRequested":false,"approvals":[{
            $identity,"nodeId":"preview","iteration":0,"requestDigest":"$digest","status":"$status",
            "title":"Approve statement preview","operation":"Show preview","summary":"Review statement output before saving.",
            "target":"Monthly statement","account":"personal","supported":$supported,"expiresAt":$expires
        }]}"""
    }

    private val runDetails = """{"execution":{"id":"run-1","workflowId":"monthly-statement",
        "workflowVersionId":"monthly-statement-v3","status":"running","startedAt":"2026-12-08T07:00:00Z","finished":false}}"""

    private val stopPending = runDetails.replace(
        """"finished":false""", """"finished":false,"cancellationRequestedAt":"2026-12-08T07:00:03Z"""",
    )
    private val stopped = runDetails.replace("running", "cancelled").replace("false", "true")

    private class FakeWorkflowsProbe(
        override var isConnected: Boolean = true,
        private val responder: suspend (BrokerRequestFrame) -> BrokerResponseFrame?,
    ) : BinderBrokerProbe {
        val requests = mutableListOf<BrokerRequestFrame>()
        val timeouts = mutableMapOf<String, Long>()

        override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean = isConnected
        override fun unbind() = Unit

        override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame? {
            requests += frame
            timeouts[frame.path] = timeoutMs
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

    // spec/app/workflows/list.md, "Story: Find a workflow"; spec/app/workflows/automations.md, "Story: Act on an automation"
    @Test
    fun scheduledTasksKeepHistoryAndOnlyOfferChangesTheSchedulerAccepts() = runTest {
        val open = listOf("scheduled", "fired", "acknowledged")
        val settled = listOf("completed", "skipped", "failed")
        val statuses = open + settled + listOf("dismissed", "unknown", "missing", "manual")
        val current = statuses.associateWith { if (it == "manual") "scheduled" else it }.toMutableMap()
        var denyReopen = false
        fun rows() = statuses.joinToString(",") { id ->
            val state = when (val status = current.getValue(id)) {
                "missing" -> "{}"
                else -> """{"status":"$status","lastDecisionLog":"retained"}"""
            }
            val trigger = if (id == "manual") """{"kind":"manual"}""" else """{"kind":"cron","expression":"0 8 * * *","tz":"UTC"}"""
            """{"taskId":"$id","ownerVisible":true,"state":$state,"trigger":$trigger}"""
        }
        val probe = FakeWorkflowsProbe { frame ->
            val body = when (frame.path) {
                WorkflowsApiRoutes.WORKFLOWS -> """{"workflows":[]}"""
                WorkflowsApiRoutes.TRIGGERS -> """{"triggers":[]}"""
                WorkflowsApiRoutes.SCHEDULED_TASKS -> """{"tasks":[${rows()}]}"""
                WorkflowsApiRoutes.APPROVALS_PENDING -> """{"proposals":[]}"""
                else -> {
                    val id = frame.path.substringBeforeLast('/').substringAfterLast('/')
                    when (frame.path.substringAfterLast('/')) {
                        "fire" -> """{"fire":{"kind":"fired","task":{"taskId":"$id"}}}"""
                        "skip", "reopen" -> {
                            if (denyReopen) return@FakeWorkflowsProbe BrokerResponseFrame(
                                frame.callId, 409, """{"error":"not_applicable"}""",
                            )
                            val updated = if (frame.path.endsWith("/skip")) "skipped" else "scheduled"
                            current[id] = updated
                            """{"task":{"taskId":"$id","state":{"status":"$updated"}}}"""
                        }
                        else -> error("Unexpected request ${frame.path}")
                    }
                }
            }
            BrokerResponseFrame(frame.callId, 200, body)
        }
        val store = WorkflowsStore(WorkflowsAgentClient(probe), InMemoryWorkflowsCachePersistence())
        assertTrue(store.refreshAll())
        val all = store.uiState.value
        assertEquals(statuses, all.filteredRoutines.map { it.id })
        val active = all.copy(filters = all.filters.copy(status = StatusFilter.ACTIVE))
        assertEquals(open, active.filteredRoutines.map { it.id })
        fun writes() = probe.requests.filter { it.method == "POST" }.map { it.path }
        for (id in statuses) {
            assertTrue(store.openRoutineDetail(id))
            val before = writes()
            val canRun = id in open || id in settled || id == "manual"
            assertEquals(id, canRun, store.reviewRoutine(store.uiState.value, RoutineAction.RUN))
            assertEquals(before, writes())
            if (canRun) {
                val review = requireNotNull(store.uiState.value.routineReview)
                assertTrue(store.confirmRoutine(review))
                assertFalse(store.confirmRoutine(review))
                assertEquals(before + WorkflowsApiRoutes.taskFire(id), writes())
                assertEquals(current.getValue(id), store.uiState.value.selectedRoutine?.status)
            }
            store.showPanel(WorkflowsPanel.ROUTINE_MENU)
            val menu = store.uiState.value
            val log = menu.selectedRoutineLogs
            val prior = writes()
            assertEquals(id, canRun, store.changeTask(menu))
            if (canRun) {
                val verb = if (id in settled) "reopen" else "skip"
                assertEquals(WorkflowsPanel.LIST, store.uiState.value.panel)
                assertFalse(store.changeTask(menu))
                assertEquals(prior + WorkflowsApiRoutes.taskVerb(id, verb), writes())
                assertEquals(current.getValue(id), store.uiState.value.selectedRoutine?.status)
            } else assertEquals(prior, writes())
            assertEquals(log, store.uiState.value.selectedRoutineLogs)
        }
        denyReopen = true
        assertTrue(store.openRoutineDetail("fired"))
        store.showPanel(WorkflowsPanel.ROUTINE_MENU)
        val expired = store.uiState.value
        val prior = writes()
        assertFalse(store.changeTask(expired))
        assertFalse(store.changeTask(expired))
        assertEquals(prior + WorkflowsApiRoutes.taskVerb("fired", "reopen"), writes())
        assertEquals("skipped", store.uiState.value.selectedRoutine?.status)
        assertNotNull(store.uiState.value.statusNotice)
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
                              "metadata": {"elizaPhoneWorkflowSpec": "{\"trigger\":{\"kind\":\"time\",\"localTime\":\"08:05\",\"timeZone\":\"Europe/Zurich\",\"days\":[0,2,6]}}"},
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
                frame.method == "GET" && frame.path == WorkflowsApiRoutes.APPROVALS_PENDING ->
                    BrokerResponseFrame(frame.callId, 200, agentApprovals())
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
                            },
                            {
                              "id": "run-done",
                              "workflowId": "monthly-statement",
                              "workflowVersionId": "monthly-statement-v3",
                              "status": "finished",
                              "startedAt": "2026-12-07T07:00:00Z",
                              "finished": true,
                              "output": [{"nodeId": "typed-steps", "runId": "run-done", "text": "Three bills are due.", "steps": []}]
                            },
                            {
                              "id": "run-missed",
                              "workflowId": "monthly-statement",
                              "workflowVersionId": "monthly-statement-v3",
                              "status": "finished",
                              "startedAt": "2026-12-06T07:00:00Z",
                              "finished": true,
                              "output": {"status": "missed", "scheduledAt": "2026-12-06T07:00:00Z", "text": "This occurrence did not run."}
                            },
                            {
                              "id": "run-failed",
                              "workflowId": "monthly-statement",
                              "workflowVersionId": "monthly-statement-v3",
                              "status": "failed",
                              "startedAt": "2026-12-05T07:00:00Z",
                              "finished": true,
                              "error": {"message": "The inbox could not be read"}
                            }
                          ]
                        }
                    """.trimIndent(),
                )
                frame.method == "GET" && frame.path == "/api/workflow/executions/run-1/approvals" ->
                    BrokerResponseFrame(frame.callId, 200, executionApprovals())
                frame.method == "GET" && frame.path == "/api/workflow/executions/run-1" ->
                    BrokerResponseFrame(frame.callId, 200, runDetails)
                frame.method == "GET" && frame.path == "/api/triggers/desk-check/runs" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """{"runs":[{"startedAt":1796713200000,"finishedAt":1796713210000,"status":"success"}]}""",
                )
                frame.method == "POST" && frame.path == "/api/workflow/workflows/monthly-statement/activate" -> {
                    workflowActive = true
                    BrokerResponseFrame(frame.callId, 200, """{"id":"monthly-statement","active":true,"versionId":"monthly-statement-v3"}""")
                }
                frame.method == "POST" && frame.path == "/api/workflow/workflows/monthly-statement/run" -> {
                    val body = WJsonParser.parse(frame.bodyJson) as WJson.Obj
                    val id = (body.entries.getValue("submissionId") as WJson.Str).value
                    assertEquals(4, java.util.UUID.fromString(id).version())
                    assertTrue(body.entries["input"] is WJson.Obj)
                    BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"submissionId":"$id","execution":{"id":"run-2","workflowId":"monthly-statement","workflowVersionId":"monthly-statement-v3","status":"running","startedAt":"2026-12-08T14:05:00Z","finished":false,"output":""}}""",
                    )
                }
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
                    executionApprovals("approved"),
                )
                frame.method == "POST" && frame.path == "/api/approvals/prop-101/resolve" -> BrokerResponseFrame(
                    frame.callId, 200, """{"requestId":"prop-101","decision":"reject","kind":"rejected","text":"Declined."}""",
                )
                frame.method == "POST" && frame.path == "/api/workflow/executions/run-1/cancel" ->
                    BrokerResponseFrame(frame.callId, 202, stopped)
                else -> BrokerResponseFrame(frame.callId, 200, "{}")
            }
        }
        val cache = InMemoryWorkflowsCachePersistence()
        val store = WorkflowsStore(WorkflowsAgentClient(probe), cache)

        assertTrue(store.refreshAll())
        assertEquals(3, store.uiState.value.routines.size)
        assertEquals(2, store.uiState.value.approvals.size)
        val reported = store.uiState.value.runLogs.associate { it.id to (it.error ?: it.output) }
        assertEquals(5, reported.size)
        assertEquals("Three bills are due.", reported["run-done"])
        assertEquals("This occurrence did not run.", reported["run-missed"])
        assertEquals("The inbox could not be read", reported["run-failed"])
        assertEquals(3, cache.loadRoutines().size)
        assertEquals(
            "Sun, Tue, Sat at 8:05 AM (Europe/Zurich)",
            store.uiState.value.routines.single { it.id == "monthly-statement" }.scheduleSummary,
        )
        assertEquals("Weekdays at 8:00 AM", WorkflowScheduleCodec.describeTime("08:00", listOf(1, 2, 3, 4, 5)))

        assertTrue(store.reviewAndConfirm(RoutineAction.POWER, "monthly-statement"))
        assertTrue(probe.requests.any { it.method == "POST" && it.path == "/api/workflow/workflows/monthly-statement/activate" })

        assertTrue(store.reviewAndConfirm(RoutineAction.POWER, "desk-check"))
        assertTrue(probe.requests.any { it.method == "PUT" && it.path == "/api/triggers/desk-check" && it.bodyJson!!.contains("\"expectedRevision\":2") })

        assertTrue(store.reviewAndConfirm(RoutineAction.RUN, "monthly-statement"))
        assertTrue(probe.requests.any { it.method == "POST" && it.path == "/api/workflow/workflows/monthly-statement/run" })

        val wfApproval = store.uiState.value.approvals.first { it.source == ApprovalSource.WORKFLOW_EXECUTION }
        assertTrue(store.openReview(wfApproval))
        assertTrue(store.decideApproval(requireNotNull(store.uiState.value.review), approve = true))
        assertTrue(probe.requests.any { it.path == "/api/workflow/executions/run-1/approvals/preview/0" && it.bodyJson!!.contains("\"approved\":true") })

        val proposal = store.uiState.value.approvals.single { it.id == "prop-101" }
        assertTrue(store.openReview(proposal))
        assertTrue(store.decideApproval(requireNotNull(store.uiState.value.review), approve = false))
        val post = probe.requests.single { it.path == "/api/approvals/prop-101/resolve" }
        val actual = WJsonParser.parse(post.bodyJson) as WJson.Obj
        assertEquals(setOf("decision", "revision"), actual.entries.keys)
        assertEquals("reject", (actual.entries.getValue("decision") as WJson.Str).value)
        assertEquals(proposal.revision, (actual.entries.getValue("revision") as WJson.Str).value)

        val shown = store.uiState.value
        assertTrue(store.stopExecution(shown, "run-1", "monthly-statement"))
        assertEquals("Run stopped", store.uiState.value.statusNotice)
        assertFalse(store.uiState.value.runLogs.single { it.id == "run-1" }.canStop)
        assertTrue(store.uiState.value.approvals.none { it.runId == "run-1" })
        assertFalse(store.stopExecution(shown, "run-1", "monthly-statement"))
        assertFalse(store.stopExecution(store.uiState.value, "run-1", "monthly-statement"))
        assertEquals(1, probe.requests.count { it.path == "/api/workflow/executions/run-1/cancel" })
    }

    @Test
    fun createEditAndDeleteScheduledWorkflowCallsTriggerEndpoints() = runTest {
        var currentTriggerJson: String? = null
        val probe = FakeWorkflowsProbe(isConnected = true) { frame ->
            when {
                frame.method == "POST" && frame.path == WorkflowsApiRoutes.TRIGGERS -> {
                    val triggerJson = """{"id":"evening-wrap","displayName":"Evening wrap","instructions":"Summarize unresolved tasks.","enabled":false,"revision":1,"triggerType":"cron","cronExpression":"0 19 * * *","timezone":"UTC"}"""
                    currentTriggerJson = triggerJson
                    BrokerResponseFrame(frame.callId, 201, """{"trigger":$triggerJson}""")
                }
                frame.method == "PUT" && frame.path == "/api/triggers/evening-wrap" -> {
                    val triggerJson = """{"id":"evening-wrap","displayName":"Evening wrap v2","instructions":"Summarize unresolved tasks and mail.","enabled":false,"revision":2,"triggerType":"cron","cronExpression":"30 19 * * 1-5","timezone":"UTC"}"""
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
        val store = WorkflowsStore(
            WorkflowsAgentClient(probe), InMemoryWorkflowsCachePersistence(), zoneProvider = { ZoneId.of("UTC") },
        )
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
        assertFalse(store.reviewAndConfirm(RoutineAction.SAVE))
        store.updateEditorDraft { evening.copy(preset = SchedulePreset.ONCE, onceDate = "2030-02-29") }
        assertFalse(store.reviewAndConfirm(RoutineAction.SAVE))
        assertTrue(probe.requests.isEmpty())
        store.updateEditorDraft { evening }
        assertTrue(store.reviewAndConfirm(RoutineAction.SAVE))
        assertNull(store.uiState.value.editorDraft)
        assertTrue(probe.requests.any { it.method == "POST" && it.path == "/api/triggers" && it.bodyJson!!.contains("\"cronExpression\":\"0 19 * * *\"") })

        val posted = probe.requests.single { it.method == "POST" && it.path == "/api/triggers" }
        val created = WJsonParser.parse(posted.bodyJson) as WJson.Obj
        assertEquals(WJson.Bool(false), created.entries["enabled"])
        assertEquals(WJson.Str("inject_now"), created.entries["wakeMode"])
        assertTrue(store.openEditTriggerEditor("evening-wrap"))
        val editContext = WorkflowsContextBuilder.fromState(store.uiState.value)
        assertEquals("/workflows/edit", editContext.route)
        assertNull(editContext.focusedEntityId)
        assertFalse(editContext.toBoundedSnapshotJson().contains("evening-wrap"))
        val frames = WorkflowsScreenFrames()
        val actions = ScreenActions<Any, WorkflowsScreenFrame> { store.workflowsScreenSurface(it, frames, this) }
        val visible = WorkflowEditorField.entries.map { it.label }.toSet() +
            SchedulePreset.entries.map { it.label } + setOf("Close editor", "Cancel", "Review workflow")
        assertNull(actions.offer(Any(), frames.capture(store.uiState.value, visible)))
        store.updateEditorDraft {
            it.copy(
                displayName = "Evening wrap v2",
                instructions = "Summarize unresolved tasks and mail.",
                preset = SchedulePreset.WEEKDAYS,
                timeInput = "19:30",
            )
        }
        assertTrue(store.reviewAndConfirm(RoutineAction.SAVE))
        assertTrue(probe.requests.any { it.method == "PUT" && it.path == "/api/triggers/evening-wrap" && it.bodyJson!!.contains("\"expectedRevision\":1") })

        assertTrue(store.reviewAndConfirm(RoutineAction.DELETE, "evening-wrap"))
        assertTrue(probe.requests.any { it.method == "DELETE" && it.path == "/api/triggers/evening-wrap?expectedRevision=2" })
    }

    // spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front"
    @Test
    fun screenActionsContextAndAgentOpenSupportMountedPanelsAndLocalDrafts() = runTest {
        val probe = FakeWorkflowsProbe(isConnected = false) { null }
        val schedule = RoutineItem("quiet", AutomationKind.SCHEDULED_TASK, "Evening", "", enabled = false)
        val cache = InMemoryWorkflowsCachePersistence().apply {
            saveRoutines(listOf(schedule, schedule.copy(id = "active", enabled = true),
                schedule.copy(id = "prompt", kind = AutomationKind.TRIGGER, cronExpression = "0 9 * * *")))
        }
        val store = WorkflowsStore(WorkflowsAgentClient(probe), cache)
        val assistant = Any()
        val frames = WorkflowsScreenFrames()
        val actions = ScreenActions<Any, WorkflowsScreenFrame> { store.workflowsScreenSurface(it, frames, this) }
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
        assertEquals(WorkflowFilters(kind = KindFilter.SCHEDULES, status = StatusFilter.PAUSED), store.uiState.value.filters)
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
        val presets = setOf("Daily", "Weekdays", "Weekends", "Mondays", "One-time")
        val scheduleControls = editor + time + presets + "Cancel"
        render(scheduleControls)
        assertEquals(setOf("Daily"), selected())
        assertEquals(presets - "Daily" + setOf("Close editor", "Cancel"),
            offer().targets.filter { it.role == "button" }.map { it.label }.toSet())
        assertEquals(false, act("Daily").await())
        val clippedOnce = offer().targets.single { it.label == "One-time" }.id
        render(scheduleControls - "One-time")
        assertEquals(false, actions.perform(assistant, frame(), clippedOnce, ScreenInput.Press))
        render(scheduleControls)
        val change = act("One-time")
        render(scheduleControls - "One-time")
        assertFalse(change.isCompleted)
        render(scheduleControls)
        assertEquals(true, change.await())
        assertEquals(setOf("One-time"), selected())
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
        render(scheduleControls + date)
        val staleDate = offer().targets.single { it.label == date }.id
        val staleCancel = offer().targets.single { it.label == "Cancel" }.id
        val weekdays = act("Weekdays")
        render(scheduleControls + date)
        assertEquals(true, weekdays.await())
        assertEquals(setOf("Weekdays"), selected())
        assertFalse(offer().targets.any { it.label == date })
        assertEquals(false, actions.perform(assistant, frame(), staleDate, ScreenInput.Fill("2033-05-07")))
        assertEquals(false, actions.perform(assistant, frame(), staleCancel, ScreenInput.Press))
        assertEquals(once.copy(preset = SchedulePreset.WEEKDAYS, onceDate = "2032-02-29"), store.uiState.value.editorDraft)
        val restoreOnce = act("One-time")
        render(scheduleControls + date)
        assertEquals(true, restoreOnce.await())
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
        val reopenAdd = act("Add to Workflows")
        render(add)
        assertEquals(true, reopenAdd.await())
        val digest = act("Scheduled digest")
        render(setOf("Cancel"))
        assertEquals(true, digest.await())
        val cancel = act("Cancel")
        assertFalse(cancel.isCompleted)
        render(home)
        assertEquals(true, cancel.await())
        assertNull(store.uiState.value.editorDraft)
        assertTrue(probe.requests.isEmpty())

        assertNotNull(WorkflowScheduleCodec.editor(store.uiState.value.routines.single { it.id == "prompt" }))
        assertFalse(store.openEditTriggerEditor("prompt"))
        assertNull(store.uiState.value.editorDraft)
        assertTrue(probe.requests.isEmpty())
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

    // spec/app/workflows/runs.md, "Story: Stop a run"
    @Test
    fun cancelExecutionOnlyPostsAnEmptyBodyAfterVerifyingRunAndWorkflow() = runTest {
        var receipt = stopPending
        var detail = runDetails
        val probe = FakeWorkflowsProbe { frame ->
            if (frame.method == "POST") BrokerResponseFrame(frame.callId, 202, receipt)
            else BrokerResponseFrame(frame.callId, 200, detail)
        }
        val client = WorkflowsAgentClient(probe)
        val row = requireNotNull(WorkflowsJsonCodec.parseSingleExecution(runDetails, "monthly-statement", "Statement"))
        assertNull(client.cancelExecution(row.copy(automationId = "wf\"evil\\id\nnext")) { true })
        assertNull(client.cancelExecution(row.copy(id = "run-9")) { true })
        assertNull(client.cancelExecution(row.copy(workflowVersionId = "changed")) { true })
        assertNull(client.cancelExecution(row.copy(startedAt = "2026-12-08T07:01:00Z")) { true })
        assertTrue(probe.requests.none { it.method == "POST" })
        val pending = requireNotNull(client.cancelExecution(row) { true })
        assertTrue(pending.stopConfirmed)
        assertFalse(pending.finished)
        assertFalse(pending.canStop)
        detail = stopPending
        assertTrue(requireNotNull(client.cancelExecution(row) { true }).stopConfirmed)
        val sent = probe.requests.single { it.method == "POST" }
        assertEquals(WorkflowsApiRoutes.executionCancel("run-1"), sent.path)
        assertEquals("{}", sent.bodyJson)

        detail = runDetails
        for (wrong in listOf(
            runDetails, stopped.replace("true", "false"), stopped.replace("run-1", "other"),
            stopped.replace("v3", "v4"), stopped.replace("07:00:00", "07:00:01"),
            stopPending.replace("07:00:03", "06:59:59"), stopPending.replace("07:00:03", "bad"),
        )) {
            receipt = wrong
            assertNull(client.cancelExecution(row) { true })
        }
        receipt = stopped.replace("cancelled", "finished")
        assertFalse(requireNotNull(client.cancelExecution(row) { true }).stopConfirmed)
    }

    // spec/app/workflows/approvals.md, "A tap reads the approval it names again from the agent, whatever the phone believed"
    @Test
    fun aNoticeReadsTheExactApprovalAgainWithoutAnsweringOrOverwritingAnotherReview() = runTest {
        val definition = """{"id":"monthly-statement","name":"Statement","active":true,"versionId":"monthly-statement-v3"}"""
        var detail = definition
        var execution = runDetails
        var answer = executionApprovals()
        var approvalReads = 0
        val probe = FakeWorkflowsProbe { frame ->
            assertEquals("GET", frame.method)
            when (frame.path) {
                WorkflowsApiRoutes.WORKFLOWS -> BrokerResponseFrame(frame.callId, 200,
                    """{"workflows":[$definition]}""")
                WorkflowsApiRoutes.workflowDetail("monthly-statement") -> BrokerResponseFrame(frame.callId, 200, detail)
                WorkflowsApiRoutes.workflowExecutions("monthly-statement") -> BrokerResponseFrame(frame.callId, 200,
                    """{"executions":[${runDetails.substringAfter(":").dropLast(1)}]}""")
                WorkflowsApiRoutes.executionDetail("run-1") -> BrokerResponseFrame(frame.callId, 200, execution)
                WorkflowsApiRoutes.executionApprovals("run-1") -> {
                    approvalReads++
                    BrokerResponseFrame(frame.callId, 200, answer)
                }
                else -> null
            }
        }
        val store = WorkflowsStore(WorkflowsAgentClient(probe), InMemoryWorkflowsCachePersistence())
        assertTrue(store.refreshAll())
        val first = store.uiState.value.approvals.single()
        val tap = ApprovalTap("opaque", "run-1", "monthly-statement", "monthly-statement-v3")
        assertTrue(store.openReview(first))
        val previous = store.uiState.value.review
        assertEquals(TapOpening.DEFERRED, store.openApprovalNotice(tap, { true }) { true })
        assertTrue(previous === store.uiState.value.review)
        assertEquals(1, approvalReads)
        store.dismissReview()
        detail = definition.replace("true", """false,"removed":true,"triggerCleanup":"complete" """)
        assertFalse(store.canOfferApproval(first) { true })
        assertEquals(TapOpening.GONE, store.openApprovalNotice(tap, { true }) { error("Removed") })
        detail = definition.replace("true", """false,"removed":"unknown" """)
        assertEquals(TapOpening.DEFERRED, store.openApprovalNotice(tap, { true }) { error("Malformed") })
        detail = definition.replace("statement-v3", "statement-v4")
        assertFalse(store.canOfferApproval(first) { true })
        detail = definition
        execution = stopPending
        assertEquals(TapOpening.GONE, store.openApprovalNotice(tap, { true }) { error("Cancelling") })
        execution = runDetails.replace("run-1", "run-2")
        assertEquals(TapOpening.DEFERRED, store.openApprovalNotice(tap, { true }) { error("Replaced") })
        execution = runDetails
        assertEquals(TapOpening.DEFERRED, store.openApprovalNotice(tap.copy(versionId = "changed"), { true }) { true })
        assertEquals(1, approvalReads)
        assertTrue(store.canOfferApproval(first) { true })
        answer = executionApprovals().replace("4070908800000", "null")
        assertEquals(TapOpening.DEFERRED, store.openApprovalNotice(tap, { true }) { error("No expiry") })
        answer = executionApprovals()
        assertEquals(TapOpening.GONE, store.openApprovalNotice(tap, { true }) { false })
        answer = executionApprovals(digest = "b".repeat(64))
        assertEquals(TapOpening.DEFERRED, store.openApprovalNotice(tap, { true }) { true })
        answer = executionApprovals("approved")
        assertEquals(TapOpening.GONE, store.openApprovalNotice(tap, { true }) { true })
        answer = executionApprovals()
        var active = true
        assertEquals(TapOpening.DEFERRED, store.openApprovalNotice(tap, { active }) { active = false; true })
        assertNull(store.uiState.value.review)
        assertEquals(TapOpening.OPENED, store.openApprovalNotice(tap, { true }) { it.nodeId == "preview" && it.iteration == 0 })
        assertEquals(8, approvalReads)
        val review = requireNotNull(store.uiState.value.review)
        assertTrue(review.item === first)
        assertEquals("opaque", review.noticeToken)
        assertEquals(WorkflowsTab.APPROVALS, store.uiState.value.activeTab)
    }

    // spec/app/workflows/runs.md, "Story: Stop a run"
    @Test
    fun changingTheVisitDuringStopPreflightBlocksTheWriteAndARefusalAllowsRetry() = runTest {
        val ready = CompletableDeferred<Unit>()
        val turn = CompletableDeferred<Unit>()
        var deny = true
        val probe = FakeWorkflowsProbe { frame ->
            when (frame.path) {
                WorkflowsApiRoutes.TRIGGERS -> BrokerResponseFrame(frame.callId, 200,
                    """{"triggers":[{"id":"brief","displayName":"Brief","instructions":"Summarize","revision":1,
                        "enabled":true,"triggerType":"cron","cronExpression":"0 8 * * *","timezone":"UTC"}]}""")
                WorkflowsApiRoutes.triggerExecute("brief") -> {
                    turn.await()
                    null
                }
                WorkflowsApiRoutes.WORKFLOWS -> BrokerResponseFrame(frame.callId, 200,
                    """{"workflows":[{"id":"monthly-statement","name":"Statement","active":true,"versionId":"monthly-statement-v3"}]}""")
                WorkflowsApiRoutes.workflowExecutions("monthly-statement") -> BrokerResponseFrame(frame.callId, 200,
                    """{"executions":[${runDetails.substringAfter(":").dropLast(1)}]}""")
                WorkflowsApiRoutes.executionApprovals("run-1") ->
                    BrokerResponseFrame(frame.callId, 200, executionApprovals())
                WorkflowsApiRoutes.executionDetail("run-1") -> {
                    ready.await()
                    BrokerResponseFrame(frame.callId, 200, runDetails)
                }
                WorkflowsApiRoutes.executionCancel("run-1") ->
                    if (deny) BrokerResponseFrame(frame.callId, 409, "{}") else BrokerResponseFrame(frame.callId, 202, stopPending)
                else -> null
            }
        }
        val store = WorkflowsStore(WorkflowsAgentClient(probe), InMemoryWorkflowsCachePersistence())
        assertTrue(store.refreshAll())
        val prompt = async(start = CoroutineStart.UNDISPATCHED) { store.reviewAndConfirm(RoutineAction.RUN, "brief") }
        assertFalse(store.reviewRoutine(store.uiState.value, RoutineAction.DELETE))
        store.closeRoutineDetail()
        val shown = store.uiState.value
        assertTrue(shown.readyForNotice())
        assertTrue(shown.offersRoutineRows())
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            store.stopExecution(shown, "run-1", "monthly-statement")
        }
        assertFalse(pending.isCompleted)
        assertFalse(store.uiState.value.readyForNotice())
        assertFalse(store.openReview(shown.approvals.single()))
        assertFalse(store.stopExecution(store.uiState.value, "run-1", "monthly-statement"))
        store.updateSearch("Other routine")
        ready.complete(Unit)
        assertFalse(pending.await())
        assertFalse(store.stopExecution(shown, "run-1", "monthly-statement"))
        fun stops() = probe.requests.count { it.path == WorkflowsApiRoutes.executionCancel("run-1") }
        assertEquals(0, stops())
        assertFalse(store.stopExecution(store.uiState.value, "run-1", "monthly-statement"))
        assertTrue(store.uiState.value.runLogs.single().canStop)
        assertTrue(store.openRoutineDetail("monthly-statement"))
        assertTrue(store.reviewRoutine(store.uiState.value, RoutineAction.RUN))
        store.closeRoutineDetail()
        assertTrue(store.openReview(shown.approvals.single()))
        val reading = store.uiState.value.review
        turn.complete(Unit)
        testScheduler.runCurrent()
        assertTrue(store.uiState.value.busyItemIds.isEmpty())
        assertTrue(reading === store.uiState.value.review)
        val reads = probe.requests.size
        store.dismissReview()
        assertFalse(prompt.await())
        assertTrue(probe.requests.size > reads)
        deny = false
        assertTrue(store.stopExecution(store.uiState.value, "run-1", "monthly-statement"))
        assertFalse(store.uiState.value.runLogs.single().canStop)
        assertTrue(store.uiState.value.approvals.isEmpty())
        assertEquals("Cancellation requested", store.uiState.value.statusNotice)
        assertEquals(2, stops())
    }

    @Test
    fun oneShotUsesTheScheduleZoneAndPreservesTheMinuteAcrossTheDateBoundary() {
        val draft = ScheduledWorkflowDraft(
            displayName = "Check", instructions = "Check now", preset = SchedulePreset.ONCE,
            onceDate = "2028-01-10", timeInput = "23:38", timezone = "America/New_York",
        )
        val wire = WJsonParser.parse(WorkflowsJsonCodec.encodeTriggerCreateBody(draft)) as WJson.Obj
        assertEquals(WJson.Str("2028-01-11T04:38:00Z"), wire.entries["scheduledAtIso"])
        assertFalse("cronExpression" in wire.entries)
        val row = RoutineItem(
            "check", AutomationKind.TRIGGER, "Check", "Check now", enabled = false,
            scheduledAtIso = "2028-01-11T04:38:00.000Z", timezone = draft.timezone,
        )
        val reopened = requireNotNull(WorkflowScheduleCodec.editor(row))
        assertEquals(draft.onceDate, reopened.onceDate)
        assertEquals(draft.onceInstant(), reopened.onceInstant())
        assertEquals(draft.hour, reopened.hour)
        assertEquals(draft.minute, reopened.minute)
        assertNull(WorkflowScheduleCodec.editor(row.copy(scheduledAtIso = "2028-01-11T04:38:59.000Z")))
        assertNull(WorkflowScheduleCodec.editor(row.copy(scheduledAtIso = null, cronExpression = "0 10 * * 3")))
        assertNull(WorkflowScheduleCodec.editor(row.copy(hasProgram = true)))
        assertNull(WorkflowScheduleCodec.editor(row.copy(deliveryConversationId = "channel")))
    }

    @Test
    fun invalidWallTimesAndEditsCannotSendPreviousValidInputOrFallbackCron() = runTest {
        val probe = FakeWorkflowsProbe { null }
        val store = WorkflowsStore(
            WorkflowsAgentClient(probe), InMemoryWorkflowsCachePersistence(),
            nowProvider = { Instant.parse("2026-01-01T00:00:00Z").toEpochMilli() },
            zoneProvider = { ZoneId.of("America/New_York") },
        )
        store.openNewTriggerEditor("Name", "Prompt")
        for ((day, at) in listOf(
            "" to "08:00", "2026-02-30" to "08:00", "2026-03-08" to "02:30", "2026-11-01" to "01:30",
            "2025-12-30" to "10:00", "2026-10-01" to "1:", "2026-10-01" to "14:00 PM",
        )) {
            store.updateEditorDraft { it.copy(preset = SchedulePreset.ONCE, onceDate = day, timeInput = at) }
            assertFalse(store.reviewAndConfirm(RoutineAction.SAVE))
            assertEquals(at, store.uiState.value.editorDraft?.timeInput)
        }
        assertTrue(probe.requests.isEmpty())
        val draft = requireNotNull(store.uiState.value.editorDraft)
        assertTrue(runCatching { WorkflowsJsonCodec.encodeTriggerCreateBody(draft.copy(onceDate = "")) }.isFailure)
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun visibleRoutineNavigationConfirmsTheExactDetailAndListWithoutWaitingForHistory() = runTest {
        val first = RoutineItem("read-first", AutomationKind.WORKFLOW, "Private first", "Instructions", enabled = true)
        val second = first.copy(id = "read-second", name = "Private second")
        val cache = InMemoryWorkflowsCachePersistence().apply { saveRoutines(listOf(first, second)) }
        val waitForHistory = CompletableDeferred<Unit>()
        var listing = true
        val probe = FakeWorkflowsProbe { request ->
            assertEquals("GET", request.method)
            if (listing) {
                val body = when (request.path) {
                    WorkflowsApiRoutes.WORKFLOWS -> """{"workflows":[
                        {"id":"read-first","name":"Private first","active":true,"versionId":"v1"},
                        {"id":"read-second","name":"Private second","active":true,"versionId":"v2"}
                    ]}"""
                    WorkflowsApiRoutes.TRIGGERS -> """{"triggers":[]}"""
                    WorkflowsApiRoutes.SCHEDULED_TASKS -> """{"tasks":[]}"""
                    WorkflowsApiRoutes.APPROVALS_PENDING -> """{"ownerEntityId":"owner","approvals":[]}"""
                    WorkflowsApiRoutes.workflowExecutions(first.id),
                    WorkflowsApiRoutes.workflowExecutions(second.id) -> """{"executions":[]}"""
                    else -> error("Unexpected list request")
                }
                return@FakeWorkflowsProbe BrokerResponseFrame(request.callId, 200, body)
            }
            assertEquals(WorkflowsApiRoutes.workflowExecutions(second.id), request.path)
            waitForHistory.await()
            BrokerResponseFrame(request.callId, 200, """{"executions":[]}""")
        }
        val store = WorkflowsStore(WorkflowsAgentClient(probe), cache)
        val assistant = Any()
        val frames = WorkflowsScreenFrames()
        val actions = ScreenActions<Any, WorkflowsScreenFrame> { store.workflowsScreenSurface(it, frames, this) }
        val position = "Open routine in position 2"
        fun draw(labels: Set<String> = setOf(WORKFLOWS_FILTER_LABEL), rows: List<MountedRoutineRow> = emptyList()) =
            frames.capture(store.uiState.value, labels, rows)
        fun target(label: String, frame: WorkflowsScreenFrame?) =
            actions.offer(assistant, frame)?.targets?.singleOrNull { it.label == label }
        fun press(label: String, frame: WorkflowsScreenFrame?) = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(assistant, frame, requireNotNull(target(label, frame)).id, ScreenInput.Press)
        }

        store.updateSearch("Private")
        assertNull(target(position, draw(rows = listOf(MountedRoutineRow(2, second, Any())))))
        assertTrue(probe.requests.isEmpty())
        assertTrue(store.refreshAll())
        listing = false
        probe.requests.clear()
        val row = MountedRoutineRow(2, store.uiState.value.filteredRoutines.single { it.id == second.id }, Any())
        val fromList = draw(rows = listOf(row))
        val stale = requireNotNull(target(position, fromList))
        assertFalse(requireNotNull(actions.offer(assistant, fromList)).toString().contains(second.name))
        assertNull(target("Open routine in position 1", fromList))
        val afterScroll = draw()
        assertEquals(false, actions.perform(assistant, afterScroll, stale.id, ScreenInput.Press))
        assertNull(target(position, afterScroll))
        assertNull(target(position, draw(rows = listOf(row, row.copy(routine = first)))))
        store.selectTab(WorkflowsTab.APPROVALS)
        assertNull(target(position, draw(rows = listOf(row))))
        store.selectTab(WorkflowsTab.ROUTINES)
        assertTrue(probe.requests.isEmpty())

        val opening = press(position, draw(rows = listOf(row)))
        assertEquals(second.id, store.uiState.value.selectedRoutineId)
        assertTrue(store.uiState.value.isLoadingDetail)
        assertFalse(opening.isCompleted)
        val detail = draw(setOf(WORKFLOWS_BACK_LABEL))
        assertEquals(true, opening.await())
        val context = WorkflowsContextBuilder.fromState(store.uiState.value)
        assertEquals("/workflows/routine", context.route)
        assertEquals("Workflow details", context.summary)
        assertNull(context.focusedEntityId)
        assertTrue(context.metadata.isEmpty())
        val wire = context.toBoundedSnapshotJson()
        assertFalse(wire.contains(second.name))
        assertFalse(wire.contains(second.id))
        assertFalse(waitForHistory.isCompleted)
        val back = press(WORKFLOWS_BACK_LABEL, detail)
        assertNull(store.uiState.value.selectedRoutineId)
        assertFalse(back.isCompleted)
        draw()
        assertEquals(true, back.await())
        assertEquals("Private", store.uiState.value.searchQuery)
        assertEquals(WorkflowsTab.ROUTINES, store.uiState.value.activeTab)

        val replaced = press(position, draw(rows = listOf(row.copy(mount = Any()))))
        store.closeRoutineDetail()
        store.launchRoutineDetail(this, second.id)
        draw(setOf(WORKFLOWS_BACK_LABEL))
        assertNull(replaced.await())
        assertEquals(second.id, store.uiState.value.selectedRoutineId)
        waitForHistory.complete(Unit)
        testScheduler.runCurrent()
        assertFalse(store.uiState.value.isLoadingDetail)
        assertEquals(3, probe.requests.size)
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun refreshInFiltersRequiresTheSameVisitAndTheCompleteReadDrawnAgain() = runTest {
        var complete = true
        val probe = FakeWorkflowsProbe { frame ->
            val json = when (frame.path) {
                WorkflowsApiRoutes.WORKFLOWS -> """{"workflows":[]}"""
                WorkflowsApiRoutes.TRIGGERS -> """{"triggers":[]}"""
                WorkflowsApiRoutes.SCHEDULED_TASKS -> if (complete) """{"tasks":[]}""" else "{}"
                WorkflowsApiRoutes.APPROVALS_PENDING -> """{"ownerEntityId":"owner","approvals":[]}"""
                else -> error("Unexpected workflow request")
            }
            BrokerResponseFrame(frame.callId, 200, json)
        }
        val store = WorkflowsStore(WorkflowsAgentClient(probe), InMemoryWorkflowsCachePersistence())
        val assistant = Any()
        val frames = WorkflowsScreenFrames()
        val actions = ScreenActions<Any, WorkflowsScreenFrame> { store.workflowsScreenSurface(it, frames, this) }
        store.showPanel(WorkflowsPanel.FILTERS)
        store.updateSearch("Morning")
        val visible = setOf("Done", "Refresh workflows")
        fun draw(labels: Set<String> = visible) = frames.capture(store.uiState.value, labels)
        fun id() = actions.offer(assistant, draw())?.targets?.singleOrNull { it.label == "Refresh workflows" }?.id
        fun refresh() = async(start = CoroutineStart.UNDISPATCHED) {
            val target = requireNotNull(id())
            actions.perform(assistant, draw(), target, ScreenInput.Press)
        }
        val stale = requireNotNull(id())
        assertEquals(false, actions.perform(assistant, draw(setOf("Done")), stale, ScreenInput.Press))
        assertTrue(probe.requests.isEmpty())
        val reading = refresh()
        assertTrue(store.uiState.value.isLoading)
        assertNull(id())
        testScheduler.runCurrent()
        assertFalse(reading.isCompleted)
        draw()
        assertEquals(true, reading.await())
        assertEquals("Morning", store.uiState.value.searchQuery)
        assertTrue(store.uiState.value.showsFilters)
        assertEquals(1, probe.requests.count { it.path == WorkflowsApiRoutes.WORKFLOWS })
        val left = refresh()
        store.showPanel(WorkflowsPanel.LIST)
        store.showPanel(WorkflowsPanel.FILTERS)
        assertNull(left.await())
        complete = false
        assertNull(refresh().await())
        assertTrue(store.uiState.value.incomplete)
        assertTrue(probe.requests.all { it.method == "GET" })
    }

    @Test
    fun partialAndMalformedReadsRetainOnlyUnavailableKindsAndBlockStaleChanges() = runTest {
        val cached = RoutineItem("cached", AutomationKind.TRIGGER, "Daily", "Prompt", enabled = true)
        val oldWorkflow = cached.copy(id = "removed", kind = AutomationKind.WORKFLOW)
        val cache = InMemoryWorkflowsCachePersistence().apply { saveRoutines(listOf(cached, oldWorkflow)) }
        var malformed = true
        val probe = FakeWorkflowsProbe { frame ->
            val json = when (frame.path) {
                WorkflowsApiRoutes.WORKFLOWS -> """{"workflows":[]}"""
                WorkflowsApiRoutes.TRIGGERS -> if (malformed) """{"triggers":[{}]}""" else """{"triggers":[]}"""
                WorkflowsApiRoutes.SCHEDULED_TASKS -> error("No response")
                else -> """{}"""
            }
            BrokerResponseFrame(frame.callId, 200, json)
        }
        val store = WorkflowsStore(WorkflowsAgentClient(probe), cache)
        assertTrue(store.refreshAll())
        assertTrue(store.uiState.value.incomplete)
        assertNull(store.uiState.value.lastSyncedAtMs)
        assertEquals(listOf(cached), cache.loadRoutines())
        assertFalse(store.reviewAndConfirm(RoutineAction.POWER, "cached"))
        assertFalse(store.reviewAndConfirm(RoutineAction.DELETE, "cached"))
        assertFalse(store.reviewAndConfirm(RoutineAction.RUN, "cached"))
        assertTrue(probe.requests.all { it.method == "GET" })
        malformed = false
        assertTrue(store.refreshAll())
        assertTrue(cache.loadRoutines().isEmpty())
    }

    @Test
    fun ninthWorkflowStillOffersItsApprovalAndRejectsChangedDigestOrWrongReceipt() = runTest {
        val workflows = (1..9).joinToString(",") { n ->
            val id = if (n == 9) "monthly-statement" else "other-$n"
            """{"id":"$id","name":"Routine $n","active":true,"versionId":"v$n"}"""
        }
        var digest = "a".repeat(64)
        val probe = FakeWorkflowsProbe { frame ->
            val json = when {
                frame.path == WorkflowsApiRoutes.WORKFLOWS -> """{"workflows":[$workflows]}"""
                frame.path == WorkflowsApiRoutes.workflowExecutions("monthly-statement") ->
                    """{"executions":[${runDetails.substringAfter(":").dropLast(1)}]}"""
                frame.path.endsWith("/executions") -> """{"executions":[]}"""
                frame.path.endsWith("/approvals") -> executionApprovals(digest = digest)
                frame.method == "POST" -> executionApprovals("approved", digest = "c".repeat(64))
                else -> "{}"
            }
            BrokerResponseFrame(frame.callId, if (frame.method == "POST") 202 else 200, json)
        }
        val store = WorkflowsStore(WorkflowsAgentClient(probe), InMemoryWorkflowsCachePersistence())
        assertTrue(store.refreshAll())
        assertEquals(9, store.uiState.value.routines.size)
        assertTrue(store.openReview(store.uiState.value.approvals.single()))
        digest = "b".repeat(64)
        assertFalse(store.decideApproval(requireNotNull(store.uiState.value.review), true))
        assertTrue(probe.requests.none { it.method == "POST" })
        assertTrue(store.openReview(store.uiState.value.approvals.single()))
        assertFalse(store.decideApproval(requireNotNull(store.uiState.value.review), true))
        assertEquals(1, probe.requests.count { it.method == "POST" })
        assertNull(store.uiState.value.review)
    }

    // spec/app/workflows/approvals.md, "The agent's answer shows what it took: approved, denied, or not applied because the asking moved on"
    @Test
    fun unchangedApprovalCardStillOpensAfterRefreshButCannotAnswerAReplacement() = runTest {
        var pending = agentApprovals()
        val probe = FakeWorkflowsProbe { frame ->
            if (frame.path == WorkflowsApiRoutes.APPROVALS_PENDING) BrokerResponseFrame(frame.callId, 200, pending) else null
        }
        val store = WorkflowsStore(WorkflowsAgentClient(probe), InMemoryWorkflowsCachePersistence())
        assertTrue(store.refreshAll())
        val card = store.uiState.value.approvals.single()
        assertTrue(store.refreshAll())
        assertFalse(store.openReview(card.copy()))
        assertTrue(store.openReview(card))
        val old = requireNotNull(store.uiState.value.review)
        pending = agentApprovals(reason = "Different request")
        assertTrue(store.refreshAll())
        assertFalse(store.openReview(card))
        assertTrue(store.openReview(store.uiState.value.approvals.single()))
        assertFalse(store.decideApproval(old, true))
        assertEquals("Different request", store.uiState.value.review?.item?.summary)
        assertTrue(probe.requests.all { it.method == "GET" })
    }

    @Test
    fun exactReviewDiesOnPauseReopenOwnerChangeAndExpiryWhileRechecking() = runTest {
        var now = 1L
        var response = agentApprovals()
        var delayed = false
        val release = CompletableDeferred<Unit>()
        val probe = FakeWorkflowsProbe { frame ->
            if (frame.path != WorkflowsApiRoutes.APPROVALS_PENDING) null else {
                if (delayed) release.await()
                BrokerResponseFrame(frame.callId, 200, response)
            }
        }
        val store = WorkflowsStore(WorkflowsAgentClient(probe), InMemoryWorkflowsCachePersistence(), { now })
        assertTrue(store.refreshAll())
        val item = store.uiState.value.approvals.single()
        assertFalse(store.openReview(item.copy()))
        assertTrue(store.openReview(item))
        val old = requireNotNull(store.uiState.value.review)
        store.dismissReview()
        assertTrue(store.openReview(item))
        assertFalse(store.decideApproval(old, true))
        response = agentApprovals(owner = "other")
        assertFalse(store.decideApproval(requireNotNull(store.uiState.value.review), true))
        assertTrue(store.openReview(store.uiState.value.approvals.single()))
        val review = requireNotNull(store.uiState.value.review)
        delayed = true
        val check = async(start = CoroutineStart.UNDISPATCHED) { store.decideApproval(review, true) }
        assertFalse(store.decideApproval(review, true))
        now = requireNotNull(item.expiresAtMs)
        release.complete(Unit)
        assertFalse(check.await())
        assertTrue(probe.requests.all { it.method == "GET" })
        assertTrue(store.uiState.value.approvals.isEmpty())
    }

    // spec/app/workflows/approvals.md, "The agent's answer shows what it took: approved, denied, or not applied because the asking moved on"
    @Test
    fun approvalRequiresACompleteMatchingPreflightAndAnAppliedReceipt() = runTest {
        for (failure in listOf("partial read", "other read", "accepted", "partial", "other answer", "error")) {
            var reads = 0
            val probe = FakeWorkflowsProbe { frame ->
                when (frame.path) {
                    WorkflowsApiRoutes.APPROVALS_PENDING -> {
                        val checking = ++reads == 2
                        BrokerResponseFrame(
                            if (checking && failure == "other read") "other" else frame.callId,
                            if (checking && failure == "partial read") 206 else 200, agentApprovals(),
                        )
                    }
                    WorkflowsApiRoutes.approvalResolve("prop-101") -> BrokerResponseFrame(
                        if (failure == "other answer") "other" else frame.callId,
                        when (failure) {
                            "accepted" -> 202
                            "partial" -> 206
                            else -> 200
                        },
                        """{"requestId":"prop-101","decision":"approve","kind":"succeeded"}""",
                        errorMessage = if (failure == "error") "unconfirmed" else null,
                    )
                    else -> null
                }
            }
            val store = WorkflowsStore(WorkflowsAgentClient(probe), InMemoryWorkflowsCachePersistence())
            assertTrue(store.refreshAll())
            assertTrue(store.openReview(store.uiState.value.approvals.single()))
            val review = requireNotNull(store.uiState.value.review)
            assertFalse(store.decideApproval(review, true))
            assertEquals(if (failure.endsWith(" read")) 0 else 1, probe.requests.count { it.method == "POST" })
            assertFalse(store.uiState.value.statusNotice.orEmpty().startsWith("Approved"))
            assertFalse(store.decideApproval(review, true))
        }
    }

    @Test
    fun confirmedDecisionSurvivesDismissalAndARefreshReturningTheSameRequest() = runTest {
        val receipt = CompletableDeferred<Unit>()
        var pending = agentApprovals()
        val probe = FakeWorkflowsProbe { frame ->
            when (frame.path) {
                WorkflowsApiRoutes.APPROVALS_PENDING -> BrokerResponseFrame(frame.callId, 200, pending)
                WorkflowsApiRoutes.approvalResolve("prop-101") -> {
                    receipt.await()
                    BrokerResponseFrame(frame.callId, 200, """{"requestId":"prop-101","decision":"approve","kind":"succeeded"}""")
                }
                else -> null
            }
        }
        val store = WorkflowsStore(WorkflowsAgentClient(probe), InMemoryWorkflowsCachePersistence())
        assertTrue(store.refreshAll())
        assertTrue(store.openReview(store.uiState.value.approvals.single()))
        val shown = requireNotNull(store.uiState.value.review)
        val decision = async(start = CoroutineStart.UNDISPATCHED) { store.decideApproval(shown, true) }
        assertEquals(1, probe.requests.count { it.method == "POST" })
        store.dismissReview()
        assertTrue(store.refreshAll())
        assertFalse(store.openReview(store.uiState.value.approvals.single()))
        receipt.complete(Unit)
        assertTrue(decision.await())
        assertEquals("Approved ${shown.item.title}", store.uiState.value.statusNotice)
        assertTrue(store.uiState.value.approvals.isEmpty())
        assertTrue(store.uiState.value.busyItemIds.isEmpty())
        assertTrue(store.refreshAll())
        assertTrue(store.uiState.value.approvals.isEmpty())
        pending = agentApprovals(reason = "New revision")
        assertTrue(store.refreshAll())
        assertTrue(store.openReview(store.uiState.value.approvals.single()))
        assertFalse(store.decideApproval(shown, true))
        assertEquals(1, probe.requests.count { it.method == "POST" })
    }

    @Test
    fun aLateDecisionCannotCloseANewerReviewOrRemoveAReplacementWithTheSameId() = runTest {
        val receipt = CompletableDeferred<Unit>()
        var pending = agentApprovals()
        val probe = FakeWorkflowsProbe { frame ->
            when (frame.path) {
                WorkflowsApiRoutes.APPROVALS_PENDING -> BrokerResponseFrame(frame.callId, 200, pending)
                WorkflowsApiRoutes.approvalResolve("prop-101") -> {
                    receipt.await()
                    BrokerResponseFrame(frame.callId, 200, """{"requestId":"prop-101","decision":"reject","kind":"rejected"}""")
                }
                else -> null
            }
        }
        val store = WorkflowsStore(WorkflowsAgentClient(probe), InMemoryWorkflowsCachePersistence())
        assertTrue(store.refreshAll())
        assertTrue(store.openReview(store.uiState.value.approvals.single()))
        val first = requireNotNull(store.uiState.value.review)
        val decision = async(start = CoroutineStart.UNDISPATCHED) { store.decideApproval(first, false) }
        assertEquals(1, probe.requests.count { it.method == "POST" })
        store.dismissReview()
        val second = agentApprovals(id = "prop-102").substringAfter("[").substringBeforeLast("]")
        pending = agentApprovals(reason = "Replacement").substringBeforeLast("]") + ",$second]}"
        assertTrue(store.refreshAll())
        val replacement = store.uiState.value.approvals.single { it.id == first.item.id }
        assertTrue(store.openReview(store.uiState.value.approvals.single { it.id == "prop-102" }))
        val newer = requireNotNull(store.uiState.value.review)
        receipt.complete(Unit)
        assertTrue(decision.await())
        assertTrue(store.uiState.value.review === newer)
        assertTrue(store.uiState.value.approvals.any { it === replacement })
        assertNull(store.uiState.value.statusNotice)
        assertEquals(1, probe.requests.count { it.method == "POST" })
    }

    @Test
    fun uncertainDecisionRequiresAReadStartedAfterTheMissingReplyAndAnotherOwnerReview() = runTest {
        val receipt = CompletableDeferred<Unit>()
        val reading = CompletableDeferred<Unit>()
        val stale = CompletableDeferred<Unit>()
        var delayRead = false
        val probe = FakeWorkflowsProbe { frame ->
            when (frame.path) {
                WorkflowsApiRoutes.APPROVALS_PENDING -> {
                    if (delayRead) {
                        reading.complete(Unit)
                        stale.await()
                    }
                    BrokerResponseFrame(frame.callId, 200, agentApprovals())
                }
                WorkflowsApiRoutes.approvalResolve("prop-101") -> {
                    receipt.await()
                    null
                }
                else -> null
            }
        }
        val store = WorkflowsStore(WorkflowsAgentClient(probe), InMemoryWorkflowsCachePersistence())
        assertTrue(store.refreshAll())
        assertTrue(store.openReview(store.uiState.value.approvals.single()))
        val old = requireNotNull(store.uiState.value.review)
        val decision = async(start = CoroutineStart.UNDISPATCHED) { store.decideApproval(old, false) }
        assertEquals(1, probe.requests.count { it.method == "POST" })
        store.dismissReview()
        delayRead = true
        val reload = async { store.refreshAll() }
        reading.await()
        receipt.complete(Unit)
        assertFalse(decision.await())
        assertTrue(store.uiState.value.statusNotice.orEmpty().startsWith("Decision unconfirmed"))
        stale.complete(Unit)
        assertTrue(reload.await())
        assertTrue(store.uiState.value.incomplete)
        assertTrue(store.uiState.value.approvals.isEmpty())
        delayRead = false
        assertTrue(store.refreshAll())
        assertFalse(store.openReview(old.item))
        assertTrue(store.openReview(store.uiState.value.approvals.single()))
        assertFalse(store.decideApproval(old, false))
        assertEquals(1, probe.requests.count { it.method == "POST" })
    }

    @Test
    fun aRetiredSessionCannotDeliverAReceiptIntoANewOwnersMatchingRequest() = runTest {
        val receipt = CompletableDeferred<Unit>()
        val old = FakeWorkflowsProbe { frame ->
            when (frame.path) {
                WorkflowsApiRoutes.APPROVALS_PENDING -> BrokerResponseFrame(frame.callId, 200, agentApprovals())
                WorkflowsApiRoutes.approvalResolve("prop-101") -> {
                    receipt.await()
                    BrokerResponseFrame(frame.callId, 200, """{"requestId":"prop-101","decision":"approve","kind":"succeeded"}""")
                }
                else -> null
            }
        }
        val prior = WorkflowsStore(WorkflowsAgentClient(old), InMemoryWorkflowsCachePersistence())
        assertTrue(prior.refreshAll())
        assertTrue(prior.openReview(prior.uiState.value.approvals.single()))
        val decision = async(start = CoroutineStart.UNDISPATCHED) {
            prior.decideApproval(requireNotNull(prior.uiState.value.review), true)
        }
        assertEquals(1, old.requests.count { it.method == "POST" })
        old.isConnected = false
        val active = FakeWorkflowsProbe { frame ->
            if (frame.path == WorkflowsApiRoutes.APPROVALS_PENDING) {
                BrokerResponseFrame(frame.callId, 200, agentApprovals(owner = "next"))
            } else null
        }
        val next = WorkflowsStore(WorkflowsAgentClient(active), InMemoryWorkflowsCachePersistence())
        assertTrue(next.refreshAll())
        assertTrue(next.openReview(next.uiState.value.approvals.single()))
        receipt.complete(Unit)
        assertFalse(decision.await())
        assertNull(prior.uiState.value.statusNotice)
        assertEquals("next", next.uiState.value.review?.item?.ownerEntityId)
        assertNull(next.uiState.value.statusNotice)
        assertTrue(active.requests.all { it.method == "GET" })
    }

    @Test
    fun runHistoryCannotRestoreTheExactApprovedDigestAfterLeavingTheReview() = runTest {
        var digest = "a".repeat(64)
        val receipt = CompletableDeferred<Unit>()
        val probe = FakeWorkflowsProbe { frame ->
            when (frame.path) {
                WorkflowsApiRoutes.WORKFLOWS -> BrokerResponseFrame(frame.callId, 200,
                    """{"workflows":[{"id":"monthly-statement","name":"Statement","active":true,"versionId":"monthly-statement-v3"}]}""")
                WorkflowsApiRoutes.workflowExecutions("monthly-statement") -> BrokerResponseFrame(frame.callId, 200,
                    """{"executions":[${runDetails.substringAfter(":").dropLast(1)}]}""")
                WorkflowsApiRoutes.executionApprovals("run-1") -> BrokerResponseFrame(frame.callId, 200, executionApprovals(digest = digest))
                WorkflowsApiRoutes.executionApprovalDecide("run-1", "preview", 0) -> {
                    receipt.await()
                    BrokerResponseFrame(frame.callId, 202, executionApprovals("approved"))
                }
                else -> null
            }
        }
        val store = WorkflowsStore(WorkflowsAgentClient(probe), InMemoryWorkflowsCachePersistence())
        assertTrue(store.refreshAll())
        val card = store.uiState.value.approvals.single()
        assertTrue(store.openRoutineDetail("monthly-statement"))
        assertTrue(store.openReview(card))
        val decision = async(start = CoroutineStart.UNDISPATCHED) {
            store.decideApproval(requireNotNull(store.uiState.value.review), true)
        }
        assertEquals(1, probe.requests.count { it.method == "POST" })
        store.dismissReview()
        receipt.complete(Unit)
        assertTrue(decision.await())
        assertTrue(store.openRoutineDetail("monthly-statement"))
        assertTrue(store.uiState.value.approvals.isEmpty())
        digest = "b".repeat(64)
        assertTrue(store.openRoutineDetail("monthly-statement"))
        assertEquals(digest, store.uiState.value.approvals.single().requestDigest)
        assertFalse(store.openReview(card))
        assertEquals(1, probe.requests.count { it.method == "POST" })
    }

    @Test
    fun mismatchedReceiptsOrMalformedApprovalsCannotBecomeSuccess() = runTest {
        val codec = WorkflowsJsonCodec
        assertFalse(codec.confirmsAgentDecision("""{"requestId":"other","decision":"approve","kind":"succeeded"}""", "id", true))
        assertFalse(codec.confirmsAgentDecision("""{"requestId":"id","decision":"approve","kind":"blocked"}""", "id", true))
        assertFalse(codec.confirmsTriggerRun("""{"ok":true,"result":{"status":"skipped"}}"""))
        assertFalse(codec.taskFired("""{"fire":{"kind":"raced"}}""", "id"))
        assertFalse(codec.taskFired("""{"fire":{"kind":"fired","task":{"taskId":"other"}}}""", "id"))
        assertNull(codec.parseAgentApprovals(agentApprovals().replaceFirst("Lunch", "Dinner")))
        assertNull(codec.parseAgentApprovals(agentApprovals().replaceFirst("\"pending\"", "\"done\"")))
        fun read(value: String) = codec.parseExecutionApprovals(value, "run-1", "monthly-statement", "monthly-statement-v3")
        assertNull(read(executionApprovals(digest = "invalid")))
        assertNull(read(executionApprovals(run = "other")))
        assertNull(read(executionApprovals().replaceFirst("\"iteration\":0", "\"iteration\":0.1")))
        assertNull(read(executionApprovals().replaceFirst("\"finished\":false", "\"finished\":false,\"finished\":false")))
        assertTrue(read(executionApprovals().replaceFirst("\"finished\":false", "\"finished\":true"))!!.isEmpty())
        val trigger = RoutineItem("id", AutomationKind.TRIGGER, "Test", "", enabled = false)
        val probe = FakeWorkflowsProbe { frame ->
            BrokerResponseFrame(frame.callId, 200, """{"trigger":{"id":"other","displayName":"Test","enabled":true,
              "revision":2,"triggerType":"cron","cronExpression":"0 9 * * *","timezone":"UTC"}}""")
        }
        assertNull(WorkflowsAgentClient(probe).toggleTrigger(trigger, true))
    }

    @Test
    fun assistantCanOpenButNeverSubmitAReviewAndDismissalKeepsTheExactDraft() = runTest {
        val probe = FakeWorkflowsProbe { null }
        val store = WorkflowsStore(WorkflowsAgentClient(probe), InMemoryWorkflowsCachePersistence())
        store.openNewTriggerEditor("Digest", "Summarize my calendar")
        store.updateEditorDraft { it.copy(preset = SchedulePreset.WEEKDAYS, timeInput = "9:45 PM") }
        val draft = requireNotNull(store.uiState.value.editorDraft)
        val frames = WorkflowsScreenFrames()
        fun frame() = frames.capture(store.uiState.value, setOf("Name", "Instructions", "Weekdays", "One-time", "Cancel", "Review workflow"))
        val actions = ScreenActions<Any, WorkflowsScreenFrame> { store.workflowsScreenSurface(it, frames, this) }
        val assistant = Any()
        val target = requireNotNull(actions.offer(assistant, frame())).targets.single { it.label == "Review workflow" }
        assertTrue(actions.perform(assistant, frame(), target.id, ScreenInput.Press) == true)
        val review = requireNotNull(store.uiState.value.routineReview)
        assertTrue(review.draft === draft)
        assertTrue(review.timing.contains("9:45 PM"))
        assertTrue(actions.offer(assistant, frame())?.targets.isNullOrEmpty())
        assertTrue(WorkflowsContextBuilder.fromState(store.uiState.value).sensitive)
        val redirect = VerifiedAgentOpen("alpha://workflows/approvals", null, 0, null, null)
        assertFalse(WorkflowsAgentOpenHandler.apply(store, redirect) {})
        store.dismissReview()
        assertFalse(WorkflowsAgentOpenHandler.apply(store, redirect) {})
        assertTrue(store.uiState.value.editorDraft === draft)
        assertTrue(store.reviewRoutine(store.uiState.value, RoutineAction.SAVE))
        assertFalse(store.confirmRoutine(review))
        val next = requireNotNull(store.uiState.value.routineReview)
        store.updateEditorDraft { it.copy(instructions = "Revised") }
        assertFalse(store.confirmRoutine(next))
        assertTrue(probe.requests.isEmpty())
    }

    @Test
    fun onlyTheShownRevisionCanChangeAndEachConfirmationDispatchesOnce() = runTest {
        val gate = CompletableDeferred<Unit>()
        var revision = 2
        val probe = FakeWorkflowsProbe { frame ->
            val trigger = """{"id":"row","displayName":"Brief","instructions":"Summarize",
                "revision":$revision,"enabled":false,"triggerType":"cron","cronExpression":"0 8 * * *","timezone":"UTC"}"""
            when {
                frame.method == "DELETE" -> {
                    gate.await()
                    BrokerResponseFrame(frame.callId, 200, """{"ok":true}""")
                }
                frame.path == WorkflowsApiRoutes.TRIGGERS -> BrokerResponseFrame(
                    frame.callId, 200, """{"triggers":[$trigger]}""",
                )
                frame.path == WorkflowsApiRoutes.triggerExecute("row") -> null
                else -> BrokerResponseFrame(frame.callId, 200, """{"runs":[]}""")
            }
        }
        val store = WorkflowsStore(WorkflowsAgentClient(probe), InMemoryWorkflowsCachePersistence())
        assertTrue(store.refreshAll())
        assertTrue(store.openRoutineDetail("row"))
        val before = store.uiState.value
        assertTrue(store.reviewRoutine(before, RoutineAction.POWER))
        val stale = requireNotNull(store.uiState.value.routineReview)
        assertEquals("Enable", stale.label)
        revision++
        assertTrue(store.refreshAll())
        assertFalse(store.confirmRoutine(stale))
        assertFalse(store.reviewRoutine(before, RoutineAction.RUN))
        assertTrue(probe.requests.all { it.method == "GET" })
        assertFalse(store.reviewAndConfirm(RoutineAction.RUN))
        assertEquals("Run unconfirmed. Check run history before trying again.", store.uiState.value.statusNotice)
        assertEquals(AlphaBinderContract.CHAT_REQUEST_TIMEOUT_MS, probe.timeouts[WorkflowsApiRoutes.triggerExecute("row")])
        assertEquals("GET", probe.requests.last().method)
        store.showPanel(WorkflowsPanel.ROUTINE_MENU)
        assertTrue(store.reviewRoutine(store.uiState.value, RoutineAction.DELETE))
        assertEquals(WorkflowsPanel.LIST, store.uiState.value.panel)
        val review = requireNotNull(store.uiState.value.routineReview)
        val deleting = async(start = CoroutineStart.UNDISPATCHED) { store.confirmRoutine(review) }
        assertFalse(store.confirmRoutine(review))
        gate.complete(Unit)
        assertTrue(deleting.await())
        assertEquals("/api/triggers/row?expectedRevision=3", probe.requests.single { it.method == "DELETE" }.path)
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
                """{"executions":[{"id":"old","workflowId":"wf","workflowVersionId":"v1","status":"waiting-approval","finished":false}]}""",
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

        assertFalse(store.reviewAndConfirm(RoutineAction.POWER, "wf-1"))
        assertTrue(store.uiState.value.busyItemIds.isEmpty())

        assertFalse(store.reviewAndConfirm(RoutineAction.RUN, "wf-1"))
        assertTrue(store.uiState.value.busyItemIds.isEmpty())

        assertFalse(store.stopExecution(store.uiState.value, "run-1", "wf-1"))
        assertTrue(store.uiState.value.busyItemIds.isEmpty())
    }
}

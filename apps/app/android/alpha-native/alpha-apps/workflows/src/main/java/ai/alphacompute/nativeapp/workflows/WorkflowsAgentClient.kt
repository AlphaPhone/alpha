package ai.alphacompute.nativeapp.workflows

import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

object WorkflowsApiRoutes {
    const val WORKFLOWS = "/api/workflow/workflows"
    const val TRIGGERS = "/api/triggers"
    const val SCHEDULED_TASKS = "/api/scheduled-tasks?ownerVisibleOnly=1"
    const val APPROVALS_PENDING = "/api/approvals?state=pending&limit=50"

    fun workflowDetail(id: String): String = "$WORKFLOWS/${enc(id)}"
    fun workflowActivate(id: String): String = "$WORKFLOWS/${enc(id)}/activate"
    fun workflowDeactivate(id: String): String = "$WORKFLOWS/${enc(id)}/deactivate"
    fun workflowRun(id: String): String = "$WORKFLOWS/${enc(id)}/run"
    fun workflowExecutions(id: String): String = "$WORKFLOWS/${enc(id)}/executions"
    fun executionDetail(runId: String): String = "/api/workflow/executions/${enc(runId)}"
    fun executionCancel(runId: String): String = "/api/workflow/executions/${enc(runId)}/cancel"
    fun executionApprovals(runId: String): String = "/api/workflow/executions/${enc(runId)}/approvals"
    fun executionApprovalDecide(runId: String, nodeId: String, iteration: Int): String =
        "/api/workflow/executions/${enc(runId)}/approvals/${enc(nodeId)}/$iteration"

    fun trigger(id: String): String = "$TRIGGERS/${enc(id)}"
    fun triggerDelete(id: String, expectedRevision: Int): String =
        "$TRIGGERS/${enc(id)}?expectedRevision=$expectedRevision"
    fun triggerExecute(id: String): String = "$TRIGGERS/${enc(id)}/execute"
    fun triggerRuns(id: String): String = "$TRIGGERS/${enc(id)}/runs"

    fun taskFire(id: String): String = "/api/scheduled-tasks/${enc(id)}/fire"
    fun taskVerb(id: String, verb: String): String = "/api/scheduled-tasks/${enc(id)}/$verb"

    fun approvalResolve(proposalId: String): String = "/api/approvals/${enc(proposalId)}/resolve"

    private fun enc(raw: String): String =
        URLEncoder.encode(raw, StandardCharsets.UTF_8.name()).replace("+", "%20")
}

data class WorkflowsRefreshPayload(
    val routines: Map<AutomationKind, List<RoutineItem>>,
    val approvals: List<PendingApprovalItem>,
    val logs: Map<String, List<WorkflowExecutionLog>>,
    val incomplete: Boolean,
    val ok: Boolean,
)

class WorkflowsAgentClient(
    private val probe: BinderBrokerProbe,
) {
    val isLive: Boolean
        get() = probe.isConnected

    // spec/app/workflows/approvals.md, "The agent's answer shows what it took: approved, denied, or not applied because the asking moved on"
    private suspend fun completeReply(frame: BrokerRequestFrame, status: Int = 200) =
        probe.request(frame)?.takeIf {
            isLive && it.callId == frame.callId && it.isSuccess && it.status == status &&
                it.errorMessage == null && it.bodyBytes == null
        }?.bodyJson

    private suspend fun read(path: String): String? {
        if (!isLive) return null
        return try {
            completeReply(BrokerRequestFrame(nextId("read"), "GET", path))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    suspend fun fetchAll(): WorkflowsRefreshPayload = coroutineScope {
        val workflows = async { WorkflowsJsonCodec.parseWorkflows(read(WorkflowsApiRoutes.WORKFLOWS)) }
        val triggers = async { WorkflowsJsonCodec.parseTriggers(read(WorkflowsApiRoutes.TRIGGERS)) }
        val scheduled = async { WorkflowsJsonCodec.parseScheduledTasks(read(WorkflowsApiRoutes.SCHEDULED_TASKS)) }
        val proposals = async { WorkflowsJsonCodec.parseAgentApprovals(read(WorkflowsApiRoutes.APPROVALS_PENDING)) }
        val routines = buildMap {
            workflows.await()?.let { put(AutomationKind.WORKFLOW, it) }
            triggers.await()?.let { put(AutomationKind.TRIGGER, it) }
            scheduled.await()?.let { put(AutomationKind.SCHEDULED_TASK, it) }
        }
        val agentApprovals = proposals.await()
        val recent = mutableMapOf<String, List<WorkflowExecutionLog>>()
        val pending = mutableListOf<PendingApprovalItem>()
        var incomplete = routines.size < AutomationKind.entries.size || agentApprovals == null
        val histories = workflows.await().orEmpty() + triggers.await().orEmpty()
        for (batch in histories.chunked(4)) {
            val reads = batch.map { item ->
                async {
                    val logs = if (item.kind == AutomationKind.WORKFLOW) fetchWorkflowExecutions(item.id, item.name)
                        else fetchTriggerRuns(item.id, item.name)
                    val approvals = logs.orEmpty().filter { it.canStop }
                        .map { fetchExecutionApprovals(it) }
                    Triple(item.id, logs, approvals)
                }
            }.awaitAll()
            for ((id, logs, approvals) in reads) {
                if (logs != null) recent[id] = logs else incomplete = true
                for (items in approvals) {
                    if (items == null) incomplete = true else pending += items
                }
            }
        }
        pending += agentApprovals.orEmpty()
        WorkflowsRefreshPayload(
            routines, pending.distinctBy { it.id }, recent, incomplete, routines.isNotEmpty() || agentApprovals != null,
        )
    }

    suspend fun toggleWorkflow(workflow: RoutineItem, enable: Boolean): Boolean {
        if (!probe.isConnected) return false
        val path = if (enable) WorkflowsApiRoutes.workflowActivate(workflow.id) else WorkflowsApiRoutes.workflowDeactivate(workflow.id)
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("wf-tog"),
                method = "POST",
                path = path,
                bodyJson = WorkflowsJsonCodec.encodeVersionBody(workflow.versionId),
            ),
        )
        if (resp?.isSuccess != true) return false
        val updated = WorkflowsJsonCodec.parseSingleWorkflow(resp.bodyJson) ?: return false
        return updated.id == workflow.id && updated.enabled == enable && !updated.removed
    }

    // spec/app/workflows/runs.md, "Story: Run a workflow now"
    private suspend fun runNow(
        frame: BrokerRequestFrame,
        timeoutMs: Long = AlphaBinderContract.DEFAULT_REQUEST_TIMEOUT_MS,
        answered: (String) -> RunNowResult,
    ): RunNowResult {
        if (!probe.isConnected) return RunNowResult.Refused
        val resp = probe.request(frame, timeoutMs)
        return when {
            resp == null || resp.errorCode != null -> RunNowResult.Unconfirmed
            resp.isSuccess -> answered(resp.bodyJson)
            else -> RunNowResult.Refused
        }
    }

    internal suspend fun runWorkflowNow(workflow: RoutineItem): RunNowResult {
        val submissionId = UUID.randomUUID().toString()
        return runNow(
            BrokerRequestFrame(
                callId = nextId("wf-run"),
                method = "POST",
                path = WorkflowsApiRoutes.workflowRun(workflow.id),
                bodyJson = WorkflowsJsonCodec.encodeRunBody(submissionId, workflow.versionId),
            ),
        ) { body ->
            WorkflowsJsonCodec.parseSingleExecution(body, workflow.id, workflow.name, submissionId)
                ?.takeIf { it.workflowVersionId == workflow.versionId }
                ?.let { RunNowResult.Started(it) } ?: RunNowResult.Unconfirmed
        }
    }

    // spec/app/workflows/runs.md, "Story: Stop a run"
    suspend fun cancelExecution(
        shown: WorkflowExecutionLog,
        current: () -> Boolean,
    ): WorkflowExecutionLog? {
        if (!shown.canStop || !current()) return null
        fun parse(json: String?) = WorkflowsJsonCodec.parseSingleExecution(json, shown.automationId, shown.automationName)
            ?.takeIf { it.sameExecution(shown) }
        val run = parse(read(WorkflowsApiRoutes.executionDetail(shown.id))) ?: return null
        if (!current() || !isLive) return null
        if (!run.canStop) return run
        val resp = probe.request(
            BrokerRequestFrame(nextId("wf-stop"), "POST", WorkflowsApiRoutes.executionCancel(run.id), bodyJson = "{}"),
        ) ?: return null
        if (!resp.isSuccess) return null
        return parse(resp.bodyJson)?.takeIf { it.finished || it.cancellationRequested }
    }

    suspend fun fetchWorkflowExecutions(workflowId: String, workflowName: String): List<WorkflowExecutionLog>? =
        WorkflowsJsonCodec.parseWorkflowExecutions(
            read(WorkflowsApiRoutes.workflowExecutions(workflowId)), workflowId, workflowName,
        )

    suspend fun fetchExecutionApprovals(run: WorkflowExecutionLog): List<PendingApprovalItem>? =
        WorkflowsJsonCodec.parseExecutionApprovals(
            read(WorkflowsApiRoutes.executionApprovals(run.id)), run.id, run.automationId, run.workflowVersionId,
        )

    // spec/app/workflows/approvals.md, "A tap reads the approval it names again from the agent, whatever the phone believed"
    internal suspend fun readNoticeApprovals(
        workflowId: String,
        runId: String,
        versionId: String,
        offering: Boolean,
        current: () -> Boolean,
    ): List<PendingApprovalItem>? {
        if (!current()) return null
        val workflow = WorkflowsJsonCodec.parseSingleWorkflow(read(WorkflowsApiRoutes.workflowDetail(workflowId)))
            ?: return null
        if (!current() || workflow.id != workflowId) return null
        if (workflow.removed || offering && workflow.versionId != versionId) return emptyList()
        val run = WorkflowsJsonCodec.parseSingleExecution(
            read(WorkflowsApiRoutes.executionDetail(runId)), workflowId, workflow.name,
        ) ?: return null
        if (!current() || run.id != runId || run.workflowVersionId != versionId) return null
        if (!run.canStop) return emptyList()
        val pending = fetchExecutionApprovals(run) ?: return null
        return pending.takeIf { current() && it.all { item -> item.expiresAtMs != null } }
    }

    suspend fun toggleTrigger(trigger: RoutineItem, enable: Boolean): RoutineItem? {
        if (!probe.isConnected) return null
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("tr-tog"),
                method = "PUT",
                path = WorkflowsApiRoutes.trigger(trigger.id),
                bodyJson = WorkflowsJsonCodec.encodeTriggerToggleBody(enable, trigger.revision),
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return WorkflowsJsonCodec.parseSingleTrigger(resp.bodyJson)?.takeIf {
            it.id == trigger.id && it.revision == trigger.revision + 1 && it.enabled == enable
        }
    }

    internal suspend fun executeTriggerNow(triggerId: String): RunNowResult = runNow(
        BrokerRequestFrame(
            callId = nextId("tr-run"),
            method = "POST",
            path = WorkflowsApiRoutes.triggerExecute(triggerId),
            bodyJson = "{}",
        ),
        timeoutMs = AlphaBinderContract.CHAT_REQUEST_TIMEOUT_MS,
    ) { if (WorkflowsJsonCodec.confirmsTriggerRun(it)) RunNowResult.Started() else RunNowResult.Refused }

    suspend fun fetchTriggerRuns(triggerId: String, triggerName: String): List<WorkflowExecutionLog>? =
        WorkflowsJsonCodec.parseTriggerRuns(read(WorkflowsApiRoutes.triggerRuns(triggerId)), triggerId, triggerName)

    private fun RoutineItem.matches(draft: ScheduledWorkflowDraft): Boolean {
        val editing = draft.editingTriggerId != null
        if (editing && (id != draft.editingTriggerId || revision != draft.editingRevision + 1)) return false
        return enabled == (editing && draft.enabled) && name == draft.displayName.trim() &&
            instructions == draft.instructions.trim() && timezone == draft.timezone &&
            WorkflowScheduleCodec.editor(this)?.let {
                it.preset == draft.preset && it.hour == draft.hour && it.minute == draft.minute &&
                    (it.preset != SchedulePreset.ONCE || it.onceInstant() == draft.onceInstant())
            } == true
    }

    suspend fun createTrigger(draft: ScheduledWorkflowDraft): RoutineItem? {
        if (!probe.isConnected) return null
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("tr-add"),
                method = "POST",
                path = WorkflowsApiRoutes.TRIGGERS,
                bodyJson = WorkflowsJsonCodec.encodeTriggerCreateBody(draft),
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return WorkflowsJsonCodec.parseSingleTrigger(resp.bodyJson)?.takeIf { it.matches(draft) }
    }

    suspend fun updateTrigger(triggerId: String, draft: ScheduledWorkflowDraft): RoutineItem? {
        if (!probe.isConnected) return null
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("tr-upd"),
                method = "PUT",
                path = WorkflowsApiRoutes.trigger(triggerId),
                bodyJson = WorkflowsJsonCodec.encodeTriggerUpdateBody(draft),
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return WorkflowsJsonCodec.parseSingleTrigger(resp.bodyJson)?.takeIf { it.matches(draft) }
    }

    suspend fun deleteTrigger(triggerId: String, expectedRevision: Int): Boolean {
        if (!probe.isConnected) return false
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("tr-del"),
                method = "DELETE",
                path = WorkflowsApiRoutes.triggerDelete(triggerId, expectedRevision),
            ),
        )
        return resp?.isSuccess == true && WorkflowsJsonCodec.confirmsRemoval(resp.bodyJson)
    }

    internal suspend fun fireScheduledTask(taskId: String): RunNowResult = runNow(
        BrokerRequestFrame(
            callId = nextId("st-fire"),
            method = "POST",
            path = WorkflowsApiRoutes.taskFire(taskId),
            bodyJson = "{}",
        ),
    ) { if (WorkflowsJsonCodec.taskFired(it, taskId)) RunNowResult.Started() else RunNowResult.Refused }

    internal suspend fun applyScheduledTaskVerb(taskId: String, change: TaskChange): TaskChangeResult {
        if (!probe.isConnected) return TaskChangeResult.UNCONFIRMED
        val key = "key-${UUID.randomUUID().toString().take(8)}"
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("st-verb"),
                method = "POST",
                path = WorkflowsApiRoutes.taskVerb(taskId, change.verb),
                bodyJson = """{"idempotencyKey":"$key"}""",
            ),
        )
        return WorkflowsJsonCodec.taskChangeResult(resp, taskId, change)
    }

    suspend fun decideApproval(
        item: PendingApprovalItem,
        approved: Boolean,
        current: () -> Boolean,
        onDispatch: () -> Unit,
    ): Boolean {
        if (!isLive || approved && !item.supported || !current()) return false
        return when (item.source) {
            ApprovalSource.WORKFLOW_EXECUTION -> {
                val runId = item.runId ?: return false
                val nodeId = item.nodeId ?: return false
                val workflowId = item.workflowId ?: return false
                val version = item.workflowVersionId ?: return false
                val digest = item.requestDigest ?: return false
                val latest = WorkflowsJsonCodec.parseExecutionApprovals(
                    read(WorkflowsApiRoutes.executionApprovals(runId)), runId, workflowId, version,
                ) ?: return false
                if (item !in latest || !current()) return false
                onDispatch()
                val reply = completeReply(
                    BrokerRequestFrame(
                        callId = nextId("wf-dec"),
                        method = "POST",
                        path = WorkflowsApiRoutes.executionApprovalDecide(runId, nodeId, item.iteration),
                        bodyJson = WorkflowsJsonCodec.encodeWorkflowApprovalDecision(version, digest, approved),
                    ),
                    status = 202,
                ) ?: return false
                val answered = WorkflowsJsonCodec.parseExecutionApprovals(
                    reply, runId, workflowId, version, if (approved) "approved" else "denied",
                ) ?: return false
                answered.any { it.nodeId == nodeId && it.iteration == item.iteration && it.requestDigest == digest }
            }
            ApprovalSource.AGENT_PROPOSAL -> {
                val revision = item.revision ?: return false
                val live = WorkflowsJsonCodec.parseAgentApprovals(read(WorkflowsApiRoutes.APPROVALS_PENDING)) ?: return false
                if (item !in live || !current()) return false
                onDispatch()
                val reply = completeReply(
                    BrokerRequestFrame(
                        callId = nextId("ap-dec"),
                        method = "POST",
                        path = WorkflowsApiRoutes.approvalResolve(item.id),
                        bodyJson = WorkflowsJsonCodec.encodeAgentApprovalResolve(revision, approved),
                    ),
                ) ?: return false
                WorkflowsJsonCodec.confirmsAgentDecision(reply, item.id, approved)
            }
        }
    }

    private fun nextId(prefix: String): String = "$prefix-${UUID.randomUUID().toString().take(8)}"
}

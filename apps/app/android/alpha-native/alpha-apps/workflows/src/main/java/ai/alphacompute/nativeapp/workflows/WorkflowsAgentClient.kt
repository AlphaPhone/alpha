package ai.alphacompute.nativeapp.workflows

import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.UUID

object WorkflowsApiRoutes {
    const val WORKFLOWS = "/api/workflow/workflows"
    const val TRIGGERS = "/api/triggers"
    const val SCHEDULED_TASKS = "/api/scheduled-tasks?ownerVisibleOnly=1"
    const val APPROVALS_PENDING = "/api/approvals?state=pending&limit=50"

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
    val workflows: List<RoutineItem>,
    val triggers: List<RoutineItem>,
    val scheduledTasks: List<RoutineItem>,
    val approvals: List<PendingApprovalItem>,
    val recentLogs: List<WorkflowExecutionLog>,
    val ok: Boolean,
)

class WorkflowsAgentClient(
    private val probe: BinderBrokerProbe,
) {
    val isLive: Boolean
        get() = probe.isConnected

    suspend fun fetchAll(): WorkflowsRefreshPayload {
        if (!probe.isConnected) {
            return WorkflowsRefreshPayload(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), ok = false)
        }
        val wfResp = probe.request(BrokerRequestFrame(nextId("wf-list"), "GET", WorkflowsApiRoutes.WORKFLOWS))
        val trResp = probe.request(BrokerRequestFrame(nextId("tr-list"), "GET", WorkflowsApiRoutes.TRIGGERS))
        val stResp = probe.request(BrokerRequestFrame(nextId("st-list"), "GET", WorkflowsApiRoutes.SCHEDULED_TASKS))
        val apResp = probe.request(BrokerRequestFrame(nextId("ap-list"), "GET", WorkflowsApiRoutes.APPROVALS_PENDING))

        val workflows = if (wfResp?.isSuccess == true) WorkflowsJsonCodec.parseWorkflows(wfResp.bodyJson) else emptyList()
        val triggers = if (trResp?.isSuccess == true) WorkflowsJsonCodec.parseTriggers(trResp.bodyJson) else emptyList()
        val tasks = if (stResp?.isSuccess == true) WorkflowsJsonCodec.parseScheduledTasks(stResp.bodyJson) else emptyList()
        val agentApprovals = if (apResp?.isSuccess == true) WorkflowsJsonCodec.parseAgentApprovals(apResp.bodyJson) else emptyList()

        val recentLogs = mutableListOf<WorkflowExecutionLog>()
        val workflowApprovals = mutableListOf<PendingApprovalItem>()
        for (wf in workflows.filterNot { it.removed }.take(8)) {
            val execs = fetchWorkflowExecutions(wf.id, wf.name)
            recentLogs += execs
            for (run in execs.filter { !it.finished || it.status.equals("waiting-approval", ignoreCase = true) }) {
                workflowApprovals += fetchExecutionApprovals(run.id)
            }
        }
        for (tr in triggers.take(6)) {
            recentLogs += fetchTriggerRuns(tr.id, tr.name)
        }
        val anyOk = wfResp?.isSuccess == true || trResp?.isSuccess == true || stResp?.isSuccess == true || apResp?.isSuccess == true
        return WorkflowsRefreshPayload(
            workflows = workflows,
            triggers = triggers,
            scheduledTasks = tasks,
            approvals = (workflowApprovals + agentApprovals).distinctBy { it.id },
            recentLogs = recentLogs.sortedByDescending { it.startedAt },
            ok = anyOk,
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
        return resp?.isSuccess == true
    }

    suspend fun runWorkflowNow(workflow: RoutineItem): WorkflowExecutionLog? {
        if (!probe.isConnected) return null
        val submissionId = "sub-${UUID.randomUUID().toString().take(12)}"
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("wf-run"),
                method = "POST",
                path = WorkflowsApiRoutes.workflowRun(workflow.id),
                bodyJson = WorkflowsJsonCodec.encodeRunBody(submissionId, workflow.versionId),
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return WorkflowsJsonCodec.parseSingleExecution(resp.bodyJson, workflow.id, workflow.name)
    }

    suspend fun cancelExecution(runId: String, workflowId: String): Boolean {
        if (!probe.isConnected) return false
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("wf-stop"),
                method = "POST",
                path = WorkflowsApiRoutes.executionCancel(runId),
                bodyJson = WorkflowsJsonCodec.encodeCancelBody(workflowId),
            ),
        )
        return resp?.isSuccess == true
    }

    suspend fun fetchWorkflowExecutions(workflowId: String, workflowName: String): List<WorkflowExecutionLog> {
        if (!probe.isConnected) return emptyList()
        val resp = probe.request(
            BrokerRequestFrame(nextId("wf-exec"), "GET", WorkflowsApiRoutes.workflowExecutions(workflowId)),
        ) ?: return emptyList()
        if (!resp.isSuccess) return emptyList()
        return WorkflowsJsonCodec.parseWorkflowExecutions(resp.bodyJson, workflowId, workflowName)
    }

    suspend fun fetchExecutionApprovals(runId: String): List<PendingApprovalItem> {
        if (!probe.isConnected) return emptyList()
        val resp = probe.request(
            BrokerRequestFrame(nextId("wf-apr"), "GET", WorkflowsApiRoutes.executionApprovals(runId)),
        ) ?: return emptyList()
        if (!resp.isSuccess) return emptyList()
        return WorkflowsJsonCodec.parseExecutionApprovals(resp.bodyJson)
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
        return WorkflowsJsonCodec.parseSingleTrigger(resp.bodyJson)
    }

    suspend fun executeTriggerNow(triggerId: String): Boolean {
        if (!probe.isConnected) return false
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("tr-run"),
                method = "POST",
                path = WorkflowsApiRoutes.triggerExecute(triggerId),
                bodyJson = "{}",
            ),
        )
        return resp?.isSuccess == true
    }

    suspend fun fetchTriggerRuns(triggerId: String, triggerName: String): List<WorkflowExecutionLog> {
        if (!probe.isConnected) return emptyList()
        val resp = probe.request(
            BrokerRequestFrame(nextId("tr-hist"), "GET", WorkflowsApiRoutes.triggerRuns(triggerId)),
        ) ?: return emptyList()
        if (!resp.isSuccess) return emptyList()
        return WorkflowsJsonCodec.parseTriggerRuns(resp.bodyJson, triggerId, triggerName)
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
        return WorkflowsJsonCodec.parseSingleTrigger(resp.bodyJson)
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
        return WorkflowsJsonCodec.parseSingleTrigger(resp.bodyJson)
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
        return resp?.isSuccess == true
    }

    suspend fun fireScheduledTask(taskId: String): Boolean {
        if (!probe.isConnected) return false
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("st-fire"),
                method = "POST",
                path = WorkflowsApiRoutes.taskFire(taskId),
                bodyJson = "{}",
            ),
        )
        return resp?.isSuccess == true
    }

    suspend fun applyScheduledTaskVerb(taskId: String, verb: String): Boolean {
        if (!probe.isConnected) return false
        val key = "key-${UUID.randomUUID().toString().take(8)}"
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("st-verb"),
                method = "POST",
                path = WorkflowsApiRoutes.taskVerb(taskId, verb),
                bodyJson = """{"idempotencyKey":"$key"}""",
            ),
        )
        return resp?.isSuccess == true
    }

    suspend fun decideApproval(item: PendingApprovalItem, approved: Boolean): Boolean {
        if (!probe.isConnected) return false
        return when (item.source) {
            ApprovalSource.WORKFLOW_EXECUTION -> {
                val runId = item.runId ?: return false
                val nodeId = item.nodeId ?: return false
                val version = item.workflowVersionId.orEmpty()
                val digest = item.requestDigest.orEmpty()
                val resp = probe.request(
                    BrokerRequestFrame(
                        callId = nextId("wf-dec"),
                        method = "POST",
                        path = WorkflowsApiRoutes.executionApprovalDecide(runId, nodeId, item.iteration),
                        bodyJson = WorkflowsJsonCodec.encodeWorkflowApprovalDecision(version, digest, approved),
                    ),
                )
                resp?.isSuccess == true
            }
            ApprovalSource.AGENT_PROPOSAL -> {
                val resp = probe.request(
                    BrokerRequestFrame(
                        callId = nextId("ap-dec"),
                        method = "POST",
                        path = WorkflowsApiRoutes.approvalResolve(item.id),
                        bodyJson = WorkflowsJsonCodec.encodeAgentApprovalResolve(item.id, approved),
                    ),
                )
                resp?.isSuccess == true
            }
        }
    }

    private fun nextId(prefix: String): String = "$prefix-${UUID.randomUUID().toString().take(8)}"
}

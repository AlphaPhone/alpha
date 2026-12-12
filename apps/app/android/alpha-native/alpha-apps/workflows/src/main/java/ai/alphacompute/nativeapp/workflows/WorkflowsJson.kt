package ai.alphacompute.nativeapp.workflows

import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import java.util.Locale

internal sealed interface WJson {
    data class Obj(val entries: Map<String, WJson>) : WJson
    data class Arr(val items: List<WJson>) : WJson
    data class Str(val value: String) : WJson
    data class Num(val raw: String) : WJson {
        fun asLong(): Long? = raw.toLongOrNull() ?: raw.toDoubleOrNull()?.toLong()
        fun asInt(): Int? = raw.toIntOrNull() ?: raw.toDoubleOrNull()?.toInt()
    }
    data class Bool(val value: Boolean) : WJson
    data object Null : WJson
}

internal object WJsonParser {
    fun parse(input: String?): WJson? {
        if (input.isNullOrBlank()) return null
        val cursor = Cursor(input)
        val out = cursor.readValue() ?: return null
        cursor.skipWs()
        return if (cursor.pos == input.length) out else null
    }

    private class Cursor(private val s: String) {
        var pos: Int = 0

        fun skipWs() {
            while (pos < s.length && s[pos].isWhitespace()) pos += 1
        }

        fun readValue(): WJson? {
            skipWs()
            if (pos >= s.length) return null
            return when (s[pos]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()?.let { WJson.Str(it) }
                't' -> if (s.startsWith("true", pos)) { pos += 4; WJson.Bool(true) } else null
                'f' -> if (s.startsWith("false", pos)) { pos += 5; WJson.Bool(false) } else null
                'n' -> if (s.startsWith("null", pos)) { pos += 4; WJson.Null } else null
                '-', in '0'..'9' -> readNumber()
                else -> null
            }
        }

        private fun readObject(): WJson.Obj? {
            pos += 1
            val map = LinkedHashMap<String, WJson>()
            skipWs()
            if (pos < s.length && s[pos] == '}') {
                pos += 1
                return WJson.Obj(map)
            }
            while (pos < s.length) {
                skipWs()
                if (pos >= s.length || s[pos] != '"') return null
                val key = readString() ?: return null
                skipWs()
                if (pos >= s.length || s[pos] != ':') return null
                pos += 1
                val value = readValue() ?: return null
                map[key] = value
                skipWs()
                if (pos >= s.length) return null
                when (s[pos]) {
                    ',' -> pos += 1
                    '}' -> { pos += 1; return WJson.Obj(map) }
                    else -> return null
                }
            }
            return null
        }

        private fun readArray(): WJson.Arr? {
            pos += 1
            val items = ArrayList<WJson>()
            skipWs()
            if (pos < s.length && s[pos] == ']') {
                pos += 1
                return WJson.Arr(items)
            }
            while (pos < s.length) {
                val value = readValue() ?: return null
                items += value
                skipWs()
                if (pos >= s.length) return null
                when (s[pos]) {
                    ',' -> pos += 1
                    ']' -> { pos += 1; return WJson.Arr(items) }
                    else -> return null
                }
            }
            return null
        }

        private fun readString(): String? {
            if (pos >= s.length || s[pos] != '"') return null
            pos += 1
            val sb = StringBuilder()
            while (pos < s.length) {
                val ch = s[pos]
                if (ch == '"') {
                    pos += 1
                    return sb.toString()
                }
                if (ch == '\\') {
                    pos += 1
                    if (pos >= s.length) return null
                    when (val esc = s[pos]) {
                        '"', '\\', '/' -> { sb.append(esc); pos += 1 }
                        'b' -> { sb.append('\b'); pos += 1 }
                        'f' -> { sb.append('\u000C'); pos += 1 }
                        'n' -> { sb.append('\n'); pos += 1 }
                        'r' -> { sb.append('\r'); pos += 1 }
                        't' -> { sb.append('\t'); pos += 1 }
                        'u' -> {
                            if (pos + 4 >= s.length) return null
                            val code = s.substring(pos + 1, pos + 5).toIntOrNull(16) ?: return null
                            sb.append(code.toChar())
                            pos += 5
                        }
                        else -> return null
                    }
                } else {
                    sb.append(ch)
                    pos += 1
                }
            }
            return null
        }

        private fun readNumber(): WJson.Num? {
            val start = pos
            if (s[pos] == '-') pos += 1
            var digits = 0
            while (pos < s.length && s[pos] in '0'..'9') {
                pos += 1
                digits += 1
            }
            if (digits == 0) return null
            if (pos < s.length && s[pos] == '.') {
                pos += 1
                while (pos < s.length && s[pos] in '0'..'9') pos += 1
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                pos += 1
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos += 1
                while (pos < s.length && s[pos] in '0'..'9') pos += 1
            }
            return WJson.Num(s.substring(start, pos))
        }
    }
}

private fun WJson.Obj.str(key: String): String? = (entries[key] as? WJson.Str)?.value
private fun WJson.Obj.bool(key: String): Boolean? = (entries[key] as? WJson.Bool)?.value
private fun WJson.Obj.int(key: String): Int? = (entries[key] as? WJson.Num)?.asInt()
private fun WJson.Obj.long(key: String): Long? = (entries[key] as? WJson.Num)?.asLong()
private fun WJson.Obj.obj(key: String): WJson.Obj? = entries[key] as? WJson.Obj
private fun WJson.Obj.arr(key: String): List<WJson> = (entries[key] as? WJson.Arr)?.items.orEmpty()

object WorkflowsJsonCodec {
    fun parseWorkflows(json: String?): List<RoutineItem> {
        val root = WJsonParser.parse(json) as? WJson.Obj ?: return emptyList()
        return root.arr("workflows").mapNotNull { parseWorkflowObj(it as? WJson.Obj) }
    }

    fun parseSingleWorkflow(json: String?): RoutineItem? {
        val root = WJsonParser.parse(json) as? WJson.Obj ?: return null
        return parseWorkflowObj(root.obj("workflow") ?: root)
    }

    fun parseTriggers(json: String?): List<RoutineItem> {
        val root = WJsonParser.parse(json) as? WJson.Obj ?: return emptyList()
        return root.arr("triggers").mapNotNull { parseTriggerObj(it as? WJson.Obj) }
    }

    fun parseSingleTrigger(json: String?): RoutineItem? {
        val root = WJsonParser.parse(json) as? WJson.Obj ?: return null
        return parseTriggerObj(root.obj("trigger") ?: root)
    }

    fun parseScheduledTasks(json: String?): List<RoutineItem> {
        val root = WJsonParser.parse(json) as? WJson.Obj ?: return emptyList()
        return root.arr("tasks").mapNotNull { parseTaskObj(it as? WJson.Obj) }
    }

    fun parseWorkflowExecutions(
        json: String?,
        workflowId: String,
        workflowName: String,
    ): List<WorkflowExecutionLog> {
        val root = WJsonParser.parse(json) as? WJson.Obj ?: return emptyList()
        val list = root.arr("executions")
        if (list.isNotEmpty()) {
            return list.mapNotNull { parseExecutionObj(it as? WJson.Obj, workflowId, workflowName) }
        }
        return listOfNotNull(parseExecutionObj(root.obj("execution"), workflowId, workflowName))
    }

    fun parseSingleExecution(
        json: String?,
        workflowId: String,
        workflowName: String,
    ): WorkflowExecutionLog? {
        val root = WJsonParser.parse(json) as? WJson.Obj ?: return null
        return parseExecutionObj(root.obj("execution") ?: root, workflowId, workflowName)
    }

    fun parseTriggerRuns(
        json: String?,
        triggerId: String,
        triggerName: String,
    ): List<WorkflowExecutionLog> {
        val root = WJsonParser.parse(json) as? WJson.Obj ?: return emptyList()
        return root.arr("runs").mapIndexedNotNull { idx, elem ->
            val obj = elem as? WJson.Obj ?: return@mapIndexedNotNull null
            val started = obj.long("startedAt")?.toString() ?: obj.str("startedAt") ?: ""
            val finished = obj.long("finishedAt")?.toString() ?: obj.str("finishedAt")
            val status = obj.str("status") ?: "finished"
            WorkflowExecutionLog(
                id = "trun-$triggerId-$idx-$started",
                automationId = triggerId,
                automationName = triggerName,
                automationKind = AutomationKind.TRIGGER,
                status = status,
                startedAt = started,
                stoppedAt = finished,
                finished = status != "running",
                output = if (status == "success") "Trigger executed successfully." else "",
                error = obj.str("error"),
            )
        }
    }

    fun parseAgentApprovals(json: String?): List<PendingApprovalItem> {
        val root = WJsonParser.parse(json) as? WJson.Obj ?: return emptyList()
        val rows = root.arr("proposals").ifEmpty { root.arr("approvals") }
        return rows.mapNotNull { elem ->
            val obj = elem as? WJson.Obj ?: return@mapNotNull null
            val id = obj.str("id") ?: obj.str("proposalId") ?: return@mapNotNull null
            val state = obj.str("state")?.lowercase()
            if (state != null && state != "pending") return@mapNotNull null
            PendingApprovalItem(
                id = id,
                source = ApprovalSource.AGENT_PROPOSAL,
                title = obj.str("title") ?: obj.str("action") ?: "Pending agent approval",
                summary = obj.str("summary") ?: obj.str("description") ?: obj.str("reason") ?: "Review before running.",
                operation = obj.str("operation") ?: obj.str("kind") ?: "Agent action",
                target = obj.str("target") ?: obj.str("app") ?: "Alpha OS",
                account = obj.str("account") ?: "This phone",
                expiresAtMs = obj.long("expiresAt"),
                supported = obj.bool("supported") ?: true,
            )
        }
    }

    fun parseExecutionApprovals(json: String?): List<PendingApprovalItem> {
        val root = WJsonParser.parse(json) as? WJson.Obj ?: return emptyList()
        if (root.bool("finished") == true || root.bool("cancellationRequested") == true) return emptyList()
        return root.arr("approvals").mapNotNull { elem ->
            val obj = elem as? WJson.Obj ?: return@mapNotNull null
            if (obj.str("status")?.lowercase() != "pending") return@mapNotNull null
            val runId = obj.str("runId") ?: root.str("runId") ?: return@mapNotNull null
            val nodeId = obj.str("nodeId") ?: return@mapNotNull null
            val iteration = obj.int("iteration") ?: 0
            val wfId = obj.str("workflowId") ?: root.str("workflowId").orEmpty()
            val wfVersion = obj.str("workflowVersionId") ?: root.str("workflowVersionId").orEmpty()
            PendingApprovalItem(
                id = "wf-$runId-$nodeId-$iteration",
                source = ApprovalSource.WORKFLOW_EXECUTION,
                title = obj.str("title") ?: "Workflow step approval",
                summary = obj.str("summary") ?: "Approve this workflow step to continue.",
                operation = obj.str("operation") ?: "Step approval",
                target = obj.str("target") ?: wfId,
                account = obj.str("account") ?: "This phone",
                expiresAtMs = obj.long("expiresAt"),
                runId = runId,
                workflowId = wfId,
                workflowVersionId = wfVersion,
                nodeId = nodeId,
                iteration = iteration,
                requestDigest = obj.str("requestDigest"),
                supported = obj.bool("supported") ?: true,
            )
        }
    }

    fun encodeRunBody(submissionId: String, expectedVersionId: String): String =
        """{"submissionId":"${BinderJsonCodec.escape(submissionId)}","expectedVersionId":"${BinderJsonCodec.escape(expectedVersionId)}"}"""

    fun encodeCancelBody(workflowId: String): String =
        """{"workflowId":"${BinderJsonCodec.escape(workflowId)}"}"""

    fun encodeVersionBody(expectedVersionId: String): String =
        """{"expectedVersionId":"${BinderJsonCodec.escape(expectedVersionId)}"}"""

    fun encodeTriggerToggleBody(enabled: Boolean, expectedRevision: Int): String =
        """{"enabled":$enabled,"expectedRevision":$expectedRevision}"""

    fun encodeTriggerCreateBody(draft: ScheduledWorkflowDraft): String = buildString {
        append("""{"kind":"prompt"""")
        append(""","displayName":"${BinderJsonCodec.escape(draft.displayName.trim())}"""")
        append(""","instructions":"${BinderJsonCodec.escape(draft.instructions.trim())}"""")
        append(""","timezone":"${BinderJsonCodec.escape(draft.timezone)}"""")
        append(""","enabled":${draft.enabled}""")
        append(""","wakeMode":"inject_now"""")
        appendTimingFields(draft)
        append('}')
    }

    fun encodeTriggerUpdateBody(draft: ScheduledWorkflowDraft): String = buildString {
        append("""{"kind":"prompt"""")
        append(""","displayName":"${BinderJsonCodec.escape(draft.displayName.trim())}"""")
        append(""","instructions":"${BinderJsonCodec.escape(draft.instructions.trim())}"""")
        append(""","timezone":"${BinderJsonCodec.escape(draft.timezone)}"""")
        append(""","expectedRevision":${draft.editingRevision}""")
        appendTimingFields(draft)
        append('}')
    }

    fun encodeWorkflowApprovalDecision(
        expectedVersionId: String,
        requestDigest: String,
        approved: Boolean,
    ): String =
        """{"expectedVersionId":"${BinderJsonCodec.escape(expectedVersionId)}","requestDigest":"${BinderJsonCodec.escape(requestDigest)}","approved":$approved}"""

    fun encodeAgentApprovalResolve(proposalId: String, approved: Boolean): String {
        val stage = if (approved) "Approved" else "Denied"
        val outcome = if (approved) "Confirmed" else "Refused"
        val verdict = if (approved) "Approved" else "Denied"
        return """{"proposalId":"${BinderJsonCodec.escape(proposalId)}","stage":"$stage","outcome":"$outcome","verdict":"$verdict"}"""
    }

    private fun StringBuilder.appendTimingFields(draft: ScheduledWorkflowDraft) {
        require(draft.validTiming)
        val (hour, minute) = requireNotNull(draft.time)
        if (draft.preset == SchedulePreset.ONCE) {
            val iso = "${draft.onceDate}T%02d:%02d:00Z".format(Locale.ROOT, hour, minute)
            append(""","triggerType":"once","scheduledAtIso":"${BinderJsonCodec.escape(iso)}"""")
        } else {
            val cron = WorkflowScheduleCodec.buildCron(draft.preset, hour, minute)
            append(""","triggerType":"cron","cronExpression":"${BinderJsonCodec.escape(cron)}"""")
        }
    }

    private fun parseWorkflowObj(obj: WJson.Obj?): RoutineItem? {
        if (obj == null) return null
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val name = obj.str("name")?.takeIf { it.isNotBlank() } ?: id
        val active = obj.bool("active") ?: false
        val removed = obj.bool("removed") ?: false
        val steps = obj.arr("steps").mapNotNull { elem ->
            val label = (elem as? WJson.Obj)?.str("label")?.takeIf { it.isNotBlank() }
                ?: (elem as? WJson.Str)?.value?.takeIf { it.isNotBlank() }
            label?.let { WorkflowStepSummary(it) }
        }
        val phoneSpec = obj.obj("phoneSpec")
        val triggerObj = phoneSpec?.obj("trigger")
        val triggerKind = triggerObj?.str("kind")
        val scheduleLabel = when {
            obj.bool("hostedDigest") == true -> "Hosted digest schedule"
            triggerKind == "time" -> triggerObj.str("cronExpression")?.let { WorkflowScheduleCodec.describeCron(it) } ?: "Scheduled"
            else -> "Manual or triggered"
        }
        return RoutineItem(
            id = id,
            kind = AutomationKind.WORKFLOW,
            name = name,
            description = obj.str("description").orEmpty(),
            enabled = active,
            removed = removed,
            versionId = obj.str("versionId").orEmpty(),
            scheduleSummary = scheduleLabel,
            status = if (removed) "removed" else if (active) "active" else "paused",
            steps = steps,
        )
    }

    private fun parseTriggerObj(obj: WJson.Obj?): RoutineItem? {
        if (obj == null) return null
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val name = obj.str("displayName")?.takeIf { it.isNotBlank() } ?: id
        val enabled = obj.bool("enabled") ?: false
        val triggerType = obj.str("triggerType") ?: "cron"
        val cronExpr = obj.str("cronExpression")
        val atIso = obj.str("scheduledAtIso")
        val eventKind = obj.str("eventKind")
        val scheduleLabel = when (triggerType) {
            "cron" -> WorkflowScheduleCodec.describeCron(cronExpr)
            "once" -> if (atIso != null) "Once: ${WorkflowScheduleCodec.formatTimestamp(atIso)}" else "One-time"
            "event" -> "On event: ${eventKind ?: "custom"}"
            else -> "Scheduled"
        }
        return RoutineItem(
            id = id,
            kind = AutomationKind.TRIGGER,
            name = name,
            description = obj.str("instructions").orEmpty(),
            instructions = obj.str("instructions").orEmpty(),
            enabled = enabled,
            revision = (obj.int("revision") ?: 1).coerceAtLeast(1),
            scheduleSummary = scheduleLabel,
            cronExpression = cronExpr,
            scheduledAtIso = atIso,
            timezone = obj.str("timezone") ?: "UTC",
            status = if (enabled) "active" else "paused",
        )
    }

    private fun parseTaskObj(obj: WJson.Obj?): RoutineItem? {
        if (obj == null) return null
        if (obj.bool("ownerVisible") == false) return null
        val id = obj.str("taskId")?.takeIf { it.isNotBlank() } ?: return null
        val prompt = obj.str("promptInstructions")?.takeIf { it.isNotBlank() } ?: id
        val stateObj = obj.obj("state")
        val status = stateObj?.str("status")?.lowercase() ?: "scheduled"
        val triggerObj = obj.obj("trigger")
        val tKind = triggerObj?.str("kind") ?: "manual"
        val cronExpr = triggerObj?.str("expression")
        val atIso = triggerObj?.str("atIso")
        val scheduleLabel = when (tKind) {
            "cron" -> WorkflowScheduleCodec.describeCron(cronExpr)
            "once" -> if (atIso != null) "Once: ${WorkflowScheduleCodec.formatTimestamp(atIso)}" else "One-time"
            else -> "Manual task"
        }
        return RoutineItem(
            id = id,
            kind = AutomationKind.SCHEDULED_TASK,
            name = prompt,
            description = obj.str("kind").orEmpty(),
            instructions = prompt,
            enabled = status == "scheduled" && tKind != "manual",
            scheduleSummary = scheduleLabel,
            cronExpression = cronExpr,
            scheduledAtIso = atIso,
            timezone = triggerObj?.str("tz") ?: "UTC",
            status = status,
            lastFiredAt = stateObj?.str("firedAt"),
            lastDecisionLog = stateObj?.str("lastDecisionLog"),
        )
    }

    private fun parseExecutionObj(
        obj: WJson.Obj?,
        fallbackWorkflowId: String,
        fallbackName: String,
    ): WorkflowExecutionLog? {
        if (obj == null) return null
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val events = obj.arr("events").mapNotNull { elem ->
            val ev = elem as? WJson.Obj ?: return@mapNotNull null
            WorkflowRunEvent(
                type = ev.str("type") ?: "Event",
                timestamp = ev.str("timestamp") ?: "",
                nodeId = ev.str("nodeId") ?: "",
                detail = ev.str("message") ?: ev.str("detail") ?: "",
            )
        }
        return WorkflowExecutionLog(
            id = id,
            automationId = obj.str("workflowId") ?: fallbackWorkflowId,
            automationName = fallbackName,
            automationKind = AutomationKind.WORKFLOW,
            workflowVersionId = obj.str("workflowVersionId").orEmpty(),
            status = obj.str("status") ?: "finished",
            startedAt = obj.str("startedAt") ?: "",
            stoppedAt = obj.str("stoppedAt"),
            finished = obj.bool("finished") ?: (obj.str("status") != "running" && obj.str("status") != "waiting-approval"),
            output = obj.str("output").orEmpty(),
            error = obj.str("error"),
            events = events,
        )
    }
}

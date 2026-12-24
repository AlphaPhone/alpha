package ai.alphacompute.nativeapp.workflows

import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import java.time.Instant
import java.time.ZoneId

internal sealed interface WJson {
    data class Obj(val entries: Map<String, WJson>) : WJson
    data class Arr(val items: List<WJson>) : WJson
    data class Str(val value: String) : WJson
    data class Num(val raw: String) : WJson {
        fun asLong(): Long? = raw.toLongOrNull()
        fun asInt(): Int? = raw.toIntOrNull()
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

        fun readValue(depth: Int = 0): WJson? {
            if (depth > 48) return null
            skipWs()
            if (pos >= s.length) return null
            return when (s[pos]) {
                '{' -> readObject(depth + 1)
                '[' -> readArray(depth + 1)
                '"' -> readString()?.let { WJson.Str(it) }
                't' -> if (s.startsWith("true", pos)) { pos += 4; WJson.Bool(true) } else null
                'f' -> if (s.startsWith("false", pos)) { pos += 5; WJson.Bool(false) } else null
                'n' -> if (s.startsWith("null", pos)) { pos += 4; WJson.Null } else null
                '-', in '0'..'9' -> readNumber()
                else -> null
            }
        }

        private fun readObject(depth: Int): WJson.Obj? {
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
                val value = readValue(depth) ?: return null
                if (map.put(key, value) != null) return null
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

        private fun readArray(depth: Int): WJson.Arr? {
            pos += 1
            val items = ArrayList<WJson>()
            skipWs()
            if (pos < s.length && s[pos] == ']') {
                pos += 1
                return WJson.Arr(items)
            }
            while (pos < s.length) {
                val value = readValue(depth) ?: return null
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
                    if (ch < ' ') return null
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
            if (digits == 0 || digits > 1 && s[pos - digits] == '0') return null
            if (pos < s.length && s[pos] == '.') {
                pos += 1
                if (pos >= s.length || s[pos] !in '0'..'9') return null
                while (pos < s.length && s[pos] in '0'..'9') pos += 1
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                pos += 1
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos += 1
                if (pos >= s.length || s[pos] !in '0'..'9') return null
                while (pos < s.length && s[pos] in '0'..'9') pos += 1
            }
            return WJson.Num(s.substring(start, pos))
        }
    }
}

private fun WJson.render(): String = when (this) {
    is WJson.Arr -> items.joinToString(prefix = "[", postfix = "]") { it.render() }
    is WJson.Obj -> entries.entries.joinToString(prefix = "{", postfix = "}") {
        WJson.Str(it.key).render() + ": " + it.value.render()
    }
    is WJson.Str -> "\"" + BinderJsonCodec.escape(value) + "\""
    is WJson.Bool -> value.toString()
    is WJson.Num -> raw
    WJson.Null -> "null"
}

private fun WJson.Obj.str(key: String): String? = (entries[key] as? WJson.Str)?.value
private fun WJson.Obj.bool(key: String): Boolean? = (entries[key] as? WJson.Bool)?.value
private fun WJson.Obj.int(key: String): Int? = (entries[key] as? WJson.Num)?.asInt()
private fun WJson.Obj.long(key: String): Long? = (entries[key] as? WJson.Num)?.asLong()
private fun WJson.Obj.obj(key: String): WJson.Obj? = entries[key] as? WJson.Obj
private fun WJson.Obj.arr(key: String): List<WJson> = (entries[key] as? WJson.Arr)?.items.orEmpty()

object WorkflowsJsonCodec {
    private fun parseRoutines(
        json: String?,
        key: String,
        decode: (WJson.Obj?) -> RoutineItem?,
    ): List<RoutineItem>? {
        val root = WJsonParser.parse(json) as? WJson.Obj ?: return null
        val rows = (root.entries[key] as? WJson.Arr)?.items ?: return null
        val items = rows.map { decode(it as? WJson.Obj) ?: return null }
        return items.takeIf { list -> list.distinctBy { it.id }.size == list.size }?.filterNot { it.removed }
    }

    fun parseWorkflows(json: String?) = parseRoutines(json, "workflows", ::parseWorkflowObj)

    fun parseSingleWorkflow(json: String?): RoutineItem? {
        val root = WJsonParser.parse(json) as? WJson.Obj ?: return null
        return parseWorkflowObj(root.obj("workflow") ?: root)
    }

    fun parseTriggers(json: String?) = parseRoutines(json, "triggers", ::parseTriggerObj)

    fun parseSingleTrigger(json: String?): RoutineItem? {
        val root = WJsonParser.parse(json) as? WJson.Obj ?: return null
        return parseTriggerObj(root.obj("trigger") ?: root)
    }

    fun parseScheduledTasks(json: String?) = parseRoutines(json, "tasks", ::parseTaskObj)

    fun parseWorkflowExecutions(
        json: String?,
        workflowId: String,
        workflowName: String,
    ): List<WorkflowExecutionLog>? {
        val root = WJsonParser.parse(json) as? WJson.Obj ?: return null
        val list = (root.entries["executions"] as? WJson.Arr)?.items ?: return null
        return list.map { parseExecutionObj(it as? WJson.Obj, workflowId, workflowName) ?: return null }
            .takeIf { items -> items.distinctBy { it.id }.size == items.size }
    }

    fun parseSingleExecution(
        json: String?,
        workflowId: String,
        workflowName: String,
        submissionId: String? = null,
    ): WorkflowExecutionLog? {
        val root = WJsonParser.parse(json) as? WJson.Obj ?: return null
        if (submissionId != null && root.str("submissionId") != submissionId) return null
        return parseExecutionObj(root.obj("execution"), workflowId, workflowName)
    }

    fun parseTriggerRuns(
        json: String?,
        triggerId: String,
        triggerName: String,
    ): List<WorkflowExecutionLog>? {
        val root = WJsonParser.parse(json) as? WJson.Obj ?: return null
        val rows = (root.entries["runs"] as? WJson.Arr)?.items ?: return null
        return rows.mapIndexed { idx, elem ->
            val obj = elem as? WJson.Obj ?: return null
            val started = obj.long("startedAt")?.toString() ?: obj.str("startedAt") ?: return null
            val finished = obj.long("finishedAt")?.toString() ?: obj.str("finishedAt")
            val status = obj.str("status") ?: return null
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

    fun parseAgentApprovals(json: String?): List<PendingApprovalItem>? {
        val root = WJsonParser.parse(json) as? WJson.Obj ?: return null
        val rows = (root.entries["approvals"] as? WJson.Arr)?.items ?: return null
        val owner = root.str("ownerEntityId")?.takeIf { it.isNotBlank() } ?: return null
        val keys = listOf("id", "subjectUserId", "state", "action", "payload", "reason", "expiresAt", "updatedAt")
        return rows.map { elem ->
            val obj = elem as? WJson.Obj ?: return null
            if (obj.str("state") != "pending") return null
            val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return null
            val subject = obj.str("subjectUserId")?.takeIf { it.isNotBlank() } ?: return null
            val revision = obj.str("revision") ?: return null
            val snapshot = WJsonParser.parse(revision) as? WJson.Arr ?: return null
            if (snapshot.items != keys.map { obj.entries[it] }) return null
            val expires = runCatching { Instant.parse(obj.str("expiresAt") ?: return null).toEpochMilli() }.getOrNull() ?: return null
            val payload = obj.obj("payload") ?: return null
            val action = obj.str("action") ?: return null
            val title = when (action) {
                "schedule_event" -> "Create calendar event"
                "modify_event" -> "Update calendar event"
                "cancel_event" -> "Cancel calendar event"
                else -> "Unsupported agent request"
            }
            PendingApprovalItem(
                id = id,
                source = ApprovalSource.AGENT_PROPOSAL,
                title = title,
                summary = obj.str("reason") ?: return null,
                operation = action,
                target = payload.render(),
                account = subject,
                expiresAtMs = expires,
                revision = revision,
                ownerEntityId = owner,
                supported = payload.entries.isNotEmpty() && action in setOf("schedule_event", "modify_event", "cancel_event"),
            )
        }.takeIf { items -> items.distinctBy { it.id }.size == items.size }
    }

    fun parseExecutionApprovals(
        json: String?,
        runId: String,
        workflowId: String,
        version: String,
        status: String = "pending",
    ): List<PendingApprovalItem>? {
        val root = WJsonParser.parse(json) as? WJson.Obj ?: return null
        fun WJson.Obj.matchesRun() = str("runId") == runId && str("workflowId") == workflowId &&
            str("workflowVersionId") == version
        if (version.isBlank() || runId.isBlank() || workflowId.isBlank() || !root.matchesRun()) return null
        val finished = root.bool("finished") ?: return null
        val cancelled = root.bool("cancellationRequested") ?: return null
        val rows = (root.entries["approvals"] as? WJson.Arr)?.items ?: return null
        if (status == "pending" && (finished || cancelled)) return emptyList()
        if (rows.size > 100) return null
        val seen = mutableSetOf<Pair<String, Int>>()
        return rows.mapNotNull { elem ->
            val obj = elem as? WJson.Obj ?: return null
            if (!obj.matchesRun()) return null
            val nodeId = obj.str("nodeId")?.takeIf { it.isNotBlank() && it.length <= 200 } ?: return null
            val iteration = obj.int("iteration")?.takeIf { it >= 0 } ?: return null
            if (!seen.add(nodeId to iteration)) return null
            val digest = obj.str("requestDigest")?.takeIf { it.matches(Regex("[0-9a-f]{64}")) } ?: return null
            val supported = obj.bool("supported") ?: return null
            val title = obj.str("title")?.takeIf { it.length <= 500 } ?: return null
            val summary = obj.str("summary")?.takeIf { it.length <= 4000 } ?: return null
            val operation = obj.str("operation")?.takeIf { it.length <= 500 } ?: return null
            val target = obj.str("target")?.takeIf { it.length <= 1000 } ?: return null
            val account = obj.str("account")?.takeIf { it.length <= 500 } ?: return null
            val state = obj.str("status")
            if (state !in setOf("pending", "approved", "denied")) return null
            if (state != status) return@mapNotNull null
            PendingApprovalItem(
                id = "wf-${runId.length}-$runId-$nodeId-$iteration",
                source = ApprovalSource.WORKFLOW_EXECUTION,
                title = title,
                summary = summary,
                operation = operation,
                target = target,
                account = account,
                expiresAtMs = obj.long("expiresAt"),
                runId = runId,
                workflowId = workflowId,
                workflowVersionId = version,
                nodeId = nodeId,
                iteration = iteration,
                requestDigest = digest,
                supported = supported && listOf(title, summary, operation, target, account).all { it.isNotBlank() },
            )
        }
    }

    fun confirmsAgentDecision(json: String?, id: String, approve: Boolean): Boolean {
        val root = WJsonParser.parse(json) as? WJson.Obj ?: return false
        return root.str("requestId") == id && "failure" !in root.entries &&
            root.str("decision") == (if (approve) "approve" else "reject") &&
            root.str("kind") == (if (approve) "succeeded" else "rejected")
    }

    fun confirmsRemoval(json: String?) = (WJsonParser.parse(json) as? WJson.Obj)?.bool("ok") == true

    fun confirmsTriggerRun(json: String?): Boolean {
        val root = WJsonParser.parse(json) as? WJson.Obj ?: return false
        return root.bool("ok") == true && root.obj("result")?.str("status") == "success"
    }

    fun taskFired(json: String?, taskId: String): Boolean {
        val fire = (WJsonParser.parse(json) as? WJson.Obj)?.obj("fire") ?: return false
        return fire.str("kind") == "fired" && fire.obj("task")?.str("taskId") == taskId
    }

    internal fun taskChangeResult(response: BrokerResponseFrame?, taskId: String, change: TaskChange): TaskChangeResult {
        val body = WJsonParser.parse(response?.bodyJson) as? WJson.Obj ?: return TaskChangeResult.UNCONFIRMED
        if (response?.status == 409 && body.str("error") == "not_applicable") return TaskChangeResult.NOT_APPLICABLE
        val task = body.obj("task") ?: return TaskChangeResult.UNCONFIRMED
        return if (response?.isSuccess == true && task.str("taskId") == taskId && task.obj("state")?.str("status") == change.resultStatus) {
            TaskChangeResult.APPLIED
        } else TaskChangeResult.UNCONFIRMED
    }

    fun encodeRunBody(submissionId: String, expectedVersionId: String): String =
        """{"input":{},"submissionId":"${BinderJsonCodec.escape(submissionId)}","expectedVersionId":"${BinderJsonCodec.escape(expectedVersionId)}"}"""

    fun encodeVersionBody(expectedVersionId: String): String =
        """{"expectedVersionId":"${BinderJsonCodec.escape(expectedVersionId)}"}"""

    fun encodeTriggerToggleBody(enabled: Boolean, expectedRevision: Int): String =
        """{"enabled":$enabled,"expectedRevision":$expectedRevision}"""

    fun encodeTriggerCreateBody(draft: ScheduledWorkflowDraft): String = buildString {
        append("""{"kind":"prompt"""")
        append(""","displayName":"${BinderJsonCodec.escape(draft.displayName.trim())}"""")
        append(""","instructions":"${BinderJsonCodec.escape(draft.instructions.trim())}"""")
        append(""","timezone":"${BinderJsonCodec.escape(draft.timezone)}"""")
        append(""","enabled":false""")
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

    fun encodeAgentApprovalResolve(revision: String, approved: Boolean): String {
        val decision = if (approved) "approve" else "reject"
        return """{"decision":"$decision","revision":"${BinderJsonCodec.escape(revision)}"}"""
    }

    private fun StringBuilder.appendTimingFields(draft: ScheduledWorkflowDraft) {
        if (draft.preset == SchedulePreset.ONCE) {
            val iso = requireNotNull(draft.onceInstant()).toString()
            append(""","triggerType":"once","scheduledAtIso":"${BinderJsonCodec.escape(iso)}"""")
        } else {
            val (hour, minute) = requireNotNull(draft.time)
            val cron = WorkflowScheduleCodec.buildCron(draft.preset, hour, minute)
            append(""","triggerType":"cron","cronExpression":"${BinderJsonCodec.escape(cron)}"""")
        }
    }

    private fun parseWorkflowObj(obj: WJson.Obj?): RoutineItem? {
        if (obj == null) return null
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val name = obj.str("name")?.takeIf { it.isNotBlank() } ?: id
        val active = obj.bool("active") ?: return null
        val removed = if ("removed" in obj.entries) obj.bool("removed") ?: return null else false
        if (removed && obj.str("triggerCleanup") !in setOf("pending", "complete")) return null
        val steps = obj.arr("steps").mapNotNull { elem ->
            val label = (elem as? WJson.Obj)?.str("label")?.takeIf { it.isNotBlank() }
                ?: (elem as? WJson.Str)?.value?.takeIf { it.isNotBlank() }
            label?.let { WorkflowStepSummary(it) }
        }
        val metadata = obj.obj("metadata")
        val phoneSpec = WJsonParser.parse(metadata?.str("elizaPhoneWorkflowSpec")) as? WJson.Obj ?: obj.obj("phoneSpec")
        val triggerObj = phoneSpec?.obj("trigger")
        val triggerKind = triggerObj?.str("kind")
        val scheduleLabel = when {
            metadata?.str("elizaHostedDigestV1") != null || obj.bool("hostedDigest") == true -> "Hosted digest schedule"
            triggerKind == "time" -> describeTimeTrigger(triggerObj) ?: "Scheduled"
            else -> "Manual or triggered"
        }
        return RoutineItem(
            id = id,
            kind = AutomationKind.WORKFLOW,
            name = name,
            description = obj.str("description").orEmpty(),
            enabled = active,
            removed = removed,
            versionId = obj.str("versionId")?.takeIf { it.isNotBlank() } ?: return null,
            scheduleSummary = scheduleLabel,
            status = if (removed) "removed" else if (active) "active" else "paused",
            steps = steps,
        )
    }

    private fun describeTimeTrigger(trigger: WJson.Obj): String? {
        val timeZone = trigger.str("timeZone") ?: return null
        val days = trigger.arr("days").map { (it as? WJson.Num)?.asInt() ?: return null }
        return WorkflowScheduleCodec.describeTime(trigger.str("localTime"), days)?.plus(" ($timeZone)")
    }

    private fun parseTriggerObj(obj: WJson.Obj?): RoutineItem? {
        if (obj == null) return null
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val name = obj.str("displayName")?.takeIf { it.isNotBlank() } ?: return null
        val enabled = obj.bool("enabled") ?: return null
        val triggerType = obj.str("triggerType") ?: return null
        val timezone = obj.str("timezone")?.takeIf { it.isNotBlank() } ?: return null
        val zone = runCatching { ZoneId.of(timezone) }.getOrNull()
        val cronExpr = obj.str("cronExpression")
        val atIso = obj.str("scheduledAtIso")
        val eventKind = obj.str("eventKind")
        if (listOfNotNull(cronExpr, atIso, eventKind).size != 1) return null
        val scheduleLabel = when (triggerType) {
            "cron" -> WorkflowScheduleCodec.describeCron(cronExpr ?: return null) + " ($timezone)"
            "once" -> when {
                atIso == null -> return null
                zone == null -> "Once at $atIso"
                else -> "Once at ${WorkflowScheduleCodec.formatTimestamp(atIso, zone)} ($timezone)"
            }
            "event" -> "On event: ${eventKind ?: return null}"
            else -> return null
        }
        return RoutineItem(
            id = id,
            kind = AutomationKind.TRIGGER,
            name = name,
            description = obj.str("instructions").orEmpty(),
            instructions = obj.str("instructions").orEmpty(),
            enabled = enabled,
            revision = obj.int("revision")?.takeIf { it > 0 } ?: return null,
            scheduleSummary = scheduleLabel,
            cronExpression = cronExpr,
            scheduledAtIso = atIso,
            timezone = timezone,
            deliveryConversationId = obj.str("deliveryConversationId"),
            hasProgram = "program" in obj.entries,
            status = if (enabled) "active" else "paused",
        )
    }

    private fun parseTaskObj(obj: WJson.Obj?): RoutineItem? {
        if (obj == null) return null
        if (obj.bool("ownerVisible") != true) return null
        val id = obj.str("taskId")?.takeIf { it.isNotBlank() } ?: return null
        val prompt = obj.str("promptInstructions")?.takeIf { it.isNotBlank() } ?: id
        val stateObj = obj.obj("state")
        val status = stateObj?.str("status")?.lowercase().orEmpty()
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
            enabled = TaskState.from(status).open && (tKind == "cron" || tKind == "once"),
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
        if (obj.str("workflowId") != fallbackWorkflowId) return null
        val status = obj.str("status") ?: return null
        val finished = when (status) {
            "queued", "running", "waiting-approval", "waiting-event", "waiting-timer" -> false
            "finished", "failed", "cancelled" -> true
            else -> return null
        }
        if (obj.bool("finished") != finished) return null
        val startedAt = obj.str("startedAt") ?: return null
        val start = runCatching { Instant.parse(startedAt) }.getOrNull() ?: return null
        val cancellationRequested = "cancellationRequestedAt" in obj.entries
        if (cancellationRequested) {
            val stamp = obj.str("cancellationRequestedAt") ?: return null
            val at = runCatching { Instant.parse(stamp) }.getOrNull() ?: return null
            if (at.isBefore(start)) return null
        }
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
            automationId = fallbackWorkflowId,
            automationName = fallbackName,
            automationKind = AutomationKind.WORKFLOW,
            workflowVersionId = obj.str("workflowVersionId")?.takeIf { it.isNotBlank() } ?: return null,
            status = status,
            startedAt = startedAt,
            stoppedAt = obj.str("stoppedAt"),
            finished = finished,
            cancellationRequested = cancellationRequested,
            output = executionOutput(obj.entries["output"]).orEmpty(),
            error = obj.obj("error")?.str("message"),
            events = events,
        )
    }

    private fun executionOutput(output: WJson?): String? = when (output) {
        is WJson.Str -> output.value
        is WJson.Arr -> (output.items.singleOrNull() as? WJson.Obj)?.str("text")
        is WJson.Obj -> output.str("text")
        else -> null
    }
}

package ai.alphacompute.nativeapp.workflows

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

enum class WorkflowsTab(val label: String) {
    ROUTINES("Routines"),
    APPROVALS("Approvals"),
    RUN_LOGS("Run Logs"),
}

enum class AutomationKind(val label: String) {
    WORKFLOW("Workflow"),
    TRIGGER("Scheduled Prompt"),
    SCHEDULED_TASK("Scheduled Task"),
}

internal enum class TaskChange(val label: String, val verb: String, val resultStatus: String) {
    SKIP("Skip", "skip", "skipped"),
    REOPEN("Reopen", "reopen", "scheduled"),
}

internal enum class TaskChangeResult { APPLIED, NOT_APPLICABLE, UNCONFIRMED }

// spec/app/workflows/automations.md, "Story: Act on an automation"
internal enum class TaskState(val label: String, val change: TaskChange?) {
    SCHEDULED("Scheduled", TaskChange.SKIP),
    FIRED("Sent", TaskChange.SKIP),
    ACKNOWLEDGED("Acknowledged", TaskChange.SKIP),
    COMPLETED("Completed", TaskChange.REOPEN),
    SKIPPED("Skipped", TaskChange.REOPEN),
    FAILED("Failed", TaskChange.REOPEN),
    DISMISSED("Dismissed", null),
    UNAVAILABLE("Unavailable", null);

    val open: Boolean get() = change == TaskChange.SKIP
    val canRun: Boolean get() = this != DISMISSED && this != UNAVAILABLE

    companion object {
        fun from(status: String): TaskState = entries.firstOrNull { it.name.equals(status, ignoreCase = true) } ?: UNAVAILABLE
    }
}

data class WorkflowStepSummary(
    val label: String,
)

data class RoutineItem(
    val id: String,
    val kind: AutomationKind,
    val name: String,
    val description: String,
    val instructions: String = "",
    val enabled: Boolean,
    val removed: Boolean = false,
    val versionId: String = "",
    val revision: Int = 1,
    val scheduleSummary: String = "Manual",
    val cronExpression: String? = null,
    val scheduledAtIso: String? = null,
    val timezone: String = ZoneId.systemDefault().id,
    val status: String = if (enabled) "active" else "paused",
    val lastFiredAt: String? = null,
    val lastDecisionLog: String? = null,
    val deliveryConversationId: String? = null,
    val hasProgram: Boolean = false,
    val steps: List<WorkflowStepSummary> = emptyList(),
) {
    internal val taskState: TaskState? = if (kind == AutomationKind.SCHEDULED_TASK) TaskState.from(status) else null
    internal val canRunNow: Boolean get() = taskState?.canRun ?: true
}

data class WorkflowRunEvent(
    val type: String,
    val timestamp: String,
    val nodeId: String = "",
    val detail: String = "",
)

data class WorkflowExecutionLog(
    val id: String,
    val automationId: String,
    val automationName: String,
    val automationKind: AutomationKind,
    val workflowVersionId: String = "",
    val status: String,
    val startedAt: String,
    val stoppedAt: String? = null,
    val finished: Boolean = true,
    val output: String = "",
    val error: String? = null,
    val events: List<WorkflowRunEvent> = emptyList(),
    val cancellationRequested: Boolean = false,
) {
    val canStop: Boolean get() = automationKind == AutomationKind.WORKFLOW && !finished && !cancellationRequested
    val stopConfirmed: Boolean get() = if (finished) status == "cancelled" else cancellationRequested

    fun sameExecution(other: WorkflowExecutionLog): Boolean =
        id == other.id && automationKind == other.automationKind && automationId == other.automationId &&
            workflowVersionId == other.workflowVersionId && startedAt == other.startedAt
}

internal sealed interface RunNowResult {
    data class Started(val run: WorkflowExecutionLog? = null) : RunNowResult
    data object Refused : RunNowResult
    data object Unconfirmed : RunNowResult
}

enum class ApprovalSource {
    AGENT_PROPOSAL,
    WORKFLOW_EXECUTION,
}

data class PendingApprovalItem(
    val id: String,
    val source: ApprovalSource,
    val title: String,
    val summary: String,
    val operation: String,
    val target: String,
    val account: String = "This phone",
    val expiresAtMs: Long? = null,
    val runId: String? = null,
    val workflowId: String? = null,
    val workflowVersionId: String? = null,
    val nodeId: String? = null,
    val iteration: Int = 0,
    val requestDigest: String? = null,
    val supported: Boolean,
    val revision: String? = null,
    val ownerEntityId: String? = null,
) {
    fun waiting(now: Long): Boolean = expiresAtMs != null && now < expiresAtMs
    fun busy(ids: Set<String>): Boolean = id in ids || runId != null && runId in ids
}

class ApprovalReview internal constructor(
    val item: PendingApprovalItem,
    val openedAt: Long,
    internal val noticeToken: String? = null,
)

internal data class ApprovalTap(val token: String, val runId: String, val workflowId: String, val versionId: String)
internal enum class TapOpening { OPENED, GONE, DEFERRED }

internal fun WorkflowsUiState.readyForNotice(): Boolean =
    panel == WorkflowsPanel.LIST && selectedRoutineId == null && editorDraft == null && filterDraft == null &&
        review == null && routineReview == null && !savingEditor &&
        busyItemIds.all { id -> routines.any { it.id == id } } &&
        !isLoading && !isLoadingDetail && agentLive && AutomationKind.WORKFLOW !in unavailableKinds

enum class RoutineAction { POWER, RUN, DELETE, SAVE }

class RoutineReview internal constructor(
    val action: RoutineAction,
    val routine: RoutineItem?,
    val draft: ScheduledWorkflowDraft?,
) {
    val label: String get() = when (action) {
        RoutineAction.POWER -> if (requireNotNull(routine).enabled) "Pause" else "Enable"
        RoutineAction.RUN -> "Run now"
        RoutineAction.DELETE -> "Delete"
        RoutineAction.SAVE -> if (draft?.editingTriggerId == null) "Create paused schedule" else "Update schedule"
    }

    val timing: String get() {
        if (action == RoutineAction.RUN && routine?.taskState != null) return "This run won’t change the schedule."
        val prepared = draft ?: return routine?.scheduleSummary.orEmpty()
        val (hour, minute) = prepared.time ?: return "Invalid time"
        val whenText = if (prepared.preset == SchedulePreset.ONCE) prepared.onceDate else prepared.preset.label
        return "$whenText at ${WorkflowScheduleCodec.formatClock(hour, minute)} (${prepared.timezone})"
    }
}

enum class SchedulePreset(val label: String, val cronDays: String) {
    DAILY("Daily", "*"),
    WEEKDAYS("Weekdays", "1-5"),
    WEEKENDS("Weekends", "0,6"),
    WEEKLY_MONDAY("Mondays", "1"),
    ONCE("One-time", "");

    internal fun select(draft: ScheduledWorkflowDraft) = draft.copy(preset = this)
}

data class ScheduledWorkflowDraft(
    val editingTriggerId: String? = null,
    val editingRevision: Int = 1,
    val displayName: String = "",
    val instructions: String = "",
    val preset: SchedulePreset = SchedulePreset.DAILY,
    val timeInput: String = "09:00",
    val onceDate: String = "",
    val timezone: String = ZoneId.systemDefault().id,
    val enabled: Boolean = false,
) {
    val time = WorkflowScheduleCodec.parseTimeText(timeInput)
    val validDate = onceDate.length == 10 && runCatching { LocalDate.parse(onceDate).year > 0 }.getOrDefault(false)
    val hour: Int? get() = time?.first
    val minute: Int? get() = time?.second

    fun onceInstant(): Instant? {
        if (!validDate) return null
        val (hour, minute) = time ?: return null
        return runCatching {
            val local = LocalDate.parse(onceDate).atTime(hour, minute)
            local.toInstant(ZoneId.of(timezone).rules.getValidOffsets(local).single())
        }.getOrNull()
    }

    fun timingError(now: Long): String? {
        if (runCatching { ZoneId.of(timezone) }.isFailure) return "Choose a known time zone"
        if (time == null) return "Enter a valid time, such as 09:00 or 8:30 PM"
        if (preset != SchedulePreset.ONCE) return null
        val instant = onceInstant() ?: return "Enter a valid date and choose a time that occurs exactly once in this zone"
        if (!instant.isAfter(Instant.ofEpochMilli(now))) return "Choose a future date and time"
        return null
    }

    fun validationError(now: Long): String? = when {
        displayName.isBlank() || instructions.isBlank() -> "Name and instructions are required"
        instructions.length > 2_000 -> "Limit instructions to 2,000 characters"
        else -> timingError(now)
    }
}

internal enum class WorkflowEditorField(
    val label: String,
    val text: (ScheduledWorkflowDraft) -> String,
    val edit: (ScheduledWorkflowDraft, String) -> ScheduledWorkflowDraft,
) {
    NAME("Name", ScheduledWorkflowDraft::displayName, { draft, text -> draft.copy(displayName = text) }),
    INSTRUCTIONS("Instructions", ScheduledWorkflowDraft::instructions, { draft, text -> draft.copy(instructions = text) }),
    DATE("Date (YYYY-MM-DD)", ScheduledWorkflowDraft::onceDate, { draft, text -> draft.copy(onceDate = text) }),
    TIME("Time (e.g. 09:00 or 8:30 AM)", ScheduledWorkflowDraft::timeInput, { draft, text -> draft.copy(timeInput = text) });

    val multiline: Boolean get() = this == INSTRUCTIONS

    fun available(draft: ScheduledWorkflowDraft) = this != DATE || draft.preset == SchedulePreset.ONCE
}

enum class WorkflowsPanel {
    LIST, FILTERS, ADD, MORE, ROUTINE_MENU,
}

enum class KindFilter(val label: String) {
    ALL("All workflows"),
    WORKFLOWS("Workflows"),
    PROMPTS("Automations"),
    SCHEDULES("Schedules"),
}

enum class StatusFilter(val label: String) {
    ALL("All"),
    ACTIVE("Active"),
    PAUSED("Paused"),
}

data class WorkflowFilters(
    val tab: WorkflowsTab = WorkflowsTab.ROUTINES,
    val kind: KindFilter = KindFilter.ALL,
    val status: StatusFilter = StatusFilter.ALL,
) {
    data class Choice(val label: String, val filters: WorkflowFilters)

    val types: List<Choice> get() = buildList {
        for (kind in KindFilter.entries) add(Choice(kind.label, copy(tab = WorkflowsTab.ROUTINES, kind = kind)))
        add(Choice("Approvals", copy(tab = WorkflowsTab.APPROVALS)))
        add(Choice("Run history", copy(tab = WorkflowsTab.RUN_LOGS)))
    }

    val statuses: List<Choice> get() = if (tab == WorkflowsTab.ROUTINES) {
        StatusFilter.entries.map { Choice(it.label, copy(status = it)) }
    } else emptyList()
}

data class WorkflowsUiState(
    val panel: WorkflowsPanel = WorkflowsPanel.LIST,
    val filters: WorkflowFilters = WorkflowFilters(),
    val filterDraft: WorkflowFilters? = null,
    val searchQuery: String = "",
    val routines: List<RoutineItem> = emptyList(),
    val approvals: List<PendingApprovalItem> = emptyList(),
    val runLogs: List<WorkflowExecutionLog> = emptyList(),
    val selectedRoutineId: String? = null,
    val selectedRoutineLogs: List<WorkflowExecutionLog> = emptyList(),
    val editorDraft: ScheduledWorkflowDraft? = null,
    val review: ApprovalReview? = null,
    val routineReview: RoutineReview? = null,
    val unavailableKinds: Set<AutomationKind> = AutomationKind.entries.toSet(),
    val incomplete: Boolean = false,
    val savingEditor: Boolean = false,
    val isLoading: Boolean = false,
    val isLoadingDetail: Boolean = false,
    val busyItemIds: Set<String> = emptySet(),
    val agentLive: Boolean = false,
    val lastSyncedAtMs: Long? = null,
    val statusNotice: String? = null,
) {
    val showsFilters: Boolean
        get() = panel == WorkflowsPanel.FILTERS && editorDraft == null && selectedRoutine == null

    val activeTab: WorkflowsTab get() = filters.tab
    val pickedFilters: WorkflowFilters get() = filterDraft ?: filters

    val selectedRoutine: RoutineItem?
        get() = routines.firstOrNull { it.id == selectedRoutineId }

    val filteredRoutines: List<RoutineItem>
        get() {
            val q = searchQuery.trim().lowercase(Locale.ROOT)
            return routines.filter { routine ->
                val kind = when (filters.kind) {
                    KindFilter.ALL -> true
                    KindFilter.WORKFLOWS -> routine.kind == AutomationKind.WORKFLOW
                    KindFilter.PROMPTS -> routine.kind == AutomationKind.TRIGGER
                    KindFilter.SCHEDULES -> routine.kind == AutomationKind.SCHEDULED_TASK
                }
                val status = when (filters.status) {
                    StatusFilter.ALL -> true
                    StatusFilter.ACTIVE -> routine.enabled
                    StatusFilter.PAUSED -> !routine.enabled
                }
                !routine.removed && kind && status && (q.isEmpty() ||
                    routine.name.lowercase(Locale.ROOT).contains(q) ||
                    routine.description.lowercase(Locale.ROOT).contains(q) ||
                    routine.instructions.lowercase(Locale.ROOT).contains(q) ||
                    routine.scheduleSummary.lowercase(Locale.ROOT).contains(q))
            }
        }
}

object WorkflowScheduleCodec {
    private val timeFmt = DateTimeFormatter.ofPattern("MMM d, h:mm a", Locale.US)

    fun buildCron(preset: SchedulePreset, hour: Int, minute: Int): String {
        require(preset != SchedulePreset.ONCE && hour in 0..23 && minute in 0..59)
        return "$minute $hour * * ${preset.cronDays}"
    }

    fun editor(item: RoutineItem): ScheduledWorkflowDraft? {
        if (item.hasProgram || item.deliveryConversationId != null || item.kind != AutomationKind.TRIGGER) return null
        val zone = runCatching { ZoneId.of(item.timezone) }.getOrNull() ?: return null
        val draft = ScheduledWorkflowDraft(
            editingTriggerId = item.id,
            editingRevision = item.revision,
            displayName = item.name,
            instructions = item.instructions,
            timezone = item.timezone,
            enabled = item.enabled,
        )
        if (item.scheduledAtIso != null) {
            if (item.cronExpression != null) return null
            val local = runCatching { Instant.parse(item.scheduledAtIso).atZone(zone) }.getOrNull() ?: return null
            return draft.copy(
                preset = SchedulePreset.ONCE,
                onceDate = local.toLocalDate().toString(),
                timeInput = "%02d:%02d".format(Locale.ROOT, local.hour, local.minute),
            ).takeIf { it.onceInstant() == local.toInstant() }
        }
        val (preset, hour, minute) = parseCronPreset(item.cronExpression) ?: return null
        return draft.copy(preset = preset, timeInput = "%02d:%02d".format(Locale.ROOT, hour, minute))
    }

    fun parseCronPreset(cronExpression: String?): Triple<SchedulePreset, Int, Int>? {
        val raw = cronExpression?.trim().orEmpty()
        val match = Regex("""^([0-5]?\d)\s+([01]?\d|2[0-3])\s+\*\s+\*\s+(\S+)$""").matchEntire(raw)
            ?: return null
        val minute = match.groupValues[1].toIntOrNull() ?: return null
        val hour = match.groupValues[2].toIntOrNull() ?: return null
        val dow = match.groupValues[3]
        val preset = when (dow) {
            "*", "0-6", "0,1,2,3,4,5,6" -> SchedulePreset.DAILY
            "1-5", "1,2,3,4,5" -> SchedulePreset.WEEKDAYS
            "0,6", "6,0" -> SchedulePreset.WEEKENDS
            "1" -> SchedulePreset.WEEKLY_MONDAY
            else -> return null
        }
        return Triple(preset, hour, minute)
    }

    fun describeCron(cronExpression: String?): String {
        val parsed = parseCronPreset(cronExpression) ?: return cronExpression?.takeIf { it.isNotBlank() } ?: "Scheduled"
        val (preset, hour, minute) = parsed
        return "${preset.label} at ${formatClock(hour, minute)}"
    }

    fun describeTime(localTime: String?, days: List<Int>): String? {
        val (hour, minute) = parseTimeText(localTime) ?: return null
        if (days.isEmpty() || days.any { it !in 0..6 }) return null
        val preset = parseCronPreset("$minute $hour * * ${days.joinToString(",")}")?.first
        val whenText = preset?.label ?: days.joinToString(", ") {
            DayOfWeek.SUNDAY.plus(it.toLong()).getDisplayName(TextStyle.SHORT, Locale.US)
        }
        return "$whenText at ${formatClock(hour, minute)}"
    }

    fun formatClock(hour: Int, minute: Int): String {
        val h24 = hour.coerceIn(0, 23)
        val min = minute.coerceIn(0, 59)
        val suffix = if (h24 >= 12) "PM" else "AM"
        val h12 = when {
            h24 == 0 -> 12
            h24 > 12 -> h24 - 12
            else -> h24
        }
        return "%d:%02d %s".format(Locale.US, h12, min, suffix)
    }

    fun formatTimestamp(isoOrEpoch: String, zone: ZoneId = ZoneId.systemDefault()): String {
        val trimmed = isoOrEpoch.trim()
        if (trimmed.isEmpty()) return ""
        val epochMs = trimmed.toLongOrNull()
        val instant = if (epochMs != null) {
            Instant.ofEpochMilli(epochMs)
        } else {
            runCatching { Instant.parse(trimmed) }.getOrNull() ?: return trimmed.take(19)
        }
        return instant.atZone(zone).format(timeFmt)
    }

    fun parseTimeText(raw: String?): Pair<Int, Int>? {
        val cleaned = raw?.trim().orEmpty()
        val match = Regex("""^(\d{1,2})(?::(\d{2}))? *(am|pm)?$""", RegexOption.IGNORE_CASE).matchEntire(cleaned)
            ?: return null
        var h = match.groupValues[1].toIntOrNull() ?: return null
        val m = match.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
        val mer = match.groupValues[3].lowercase(Locale.ROOT)
        if (mer.isNotEmpty() && h !in 1..12) return null
        if (mer == "pm" && h in 1..11) h += 12
        if (mer == "am" && h == 12) h = 0
        if (h !in 0..23 || m !in 0..59) return null
        return h to m
    }
}

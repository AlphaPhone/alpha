package ai.alphacompute.nativeapp.workflows

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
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
    val steps: List<WorkflowStepSummary> = emptyList(),
)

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
)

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
    val supported: Boolean = true,
)

enum class SchedulePreset(val label: String, val cronDays: String) {
    DAILY("Daily", "*"),
    WEEKDAYS("Weekdays", "1-5"),
    WEEKENDS("Weekends", "0,6"),
    WEEKLY_MONDAY("Mondays", "1"),
    ONCE("One-time", ""),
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
    val enabled: Boolean = true,
) {
    val time = WorkflowScheduleCodec.parseTimeText(timeInput)
    val validDate = onceDate.length == 10 && runCatching { LocalDate.parse(onceDate).year > 0 }.getOrDefault(false)
    val validTiming = time != null && (preset != SchedulePreset.ONCE || validDate)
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

enum class OgKindFilter(val label: String) {
    ALL("All workflows"),
    WORKFLOWS("Workflows"),
    PROMPTS("Automations"),
    SCHEDULES("Schedules"),
}

enum class OgStatusFilter(val label: String) {
    ALL("All"),
    ACTIVE("Active"),
    PAUSED("Paused"),
}

data class WorkflowFilters(
    val tab: WorkflowsTab = WorkflowsTab.ROUTINES,
    val kind: OgKindFilter = OgKindFilter.ALL,
    val status: OgStatusFilter = OgStatusFilter.ALL,
) {
    data class Choice(val label: String, val filters: WorkflowFilters)

    val types: List<Choice> get() = buildList {
        for (kind in OgKindFilter.entries) add(Choice(kind.label, copy(tab = WorkflowsTab.ROUTINES, kind = kind)))
        add(Choice("Approvals", copy(tab = WorkflowsTab.APPROVALS)))
        add(Choice("Run history", copy(tab = WorkflowsTab.RUN_LOGS)))
    }

    val statuses: List<Choice> get() = if (tab == WorkflowsTab.ROUTINES) {
        OgStatusFilter.entries.map { Choice(it.label, copy(status = it)) }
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
                    OgKindFilter.ALL -> true
                    OgKindFilter.WORKFLOWS -> routine.kind == AutomationKind.WORKFLOW
                    OgKindFilter.PROMPTS -> routine.kind == AutomationKind.TRIGGER
                    OgKindFilter.SCHEDULES -> routine.kind == AutomationKind.SCHEDULED_TASK
                }
                val status = when (filters.status) {
                    OgStatusFilter.ALL -> true
                    OgStatusFilter.ACTIVE -> routine.enabled
                    OgStatusFilter.PAUSED -> !routine.enabled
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
        val h = hour.coerceIn(0, 23)
        val m = minute.coerceIn(0, 59)
        val days = preset.cronDays.ifBlank { "*" }
        return "$m $h * * $days"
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
            else -> SchedulePreset.DAILY
        }
        return Triple(preset, hour, minute)
    }

    fun describeCron(cronExpression: String?): String {
        val parsed = parseCronPreset(cronExpression) ?: return cronExpression?.takeIf { it.isNotBlank() } ?: "Scheduled"
        val (preset, hour, minute) = parsed
        return "${preset.label} at ${formatClock(hour, minute)}"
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
        val match = Regex("""^(\d{1,2})(?::(\d{2}))?\s*(am|pm)?$""", RegexOption.IGNORE_CASE).matchEntire(cleaned)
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

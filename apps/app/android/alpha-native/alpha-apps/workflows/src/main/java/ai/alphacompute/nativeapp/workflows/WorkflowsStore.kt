package ai.alphacompute.nativeapp.workflows

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.AlphaContextContract
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class WorkflowsStore(
    private val agentClient: WorkflowsAgentClient,
    private val cache: WorkflowsCachePersistence,
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val zoneProvider: () -> ZoneId = { ZoneId.systemDefault() },
) {
    private val _uiState = MutableStateFlow(
        WorkflowsUiState(
            routines = cache.loadRoutines(),
            agentLive = agentClient.isLive,
        ),
    )

    val uiState: StateFlow<WorkflowsUiState> = _uiState.asStateFlow()

    fun setAgentLive(live: Boolean) {
        _uiState.update { it.copy(agentLive = live) }
    }

    fun showPanel(panel: WorkflowsPanel) {
        _uiState.update { state ->
            val dismiss = state.showsFilters && panel == WorkflowsPanel.LIST
            state.copy(panel = panel, filterDraft = if (dismiss) null else state.filterDraft)
        }
    }

    internal fun pickFilters(before: WorkflowsUiState, picks: WorkflowFilters): WorkflowsUiState? {
        if (before.pickedFilters == picks) return null
        return changeFilters(before, before.copy(filterDraft = picks.takeUnless { it == before.filters }))
    }

    internal fun applyFilters(before: WorkflowsUiState): WorkflowsUiState? =
        changeFilters(before, before.copy(panel = WorkflowsPanel.LIST, filters = before.pickedFilters, filterDraft = null))

    private fun changeFilters(before: WorkflowsUiState, after: WorkflowsUiState): WorkflowsUiState? {
        if (_uiState.value !== before || !before.showsFilters) return null
        return after.takeIf { _uiState.compareAndSet(before, after) }
    }

    fun openDigestEditor() = openNewTriggerEditor(
        initialName = "Daily digest",
        initialInstructions = "Summarize my schedule and important messages.",
    )

    fun selectTab(tab: WorkflowsTab) {
        _uiState.update { it.copy(filters = it.filters.copy(tab = tab)) }
    }

    fun updateSearch(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun clearStatusNotice() {
        _uiState.update { it.copy(statusNotice = null) }
    }

    suspend fun refreshAll(): Boolean {
        _uiState.update { it.copy(isLoading = true, agentLive = agentClient.isLive) }
        val payload = try {
            agentClient.fetchAll()
        } catch (e: CancellationException) {
            _uiState.update { it.copy(isLoading = false) }
            throw e
        } catch (_: Throwable) {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    agentLive = agentClient.isLive,
                )
            }
            return false
        }
        if (!payload.ok) {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    agentLive = agentClient.isLive,
                )
            }
            return false
        }
        val combinedRoutines = payload.workflows + payload.triggers + payload.scheduledTasks
        cache.saveRoutines(combinedRoutines)
        val selectedId = _uiState.value.selectedRoutineId
        val detailLogs = if (selectedId != null) {
            payload.recentLogs.filter { it.automationId == selectedId }
        } else {
            emptyList()
        }
        _uiState.update { state ->
            state.copy(
                routines = combinedRoutines,
                approvals = payload.approvals,
                runLogs = payload.recentLogs,
                selectedRoutineLogs = if (selectedId != null) detailLogs else state.selectedRoutineLogs,
                isLoading = false,
                agentLive = true,
                lastSyncedAtMs = nowProvider(),
            )
        }
        return true
    }

    suspend fun openRoutineDetail(routineId: String): Boolean {
        val routine = _uiState.value.routines.firstOrNull { it.id == routineId } ?: return false
        val existingLogs = _uiState.value.runLogs.filter { it.automationId == routineId }
        _uiState.update {
            it.copy(
                panel = WorkflowsPanel.LIST,
                selectedRoutineId = routineId,
                selectedRoutineLogs = existingLogs,
                isLoadingDetail = true,
            )
        }
        val (freshLogs, extraApprovals) = try {
            val loadedLogs = when (routine.kind) {
                AutomationKind.WORKFLOW -> agentClient.fetchWorkflowExecutions(routine.id, routine.name)
                AutomationKind.TRIGGER -> agentClient.fetchTriggerRuns(routine.id, routine.name)
                AutomationKind.SCHEDULED_TASK -> {
                    if (!routine.lastFiredAt.isNullOrBlank() || !routine.lastDecisionLog.isNullOrBlank()) {
                        listOf(
                            WorkflowExecutionLog(
                                id = "task-log-${routine.id}",
                                automationId = routine.id,
                                automationName = routine.name,
                                automationKind = AutomationKind.SCHEDULED_TASK,
                                status = routine.status,
                                startedAt = routine.lastFiredAt.orEmpty(),
                                finished = routine.status != "scheduled",
                                output = routine.lastDecisionLog.orEmpty(),
                            ),
                        )
                    } else {
                        emptyList()
                    }
                }
            }
            val loadedApprovals = if (routine.kind == AutomationKind.WORKFLOW) {
                loadedLogs
                    .filter { !it.finished || it.status.equals("waiting-approval", ignoreCase = true) }
                    .flatMap { agentClient.fetchExecutionApprovals(it.id) }
            } else {
                emptyList()
            }
            loadedLogs to loadedApprovals
        } catch (e: CancellationException) {
            _uiState.update { it.copy(isLoadingDetail = false) }
            throw e
        } catch (_: Throwable) {
            _uiState.update { it.copy(isLoadingDetail = false) }
            return true
        }
        _uiState.update { state ->
            val mergedLogs = if (freshLogs.isNotEmpty()) freshLogs else existingLogs
            val mergedApprovals = (extraApprovals + state.approvals).distinctBy { it.id }
            state.copy(
                selectedRoutineLogs = mergedLogs,
                approvals = mergedApprovals,
                isLoadingDetail = false,
            )
        }
        return true
    }

    fun closeRoutineDetail() {
        _uiState.update {
            it.copy(
                panel = WorkflowsPanel.LIST,
                selectedRoutineId = null,
                selectedRoutineLogs = emptyList(),
                isLoadingDetail = false,
            )
        }
    }

    suspend fun toggleRoutineEnabled(routineId: String): Boolean {
        val routine = _uiState.value.routines.firstOrNull { it.id == routineId } ?: return false
        val targetEnabled = !routine.enabled
        val ok = runWhileBusy(routineId) {
            when (routine.kind) {
                AutomationKind.WORKFLOW -> agentClient.toggleWorkflow(routine, targetEnabled)
                AutomationKind.TRIGGER -> agentClient.toggleTrigger(routine, targetEnabled) != null
                AutomationKind.SCHEDULED_TASK -> {
                    val verb = if (targetEnabled) "reopen" else "skip"
                    agentClient.applyScheduledTaskVerb(routine.id, verb)
                }
            }
        }
        if (ok) {
            _uiState.update { state ->
                val updated = state.routines.map {
                    if (it.id == routineId) {
                        it.copy(
                            enabled = targetEnabled,
                            revision = if (it.kind == AutomationKind.TRIGGER) it.revision + 1 else it.revision,
                            status = if (targetEnabled) "active" else "paused",
                        )
                    } else {
                        it
                    }
                }
                cache.saveRoutines(updated)
                state.copy(
                    routines = updated,
                    statusNotice = if (targetEnabled) "Enabled ${routine.name}" else "Paused ${routine.name}",
                )
            }
            refreshAll()
            return true
        }
        _uiState.update { it.copy(statusNotice = "Could not update ${routine.name}") }
        return false
    }

    suspend fun runRoutineNow(routineId: String): Boolean {
        val routine = _uiState.value.routines.firstOrNull { it.id == routineId } ?: return false
        val started = runWhileBusy(routineId) {
            when (routine.kind) {
                AutomationKind.WORKFLOW -> {
                    val run = agentClient.runWorkflowNow(routine)
                    if (run != null) {
                        _uiState.update { state ->
                            val logs = listOf(run) + state.runLogs.filterNot { it.id == run.id }
                            val selLogs = if (state.selectedRoutineId == routineId) {
                                listOf(run) + state.selectedRoutineLogs.filterNot { it.id == run.id }
                            } else {
                                state.selectedRoutineLogs
                            }
                            state.copy(runLogs = logs, selectedRoutineLogs = selLogs)
                        }
                        true
                    } else {
                        false
                    }
                }
                AutomationKind.TRIGGER -> agentClient.executeTriggerNow(routine.id)
                AutomationKind.SCHEDULED_TASK -> agentClient.fireScheduledTask(routine.id)
            }
        }
        if (started) {
            _uiState.update { it.copy(statusNotice = "Started ${routine.name}") }
            refreshAll()
            return true
        }
        _uiState.update { it.copy(statusNotice = "Could not run ${routine.name}") }
        return false
    }

    suspend fun stopExecution(runId: String, workflowId: String): Boolean {
        val ok = runWhileBusy(runId) { agentClient.cancelExecution(runId, workflowId) }
        if (ok) {
            _uiState.update { it.copy(statusNotice = "Cancellation requested") }
            refreshAll()
            return true
        }
        _uiState.update { it.copy(statusNotice = "Could not cancel run") }
        return false
    }

    suspend fun decideApproval(approvalId: String, approve: Boolean): Boolean {
        val item = _uiState.value.approvals.firstOrNull { it.id == approvalId } ?: return false
        val ok = runWhileBusy(approvalId) { agentClient.decideApproval(item, approve) }
        if (ok) {
            _uiState.update { state ->
                state.copy(
                    approvals = state.approvals.filterNot { it.id == approvalId },
                    statusNotice = if (approve) "Approved: ${item.title}" else "Denied: ${item.title}",
                )
            }
            refreshAll()
            return true
        }
        _uiState.update { it.copy(statusNotice = "Could not submit approval decision") }
        return false
    }

    fun openNewTriggerEditor(initialName: String = "", initialInstructions: String = "") {
        _uiState.update {
            it.copy(
                panel = WorkflowsPanel.LIST,
                editorDraft = ScheduledWorkflowDraft(
                    editingTriggerId = null,
                    displayName = initialName,
                    instructions = initialInstructions,
                    preset = SchedulePreset.DAILY,
                    hour = 9,
                    minute = 0,
                    timezone = zoneProvider().id,
                    enabled = true,
                ),
            )
        }
    }

    fun openEditTriggerEditor(triggerId: String): Boolean {
        val existing = _uiState.value.routines.firstOrNull {
            it.id == triggerId && it.kind == AutomationKind.TRIGGER
        } ?: return false
        val parsed = WorkflowScheduleCodec.parseCronPreset(existing.cronExpression)
        _uiState.update {
            it.copy(
                panel = WorkflowsPanel.LIST,
                editorDraft = ScheduledWorkflowDraft(
                    editingTriggerId = existing.id,
                    editingRevision = existing.revision,
                    displayName = existing.name,
                    instructions = existing.instructions,
                    preset = parsed?.first ?: if (existing.scheduledAtIso != null) SchedulePreset.ONCE else SchedulePreset.DAILY,
                    hour = parsed?.second ?: 9,
                    minute = parsed?.third ?: 0,
                    onceDate = existing.scheduledAtIso?.take(10).orEmpty(),
                    timezone = existing.timezone.ifBlank { zoneProvider().id },
                    enabled = existing.enabled,
                ),
            )
        }
        return true
    }

    fun updateEditorDraft(transform: (ScheduledWorkflowDraft) -> ScheduledWorkflowDraft) {
        _uiState.update { state ->
            val current = state.editorDraft ?: return@update state
            state.copy(editorDraft = transform(current))
        }
    }

    fun closeEditor() {
        _uiState.update { it.copy(editorDraft = null) }
    }

    suspend fun saveEditorDraft(): Boolean {
        val draft = _uiState.value.editorDraft ?: return false
        if (draft.displayName.isBlank() || draft.instructions.isBlank()) {
            _uiState.update { it.copy(statusNotice = "Name and instructions are required") }
            return false
        }
        val saved = try {
            if (draft.editingTriggerId == null) {
                agentClient.createTrigger(draft)
            } else {
                agentClient.updateTrigger(draft.editingTriggerId, draft)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        if (saved != null) {
            _uiState.update { state ->
                val nextRoutines = state.routines.filterNot { it.id == saved.id } + saved
                cache.saveRoutines(nextRoutines)
                state.copy(
                    routines = nextRoutines,
                    editorDraft = null,
                    statusNotice = if (draft.editingTriggerId == null) "Created ${saved.name}" else "Updated ${saved.name}",
                )
            }
            refreshAll()
            return true
        }
        _uiState.update { it.copy(statusNotice = "Could not save workflow to Alpha Agent") }
        return false
    }

    suspend fun deleteTrigger(triggerId: String): Boolean {
        val trigger = _uiState.value.routines.firstOrNull {
            it.id == triggerId && it.kind == AutomationKind.TRIGGER
        } ?: return false
        val ok = runWhileBusy(triggerId) { agentClient.deleteTrigger(trigger.id, trigger.revision) }
        if (ok) {
            _uiState.update { state ->
                val remaining = state.routines.filterNot { it.id == triggerId }
                cache.saveRoutines(remaining)
                state.copy(
                    routines = remaining,
                    selectedRoutineId = if (state.selectedRoutineId == triggerId) null else state.selectedRoutineId,
                    statusNotice = "Deleted ${trigger.name}",
                )
            }
            return true
        }
        _uiState.update { it.copy(statusNotice = "Could not delete ${trigger.name}") }
        return false
    }

    private suspend inline fun runWhileBusy(id: String, block: () -> Boolean): Boolean {
        markBusy(id, true)
        return try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            false
        } finally {
            markBusy(id, false)
        }
    }

    private fun markBusy(id: String, busy: Boolean) {
        _uiState.update { state ->
            val next = if (busy) state.busyItemIds + id else state.busyItemIds - id
            state.copy(busyItemIds = next)
        }
    }
}

object WorkflowsContextBuilder {
    fun fromState(state: WorkflowsUiState): ForegroundContextSnapshot {
        val draft = state.editorDraft
        if (draft != null) {
            return ForegroundContextSnapshot(
                view = "workflows",
                route = if (draft.editingTriggerId == null) "/workflows/new" else "/workflows/edit/${draft.editingTriggerId}",
                screen = "workflows-editor",
                focusedEntityId = draft.editingTriggerId,
                summary = "Editing scheduled workflow",
            )
        }
        val selected = state.selectedRoutine
        if (selected != null) {
            return ForegroundContextSnapshot(
                view = "workflows",
                route = "/workflows/routine/${selected.id}",
                screen = "workflows-detail",
                focusedEntityId = selected.id,
                summary = AlphaContextContract.sanitizeSummary(
                    "${selected.name} (${if (selected.enabled) "active" else "paused"})",
                ),
                metadata = mapOf(
                    "kind" to selected.kind.name.lowercase(),
                    "enabled" to selected.enabled.toString(),
                    "logsCount" to state.selectedRoutineLogs.size.toString(),
                ),
            )
        }
        if (state.showsFilters) {
            return ForegroundContextSnapshot(
                view = "workflows",
                route = "/workflows/filters",
                screen = "workflows-filters",
                summary = "Workflow filters",
            )
        }
        return ForegroundContextSnapshot(
            view = "workflows",
            route = "/workflows/${state.activeTab.name.lowercase()}",
            screen = "workflows-list",
            summary = AlphaContextContract.sanitizeSummary(
                "Workflows (${state.activeTab.label}): ${state.filteredRoutines.size} routines, ${state.approvals.size} pending approvals",
            ),
            metadata = mapOf(
                "tab" to state.activeTab.name.lowercase(),
                "routinesCount" to state.filteredRoutines.size.toString(),
                "approvalsCount" to state.approvals.size.toString(),
                "runLogsCount" to state.runLogs.size.toString(),
            ),
        )
    }
}

object WorkflowsAgentOpenHandler {
    fun apply(store: WorkflowsStore, verified: VerifiedAgentOpen, onOpenRoutine: (String) -> Unit): Boolean {
        val target = verified.parseTarget()
        if (target == null || !AlphaAgentOpenRouter.hostMatchesView(target.host, "workflows")) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        when (target.firstSegment()?.lowercase()) {
            "approvals" -> {
                store.closeEditor()
                store.closeRoutineDetail()
                store.selectTab(WorkflowsTab.APPROVALS)
                verified.reply(true, """{"tab":"approvals"}""")
                return true
            }
            "logs", "runs" -> {
                store.closeEditor()
                store.closeRoutineDetail()
                store.selectTab(WorkflowsTab.RUN_LOGS)
                verified.reply(true, """{"tab":"run_logs"}""")
                return true
            }
            "new", "create" -> {
                val name = target.queryOrPayload("name", "title").orEmpty()
                val instructions = target.queryOrPayload("instructions", "prompt").orEmpty()
                store.openNewTriggerEditor(name, instructions)
                verified.reply(true, """{"screen":"workflows-editor"}""")
                return true
            }
            "routine", "workflow" -> {
                val id = target.secondSegment()
                if (id.isNullOrBlank()) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                    return false
                }
                onOpenRoutine(id)
                verified.reply(true, """{"routineId":"${BinderJsonCodec.escape(id)}"}""")
                return true
            }
            else -> {
                store.closeEditor()
                store.closeRoutineDetail()
                store.selectTab(WorkflowsTab.ROUTINES)
                verified.reply(true, """{"screen":"workflows-list"}""")
                return true
            }
        }
    }
}

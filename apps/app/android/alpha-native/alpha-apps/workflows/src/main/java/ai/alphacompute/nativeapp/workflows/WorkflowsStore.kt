package ai.alphacompute.nativeapp.workflows

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.AlphaContextContract
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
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

    // spec/app/workflows/approvals.md, "An answer is sent only from a confirmed review of the asking shown, once per asking unless the agent's record says it never arrived"
    private data class Asking(
        val source: ApprovalSource,
        val id: String,
        val owner: String?,
        val workflow: String?,
        val version: String?,
        val revision: String?,
    )

    private fun PendingApprovalItem.asking() = Asking(
        source, id, ownerEntityId, workflowId, workflowVersionId, requestDigest ?: revision,
    )

    private data class Decision(val expiresAt: Long, val retryAfterRead: Long?)
    private val decisions = mutableMapOf<Asking, Decision>()
    private var decisionSequence = 0L

    private fun PendingApprovalItem.pending(now: Long, readStarted: Long): Boolean {
        if (!waiting(now)) return false
        val decision = decisions[asking()] ?: return true
        return decision.retryAfterRead != null && readStarted >= decision.retryAfterRead
    }

    private fun WorkflowsUiState.pendingApprovals(
        rows: List<PendingApprovalItem>,
        now: Long,
        readStarted: Long,
    ): List<PendingApprovalItem> {
        val shown = approvals.associateBy { it.id }
        return rows.mapNotNull { row ->
            if (!row.pending(now, readStarted)) return@mapNotNull null
            shown[row.id]?.takeIf { it == row } ?: row
        }
    }

    private var listRequest = 0L
    private var detailRequest = 0L
    internal val detailNavigation: Long get() = detailRequest
    private fun routine(id: String) = uiState.value.run {
        routines.singleOrNull { it.id == id && !it.removed && it.kind !in unavailableKinds && !isLoading }
    }

    fun dismissReview() {
        _uiState.update { it.copy(review = null, routineReview = null) }
    }

    fun expireApprovals() {
        val now = nowProvider()
        _uiState.update { state ->
            state.copy(
                approvals = state.approvals.filter { it.waiting(now) },
                review = state.review?.takeIf { it.item.waiting(now) },
            )
        }
    }

    fun setAgentLive(live: Boolean) {
        _uiState.update { it.copy(agentLive = live) }
    }

    private fun WorkflowsUiState.atList() = copy(panel = WorkflowsPanel.LIST, filterDraft = null)

    fun showPanel(panel: WorkflowsPanel) {
        _uiState.update { if (panel == WorkflowsPanel.LIST) it.atList() else it.copy(panel = panel) }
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

    suspend fun refreshAll(fromFilters: WorkflowsUiState? = null): Boolean {
        if (fromFilters != null && (_uiState.value !== fromFilters || !fromFilters.showsFilters ||
                fromFilters.isLoading || !agentClient.isLive)) return false
        val request = ++listRequest
        val readStarted = decisionSequence
        ++detailRequest
        _uiState.update {
            it.copy(isLoading = true, agentLive = agentClient.isLive, review = null, routineReview = null, isLoadingDetail = false)
        }
        val loading = _uiState.value
        val payload = try {
            agentClient.fetchAll()
        } catch (e: CancellationException) {
            if (request == listRequest) _uiState.update { it.copy(isLoading = false) }
            throw e
        } catch (_: Exception) {
            null
        }
        if (request != listRequest) return false
        val previous = _uiState.value
        if (fromFilters != null && previous !== loading) {
            _uiState.update { it.copy(isLoading = false) }
            return false
        }
        val combined = AutomationKind.entries.flatMap { kind ->
            payload?.routines?.get(kind) ?: previous.routines.filter { it.kind == kind }
        }
        if (payload?.ok != true || combined.distinctBy { it.id }.size != combined.size) {
            _uiState.update {
                it.copy(
                    isLoading = false, agentLive = agentClient.isLive, approvals = emptyList(),
                    incomplete = true, unavailableKinds = AutomationKind.entries.toSet(),
                )
            }
            return false
        }
        if (combined != previous.routines) cache.saveRoutines(combined)
        if (previous.selectedRoutineId != null && combined.none {
                it.id == previous.selectedRoutineId && it.kind == previous.selectedRoutine?.kind
            }) closeRoutineDetail()
        val previousLogs = previous.runLogs.groupBy { it.automationId }
        val logs = combined.flatMap { item ->
            payload.logs[item.id] ?: previousLogs[item.id].orEmpty().filter { it.automationKind == item.kind }
        }.distinctBy { it.id }.sortedByDescending {
            it.startedAt.toLongOrNull() ?: runCatching { java.time.Instant.parse(it.startedAt).toEpochMilli() }.getOrDefault(0L)
        }
        val now = nowProvider()
        _uiState.update { state ->
            state.copy(
                routines = combined,
                approvals = state.pendingApprovals(payload.approvals, now, readStarted),
                runLogs = logs,
                selectedRoutineLogs = payload.logs[state.selectedRoutineId] ?: state.selectedRoutineLogs,
                isLoading = false,
                agentLive = agentClient.isLive,
                unavailableKinds = AutomationKind.entries.toSet() - payload.routines.keys,
                incomplete = payload.incomplete || readStarted != decisionSequence,
                lastSyncedAtMs = if (payload.incomplete || readStarted != decisionSequence) state.lastSyncedAtMs else now,
            )
        }
        return true
    }

    internal fun launchRoutineDetail(scope: CoroutineScope, id: String) {
        if (scope.isActive) scope.launch(start = CoroutineStart.UNDISPATCHED) { openRoutineDetail(id) }
    }

    internal fun openMountedRoutine(scope: CoroutineScope, shown: WorkflowsUiState, routine: RoutineItem): Long? {
        if (uiState.value !== shown || !shown.offersRoutineRows() || !agentClient.isLive || this.routine(routine.id) !== routine) {
            return null
        }
        val previous = detailRequest
        launchRoutineDetail(scope, routine.id)
        return detailRequest.takeIf { it != previous && uiState.value.selectedRoutine === routine }
    }

    suspend fun openRoutineDetail(routineId: String): Boolean {
        val routine = _uiState.value.routines.singleOrNull { it.id == routineId } ?: return false
        val request = ++detailRequest
        val readStarted = decisionSequence
        val existingLogs = _uiState.value.runLogs.filter { it.automationId == routineId }
        _uiState.update {
            it.atList().copy(
                selectedRoutineId = routineId,
                selectedRoutineLogs = existingLogs,
                review = null,
                routineReview = null,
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
            if (loadedLogs == null) {
                if (request != detailRequest) return false
                _uiState.update { it.copy(isLoadingDetail = false, incomplete = true, statusNotice = "Run history unavailable") }
                return true
            }
            val loadedApprovals = if (routine.kind == AutomationKind.WORKFLOW) {
                loadedLogs
                    .filter { it.canStop }
                    .flatMap {
                        if (request != detailRequest) return false
                        agentClient.fetchExecutionApprovals(it) ?: run {
                            if (request == detailRequest) _uiState.update { state -> state.copy(incomplete = true) }
                            emptyList()
                        }
                    }
            } else {
                emptyList()
            }
            loadedLogs to loadedApprovals
        } catch (e: CancellationException) {
            if (request == detailRequest) _uiState.update { it.copy(isLoadingDetail = false) }
            throw e
        } catch (_: Exception) {
            if (request != detailRequest) return false
            _uiState.update { it.copy(isLoadingDetail = false) }
            return true
        }
        if (request != detailRequest) return false
        val now = nowProvider()
        _uiState.update { state ->
            val others = state.approvals.filterNot { it.workflowId == routineId }
            state.copy(
                selectedRoutineLogs = freshLogs,
                approvals = (state.pendingApprovals(extraApprovals, now, readStarted) + others)
                    .distinctBy { it.id }.filter { it.waiting(now) },
                isLoadingDetail = false,
            )
        }
        return true
    }

    fun closeRoutineDetail() {
        ++detailRequest
        _uiState.update {
            it.atList().copy(
                selectedRoutineId = null,
                review = null,
                routineReview = null,
                selectedRoutineLogs = emptyList(),
                isLoadingDetail = false,
            )
        }
    }

    fun reviewRoutine(shown: WorkflowsUiState, action: RoutineAction): Boolean {
        if (uiState.value !== shown || shown.review != null || shown.routineReview != null ||
            shown.isLoading || shown.isLoadingDetail || shown.savingEditor || !agentClient.isLive
        ) return false
        val draft = shown.editorDraft
        val selected = if (action == RoutineAction.SAVE) {
            if (draft == null) return false
            val error = draft.validationError(nowProvider())
            if (error != null) {
                _uiState.update { it.copy(statusNotice = error) }
                return false
            }
            val target = draft.editingTriggerId?.let(::routine)
            if (draft.editingTriggerId != null && (target?.kind != AutomationKind.TRIGGER ||
                    target.revision != draft.editingRevision || WorkflowScheduleCodec.editor(target) == null)
            ) {
                _uiState.update { it.copy(statusNotice = "This schedule changed. Reopen it before saving.") }
                return false
            }
            target
        } else {
            val target = shown.selectedRoutine ?: return false
            if (draft != null || routine(target.id) !== target) return false
            if (action == RoutineAction.DELETE && target.kind != AutomationKind.TRIGGER) return false
            if (target.kind == AutomationKind.SCHEDULED_TASK &&
                (action != RoutineAction.RUN || !target.canRunNow)
            ) return false
            target
        }
        if (selected != null && selected.id in shown.busyItemIds) return false
        return _uiState.compareAndSet(shown, shown.atList().copy(routineReview = RoutineReview(action, selected, draft)))
    }

    suspend fun confirmRoutine(review: RoutineReview): Boolean {
        val shown = uiState.value
        val selected = review.routine
        if (shown.routineReview !== review || shown.editorDraft !== review.draft ||
            selected != null && routine(selected.id) !== selected ||
            review.draft == null && shown.selectedRoutine !== selected || !agentClient.isLive
        ) return false
        if (!_uiState.compareAndSet(shown, shown.copy(routineReview = null))) return false
        return when (review.action) {
            RoutineAction.POWER -> toggleRoutineEnabled(requireNotNull(selected))
            RoutineAction.RUN -> runRoutineNow(requireNotNull(selected))
            RoutineAction.DELETE -> deleteTrigger(requireNotNull(selected))
            RoutineAction.SAVE -> saveEditorDraft(requireNotNull(review.draft))
        }
    }

    suspend fun changeTask(shown: WorkflowsUiState): Boolean {
        val task = shown.selectedRoutine ?: return false
        val change = task.taskState?.change ?: return false
        if (uiState.value !== shown || shown.panel != WorkflowsPanel.ROUTINE_MENU || routine(task.id) !== task ||
            !agentClient.isLive || shown.isLoadingDetail || task.id in shown.busyItemIds ||
            shown.editorDraft != null || shown.routineReview != null || shown.review != null
        ) return false
        if (!_uiState.compareAndSet(shown, shown.atList())) return false
        var result = TaskChangeResult.UNCONFIRMED
        val ok = runWhileBusy(task.id) {
            result = agentClient.applyScheduledTaskVerb(task.id, change)
            result == TaskChangeResult.APPLIED
        }
        if (ok) refreshAfterReview() else {
            val notice = when {
                result != TaskChangeResult.NOT_APPLICABLE -> "Task update unconfirmed"
                change == TaskChange.REOPEN -> "This task can no longer be reopened."
                else -> "This task can no longer be skipped."
            }
            _uiState.update { it.copy(statusNotice = notice) }
        }
        return ok
    }

    private suspend fun toggleRoutineEnabled(routine: RoutineItem): Boolean {
        val routineId = routine.id
        val targetEnabled = !routine.enabled
        val ok = runWhileBusy(routineId) {
            when (routine.kind) {
                AutomationKind.WORKFLOW -> agentClient.toggleWorkflow(routine, targetEnabled)
                AutomationKind.TRIGGER -> agentClient.toggleTrigger(routine, targetEnabled) != null
                AutomationKind.SCHEDULED_TASK -> false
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
            refreshAfterReview()
            return true
        }
        _uiState.update { it.copy(statusNotice = "Could not update ${routine.name}") }
        return false
    }

    private suspend fun runRoutineNow(routine: RoutineItem): Boolean {
        val routineId = routine.id
        var result: RunNowResult = RunNowResult.Unconfirmed
        val started = runWhileBusy(routineId) {
            result = when (routine.kind) {
                AutomationKind.WORKFLOW -> agentClient.runWorkflowNow(routine)
                AutomationKind.TRIGGER -> agentClient.executeTriggerNow(routine.id)
                AutomationKind.SCHEDULED_TASK -> agentClient.fireScheduledTask(routine.id)
            }
            result is RunNowResult.Started
        }
        (result as? RunNowResult.Started)?.run?.let { run ->
            _uiState.update { state ->
                val logs = listOf(run) + state.runLogs.filterNot { it.id == run.id }
                val selLogs = if (state.selectedRoutineId == routineId) {
                    listOf(run) + state.selectedRoutineLogs.filterNot { it.id == run.id }
                } else {
                    state.selectedRoutineLogs
                }
                state.copy(runLogs = logs, selectedRoutineLogs = selLogs)
            }
        }
        val notice = when (result) {
            is RunNowResult.Started -> "Started ${routine.name}"
            RunNowResult.Refused -> "Could not run ${routine.name}"
            RunNowResult.Unconfirmed -> "Run unconfirmed. Check run history before trying again."
        }
        _uiState.update { it.copy(statusNotice = notice) }
        if (result != RunNowResult.Refused) refreshAfterReview()
        return started
    }

    // spec/app/workflows/runs.md, "Story: Stop a run"
    suspend fun stopExecution(
        shown: WorkflowsUiState,
        runId: String,
        workflowId: String,
        current: () -> Boolean = { true },
    ): Boolean {
        if (shown !== uiState.value || !current() || !agentClient.isLive || shown.isLoadingDetail ||
            shown.review != null || shown.routineReview != null || shown.editorDraft != null ||
            runId in shown.busyItemIds || routine(workflowId)?.kind != AutomationKind.WORKFLOW
        ) return false
        val logs = if (shown.selectedRoutineId == null) shown.runLogs else shown.selectedRoutineLogs
        val row = logs.singleOrNull { it.id == runId && it.automationId == workflowId && it.canStop } ?: return false
        var receipt: WorkflowExecutionLog? = null
        runWhileBusy(runId) {
            val pending = uiState.value
            receipt = agentClient.cancelExecution(row) { current() && uiState.value === pending }
            receipt != null
        }
        val reply = receipt
        if (reply == null) {
            if (current() && uiState.value.selectedRoutineId == shown.selectedRoutineId) {
                _uiState.update { it.copy(statusNotice = "Stop unconfirmed. Try again.") }
            }
            return false
        }
        fun updated(log: WorkflowExecutionLog) = if (log.sameExecution(reply) && log.canStop) reply else log
        fun related(item: PendingApprovalItem) = item.runId == runId && item.workflowId == workflowId &&
            item.workflowVersionId == reply.workflowVersionId
        _uiState.update { state ->
            state.copy(
                runLogs = state.runLogs.map(::updated),
                selectedRoutineLogs = state.selectedRoutineLogs.map(::updated),
                approvals = state.approvals.filterNot(::related),
                review = state.review?.takeUnless { related(it.item) },
                statusNotice = when {
                    !current() || state != shown -> state.statusNotice
                    !reply.stopConfirmed -> "Run already ended"
                    reply.finished -> "Run stopped"
                    else -> "Cancellation requested"
                },
            )
        }
        return reply.stopConfirmed
    }

    // spec/app/workflows/approvals.md, "A tap reads the approval it names again from the agent, whatever the phone believed"
    internal suspend fun canOfferApproval(item: PendingApprovalItem, current: () -> Boolean): Boolean {
        if (item.source != ApprovalSource.WORKFLOW_EXECUTION) return false
        fun live() = current() && agentClient.isLive && item.waiting(nowProvider()) &&
            uiState.value.approvals.any { it === item }
        val pending = agentClient.readNoticeApprovals(
            item.workflowId ?: return false, item.runId ?: return false, item.workflowVersionId ?: return false,
            offering = true, current = ::live,
        )
        return pending?.contains(item) == true
    }

    // spec/app/workflows/approvals.md, "A tap reads the approval it names again from the agent, whatever the phone believed"
    internal suspend fun openApprovalNotice(
        tap: ApprovalTap,
        current: () -> Boolean,
        matches: suspend (PendingApprovalItem) -> Boolean?,
    ): TapOpening {
        val shown = uiState.value
        fun live() = current() && agentClient.isLive && uiState.value === shown
        if (!shown.readyForNotice() || !live()) return TapOpening.DEFERRED
        val latest = agentClient.readNoticeApprovals(
            tap.workflowId, tap.runId, tap.versionId, offering = false, current = ::live,
        ) ?: return TapOpening.DEFERRED
        for (row in latest) {
            if (!row.waiting(nowProvider())) continue
            val exact = matches(row) ?: return TapOpening.DEFERRED
            if (!live()) return TapOpening.DEFERRED
            if (!exact) continue
            val item = shown.approvals.singleOrNull { it == row } ?: return TapOpening.DEFERRED
            val now = nowProvider()
            if (!item.waiting(now)) break
            val review = ApprovalReview(item, now, tap.token)
            val next = shown.copy(review = review, filters = WorkflowFilters(tab = WorkflowsTab.APPROVALS), statusNotice = null)
            return if (_uiState.compareAndSet(shown, next)) TapOpening.OPENED else TapOpening.DEFERRED
        }
        return TapOpening.GONE
    }

    internal fun noticeUnavailable(ended: Boolean) {
        _uiState.update { it.copy(statusNotice = if (ended) "This workflow approval is no longer available."
            else "Couldn’t verify this approval. Refresh Workflows to try again.") }
    }

    fun openReview(item: PendingApprovalItem): Boolean {
        val state = uiState.value
        val now = nowProvider()
        if (state.isLoading || state.isLoadingDetail || state.review != null ||
            state.routineReview != null || state.editorDraft != null ||
            state.approvals.none { it === item } || item.busy(state.busyItemIds) || !item.waiting(now)
        ) return false
        return _uiState.compareAndSet(state, state.copy(review = ApprovalReview(item, now)))
    }

    suspend fun decideApproval(review: ApprovalReview, approve: Boolean): Boolean {
        val item = review.item
        fun current(): Boolean {
            val state = uiState.value
            val now = nowProvider()
            return state.review === review && state.approvals.any { it === item } && now >= review.openedAt &&
                item.waiting(now) && (!approve || item.supported) && agentClient.isLive
        }
        if (!current() || item.busy(uiState.value.busyItemIds)) return false
        var dispatched = false
        val ok = runWhileBusy(item.id) {
            agentClient.decideApproval(item, approve, ::current) { dispatched = true }
        }
        currentCoroutineContext().ensureActive()
        if (!agentClient.isLive) return false
        val sameReview = uiState.value.review === review
        if (!sameReview && !dispatched) return false
        val asking = item.asking()
        if (dispatched) {
            val now = nowProvider()
            decisions.entries.removeAll { it.value.expiresAt <= now }
            decisions[asking] = Decision(requireNotNull(item.expiresAtMs), if (ok) null else ++decisionSequence)
        }
        _uiState.update { state ->
            val replaced = state.approvals.any { it.id == item.id && it.asking() != asking }
            state.copy(
                review = state.review?.takeUnless { it === review },
                approvals = state.approvals.filterNot { it.asking() == asking },
                incomplete = state.incomplete || dispatched && !ok,
                statusNotice = when {
                    replaced || state.review != null && state.review !== review ||
                        state.routineReview != null || state.editorDraft != null -> state.statusNotice
                    !dispatched -> "Request changed or could not be verified."
                    !ok -> "Decision unconfirmed. Check the current request before trying again."
                    approve -> "Approved ${item.title}"
                    else -> "Denied ${item.title}"
                },
            )
        }
        if (sameReview) refreshAll()
        return ok
    }

    fun openNewTriggerEditor(initialName: String = "", initialInstructions: String = "") {
        _uiState.update {
            it.atList().copy(
                routineReview = null,
                editorDraft = ScheduledWorkflowDraft(
                    editingTriggerId = null,
                    displayName = initialName,
                    instructions = initialInstructions,
                    preset = SchedulePreset.DAILY,
                    timezone = zoneProvider().id,
                    enabled = false,
                ),
            )
        }
    }

    fun openEditTriggerEditor(triggerId: String): Boolean {
        val draft = routine(triggerId)?.let(WorkflowScheduleCodec::editor)
        if (draft == null) {
            _uiState.update {
                it.copy(statusNotice = "Refresh the schedule. Custom schedules and programs cannot be edited here.")
            }
            return false
        }
        _uiState.update { it.atList().copy(editorDraft = draft, routineReview = null) }
        return true
    }

    fun updateEditorDraft(transform: (ScheduledWorkflowDraft) -> ScheduledWorkflowDraft) {
        _uiState.update { state ->
            val current = state.editorDraft ?: return@update state
            if (state.savingEditor) return@update state
            state.copy(editorDraft = transform(current), routineReview = null, statusNotice = null)
        }
    }

    fun closeEditor() {
        _uiState.update { it.copy(editorDraft = null, routineReview = null) }
    }

    private suspend fun saveEditorDraft(draft: ScheduledWorkflowDraft): Boolean {
        val error = draft.validationError(nowProvider())
        if (error != null) {
            _uiState.update { it.copy(statusNotice = error) }
            return false
        }
        _uiState.update { it.copy(savingEditor = true, statusNotice = null) }
        val saved = try {
            if (draft.editingTriggerId == null) {
                agentClient.createTrigger(draft)
            } else {
                agentClient.updateTrigger(draft.editingTriggerId, draft)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } finally {
            _uiState.update { it.copy(savingEditor = false) }
        }
        if (saved != null && _uiState.value.routines.none {
                it.id == saved.id && (it.kind != AutomationKind.TRIGGER || draft.editingTriggerId == null)
            }) {
            _uiState.update { state ->
                val nextRoutines = state.routines.filterNot { it.id == saved.id } + saved
                cache.saveRoutines(nextRoutines)
                state.copy(
                    routines = nextRoutines,
                    editorDraft = state.editorDraft?.takeUnless { it === draft },
                    statusNotice = if (draft.editingTriggerId == null) "Created ${saved.name}" else "Updated ${saved.name}",
                )
            }
            refreshAll()
            return true
        }
        _uiState.update { it.copy(statusNotice = "Save unconfirmed. Check your schedules before retrying.") }
        return false
    }

    private suspend fun deleteTrigger(trigger: RoutineItem): Boolean {
        val triggerId = trigger.id
        val ok = runWhileBusy(triggerId) { agentClient.deleteTrigger(trigger.id, trigger.revision) }
        if (ok) {
            if (_uiState.value.selectedRoutineId == triggerId) closeRoutineDetail()
            _uiState.update { state ->
                val remaining = state.routines.filterNot { it.id == triggerId }
                cache.saveRoutines(remaining)
                state.copy(
                    routines = remaining,
                    statusNotice = "Deleted ${trigger.name}",
                )
            }
            refreshAfterReview()
            return true
        }
        _uiState.update { it.copy(statusNotice = "Could not delete ${trigger.name}") }
        return false
    }

    private suspend fun refreshAfterReview() {
        uiState.first { it.review == null && it.routineReview == null }
        refreshAll()
    }

    private suspend inline fun runWhileBusy(id: String, block: () -> Boolean): Boolean {
        if (id in _uiState.value.busyItemIds) return false
        markBusy(id, true)
        return try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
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
        if (state.review != null || state.routineReview != null) {
            return ForegroundContextSnapshot(
                view = "workflows",
                route = "/workflows",
                screen = "workflows-review",
                summary = "",
                sensitive = true,
            )
        }
        val draft = state.editorDraft
        if (draft != null) {
            return ForegroundContextSnapshot(
                view = "workflows",
                route = if (draft.editingTriggerId == null) "/workflows/new" else "/workflows/edit",
                screen = "workflows-editor",
                summary = "Editing scheduled workflow",
            )
        }
        if (state.selectedRoutine != null) {
            return ForegroundContextSnapshot(
                view = "workflows",
                route = "/workflows/routine",
                screen = "workflows-detail",
                summary = "Workflow details",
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
        val count = state.filteredRoutines.size
        return ForegroundContextSnapshot(
            view = "workflows",
            route = "/workflows/${state.activeTab.name.lowercase()}",
            screen = "workflows-list",
            summary = AlphaContextContract.sanitizeSummary(
                "Workflows (${state.activeTab.label}): $count routines, ${state.approvals.size} pending approvals",
            ),
            metadata = mapOf(
                "tab" to state.activeTab.name.lowercase(),
                "routinesCount" to count.toString(),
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
        val state = store.uiState.value
        if (state.review != null || state.routineReview != null || state.savingEditor || state.editorDraft != null) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
            return false
        }
        val segment = target.firstSegment()?.lowercase()
        val detail = segment == "routine" || segment == "workflow"
        if (target.pathSegments.size > (if (detail) 2 else 1)) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        when (segment) {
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
            null, "list", "routines", "overview" -> {
                store.closeEditor()
                store.closeRoutineDetail()
                store.selectTab(WorkflowsTab.ROUTINES)
                verified.reply(true, """{"screen":"workflows-list"}""")
                return true
            }
            else -> {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                return false
            }
        }
    }
}

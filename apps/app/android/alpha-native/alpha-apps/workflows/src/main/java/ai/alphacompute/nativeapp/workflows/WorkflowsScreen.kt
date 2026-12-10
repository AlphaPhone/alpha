package ai.alphacompute.nativeapp.workflows

import ai.alphacompute.nativeapp.common.ui.MaterialPillSearchBar
import ai.alphacompute.nativeui.theme.AlphaTheme
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val AlphaBrandBlue = Color(0xFF0000FF)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WorkflowsScreen(
    uiState: WorkflowsUiState,
    onSelectTab: (WorkflowsTab) -> Unit,
    onSearchChange: (String) -> Unit,
    onRefresh: () -> Unit,
    onOpenRoutine: (String) -> Unit,
    onCloseRoutine: () -> Unit,
    onToggleRoutine: (String) -> Unit,
    onRunNow: (String) -> Unit,
    onStopExecution: (String, String) -> Unit,
    onDecideApproval: (String, Boolean) -> Unit,
    onOpenNewTrigger: () -> Unit,
    onOpenEditTrigger: (String) -> Unit,
    onDeleteTrigger: (String) -> Unit,
    onUpdateDraft: ((ScheduledWorkflowDraft) -> ScheduledWorkflowDraft) -> Unit,
    onSaveDraft: () -> Unit,
    onCloseEditor: () -> Unit,
    onClearNotice: () -> Unit,
    onAskAlpha: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(uiState.statusNotice) {
        val notice = uiState.statusNotice
        if (!notice.isNullOrBlank()) {
            snackbarHostState.showSnackbar(notice, duration = SnackbarDuration.Short)
            onClearNotice()
        }
    }

    val selected = uiState.selectedRoutine
    if (selected != null) {
        RoutineDetailView(
            routine = selected,
            logs = uiState.selectedRoutineLogs,
            approvals = uiState.approvals.filter { it.workflowId == selected.id },
            isLoadingDetail = uiState.isLoadingDetail,
            busyIds = uiState.busyItemIds,
            snackbarHostState = snackbarHostState,
            onBack = onCloseRoutine,
            onToggleEnabled = { onToggleRoutine(selected.id) },
            onRunNow = { onRunNow(selected.id) },
            onStopExecution = { runId -> onStopExecution(runId, selected.id) },
            onDecideApproval = onDecideApproval,
            onEditTrigger = { onOpenEditTrigger(selected.id) },
            onDeleteTrigger = { onDeleteTrigger(selected.id) },
        )
    } else {
        WorkflowsHomeView(
            uiState = uiState,
            snackbarHostState = snackbarHostState,
            onSelectTab = onSelectTab,
            onSearchChange = onSearchChange,
            onRefresh = onRefresh,
            onOpenRoutine = onOpenRoutine,
            onToggleRoutine = onToggleRoutine,
            onRunNow = onRunNow,
            onStopExecution = onStopExecution,
            onDecideApproval = onDecideApproval,
            onOpenNewTrigger = onOpenNewTrigger,
            onAskAlpha = onAskAlpha,
        )
    }

    val draft = uiState.editorDraft
    if (draft != null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = onCloseEditor,
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            ScheduledWorkflowEditorSheet(
                draft = draft,
                onUpdateDraft = onUpdateDraft,
                onSave = onSaveDraft,
                onCancel = onCloseEditor,
            )
        }
    }
}

@Composable
private fun WorkflowsHomeView(
    uiState: WorkflowsUiState,
    snackbarHostState: SnackbarHostState,
    onSelectTab: (WorkflowsTab) -> Unit,
    onSearchChange: (String) -> Unit,
    onRefresh: () -> Unit,
    onOpenRoutine: (String) -> Unit,
    onToggleRoutine: (String) -> Unit,
    onRunNow: (String) -> Unit,
    onStopExecution: (String, String) -> Unit,
    onDecideApproval: (String, Boolean) -> Unit,
    onOpenNewTrigger: () -> Unit,
    onAskAlpha: () -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            FloatingActionButton(
                onClick = onOpenNewTrigger,
                containerColor = AlphaBrandBlue,
                contentColor = Color.White,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(bottom = 84.dp),
            ) {
                Icon(Icons.Rounded.Add, contentDescription = "New scheduled workflow")
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .statusBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Workflows",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(if (uiState.agentLive) AlphaTheme.colors.ok else MaterialTheme.colorScheme.outline),
                        )
                        Text(
                            text = if (uiState.agentLive) "Active" else "Offline",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Surface(
                    onClick = onAskAlpha,
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Text(
                        text = "Ask Alpha",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }

                Spacer(modifier = Modifier.width(4.dp))

                IconButton(onClick = onRefresh, enabled = !uiState.isLoading) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Refresh workflows",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (uiState.isLoading) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WorkflowsTab.entries.forEach { tab ->
                    val selected = tab == uiState.activeTab
                    val count = when (tab) {
                        WorkflowsTab.ROUTINES -> uiState.filteredRoutines.size
                        WorkflowsTab.APPROVALS -> uiState.approvals.size
                        WorkflowsTab.RUN_LOGS -> uiState.runLogs.size
                    }
                    val alert = tab == WorkflowsTab.APPROVALS && count > 0
                    Surface(
                        onClick = { onSelectTab(tab) },
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) AlphaBrandBlue else MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(
                            1.dp,
                            when {
                                selected -> AlphaBrandBlue
                                alert -> AlphaTheme.colors.warn
                                else -> MaterialTheme.colorScheme.outlineVariant
                            },
                        ),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = tab.label,
                                style = MaterialTheme.typography.labelLarge,
                                color = if (selected) Color.White else MaterialTheme.colorScheme.onSurface,
                            )
                            if (count > 0) {
                                Text(
                                    text = count.toString(),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = when {
                                        selected -> Color.White.copy(alpha = 0.85f)
                                        alert -> AlphaTheme.colors.warn
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            }
                        }
                    }
                }
            }

            when (uiState.activeTab) {
                WorkflowsTab.ROUTINES -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                    ) {
                        MaterialPillSearchBar(
                            query = uiState.searchQuery,
                            onQueryChange = onSearchChange,
                            placeholder = WORKFLOWS_SEARCH_LABEL,
                        )
                    }
                    val list = uiState.filteredRoutines
                    if (list.isEmpty()) {
                        WorkflowsEmptyState(
                            title = if (uiState.searchQuery.isNotBlank()) "No matching routines" else "No routines configured",
                            subtitle = if (uiState.agentLive) {
                                "Create a scheduled workflow to automate briefings, summaries, or checks."
                            } else {
                                "Connect Alpha to load and run workflows."
                            },
                            actionLabel = "New scheduled workflow",
                            onAction = onOpenNewTrigger,
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 104.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(list, key = { "${it.kind.name}-${it.id}" }) { routine ->
                                RoutineRowCard(
                                    routine = routine,
                                    isBusy = routine.id in uiState.busyItemIds,
                                    onClick = { onOpenRoutine(routine.id) },
                                    onToggle = { onToggleRoutine(routine.id) },
                                    onRunNow = { onRunNow(routine.id) },
                                )
                            }
                        }
                    }
                }
                WorkflowsTab.APPROVALS -> {
                    if (uiState.approvals.isEmpty()) {
                        WorkflowsEmptyState(
                            title = "No pending approvals",
                            subtitle = "Actions requiring your review before running will appear here.",
                            actionLabel = "Refresh",
                            onAction = onRefresh,
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 104.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(uiState.approvals, key = { it.id }) { approval ->
                                ApprovalReviewCard(
                                    item = approval,
                                    isBusy = approval.id in uiState.busyItemIds,
                                    onApprove = { onDecideApproval(approval.id, true) },
                                    onDeny = { onDecideApproval(approval.id, false) },
                                )
                            }
                        }
                    }
                }
                WorkflowsTab.RUN_LOGS -> {
                    if (uiState.runLogs.isEmpty()) {
                        WorkflowsEmptyState(
                            title = "No run logs yet",
                            subtitle = "Trigger a routine manually or wait for its next schedule to inspect execution logs.",
                            actionLabel = "Refresh",
                            onAction = onRefresh,
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 104.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(uiState.runLogs, key = { it.id }) { log ->
                                ExecutionLogCard(
                                    log = log,
                                    isBusy = log.id in uiState.busyItemIds,
                                    onStop = if (!log.finished && log.automationKind == AutomationKind.WORKFLOW) {
                                        { onStopExecution(log.id, log.automationId) }
                                    } else {
                                        null
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RoutineRowCard(
    routine: RoutineItem,
    isBusy: Boolean,
    onClick: () -> Unit,
    onToggle: () -> Unit,
    onRunNow: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StatusChip(
                            label = routine.kind.label,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        StatusChip(
                            label = if (routine.enabled) "Active" else "Paused",
                            color = if (routine.enabled) AlphaTheme.colors.ok else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = routine.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Switch(
                    checked = routine.enabled,
                    onCheckedChange = { onToggle() },
                    enabled = !isBusy,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = AlphaBrandBlue,
                    ),
                )
            }

            if (routine.description.isNotBlank()) {
                Text(
                    text = routine.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Schedule,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = routine.scheduleSummary,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                OutlinedButton(
                    onClick = onRunNow,
                    enabled = !isBusy,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Run now")
                }
            }
        }
    }
}

@Composable
private fun ApprovalReviewCard(
    item: PendingApprovalItem,
    isBusy: Boolean,
    onApprove: () -> Unit,
    onDeny: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, AlphaTheme.colors.warn.copy(alpha = 0.6f)),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "NEEDS APPROVAL",
                style = MaterialTheme.typography.labelSmall,
                letterSpacing = 1.2.sp,
                fontWeight = FontWeight.SemiBold,
                color = AlphaTheme.colors.warn,
            )
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = item.summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Operation: ${item.operation}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "Target: ${item.target}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onDeny,
                    enabled = !isBusy,
                    border = BorderStroke(1.dp, AlphaTheme.colors.error),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = AlphaTheme.colors.error),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Deny")
                }
                Button(
                    onClick = onApprove,
                    enabled = !isBusy && item.supported,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AlphaBrandBlue,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Approve")
                }
            }
        }
    }
}

@Composable
private fun ExecutionLogCard(
    log: WorkflowExecutionLog,
    isBusy: Boolean,
    onStop: (() -> Unit)? = null,
) {
    val statusColor = when (log.status.lowercase()) {
        "finished", "success", "completed", "fired" -> AlphaTheme.colors.ok
        "running", "waiting-approval", "scheduled" -> MaterialTheme.colorScheme.primary
        "failed", "error", "rejected", "cancelled" -> AlphaTheme.colors.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = log.automationName,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                StatusChip(label = log.status, color = statusColor)
            }

            if (log.startedAt.isNotBlank()) {
                Text(
                    text = "Started: ${WorkflowScheduleCodec.formatTimestamp(log.startedAt)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (log.output.isNotBlank()) {
                Text(
                    text = log.output,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            if (!log.error.isNullOrBlank()) {
                Text(
                    text = "Error: ${log.error}",
                    style = MaterialTheme.typography.bodySmall,
                    color = AlphaTheme.colors.error,
                )
            }

            if (log.events.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                log.events.take(5).forEach { ev ->
                    Text(
                        text = "${ev.type} ${ev.nodeId} ${WorkflowScheduleCodec.formatTimestamp(ev.timestamp)}".trim(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (onStop != null) {
                OutlinedButton(
                    onClick = onStop,
                    enabled = !isBusy,
                    border = BorderStroke(1.dp, AlphaTheme.colors.error),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = AlphaTheme.colors.error),
                ) {
                    Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Stop run")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RoutineDetailView(
    routine: RoutineItem,
    logs: List<WorkflowExecutionLog>,
    approvals: List<PendingApprovalItem>,
    isLoadingDetail: Boolean,
    busyIds: Set<String>,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onToggleEnabled: () -> Unit,
    onRunNow: () -> Unit,
    onStopExecution: (String) -> Unit,
    onDecideApproval: (String, Boolean) -> Unit,
    onEditTrigger: () -> Unit,
    onDeleteTrigger: () -> Unit,
) {
    val isBusy = routine.id in busyIds
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                ),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    Text(
                        text = routine.name,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                actions = {
                    if (routine.kind == AutomationKind.TRIGGER) {
                        IconButton(onClick = onEditTrigger) {
                            Icon(Icons.Outlined.Edit, contentDescription = "Edit schedule")
                        }
                        IconButton(onClick = onDeleteTrigger, enabled = !isBusy) {
                            Icon(Icons.Outlined.Delete, contentDescription = "Delete workflow")
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (isLoadingDetail) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 104.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "summary-card") {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = routine.kind.label,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    Text(
                                        text = routine.scheduleSummary,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                                Switch(
                                    checked = routine.enabled,
                                    onCheckedChange = { onToggleEnabled() },
                                    enabled = !isBusy,
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = Color.White,
                                        checkedTrackColor = AlphaBrandBlue,
                                    ),
                                )
                            }

                            if (routine.instructions.isNotBlank()) {
                                Text(
                                    text = routine.instructions,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else if (routine.description.isNotBlank()) {
                                Text(
                                    text = routine.description,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }

                            if (routine.steps.isNotEmpty()) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                Text(
                                    text = "Steps",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                routine.steps.forEachIndexed { idx, step ->
                                    Text(
                                        text = "${idx + 1}. ${step.label}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }

                            Button(
                                onClick = onRunNow,
                                enabled = !isBusy,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = AlphaBrandBlue,
                                    contentColor = Color.White,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Run now")
                            }
                        }
                    }
                }

                if (approvals.isNotEmpty()) {
                    items(approvals, key = { it.id }) { apr ->
                        ApprovalReviewCard(
                            item = apr,
                            isBusy = apr.id in busyIds,
                            onApprove = { onDecideApproval(apr.id, true) },
                            onDeny = { onDecideApproval(apr.id, false) },
                        )
                    }
                }

                item(key = "logs-header") {
                    Text(
                        text = "Run History",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }

                if (logs.isEmpty()) {
                    item(key = "no-logs") {
                        Text(
                            text = "No executions recorded yet for this routine.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    items(logs, key = { it.id }) { log ->
                        ExecutionLogCard(
                            log = log,
                            isBusy = log.id in busyIds,
                            onStop = if (!log.finished && log.automationKind == AutomationKind.WORKFLOW) {
                                { onStopExecution(log.id) }
                            } else {
                                null
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ScheduledWorkflowEditorSheet(
    draft: ScheduledWorkflowDraft,
    onUpdateDraft: ((ScheduledWorkflowDraft) -> ScheduledWorkflowDraft) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
) {
    var timeInput by remember(draft.hour, draft.minute) {
        mutableStateOf("%02d:%02d".format(draft.hour, draft.minute))
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (draft.editingTriggerId == null) "New scheduled workflow" else "Edit scheduled workflow",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onCancel) {
                Icon(Icons.Rounded.Close, contentDescription = "Close editor")
            }
        }

        OutlinedTextField(
            value = draft.displayName,
            onValueChange = { value -> onUpdateDraft { it.copy(displayName = value) } },
            label = { Text("Name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = draft.instructions,
            onValueChange = { value -> onUpdateDraft { it.copy(instructions = value) } },
            label = { Text("Instructions for Alpha Agent") },
            minLines = 3,
            maxLines = 6,
            modifier = Modifier.fillMaxWidth(),
        )

        Text(
            text = "Schedule",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SchedulePreset.entries.forEach { preset ->
                FilterChip(
                    selected = draft.preset == preset,
                    onClick = { onUpdateDraft { it.copy(preset = preset) } },
                    label = { Text(preset.label) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = AlphaBrandBlue,
                        selectedLabelColor = Color.White,
                    ),
                )
            }
        }

        if (draft.preset == SchedulePreset.ONCE) {
            OutlinedTextField(
                value = draft.onceDate,
                onValueChange = { value -> onUpdateDraft { it.copy(onceDate = value) } },
                label = { Text("Date (YYYY-MM-DD)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        OutlinedTextField(
            value = timeInput,
            onValueChange = { raw ->
                timeInput = raw
                val parsed = WorkflowScheduleCodec.parseTimeText(raw)
                if (parsed != null) {
                    onUpdateDraft { it.copy(hour = parsed.first, minute = parsed.second) }
                }
            },
            label = { Text("Time (e.g. 09:00 or 8:30 AM)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        Text(
            text = "Timezone: ${draft.timezone}",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(modifier = Modifier.height(6.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(
                onClick = onCancel,
                modifier = Modifier.weight(1f),
            ) {
                Text("Cancel")
            }
            Button(
                onClick = onSave,
                enabled = draft.displayName.isNotBlank() && draft.instructions.isNotBlank(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = AlphaBrandBlue,
                    contentColor = Color.White,
                ),
                modifier = Modifier.weight(1f),
            ) {
                Text("Save")
            }
        }
    }
}

@Composable
private fun StatusChip(label: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = color.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.45f)),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun WorkflowsEmptyState(
    title: String,
    subtitle: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(16.dp))
        Button(
            onClick = onAction,
            colors = ButtonDefaults.buttonColors(
                containerColor = AlphaBrandBlue,
                contentColor = Color.White,
            ),
        ) {
            Text(actionLabel)
        }
    }
}

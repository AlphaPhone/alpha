package ai.alphacompute.nativeapp.workflows

import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import ai.alphacompute.nativeapp.common.screen.screenPlacement
import ai.alphacompute.nativeapp.common.ui.MaterialPillSearchBar
import ai.alphacompute.nativeui.theme.LocalAlphaDarkTheme
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val WORKFLOWS_ASK_ALPHA_DOCK_CLEARANCE = 108.dp

private val AlphaElectricBlue = Color(0xFF0000FF)

@Immutable
private data class OgWorkflowsPalette(
    val isDark: Boolean,
    val background: Color,
    val foreground: Color,
    val secondary: Color,
    val popover: Color,
    val accent: Color,
    val mutedForeground: Color,
    val border: Color,
    val ok: Color,
    val warn: Color,
    val destructive: Color,
)

@Composable
private fun rememberOgWorkflowsPalette(): OgWorkflowsPalette {
    val isDark = LocalAlphaDarkTheme.current ?: isSystemInDarkTheme()
    return remember(isDark) {
        if (isDark) {
            OgWorkflowsPalette(
                isDark = true,
                background = Color(0xFF000000),
                foreground = Color(0xFFFFFFFF),
                secondary = Color(0xFF151515),
                popover = Color(0xFF121212),
                accent = Color(0xFF262626),
                mutedForeground = Color(0xFF9A9A9A),
                border = Color(0xFF262626),
                ok = Color(0xFF05C853),
                warn = Color(0xFFE8A200),
                destructive = Color(0xFFFF453A),
            )
        } else {
            OgWorkflowsPalette(
                isDark = false,
                background = Color(0xFFFFFFFF),
                foreground = Color(0xFF000000),
                secondary = Color(0xFFF3F3F3),
                popover = Color(0xFFFFFFFF),
                accent = Color(0xFFE6E6E6),
                mutedForeground = Color(0xFF666666),
                border = Color(0xFFE5E5E5),
                ok = Color(0xFF147A38),
                warn = Color(0xFF8F5A00),
                destructive = Color(0xFFD93025),
            )
        }
    }
}

private enum class OgKindFilter(val label: String) {
    ALL("All workflows"),
    WORKFLOWS("Workflows"),
    PROMPTS("Automations"),
    SCHEDULES("Schedules"),
}

private enum class OgStatusFilter(val label: String) {
    ALL("All"),
    ACTIVE("Active"),
    PAUSED("Paused"),
}

internal val LocalWorkflowPlacements = staticCompositionLocalOf<ScreenPlacements<WorkflowLayer>> {
    error("Workflow placements unavailable")
}

@Composable
private fun Modifier.workflowControl(layer: WorkflowLayer, label: String, enabled: Boolean = true): Modifier =
    if (enabled) screenPlacement(LocalWorkflowPlacements.current, layer, label) else this

@Composable
internal fun WorkflowsScreen(
    onPanel: (WorkflowsPanel) -> Unit,
    onSearchPlaced: (MountedSearchPill, Boolean) -> Unit,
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
    onOpenDigestEditor: () -> Unit,
    onOpenClockAlarms: () -> Unit,
    onOpenPhoneReminders: () -> Unit,
    onOpenEditTrigger: (String) -> Unit,
    onDeleteTrigger: (String) -> Unit,
    onUpdateDraft: ((ScheduledWorkflowDraft) -> ScheduledWorkflowDraft) -> Unit,
    onSaveDraft: () -> Unit,
    onCloseEditor: () -> Unit,
    onClearNotice: () -> Unit,
) {
    val palette = rememberOgWorkflowsPalette()
    val snackbarHostState = remember { SnackbarHostState() }
    val showAddPage = uiState.panel == WorkflowsPanel.ADD || uiState.panel == WorkflowsPanel.MORE
    val showFilterSheet = uiState.panel == WorkflowsPanel.FILTERS
    var kindFilter by remember { mutableStateOf(OgKindFilter.ALL) }
    var statusFilter by remember { mutableStateOf(OgStatusFilter.ALL) }

    LaunchedEffect(uiState.statusNotice) {
        val notice = uiState.statusNotice
        if (!notice.isNullOrBlank()) {
            val isRoutineSuccess = notice.startsWith("Created ") ||
                notice.startsWith("Updated ") ||
                notice.startsWith("Enabled ") ||
                notice.startsWith("Paused ") ||
                notice.startsWith("Deleted ") ||
                notice.startsWith("Started ")
            if (!isRoutineSuccess) {
                snackbarHostState.showSnackbar(notice, duration = SnackbarDuration.Short)
            }
            onClearNotice()
        }
    }

    BackHandler(enabled = showFilterSheet || showAddPage) {
        onPanel(WorkflowsPanel.LIST)
    }

    val selected = uiState.selectedRoutine

    Box(modifier = Modifier.fillMaxSize()) {
        when {
            selected != null -> OgRoutineDetailView(
                actionsMenuOpen = uiState.panel == WorkflowsPanel.ROUTINE_MENU,
                onMenu = { onPanel(if (it) WorkflowsPanel.ROUTINE_MENU else WorkflowsPanel.LIST) },
                routine = selected,
                logs = uiState.selectedRoutineLogs,
                approvals = uiState.approvals.filter { it.workflowId == selected.id },
                isLoadingDetail = uiState.isLoadingDetail,
                busyIds = uiState.busyItemIds,
                palette = palette,
                snackbarHostState = snackbarHostState,
                onBack = onCloseRoutine,
                onToggleEnabled = { onToggleRoutine(selected.id) },
                onRunNow = { onRunNow(selected.id) },
                onStopExecution = { runId -> onStopExecution(runId, selected.id) },
                onDecideApproval = onDecideApproval,
                onEditTrigger = { onOpenEditTrigger(selected.id) },
                onDeleteTrigger = { onDeleteTrigger(selected.id) },
            )
            showAddPage -> OgAddToWorkflowsView(
                palette = palette,
                onBack = { onPanel(WorkflowsPanel.LIST) },
                showMore = uiState.panel == WorkflowsPanel.MORE,
                onShowMore = { onPanel(if (it) WorkflowsPanel.MORE else WorkflowsPanel.ADD) },
                onAddAutomation = onOpenNewTrigger,
                onAddDigest = onOpenDigestEditor,
                onOpenAlarms = onOpenClockAlarms,
                onOpenReminders = onOpenPhoneReminders,
            )
            else -> OgWorkflowsHomeView(
                uiState = uiState,
                kindFilter = kindFilter,
                statusFilter = statusFilter,
                palette = palette,
                snackbarHostState = snackbarHostState,
                onOpenAdd = { onPanel(WorkflowsPanel.ADD) },
                onOpenFilters = { onPanel(WorkflowsPanel.FILTERS) },
                onSelectTab = onSelectTab,
                onOpenRoutine = onOpenRoutine,
                onStopExecution = onStopExecution,
                onDecideApproval = onDecideApproval,
            )
        }

        if (showFilterSheet && uiState.editorDraft == null && selected == null) {
            OgWorkflowsFilterSheetOverlay(
                onSearchPlaced = onSearchPlaced,
                activeTab = uiState.activeTab,
                kindFilter = kindFilter,
                statusFilter = statusFilter,
                searchQuery = uiState.searchQuery,
                approvalsCount = uiState.approvals.size,
                runLogsCount = uiState.runLogs.size,
                isLoading = uiState.isLoading,
                palette = palette,
                onSearchChange = onSearchChange,
                onRefresh = onRefresh,
                onApply = { tab, kind, status ->
                    onSelectTab(tab)
                    kindFilter = kind
                    statusFilter = status
                    onPanel(WorkflowsPanel.LIST)
                },
                onDismiss = { onPanel(WorkflowsPanel.LIST) },
            )
        }

        val draft = uiState.editorDraft
        if (draft != null) {
            OgScheduledWorkflowEditorOverlay(
                draft = draft,
                palette = palette,
                onUpdateDraft = onUpdateDraft,
                onSave = onSaveDraft,
                onCancel = onCloseEditor,
            )
        }
    }
}

@Composable
private fun OgWorkflowsHomeView(
    uiState: WorkflowsUiState,
    kindFilter: OgKindFilter,
    statusFilter: OgStatusFilter,
    palette: OgWorkflowsPalette,
    snackbarHostState: SnackbarHostState,
    onOpenAdd: () -> Unit,
    onOpenFilters: () -> Unit,
    onSelectTab: (WorkflowsTab) -> Unit,
    onOpenRoutine: (String) -> Unit,
    onStopExecution: (String, String) -> Unit,
    onDecideApproval: (String, Boolean) -> Unit,
) {
    val visibleRoutines = remember(uiState.filteredRoutines, kindFilter, statusFilter) {
        uiState.filteredRoutines
            .filter { routine ->
                when (kindFilter) {
                    OgKindFilter.ALL -> true
                    OgKindFilter.WORKFLOWS -> routine.kind == AutomationKind.WORKFLOW
                    OgKindFilter.PROMPTS -> routine.kind == AutomationKind.TRIGGER
                    OgKindFilter.SCHEDULES -> routine.kind == AutomationKind.SCHEDULED_TASK
                }
            }
            .filter { routine ->
                when (statusFilter) {
                    OgStatusFilter.ALL -> true
                    OgStatusFilter.ACTIVE -> routine.enabled
                    OgStatusFilter.PAUSED -> !routine.enabled
                }
            }
            .sortedWith(compareByDescending<RoutineItem> { it.enabled }.thenBy { it.name.lowercase() })
    }

    val filterHeading = when (uiState.activeTab) {
        WorkflowsTab.ROUTINES -> {
            val base = kindFilter.label
            if (statusFilter == OgStatusFilter.ALL) base else "$base \u00B7 ${statusFilter.label}"
        }
        WorkflowsTab.APPROVALS -> "Approvals"
        WorkflowsTab.RUN_LOGS -> "Run history"
    }

    val itemCount = when (uiState.activeTab) {
        WorkflowsTab.ROUTINES -> visibleRoutines.size
        WorkflowsTab.APPROVALS -> uiState.approvals.size
        WorkflowsTab.RUN_LOGS -> uiState.runLogs.size
    }

    Scaffold(
        containerColor = palette.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(bottom = WORKFLOWS_ASK_ALPHA_DOCK_CLEARANCE),
            ) { data ->
                Snackbar(
                    snackbarData = data,
                    shape = RoundedCornerShape(16.dp),
                    containerColor = palette.secondary,
                    contentColor = palette.foreground,
                )
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.background)
                .padding(innerPadding)
                .statusBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onOpenFilters)
                        .workflowControl(WorkflowLayer.LIST, "Filter workflows")
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = filterHeading,
                        fontFamily = FontFamily.Default,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.2).sp,
                        color = palette.foreground,
                        maxLines = 1,
                    )
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = "Filter workflows",
                        tint = palette.foreground,
                        modifier = Modifier.size(19.dp),
                    )
                    Text(
                        text = itemCount.toString(),
                        fontSize = 13.sp,
                        color = palette.mutedForeground,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }

                IconButton(
                    onClick = onOpenAdd,
                    modifier = Modifier.size(44.dp).workflowControl(WorkflowLayer.LIST, "Add to Workflows"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "Add to Workflows",
                        tint = palette.foreground,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }

            if (uiState.isLoading) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                    color = AlphaElectricBlue,
                    trackColor = Color.Transparent,
                )
            }

            if (uiState.activeTab == WorkflowsTab.ROUTINES && uiState.approvals.isNotEmpty()) {
                val count = uiState.approvals.size
                Surface(
                    onClick = { onSelectTab(WorkflowsTab.APPROVALS) },
                    shape = RoundedCornerShape(14.dp),
                    color = palette.secondary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 6.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(palette.warn),
                        )
                        Text(
                            text = if (count == 1) "1 approval waiting" else "$count approvals waiting",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.foreground,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = palette.mutedForeground,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            when (uiState.activeTab) {
                WorkflowsTab.ROUTINES -> {
                    if (visibleRoutines.isEmpty()) {
                        val emptyTitle = when {
                            uiState.searchQuery.isNotBlank() ||
                                kindFilter != OgKindFilter.ALL ||
                                statusFilter != OgStatusFilter.ALL -> "No matches"
                            !uiState.agentLive -> "No workflows"
                            else -> "No workflows"
                        }
                        OgWorkflowsEmptyState(
                            icon = Icons.Outlined.AccountTree,
                            title = emptyTitle,
                            actionLabel = if (emptyTitle == "No workflows") "Add to Workflows" else null,
                            palette = palette,
                            onAction = onOpenAdd,
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .navigationBarsPadding(),
                            contentPadding = PaddingValues(
                                start = 20.dp,
                                end = 20.dp,
                                top = 4.dp,
                                bottom = WORKFLOWS_ASK_ALPHA_DOCK_CLEARANCE + 24.dp,
                            ),
                        ) {
                            items(visibleRoutines, key = { "${it.kind.name}-${it.id}" }) { routine ->
                                OgWorkflowListRow(
                                    routine = routine,
                                    waitingApproval = uiState.approvals.any { it.workflowId == routine.id },
                                    palette = palette,
                                    onClick = { onOpenRoutine(routine.id) },
                                )
                            }
                        }
                    }
                }
                WorkflowsTab.APPROVALS -> {
                    if (uiState.approvals.isEmpty()) {
                        OgWorkflowsEmptyState(
                            icon = Icons.Outlined.NotificationsNone,
                            title = "No pending approvals",
                            actionLabel = null,
                            palette = palette,
                            onAction = {},
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .navigationBarsPadding(),
                            contentPadding = PaddingValues(
                                start = 20.dp,
                                end = 20.dp,
                                top = 8.dp,
                                bottom = WORKFLOWS_ASK_ALPHA_DOCK_CLEARANCE + 24.dp,
                            ),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(uiState.approvals, key = { it.id }) { approval ->
                                OgApprovalPanel(
                                    item = approval,
                                    isBusy = approval.id in uiState.busyItemIds,
                                    palette = palette,
                                    onApprove = { onDecideApproval(approval.id, true) },
                                    onDeny = { onDecideApproval(approval.id, false) },
                                )
                            }
                        }
                    }
                }
                WorkflowsTab.RUN_LOGS -> {
                    if (uiState.runLogs.isEmpty()) {
                        OgWorkflowsEmptyState(
                            icon = Icons.Outlined.Schedule,
                            title = "No run history",
                            actionLabel = null,
                            palette = palette,
                            onAction = {},
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .navigationBarsPadding(),
                            contentPadding = PaddingValues(
                                start = 20.dp,
                                end = 20.dp,
                                top = 4.dp,
                                bottom = WORKFLOWS_ASK_ALPHA_DOCK_CLEARANCE + 24.dp,
                            ),
                        ) {
                            items(uiState.runLogs, key = { it.id }) { log ->
                                OgExecutionLogRow(
                                    log = log,
                                    isBusy = log.id in uiState.busyItemIds,
                                    palette = palette,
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
private fun OgWorkflowListRow(
    routine: RoutineItem,
    waitingApproval: Boolean,
    palette: OgWorkflowsPalette,
    onClick: () -> Unit,
) {
    val icon: ImageVector = when (routine.kind) {
        AutomationKind.SCHEDULED_TASK -> Icons.Outlined.CalendarToday
        AutomationKind.TRIGGER -> Icons.Outlined.Repeat
        AutomationKind.WORKFLOW -> Icons.Outlined.AccountTree
    }
    val statusText = ogStatusLabel(routine, waitingApproval)

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 76.dp)
                .clickable(onClick = onClick)
                .padding(vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = palette.foreground,
                modifier = Modifier.size(22.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = routine.name,
                    fontSize = 17.sp,
                    lineHeight = 22.sp,
                    fontWeight = FontWeight.Normal,
                    color = palette.foreground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (routine.scheduleSummary.isNotBlank()) {
                    Text(
                        text = routine.scheduleSummary,
                        fontSize = 14.sp,
                        lineHeight = 19.sp,
                        color = palette.mutedForeground,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = statusText,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = if (waitingApproval) palette.warn else palette.mutedForeground,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = palette.mutedForeground,
                modifier = Modifier.size(20.dp),
            )
        }
        HorizontalDivider(color = palette.border, thickness = 0.75.dp)
    }
}

@Composable
private fun OgRoutineDetailView(
    actionsMenuOpen: Boolean,
    onMenu: (Boolean) -> Unit,
    routine: RoutineItem,
    logs: List<WorkflowExecutionLog>,
    approvals: List<PendingApprovalItem>,
    isLoadingDetail: Boolean,
    busyIds: Set<String>,
    palette: OgWorkflowsPalette,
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
    val isRoutineSteps = routine.kind == AutomationKind.WORKFLOW

    Scaffold(
        containerColor = palette.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(bottom = WORKFLOWS_ASK_ALPHA_DOCK_CLEARANCE),
            ) { data ->
                Snackbar(
                    snackbarData = data,
                    shape = RoundedCornerShape(16.dp),
                    containerColor = palette.secondary,
                    contentColor = palette.foreground,
                )
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.background)
                .padding(innerPadding)
                .statusBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(start = 8.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(44.dp).workflowControl(WorkflowLayer.DETAIL, "Back")) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                        contentDescription = "Back",
                        tint = palette.foreground,
                        modifier = Modifier.size(28.dp),
                    )
                }
                if (!isRoutineSteps) {
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = routine.name,
                        fontFamily = FontFamily.SansSerif,
                        fontWeight = FontWeight.Bold,
                        fontSize = 26.sp,
                        lineHeight = 30.sp,
                        letterSpacing = (-0.3).sp,
                        color = palette.foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(modifier = Modifier.weight(1f))
                }
                if (routine.kind == AutomationKind.WORKFLOW || routine.kind == AutomationKind.TRIGGER) {
                    Switch(
                        checked = routine.enabled,
                        onCheckedChange = { onToggleEnabled() },
                        enabled = !isBusy,
                        colors = ogWorkflowSwitchColors(palette),
                    )
                }
            }

            if (isLoadingDetail) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                    color = AlphaElectricBlue,
                    trackColor = Color.Transparent,
                )
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding(),
                contentPadding = PaddingValues(
                    start = 24.dp,
                    end = 24.dp,
                    top = 8.dp,
                    bottom = WORKFLOWS_ASK_ALPHA_DOCK_CLEARANCE + 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                item(key = "detail-header") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (isRoutineSteps) {
                            Text(
                                text = routine.name,
                                fontFamily = FontFamily.Default,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 22.sp,
                                lineHeight = 28.sp,
                                letterSpacing = (-0.2).sp,
                                color = palette.foreground,
                            )
                        }

                        val sourceLabel = when (routine.kind) {
                            AutomationKind.SCHEDULED_TASK -> "Agent schedule"
                            AutomationKind.TRIGGER -> "Agent automation"
                            AutomationKind.WORKFLOW -> "Workflow"
                        }
                        val statusWord = ogStatusLabel(routine, approvals.isNotEmpty())
                        Text(
                            text = "$sourceLabel \u00B7 $statusWord",
                            fontSize = 14.sp,
                            color = palette.mutedForeground,
                        )

                        if (routine.scheduleSummary.isNotBlank()) {
                            Text(
                                text = routine.scheduleSummary,
                                fontSize = 16.sp,
                                lineHeight = 24.sp,
                                color = palette.foreground,
                            )
                        }

                        val bodyCopy = routine.instructions.ifBlank { routine.description }
                            .takeIf { it.isNotBlank() && !it.equals(routine.name, ignoreCase = true) }
                        if (bodyCopy != null) {
                            Text(
                                text = bodyCopy,
                                fontSize = 15.sp,
                                lineHeight = 23.sp,
                                color = palette.mutedForeground,
                            )
                        }

                        if (routine.steps.isNotEmpty()) {
                            Column(
                                modifier = Modifier.padding(top = 6.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                routine.steps.forEachIndexed { idx, step ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(32.dp)
                                                .clip(CircleShape)
                                                .background(palette.secondary),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = "${idx + 1}",
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = palette.foreground,
                                                style = TextStyle(fontFeatureSettings = "tnum"),
                                            )
                                        }
                                        Surface(
                                            shape = RoundedCornerShape(18.dp),
                                            color = palette.secondary,
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Text(
                                                text = step.label,
                                                fontSize = 15.sp,
                                                color = palette.foreground,
                                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Surface(
                                onClick = onRunNow,
                                enabled = !isBusy,
                                shape = CircleShape,
                                color = palette.foreground,
                                modifier = Modifier.size(44.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Outlined.PlayArrow,
                                        contentDescription = "Run now",
                                        tint = palette.background,
                                        modifier = Modifier.size(22.dp),
                                    )
                                }
                            }

                            Box {
                                Surface(
                                    onClick = { onMenu(true) },
                                    shape = CircleShape,
                                    color = palette.secondary,
                                    modifier = Modifier.size(44.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Rounded.MoreHoriz,
                                            contentDescription = "More actions",
                                            tint = palette.foreground,
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }
                                }
                                DropdownMenu(
                                    expanded = actionsMenuOpen,
                                    onDismissRequest = { onMenu(false) },
                                    containerColor = palette.popover,
                                ) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = if (routine.enabled) "Pause" else "Enable",
                                                color = palette.foreground,
                                            )
                                        },
                                        onClick = {
                                            onMenu(false)
                                            onToggleEnabled()
                                        },
                                    )
                                    if (routine.kind == AutomationKind.TRIGGER) {
                                        DropdownMenuItem(
                                            text = { Text("Edit schedule", color = palette.foreground) },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Outlined.Edit,
                                                    contentDescription = null,
                                                    tint = palette.foreground,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            },
                                            onClick = {
                                                onMenu(false)
                                                onEditTrigger()
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Delete", color = palette.destructive) },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Outlined.Delete,
                                                    contentDescription = null,
                                                    tint = palette.destructive,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            },
                                            onClick = {
                                                onMenu(false)
                                                onDeleteTrigger()
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (approvals.isNotEmpty()) {
                    items(approvals, key = { it.id }) { apr ->
                        OgApprovalPanel(
                            item = apr,
                            isBusy = apr.id in busyIds,
                            palette = palette,
                            onApprove = { onDecideApproval(apr.id, true) },
                            onDeny = { onDecideApproval(apr.id, false) },
                        )
                    }
                }

                if (logs.isNotEmpty()) {
                    item(key = "history-divider") {
                        HorizontalDivider(
                            color = palette.border,
                            thickness = 0.75.dp,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    items(logs, key = { it.id }) { log ->
                        OgExecutionLogRow(
                            log = log,
                            isBusy = log.id in busyIds,
                            palette = palette,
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
private fun OgAddToWorkflowsView(
    showMore: Boolean,
    onShowMore: (Boolean) -> Unit,
    palette: OgWorkflowsPalette,
    onBack: () -> Unit,
    onAddAutomation: () -> Unit,
    onAddDigest: () -> Unit,
    onOpenAlarms: () -> Unit,
    onOpenReminders: () -> Unit,
) {

    Scaffold(
        containerColor = palette.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.background)
                .padding(innerPadding)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(start = 8.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(44.dp).workflowControl(WorkflowLayer.ADD, "Back")) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                        contentDescription = "Back",
                        tint = palette.foreground,
                        modifier = Modifier.size(28.dp),
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "Add to Workflows",
                    fontFamily = FontFamily.SansSerif,
                    fontWeight = FontWeight.Bold,
                    fontSize = 26.sp,
                    lineHeight = 30.sp,
                    letterSpacing = (-0.3).sp,
                    color = palette.foreground,
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(
                        start = 20.dp,
                        end = 20.dp,
                        top = 10.dp,
                        bottom = WORKFLOWS_ASK_ALPHA_DOCK_CLEARANCE + 24.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OgWorkflowChoiceTile(
                    icon = Icons.Outlined.Repeat,
                    label = "Automation",
                    palette = palette,
                    onClick = onAddAutomation,
                )
                OgWorkflowChoiceTile(
                    icon = Icons.Outlined.WbSunny,
                    label = "Scheduled digest",
                    palette = palette,
                    onClick = onAddDigest,
                )
                OgWorkflowChoiceTile(
                    icon = Icons.Outlined.Schedule,
                    label = "Alarm",
                    palette = palette,
                    onClick = onOpenAlarms,
                )

                Text(
                    text = if (showMore) "Fewer options" else "More options",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Normal,
                    color = palette.mutedForeground,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onShowMore(!showMore) }
                        .workflowControl(WorkflowLayer.ADD, if (showMore) "Fewer options" else "More options")
                        .padding(vertical = 10.dp, horizontal = 2.dp),
                )

                if (showMore) {
                    OgWorkflowChoiceTile(
                        icon = Icons.Outlined.NotificationsNone,
                        label = "Phone reminder",
                        palette = palette,
                        onClick = onOpenReminders,
                    )
                }
            }
        }
    }
}

@Composable
private fun OgWorkflowChoiceTile(
    icon: ImageVector,
    label: String,
    palette: OgWorkflowsPalette,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = palette.secondary,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .workflowControl(WorkflowLayer.ADD, label),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = palette.foreground,
                modifier = Modifier.size(22.dp),
            )
            Text(
                text = label,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.foreground,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = palette.mutedForeground,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun OgApprovalPanel(
    item: PendingApprovalItem,
    isBusy: Boolean,
    palette: OgWorkflowsPalette,
    onApprove: () -> Unit,
    onDeny: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = palette.secondary,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = item.title,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.foreground,
            )
            Text(
                text = item.summary,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                color = palette.foreground,
            )
            val meta = listOf(item.operation, item.target, item.account)
                .filter { it.isNotBlank() }
                .joinToString(" \u00B7 ")
            if (meta.isNotEmpty()) {
                Text(
                    text = meta,
                    fontSize = 12.sp,
                    color = palette.mutedForeground,
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = onDeny,
                    enabled = !isBusy,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.background,
                        contentColor = palette.foreground,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                ) {
                    Text("Deny", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
                Button(
                    onClick = onApprove,
                    enabled = !isBusy && item.supported,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AlphaElectricBlue,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                ) {
                    Text("Approve", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun OgExecutionLogRow(
    log: WorkflowExecutionLog,
    isBusy: Boolean,
    palette: OgWorkflowsPalette,
    onStop: (() -> Unit)? = null,
) {
    val lower = log.status.lowercase()
    val statusColor = when (lower) {
        "finished", "success", "completed", "fired" -> palette.ok
        "running", "scheduled" -> AlphaElectricBlue
        "waiting-approval" -> palette.warn
        "failed", "error", "rejected", "cancelled" -> palette.destructive
        else -> palette.mutedForeground
    }
    val statusIcon: ImageVector = when (lower) {
        "finished", "success", "completed", "fired" -> Icons.Rounded.Check
        "running" -> Icons.Outlined.PlayArrow
        "failed", "error", "rejected", "cancelled" -> Icons.Rounded.Close
        else -> Icons.Outlined.Schedule
    }
    val titleText = if (log.startedAt.isNotBlank()) {
        WorkflowScheduleCodec.formatTimestamp(log.startedAt)
    } else {
        log.automationName
    }
    val detailText = log.error?.takeIf { it.isNotBlank() }
        ?: log.output.takeIf { it.isNotBlank() }
        ?: log.status.replaceFirstChar { it.uppercase() }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 60.dp)
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(palette.secondary),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = statusIcon,
                    contentDescription = null,
                    tint = statusColor,
                    modifier = Modifier.size(15.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = titleText,
                    fontSize = 15.sp,
                    color = palette.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = detailText,
                    fontSize = 13.sp,
                    color = if (!log.error.isNullOrBlank()) palette.destructive else palette.mutedForeground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (onStop != null) {
                Button(
                    onClick = onStop,
                    enabled = !isBusy,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.secondary,
                        contentColor = palette.destructive,
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                    modifier = Modifier.height(36.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Stop,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Stop", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        HorizontalDivider(color = palette.border, thickness = 0.75.dp)
    }
}

@Composable
private fun OgWorkflowsFilterSheetOverlay(
    onSearchPlaced: (MountedSearchPill, Boolean) -> Unit,
    activeTab: WorkflowsTab,
    kindFilter: OgKindFilter,
    statusFilter: OgStatusFilter,
    searchQuery: String,
    approvalsCount: Int,
    runLogsCount: Int,
    isLoading: Boolean,
    palette: OgWorkflowsPalette,
    onSearchChange: (String) -> Unit,
    onRefresh: () -> Unit,
    onApply: (WorkflowsTab, OgKindFilter, OgStatusFilter) -> Unit,
    onDismiss: () -> Unit,
) {
    var pickedTab by remember(activeTab) { mutableStateOf(activeTab) }
    var pickedKind by remember(kindFilter) { mutableStateOf(kindFilter) }
    var pickedStatus by remember(statusFilter) { mutableStateOf(statusFilter) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = if (palette.isDark) 0.65f else 0.32f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = palette.popover,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .navigationBarsPadding()
                .imePadding()
                .padding(bottom = WORKFLOWS_ASK_ALPHA_DOCK_CLEARANCE - 16.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Filter workflows",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.foreground,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(40.dp).workflowControl(
                            WorkflowLayer.FILTERS,
                            "Close filters",
                            pickedTab == activeTab && pickedKind == kindFilter && pickedStatus == statusFilter,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Close filters",
                            tint = palette.foreground,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                MaterialPillSearchBar(
                    query = searchQuery,
                    onQueryChange = onSearchChange,
                    placeholder = WORKFLOWS_SEARCH_LABEL,
                    onPlaced = onSearchPlaced,
                )

                Text(
                    text = "Type",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.mutedForeground,
                )

                Column(modifier = Modifier.fillMaxWidth()) {
                    for (kind in OgKindFilter.entries) {
                        val selected = pickedTab == WorkflowsTab.ROUTINES && pickedKind == kind
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp)
                                .clickable {
                                    pickedTab = WorkflowsTab.ROUTINES
                                    pickedKind = kind
                                },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = kind.label,
                                fontSize = 15.sp,
                                color = palette.foreground,
                                modifier = Modifier.weight(1f),
                            )
                            if (selected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = palette.foreground,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }

                    val approvalsSelected = pickedTab == WorkflowsTab.APPROVALS
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                            .clickable { pickedTab = WorkflowsTab.APPROVALS },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (approvalsCount > 0) "Approvals ($approvalsCount)" else "Approvals",
                            fontSize = 15.sp,
                            color = palette.foreground,
                            modifier = Modifier.weight(1f),
                        )
                        if (approvalsSelected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = palette.foreground,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }

                    val logsSelected = pickedTab == WorkflowsTab.RUN_LOGS
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                            .clickable { pickedTab = WorkflowsTab.RUN_LOGS },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (runLogsCount > 0) "Run history ($runLogsCount)" else "Run history",
                            fontSize = 15.sp,
                            color = palette.foreground,
                            modifier = Modifier.weight(1f),
                        )
                        if (logsSelected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = palette.foreground,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                if (pickedTab == WorkflowsTab.ROUTINES) {
                    Text(
                        text = "Status",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.mutedForeground,
                    )
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = palette.secondary,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(3.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            for (status in OgStatusFilter.entries) {
                                val selected = pickedStatus == status
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(40.dp)
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(if (selected) palette.background else Color.Transparent)
                                        .clickable { pickedStatus = status },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = status.label,
                                        fontSize = 13.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = palette.foreground,
                                    )
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    IconButton(onClick = onRefresh, enabled = !isLoading) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh workflows",
                            tint = palette.foreground,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Button(
                        onClick = { onApply(pickedTab, pickedKind, pickedStatus) },
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.foreground,
                            contentColor = palette.background,
                        ),
                        contentPadding = PaddingValues(horizontal = 28.dp, vertical = 0.dp),
                        modifier = Modifier.height(46.dp),
                    ) {
                        Text("Done", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OgScheduledWorkflowEditorOverlay(
    draft: ScheduledWorkflowDraft,
    palette: OgWorkflowsPalette,
    onUpdateDraft: ((ScheduledWorkflowDraft) -> ScheduledWorkflowDraft) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
) {
    var timeInput by remember(draft.hour, draft.minute) {
        mutableStateOf("%02d:%02d".format(draft.hour, draft.minute))
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = if (palette.isDark) 0.65f else 0.32f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onCancel,
            ),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = palette.popover,
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(top = 36.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(bottom = WORKFLOWS_ASK_ALPHA_DOCK_CLEARANCE - 20.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp, bottom = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .width(36.dp)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(palette.mutedForeground.copy(alpha = 0.35f)),
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (draft.editingTriggerId == null) "New automation" else "Edit automation",
                            fontFamily = FontFamily.Default,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 19.sp,
                            letterSpacing = (-0.2).sp,
                            color = palette.foreground,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = onCancel,
                            modifier = Modifier.size(40.dp).workflowControl(WorkflowLayer.EDITOR, "Close editor"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Close editor",
                                tint = palette.foreground,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }

                    OgWorkflowTextField(
                        value = draft.displayName,
                        onValueChange = { value -> onUpdateDraft { it.copy(displayName = value) } },
                        placeholder = "Name",
                        singleLine = true,
                        palette = palette,
                    )

                    OgWorkflowTextField(
                        value = draft.instructions,
                        onValueChange = { value -> onUpdateDraft { it.copy(instructions = value) } },
                        placeholder = "Instructions",
                        singleLine = false,
                        minHeight = 96,
                        palette = palette,
                    )

                    Text(
                        text = "Schedule",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.mutedForeground,
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SchedulePreset.entries.forEach { preset ->
                            val selected = draft.preset == preset
                            Surface(
                                onClick = { onUpdateDraft { it.copy(preset = preset) } },
                                shape = CircleShape,
                                color = if (selected) palette.foreground else palette.secondary,
                            ) {
                                Text(
                                    text = preset.label,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (selected) palette.background else palette.foreground,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                )
                            }
                        }
                    }

                    if (draft.preset == SchedulePreset.ONCE) {
                        OgWorkflowTextField(
                            value = draft.onceDate,
                            onValueChange = { value -> onUpdateDraft { it.copy(onceDate = value) } },
                            placeholder = "Date (YYYY-MM-DD)",
                            singleLine = true,
                            palette = palette,
                        )
                    }

                    OgWorkflowTextField(
                        value = timeInput,
                        onValueChange = { raw ->
                            timeInput = raw
                            val parsed = WorkflowScheduleCodec.parseTimeText(raw)
                            if (parsed != null) {
                                onUpdateDraft { it.copy(hour = parsed.first, minute = parsed.second) }
                            }
                        },
                        placeholder = "Time (e.g. 09:00 or 8:30 AM)",
                        singleLine = true,
                        palette = palette,
                    )

                    Text(
                        text = "Timezone: ${draft.timezone}",
                        fontSize = 12.sp,
                        color = palette.mutedForeground,
                    )
                }

                HorizontalDivider(color = palette.border.copy(alpha = 0.5f), thickness = 0.75.dp)

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TextButton(
                        onClick = onCancel,
                        shape = CircleShape,
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp),
                    ) {
                        Text(
                            text = "Cancel",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.foreground,
                        )
                    }
                    Button(
                        onClick = onSave,
                        enabled = draft.displayName.isNotBlank() && draft.instructions.isNotBlank(),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AlphaElectricBlue,
                            contentColor = Color.White,
                            disabledContainerColor = palette.secondary,
                            disabledContentColor = palette.mutedForeground,
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp),
                    ) {
                        Text(
                            text = "Save",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OgWorkflowTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    singleLine: Boolean,
    palette: OgWorkflowsPalette,
    minHeight: Int = 50,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = palette.secondary,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = minHeight.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart,
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    fontSize = 16.sp,
                    color = palette.mutedForeground,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = singleLine,
                textStyle = TextStyle(
                    fontSize = 16.sp,
                    lineHeight = 22.sp,
                    color = palette.foreground,
                    fontFamily = MaterialTheme.typography.bodyLarge.fontFamily,
                ),
                cursorBrush = SolidColor(palette.foreground),
                modifier = Modifier.fillMaxWidth()
                    .semantics { contentDescription = placeholder }
                    .workflowControl(WorkflowLayer.EDITOR, placeholder),
            )
        }
    }
}

@Composable
private fun OgWorkflowsEmptyState(
    icon: ImageVector,
    title: String,
    actionLabel: String?,
    palette: OgWorkflowsPalette,
    onAction: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 64.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = palette.mutedForeground,
            modifier = Modifier.size(40.dp),
        )
        Text(
            text = title,
            fontSize = 16.sp,
            color = palette.mutedForeground,
            textAlign = TextAlign.Center,
        )
        if (actionLabel != null) {
            Button(
                onClick = onAction,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = AlphaElectricBlue,
                    contentColor = Color.White,
                ),
                contentPadding = PaddingValues(horizontal = 22.dp, vertical = 12.dp),
                modifier = Modifier.height(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = actionLabel,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

private fun ogStatusLabel(routine: RoutineItem, waitingApproval: Boolean): String {
    if (waitingApproval) return "Waiting for you"
    if (routine.removed) return "Removed"
    return when (routine.kind) {
        AutomationKind.SCHEDULED_TASK -> when (routine.status.lowercase()) {
            "scheduled" -> "Scheduled"
            "fired" -> "Sent"
            "completed" -> "Completed"
            "failed" -> "Failed"
            "skipped" -> "Skipped"
            "dismissed" -> "Dismissed"
            "paused" -> "Paused"
            else -> if (routine.enabled) "Scheduled" else "Paused"
        }
        AutomationKind.TRIGGER, AutomationKind.WORKFLOW -> if (routine.enabled) "Active" else "Paused"
    }
}

@Composable
private fun ogWorkflowSwitchColors(palette: OgWorkflowsPalette) = SwitchDefaults.colors(
    checkedTrackColor = AlphaElectricBlue,
    checkedThumbColor = Color.White,
    checkedBorderColor = Color.Transparent,
    uncheckedTrackColor = palette.accent,
    uncheckedThumbColor = Color.White,
    uncheckedBorderColor = Color.Transparent,
)

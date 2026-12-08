package ai.alphacompute.nativeapp.reminders

import ai.alphacompute.nativeapp.common.ui.MaterialPillSearchBar
import ai.alphacompute.nativeui.theme.AlphaTheme
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Snooze
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.ZoneId
import java.util.UUID

private val AlphaBrandBlue = Color(0xFF0000FF)
private val AlphaAccentLight = Color(0xFF8A93FF)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RemindersScreen(
    uiState: RemindersUiState,
    onSelectTab: (ReminderTab) -> Unit,
    onSelectList: (String?) -> Unit,
    onSearchChange: (String) -> Unit,
    onQuickTitleChange: (String) -> Unit,
    onQuickAddSubmit: () -> Unit,
    onSync: () -> Unit,
    onOpenNewEditor: () -> Unit,
    onOpenEditEditor: (String) -> Unit,
    onUpdateDraft: ((ReminderEditorDraft) -> ReminderEditorDraft) -> Unit,
    onSaveDraft: () -> Unit,
    onCloseEditor: () -> Unit,
    onToggleComplete: (String) -> Unit,
    onSnooze: (String, Int) -> Unit,
    onToggleFlag: (String) -> Unit,
    onToggleSubtask: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onUndoDelete: () -> Unit,
    onDismissUndoDelete: () -> Unit,
    onClearNotice: () -> Unit,
    onAskAlpha: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val recentlyDeleted = uiState.recentlyDeleted
    LaunchedEffect(recentlyDeleted?.id) {
        if (recentlyDeleted != null) {
            val result = snackbarHostState.showSnackbar(
                message = "Deleted \"${recentlyDeleted.title}\"",
                actionLabel = "Undo",
                withDismissAction = true,
                duration = SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed) {
                onUndoDelete()
            } else {
                onDismissUndoDelete()
            }
        }
    }

    LaunchedEffect(uiState.statusNotice) {
        val notice = uiState.statusNotice
        if (!notice.isNullOrBlank()) {
            snackbarHostState.showSnackbar(notice, duration = SnackbarDuration.Short)
            onClearNotice()
        }
    }

    val nowMs = remember(uiState.items, uiState.activeTab, uiState.lastSyncedAtMs) {
        System.currentTimeMillis()
    }
    val visibleItems = remember(uiState.items, uiState.activeTab, uiState.selectedListId, uiState.searchQuery, nowMs) {
        RemindersOrganizer.filterForTab(
            items = uiState.items,
            tab = uiState.activeTab,
            selectedListId = uiState.selectedListId,
            query = uiState.searchQuery,
            nowMs = nowMs,
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            FloatingActionButton(
                onClick = onOpenNewEditor,
                containerColor = AlphaBrandBlue,
                contentColor = Color.White,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.navigationBarsPadding(),
            ) {
                Icon(Icons.Rounded.Add, contentDescription = "New reminder")
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .statusBarsPadding(),
        ) {
            RemindersTopHeader(
                agentLive = uiState.agentLive,
                isSyncing = uiState.isSyncing,
                onSync = onSync,
                onAskAlpha = onAskAlpha,
            )

            if (uiState.isSyncing) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    color = AlphaAccentLight,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerLow,
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                MaterialPillSearchBar(
                    query = uiState.searchQuery,
                    onQueryChange = onSearchChange,
                    placeholder = REMINDERS_SEARCH_LABEL,
                )
            }

            RemindersTabRow(
                activeTab = uiState.activeTab,
                counts = uiState.tabCounts,
                onSelectTab = onSelectTab,
            )

            if (uiState.lists.size > 1) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = uiState.selectedListId == null,
                        onClick = { onSelectList(null) },
                        label = { Text("All lists") },
                    )
                    uiState.lists.forEach { list ->
                        FilterChip(
                            selected = uiState.selectedListId == list.id,
                            onClick = { onSelectList(list.id) },
                            label = { Text(list.name) },
                        )
                    }
                }
            }

            if (uiState.activeTab != ReminderTab.COMPLETED) {
                QuickAddBar(
                    value = uiState.quickTitle,
                    onValueChange = onQuickTitleChange,
                    onSubmit = onQuickAddSubmit,
                )
            }

            if (visibleItems.isEmpty()) {
                RemindersEmptyState(
                    tab = uiState.activeTab,
                    hasSearch = uiState.searchQuery.isNotBlank(),
                    onCreate = onOpenNewEditor,
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(visibleItems, key = { it.id }) { item ->
                        ReminderRowCard(
                            item = item,
                            nowMs = nowMs,
                            onClick = { onOpenEditEditor(item.id) },
                            onToggleComplete = { onToggleComplete(item.id) },
                            onSnooze = { mins -> onSnooze(item.id, mins) },
                            onToggleFlag = { onToggleFlag(item.id) },
                            onToggleSubtask = { subId -> onToggleSubtask(item.id, subId) },
                            onDelete = { onDelete(item.id) },
                        )
                    }
                }
            }
        }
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
            ReminderEditorSheetContent(
                draft = draft,
                lists = uiState.lists,
                onUpdateDraft = onUpdateDraft,
                onSave = onSaveDraft,
                onCancel = onCloseEditor,
            )
        }
    }
}

@Composable
private fun RemindersTopHeader(
    agentLive: Boolean,
    isSyncing: Boolean,
    onSync: () -> Unit,
    onAskAlpha: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Reminders",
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
                        .background(if (agentLive) AlphaTheme.colors.ok else MaterialTheme.colorScheme.outline),
                )
                Text(
                    text = if (agentLive) "Synced with Alpha Agent" else "On-device SQLite",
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
                color = AlphaAccentLight,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }

        Spacer(modifier = Modifier.width(6.dp))

        IconButton(onClick = onSync, enabled = !isSyncing) {
            Icon(
                imageVector = Icons.Rounded.Refresh,
                contentDescription = "Sync reminders",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun RemindersTabRow(
    activeTab: ReminderTab,
    counts: RemindersTabCounts,
    onSelectTab: (ReminderTab) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (tab in ReminderTab.entries) {
            val count = when (tab) {
                ReminderTab.TODAY -> counts.today
                ReminderTab.OVERDUE -> counts.overdue
                ReminderTab.UPCOMING -> counts.upcoming
                ReminderTab.COMPLETED -> counts.completed
            }
            val selected = tab == activeTab
            val isOverdueAlert = tab == ReminderTab.OVERDUE && count > 0
            Surface(
                onClick = { onSelectTab(tab) },
                shape = RoundedCornerShape(14.dp),
                color = when {
                    selected -> AlphaBrandBlue
                    else -> MaterialTheme.colorScheme.surfaceContainerLow
                },
                border = BorderStroke(
                    width = 1.dp,
                    color = when {
                        selected -> AlphaBrandBlue
                        isOverdueAlert -> AlphaTheme.colors.error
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
                                isOverdueAlert -> AlphaTheme.colors.error
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickAddBar(
    value: String,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = null,
                tint = AlphaAccentLight,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Box(modifier = Modifier.weight(1f)) {
                if (value.isEmpty()) {
                    Text(
                        text = "Add a quick reminder...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(AlphaAccentLight),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { onSubmit() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (value.isNotBlank()) {
                TextButton(onClick = onSubmit) {
                    Text("Add", color = AlphaAccentLight, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun ReminderRowCard(
    item: ReminderItem,
    nowMs: Long,
    onClick: () -> Unit,
    onToggleComplete: () -> Unit,
    onSnooze: (Int) -> Unit,
    onToggleFlag: () -> Unit,
    onToggleSubtask: (String) -> Unit,
    onDelete: () -> Unit,
) {
    var snoozeMenuExpanded by remember { mutableStateOf(false) }
    val overdue = remember(item, nowMs) { ReminderTimeMath.isOverdue(item, nowMs) }
    val dueLabel = remember(item, nowMs) { ReminderTimeMath.formatDueBadge(item, nowMs) }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            width = 1.dp,
            color = if (overdue && !item.completed) {
                AlphaTheme.colors.error.copy(alpha = 0.55f)
            } else {
                MaterialTheme.colorScheme.outlineVariant
            },
        ),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.Top,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(if (item.completed) AlphaBrandBlue else Color.Transparent)
                        .border(
                            width = 2.dp,
                            color = when {
                                item.completed -> AlphaBrandBlue
                                overdue -> AlphaTheme.colors.error
                                item.priority == ReminderPriority.HIGH -> AlphaTheme.colors.warn
                                else -> MaterialTheme.colorScheme.outline
                            },
                            shape = CircleShape,
                        )
                        .clickable(onClick = onToggleComplete),
                    contentAlignment = Alignment.Center,
                ) {
                    if (item.completed) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = "Completed",
                            tint = Color.White,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (item.completed) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        textDecoration = if (item.completed) TextDecoration.LineThrough else TextDecoration.None,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )

                    if (item.notes.isNotBlank()) {
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = item.notes,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                    ) {
                        if (dueLabel != null) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Alarm,
                                    contentDescription = null,
                                    tint = if (overdue && !item.completed) {
                                        AlphaTheme.colors.error
                                    } else {
                                        AlphaAccentLight
                                    },
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = dueLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (overdue && !item.completed) {
                                        AlphaTheme.colors.error
                                    } else {
                                        AlphaAccentLight
                                    },
                                )
                            }
                        }

                        if (item.recurrence != ReminderRecurrence.NONE) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Repeat,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = item.recurrence.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        if (item.priority != ReminderPriority.NONE) {
                            val priorityColor = when (item.priority) {
                                ReminderPriority.HIGH -> AlphaTheme.colors.error
                                ReminderPriority.MEDIUM -> AlphaTheme.colors.warn
                                ReminderPriority.LOW -> AlphaAccentLight
                                ReminderPriority.NONE -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            Text(
                                text = item.priority.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = priorityColor,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!item.completed) {
                        Box {
                            IconButton(
                                onClick = { snoozeMenuExpanded = true },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Snooze,
                                    contentDescription = "Snooze reminder",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            DropdownMenu(
                                expanded = snoozeMenuExpanded,
                                onDismissRequest = { snoozeMenuExpanded = false },
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Snooze 15 min") },
                                    onClick = {
                                        snoozeMenuExpanded = false
                                        onSnooze(15)
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Snooze 1 hour") },
                                    onClick = {
                                        snoozeMenuExpanded = false
                                        onSnooze(60)
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Snooze 3 hours") },
                                    onClick = {
                                        snoozeMenuExpanded = false
                                        onSnooze(180)
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Snooze until tomorrow") },
                                    onClick = {
                                        snoozeMenuExpanded = false
                                        onSnooze(24 * 60)
                                    },
                                )
                            }
                        }
                    }

                    IconButton(
                        onClick = onToggleFlag,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = if (item.flagged) Icons.Rounded.Flag else Icons.Outlined.Flag,
                            contentDescription = if (item.flagged) "Unflag" else "Flag",
                            tint = if (item.flagged) AlphaTheme.colors.warn else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }

                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Delete,
                            contentDescription = "Delete reminder",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            if (item.subtasks.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                Spacer(modifier = Modifier.height(6.dp))
                item.subtasks.forEach { sub ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onToggleSubtask(sub.id) }
                            .padding(vertical = 4.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(16.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(if (sub.done) AlphaAccentLight else Color.Transparent)
                                .border(
                                    1.5.dp,
                                    if (sub.done) AlphaAccentLight else MaterialTheme.colorScheme.outline,
                                    RoundedCornerShape(4.dp),
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (sub.done) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = Color.Black,
                                    modifier = Modifier.size(12.dp),
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = sub.title,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (sub.done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                            textDecoration = if (sub.done) TextDecoration.LineThrough else TextDecoration.None,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RemindersEmptyState(
    tab: ReminderTab,
    hasSearch: Boolean,
    onCreate: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = when {
                hasSearch -> "No matching reminders"
                tab == ReminderTab.TODAY -> "Nothing due today"
                tab == ReminderTab.OVERDUE -> "No overdue reminders"
                tab == ReminderTab.UPCOMING -> "No upcoming reminders"
                else -> "No completed reminders yet"
            },
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = if (hasSearch) {
                "Try a different search keyword."
            } else {
                "Add a reminder above or ask Alpha to schedule one."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!hasSearch && tab != ReminderTab.COMPLETED) {
            Spacer(modifier = Modifier.height(16.dp))
            Button(
                onClick = onCreate,
                colors = ButtonDefaults.buttonColors(
                    containerColor = AlphaBrandBlue,
                    contentColor = Color.White,
                ),
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("New reminder")
            }
        }
    }
}

@Composable
private fun ReminderEditorSheetContent(
    draft: ReminderEditorDraft,
    lists: List<ReminderList>,
    onUpdateDraft: ((ReminderEditorDraft) -> ReminderEditorDraft) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
) {
    val today = remember { ReminderTimeMath.todayCivilDate(System.currentTimeMillis(), ZoneId.systemDefault()) }
    val tomorrow = remember(today) { ReminderTimeMath.addDays(today, 1) }
    val nextWeek = remember(today) { ReminderTimeMath.addDays(today, 7) }
    var newSubtaskText by remember { mutableStateOf("") }
    var customTimeText by remember(draft.dueMinute) {
        mutableStateOf(
            draft.dueMinute?.let {
                "%02d:%02d".format(it / 60, it % 60)
            }.orEmpty(),
        )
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
                text = if (draft.editingItemId == null) "New reminder" else "Edit reminder",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onCancel) {
                Icon(Icons.Rounded.Close, contentDescription = "Close editor")
            }
        }

        OutlinedTextField(
            value = draft.title,
            onValueChange = { value -> onUpdateDraft { it.copy(title = value) } },
            label = { Text("Title") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = draft.notes,
            onValueChange = { value -> onUpdateDraft { it.copy(notes = value) } },
            label = { Text("Notes") },
            minLines = 2,
            maxLines = 4,
            modifier = Modifier.fillMaxWidth(),
        )

        Text("Due date", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(
                "Today" to today,
                "Tomorrow" to tomorrow,
                "Next week" to nextWeek,
                "No date" to null,
            ).forEach { (label, value) ->
                FilterChip(
                    selected = draft.dueDate == value,
                    onClick = {
                        onUpdateDraft {
                            it.copy(
                                dueDate = value,
                                dueMinute = if (value == null) null else it.dueMinute,
                                alertMinutes = if (value == null) null else (it.alertMinutes ?: 0),
                                recurrence = if (value == null) ReminderRecurrence.NONE else it.recurrence,
                            )
                        }
                    },
                    label = { Text(label) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = AlphaBrandBlue,
                        selectedLabelColor = Color.White,
                    ),
                )
            }
        }

        if (draft.dueDate != null) {
            Text("Time", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    "9:00 AM" to 9 * 60,
                    "12:00 PM" to 12 * 60,
                    "3:00 PM" to 15 * 60,
                    "6:00 PM" to 18 * 60,
                    "All day" to null,
                ).forEach { (label, minute) ->
                    FilterChip(
                        selected = draft.dueMinute == minute,
                        onClick = { onUpdateDraft { it.copy(dueMinute = minute) } },
                        label = { Text(label) },
                    )
                }
            }
            OutlinedTextField(
                value = customTimeText,
                onValueChange = { typed ->
                    customTimeText = typed
                    val parsed = ReminderTimeMath.parseTimeInput(typed)
                    if (parsed != null || typed.isBlank()) {
                        onUpdateDraft { it.copy(dueMinute = parsed) }
                    }
                },
                label = { Text("Custom time (e.g. 14:30 or 2:30 PM)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Text("Repeat", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    ReminderRecurrence.NONE,
                    ReminderRecurrence.DAILY,
                    ReminderRecurrence.WEEKDAYS,
                    ReminderRecurrence.WEEKLY,
                    ReminderRecurrence.MONTHLY,
                ).forEach { rec ->
                    FilterChip(
                        selected = draft.recurrence == rec,
                        onClick = { onUpdateDraft { it.copy(recurrence = rec) } },
                        label = { Text(rec.label) },
                    )
                }
            }
        }

        Text("Priority", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ReminderPriority.entries.forEach { prio ->
                FilterChip(
                    selected = draft.priority == prio,
                    onClick = { onUpdateDraft { it.copy(priority = prio) } },
                    label = { Text(prio.label) },
                )
            }
            FilterChip(
                selected = draft.flagged,
                onClick = { onUpdateDraft { it.copy(flagged = !it.flagged) } },
                label = { Text(if (draft.flagged) "Flagged" else "Flag") },
            )
        }

        if (lists.size > 1) {
            Text("List", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                lists.forEach { list ->
                    FilterChip(
                        selected = draft.listId == list.id,
                        onClick = { onUpdateDraft { it.copy(listId = list.id) } },
                        label = { Text(list.name) },
                    )
                }
            }
        }

        Text("Subtasks", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        draft.subtasks.forEach { sub ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = sub.title,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = {
                        onUpdateDraft { cur ->
                            cur.copy(subtasks = cur.subtasks.filterNot { it.id == sub.id })
                        }
                    },
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Remove subtask", modifier = Modifier.size(16.dp))
                }
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = newSubtaskText,
                onValueChange = { newSubtaskText = it },
                label = { Text("Add subtask") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = {
                    val clean = newSubtaskText.trim()
                    if (clean.isNotEmpty()) {
                        val added = ReminderSubtask(
                            id = "sub-${UUID.randomUUID().toString().take(8)}",
                            title = clean,
                            done = false,
                        )
                        onUpdateDraft { it.copy(subtasks = it.subtasks + added) }
                        newSubtaskText = ""
                    }
                },
            ) {
                Text("Add")
            }
        }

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
                enabled = draft.title.isNotBlank(),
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

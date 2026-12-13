package ai.alphacompute.nativeapp.reminders

import ai.alphacompute.nativeapp.common.screen.showsGroup
import ai.alphacompute.nativeapp.common.ui.ownerTextField
import ai.alphacompute.nativeapp.common.ui.rememberOwnerIme
import ai.alphacompute.nativeui.theme.LocalAlphaDarkTheme
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.ShoppingCart
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WorkOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay

internal val DockClearanceBottom = 112.dp

private data class OgRemindersPalette(
    val isDark: Boolean,
    val background: Color,
    val foreground: Color,
    val card: Color,
    val secondary: Color,
    val accentSurface: Color,
    val mutedForeground: Color,
    val border: Color,
    val alphaBlue: Color,
    val onAlphaBlue: Color,
    val infoBlue: Color,
    val onInfoBlue: Color,
    val okGreen: Color,
    val onOkGreen: Color,
    val warnAmber: Color,
    val onWarnAmber: Color,
    val destructiveRed: Color,
    val destructiveText: Color,
    val onDestructive: Color,
    val allBadgeBg: Color,
    val allBadgeFg: Color,
)

private fun ogRemindersPalette(isDark: Boolean): OgRemindersPalette = if (isDark) {
    OgRemindersPalette(
        isDark = true,
        background = Color(0xFF000000),
        foreground = Color(0xFFFFFFFF),
        card = Color(0xFF141414),
        secondary = Color(0xFF1C1C1C),
        accentSurface = Color(0xFF2B2B2B),
        mutedForeground = Color(0xFF969696),
        border = Color(0xFF2A2A2A),
        alphaBlue = Color(0xFF0000FF),
        onAlphaBlue = Color(0xFFFFFFFF),
        infoBlue = Color(0xFF1442D8),
        onInfoBlue = Color(0xFFFFFFFF),
        okGreen = Color(0xFF16803C),
        onOkGreen = Color(0xFFFFFFFF),
        warnAmber = Color(0xFFD97706),
        onWarnAmber = Color(0xFFFFFFFF),
        destructiveRed = Color(0xFFDC2626),
        destructiveText = Color(0xFFF87171),
        onDestructive = Color(0xFFFFFFFF),
        allBadgeBg = Color(0xFFFFFFFF),
        allBadgeFg = Color(0xFF000000),
    )
} else {
    OgRemindersPalette(
        isDark = false,
        background = Color(0xFFFFFFFF),
        foreground = Color(0xFF000000),
        card = Color(0xFFFAFAFA),
        secondary = Color(0xFFF3F3F3),
        accentSurface = Color(0xFFE5E5E5),
        mutedForeground = Color(0xFF666666),
        border = Color(0xFFE6E6E6),
        alphaBlue = Color(0xFF0000FF),
        onAlphaBlue = Color(0xFFFFFFFF),
        infoBlue = Color(0xFF001DB8),
        onInfoBlue = Color(0xFFFFFFFF),
        okGreen = Color(0xFF15803D),
        onOkGreen = Color(0xFFFFFFFF),
        warnAmber = Color(0xFFB45309),
        onWarnAmber = Color(0xFFFFFFFF),
        destructiveRed = Color(0xFFCC2222),
        destructiveText = Color(0xFFCC2222),
        onDestructive = Color(0xFFFFFFFF),
        allBadgeBg = Color(0xFF000000),
        allBadgeFg = Color(0xFFFFFFFF),
    )
}

private val OG_LIST_COLORS = listOf("accent", "blue", "green", "amber", "rose", "violet")
private val OG_LIST_ICONS = listOf("list", "home", "work", "shopping", "heart", "star", "bookmark", "bolt")

private fun alertLabelFor(minutes: Int?): String =
    reminderAlertChoices.firstOrNull { it.minutes == minutes }?.label
        ?: if (minutes == null) "No alert" else "$minutes minutes before"

private fun listColorBadge(colorKey: String, isDefault: Boolean, palette: OgRemindersPalette): Pair<Color, Color> {
    if (isDefault && colorKey == "accent") {
        return palette.infoBlue to palette.onInfoBlue
    }
    return when (colorKey.lowercase()) {
        "blue" -> palette.infoBlue to palette.onInfoBlue
        "green" -> palette.okGreen to palette.onOkGreen
        "amber" -> palette.warnAmber to palette.onWarnAmber
        "rose" -> palette.destructiveRed to palette.onDestructive
        "violet" -> palette.alphaBlue to palette.onAlphaBlue
        else -> palette.accentSurface to palette.foreground
    }
}

private fun listColorLabel(colorKey: String): String = when (colorKey.lowercase()) {
    "blue" -> "Blue"
    "green" -> "Green"
    "amber" -> "Amber"
    "rose" -> "Rose"
    "violet" -> "Violet"
    else -> "Accent"
}

private fun listIconVector(iconKey: String): ImageVector = when (iconKey.lowercase()) {
    "home" -> Icons.Rounded.Home
    "work" -> Icons.Rounded.WorkOutline
    "shopping" -> Icons.Rounded.ShoppingCart
    "heart" -> Icons.Rounded.Favorite
    "star" -> Icons.Rounded.Star
    "bookmark" -> Icons.Rounded.Bookmark
    "bolt" -> Icons.Rounded.Bolt
    else -> Icons.Rounded.Checklist
}

private fun listIconLabel(iconKey: String): String = when (iconKey.lowercase()) {
    "home" -> "Home"
    "work" -> "Work"
    "shopping" -> "Shopping"
    "heart" -> "Personal"
    "star" -> "Star"
    "bookmark" -> "Bookmark"
    "bolt" -> "Quick"
    else -> "List"
}

private fun smartViewBadge(view: ReminderSmartView, palette: OgRemindersPalette): Triple<ImageVector, Color, Color> =
    when (view) {
        ReminderSmartView.TODAY -> Triple(Icons.Rounded.DateRange, palette.alphaBlue, palette.onAlphaBlue)
        ReminderSmartView.SCHEDULED -> Triple(Icons.Rounded.CalendarToday, palette.infoBlue, palette.onInfoBlue)
        ReminderSmartView.ALL -> Triple(Icons.Rounded.Inbox, palette.allBadgeBg, palette.allBadgeFg)
        ReminderSmartView.OVERDUE -> Triple(Icons.Rounded.Notifications, palette.destructiveRed, palette.onDestructive)
        ReminderSmartView.COMPLETED -> Triple(Icons.Rounded.CheckCircle, palette.okGreen, palette.onOkGreen)
    }

@Composable
internal fun RemindersScreen(
    editorToday: String,
    uiState: RemindersUiState,
    onOpenSmartView: (ReminderSmartView) -> Unit,
    onOpenCustomList: (String) -> Unit,
    onNavigateToOverview: () -> Unit,
    onSetSortMenuOpen: (Boolean) -> Unit,
    onSetSortKey: (ReminderSortKey) -> Unit,
    onToggleShowCompleted: () -> Unit,
    onSetPriorityFilter: (ReminderPriority) -> Unit,
    onSearchChange: (String) -> Unit,
    onQuickTitleChange: (String) -> Unit,
    onQuickPresetChange: (String) -> Unit,
    onQuickAddSubmit: (String?) -> Unit,
    onOpenNewEditor: () -> Unit,
    onOpenEditEditor: (String) -> Unit,
    onUpdateDraft: ((ReminderEditorDraft) -> ReminderEditorDraft) -> Unit,
    onSetEditorPage: (ReminderEditorPage) -> Unit,
    onSaveDraft: () -> Unit,
    onCloseEditor: () -> Unit,
    onToggleComplete: (String) -> Unit,
    onSnooze: (String, Int) -> Unit,
    onToggleFlag: (String) -> Unit,
    onToggleSubtask: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onUndoDelete: () -> Unit,
    onUndoCompletion: (CompletionOffer) -> Unit,
    onExpireCompletion: (CompletionOffer) -> Unit,
    onDismissUndoDelete: () -> Unit,
    onOpenListEditor: (ReminderList?) -> Unit,
    onUpdateListDraft: (Long, (ReminderListDraft) -> ReminderListDraft) -> Unit,
    onCloseListEditor: (ReminderListDraft) -> Unit,
    onSaveList: (ReminderListDraft) -> Unit,
    onListRendered: (ReminderListDraft?, android.view.View?) -> Unit,
    onDeleteList: (String, ListDeleteMode) -> Unit,
    onClearCompleted: () -> Unit,
    onClearNotice: () -> Unit,
    accountActive: Boolean = false,
    openAccountLists: (() -> Unit)? = null,
    onBackToLists: () -> Unit = {},
    reportControl: (String, LayoutCoordinates, () -> Boolean) -> Unit,
    reportRow: (ReminderRow, LayoutCoordinates, () -> Boolean) -> Unit,
    onEditorViewportPlaced: (LayoutCoordinates) -> Unit,
    onCoverChanged: (Any, RemindersCover?) -> Unit,
) {
    val isDark = LocalAlphaDarkTheme.current ?: isSystemInDarkTheme()
    val palette = remember(isDark) { ogRemindersPalette(isDark) }
    val nowMs = remember(uiState.items, uiState.navView, uiState.smartCounts) { System.currentTimeMillis() }
    val zone = remember { ZoneId.systemDefault() }

    var deletingList by remember { mutableStateOf<ReminderList?>(null) }
    var confirmClearCompleted by remember { mutableStateOf(false) }

    if (uiState.listDraft?.editingListId != null || deletingList != null || confirmClearCompleted) {
        TrackRemindersCover(RemindersCover.OWNER, onCoverChanged)
    }

    val offer = uiState.completionOffer
    LaunchedEffect(offer) {
        if (offer != null) {
            val elapsed = maxOf(
                System.currentTimeMillis() - offer.startedMs,
                android.os.SystemClock.elapsedRealtime() - offer.elapsedMs,
            )
            delay((5000L - elapsed).coerceIn(0L, 5000L))
            onExpireCompletion(offer)
        }
    }

    LaunchedEffect(uiState.statusNotice, uiState.completionProblem) {
        if (uiState.statusNotice != null && uiState.completionProblem == null) {
            delay(3200L)
            onClearNotice()
        }
    }

    LaunchedEffect(uiState.recentlyDeleted?.id) {
        if (uiState.recentlyDeleted != null) {
            delay(5000L)
            onDismissUndoDelete()
        }
    }

    val listState = rememberLazyListState()
    val onControlPlaced: (String, LayoutCoordinates) -> Unit = { label, coordinates ->
        reportControl(label, coordinates) { true }
    }
    fun <Target> LazyListScope.trackedItem(
        key: String,
        report: (Target, LayoutCoordinates, () -> Boolean) -> Unit,
        content: @Composable ((Target, LayoutCoordinates) -> Unit) -> Unit,
    ) {
        item(key = key) {
            val current = { listState.showsGroup(key) }
            content { target, coordinates -> report(target, coordinates, current) }
        }
    }
    val draft = uiState.editorDraft
    if (draft != null) {
        ReminderEditorFullPage(
            draft = draft,
            subPage = uiState.editorPage,
            original = uiState.items.firstOrNull { it.id == draft.editingItemId && it.revision == draft.originalRevision },
            lists = uiState.lists,
            palette = palette,
            today = editorToday,
            zone = zone,
            onUpdateDraft = onUpdateDraft,
            onSetEditorPage = onSetEditorPage,
            onSave = onSaveDraft,
            onClose = onCloseEditor,
            onDelete = onDelete,
            onControlPlaced = onControlPlaced,
            onViewportPlaced = onEditorViewportPlaced,
            onCoverChanged = onCoverChanged,
        )
        return
    }

    val searching = uiState.searchQuery.isNotBlank()
    val drilledIn = uiState.navView != ReminderNavView.Overview
    val activeList = when (val nav = uiState.navView) {
        is ReminderNavView.CustomList -> uiState.lists.firstOrNull { it.id == nav.listId }
        else -> null
    }
    val listNames = remember(uiState.lists) { uiState.lists.associate { it.id to it.name } }

    val activeTitle = when {
        searching -> "Reminders"
        uiState.navView is ReminderNavView.Smart -> uiState.navView.view.label
        activeList != null -> activeList.name
        else -> "Reminders"
    }

    val groups = remember(
        uiState.items, uiState.navView, uiState.searchQuery, uiState.showCompleted, uiState.priorityFilter,
        uiState.sortKey, uiState.sortAscending, uiState.lists, nowMs, zone,
    ) { uiState.displayGroups(nowMs, zone) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .statusBarsPadding(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            val showDrilledHeader = drilledIn && !searching
            if (showDrilledHeader) {
                RemindersTopHeader(
                    title = activeTitle,
                    drilledIn = true,
                    palette = palette,
                    sortKey = uiState.sortKey,
                    sortAscending = uiState.sortAscending,
                    showCompleted = uiState.showCompleted,
                    priorityFilter = uiState.priorityFilter,
                    sortMenuExpanded = uiState.sortMenuOpen,
                    canClearCompleted = uiState.navView == ReminderNavView.Smart(ReminderSmartView.COMPLETED) &&
                        uiState.smartCounts.completed > 0,
                    onBack = onNavigateToOverview,
                    onSetSortMenuOpen = onSetSortMenuOpen,
                    onSelectSort = onSetSortKey,
                    onToggleShowCompleted = onToggleShowCompleted,
                    onSelectPriorityFilter = onSetPriorityFilter,
                    onClearCompleted = { confirmClearCompleted = true },
                    onNewReminder = onOpenNewEditor,
                    onControlPlaced = onControlPlaced,
                    onCoverChanged = onCoverChanged,
                )
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (accountActive && !drilledIn && !searching) {
                        IconButton(onClick = onBackToLists, enabled = uiState.canLeaveReminderOverview()) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                                contentDescription = "Back to my lists",
                                tint = palette.foreground,
                            )
                        }
                    }
                    OgSearchBar(
                        accountActive = accountActive,
                        query = uiState.searchQuery,
                        placeholder = REMINDERS_SEARCH_LABEL,
                        palette = palette,
                        onQueryChange = onSearchChange,
                        onControlPlaced = onControlPlaced,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = onOpenNewEditor,
                        modifier = Modifier.onRemindersControlPlaced(REMINDERS_NEW_LABEL, onControlPlaced).size(44.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = REMINDERS_NEW_LABEL,
                            tint = palette.foreground,
                            modifier = Modifier.size(25.dp),
                        )
                    }
                }
            }

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 6.dp,
                    bottom = DockClearanceBottom,
                ),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                when {
                    searching -> {
                        val searchMatches = groups.single().items
                        if (searchMatches.isEmpty()) {
                            trackedItem("search-empty", reportControl) { placed ->
                                OgEmptyState(
                                    icon = Icons.Rounded.Search,
                                    title = REMINDERS_NO_MATCHES,
                                    modifier = Modifier.onRemindersControlPlaced(REMINDERS_NO_MATCHES, placed),
                                    palette = palette,
                                )
                            }
                        } else {
                            val matchHeading = "${searchMatches.size} ${if (searchMatches.size == 1) "match" else "matches"}"
                            trackedItem("search-results", reportRow) { placed ->
                                OgListGroup(heading = matchHeading, palette = palette) {
                                    searchMatches.forEachIndexed { idx, item ->
                                        if (idx > 0) {
                                            HorizontalDivider(
                                                modifier = Modifier.padding(start = 56.dp, end = 16.dp),
                                                thickness = 0.5.dp,
                                                color = palette.border,
                                            )
                                        }
                                        OgReminderRow(
                                            row = ReminderRow(idx + 1, item),
                                            onRowPlaced = placed,
                                            listName = listNames[item.listId] ?: "Reminders",
                                            showListBadge = true,
                                            nowMs = nowMs,
                                            zone = zone,
                                            palette = palette,
                                            onToggleComplete = { onToggleComplete(item.id) },
                                            onOpenEdit = { onOpenEditEditor(item.id) },
                                            onSnooze = { mins -> onSnooze(item.id, mins) },
                                            onToggleFlag = { onToggleFlag(item.id) },
                                            onToggleSubtask = { subId -> onToggleSubtask(item.id, subId) },
                                            onDelete = { onDelete(item.id) },
                                            onCoverChanged = onCoverChanged,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    !drilledIn -> {
                        trackedItem("smart-grid", reportControl) { placed ->
                            SmartListsGrid(
                                counts = uiState.smartCounts,
                                palette = palette,
                                onOpenSmartView = onOpenSmartView,
                                onControlPlaced = placed,
                            )
                        }

                        trackedItem("my-lists-header", reportControl) { placed ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = if (accountActive) "ALPHA REMINDERS" else "MY LISTS",
                                    color = palette.mutedForeground,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = 1.8.sp,
                                )
                                Row(
                                    modifier = Modifier
                                        .onRemindersControlPlaced(REMINDERS_NEW_LIST_LABEL, placed)
                                        .clip(CircleShape)
                                        .clickable(role = Role.Button) { onOpenListEditor(null) }
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Add,
                                        contentDescription = null,
                                        tint = palette.foreground,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Text(
                                        text = REMINDERS_NEW_LIST_LABEL,
                                        color = palette.foreground,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }

                        trackedItem("my-lists-group", reportControl) { placed ->
                            val defaultList = uiState.defaultListControl()
                            OgListGroup(palette = palette) {
                                uiState.lists.forEachIndexed { idx, list ->
                                    if (idx > 0) {
                                        HorizontalDivider(
                                            modifier = Modifier.padding(start = 64.dp, end = 16.dp),
                                            thickness = 0.5.dp,
                                            color = palette.border,
                                        )
                                    }
                                    MyListRow(
                                        list = list,
                                        activeCount = RemindersOrganizer.listActiveCount(uiState.items, list.id),
                                        palette = palette,
                                        onOpen = { onOpenCustomList(list.id) },
                                        onRename = { onOpenListEditor(list) },
                                        onDelete = { deletingList = list },
                                        onCoverChanged = onCoverChanged,
                                        modifier = if (list === defaultList) {
                                            Modifier.onRemindersControlPlaced(DEFAULT_REMINDER_LIST_NAME, placed)
                                        } else Modifier,
                                    )
                                }
                            }
                        }
                        if (!accountActive && openAccountLists != null) {
                            item(key = "alpha-reminders") {
                                OgListGroup(palette = palette) {
                                    OgNavigationRow(
                                        title = "Alpha reminders",
                                        value = "",
                                        palette = palette,
                                        onClick = openAccountLists,
                                        onControlPlaced = { _, _ -> },
                                    )
                                }
                            }
                        }
                    }

                    else -> {
                        val smartView = (uiState.navView as? ReminderNavView.Smart)?.view
                        val isCompletedView = smartView == ReminderSmartView.COMPLETED
                        val defaultQuickDue = when (smartView) {
                            ReminderSmartView.TODAY,
                            ReminderSmartView.SCHEDULED,
                            ReminderSmartView.OVERDUE,
                            -> ReminderTimeMath.todayCivilDate(nowMs, zone)
                            else -> null
                        }

                        if (!isCompletedView) {
                            trackedItem("quick-add", reportControl) { placed ->
                                OgQuickAddCard(
                                    title = uiState.quickTitle,
                                    preset = uiState.quickPreset,
                                    onPresetChange = onQuickPresetChange,
                                    defaultDueDate = defaultQuickDue,
                                    nowMs = nowMs,
                                    zone = zone,
                                    palette = palette,
                                    onTitleChange = onQuickTitleChange,
                                    onSubmit = onQuickAddSubmit,
                                    onControlPlaced = placed,
                                )
                            }
                        } else if (uiState.smartCounts.completed > 0) {
                            item(key = "clear-completed") {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                ) {
                                    Surface(
                                        shape = CircleShape,
                                        color = palette.secondary,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .clickable(role = Role.Button) { confirmClearCompleted = true },
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.DeleteOutline,
                                                contentDescription = null,
                                                tint = palette.foreground,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Text(
                                                text = "Clear completed",
                                                color = palette.foreground,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (groups.isEmpty()) {
                            item(key = "detail-empty") {
                                val emptyIcon = when (smartView) {
                                    null -> Icons.Rounded.Checklist
                                    else -> smartViewBadge(smartView, palette).first
                                }
                                OgEmptyState(
                                    icon = emptyIcon,
                                    title = if (isCompletedView) "No completed" else "All clear",
                                    palette = palette,
                                )
                            }
                        } else {
                            var offset = 0
                            groups.forEach { group ->
                                val firstPosition = offset + 1
                                offset += group.items.size
                                trackedItem("group-${group.key}", reportRow) { placed ->
                                    OgListGroup(heading = group.heading, palette = palette) {
                                        group.items.forEachIndexed { idx, item ->
                                            if (idx > 0) {
                                                HorizontalDivider(
                                                    modifier = Modifier.padding(start = 56.dp, end = 16.dp),
                                                    thickness = 0.5.dp,
                                                    color = palette.border,
                                                )
                                            }
                                            OgReminderRow(
                                                row = ReminderRow(firstPosition + idx, item),
                                                onRowPlaced = placed,
                                                listName = listNames[item.listId] ?: "Reminders",
                                                showListBadge = smartView != null && smartView != ReminderSmartView.ALL,
                                                nowMs = nowMs,
                                                zone = zone,
                                                palette = palette,
                                                onToggleComplete = { onToggleComplete(item.id) },
                                                onOpenEdit = { onOpenEditEditor(item.id) },
                                                onSnooze = { mins -> onSnooze(item.id, mins) },
                                                onToggleFlag = { onToggleFlag(item.id) },
                                                onToggleSubtask = { subId -> onToggleSubtask(item.id, subId) },
                                                onDelete = { onDelete(item.id) },
                                                onCoverChanged = onCoverChanged,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (activeList != null && !activeList.isDefault) {
                            item(key = "custom-list-options") {
                                CustomListFooterOptions(
                                    palette = palette,
                                    onRename = { onOpenListEditor(activeList) },
                                    onDelete = { deletingList = activeList },
                                    onCoverChanged = onCoverChanged,
                                )
                            }
                        }
                    }
                }
            }
        }

        val deletedItem = uiState.recentlyDeleted
        val problem = uiState.completionProblem
        val noticeText = when {
            deletedItem != null -> "Deleted \"${deletedItem.title}\""
            offer != null -> "Completed"
            else -> problem ?: uiState.statusNotice
        }
        if (noticeText != null) {
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp)
                    .padding(bottom = DockClearanceBottom),
                shape = RoundedCornerShape(24.dp),
                color = if (palette.isDark) Color(0xFF222222) else Color(0xFF141414),
                shadowElevation = 6.dp,
            ) {
                Row(
                    modifier = Modifier.padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = noticeText,
                        color = Color.White,
                        fontSize = 14.sp,
                        maxLines = if (problem == null) 1 else Int.MAX_VALUE,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (deletedItem != null || offer != null || problem != null) {
                        TextButton(
                            onClick = {
                                when {
                                    deletedItem != null -> onUndoDelete()
                                    offer != null -> onUndoCompletion(offer)
                                    else -> onClearNotice()
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = if (offer != null || deletedItem != null) "Undo" else "Dismiss",
                                color = Color(0xFF6699FF),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }

    uiState.listDraft?.let { listDraft ->
        OgListEditorDialog(
            draft = listDraft,
            palette = palette,
            onUpdate = { onUpdateListDraft(listDraft.visit, it) },
            onDismiss = { onCloseListEditor(listDraft) },
            onSave = { onSaveList(listDraft) },
            onControlPlaced = onControlPlaced,
            onListRendered = onListRendered,
        )
    }

    deletingList?.let { target ->
        val count = uiState.items.count { it.listId == target.id }
        OgDeleteListDialog(
            list = target,
            itemCount = count,
            palette = palette,
            onDismiss = { deletingList = null },
            onConfirmDelete = { mode ->
                onDeleteList(target.id, mode)
                deletingList = null
            },
        )
    }

    if (confirmClearCompleted) {
        OgConfirmDialog(
            title = "Clear completed?",
            message = "${uiState.smartCounts.completed} ${if (uiState.smartCounts.completed == 1) "item" else "items"}",
            confirmLabel = "Clear",
            destructive = true,
            palette = palette,
            onDismiss = { confirmClearCompleted = false },
            onConfirm = {
                confirmClearCompleted = false
                onClearCompleted()
            },
        )
    }
}

private fun Modifier.onRemindersControlPlaced(label: String, placed: (String, LayoutCoordinates) -> Unit): Modifier =
    onGloballyPositioned { placed(label, it) }

@Composable
private fun TrackRemindersCover(cover: RemindersCover, report: (Any, RemindersCover?) -> Unit) {
    val key = remember { Any() }
    val currentReport by rememberUpdatedState(report)
    DisposableEffect(key, cover) {
        currentReport(key, cover)
        onDispose { currentReport(key, null) }
    }
}

private fun android.app.Dialog.showRemindersPicker(report: (Any, RemindersCover?) -> Unit) {
    val key = Any()
    setOnDismissListener { report(key, null) }
    show()
    report(key, RemindersCover.OWNER)
}

@Composable
private fun RemindersTopHeader(
    title: String,
    drilledIn: Boolean,
    palette: OgRemindersPalette,
    sortKey: ReminderSortKey,
    sortAscending: Boolean,
    showCompleted: Boolean,
    priorityFilter: ReminderPriority,
    sortMenuExpanded: Boolean,
    canClearCompleted: Boolean,
    onBack: () -> Unit,
    onSetSortMenuOpen: (Boolean) -> Unit,
    onSelectSort: (ReminderSortKey) -> Unit,
    onToggleShowCompleted: () -> Unit,
    onSelectPriorityFilter: (ReminderPriority) -> Unit,
    onClearCompleted: () -> Unit,
    onNewReminder: () -> Unit,
    onControlPlaced: (String, LayoutCoordinates) -> Unit,
    onCoverChanged: (Any, RemindersCover?) -> Unit,
) {

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .padding(
                start = if (drilledIn) 6.dp else 20.dp,
                end = 8.dp,
                top = 4.dp,
                bottom = 2.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (drilledIn) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.onRemindersControlPlaced(REMINDERS_BACK_LABEL, onControlPlaced).size(44.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                    contentDescription = REMINDERS_BACK_LABEL,
                    tint = palette.foreground,
                    modifier = Modifier.size(28.dp),
                )
            }
            Spacer(modifier = Modifier.width(2.dp))
        }

        Text(
            text = title,
            color = palette.foreground,
            fontFamily = FontFamily.Default,
            fontWeight = FontWeight.SemiBold,
            fontSize = 19.sp,
            lineHeight = 24.sp,
            letterSpacing = (-0.2).sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )

        if (drilledIn) {
            Box {
                IconButton(
                    onClick = { onSetSortMenuOpen(true) },
                    modifier = Modifier.onRemindersControlPlaced(REMINDERS_FILTERS_LABEL, onControlPlaced).size(44.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = REMINDERS_FILTERS_LABEL,
                        tint = palette.foreground,
                        modifier = Modifier.size(22.dp),
                    )
                }
                DropdownMenu(
                    expanded = sortMenuExpanded,
                    onDismissRequest = { onSetSortMenuOpen(false) },
                    containerColor = if (palette.isDark) Color(0xFF1A1A1A) else Color(0xFFFFFFFF),
                ) {
                    TrackRemindersCover(RemindersCover.FILTERS, onCoverChanged)
                    ReminderSortKey.entries.forEach { key ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = key.label,
                                    color = palette.foreground,
                                    fontSize = 15.sp,
                                    fontWeight = if (sortKey == key) FontWeight.SemiBold else FontWeight.Normal,
                                )
                            },
                            trailingIcon = if (sortKey == key) {
                                {
                                    Icon(
                                        imageVector = if (sortAscending) Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,
                                        contentDescription = if (sortAscending) "Ascending" else "Descending",
                                        tint = palette.alphaBlue,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            } else {
                                null
                            },
                            onClick = { onSelectSort(key) },
                            modifier = Modifier.onRemindersControlPlaced(key.label, onControlPlaced),
                        )
                    }
                    HorizontalDivider(color = palette.border)
                    val completedLabel = completedFilterLabel(showCompleted)
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = completedLabel,
                                color = palette.foreground,
                                fontSize = 15.sp,
                            )
                        },
                        onClick = onToggleShowCompleted,
                        modifier = Modifier.onRemindersControlPlaced(completedLabel, onControlPlaced),
                    )
                    HorizontalDivider(color = palette.border)
                    reminderPriorityOptions.forEach { (prio, label) ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = label,
                                    color = palette.foreground,
                                    fontSize = 15.sp,
                                )
                            },
                            trailingIcon = if (priorityFilter == prio) {
                                {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = palette.alphaBlue,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            } else {
                                null
                            },
                            onClick = { onSelectPriorityFilter(prio) },
                            modifier = Modifier.onRemindersControlPlaced(label, onControlPlaced),
                        )
                    }
                    if (canClearCompleted) {
                        HorizontalDivider(color = palette.border)
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "Clear completed",
                                    color = palette.destructiveText,
                                    fontSize = 15.sp,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = null,
                                    tint = palette.destructiveText,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            onClick = {
                                onSetSortMenuOpen(false)
                                onClearCompleted()
                            },
                        )
                    }
                }
            }
        }

        IconButton(
            onClick = onNewReminder,
            modifier = Modifier.onRemindersControlPlaced(REMINDERS_NEW_LABEL, onControlPlaced).size(44.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = REMINDERS_NEW_LABEL,
                tint = palette.foreground,
                modifier = Modifier.size(26.dp),
            )
        }
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun OgSearchBar(
    accountActive: Boolean,
    query: String,
    placeholder: String,
    palette: OgRemindersPalette,
    onQueryChange: (String) -> Unit,
    onControlPlaced: (String, LayoutCoordinates) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp),
        shape = RoundedCornerShape(22.dp),
        color = palette.secondary,
        tonalElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 16.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = "Search",
                tint = palette.mutedForeground,
                modifier = Modifier.size(19.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = placeholder,
                        color = palette.mutedForeground,
                        fontSize = 16.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = TextStyle(
                        color = palette.foreground,
                        fontSize = 16.sp,
                    ),
                    cursorBrush = SolidColor(palette.alphaBlue),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {}),
                    modifier = Modifier.fillMaxWidth()
                        .ownerTextField(REMINDERS_SEARCH_LABEL)
                        .semantics {
                            testTagsAsResourceId = true
                            testTag = if (accountActive) "account_reminders_search" else "device_reminders_search"
                        }
                        .onRemindersControlPlaced(REMINDERS_SEARCH_LABEL, onControlPlaced),
                )
            }
            if (query.isNotEmpty()) {
                IconButton(
                    onClick = { onQueryChange("") },
                    modifier = Modifier.onRemindersControlPlaced(REMINDERS_CLEAR_SEARCH_LABEL, onControlPlaced).size(40.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = REMINDERS_CLEAR_SEARCH_LABEL,
                        tint = palette.mutedForeground,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SmartListsGrid(
    counts: RemindersSmartCounts,
    palette: OgRemindersPalette,
    onOpenSmartView: (ReminderSmartView) -> Unit,
    onControlPlaced: (String, LayoutCoordinates) -> Unit,
) {
    val views = ReminderSmartView.entries
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (rowStart in views.indices step 2) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val first = views[rowStart]
                SmartListTile(
                    view = first,
                    count = counts.countFor(first),
                    palette = palette,
                    modifier = Modifier.weight(1f).onRemindersControlPlaced(first.label, onControlPlaced),
                    onClick = { onOpenSmartView(first) },
                )
                if (rowStart + 1 < views.size) {
                    val second = views[rowStart + 1]
                    SmartListTile(
                        view = second,
                        count = counts.countFor(second),
                        palette = palette,
                        modifier = Modifier.weight(1f).onRemindersControlPlaced(second.label, onControlPlaced),
                        onClick = { onOpenSmartView(second) },
                    )
                } else {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun SmartListTile(
    view: ReminderSmartView,
    count: Int,
    palette: OgRemindersPalette,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val (icon, badgeBg, badgeFg) = smartViewBadge(view, palette)
    val countColor = if (view == ReminderSmartView.OVERDUE && count > 0) {
        palette.destructiveText
    } else {
        palette.foreground
    }

    Surface(
        modifier = modifier
            .defaultMinSize(minHeight = 84.dp)
            .clip(RoundedCornerShape(22.dp))
            .semantics { contentDescription = view.label }
            .clickable(role = Role.Button, onClick = onClick),
        shape = RoundedCornerShape(22.dp),
        color = palette.secondary,
        tonalElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(badgeBg),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = badgeFg,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Text(
                    text = count.toString(),
                    color = countColor,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.SemiBold,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
            }
            Text(
                text = view.label,
                color = palette.mutedForeground,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun OgListGroup(
    palette: OgRemindersPalette,
    heading: String? = null,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!heading.isNullOrBlank()) {
            Text(
                text = heading,
                color = palette.mutedForeground,
                fontSize = 13.sp,
                fontWeight = FontWeight.Normal,
                modifier = Modifier.padding(start = 14.dp, top = 2.dp),
            )
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(26.dp),
            color = palette.secondary,
            tonalElevation = 0.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
            ) {
                content()
            }
        }
    }
}

@Composable
private fun MyListRow(
    list: ReminderList,
    activeCount: Int,
    palette: OgRemindersPalette,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onCoverChanged: (Any, RemindersCover?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val (badgeBg, badgeFg) = listColorBadge(list.color, list.isDefault, palette)
    var menuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 58.dp)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(start = 18.dp, end = if (list.isDefault) 18.dp else 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(badgeBg),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = listIconVector(list.icon),
                contentDescription = null,
                tint = badgeFg,
                modifier = Modifier.size(17.dp),
            )
        }
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = list.name,
            color = palette.foreground,
            fontSize = 16.sp,
            fontWeight = FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = activeCount.toString(),
            color = palette.mutedForeground,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            style = TextStyle(fontFeatureSettings = "tnum"),
        )
        if (!list.isDefault) {
            Spacer(modifier = Modifier.width(4.dp))
            Box {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreHoriz,
                        contentDescription = "Manage ${list.name}",
                        tint = palette.mutedForeground,
                        modifier = Modifier.size(20.dp),
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    containerColor = if (palette.isDark) Color(0xFF1A1A1A) else Color(0xFFFFFFFF),
                ) {
                    TrackRemindersCover(RemindersCover.OWNER, onCoverChanged)
                    DropdownMenuItem(
                        text = { Text("Rename list", color = palette.foreground) },
                        onClick = {
                            menuExpanded = false
                            onRename()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Delete list", color = palette.destructiveText) },
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OgQuickAddCard(
    title: String,
    preset: String,
    onPresetChange: (String) -> Unit,
    defaultDueDate: String?,
    nowMs: Long,
    zone: ZoneId,
    palette: OgRemindersPalette,
    onTitleChange: (String) -> Unit,
    onSubmit: (String?) -> Unit,
    onControlPlaced: (String, LayoutCoordinates) -> Unit,
) {
    val today = remember(nowMs) { ReminderTimeMath.todayCivilDate(nowMs, zone) }
    val tomorrow = remember(today) { ReminderTimeMath.addDays(today, 1) }
    val resolvedDue = when (preset) {
        "today" -> today
        "tomorrow" -> tomorrow
        else -> defaultDueDate
    }
    val canAdd = title.trim().isNotEmpty()

    fun submitNow() {
        if (!canAdd) return
        onSubmit(resolvedDue)
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = palette.card,
        border = BorderStroke(1.dp, palette.border),
        tonalElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OgInsetTextField(
                    value = title,
                    onValueChange = onTitleChange,
                    placeholder = REMINDERS_QUICK_ADD_LABEL,
                    palette = palette,
                    singleLine = true,
                    imeAction = ImeAction.Done,
                    onImeAction = ::submitNow,
                    modifier = Modifier.weight(1f).onRemindersControlPlaced(REMINDERS_QUICK_ADD_LABEL, onControlPlaced),
                )
                Button(
                    onClick = ::submitNow,
                    enabled = canAdd,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.alphaBlue,
                        contentColor = palette.onAlphaBlue,
                        disabledContainerColor = palette.alphaBlue.copy(alpha = 0.45f),
                        disabledContentColor = palette.onAlphaBlue.copy(alpha = 0.85f),
                    ),
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 0.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = "Add",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OgToggleChip(
                    label = "Today",
                    selected = preset == "today",
                    palette = palette,
                    onClick = { onPresetChange(if (preset == "today") "default" else "today") },
                )
                OgToggleChip(
                    label = "Tomorrow",
                    selected = preset == "tomorrow",
                    palette = palette,
                    onClick = { onPresetChange(if (preset == "tomorrow") "default" else "tomorrow") },
                )
            }
        }
    }
}

@Composable
private fun OgToggleChip(
    label: String,
    selected: Boolean,
    palette: OgRemindersPalette,
    modifier: Modifier = Modifier,
    containerColor: Color = palette.secondary,
    onClick: () -> Unit,
) {
    Surface(
        shape = CircleShape,
        color = if (selected) palette.alphaBlue else containerColor,
        modifier = modifier
            .clip(CircleShape)
            .selectable(selected = selected, role = Role.Button, onClick = onClick),
    ) {
        Text(
            text = label,
            color = if (selected) palette.onAlphaBlue else palette.foreground,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .wrapContentSize()
                .padding(horizontal = 14.dp, vertical = 7.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OgReminderRow(
    row: ReminderRow,
    onRowPlaced: (ReminderRow, LayoutCoordinates) -> Unit,
    listName: String,
    showListBadge: Boolean,
    nowMs: Long,
    zone: ZoneId,
    palette: OgRemindersPalette,
    onToggleComplete: () -> Unit,
    onOpenEdit: () -> Unit,
    onSnooze: (Int) -> Unit,
    onToggleFlag: () -> Unit,
    onToggleSubtask: (String) -> Unit,
    onDelete: () -> Unit,
    onCoverChanged: (Any, RemindersCover?) -> Unit,
) {
    val item = row.item
    val overdue = RemindersOrganizer.isOgOverdue(item, nowMs, zone)
    val dueText = ReminderTimeMath.formatDueBadge(item, nowMs, zone)
    val snoozed = item.snoozedUntilMs != null && item.snoozedUntilMs > nowMs
    var menuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { onRowPlaced(row, it) }
            .clickable(role = Role.Button, onClick = onOpenEdit)
            .padding(start = 8.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .toggleable(value = item.completed, role = Role.Checkbox) { onToggleComplete() }
                .semantics {
                    contentDescription = if (item.completed) "Reopen ${item.title}" else "Complete ${item.title}"
                },
            contentAlignment = Alignment.Center,
        ) {
            val ringColor = when {
                item.completed -> palette.alphaBlue
                overdue -> palette.destructiveText
                else -> palette.mutedForeground
            }
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(if (item.completed) palette.alphaBlue else Color.Transparent)
                    .border(2.dp, ringColor, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (item.completed) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = palette.onAlphaBlue,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(top = 8.dp, bottom = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                PriorityMarkText(priority = item.priority, palette = palette)
                Text(
                    text = item.title,
                    color = if (item.completed) palette.mutedForeground else palette.foreground,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    textDecoration = if (item.completed) TextDecoration.LineThrough else TextDecoration.None,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (item.flagged) {
                    Icon(
                        imageVector = Icons.Rounded.Flag,
                        contentDescription = "Flagged",
                        tint = palette.warnAmber,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }

            if (item.notes.isNotBlank()) {
                Text(
                    text = item.notes,
                    color = palette.mutedForeground,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            val hasMeta = dueText != null || item.recurrence != ReminderRecurrence.NONE || snoozed || showListBadge
            if (hasMeta) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (dueText != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DateRange,
                                contentDescription = null,
                                tint = if (overdue) palette.destructiveText else palette.mutedForeground,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = dueText,
                                color = if (overdue) palette.destructiveText else palette.mutedForeground,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                    if (item.recurrence != ReminderRecurrence.NONE) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Repeat,
                                contentDescription = null,
                                tint = palette.mutedForeground,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = item.recurrence.ogLabel,
                                color = palette.mutedForeground,
                                fontSize = 12.sp,
                            )
                        }
                    }
                    if (snoozed) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Schedule,
                                contentDescription = null,
                                tint = palette.warnAmber,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = "Snoozed",
                                color = palette.warnAmber,
                                fontSize = 12.sp,
                            )
                        }
                    }
                    if (showListBadge) {
                        Surface(
                            shape = CircleShape,
                            color = palette.accentSurface,
                        ) {
                            Text(
                                text = listName,
                                color = palette.foreground,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }

            if (item.subtasks.isNotEmpty()) {
                Column(
                    modifier = Modifier.padding(top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    item.subtasks.forEach { sub ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .toggleable(value = sub.done, role = Role.Checkbox) { onToggleSubtask(sub.id) }
                                .defaultMinSize(minHeight = 48.dp)
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(CircleShape)
                                    .background(if (sub.done) palette.alphaBlue else Color.Transparent)
                                    .border(
                                        1.5.dp,
                                        if (sub.done) palette.alphaBlue else palette.mutedForeground,
                                        CircleShape,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (sub.done) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = palette.onAlphaBlue,
                                        modifier = Modifier.size(10.dp),
                                    )
                                }
                            }
                            Text(
                                text = sub.title,
                                color = if (sub.done) palette.mutedForeground else palette.foreground,
                                fontSize = 13.sp,
                                textDecoration = if (sub.done) TextDecoration.LineThrough else TextDecoration.None,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        Box {
            IconButton(
                onClick = { menuExpanded = true },
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreHoriz,
                    contentDescription = "More actions",
                    tint = palette.mutedForeground,
                    modifier = Modifier.size(18.dp),
                )
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                containerColor = if (palette.isDark) Color(0xFF1A1A1A) else Color(0xFFFFFFFF),
            ) {
                TrackRemindersCover(RemindersCover.OWNER, onCoverChanged)
                if (!item.completed) {
                    DropdownMenuItem(
                        text = { Text("Snooze 15 min", color = palette.foreground) },
                        onClick = {
                            menuExpanded = false
                            onSnooze(15)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Snooze 1 hour", color = palette.foreground) },
                        onClick = {
                            menuExpanded = false
                            onSnooze(60)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Snooze tomorrow", color = palette.foreground) },
                        onClick = {
                            menuExpanded = false
                            onSnooze(24 * 60)
                        },
                    )
                    HorizontalDivider(color = palette.border)
                }
                DropdownMenuItem(
                    text = { Text(if (item.flagged) "Remove flag" else "Flag", color = palette.foreground) },
                    onClick = {
                        menuExpanded = false
                        onToggleFlag()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Delete", color = palette.destructiveText) },
                    onClick = {
                        menuExpanded = false
                        onDelete()
                    },
                )
            }
        }
    }
}

@Composable
private fun PriorityMarkText(
    priority: ReminderPriority,
    palette: OgRemindersPalette,
) {
    val mark = when (priority) {
        ReminderPriority.NONE -> return
        ReminderPriority.LOW -> "!" to palette.infoBlue
        ReminderPriority.MEDIUM -> "!!" to palette.warnAmber
        ReminderPriority.HIGH -> "!!!" to palette.destructiveText
    }
    Text(
        text = mark.first,
        color = mark.second,
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold,
    )
}

@Composable
private fun OgEmptyState(
    icon: ImageVector,
    title: String,
    palette: OgRemindersPalette,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 56.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(palette.secondary),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = palette.mutedForeground,
                modifier = Modifier.size(24.dp),
            )
        }
        Text(
            text = title,
            color = palette.mutedForeground,
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun CustomListFooterOptions(
    palette: OgRemindersPalette,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onCoverChanged: (Any, RemindersCover?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        horizontalArrangement = Arrangement.End,
    ) {
        Box {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(role = Role.Button) { expanded = true }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreHoriz,
                    contentDescription = null,
                    tint = palette.foreground,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "List options",
                    color = palette.foreground,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                containerColor = if (palette.isDark) Color(0xFF1A1A1A) else Color(0xFFFFFFFF),
            ) {
                TrackRemindersCover(RemindersCover.OWNER, onCoverChanged)
                DropdownMenuItem(
                    text = { Text("Rename list", color = palette.foreground) },
                    onClick = {
                        expanded = false
                        onRename()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Delete list", color = palette.destructiveText) },
                    onClick = {
                        expanded = false
                        onDelete()
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReminderEditorFullPage(
    draft: ReminderEditorDraft,
    subPage: ReminderEditorPage,
    original: ReminderItem?,
    lists: List<ReminderList>,
    palette: OgRemindersPalette,
    today: String,
    zone: ZoneId,
    onUpdateDraft: ((ReminderEditorDraft) -> ReminderEditorDraft) -> Unit,
    onSetEditorPage: (ReminderEditorPage) -> Unit,
    onSave: () -> Unit,
    onClose: () -> Unit,
    onDelete: (String) -> Unit,
    onControlPlaced: (String, LayoutCoordinates) -> Unit,
    onViewportPlaced: (LayoutCoordinates) -> Unit,
    onCoverChanged: (Any, RemindersCover?) -> Unit,
) {
    val context = LocalContext.current
    if (subPage != ReminderEditorPage.FORM) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.background)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            EditorTopBar(
                title = subPage.title,
                palette = palette,
                showSave = false,
                saveEnabled = false,
                onBack = { onSetEditorPage(ReminderEditorPage.FORM) },
                onSave = {},
                onControlPlaced = onControlPlaced,
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .onGloballyPositioned(onViewportPlaced)
                    .verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = DockClearanceBottom)
                    .selectableGroup(),
            ) {
                OgListGroup(palette = palette) {
                    subPage.choices(lists).forEachIndexed { index, choice ->
                        if (index > 0) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 18.dp),
                                thickness = 0.5.dp,
                                color = palette.border,
                            )
                        }
                        ChoiceOptionRow(
                            label = choice.label,
                            selected = choice.applyTo(draft) == draft,
                            palette = palette,
                            modifier = Modifier.onRemindersControlPlaced(choice.controlLabel, onControlPlaced),
                            onClick = {
                                onUpdateDraft(choice.applyTo)
                                onSetEditorPage(ReminderEditorPage.FORM)
                            },
                        )
                    }
                }
            }
        }
        return
    }

    val dated = draft.dueDate != null
    val timed = draft.dueMinute != null
    val canSave = draft.title.trim().isNotEmpty()
    val headerTitle = if (draft.editingItemId == null) "New reminder" else "Edit reminder"
    val selectedListName = lists.firstOrNull { it.id == draft.listId }?.name ?: "Reminders"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .statusBarsPadding()
            .windowInsetsPadding(rememberOwnerIme(draft.visit)),
    ) {
        EditorTopBar(
            title = headerTitle,
            palette = palette,
            showSave = true,
            saveEnabled = canSave,
            onBack = onClose,
            onSave = onSave,
            onControlPlaced = onControlPlaced,
        )
        draft.error?.let {
            Text(it, color = palette.destructiveText, modifier = Modifier.padding(horizontal = 16.dp))
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .onGloballyPositioned(onViewportPlaced)
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = DockClearanceBottom),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                color = palette.card,
                tonalElevation = 0.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OgInsetTextField(
                        value = draft.title,
                        onValueChange = { value -> onUpdateDraft { it.copy(title = value) } },
                        placeholder = REMINDERS_TITLE_LABEL,
                        palette = palette,
                        singleLine = true,
                        imeAction = ImeAction.Next,
                        onImeAction = {},
                        modifier = Modifier.onRemindersControlPlaced(REMINDERS_TITLE_LABEL, onControlPlaced),
                    )
                    OgInsetTextField(
                        value = draft.notes,
                        onValueChange = { value -> onUpdateDraft { it.copy(notes = value) } },
                        placeholder = REMINDERS_NOTES_LABEL,
                        palette = palette,
                        singleLine = false,
                        minHeight = 76.dp,
                        imeAction = ImeAction.Default,
                        onImeAction = {},
                        modifier = Modifier.onRemindersControlPlaced(REMINDERS_NOTES_LABEL, onControlPlaced),
                    )
                }
            }

            OgListGroup(palette = palette) {
                OgSwitchRow(
                    title = REMINDERS_DATE_LABEL,
                    onControlPlaced = onControlPlaced,
                    detail = null,
                    checked = dated,
                    palette = palette,
                    onCheckedChange = { on -> onUpdateDraft { it.withDate(on, today) } },
                )

                if (dated) {
                    val activeDate = draft.dueDate ?: today
                    val parsed = ReminderTimeMath.parseCivilDate(activeDate) ?: LocalDate.now(zone)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .clickable(role = Role.Button) {
                                    DatePickerDialog(
                                        context,
                                        { _, year, monthZero, day ->
                                            val picked = LocalDate.of(year, monthZero + 1, day).toString()
                                            onUpdateDraft { it.copy(dueDate = picked) }
                                        },
                                        parsed.year,
                                        parsed.monthValue - 1,
                                        parsed.dayOfMonth,
                                    ).showRemindersPicker(onCoverChanged)
                                },
                            shape = RoundedCornerShape(14.dp),
                            color = palette.accentSurface.copy(alpha = 0.65f),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = activeDate,
                                    color = palette.foreground,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Icon(
                                    imageVector = Icons.Rounded.CalendarToday,
                                    contentDescription = "Pick date",
                                    tint = palette.mutedForeground,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for ((label, date) in reminderDatePresets(today)) {
                                OgToggleChip(
                                    label = label,
                                    selected = activeDate == date,
                                    palette = palette,
                                    containerColor = palette.accentSurface,
                                    modifier = Modifier.onRemindersControlPlaced(label, onControlPlaced),
                                    onClick = { onUpdateDraft { it.copy(dueDate = date) } },
                                )
                            }
                        }
                    }
                }

                OgSwitchRow(
                    title = REMINDERS_TIME_LABEL,
                    onControlPlaced = onControlPlaced,
                    detail = if (dated && !timed) ReminderTimeMath.formatMinute(DEFAULT_MORNING_MINUTE) else null,
                    checked = timed,
                    palette = palette,
                    onCheckedChange = { on -> onUpdateDraft { it.withTime(on, today) } },
                )

                if (timed) {
                    val activeMinute = draft.dueMinute ?: DEFAULT_MORNING_MINUTE
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .clickable(role = Role.Button) {
                                    TimePickerDialog(
                                        context,
                                        { _, hourOfDay, minute ->
                                            onUpdateDraft { it.copy(dueMinute = hourOfDay * 60 + minute) }
                                        },
                                        activeMinute / 60,
                                        activeMinute % 60,
                                        false,
                                    ).showRemindersPicker(onCoverChanged)
                                },
                            shape = RoundedCornerShape(14.dp),
                            color = palette.accentSurface.copy(alpha = 0.65f),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = ReminderTimeMath.formatMinute(activeMinute),
                                    color = palette.foreground,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Icon(
                                    imageVector = Icons.Rounded.Schedule,
                                    contentDescription = "Pick time",
                                    tint = palette.mutedForeground,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for ((label, presetMin) in reminderTimePresets) {
                                OgToggleChip(
                                    label = label,
                                    modifier = Modifier.onRemindersControlPlaced(label, onControlPlaced),
                                    selected = activeMinute == presetMin,
                                    palette = palette,
                                    containerColor = palette.accentSurface,
                                    onClick = { onUpdateDraft { it.copy(dueMinute = presetMin) } },
                                )
                            }
                        }
                    }
                }

                if (dated) {
                    OgNavigationRow(
                        title = ReminderEditorPage.REPEAT.title,
                        value = draft.recurrence.ogLabel,
                        palette = palette,
                        onClick = { onSetEditorPage(ReminderEditorPage.REPEAT) },
                        onControlPlaced = onControlPlaced,
                    )
                    OgNavigationRow(
                        title = ReminderEditorPage.ALERT.title,
                        value = alertLabelFor(draft.alertMinutes),
                        palette = palette,
                        onClick = { onSetEditorPage(ReminderEditorPage.ALERT) },
                        onControlPlaced = onControlPlaced,
                    )
                }
            }

            OgListGroup(palette = palette) {
                OgNavigationRow(
                    title = ReminderEditorPage.LIST.title,
                    value = selectedListName,
                    palette = palette,
                    onClick = { onSetEditorPage(ReminderEditorPage.LIST) },
                    onControlPlaced = onControlPlaced,
                )
                OgNavigationRow(
                    title = ReminderEditorPage.PRIORITY.title,
                    value = draft.priority.label,
                    palette = palette,
                    onClick = { onSetEditorPage(ReminderEditorPage.PRIORITY) },
                    onControlPlaced = onControlPlaced,
                )
            }

            if (original != null && (original.history.isNotEmpty() || original.completedAtMs != null)) {
                val time = DateTimeFormatter.ofPattern("MMM d, yyyy HH:mm XXX").withZone(zone)
                Text("Completion history", color = palette.foreground, fontWeight = FontWeight.SemiBold)
                if (original.history.isEmpty()) original.completedAtMs?.let { at ->
                    Text("Completed ${time.format(Instant.ofEpochMilli(at))}", color = palette.foreground)
                }
                for (entry in original.history) {
                    Text(
                        text = buildString {
                            append("Due ${time.format(Instant.ofEpochMilli(entry.dueAtMs))}")
                            append("\nCompleted ${time.format(Instant.ofEpochMilli(entry.completedAtMs))}")
                            if (entry.skippedDates > 0) append("\nSkipped dates: ${entry.skippedDates}")
                        },
                        color = palette.foreground,
                    )
                }
            }

            if (draft.editingItemId != null) {
                Spacer(modifier = Modifier.height(4.dp))
                Button(
                    onClick = { onDelete(draft.editingItemId) },
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.destructiveRed,
                        contentColor = palette.onDestructive,
                    ),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = null,
                        modifier = Modifier.size(19.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Delete",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun EditorTopBar(
    title: String,
    palette: OgRemindersPalette,
    showSave: Boolean,
    saveEnabled: Boolean,
    onBack: () -> Unit,
    onSave: () -> Unit,
    onControlPlaced: (String, LayoutCoordinates) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .padding(start = 6.dp, end = 16.dp, top = 4.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier.onRemindersControlPlaced(REMINDERS_BACK_LABEL, onControlPlaced).size(44.dp),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                contentDescription = REMINDERS_BACK_LABEL,
                tint = palette.foreground,
                modifier = Modifier.size(28.dp),
            )
        }
        Spacer(modifier = Modifier.width(2.dp))
        Text(
            text = title,
            color = palette.foreground,
            fontFamily = FontFamily.Default,
            fontWeight = FontWeight.SemiBold,
            fontSize = 19.sp,
            lineHeight = 24.sp,
            letterSpacing = (-0.2).sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (showSave) {
            Button(
                onClick = onSave,
                enabled = saveEnabled,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.alphaBlue,
                    contentColor = palette.onAlphaBlue,
                    disabledContainerColor = palette.alphaBlue.copy(alpha = 0.45f),
                    disabledContentColor = palette.onAlphaBlue.copy(alpha = 0.9f),
                ),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 0.dp),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    text = "Save",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun OgInsetTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    palette: OgRemindersPalette,
    singleLine: Boolean,
    imeAction: ImeAction,
    onImeAction: () -> Unit,
    modifier: Modifier = Modifier,
    minHeight: androidx.compose.ui.unit.Dp = 48.dp,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = minHeight),
        shape = RoundedCornerShape(16.dp),
        color = palette.secondary,
        tonalElevation = 0.dp,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = if (singleLine) 12.dp else 13.dp),
            contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart,
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    color = palette.mutedForeground,
                    fontSize = 16.sp,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = singleLine,
                maxLines = if (singleLine) 1 else 6,
                textStyle = TextStyle(
                    color = palette.foreground,
                    fontSize = 16.sp,
                    lineHeight = 22.sp,
                ),
                cursorBrush = SolidColor(palette.alphaBlue),
                keyboardOptions = KeyboardOptions(imeAction = imeAction),
                keyboardActions = KeyboardActions(
                    onDone = { onImeAction() },
                    onNext = { onImeAction() },
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = placeholder },
            )
        }
    }
}

@Composable
private fun OgSwitchRow(
    title: String,
    onControlPlaced: (String, LayoutCoordinates) -> Unit,
    detail: String?,
    checked: Boolean,
    palette: OgRemindersPalette,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 58.dp)
            .onRemindersControlPlaced(title, onControlPlaced)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(start = 18.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = palette.foreground,
                fontSize = 16.sp,
                fontWeight = FontWeight.Normal,
            )
            if (!detail.isNullOrBlank()) {
                Text(
                    text = detail,
                    color = palette.mutedForeground,
                    fontSize = 13.sp,
                )
            }
        }
        OgPillSwitch(checked = checked, palette = palette)
    }
}

@Composable
private fun OgPillSwitch(checked: Boolean, palette: OgRemindersPalette) {
    val trackColor by animateColorAsState(
        targetValue = if (checked) palette.alphaBlue else palette.accentSurface,
        label = "ogSwitchTrack",
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 20.dp else 0.dp,
        label = "ogSwitchThumb",
    )
    Box(
        modifier = Modifier
            .size(width = 52.dp, height = 32.dp)
            .clip(CircleShape)
            .background(trackColor)
            .padding(3.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .offset { IntOffset(thumbOffset.roundToPx(), 0) }
                .size(26.dp)
                .clip(CircleShape)
                .background(Color.White),
        )
    }
}

@Composable
private fun OgNavigationRow(
    title: String,
    value: String,
    palette: OgRemindersPalette,
    onClick: () -> Unit,
    onControlPlaced: (String, LayoutCoordinates) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 58.dp)
            .semantics { contentDescription = title }
            .onRemindersControlPlaced(title, onControlPlaced)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = 18.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            color = palette.foreground,
            fontSize = 16.sp,
            fontWeight = FontWeight.Normal,
        )
        Text(
            text = value,
            modifier = Modifier.weight(1f).padding(start = 8.dp).wrapContentWidth(Alignment.End),
            color = palette.mutedForeground,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.width(6.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = palette.mutedForeground,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun ChoiceOptionRow(
    label: String,
    selected: Boolean,
    palette: OgRemindersPalette,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 58.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = palette.foreground,
            fontSize = 16.sp,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = palette.alphaBlue,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OgListEditorDialog(
    draft: ReminderListDraft,
    palette: OgRemindersPalette,
    onUpdate: ((ReminderListDraft) -> ReminderListDraft) -> Unit,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
    onControlPlaced: (String, LayoutCoordinates) -> Unit,
    onListRendered: (ReminderListDraft?, android.view.View?) -> Unit,
) {
    val creating = draft.editingListId == null
    val name = draft.name
    val color = draft.color
    val icon = draft.icon
    val trimmed = name.trim()
    val (previewBg, previewFg) = listColorBadge(color, isDefault = false, palette = palette)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val root = LocalView.current.rootView
        DisposableEffect(draft, root) {
            onListRendered(draft, root)
            onDispose { onListRendered(null, null) }
        }
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            shape = RoundedCornerShape(28.dp),
            color = if (palette.isDark) Color(0xFF141414) else Color(0xFFFFFFFF),
            border = BorderStroke(1.dp, palette.border),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (creating) REMINDERS_NEW_LIST_LABEL else "Edit list",
                        modifier = Modifier.onRemindersControlPlaced(REMINDERS_LIST_HEADING, onControlPlaced),
                        color = palette.foreground,
                        fontFamily = FontFamily.Default,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 19.sp,
                        letterSpacing = (-0.2).sp,
                    )
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.onRemindersControlPlaced(REMINDERS_CLOSE_LIST_LABEL, onControlPlaced).size(36.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = REMINDERS_CLOSE_LIST_LABEL,
                            tint = palette.mutedForeground,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(previewBg),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = listIconVector(icon),
                            contentDescription = null,
                            tint = previewFg,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Name",
                        color = palette.mutedForeground,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    OgInsetTextField(
                        value = name,
                        onValueChange = { value -> onUpdate { it.copy(name = value) } },
                        placeholder = REMINDERS_LIST_NAME_LABEL,
                        modifier = Modifier.onRemindersControlPlaced(REMINDERS_LIST_NAME_LABEL, onControlPlaced),
                        palette = palette,
                        singleLine = true,
                        imeAction = ImeAction.Done,
                        onImeAction = {
                            if (trimmed.isNotEmpty()) onSave()
                        },
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Color",
                        color = palette.mutedForeground,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    FlowRow(
                        modifier = Modifier.selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OG_LIST_COLORS.forEach { swatch ->
                            val (swatchBg, _) = listColorBadge(swatch, isDefault = false, palette = palette)
                            val selected = color == swatch
                            Box(
                                modifier = Modifier
                                    .size(42.dp)
                                    .clip(CircleShape)
                                    .then(
                                        if (selected) {
                                            Modifier.border(2.dp, palette.alphaBlue, CircleShape)
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .selectable(selected = selected, role = Role.RadioButton) {
                                        onUpdate { it.copy(color = swatch) }
                                    }
                                    .semantics { contentDescription = listColorLabel(swatch) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clip(CircleShape)
                                        .background(swatchBg),
                                )
                            }
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Icon",
                        color = palette.mutedForeground,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Column(
                        modifier = Modifier.selectableGroup(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for (rowIndex in OG_LIST_ICONS.indices step 4) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                for (col in 0 until 4) {
                                    val choice = OG_LIST_ICONS[rowIndex + col]
                                    val selected = icon == choice
                                    Surface(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(44.dp)
                                            .clip(CircleShape)
                                            .selectable(selected = selected, role = Role.RadioButton) {
                                                onUpdate { it.copy(icon = choice) }
                                            }
                                            .semantics { contentDescription = listIconLabel(choice) },
                                        shape = CircleShape,
                                        color = if (selected) palette.alphaBlue else palette.secondary,
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = listIconVector(choice),
                                                contentDescription = null,
                                                tint = if (selected) palette.onAlphaBlue else palette.foreground,
                                                modifier = Modifier.size(19.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = onDismiss,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.secondary,
                            contentColor = palette.foreground,
                        ),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Cancel", fontWeight = FontWeight.SemiBold)
                    }
                    Button(
                        onClick = onSave,
                        enabled = trimmed.isNotEmpty(),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.alphaBlue,
                            contentColor = palette.onAlphaBlue,
                            disabledContainerColor = palette.alphaBlue.copy(alpha = 0.45f),
                            disabledContentColor = palette.onAlphaBlue.copy(alpha = 0.85f),
                        ),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = if (creating) "Create list" else "Save list",
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OgDeleteListDialog(
    list: ReminderList,
    itemCount: Int,
    palette: OgRemindersPalette,
    onDismiss: () -> Unit,
    onConfirmDelete: (ListDeleteMode) -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            shape = RoundedCornerShape(28.dp),
            color = if (palette.isDark) Color(0xFF141414) else Color(0xFFFFFFFF),
            border = BorderStroke(1.dp, palette.border),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Delete \"${list.name}\"?",
                    color = palette.foreground,
                    fontFamily = FontFamily.Default,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 19.sp,
                    letterSpacing = (-0.2).sp,
                )
                if (itemCount > 0) {
                    Text(
                        text = "$itemCount ${if (itemCount == 1) "reminder" else "reminders"}",
                        color = palette.mutedForeground,
                        fontSize = 15.sp,
                    )
                }
                Column(
                    modifier = Modifier.padding(top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (itemCount > 0) {
                        Button(
                            onClick = { onConfirmDelete(ListDeleteMode.REASSIGN_TO_DEFAULT) },
                            shape = RoundedCornerShape(24.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = palette.secondary,
                                contentColor = palette.foreground,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) {
                            Text("Move reminders to Reminders", textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Button(
                        onClick = {
                            onConfirmDelete(
                                if (itemCount > 0) ListDeleteMode.CASCADE_ITEMS else ListDeleteMode.REASSIGN_TO_DEFAULT,
                            )
                        },
                        shape = RoundedCornerShape(24.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.destructiveRed,
                            contentColor = palette.onDestructive,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = if (itemCount > 0) "Delete list and reminders" else "Delete list",
                            textAlign = TextAlign.Center,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text("Cancel", color = palette.foreground, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OgConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    destructive: Boolean,
    palette: OgRemindersPalette,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            shape = RoundedCornerShape(28.dp),
            color = if (palette.isDark) Color(0xFF141414) else Color(0xFFFFFFFF),
            border = BorderStroke(1.dp, palette.border),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = title,
                    color = palette.foreground,
                    fontFamily = FontFamily.Default,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 19.sp,
                    letterSpacing = (-0.2).sp,
                )
                Text(
                    text = message,
                    color = palette.mutedForeground,
                    fontSize = 15.sp,
                )
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = onDismiss,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.secondary,
                            contentColor = palette.foreground,
                        ),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Cancel", fontWeight = FontWeight.SemiBold)
                    }
                    Button(
                        onClick = onConfirm,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (destructive) palette.destructiveRed else palette.alphaBlue,
                            contentColor = if (destructive) palette.onDestructive else palette.onAlphaBlue,
                        ),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(confirmLabel, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

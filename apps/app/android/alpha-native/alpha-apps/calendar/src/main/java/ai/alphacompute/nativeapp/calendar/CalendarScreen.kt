package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.nativeapp.common.ipc.CalendarCreateRequest
import ai.alphacompute.nativeapp.common.ipc.CalendarCreation
import ai.alphacompute.nativeapp.common.ui.ownerTextField
import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import ai.alphacompute.nativeapp.common.screen.screenPlacement
import ai.alphacompute.nativeapp.common.screen.showsGroup
import ai.alphacompute.nativeapp.common.screen.showsItem
import ai.alphacompute.nativeapp.common.ui.rememberOwnerIme
import ai.alphacompute.nativeui.theme.LocalAlphaDarkTheme
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Today
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.launch
import java.util.Locale

internal val CALENDAR_ASK_ALPHA_DOCK_CLEARANCE: Dp = 112.dp

internal fun formatCalendarEventCount(count: Int): String = when (count) {
    0 -> "No events"
    1 -> "1 event"
    else -> "$count events"
}

internal fun calendarDateLabel(date: LocalDate, today: LocalDate, hasEvents: Boolean): String =
    buildString {
        append(date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)))
        if (date == today) append(", today")
        if (hasEvents) append(", has events")
    }

private fun Modifier.calendarDay(
    date: LocalDate,
    today: LocalDate,
    isSelected: Boolean,
    onSelectDate: (LocalDate) -> Unit,
    hasEvents: Boolean = false,
    onShiftWeek: ((Int) -> Unit)? = null,
): Modifier = heightIn(min = 48.dp)
    .clickable(role = Role.Button) { onSelectDate(date) }
    .semantics {
        selected = isSelected
        contentDescription = calendarDateLabel(date, today, hasEvents)
        if (onShiftWeek != null) {
            customActions = listOf(
                CustomAccessibilityAction("Previous week") { onShiftWeek(-1); true },
                CustomAccessibilityAction("Next week") { onShiftWeek(1); true },
            )
        }
    }

private val WeekdayLabelsMondayFirst = listOf("M", "T", "W", "T", "F", "S", "S")
private val TimelineHourHeight = 68.dp
private val TimelineTopOffset = 16.dp
private val TimelineGutterWidth = 56.dp
private val TimelineLineStart = 64.dp
private val TimelineRightPadding = 16.dp
private val QuickDateDayFormatter = DateTimeFormatter.ofPattern("EEE", Locale.US)

private data class OgCalendarPalette(
    val isDark: Boolean,
    val canvas: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val divider: Color,
    val hairlineStrong: Color,
    val foreground: Color,
    val secondary: Color,
    val muted: Color,
    val alphaBlue: Color,
    val onAlphaBlue: Color,
    val pillActiveBg: Color,
    val pillActiveFg: Color,
    val pillInactiveBg: Color,
    val pillInactiveFg: Color,
    val stripeDefault: Color,
    val danger: Color,
)

private val OgDarkPalette = OgCalendarPalette(
    isDark = true,
    canvas = Color(0xFF000000),
    surface = Color(0xFF161616),
    surfaceElevated = Color(0xFF242424),
    divider = Color(0xFF222222),
    hairlineStrong = Color(0xFF333333),
    foreground = Color(0xFFFFFFFF),
    secondary = Color(0xFFB5B5B5),
    muted = Color(0xFF888888),
    alphaBlue = Color(0xFF0000FF),
    onAlphaBlue = Color(0xFFFFFFFF),
    pillActiveBg = Color(0xFFFFFFFF),
    pillActiveFg = Color(0xFF000000),
    pillInactiveBg = Color(0xFF161616),
    pillInactiveFg = Color(0xFF9A9A9A),
    stripeDefault = Color(0xFFFFFFFF),
    danger = Color(0xFFFF5A52),
)

private val OgLightPalette = OgCalendarPalette(
    isDark = false,
    canvas = Color(0xFFFFFFFF),
    surface = Color(0xFFF3F3F3),
    surfaceElevated = Color(0xFFFFFFFF),
    divider = Color(0xFFEBEBEB),
    hairlineStrong = Color(0xFFD8D8D8),
    foreground = Color(0xFF000000),
    secondary = Color(0xFF3F3F3F),
    muted = Color(0xFF6B6B6B),
    alphaBlue = Color(0xFF0000FF),
    onAlphaBlue = Color(0xFFFFFFFF),
    pillActiveBg = Color(0xFF000000),
    pillActiveFg = Color(0xFFFFFFFF),
    pillInactiveBg = Color(0xFFF3F3F3),
    pillInactiveFg = Color(0xFF555555),
    stripeDefault = Color(0xFF000000),
    danger = Color(0xFFC5221F),
)

@Composable
private fun rememberOgCalendarPalette(): OgCalendarPalette {
    val isDark = LocalAlphaDarkTheme.current ?: isSystemInDarkTheme()
    return if (isDark) OgDarkPalette else OgLightPalette
}

internal fun shouldCalendarHomeConsumeBack(searchOpen: Boolean): Boolean = searchOpen

typealias CalendarRowPlacement = (Int, CalendarEvent, LayoutCoordinates, () -> Boolean) -> Unit
typealias CalendarDraftPlacement = (CalendarDraftControl, LayoutCoordinates, () -> Boolean) -> Unit

@Composable
fun CalendarScreen(
    uiState: CalendarUiState,
    nowMinutes: Int,
    onSelectViewMode: (CalendarViewMode) -> Unit,
    onSelectDate: (LocalDate) -> Unit,
    onJumpToToday: () -> Unit,
    onOpenMonthPicker: () -> Unit,
    onClosePanel: () -> Unit,
    onOpenSearch: () -> Unit,
    onEditSearch: (String) -> Unit,
    onChooseMonthDay: (LocalDate) -> Unit,
    navigation: ScreenPlacements<CalendarPanel>,
    onShiftMonth: (Int) -> Unit,
    onSyncNow: () -> Unit,
    onOpenEvent: (String) -> Unit,
    onOpenReminder: (CalendarReminder) -> Unit,
    onCloseReminder: () -> Unit,
    onSnooze: (() -> Unit)?,
    onStartChange: (() -> Unit)?,
    onReviewTime: (Long?) -> Unit,
    onCancelChange: () -> Unit,
    onSubmitChange: () -> Unit,
    onStartReopen: (() -> Unit)?,
    onCancelReopen: () -> Unit,
    onConfirmReopen: () -> Unit,
    onCloseEventDetail: () -> Unit,
    onNewEvent: () -> Unit,
    creationLabel: String?,
    onStartCreation: () -> Unit,
    onNewEventAtHour: (LocalDate, Int) -> Unit,
    onEditEvent: (String) -> Unit,
    onDraftFieldChange: (Long, CalendarDraftField, String) -> Unit,
    onDraftAllDayChange: (Long, Boolean) -> Unit,
    onDraftShiftDate: (Long, Long) -> Unit,
    onDraftTimeStep: (Long, CalendarTimeStep) -> Unit,
    onDraftSelectCalendar: (Long, CalendarAccount) -> Unit,
    onCloseDraft: (Long) -> Unit,
    onSaveDraft: (Long) -> Unit,
    onRequestDelete: (String) -> Unit,
    onCancelDelete: () -> Unit,
    onConfirmDelete: (CalendarDeletionReview, CalendarDeleteScope) -> Unit,
    onRequestPermissions: () -> Unit,
    onDismissStatusBanner: () -> Unit,
    onDraftControlPlaced: CalendarDraftPlacement,
    onDraftViewportPlaced: (LayoutCoordinates) -> Unit,
    onEventRowPlaced: CalendarRowPlacement,
    onEventDetailPlaced: (LayoutCoordinates) -> Unit,
    onScreenRendered: (Boolean) -> Unit,
    onJoinMeeting: (String) -> Unit = {},
) {
    val palette = rememberOgCalendarPalette()
    val today = uiState.today
    val zone = ZoneId.systemDefault()
    val draft = uiState.draft
    val selectedEvent = uiState.selectedEvent
    val pendingDelete = uiState.pendingDeletion?.takeIf { it.event == selectedEvent }

    uiState.changing?.let { review ->
        SideEffect { onScreenRendered(false) }
        if (onStartChange != null && review.item === uiState.selectedReminder) {
            ReminderChangePage(palette, review, onReviewTime, onCancelChange, onSubmitChange)
        }
        return
    }

    uiState.reopening?.let { review ->
        SideEffect { onScreenRendered(false) }
        if (onStartReopen != null && review.item === uiState.selectedReminder) {
            CalendarReopenPage(palette, review, onCancelReopen, onConfirmReopen)
        }
        return
    }

    if (draft?.approvalPending == true) {
        SideEffect { onScreenRendered(false) }
        val done = { onCloseDraft(draft.visit) }
        Box(modifier = Modifier.fillMaxSize().background(palette.canvas)) {
            AlertDialog(
                onDismissRequest = done,
                containerColor = palette.surface,
                titleContentColor = palette.foreground,
                textContentColor = palette.secondary,
                title = { Text("Approval requested") },
                text = { Text("Review this change in Alpha, then refresh Calendar to see the outcome.") },
                confirmButton = { TextButton(onClick = done) { Text(CLOSE_CALENDAR_APPROVAL_LABEL) } },
            )
        }
        return
    }

    if (draft != null) {
        CalendarFormPage(
            palette = palette,
            draft = draft,
            today = today,
            zone = zone,
            writableCalendars = uiState.writableCalendars,
            onFieldChange = { field, value -> onDraftFieldChange(draft.visit, field, value) },
            onAllDayChange = { onDraftAllDayChange(draft.visit, it) },
            onSelectDate = { target ->
                val delta = ChronoUnit.DAYS.between(draft.startDate, target)
                if (delta != 0L) onDraftShiftDate(draft.visit, delta)
            },
            onTimeStep = { onDraftTimeStep(draft.visit, it) },
            onSelectCalendar = { onDraftSelectCalendar(draft.visit, it) },
            onClose = { onCloseDraft(draft.visit) },
            onSave = { onSaveDraft(draft.visit) },
            onControlPlaced = onDraftControlPlaced,
            onViewportPlaced = onDraftViewportPlaced,
        )
        SideEffect { onScreenRendered(true) }
        return
    }

    if (selectedEvent != null) {
        CalendarEventPage(
            palette = palette,
            event = selectedEvent,
            statusBanner = uiState.statusBanner,
            navigation = navigation,
            panel = uiState.panel,
            onDismissStatus = onDismissStatusBanner,
            zone = zone,
            onBack = onCloseEventDetail,
            onDetailPlaced = onEventDetailPlaced,
            onEdit = { onEditEvent(selectedEvent.id) },
            onRequestDelete = { onRequestDelete(selectedEvent.id) },
            onJoinMeeting = onJoinMeeting,
        )
        if (pendingDelete != null) {
            DeleteEventDialog(
                palette = palette,
                review = pendingDelete,
                onDismiss = onCancelDelete,
                onConfirm = { onConfirmDelete(pendingDelete, it) },
            )
        }
        SideEffect { onScreenRendered(true) }
        return
    }

    uiState.selectedReminder?.let { reminder ->
        CalendarReminderPage(
            palette, reminder, zone, today, nowMinutes,
            uiState.statusBanner, onDismissStatusBanner, onStartReopen, onStartChange,
            uiState.snoozeLabel, uiState.snoozing != null, onSnooze, navigation, onCloseReminder,
        )
        SideEffect { onScreenRendered(true) }
        return
    }

    val monthPanelOpen = uiState.panel == CalendarPanel.Month
    val search = uiState.panel as? CalendarPanel.Search
    val searchOpen = search != null
    val searchQuery = search?.query.orEmpty()
    val monthVisibility = remember { MutableTransitionState(monthPanelOpen) }
    val searchVisibility = remember { MutableTransitionState(searchOpen) }
    monthVisibility.targetState = monthPanelOpen
    searchVisibility.targetState = searchOpen
    val panelsSettled = monthVisibility.isIdle && searchVisibility.isIdle
    BackHandler(enabled = shouldCalendarHomeConsumeBack(searchOpen) || monthPanelOpen, onBack = onClosePanel)

    val activeView = if (uiState.viewMode == CalendarViewMode.AGENDA) {
        CalendarViewMode.AGENDA
    } else {
        CalendarViewMode.DAY
    }

    val eventDatesInMonth = remember(uiState.events, uiState.reminders, uiState.visibleMonth, zone) {
        CalendarDateMath.datesWithEventsInMonth(uiState.events, uiState.visibleMonth, zone) +
            uiState.reminders.map { it.dueDate }
    }
    val selectedDayEvents = remember(uiState.events, uiState.selectedDate, zone) {
        CalendarDateMath.eventsOnDate(uiState.events, uiState.selectedDate, zone)
    }
    val searchResults = remember(uiState.events, uiState.reminders, searchQuery, zone) {
        uiState.searchEntries(searchQuery, zone)
    }
    val open: (CalendarEntry) -> Unit = { row ->
        when (row) {
            is CalendarEvent -> onOpenEvent(row.id)
            is CalendarReminder -> onOpenReminder(row)
        }
    }

    Scaffold(
        containerColor = palette.canvas,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.canvas)
                .padding(innerPadding)
                .statusBarsPadding(),
        ) {
            OgCalendarHeader(
                palette = palette,
                visibleMonth = uiState.visibleMonth,
                selectedDate = uiState.selectedDate,
                today = today,
                monthPanelOpen = monthPanelOpen,
                onToggleMonthPanel = if (monthPanelOpen) onClosePanel else onOpenMonthPicker,
                onJumpToToday = onJumpToToday,
                onNewEvent = onNewEvent,
            )

            if (creationLabel != null && uiState.panel == CalendarPanel.Closed) {
                TextButton(onClick = onStartCreation, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(creationLabel, color = palette.alphaBlue)
                }
            }
            AnimatedVisibility(
                visibleState = searchVisibility,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                OgSearchBar(
                    palette = palette,
                    query = searchQuery,
                    onQueryChange = onEditSearch,
                    onClose = onClosePanel,
                )
            }

            AnimatedVisibility(
                visibleState = monthVisibility,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                OgCalendarMonthPanel(
                    palette = palette,
                    visibleMonth = uiState.visibleMonth,
                    selectedDate = uiState.selectedDate,
                    today = today,
                    activeView = activeView,
                    eventDates = eventDatesInMonth,
                    isSyncing = uiState.syncStatus.isSyncing,
                    onSelectView = onSelectViewMode,
                    onJumpToToday = onJumpToToday,
                    onOpenSearch = onOpenSearch,
                    onSyncNow = onSyncNow,
                    onPrevMonth = { onShiftMonth(-1) },
                    onNextMonth = { onShiftMonth(1) },
                    onSelectDate = onChooseMonthDay,
                    navigation = navigation,
                )
            }

            val readNotice = uiState.syncStatus.readNotice
            if (readNotice != null && !uiState.syncStatus.isSyncing) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(text = readNotice, color = palette.foreground, modifier = Modifier.weight(1f))
                    TextButton(
                        onClick = onSyncNow,
                        modifier = if (uiState.panel == CalendarPanel.Closed && activeView == CalendarViewMode.DAY) {
                            Modifier.screenPlacement(navigation, CalendarPanel.Closed, RETRY_CALENDAR_LABEL)
                        } else Modifier,
                    ) { Text(RETRY_CALENDAR_LABEL) }
                }
            }

            uiState.statusBanner?.let { message ->
                OgCalendarStatusPill(
                    palette = palette,
                    message = message,
                    navigation = navigation,
                    panel = uiState.panel,
                    onDismiss = onDismissStatusBanner,
                )
            }

            if (!uiState.permissions.readCalendar && uiState.events.isEmpty() && uiState.reminders.isEmpty() && !searchOpen) {
                OgCalendarPermissionPill(
                    palette = palette,
                    onGrant = onRequestPermissions,
                )
            }

            if (searchOpen) {
                OgCalendarSearchResults(
                    palette = palette,
                    query = searchQuery,
                    results = searchResults,
                    readNotice = uiState.emptyNotice,
                    zone = zone,
                    onOpen = open,
                    onRowPlaced = onEventRowPlaced,
                )
            } else {
                if (activeView == CalendarViewMode.DAY && !monthPanelOpen) {
                    OgCalendarWeekStrip(
                        palette = palette,
                        navigation = navigation,
                        selectedDate = uiState.selectedDate,
                        today = today,
                        eventDates = eventDatesInMonth,
                        onSelectDate = onSelectDate,
                        onShiftWeek = { deltaWeeks ->
                            onSelectDate(uiState.selectedDate.plusWeeks(deltaWeeks.toLong()))
                        },
                    )
                    HorizontalDivider(color = palette.divider, thickness = 0.5.dp)
                }

                when (activeView) {
                    CalendarViewMode.DAY, CalendarViewMode.MONTH -> OgCalendarTimelineView(
                        palette = palette,
                        navigation = navigation,
                        nowMinutes = nowMinutes,
                        selectedDate = uiState.selectedDate,
                        today = today,
                        events = selectedDayEvents,
                        reminders = uiState.reminders,
                        readNotice = uiState.emptyNotice,
                        zone = zone,
                        onOpen = open,
                        onRowPlaced = onEventRowPlaced.takeUnless { monthPanelOpen },
                        onTapEmptyHour = { hour -> onNewEventAtHour(uiState.selectedDate, hour) },
                    )
                    CalendarViewMode.AGENDA -> OgCalendarScheduleView(
                        palette = palette,
                        selectedDate = uiState.selectedDate,
                        today = today,
                        events = uiState.events,
                        reminders = uiState.reminders,
                        readNotice = uiState.scheduleNotice,
                        zone = zone,
                        onOpen = open,
                        onSwitchToDay = { onSelectViewMode(CalendarViewMode.DAY) },
                        navigation = navigation.takeUnless { monthPanelOpen },
                        onRowPlaced = onEventRowPlaced.takeUnless { monthPanelOpen },
                    )
                }
            }
        }
    }
    SideEffect { onScreenRendered(panelsSettled) }
}

@Composable
private fun OgCalendarHeader(
    palette: OgCalendarPalette,
    visibleMonth: YearMonth,
    selectedDate: LocalDate,
    today: LocalDate,
    monthPanelOpen: Boolean,
    onToggleMonthPanel: () -> Unit,
    onJumpToToday: () -> Unit,
    onNewEvent: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onToggleMonthPanel,
                )
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = CalendarDateMath.monthHeaderLabel(visibleMonth, today),
                fontFamily = FontFamily.Default,
                fontWeight = FontWeight.SemiBold,
                fontSize = 20.sp,
                lineHeight = 26.sp,
                letterSpacing = (-0.25).sp,
                color = palette.foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = if (monthPanelOpen) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
                contentDescription = if (monthPanelOpen) CLOSE_MONTH_PICKER_LABEL else OPEN_MONTH_PICKER_LABEL,
                tint = palette.secondary,
                modifier = Modifier
                    .size(22.dp)
                    .offset(y = 3.dp),
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!monthPanelOpen && selectedDate != today) {
                IconButton(
                    onClick = onJumpToToday,
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Today,
                        contentDescription = TODAY_LABEL,
                        tint = palette.foreground,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            if (!monthPanelOpen) {
                IconButton(
                    onClick = onNewEvent,
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = NEW_EVENT_LABEL,
                        tint = palette.foreground,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun OgCalendarPill(
    palette: OgCalendarPalette,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) palette.pillActiveBg else palette.pillInactiveBg)
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = if (selected) palette.pillActiveFg else palette.pillInactiveFg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun OgSearchBar(
    palette: OgCalendarPalette,
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(palette.surface)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Outlined.Search,
            contentDescription = null,
            tint = palette.muted,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(10.dp))
        Box(modifier = Modifier.weight(1f)) {
            if (query.isEmpty()) {
                Text(
                    text = SEARCH_EVENTS_LABEL,
                    fontSize = 15.sp,
                    color = palette.muted,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                cursorBrush = SolidColor(palette.alphaBlue),
                textStyle = TextStyle(
                    color = palette.foreground,
                    fontSize = 15.sp,
                    fontFamily = FontFamily.SansSerif,
                ),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = SEARCH_EVENTS_LABEL },
            )
        }
        IconButton(
            onClick = onClose,
            modifier = Modifier.size(28.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Close,
                contentDescription = CLOSE_SEARCH_LABEL,
                tint = palette.muted,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun OgCalendarStatusPill(
    palette: OgCalendarPalette,
    message: String,
    navigation: ScreenPlacements<CalendarPanel>,
    panel: CalendarPanel,
    onDismiss: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(palette.surface)
            .padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = message,
            fontSize = 14.sp,
            color = palette.foreground,
            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
        )
        IconButton(
            onClick = onDismiss,
            modifier = Modifier.screenPlacement(navigation, panel, DISMISS_CALENDAR_STATUS_LABEL).size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Close,
                contentDescription = DISMISS_CALENDAR_STATUS_LABEL,
                tint = palette.foreground,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun OgCalendarPermissionPill(
    palette: OgCalendarPalette,
    onGrant: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(palette.surface)
            .padding(start = 18.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Calendar access",
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = palette.foreground,
            )
            Text(
                text = "Allow access to view your events.",
                fontSize = 13.sp,
                color = palette.muted,
            )
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(palette.alphaBlue)
                .clickable(onClick = onGrant)
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(
                text = "Allow",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = palette.onAlphaBlue,
            )
        }
    }
}

@Composable
private fun OgCalendarMonthPanel(
    palette: OgCalendarPalette,
    visibleMonth: YearMonth,
    selectedDate: LocalDate,
    today: LocalDate,
    activeView: CalendarViewMode,
    eventDates: Set<LocalDate>,
    isSyncing: Boolean,
    onSelectView: (CalendarViewMode) -> Unit,
    onJumpToToday: () -> Unit,
    onOpenSearch: () -> Unit,
    onSyncNow: () -> Unit,
    onPrevMonth: () -> Unit,
    onNextMonth: () -> Unit,
    onSelectDate: (LocalDate) -> Unit,
    navigation: ScreenPlacements<CalendarPanel>,
) {
    val grid = remember(visibleMonth) { CalendarDateMath.buildMonthGridMondayFirst(visibleMonth) }
    val weeks = remember(grid, visibleMonth) {
        val rows = grid.chunked(7)
        if (rows.size == 6 && rows.last().all { YearMonth.from(it) != visibleMonth }) {
            rows.dropLast(1)
        } else {
            rows
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.canvas),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OgCalendarPill(
                    palette = palette,
                    label = CalendarViewMode.DAY.label,
                    selected = activeView == CalendarViewMode.DAY,
                    onClick = { onSelectView(CalendarViewMode.DAY) },
                )
                OgCalendarPill(
                    palette = palette,
                    label = CalendarViewMode.AGENDA.label,
                    selected = activeView == CalendarViewMode.AGENDA,
                    onClick = { onSelectView(CalendarViewMode.AGENDA) },
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Box(
                    modifier = Modifier
                        .height(32.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(palette.pillInactiveBg)
                        .clickable(onClick = onJumpToToday)
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = TODAY_LABEL,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.foreground,
                    )
                }
                IconButton(
                    onClick = onOpenSearch,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Search,
                        contentDescription = SEARCH_EVENTS_LABEL,
                        tint = palette.secondary,
                        modifier = Modifier.size(19.dp),
                    )
                }
                IconButton(
                    onClick = onSyncNow,
                    enabled = !isSyncing,
                    modifier = if (isSyncing) Modifier.size(36.dp) else Modifier.size(36.dp)
                        .screenPlacement(navigation, CalendarPanel.Month, REFRESH_CALENDAR_LABEL),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = REFRESH_CALENDAR_LABEL,
                        tint = if (isSyncing) palette.foreground else palette.secondary,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            IconButton(
                onClick = onPrevMonth,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowLeft,
                    contentDescription = PREV_PERIOD_LABEL,
                    tint = palette.secondary,
                    modifier = Modifier.size(20.dp),
                )
            }
            Text(
                text = CalendarDateMath.monthTitle(visibleMonth),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = palette.secondary,
            )
            IconButton(
                onClick = onNextMonth,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                    contentDescription = NEXT_PERIOD_LABEL,
                    tint = palette.secondary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            WeekdayLabelsMondayFirst.forEach { label ->
                Text(
                    text = label,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.muted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            weeks.forEach { week ->
                Row(modifier = Modifier.fillMaxWidth()) {
                    week.forEach { date ->
                        val inMonth = YearMonth.from(date) == visibleMonth
                        val isSelected = date == selectedDate
                        val isToday = date == today
                        val hasEvents = date in eventDates
                        val placement = if (inMonth && !isSelected && CalendarDateMath.supports(date)) {
                            Modifier.screenPlacement(navigation, CalendarPanel.Month, date.toString())
                        } else Modifier

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .then(placement)
                                .clip(RoundedCornerShape(10.dp))
                                .calendarDay(date, today, isSelected, onSelectDate, hasEvents)
                                .padding(vertical = 3.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(if (isSelected) palette.alphaBlue else Color.Transparent)
                                    .then(
                                        if (isToday && !isSelected) {
                                            Modifier.border(1.5.dp, palette.foreground, CircleShape)
                                        } else {
                                            Modifier
                                        },
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = date.dayOfMonth.toString(),
                                    fontSize = 14.sp,
                                    fontWeight = if (isSelected || isToday) FontWeight.SemiBold else FontWeight.Normal,
                                    color = when {
                                        isSelected -> palette.onAlphaBlue
                                        !inMonth -> palette.muted.copy(alpha = 0.4f)
                                        else -> palette.foreground
                                    },
                                )
                            }
                            Spacer(Modifier.height(2.dp))
                            Box(
                                modifier = Modifier.height(4.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (hasEvents) {
                                    Box(
                                        modifier = Modifier
                                            .size(4.dp)
                                            .clip(CircleShape)
                                            .background(if (isSelected) palette.alphaBlue else palette.muted),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        HorizontalDivider(color = palette.divider, thickness = 0.5.dp)
    }
}

internal fun weekSwipeDate(selected: LocalDate, dragPx: Float, direction: LayoutDirection): LocalDate? {
    val towardStart = if (direction == LayoutDirection.Rtl) dragPx else -dragPx
    return when {
        towardStart > 60f -> selected.plusWeeks(1)
        towardStart < -60f -> selected.minusWeeks(1)
        else -> null
    }
}

@Composable
private fun OgCalendarWeekStrip(
    palette: OgCalendarPalette,
    navigation: ScreenPlacements<CalendarPanel>,
    selectedDate: LocalDate,
    today: LocalDate,
    eventDates: Set<LocalDate>,
    onSelectDate: (LocalDate) -> Unit,
    onShiftWeek: (Int) -> Unit,
) {
    val weekDays = remember(selectedDate) { CalendarDateMath.buildWeekDays(selectedDate) }
    val direction = LocalLayoutDirection.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pointerInput(selectedDate, direction) {
                var dragAccumulated = 0f
                detectHorizontalDragGestures(
                    onDragStart = { dragAccumulated = 0f },
                    onHorizontalDrag = { _, dragAmount ->
                        dragAccumulated += dragAmount
                    },
                    onDragEnd = {
                        weekSwipeDate(selectedDate, dragAccumulated, direction)?.let(onSelectDate)
                    },
                )
            }
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        weekDays.forEachIndexed { index, date ->
            val isSelected = date == selectedDate
            val isToday = date == today
            val hasEvents = date in eventDates

            Column(
                modifier = Modifier
                    .weight(1f)
                    .screenPlacement(navigation, CalendarPanel.Closed, date.toString())
                    .calendarDay(date, today, isSelected, onSelectDate, hasEvents, onShiftWeek),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = WeekdayLabelsMondayFirst[index],
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.muted,
                )
                Spacer(Modifier.height(8.dp))
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(if (isSelected) palette.alphaBlue else Color.Transparent)
                        .then(
                            if (isToday && !isSelected) {
                                Modifier.border(1.5.dp, palette.foreground, CircleShape)
                            } else {
                                Modifier
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = date.dayOfMonth.toString(),
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isSelected) palette.onAlphaBlue else palette.foreground,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Box(
                    modifier = Modifier.height(5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (hasEvents) {
                        Box(
                            modifier = Modifier
                                .size(4.dp)
                                .clip(CircleShape)
                                .background(if (isSelected) palette.alphaBlue else palette.muted),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OgCalendarTimelineView(
    readNotice: String?,
    palette: OgCalendarPalette,
    navigation: ScreenPlacements<CalendarPanel>,
    nowMinutes: Int,
    selectedDate: LocalDate,
    today: LocalDate,
    events: List<CalendarEvent>,
    reminders: List<CalendarReminder>,
    zone: ZoneId,
    onOpen: (CalendarEntry) -> Unit,
    onTapEmptyHour: (Int) -> Unit,
    onRowPlaced: CalendarRowPlacement? = null,
) {
    val allDayEvents = remember(events) { events.filter { it.isAllDay } }
    val blocks = remember(events, reminders, selectedDate, zone) {
        CalendarTimelineLayout.assignLanes(events, selectedDate, zone, reminders)
    }

    val lanes = blocks.maxOfOrNull { it.laneCount } ?: 1
    if (lanes > 6) {
        val entries = remember(allDayEvents, blocks) { allDayEvents + blocks.map { it.event } }
        CalendarEntryList(palette, entries, zone, onOpen, onRowPlaced)
        return
    }
    val scrollState = rememberScrollState()
    val density = LocalDensity.current
    val initialScrollHour = remember(selectedDate, blocks, today, nowMinutes) {
        val earliestEventHour = blocks.minOfOrNull { it.startHours.toInt() }
        when {
            selectedDate == today -> {
                val nowHour = nowMinutes / 60
                val preferred = when {
                    nowHour in 7..18 -> 7
                    nowHour < 7 -> (nowHour - 1).coerceAtLeast(0)
                    else -> (nowHour - 8).coerceAtLeast(7)
                }
                if (earliestEventHour != null && earliestEventHour < preferred) {
                    (earliestEventHour - 1).coerceAtLeast(0)
                } else {
                    preferred
                }
            }
            earliestEventHour != null -> (earliestEventHour - 1).coerceIn(0, 17)
            else -> 7
        }
    }

    LaunchedEffect(selectedDate, initialScrollHour) {
        val targetPx = with(density) { (TimelineHourHeight * initialScrollHour).roundToPx() }
        scrollState.scrollTo(targetPx)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (allDayEvents.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 104.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                allDayEvents.forEachIndexed { index, ev ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.surface)
                            .calendarEventRow(index + 1, ev, onRowPlaced)
                            .clickable { onOpen(ev) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .height(18.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(eventAccentColor(palette, ev)),
                        )
                        Text(
                            text = ev.title,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.foreground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "All day",
                            fontSize = 12.sp,
                            color = palette.muted,
                        )
                    }
                }
            }
            HorizontalDivider(color = palette.divider, thickness = 0.5.dp)
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .navigationBarsPadding(),
        ) {
            TimelineTrack(selectedDate, lanes) { trackWidth, moving ->

                for ((hour, label) in calendarHourLabels.withIndex()) {
                    val rowTop = TimelineTopOffset + TimelineHourHeight * hour
                    val time = CalendarDateMath.formatTimelineHour(hour)
                    val settled = { onRowPlaced != null && !scrollState.isScrollInProgress && !moving() }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .offset(y = rowTop)
                            .height(TimelineHourHeight)
                            .screenPlacement(navigation, CalendarPanel.Closed, label, settled)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { onTapEmptyHour(hour) },
                            ),
                    ) {
                        HorizontalDivider(
                            color = palette.divider,
                            thickness = 0.5.dp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = TimelineLineStart, end = TimelineRightPadding),
                        )
                    }

                    Text(
                        text = time,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Normal,
                        color = palette.muted,
                        textAlign = TextAlign.End,
                        modifier = Modifier
                            .offset(x = 0.dp, y = rowTop - 8.dp)
                            .width(TimelineGutterWidth)
                            .screenPlacement(navigation, CalendarPanel.Closed, time, settled)
                            .padding(end = 6.dp),
                    )
                }

                if (blocks.isEmpty() && allDayEvents.isEmpty()) {
                    val emptyTop = TimelineTopOffset + TimelineHourHeight * (initialScrollHour + 2.15f)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .offset(y = emptyTop)
                            .padding(horizontal = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CalendarToday,
                            contentDescription = null,
                            tint = palette.muted,
                            modifier = Modifier.size(26.dp),
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = readNotice ?: if (selectedDate == today) "Nothing scheduled today" else "Nothing scheduled",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Normal,
                            color = palette.muted,
                        )
                    }
                } else {
                    blocks.forEachIndexed { index, block ->
                        val topDp = TimelineTopOffset + TimelineHourHeight * block.startHours
                        val heightDp = (TimelineHourHeight * block.durationHours).coerceAtLeast(56.dp)
                        val laneGap = 6.dp
                        val laneWidth = (trackWidth - laneGap * (block.laneCount - 1)) / block.laneCount
                        val laneStart = TimelineLineStart + (laneWidth + laneGap) * block.lane

                        OgTimelineEventCard(
                            palette = palette,
                            event = block.event,
                            zone = zone,
                            onClick = { onOpen(block.event) },
                            modifier = Modifier
                                .offset(x = laneStart, y = topDp)
                                .width(laneWidth)
                                .height(heightDp)
                                .calendarEventRow(allDayEvents.size + index + 1, block.event, onRowPlaced) {
                                    !moving() && !scrollState.isScrollInProgress
                                },
                        )
                    }
                }

                if (selectedDate == today) {
                    val nowTop = TimelineTopOffset + TimelineHourHeight * (nowMinutes / 60f)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .offset(y = nowTop - 5.dp)
                            .height(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .offset(x = TimelineLineStart - 5.dp)
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(palette.alphaBlue),
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = TimelineLineStart, end = TimelineRightPadding)
                                .align(Alignment.CenterStart)
                                .height(2.dp)
                                .background(palette.alphaBlue),
                        )
                    }
                }
            }

            Spacer(Modifier.height(CALENDAR_ASK_ALPHA_DOCK_CLEARANCE))
        }
    }
}

@Composable
private fun TimelineTrack(
    date: LocalDate,
    lanes: Int,
    content: @Composable (Dp, () -> Boolean) -> Unit,
) {
    val horizontal = rememberScrollState()
    LaunchedEffect(date) { horizontal.scrollTo(0) }
    BoxWithConstraints(modifier = Modifier.fillMaxWidth().height(TimelineTopOffset + TimelineHourHeight * 24 + 56.dp)) {
        val padding = TimelineLineStart + TimelineRightPadding
        val trackWidth = (maxWidth - padding).coerceAtLeast(150.dp * lanes)
        Box(modifier = Modifier.horizontalScroll(horizontal).width(trackWidth + padding).fillMaxHeight()) {
            content(trackWidth) { horizontal.isScrollInProgress }
        }
    }
}

@Composable
private fun OgTimelineEventCard(
    palette: OgCalendarPalette,
    event: CalendarEntry,
    zone: ZoneId,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val subtitle = when (event) {
        is CalendarEvent -> event.location.ifBlank { event.description.ifBlank { event.calendarName } }
        is CalendarReminder -> if (event.completedAtMs == null) "Reminder" else "Completed reminder"
    }

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(palette.surface)
            .clickable(onClick = onClick)
            .padding(start = 10.dp, end = 14.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(2.dp))
                .background(eventAccentColor(palette, event)),
        )
        Spacer(Modifier.width(12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = event.title,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Normal,
                    color = palette.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = CalendarDateMath.formatCompactTime(event.start(zone), zone),
            fontSize = 13.sp,
            fontWeight = FontWeight.Normal,
            color = palette.muted,
        )
    }
}

@Composable
private fun OgCalendarScheduleView(
    readNotice: String?,
    palette: OgCalendarPalette,
    selectedDate: LocalDate,
    today: LocalDate,
    events: List<CalendarEvent>,
    reminders: List<CalendarReminder>,
    zone: ZoneId,
    onOpen: (CalendarEntry) -> Unit,
    onSwitchToDay: () -> Unit,
    navigation: ScreenPlacements<CalendarPanel>?,
    onRowPlaced: CalendarRowPlacement?,
) {
    val grouped = remember(events, reminders, selectedDate, zone) {
        CalendarDateMath.schedule(events, reminders, selectedDate, zone)
    }
    val groupOffsets = remember(grouped) {
        grouped.runningFold(0) { offset, (_, events) -> offset + events.size }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Schedule through ${CalendarDateMath.shortDate(CalendarDateMath.scheduleLast(selectedDate))}",
                modifier = Modifier.weight(1f),
                fontSize = 13.sp,
                color = palette.muted,
            )
            val dayButton = if (navigation == null) Modifier else Modifier.screenPlacement(
                navigation, CalendarPanel.Closed, CalendarViewMode.DAY.label,
            )
            Box(
                modifier = dayButton
                    .clip(RoundedCornerShape(999.dp))
                    .background(palette.surface)
                    .clickable(onClick = onSwitchToDay)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(
                    text = CalendarViewMode.DAY.label,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.foreground,
                )
            }
        }
        HorizontalDivider(color = palette.divider, thickness = 0.5.dp)

        if (grouped.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .padding(bottom = CALENDAR_ASK_ALPHA_DOCK_CLEARANCE),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = Icons.Outlined.CalendarToday,
                        contentDescription = null,
                        tint = palette.muted,
                        modifier = Modifier.size(28.dp),
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = readNotice ?: "Nothing scheduled",
                        fontSize = 15.sp,
                        color = palette.muted,
                    )
                }
            }
        } else {
            val agenda = rememberLazyListState()
            LazyColumn(
                state = agenda,
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 14.dp,
                    bottom = CALENDAR_ASK_ALPHA_DOCK_CLEARANCE,
                ),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                itemsIndexed(grouped, key = { _, group -> group.first.toString() }) { groupIndex, (date, dayEvents) ->
                    val dateKey = date.toString()
                    val currentDay = { agenda.showsGroup(dateKey, groupIndex) }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = CalendarDateMath.dayHeader(date, today),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (date == today) palette.foreground else palette.muted,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                        dayEvents.forEachIndexed { eventIndex, ev ->
                            OgCalendarAgendaRow(
                                palette = palette,
                                event = ev,
                                zone = zone,
                                onClick = { onOpen(ev) },
                                modifier = Modifier.calendarEventRow(groupOffsets[groupIndex] + eventIndex + 1, ev, onRowPlaced, currentDay),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OgCalendarAgendaRow(
    palette: OgCalendarPalette,
    event: CalendarEntry,
    zone: ZoneId,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(palette.surface)
            .clickable(onClick = onClick)
            .padding(start = 10.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .height(34.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(eventAccentColor(palette, event)),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = event.title,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val subtitle = when (event) {
                is CalendarEvent -> event.location
                is CalendarReminder -> if (event.completedAtMs == null) "Reminder" else "Completed reminder"
            }
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    fontSize = 13.sp,
                    color = palette.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = if (event is CalendarEvent && event.isAllDay) "All day" else CalendarDateMath.formatTime(event.start(zone), zone),
            fontSize = 13.sp,
            color = palette.muted,
        )
    }
}

@Composable
private fun OgCalendarSearchResults(
    readNotice: String?,
    palette: OgCalendarPalette,
    query: String,
    results: List<CalendarEntry>,
    zone: ZoneId,
    onOpen: (CalendarEntry) -> Unit,
    onRowPlaced: CalendarRowPlacement,
) {
    HorizontalDivider(color = palette.divider, thickness = 0.5.dp)
    if (query.isBlank()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .padding(bottom = CALENDAR_ASK_ALPHA_DOCK_CLEARANCE),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "Search by title, location, or notes",
                fontSize = 14.sp,
                color = palette.muted,
            )
        }
    } else if (results.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .padding(bottom = CALENDAR_ASK_ALPHA_DOCK_CLEARANCE),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = readNotice ?: "No matching events or reminders",
                fontSize = 14.sp,
                color = palette.muted,
            )
        }
    } else {
        CalendarEntryList(palette, results, zone, onOpen, onRowPlaced)
    }
}

@Composable
private fun CalendarEntryList(
    palette: OgCalendarPalette,
    results: List<CalendarEntry>,
    zone: ZoneId,
    onOpen: (CalendarEntry) -> Unit,
    onRowPlaced: CalendarRowPlacement?,
) {
    val list = rememberLazyListState()
    LazyColumn(
        state = list,
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 14.dp,
            bottom = CALENDAR_ASK_ALPHA_DOCK_CLEARANCE,
        ),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        itemsIndexed(results, key = { _, ev -> ev.searchKey() }) { index, ev ->
            OgCalendarAgendaRow(
                palette = palette,
                event = ev,
                zone = zone,
                onClick = { onOpen(ev) },
                modifier = Modifier.calendarEventRow(index + 1, ev, onRowPlaced) { list.showsItem(ev.searchKey(), index) },
            )
        }
    }
}

private fun CalendarEntry.searchKey(): String = if (this is CalendarReminder) "reminder:$id" else "event:$id"

private fun Modifier.calendarEventRow(
    position: Int,
    event: CalendarEntry,
    placed: CalendarRowPlacement?,
    current: () -> Boolean = { true },
): Modifier = if (placed == null || event !is CalendarEvent) this else onGloballyPositioned { placed(position, event, it, current) }

// spec/app/calendar/index.md, "Story: See reminders among my events"
@Composable
private fun CalendarReminderPage(
    palette: OgCalendarPalette,
    reminder: CalendarReminder,
    zone: ZoneId,
    today: LocalDate,
    nowMinutes: Int,
    statusBanner: String?,
    onDismissStatus: () -> Unit,
    onStartReopen: (() -> Unit)?,
    onStartChange: (() -> Unit)?,
    snoozeLabel: String?,
    snoozing: Boolean,
    onSnooze: (() -> Unit)?,
    navigation: ScreenPlacements<CalendarPanel>,
    onBack: () -> Unit,
) {
    val history = remember(reminder, zone) { reminder.completions(zone).sortedBy { it.completedAtMs }.takeLast(32) }
    val stamp = remember(zone) { DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withZone(zone) }
    fun dateAndTime(ms: Long) = stamp.format(Instant.ofEpochMilli(ms))
    val status = reminder.status(today, nowMinutes, zone)
    Column(
        modifier = Modifier.fillMaxSize().background(palette.canvas).statusBarsPadding().navigationBarsPadding(),
    ) {
        TextButton(
            onClick = onBack,
            enabled = !snoozing,
            modifier = Modifier.heightIn(min = 48.dp)
                .screenPlacement(navigation, CalendarPanel.Closed, CLOSE_REMINDER_LABEL),
        ) {
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, contentDescription = null, tint = palette.foreground)
            Text(CLOSE_REMINDER_LABEL, color = palette.foreground)
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = CALENDAR_ASK_ALPHA_DOCK_CLEARANCE),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            statusBanner?.let { message ->
                item { OgCalendarStatusPill(palette, message, navigation, CalendarPanel.Closed, onDismissStatus) }
            }
            item {
                Text(reminder.title, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, color = palette.foreground)
            }
            item {
                Text(status, color = if (status == "Overdue") palette.danger else palette.secondary)
                Text("Due ${dateAndTime(reminder.dueAt(zone))}", color = palette.foreground)
                if (status == "Snoozed") reminder.snoozedUntilMs?.let {
                    Text("Snoozed until ${dateAndTime(it)}", color = palette.foreground)
                }
            }
            item {
                val alert = when (val minutes = reminder.alertMinutes) {
                    null -> "No alert"
                    0 -> "Alert when due"
                    else -> "Alert $minutes min before"
                }
                Text("Reminders · $alert", color = palette.secondary)
                reminder.recurrence?.takeIf { it.isNotBlank() && !it.equals("none", true) }?.let {
                    Text("Repeats · $it", color = palette.secondary)
                }
            }
            // spec/app/reminders/alerts.md, "Snoozing the selected reminder in Calendar reserves one attempt and re-arms only after that exact item revision was saved"
            if (snoozeLabel != null && onSnooze != null) {
                item {
                    Button(
                        onClick = onSnooze,
                        enabled = !snoozing,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = palette.pillActiveBg, contentColor = palette.pillActiveFg),
                    ) { Text(snoozeLabel) }
                }
            }
            if (reminder.offersChange && onStartChange != null) {
                item {
                    Button(
                        onClick = onStartChange,
                        enabled = !snoozing,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = palette.pillActiveBg, contentColor = palette.pillActiveFg),
                    ) { Text(if (reminder.completedAtMs == null) "Complete reminder" else "Reschedule reminder") }
                }
            }
            if (reminder.canReopen && onStartReopen != null) {
                item {
                    Button(
                        onClick = onStartReopen,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = palette.pillActiveBg, contentColor = palette.pillActiveFg),
                    ) { Text("Reopen reminder") }
                }
            }
            if (history.isNotEmpty()) {
                item { Text("Completion history", fontWeight = FontWeight.SemiBold, color = palette.foreground) }
                itemsIndexed(history) { _, row ->
                    Column {
                        Text("Completed ${dateAndTime(row.completedAtMs)}", color = palette.foreground)
                        Text("Due ${dateAndTime(row.dueAtMs)}", color = palette.secondary)
                        if (row.skippedDates > 0) Text("Skipped dates · ${row.skippedDates}", color = palette.secondary)
                    }
                }
            }
        }
    }
}

// spec/app/calendar/reminderReopen.md, "Story: Review reopening the selected reminder without an alert"
// spec/app/calendar/editor.md, "A private quick reminder is sent once, then checked by its own identity"
@Composable
internal fun CreationUnavailable(unreadable: Boolean, back: () -> Unit) {
    val palette = rememberOgCalendarPalette()
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize().background(palette.canvas).statusBarsPadding().padding(20.dp)) {
        Text(if (unreadable) "This draft couldn’t be read. Nothing was replaced." else "Opening reminder…",
            color = palette.foreground)
        TextButton(onClick = back) { Text("Back to calendar", color = palette.alphaBlue) }
    }
}

// spec/app/calendar/editor.md, "A private quick reminder is sent once, then checked by its own identity"
@Composable
internal fun QuickReminderPage(
    editor: ReminderComposer, current: () -> Boolean, send: suspend (CalendarCreateRequest) -> String?,
    finish: (Boolean) -> Unit,
) {
    val palette = rememberOgCalendarPalette()
    val scope = rememberCoroutineScope()
    val draft = editor.draft
    val form = draft.form
    var review by remember(editor) { mutableStateOf<KeptCreation?>(null) }
    var discard by remember(editor) { mutableStateOf<KeptCreation?>(null) }
    var issue by remember(editor) { mutableStateOf<String?>(null) }
    val waiting = editor.busy || editor.writing
    val title = when {
        discard != null -> "Discard reminder draft?"
        draft.pending -> "Check pending reminder"
        review != null -> "Review reminder"
        else -> "New reminder"
    }
    fun back() {
        if (!current() || waiting) return
        when {
            discard != null -> discard = null
            review != null -> review = null
            editor.failed && !editor.kept -> discard = draft
            else -> finish(false)
        }
    }
    fun edit(next: CalendarCreation) {
        if (!current() || review != null || discard != null) return
        issue = null
        editor.edit(scope, next)
    }
    BackHandler { back() }
    Column(
        Modifier.fillMaxSize().background(palette.canvas).statusBarsPadding().navigationBarsPadding()
            .windowInsetsPadding(rememberOwnerIme(form.key)).semantics { paneTitle = title }
            .verticalScroll(rememberScrollState()).padding(20.dp, 16.dp, 20.dp, CALENDAR_ASK_ALPHA_DOCK_CLEARANCE),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, Modifier.semantics { heading() }, color = palette.foreground, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
        val repeat = if (form.repeat == "none") "Once" else form.repeat.replaceFirstChar { it.uppercaseChar() }
        val lead = if (form.lead == 0) "At due time" else "${form.lead} minutes before"
        val confirmedDiscard = discard
        if (confirmedDiscard != null) {
            Text(if (draft.pending) "The reminder may already be saved. Discard removes only this phone draft."
                else "This removes the draft kept on this phone.", color = palette.foreground)
            Button(onClick = {
                scope.launch {
                    if (editor.discard(confirmedDiscard, current)) finish(false)
                    else issue = "Couldn’t remove this copy. Close and check the draft again."
                }
            }, enabled = !waiting) { Text("Discard draft") }
        } else {
            Text("Default Reminders list · ${editor.zone.id}", color = palette.secondary)
            if (draft.pending || review != null) {
                Text(form.title, color = palette.foreground)
                Text("${form.day} · ${form.time} · $repeat", color = palette.foreground)
                Text("Alert · $lead", color = palette.foreground)
                if (draft.pending) Text("Check looks for this reminder without sending again.", color = palette.secondary)
            } else {
                @Composable fun field(label: String, value: String, update: (String) -> Unit) {
                    Text(label, color = palette.secondary)
                    BasicTextField(
                        value = value, onValueChange = update, singleLine = true,
                        modifier = Modifier.fillMaxWidth().background(palette.surface).ownerTextField(label).padding(14.dp),
                        cursorBrush = SolidColor(palette.alphaBlue), textStyle = TextStyle(color = palette.foreground, fontSize = 18.sp),
                    )
                }
                field("Title (up to 240 characters)", form.title) { edit(form.copy(title = it)) }
                field("Date (YYYY-MM-DD)", form.day) { edit(form.copy(day = it)) }
                field("Time (HH:mm, 24-hour)", form.time) { edit(form.copy(time = it)) }
                TextButton(onClick = {
                    val choices = CalendarCreation.repeats
                    edit(form.copy(repeat = choices[(choices.indexOf(form.repeat) + 1) % choices.size]))
                }) { Text("Repeat · $repeat", color = palette.alphaBlue) }
                TextButton(onClick = {
                    val choices = CalendarCreation.leads
                    edit(form.copy(lead = choices[(choices.indexOf(form.lead) + 1) % choices.size]))
                }) { Text("Alert · $lead", color = palette.alphaBlue) }
                Text("Add notes later in Reminders.", color = palette.secondary)
            }
            if (editor.failed && !editor.kept) {
                Text("Couldn’t keep these edits. Another copy may have changed.", color = palette.danger)
                TextButton(onClick = { edit(form) }) { Text("Retry keeping draft", color = palette.alphaBlue) }
            }
            Button(
                enabled = !waiting && editor.kept,
                onClick = {
                    if (current() && draft === editor.draft) {
                        val now = System.currentTimeMillis()
                        val checked = review
                        when {
                            editor.zone != ZoneId.systemDefault() || !form.valid(editor.zone, now, draft.pending) ->
                                issue = "Check the title, date, phone time zone and future alert."
                            !draft.pending && checked == null -> {
                                issue = null
                                review = draft
                            }
                            else -> scope.launch {
                                val saved = editor.submit(checked ?: draft, now, android.os.SystemClock.elapsedRealtime(), current, send)
                                if (saved) finish(true)
                                else {
                                    review = null
                                    issue = if (editor.draft.pending) "Couldn’t verify this reminder. Check again or open Reminders."
                                        else "Couldn’t keep this attempt. Nothing was sent."
                                }
                            }
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = palette.pillActiveBg, contentColor = palette.pillActiveFg),
            ) {
                Text(when {
                    editor.busy -> "Saving…"
                    editor.writing -> "Keeping draft…"
                    draft.pending -> "Check in Reminders"
                    review != null -> "Create reminder"
                    else -> "Review reminder"
                })
            }
            if (editor.edited && review == null) {
                TextButton(onClick = { if (current()) discard = draft }, enabled = !waiting) {
                    Text("Discard draft", color = palette.danger)
                }
            }
        }
        issue?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = palette.danger) }
        TextButton(onClick = ::back, enabled = !waiting) {
            Text(if (discard != null || review != null) "Cancel" else "Back to calendar", color = palette.foreground)
        }
    }
}

// spec/app/calendar/index.md, "Only the owner can complete or reschedule a selected reminder"
@Composable
private fun ReminderChangePage(
    palette: OgCalendarPalette,
    review: ReminderChange,
    choose: (Long?) -> Unit,
    cancel: () -> Unit,
    submit: () -> Unit,
) {
    val item = review.item
    var date by remember(item) { mutableStateOf(item.dueDate.toString()) }
    var time by remember(item) { mutableStateOf("%02d:%02d".format(Locale.ROOT, item.minute / 60, item.minute % 60)) }
    val editing = item.completedAtMs != null && review.target == null
    val title = when {
        review.undo != null -> "Reminder completed"
        item.completedAtMs == null -> "Complete this reminder?"
        editing -> "Choose a new time"
        else -> "Reschedule and reopen?"
    }
    val stamp = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withZone(review.zone)
    Column(
        modifier = Modifier.fillMaxSize().background(palette.canvas).statusBarsPadding().navigationBarsPadding()
            .windowInsetsPadding(rememberOwnerIme(item.revision))
            .semantics { paneTitle = title }.verticalScroll(rememberScrollState())
            .padding(start = 20.dp, top = 16.dp, end = 20.dp, bottom = CALENDAR_ASK_ALPHA_DOCK_CLEARANCE),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(title, modifier = Modifier.semantics { heading() }, color = palette.foreground,
            fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
        Text(item.title, color = palette.foreground)
        Text("Original due time · ${stamp.format(Instant.ofEpochMilli(item.dueAt(review.zone)))}", color = palette.secondary)
        Text("Phone time · ${review.zone.id}", color = palette.secondary)
        if (item.completedAtMs != null) {
            Text(when (val lead = item.alertMinutes) {
                null -> "No alert"
                0 -> "Alert at due time"
                else -> "Alert $lead minutes before"
            }, color = palette.foreground)
        } else if (item.recurrence != "none") {
            Text("Only this occurrence is completed. The next reminder stays active.", color = palette.secondary)
        }
        if (editing) {
            @Composable fun field(label: String, value: String, update: (String) -> Unit) {
                Text(label, color = palette.secondary)
                BasicTextField(
                    value = value, onValueChange = update, singleLine = true,
                    modifier = Modifier.fillMaxWidth().background(palette.surface).semantics { contentDescription = label }.padding(14.dp),
                    cursorBrush = SolidColor(palette.alphaBlue),
                    textStyle = TextStyle(color = palette.foreground, fontSize = 18.sp),
                )
            }
            field("Date (YYYY-MM-DD)", date) { if (it.length <= 10) date = it }
            field("Time (HH:mm, 24-hour)", time) { if (it.length <= 5) time = it }
            review.error?.let { Text(it, color = palette.danger) }
        }
        review.target?.let { Text("New due time · ${stamp.format(Instant.ofEpochMilli(it))}", color = palette.foreground) }
        if (review.sending) {
            Text("Saving…", modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = palette.foreground)
        } else {
            Button(
                onClick = { if (editing) choose(review.chosen(date, time)) else submit() },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = palette.pillActiveBg, contentColor = palette.pillActiveFg),
            ) {
                Text(when {
                    editing -> "Review new time"
                    review.undo != null -> "Undo completion"
                    review.target != null -> "Reschedule reminder"
                    else -> "Mark complete"
                })
            }
            TextButton(onClick = cancel, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(if (review.undo != null) "Done" else "Cancel", color = palette.foreground)
            }
        }
    }
}

@Composable
private fun CalendarReopenPage(
    palette: OgCalendarPalette,
    review: CalendarReopen,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val zone = review.zone
    val stamp = remember(zone) { DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT) }
    fun dateAndTime(ms: Long): String {
        val time = Instant.ofEpochMilli(ms).atZone(zone)
        val offset = time.offset.id.takeUnless { it == "Z" }.orEmpty()
        return "${stamp.format(time)} (UTC$offset)"
    }
    val original = review.item.dueAt(zone)
    Column(
        modifier = Modifier.fillMaxSize().background(palette.canvas).statusBarsPadding().navigationBarsPadding()
            .semantics { paneTitle = "Reopen reminder" }
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, top = 16.dp, end = 20.dp, bottom = CALENDAR_ASK_ALPHA_DOCK_CLEARANCE),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "Reopen without an alert?",
            modifier = Modifier.semantics { heading() },
            fontSize = 24.sp,
            fontWeight = FontWeight.SemiBold,
            color = palette.foreground,
        )
        Text(review.item.title, color = palette.foreground, fontWeight = FontWeight.Medium)
        Text("Phone time · ${zone.id}", color = palette.secondary)
        review.item.completedAtMs?.let { Text("Completed ${dateAndTime(it)}", color = palette.secondary) }
        if (original != review.dueAtMs) Text("Previously due ${dateAndTime(original)}", color = palette.secondary)
        Text("Due ${dateAndTime(review.dueAtMs)}", color = palette.foreground)
        Text("No alert", color = palette.foreground)
        if (review.sending) {
            Text("Saving…", modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = palette.foreground)
        } else {
            Button(
                onClick = onConfirm,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = palette.pillActiveBg, contentColor = palette.pillActiveFg),
            ) { Text("Save without alert") }
            TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("Cancel", color = palette.foreground)
            }
        }
    }
}

@Composable
private fun CalendarEventPage(
    palette: OgCalendarPalette,
    event: CalendarEvent,
    statusBanner: String?,
    navigation: ScreenPlacements<CalendarPanel>,
    panel: CalendarPanel,
    onDismissStatus: () -> Unit,
    zone: ZoneId,
    onBack: () -> Unit,
    onDetailPlaced: (LayoutCoordinates) -> Unit,
    onEdit: () -> Unit,
    onRequestDelete: () -> Unit,
    onJoinMeeting: (String) -> Unit,
) {
    val eventDate = remember(event, zone) { CalendarDateMath.startDate(event, zone) }
    val meetingLink = remember(event.conferenceUrl, event.location, event.description) {
        CalendarMeetingLinkExtractor.extract(event)
    }
    Scaffold(
        containerColor = palette.canvas,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.canvas)
                .padding(innerPadding)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.size(44.dp).onGloballyPositioned(onDetailPlaced),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowLeft,
                        contentDescription = CLOSE_EVENT_LABEL,
                        tint = palette.foreground,
                        modifier = Modifier.size(28.dp),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (event.supportsEditing) {
                        IconButton(
                            onClick = onEdit,
                            modifier = Modifier.size(44.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Edit,
                                contentDescription = EDIT_EVENT_LABEL,
                                tint = palette.foreground,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                    if (event.editable) {
                        IconButton(
                            onClick = onRequestDelete,
                            modifier = Modifier.size(44.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteOutline,
                                contentDescription = "Delete event",
                                tint = palette.danger,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = CALENDAR_ASK_ALPHA_DOCK_CLEARANCE),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .width(4.dp)
                            .height(36.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(eventAccentColor(palette, event)),
                    )
                    Text(
                        text = event.title,
                        fontFamily = FontFamily.Default,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 22.sp,
                        lineHeight = 28.sp,
                        letterSpacing = (-0.2).sp,
                        color = palette.foreground,
                    )
                }

                if (statusBanner != null) {
                    OgCalendarStatusPill(palette, statusBanner, navigation, panel, onDismissStatus)
                }
                if ((event.fromProvider || event.backedByLifeOps) && event.repeating) {
                    Text(
                        if (event.fromProvider) "To edit a repeating event, use the calendar that created the series."
                        else "To change a repeating event, choose the occurrence or series in its original calendar.",
                        color = palette.secondary,
                    )
                }
                if (meetingLink != null) {
                    Button(
                        onClick = { onJoinMeeting(meetingLink.url) },
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.alphaBlue,
                            contentColor = palette.onAlphaBlue,
                        ),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Videocam,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = "Join ${meetingLink.providerLabel}",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(palette.surface)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    EventDetailMetaRow(
                        palette = palette,
                        icon = Icons.Outlined.Schedule,
                        primary = CalendarDateMath.shortDate(eventDate),
                        secondary = CalendarDateMath.formatEventTimeRange(event, zone),
                    )
                    if (event.location.isNotBlank()) {
                        HorizontalDivider(color = palette.divider, thickness = 0.5.dp)
                        EventDetailMetaRow(
                            palette = palette,
                            icon = Icons.Outlined.LocationOn,
                            primary = event.location,
                            secondary = null,
                        )
                    }
                    if (event.calendarName.isNotBlank()) {
                        HorizontalDivider(color = palette.divider, thickness = 0.5.dp)
                        EventDetailMetaRow(
                            palette = palette,
                            icon = Icons.Outlined.CalendarToday,
                            primary = event.calendarName,
                            secondary = null,
                        )
                    }
                    if (event.description.isNotBlank()) {
                        HorizontalDivider(color = palette.divider, thickness = 0.5.dp)
                        EventDetailMetaRow(
                            palette = palette,
                            icon = Icons.AutoMirrored.Outlined.Notes,
                            primary = event.description,
                            secondary = null,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EventDetailMetaRow(
    palette: OgCalendarPalette,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    primary: String,
    secondary: String?,
) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = palette.muted,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(20.dp),
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = primary,
                fontSize = 15.sp,
                color = palette.foreground,
            )
            if (!secondary.isNullOrBlank()) {
                Text(
                    text = secondary,
                    fontSize = 14.sp,
                    color = palette.muted,
                )
            }
        }
    }
}

@Composable
private fun CalendarFormPage(
    palette: OgCalendarPalette,
    draft: CalendarDraft,
    today: LocalDate,
    zone: ZoneId,
    writableCalendars: List<CalendarAccount>,
    onFieldChange: (CalendarDraftField, String) -> Unit,
    onAllDayChange: (Boolean) -> Unit,
    onSelectDate: (LocalDate) -> Unit,
    onTimeStep: (CalendarTimeStep) -> Unit,
    onSelectCalendar: (CalendarAccount) -> Unit,
    onClose: () -> Unit,
    onSave: () -> Unit,
    onControlPlaced: CalendarDraftPlacement,
    onViewportPlaced: (LayoutCoordinates) -> Unit,
) {
    val destination = draft.destination(writableCalendars)
    val range = CalendarDateMath.computeDraftEpochRange(draft, zone)
    val canSave = draft.canSave && destination != null && range != null
    val quickDates = remember(today, draft.startDate, draft.timingLocked) { draft.quickDates(today) }
    val dates = rememberLazyListState()
    val durationLabel = range?.let { CalendarDateMath.durationLabel(it.first, it.second) }

    Scaffold(
        containerColor = palette.canvas,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.canvas)
                .padding(innerPadding)
                .statusBarsPadding()
                .navigationBarsPadding()
                .windowInsetsPadding(rememberOwnerIme(draft.visit)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowLeft,
                        contentDescription = CANCEL_EVENT_DRAFT_LABEL,
                        tint = palette.foreground,
                        modifier = Modifier.size(28.dp),
                    )
                }

                Box(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (canSave) palette.alphaBlue else palette.surface)
                        .clickable(enabled = canSave, role = Role.Button, onClick = onSave)
                        .padding(horizontal = 22.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Save",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (canSave) palette.onAlphaBlue else palette.muted,
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .onGloballyPositioned(onViewportPlaced)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = CALENDAR_ASK_ALPHA_DOCK_CLEARANCE),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp, bottom = 4.dp),
                ) {
                    if (draft.title.isEmpty()) {
                        Text(
                            text = CalendarDraftField.TITLE.label,
                            fontFamily = FontFamily.Default,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 22.sp,
                            letterSpacing = (-0.2).sp,
                            color = palette.muted,
                        )
                    }
                    BasicTextField(
                        value = draft.title,
                        onValueChange = { onFieldChange(CalendarDraftField.TITLE, it) },
                        singleLine = true,
                        cursorBrush = SolidColor(palette.alphaBlue),
                        textStyle = TextStyle(
                            fontFamily = FontFamily.Default,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 22.sp,
                            letterSpacing = (-0.2).sp,
                            color = palette.foreground,
                        ),
                        modifier = Modifier.fillMaxWidth()
                            .semantics { contentDescription = CalendarDraftField.TITLE.label }
                            .draftControl(CalendarDraftField.TITLE, onControlPlaced),
                    )
                }

                Text(
                    text = destination?.let { "Calendar · $it" } ?: "Selected calendar unavailable",
                    modifier = Modifier.draftControl(CalendarDraftControl.DestinationSummary, onControlPlaced),
                    color = if (destination == null) palette.danger else palette.secondary,
                    fontSize = 14.sp,
                )
                if (draft.hasOtherDestination(writableCalendars)) {
                    val destinations = rememberLazyListState()
                    LazyRow(state = destinations, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        itemsIndexed(writableCalendars, key = { _, calendar -> calendar.selectionKey }) { index, calendar ->
                            OgCalendarPill(
                                palette = palette,
                                label = formatCalendarPickerLabel(calendar, writableCalendars),
                                selected = draft.matchesCalendar(calendar),
                                onClick = { onSelectCalendar(calendar) },
                                modifier = Modifier.draftControl(CalendarDraftControl.Destination(index + 1, calendar), onControlPlaced) {
                                    destinations.showsItem(calendar.selectionKey, index)
                                },
                            )
                        }
                    }
                }

                draft.errorMessage?.let { err ->
                    Text(
                        text = err,
                        fontSize = 13.sp,
                        color = palette.danger,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text(
                        text = "Date",
                        fontSize = 15.sp,
                        color = palette.foreground,
                    )
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(16.dp))
                            .background(palette.surface)
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = CalendarDateMath.numericDate(draft.startDate),
                            fontSize = 15.sp,
                            color = palette.foreground,
                        )
                        Icon(
                            imageVector = Icons.Outlined.KeyboardArrowDown,
                            contentDescription = null,
                            tint = palette.muted,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                LazyRow(
                    state = dates,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    itemsIndexed(quickDates, key = { _, date -> date.toString() }) { index, date ->
                        val isSelected = date == draft.startDate
                        val dayLabel = if (date == today) {
                            "Today"
                        } else {
                            date.format(QuickDateDayFormatter)
                        }
                        Column(
                            modifier = Modifier
                                .defaultMinSize(minWidth = 58.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(if (isSelected) palette.alphaBlue else palette.surface)
                                .calendarDay(date, today, isSelected, onSelectDate)
                                .draftControl(CalendarDraftControl.QuickDate(date), onControlPlaced) {
                                    dates.showsItem(date.toString(), index)
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = dayLabel,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (isSelected) palette.onAlphaBlue else palette.secondary,
                            )
                            Text(
                                text = date.dayOfMonth.toString(),
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isSelected) palette.onAlphaBlue else palette.foreground,
                            )
                        }
                    }
                }

                if (!draft.isAllDay) {
                    if (range == null) {
                        Text("Choose times that occur once and end after the start.", color = palette.danger)
                    } else if (draft.timingLocked) {
                        Text("The clock times overlap. Calendar keeps the original start and end.", color = palette.secondary)
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(palette.surface)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Schedule,
                                contentDescription = null,
                                tint = palette.muted,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Start",
                                    fontSize = 13.sp,
                                    color = palette.muted,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = CalendarDateMath.formatWallTime(draft.startHour, draft.startMinute),
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = palette.foreground,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OgCircleStepperButton(
                                    palette = palette,
                                    icon = Icons.Outlined.Remove,
                                    step = CalendarTimeStep.EARLIER,
                                    draft = draft,
                                    onPlaced = onControlPlaced,
                                    onClick = onTimeStep,
                                )
                                OgCircleStepperButton(
                                    palette = palette,
                                    icon = Icons.Outlined.Add,
                                    step = CalendarTimeStep.LATER,
                                    draft = draft,
                                    onPlaced = onControlPlaced,
                                    onClick = onTimeStep,
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Spacer(Modifier.width(34.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (durationLabel == null) "End" else "End - $durationLabel",
                                    fontSize = 13.sp,
                                    color = palette.muted,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = CalendarDateMath.formatWallTime(draft.endHour, draft.endMinute),
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = palette.foreground,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OgCircleStepperButton(
                                    palette = palette,
                                    icon = Icons.Outlined.Remove,
                                    step = CalendarTimeStep.SHORTER,
                                    draft = draft,
                                    onPlaced = onControlPlaced,
                                    onClick = onTimeStep,
                                )
                                OgCircleStepperButton(
                                    palette = palette,
                                    icon = Icons.Outlined.Add,
                                    step = CalendarTimeStep.LONGER,
                                    draft = draft,
                                    onPlaced = onControlPlaced,
                                    onClick = onTimeStep,
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Text(
                                text = "Ends on",
                                fontSize = 14.sp,
                                color = palette.secondary,
                            )
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(palette.surfaceElevated)
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                            ) {
                                Text(
                                    text = CalendarDateMath.numericDate(draft.endDate),
                                    fontSize = 15.sp,
                                    color = palette.foreground,
                                )
                            }
                        }
                    }
                }

                OgFormSurfaceField(
                    palette = palette,
                    icon = Icons.Outlined.LocationOn,
                    value = draft.location,
                    field = CalendarDraftField.LOCATION,
                    singleLine = true,
                    onValueChange = { onFieldChange(CalendarDraftField.LOCATION, it) },
                    onPlaced = onControlPlaced,
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(palette.surface)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CalendarToday,
                        contentDescription = null,
                        tint = palette.muted,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(14.dp))
                    Text(
                        text = CalendarDraftControl.AllDay.label,
                        fontSize = 15.sp,
                        color = palette.foreground,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = draft.isAllDay,
                        enabled = !draft.timingLocked,
                        onCheckedChange = onAllDayChange,
                        modifier = Modifier.draftControl(CalendarDraftControl.AllDay, onControlPlaced),
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = palette.onAlphaBlue,
                            checkedTrackColor = palette.alphaBlue,
                            uncheckedThumbColor = Color.White,
                            uncheckedTrackColor = palette.hairlineStrong,
                            uncheckedBorderColor = Color.Transparent,
                        ),
                    )
                }

                OgFormSurfaceField(
                    palette = palette,
                    icon = Icons.AutoMirrored.Outlined.Notes,
                    value = draft.description,
                    field = CalendarDraftField.NOTES,
                    singleLine = false,
                    onValueChange = { onFieldChange(CalendarDraftField.NOTES, it) },
                    onPlaced = onControlPlaced,
                )
            }
        }
    }
}

private fun Modifier.draftControl(
    control: CalendarDraftControl,
    placed: CalendarDraftPlacement,
    current: () -> Boolean = { true },
): Modifier = onGloballyPositioned { placed(control, it, current) }

@Composable
private fun OgCircleStepperButton(
    palette: OgCalendarPalette,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    step: CalendarTimeStep,
    draft: CalendarDraft,
    onPlaced: CalendarDraftPlacement,
    onClick: (CalendarTimeStep) -> Unit,
) {
    Box(
        modifier = Modifier
            .draftControl(step, onPlaced)
            .size(44.dp)
            .clip(CircleShape)
            .background(palette.surfaceElevated)
            .clickable(enabled = step.available(draft)) { onClick(step) },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = step.label,
            tint = palette.foreground,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun OgFormSurfaceField(
    palette: OgCalendarPalette,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    value: String,
    field: CalendarDraftField,
    singleLine: Boolean,
    onValueChange: (String) -> Unit,
    onPlaced: CalendarDraftPlacement,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(palette.surface)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = palette.muted,
            modifier = Modifier
                .padding(top = if (singleLine) 0.dp else 2.dp)
                .size(20.dp),
        )
        Spacer(Modifier.width(14.dp))
        Box(modifier = Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(
                    text = field.label,
                    fontSize = 15.sp,
                    color = palette.muted,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = singleLine,
                cursorBrush = SolidColor(palette.alphaBlue),
                textStyle = TextStyle(
                    color = palette.foreground,
                    fontSize = 15.sp,
                    fontFamily = FontFamily.SansSerif,
                ),
                modifier = Modifier.fillMaxWidth()
                    .semantics { contentDescription = field.label }
                    .draftControl(field, onPlaced),
            )
        }
    }
}

@Composable
private fun DeleteEventDialog(
    palette: OgCalendarPalette,
    review: CalendarDeletionReview,
    onDismiss: () -> Unit,
    onConfirm: (CalendarDeleteScope) -> Unit,
) {
    val event = review.event
    var scope by remember(review) {
        mutableStateOf(CalendarDeleteScope.EVENT.takeIf(review::allows))
    }
    val decline = event.cancellationMode == CalendarEvent.DECLINE_CANCELLATION_MODE
    val action = when (scope) {
        CalendarDeleteScope.EVENT -> if (decline) "Decline invitation" else "Delete event"
        CalendarDeleteScope.OCCURRENCE -> "Delete this occurrence"
        CalendarDeleteScope.SERIES -> "Delete entire series"
        null -> "Choose what to delete"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surface,
        titleContentColor = palette.foreground,
        textContentColor = palette.secondary,
        title = { Text(if (scope != null) "$action?" else action) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(event.title)
                Text(event.calendarName)
                val zone = if (event.isAllDay) java.time.ZoneOffset.UTC else ZoneId.systemDefault()
                val time = Instant.ofEpochMilli(event.startEpochMs).atZone(zone)
                Text(time.format(DateTimeFormatter.ofPattern(if (event.isAllDay) "MMM d, uuuu" else "MMM d, uuuu, h:mm a z")))
                if (event.repeating) {
                    if (scope == null) {
                        if (review.allows(CalendarDeleteScope.OCCURRENCE)) {
                            TextButton(onClick = { scope = CalendarDeleteScope.OCCURRENCE }) { Text("Only this occurrence") }
                        } else Text("This calendar cannot remove just this occurrence.")
                        if (review.allows(CalendarDeleteScope.SERIES)) {
                            TextButton(onClick = { scope = CalendarDeleteScope.SERIES }) { Text("Entire series") }
                        }
                    } else if (scope == CalendarDeleteScope.SERIES) {
                        Text("This removes every occurrence, including earlier events.", color = palette.danger)
                    } else Text("Other occurrences stay on the calendar.")
                }
            }
        },
        confirmButton = {
            scope?.let { selected ->
                TextButton(onClick = { onConfirm(selected) }) { Text(action, color = palette.danger) }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = palette.foreground) }
        },
    )
}

private fun eventAccentColor(palette: OgCalendarPalette, event: CalendarEntry): Color {
    return when (event) {
        is CalendarReminder -> if (event.completedAtMs == null) palette.alphaBlue else palette.muted
        is CalendarEvent -> if (event.source == CalendarSource.DEVICE) palette.stripeDefault else palette.alphaBlue
    }
}

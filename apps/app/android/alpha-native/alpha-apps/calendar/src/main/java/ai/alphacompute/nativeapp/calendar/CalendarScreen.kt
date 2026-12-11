package ai.alphacompute.nativeapp.calendar

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AccessTime
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

private val AlphaCobalt = Color(0xFF0000FF)
private val AlphaAccentInk = Color(0xFF8A93FF)
private val AlphaObsidianCard = Color(0xFF0B0B0B)
private val AlphaObsidianRaised = Color(0xFF141414)
private val AlphaHairline = Color(0xFF262626)

@Composable
internal fun CalendarScreen(
    uiState: CalendarUiState,
    onSelectViewMode: (CalendarViewMode) -> Unit,
    onSelectDate: (LocalDate) -> Unit,
    onJumpToToday: () -> Unit,
    onNavigatePeriod: (Int) -> Unit,
    onSyncNow: () -> Unit,
    onOpenEvent: (String) -> Unit,
    onCloseEventDetail: () -> Unit,
    onNewEvent: () -> Unit,
    onNewEventAtHour: (LocalDate, Int) -> Unit,
    onEditEvent: (String) -> Unit,
    onDraftFieldChange: (Long, CalendarDraftField, String) -> Unit,
    onDraftAllDayChange: (Long, Boolean) -> Unit,
    onDraftShiftDate: (Long, Long) -> Unit,
    onDraftAdjustStartTime: (Long, Int) -> Unit,
    onDraftAdjustDuration: (Long, Int) -> Unit,
    onDraftSelectCalendar: (Long, CalendarAccount) -> Unit,
    onCloseDraft: (Long) -> Unit,
    onSaveDraft: (Long) -> Unit,
    onRequestDelete: (String) -> Unit,
    onCancelDelete: () -> Unit,
    onConfirmDelete: (String) -> Unit,
    onAskAlpha: (String) -> Unit,
    onRequestPermissions: () -> Unit,
    onDismissStatusBanner: () -> Unit,
) {
    val zone = remember { ZoneId.systemDefault() }
    val today = remember { LocalDate.now(zone) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uiState.statusBanner) {
        val message = uiState.statusBanner ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        onDismissStatusBanner()
    }

    val pendingDelete = uiState.pendingDeleteEvent
    if (pendingDelete != null) {
        AlertDialog(
            onDismissRequest = onCancelDelete,
            containerColor = AlphaObsidianRaised,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            title = { Text("Delete event?") },
            text = {
                Text("Remove \"${pendingDelete.title}\" from ${pendingDelete.calendarName}?")
            },
            confirmButton = {
                Button(
                    onClick = { onConfirmDelete(pendingDelete.id) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = onCancelDelete) {
                    Text("Cancel", color = MaterialTheme.colorScheme.onSurface)
                }
            },
        )
    }

    val draft = uiState.draft
    val selected = uiState.selectedEvent

    when {
        draft != null -> CalendarEditorScreen(
            draft = draft,
            writableCalendars = uiState.writableCalendars,
            onFieldChange = { field, value -> onDraftFieldChange(draft.visit, field, value) },
            onAllDayChange = { onDraftAllDayChange(draft.visit, it) },
            onShiftDate = { onDraftShiftDate(draft.visit, it) },
            onAdjustStartTime = { onDraftAdjustStartTime(draft.visit, it) },
            onAdjustDuration = { onDraftAdjustDuration(draft.visit, it) },
            onSelectCalendar = { onDraftSelectCalendar(draft.visit, it) },
            onClose = { onCloseDraft(draft.visit) },
            onSave = { onSaveDraft(draft.visit) },
        )
        selected != null -> CalendarEventDetailScreen(
            event = selected,
            zone = zone,
            snackbarHostState = snackbarHostState,
            onBack = onCloseEventDetail,
            onEdit = { onEditEvent(selected.id) },
            onRequestDelete = { onRequestDelete(selected.id) },
            onAskAlpha = {
                onAskAlpha("Help me prepare for calendar event \"${selected.title}\"")
            },
        )
        else -> CalendarHomeScreen(
            uiState = uiState,
            zone = zone,
            today = today,
            snackbarHostState = snackbarHostState,
            onSelectViewMode = onSelectViewMode,
            onSelectDate = onSelectDate,
            onJumpToToday = onJumpToToday,
            onNavigatePeriod = onNavigatePeriod,
            onSyncNow = onSyncNow,
            onOpenEvent = onOpenEvent,
            onNewEvent = onNewEvent,
            onNewEventAtHour = onNewEventAtHour,
            onAskAlpha = {
                onAskAlpha("What is on my schedule for ${CalendarDateMath.shortDate(uiState.selectedDate)}?")
            },
            onRequestPermissions = onRequestPermissions,
        )
    }
}

internal val CALENDAR_ASK_ALPHA_DOCK_CLEARANCE = 84.dp

@Composable
private fun CalendarHomeScreen(
    uiState: CalendarUiState,
    zone: ZoneId,
    today: LocalDate,
    snackbarHostState: SnackbarHostState,
    onSelectViewMode: (CalendarViewMode) -> Unit,
    onSelectDate: (LocalDate) -> Unit,
    onJumpToToday: () -> Unit,
    onNavigatePeriod: (Int) -> Unit,
    onSyncNow: () -> Unit,
    onOpenEvent: (String) -> Unit,
    onNewEvent: () -> Unit,
    onNewEventAtHour: (LocalDate, Int) -> Unit,
    onAskAlpha: () -> Unit,
    onRequestPermissions: () -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(bottom = CALENDAR_ASK_ALPHA_DOCK_CLEARANCE),
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = onNewEvent,
                containerColor = AlphaCobalt,
                contentColor = Color.White,
                shape = CircleShape,
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(bottom = CALENDAR_ASK_ALPHA_DOCK_CLEARANCE),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = NEW_EVENT_LABEL,
                )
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
                        text = CalendarDateMath.monthTitle(uiState.visibleMonth),
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Light),
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val syncSummary = uiState.syncStatus.lastSyncedLabel ?: if (uiState.permissions.readCalendar) {
                        "On-device Calendar"
                    } else {
                        "Calendar access required"
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (uiState.syncStatus.agentConnected || uiState.syncStatus.cloudConnected) {
                            Icon(
                                imageVector = Icons.Outlined.CloudSync,
                                contentDescription = null,
                                tint = AlphaAccentInk,
                                modifier = Modifier.size(13.dp),
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                        }
                        Text(
                            text = syncSummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(onClick = onSyncNow) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = "Refresh calendar",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(
                    onClick = onJumpToToday,
                    shape = CircleShape,
                    color = AlphaObsidianRaised,
                    border = BorderStroke(1.dp, AlphaHairline),
                ) {
                    Text(
                        text = TODAY_LABEL,
                        style = MaterialTheme.typography.labelMedium,
                        color = AlphaAccentInk,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                IconButton(onClick = onAskAlpha) {
                    Icon(
                        imageVector = Icons.Outlined.AutoAwesome,
                        contentDescription = "Ask Alpha",
                        tint = AlphaAccentInk,
                    )
                }
            }

            if (uiState.syncStatus.isSyncing) {
                LinearProgressIndicator(
                    color = AlphaAccentInk,
                    trackColor = AlphaObsidianRaised,
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (mode in CalendarViewMode.entries) {
                    val active = uiState.viewMode == mode
                    Surface(
                        onClick = { onSelectViewMode(mode) },
                        shape = RoundedCornerShape(14.dp),
                        color = if (active) AlphaCobalt else AlphaObsidianCard,
                        border = BorderStroke(1.dp, if (active) AlphaCobalt else AlphaHairline),
                        modifier = Modifier.weight(1f).height(38.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.labelLarge,
                                color = if (active) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            if (!uiState.permissions.readCalendar && uiState.events.isEmpty()) {
                CalendarPermissionCard(
                    onGrantClick = onRequestPermissions,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }

            when (uiState.viewMode) {
                CalendarViewMode.MONTH -> MonthCalendarView(
                    uiState = uiState,
                    zone = zone,
                    today = today,
                    onSelectDate = onSelectDate,
                    onNavigatePeriod = onNavigatePeriod,
                    onOpenEvent = onOpenEvent,
                    onNewEvent = onNewEvent,
                    modifier = Modifier.weight(1f),
                )
                CalendarViewMode.AGENDA -> AgendaCalendarView(
                    uiState = uiState,
                    zone = zone,
                    today = today,
                    onNavigatePeriod = onNavigatePeriod,
                    onOpenEvent = onOpenEvent,
                    onNewEvent = onNewEvent,
                    modifier = Modifier.weight(1f),
                )
                CalendarViewMode.DAY -> DayTimelineView(
                    uiState = uiState,
                    zone = zone,
                    today = today,
                    onNavigatePeriod = onNavigatePeriod,
                    onOpenEvent = onOpenEvent,
                    onNewEventAtHour = onNewEventAtHour,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun MonthCalendarView(
    uiState: CalendarUiState,
    zone: ZoneId,
    today: LocalDate,
    onSelectDate: (LocalDate) -> Unit,
    onNavigatePeriod: (Int) -> Unit,
    onOpenEvent: (String) -> Unit,
    onNewEvent: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val gridDays = remember(uiState.visibleMonth) { CalendarDateMath.buildMonthGrid(uiState.visibleMonth) }
    val daysWithEvents = remember(uiState.events, uiState.visibleMonth, zone) {
        CalendarDateMath.datesWithEventsInMonth(uiState.events, uiState.visibleMonth, zone)
    }
    val selectedDayEvents = remember(uiState.events, uiState.selectedDate, zone) {
        CalendarDateMath.eventsOnDate(uiState.events, uiState.selectedDate, zone)
    }

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 168.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        item(key = "month-card") {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = AlphaObsidianCard,
                border = BorderStroke(1.dp, AlphaHairline),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = { onNavigatePeriod(-1) }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                                contentDescription = PREV_PERIOD_LABEL,
                                tint = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Text(
                            text = CalendarDateMath.monthTitle(uiState.visibleMonth),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { onNavigatePeriod(1) }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = NEXT_PERIOD_LABEL,
                                tint = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }

                    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        for (dow in listOf("S", "M", "T", "W", "T", "F", "S")) {
                            Text(
                                text = dow,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    val weeks = gridDays.chunked(7)
                    for (week in weeks) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            for (day in week) {
                                val inMonth = day.month == uiState.visibleMonth.month
                                val isSelected = day == uiState.selectedDate
                                val isToday = day == today
                                val hasEvents = day in daysWithEvents

                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(42.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable { onSelectDate(day) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Box(
                                            modifier = Modifier
                                                .size(30.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    if (isSelected) AlphaCobalt else Color.Transparent,
                                                )
                                                .then(
                                                    if (isToday && !isSelected) {
                                                        Modifier.border(1.5.dp, AlphaAccentInk, CircleShape)
                                                    } else {
                                                        Modifier
                                                    },
                                                ),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = day.dayOfMonth.toString(),
                                                style = MaterialTheme.typography.bodySmall.copy(
                                                    fontWeight = if (isSelected || isToday) FontWeight.SemiBold else FontWeight.Normal,
                                                ),
                                                color = when {
                                                    isSelected -> Color.White
                                                    isToday -> AlphaAccentInk
                                                    inMonth -> MaterialTheme.colorScheme.onSurface
                                                    else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                                                },
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Box(
                                            modifier = Modifier
                                                .size(4.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    if (hasEvents) {
                                                        if (isSelected) Color.White else AlphaAccentInk
                                                    } else {
                                                        Color.Transparent
                                                    },
                                                ),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        item(key = "selected-day-header") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp, start = 4.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = CalendarDateMath.dayHeader(uiState.selectedDate, today),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${selectedDayEvents.size} event(s)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (selectedDayEvents.isEmpty()) {
            item(key = "empty-day") {
                EmptyDayCard(
                    dateLabel = CalendarDateMath.shortDate(uiState.selectedDate),
                    onNewEvent = onNewEvent,
                )
            }
        } else {
            items(selectedDayEvents, key = { it.id }) { event ->
                CalendarEventCard(
                    event = event,
                    zone = zone,
                    onClick = { onOpenEvent(event.id) },
                )
            }
        }
    }
}

@Composable
private fun AgendaCalendarView(
    uiState: CalendarUiState,
    zone: ZoneId,
    today: LocalDate,
    onNavigatePeriod: (Int) -> Unit,
    onOpenEvent: (String) -> Unit,
    onNewEvent: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val grouped = remember(uiState.events, uiState.selectedDate, zone) {
        CalendarDateMath.groupAgendaEvents(uiState.events, uiState.selectedDate, 60, zone)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { onNavigatePeriod(-1) }) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                    contentDescription = PREV_PERIOD_LABEL,
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = "From ${CalendarDateMath.shortDate(uiState.selectedDate)}",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { onNavigatePeriod(1) }) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = NEXT_PERIOD_LABEL,
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        if (grouped.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize().padding(20.dp),
                contentAlignment = Alignment.Center,
            ) {
                EmptyDayCard(
                    dateLabel = "the next 60 days",
                    onNewEvent = onNewEvent,
                )
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 168.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                for ((date, dayEvents) in grouped) {
                    item(key = "agenda-hdr-$date") {
                        Text(
                            text = CalendarDateMath.dayHeader(date, today),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = if (date == today) AlphaAccentInk else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 4.dp, top = 10.dp, bottom = 2.dp),
                        )
                    }
                    items(dayEvents, key = { "agenda-${date}-${it.id}" }) { event ->
                        CalendarEventCard(
                            event = event,
                            zone = zone,
                            onClick = { onOpenEvent(event.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DayTimelineView(
    uiState: CalendarUiState,
    zone: ZoneId,
    today: LocalDate,
    onNavigatePeriod: (Int) -> Unit,
    onOpenEvent: (String) -> Unit,
    onNewEventAtHour: (LocalDate, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val dayEvents = remember(uiState.events, uiState.selectedDate, zone) {
        CalendarDateMath.eventsOnDate(uiState.events, uiState.selectedDate, zone)
    }
    val allDayEvents = remember(dayEvents) { dayEvents.filter { it.isAllDay } }
    val timedEvents = remember(dayEvents) { dayEvents.filterNot { it.isAllDay } }
    val nowHour = remember(zone) { LocalTime.now(zone).hour }
    val isToday = uiState.selectedDate == today

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { onNavigatePeriod(-1) }) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                    contentDescription = PREV_PERIOD_LABEL,
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = CalendarDateMath.dayHeader(uiState.selectedDate, today),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { onNavigatePeriod(1) }) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = NEXT_PERIOD_LABEL,
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        if (allDayEvents.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(allDayEvents, key = { "allday-${it.id}" }) { event ->
                    Surface(
                        onClick = { onOpenEvent(event.id) },
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0xFF141736),
                        border = BorderStroke(1.dp, AlphaAccentInk.copy(alpha = 0.55f)),
                    ) {
                        Text(
                            text = "All day - ${event.title}",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        )
                    }
                }
            }
        }

        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items((0..23).toList(), key = { hour -> "hour-$hour" }) { hour ->
                val startingHere = timedEvents.filter { ev ->
                    Instant.ofEpochMilli(ev.startEpochMs).atZone(zone).hour == hour
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onNewEventAtHour(uiState.selectedDate, hour) }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Text(
                        text = CalendarDateMath.formatHourMinute(hour, 0),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isToday && hour == nowHour) AlphaAccentInk else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.width(64.dp).padding(top = 6.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        HorizontalDivider(
                            color = if (isToday && hour == nowHour) AlphaAccentInk else AlphaHairline,
                            thickness = if (isToday && hour == nowHour) 2.dp else 1.dp,
                        )
                        if (startingHere.isEmpty()) {
                            Spacer(modifier = Modifier.height(42.dp))
                        } else {
                            Spacer(modifier = Modifier.height(6.dp))
                            startingHere.forEach { ev ->
                                CalendarEventCard(
                                    event = ev,
                                    zone = zone,
                                    onClick = { onOpenEvent(ev.id) },
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CalendarEventCard(
    event: CalendarEvent,
    zone: ZoneId,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = AlphaObsidianCard,
        border = BorderStroke(1.dp, AlphaHairline),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .padding(top = 4.dp)
                    .width(4.dp)
                    .height(36.dp)
                    .clip(CircleShape)
                    .background(
                        when (event.source) {
                            CalendarSource.DEVICE -> AlphaCobalt
                            CalendarSource.AGENT -> AlphaAccentInk
                            CalendarSource.GOOGLE_CLOUD -> Color.White
                        },
                    ),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = event.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = CalendarDateMath.formatEventTimeRange(event, zone),
                    style = MaterialTheme.typography.bodySmall,
                    color = AlphaAccentInk,
                )
                if (event.location.isNotBlank()) {
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = event.location,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = AlphaObsidianRaised,
                border = BorderStroke(1.dp, AlphaHairline),
            ) {
                Text(
                    text = event.source.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun EmptyDayCard(
    dateLabel: String,
    onNewEvent: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = AlphaObsidianCard,
        border = BorderStroke(1.dp, AlphaHairline),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Event,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(26.dp),
            )
            Text(
                text = "Clear schedule for $dateLabel",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            OutlinedButton(
                onClick = onNewEvent,
                border = BorderStroke(1.dp, AlphaHairline),
                shape = RoundedCornerShape(14.dp),
            ) {
                Text("Add event", color = AlphaAccentInk)
            }
        }
    }
}

@Composable
private fun CalendarPermissionCard(
    onGrantClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = AlphaObsidianCard,
        border = BorderStroke(1.dp, AlphaHairline),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Allow Calendar Access",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "Alpha Calendar reads and writes your real Android calendars on device and refreshes your Alpha Day widget when events change.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = onGrantClick,
                colors = ButtonDefaults.buttonColors(
                    containerColor = AlphaCobalt,
                    contentColor = Color.White,
                ),
                shape = RoundedCornerShape(14.dp),
            ) {
                Text("Grant permission")
            }
        }
    }
}

@Composable
private fun CalendarEventDetailScreen(
    event: CalendarEvent,
    zone: ZoneId,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onRequestDelete: () -> Unit,
    onAskAlpha: () -> Unit,
) {
    val startDate = remember(event, zone) {
        Instant.ofEpochMilli(event.startEpochMs).atZone(zone).toLocalDate()
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState()),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = CLOSE_EVENT_LABEL,
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                if (event.editable) {
                    IconButton(onClick = onEdit) {
                        Icon(
                            imageVector = Icons.Outlined.Edit,
                            contentDescription = EDIT_EVENT_LABEL,
                            tint = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                    IconButton(onClick = onRequestDelete) {
                        Icon(
                            imageVector = Icons.Outlined.Delete,
                            contentDescription = "Delete event",
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = AlphaObsidianRaised,
                    border = BorderStroke(1.dp, AlphaHairline),
                ) {
                    Text(
                        text = "${event.calendarName} | ${event.source.label}",
                        style = MaterialTheme.typography.labelSmall,
                        color = AlphaAccentInk,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = event.title,
                    style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Light),
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Surface(
                shape = RoundedCornerShape(18.dp),
                color = AlphaObsidianCard,
                border = BorderStroke(1.dp, AlphaHairline),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    EventDetailRow(
                        icon = Icons.Outlined.AccessTime,
                        label = CalendarDateMath.shortDate(startDate),
                        value = CalendarDateMath.formatEventTimeRange(event, zone),
                    )
                    if (event.location.isNotBlank()) {
                        HorizontalDivider(color = AlphaHairline, thickness = 1.dp)
                        EventDetailRow(
                            icon = Icons.Outlined.LocationOn,
                            label = "Location",
                            value = event.location,
                        )
                    }
                    if (event.description.isNotBlank()) {
                        HorizontalDivider(color = AlphaHairline, thickness = 1.dp)
                        EventDetailRow(
                            icon = Icons.AutoMirrored.Outlined.Notes,
                            label = "Notes",
                            value = event.description,
                        )
                    }
                    if (!event.recurrenceRule.isNullOrBlank()) {
                        HorizontalDivider(color = AlphaHairline, thickness = 1.dp)
                        EventDetailRow(
                            icon = Icons.Outlined.CalendarToday,
                            label = "Repeat",
                            value = event.recurrenceRule,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Surface(
                onClick = onAskAlpha,
                shape = RoundedCornerShape(16.dp),
                color = AlphaObsidianCard,
                border = BorderStroke(1.dp, AlphaHairline),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AutoAwesome,
                        contentDescription = null,
                        tint = AlphaAccentInk,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Ask Alpha about this event",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Prep notes, check conflicts, or draft a follow-up",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EventDetailRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    value: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(16.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp).padding(top = 2.dp),
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun CalendarEditorScreen(
    draft: CalendarDraft,
    writableCalendars: List<CalendarAccount>,
    onFieldChange: (CalendarDraftField, String) -> Unit,
    onAllDayChange: (Boolean) -> Unit,
    onShiftDate: (Long) -> Unit,
    onAdjustStartTime: (Int) -> Unit,
    onAdjustDuration: (Int) -> Unit,
    onSelectCalendar: (CalendarAccount) -> Unit,
    onClose: () -> Unit,
    onSave: () -> Unit,
) {
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = AlphaAccentInk,
        unfocusedBorderColor = AlphaHairline,
        focusedContainerColor = AlphaObsidianCard,
        unfocusedContainerColor = AlphaObsidianCard,
        focusedTextColor = MaterialTheme.colorScheme.onSurface,
        unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
        focusedLabelColor = AlphaAccentInk,
        unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
        cursorColor = AlphaAccentInk,
    )

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = CANCEL_EVENT_DRAFT_LABEL,
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (draft.isEditing) "Edit event" else "New event",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = onSave,
                    enabled = draft.canSave,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AlphaCobalt,
                        contentColor = Color.White,
                        disabledContainerColor = AlphaObsidianRaised,
                        disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Save")
                }
            }

            HorizontalDivider(color = AlphaHairline, thickness = 1.dp)

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                draft.errorMessage?.let { error ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = error,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }

                OutlinedTextField(
                    value = draft.title,
                    onValueChange = { onFieldChange(CalendarDraftField.TITLE, it) },
                    label = { Text(CalendarDraftField.TITLE.label) },
                    singleLine = true,
                    colors = fieldColors,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = AlphaObsidianCard,
                    border = BorderStroke(1.dp, AlphaHairline),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "All day",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            Switch(
                                checked = draft.isAllDay,
                                onCheckedChange = onAllDayChange,
                                colors = SwitchDefaults.colors(
                                    checkedTrackColor = AlphaCobalt,
                                    checkedThumbColor = Color.White,
                                    uncheckedTrackColor = AlphaObsidianRaised,
                                    uncheckedBorderColor = AlphaHairline,
                                ),
                            )
                        }

                        HorizontalDivider(color = AlphaHairline, thickness = 1.dp)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Date",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            StepperChip("-1d") { onShiftDate(-1) }
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = CalendarDateMath.shortDate(draft.startDate),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            StepperChip("+1d") { onShiftDate(1) }
                        }

                        if (!draft.isAllDay) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Start",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                StepperChip("-30m") { onAdjustStartTime(-30) }
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = CalendarDateMath.formatHourMinute(draft.startHour, draft.startMinute),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                StepperChip("+30m") { onAdjustStartTime(30) }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "End",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                StepperChip("-30m") { onAdjustDuration(-30) }
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = CalendarDateMath.formatHourMinute(draft.endHour, draft.endMinute),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                StepperChip("+30m") { onAdjustDuration(30) }
                            }
                        }
                    }
                }

                if (writableCalendars.isNotEmpty() && !draft.isEditing) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "CALENDAR",
                            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(writableCalendars, key = { it.id }) { cal ->
                                val selected = draft.targetCalendarId == cal.id
                                Surface(
                                    onClick = { onSelectCalendar(cal) },
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (selected) AlphaCobalt else AlphaObsidianCard,
                                    border = BorderStroke(1.dp, if (selected) AlphaCobalt else AlphaHairline),
                                ) {
                                    Text(
                                        text = cal.displayName,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (selected) Color.White else MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = draft.location,
                    onValueChange = { onFieldChange(CalendarDraftField.LOCATION, it) },
                    label = { Text(CalendarDraftField.LOCATION.label) },
                    singleLine = true,
                    colors = fieldColors,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = draft.description,
                    onValueChange = { onFieldChange(CalendarDraftField.NOTES, it) },
                    label = { Text(CalendarDraftField.NOTES.label) },
                    minLines = 3,
                    maxLines = 5,
                    colors = fieldColors,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun StepperChip(
    label: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = AlphaObsidianRaised,
        border = BorderStroke(1.dp, AlphaHairline),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = AlphaAccentInk,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

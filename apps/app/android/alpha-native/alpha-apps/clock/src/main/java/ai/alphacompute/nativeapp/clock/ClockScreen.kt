package ai.alphacompute.nativeapp.clock

import ai.alphacompute.nativeapp.common.ui.MaterialPillSearchBar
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.HourglassBottom
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Snooze
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Vibration
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.ZoneId

private val AlphaCobalt = Color(0xFF0000FF)
private val AlphaAccentInk = Color(0xFF8A93FF)
private val AlphaObsidianCard = Color(0xFF0B0B0B)
private val AlphaObsidianRaised = Color(0xFF141414)
private val AlphaHairline = Color(0xFF262626)
private val AlphaOkGreen = Color(0xFF05C853)
private val AlphaSlowRed = Color(0xFFFF6B60)

private val TimerPresetsSec: List<Pair<String, Long>> = listOf(
    "1m" to 60L,
    "3m" to 180L,
    "5m" to 300L,
    "10m" to 600L,
    "15m" to 900L,
    "30m" to 1800L,
    "45m" to 2700L,
    "1h" to 3600L,
)

@Composable
internal fun ClockScreen(
    uiState: ClockUiState,
    onSelectTab: (ClockTab) -> Unit,
    onNewAlarm: () -> Unit,
    onEditAlarm: (String) -> Unit,
    onToggleAlarm: (String) -> Unit,
    onDeleteAlarm: (String) -> Unit,
    onDraftTimeChange: (Long, Int, Int) -> Unit,
    onDraftToggleDay: (Long, Int) -> Unit,
    onDraftLabelChange: (Long, String) -> Unit,
    onDraftVibrateChange: (Long, Boolean) -> Unit,
    onDraftPickRingtone: (Long, String?) -> Unit,
    onDraftSilentRingtone: (Long) -> Unit,
    onDraftSnoozeChange: (Long, Int) -> Unit,
    onCloseAlarmDraft: (Long) -> Unit,
    onSaveAlarmDraft: (Long) -> Unit,
    onDismissRinging: () -> Unit,
    onSnoozeRinging: () -> Unit,
    onUpdateTimerCreator: (Int?, Int?, Int?, String?) -> Unit,
    onStartTimerFromCreator: () -> Unit,
    onStartPresetTimer: (Long, String) -> Unit,
    onPauseTimer: (String) -> Unit,
    onResumeTimer: (String) -> Unit,
    onResetTimer: (String) -> Unit,
    onAddMinuteTimer: (String) -> Unit,
    onDeleteTimer: (String) -> Unit,
    onToggleStopwatch: () -> Unit,
    onLapStopwatch: () -> Unit,
    onResetStopwatch: () -> Unit,
    onOpenAddCity: () -> Unit,
    onCloseAddCity: () -> Unit,
    onCitySearchChange: (String) -> Unit,
    onAddCity: (WorldClockCatalog.CitySpec) -> Unit,
    onRemoveCity: (String) -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    onAskAlpha: (String) -> Unit,
    onDismissStatusBanner: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(uiState.statusBanner) {
        val message = uiState.statusBanner ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        onDismissStatusBanner()
    }

    val ringing = uiState.ringingAlert
    val alarmDraft = uiState.alarmDraft

    when {
        ringing != null -> RingingAlertScreen(
            alert = ringing,
            onDismiss = onDismissRinging,
            onSnooze = onSnoozeRinging,
        )
        alarmDraft != null -> AlarmEditorScreen(
            draft = alarmDraft,
            onTimeChange = { h, m -> onDraftTimeChange(alarmDraft.visit, h, m) },
            onToggleDay = { bit -> onDraftToggleDay(alarmDraft.visit, bit) },
            onLabelChange = { onDraftLabelChange(alarmDraft.visit, it) },
            onVibrateChange = { onDraftVibrateChange(alarmDraft.visit, it) },
            onPickRingtone = { onDraftPickRingtone(alarmDraft.visit, alarmDraft.ringtoneUri) },
            onSilentRingtone = { onDraftSilentRingtone(alarmDraft.visit) },
            onSnoozeChange = { onDraftSnoozeChange(alarmDraft.visit, it) },
            onDelete = { alarmDraft.editingAlarmId?.let(onDeleteAlarm) },
            onClose = { onCloseAlarmDraft(alarmDraft.visit) },
            onSave = { onSaveAlarmDraft(alarmDraft.visit) },
        )
        uiState.showAddCitySheet -> AddWorldCityScreen(
            query = uiState.citySearchQuery,
            existingZones = uiState.worldCities.map { it.city.lowercase() }.toSet(),
            nowEpochMs = uiState.nowEpochMs,
            onQueryChange = onCitySearchChange,
            onSelectCity = onAddCity,
            onClose = onCloseAddCity,
        )
        else -> ClockMainShell(
            uiState = uiState,
            snackbarHostState = snackbarHostState,
            onSelectTab = onSelectTab,
            onNewAlarm = onNewAlarm,
            onEditAlarm = onEditAlarm,
            onToggleAlarm = onToggleAlarm,
            onDeleteAlarm = onDeleteAlarm,
            onUpdateTimerCreator = onUpdateTimerCreator,
            onStartTimerFromCreator = onStartTimerFromCreator,
            onStartPresetTimer = onStartPresetTimer,
            onPauseTimer = onPauseTimer,
            onResumeTimer = onResumeTimer,
            onResetTimer = onResetTimer,
            onAddMinuteTimer = onAddMinuteTimer,
            onDeleteTimer = onDeleteTimer,
            onToggleStopwatch = onToggleStopwatch,
            onLapStopwatch = onLapStopwatch,
            onResetStopwatch = onResetStopwatch,
            onOpenAddCity = onOpenAddCity,
            onRemoveCity = onRemoveCity,
            onOpenExactAlarmSettings = onOpenExactAlarmSettings,
            onAskAlpha = onAskAlpha,
        )
    }
}

internal val CLOCK_ASK_ALPHA_DOCK_CLEARANCE = 84.dp

@Composable
private fun ClockMainShell(
    uiState: ClockUiState,
    snackbarHostState: SnackbarHostState,
    onSelectTab: (ClockTab) -> Unit,
    onNewAlarm: () -> Unit,
    onEditAlarm: (String) -> Unit,
    onToggleAlarm: (String) -> Unit,
    onDeleteAlarm: (String) -> Unit,
    onUpdateTimerCreator: (Int?, Int?, Int?, String?) -> Unit,
    onStartTimerFromCreator: () -> Unit,
    onStartPresetTimer: (Long, String) -> Unit,
    onPauseTimer: (String) -> Unit,
    onResumeTimer: (String) -> Unit,
    onResetTimer: (String) -> Unit,
    onAddMinuteTimer: (String) -> Unit,
    onDeleteTimer: (String) -> Unit,
    onToggleStopwatch: () -> Unit,
    onLapStopwatch: () -> Unit,
    onResetStopwatch: () -> Unit,
    onOpenAddCity: () -> Unit,
    onRemoveCity: (String) -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    onAskAlpha: (String) -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            when (uiState.selectedTab) {
                ClockTab.ALARMS -> FloatingActionButton(
                    onClick = onNewAlarm,
                    containerColor = AlphaCobalt,
                    contentColor = Color.White,
                    shape = CircleShape,
                ) {
                    Icon(imageVector = Icons.Rounded.Add, contentDescription = NEW_ALARM_LABEL)
                }
                ClockTab.WORLD -> FloatingActionButton(
                    onClick = onOpenAddCity,
                    containerColor = AlphaCobalt,
                    contentColor = Color.White,
                    shape = CircleShape,
                ) {
                    Icon(imageVector = Icons.Rounded.Add, contentDescription = ADD_CITY_LABEL)
                }
                else -> Unit
            }
        },
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
                    .navigationBarsPadding()
                    .padding(bottom = CLOCK_ASK_ALPHA_DOCK_CLEARANCE),
            ) {
                HorizontalDivider(color = AlphaHairline, thickness = 1.dp)
                NavigationBar(
                    containerColor = AlphaObsidianCard,
                    tonalElevation = 0.dp,
                    windowInsets = WindowInsets(0, 0, 0, 0),
                ) {
                    for (tab in ClockTab.entries) {
                        val selected = uiState.selectedTab == tab
                        val icon: ImageVector = when (tab) {
                            ClockTab.ALARMS -> Icons.Outlined.Alarm
                            ClockTab.TIMER -> Icons.Outlined.HourglassBottom
                            ClockTab.STOPWATCH -> Icons.Outlined.Timer
                            ClockTab.WORLD -> Icons.Outlined.Public
                        }
                        NavigationBarItem(
                            selected = selected,
                            onClick = { onSelectTab(tab) },
                            icon = { Icon(imageVector = icon, contentDescription = tab.label) },
                            label = { Text(tab.label, style = MaterialTheme.typography.labelSmall) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Color.White,
                                selectedTextColor = AlphaAccentInk,
                                indicatorColor = AlphaCobalt,
                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                        )
                    }
                }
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
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = uiState.selectedTab.label,
                        style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Light),
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    val subtitle = when (uiState.selectedTab) {
                        ClockTab.ALARMS -> uiState.nextScheduledAlarm?.let { next ->
                            "Next alarm ${AlarmScheduleCalculator.formatCountdownUntil(next.nextTriggerEpochMs, uiState.nowEpochMs)}"
                        } ?: "No active alarms"
                        ClockTab.TIMER -> {
                            val running = uiState.timers.count { it.status == TimerStatus.RUNNING }
                            if (running > 0) "$running running" else "Quick countdowns"
                        }
                        ClockTab.STOPWATCH -> if (uiState.stopwatch.isRunning) "Running" else "Ready"
                        ClockTab.WORLD -> ZoneId.systemDefault().id.replace('_', ' ')
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(
                    onClick = {
                        onAskAlpha("Manage my alarms or timers in Alpha Clock")
                    },
                    shape = CircleShape,
                    color = AlphaObsidianRaised,
                    border = BorderStroke(1.dp, AlphaHairline),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AutoAwesome,
                            contentDescription = "Ask Alpha",
                            tint = AlphaAccentInk,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Ask Alpha",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                }
            }

            when (uiState.selectedTab) {
                ClockTab.ALARMS -> AlarmsTabContent(
                    uiState = uiState,
                    onEditAlarm = onEditAlarm,
                    onToggleAlarm = onToggleAlarm,
                    onDeleteAlarm = onDeleteAlarm,
                    onNewAlarm = onNewAlarm,
                    onOpenExactAlarmSettings = onOpenExactAlarmSettings,
                    modifier = Modifier.weight(1f),
                )
                ClockTab.TIMER -> TimerTabContent(
                    uiState = uiState,
                    onUpdateCreator = onUpdateTimerCreator,
                    onStartCreator = onStartTimerFromCreator,
                    onStartPreset = onStartPresetTimer,
                    onPause = onPauseTimer,
                    onResume = onResumeTimer,
                    onReset = onResetTimer,
                    onAddMinute = onAddMinuteTimer,
                    onDelete = onDeleteTimer,
                    modifier = Modifier.weight(1f),
                )
                ClockTab.STOPWATCH -> StopwatchTabContent(
                    stopwatch = uiState.stopwatch,
                    onToggle = onToggleStopwatch,
                    onLap = onLapStopwatch,
                    onReset = onResetStopwatch,
                    modifier = Modifier.weight(1f),
                )
                ClockTab.WORLD -> WorldClockTabContent(
                    uiState = uiState,
                    onOpenAddCity = onOpenAddCity,
                    onRemoveCity = onRemoveCity,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun AlarmsTabContent(
    uiState: ClockUiState,
    onEditAlarm: (String) -> Unit,
    onToggleAlarm: (String) -> Unit,
    onDeleteAlarm: (String) -> Unit,
    onNewAlarm: () -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        if (!uiState.canScheduleExactAlarms) {
            item(key = "exact-alarm-banner") {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = AlphaObsidianCard,
                    border = BorderStroke(1.dp, AlphaAccentInk.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Exact alarm permission recommended",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Allow exact alarms so wakeups fire on the exact second.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = onOpenExactAlarmSettings,
                            border = BorderStroke(1.dp, AlphaAccentInk),
                        ) {
                            Text("Enable", color = AlphaAccentInk)
                        }
                    }
                }
            }
        }

        if (uiState.alarms.isEmpty()) {
            item(key = "alarms-empty") {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = AlphaObsidianCard,
                    border = BorderStroke(1.dp, AlphaHairline),
                    modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Alarm,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(32.dp),
                        )
                        Text(
                            text = "No alarms set",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Tap + to schedule a real Android alarm with repeat days, custom ringtone, and vibration.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        Button(
                            onClick = onNewAlarm,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AlphaCobalt,
                                contentColor = Color.White,
                            ),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Text(NEW_ALARM_LABEL)
                        }
                    }
                }
            }
        } else {
            items(uiState.alarms, key = { it.id }) { alarm ->
                AlarmCard(
                    alarm = alarm,
                    nowEpochMs = uiState.nowEpochMs,
                    onClick = { onEditAlarm(alarm.id) },
                    onToggle = { onToggleAlarm(alarm.id) },
                    onDelete = { onDeleteAlarm(alarm.id) },
                )
            }
        }
    }
}

@Composable
private fun AlarmCard(
    alarm: AlarmRecord,
    nowEpochMs: Long,
    onClick: () -> Unit,
    onToggle: () -> Unit,
    onDelete: () -> Unit,
) {
    val activeAlpha = if (alarm.enabled) 1f else 0.55f
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = AlphaObsidianCard,
        border = BorderStroke(
            width = 1.dp,
            color = if (alarm.enabled) AlphaHairline else AlphaHairline.copy(alpha = 0.6f),
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    if (alarm.label.isNotBlank()) {
                        Text(
                            text = alarm.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (alarm.enabled) AlphaAccentInk else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = AlarmScheduleCalculator.formatAlarmTime(alarm.hour, alarm.minute),
                        fontSize = 36.sp,
                        fontWeight = FontWeight.Light,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = activeAlpha),
                    )
                }
                Switch(
                    checked = alarm.enabled,
                    onCheckedChange = { onToggle() },
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = AlphaCobalt,
                        checkedThumbColor = Color.White,
                        uncheckedTrackColor = AlphaObsidianRaised,
                        uncheckedBorderColor = AlphaHairline,
                    ),
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val repeatText = AlarmScheduleCalculator.formatRepeatSummary(alarm.daysMask)
                    val countdownText = if (alarm.enabled && alarm.nextTriggerEpochMs > 0L) {
                        " - ${AlarmScheduleCalculator.formatCountdownUntil(alarm.nextTriggerEpochMs, nowEpochMs)}"
                    } else {
                        ""
                    }
                    Text(
                        text = "$repeatText$countdownText",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Outlined.MusicNote,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(13.dp),
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(
                                text = alarm.ringtoneTitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (alarm.vibrate) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Outlined.Vibration,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(13.dp),
                                )
                                Spacer(modifier = Modifier.width(3.dp))
                                Text(
                                    text = "Vibrate",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription = "Delete alarm",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun TimerTabContent(
    uiState: ClockUiState,
    onUpdateCreator: (Int?, Int?, Int?, String?) -> Unit,
    onStartCreator: () -> Unit,
    onStartPreset: (Long, String) -> Unit,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onReset: (String) -> Unit,
    onAddMinute: (String) -> Unit,
    onDelete: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val creatorHasDuration = uiState.timerCreatorHours > 0 ||
        uiState.timerCreatorMinutes > 0 ||
        uiState.timerCreatorSeconds > 0

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        item(key = "presets") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "PRESETS",
                    style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.1.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp),
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(TimerPresetsSec, key = { it.first }) { (label, seconds) ->
                        Surface(
                            onClick = { onStartPreset(seconds * 1000L, "$label timer") },
                            shape = RoundedCornerShape(14.dp),
                            color = AlphaObsidianCard,
                            border = BorderStroke(1.dp, AlphaHairline),
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge,
                                color = AlphaAccentInk,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                            )
                        }
                    }
                }
            }
        }

        item(key = "creator") {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = AlphaObsidianCard,
                border = BorderStroke(1.dp, AlphaHairline),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DurationStepperUnit(
                            label = "HRS",
                            value = uiState.timerCreatorHours,
                            onIncrement = { onUpdateCreator((uiState.timerCreatorHours + 1) % 24, null, null, null) },
                            onDecrement = { onUpdateCreator((uiState.timerCreatorHours - 1).mod(24), null, null, null) },
                        )
                        Text(
                            text = ":",
                            fontSize = 30.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        DurationStepperUnit(
                            label = "MIN",
                            value = uiState.timerCreatorMinutes,
                            onIncrement = { onUpdateCreator(null, (uiState.timerCreatorMinutes + 1) % 60, null, null) },
                            onDecrement = { onUpdateCreator(null, (uiState.timerCreatorMinutes - 1).mod(60), null, null) },
                        )
                        Text(
                            text = ":",
                            fontSize = 30.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        DurationStepperUnit(
                            label = "SEC",
                            value = uiState.timerCreatorSeconds,
                            onIncrement = { onUpdateCreator(null, null, (uiState.timerCreatorSeconds + 5) % 60, null) },
                            onDecrement = { onUpdateCreator(null, null, (uiState.timerCreatorSeconds - 5).mod(60), null) },
                        )
                    }

                    OutlinedTextField(
                        value = uiState.timerCreatorLabel,
                        onValueChange = { onUpdateCreator(null, null, null, it) },
                        label = { Text(TIMER_LABEL_FIELD) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AlphaAccentInk,
                            unfocusedBorderColor = AlphaHairline,
                            focusedContainerColor = AlphaObsidianRaised,
                            unfocusedContainerColor = AlphaObsidianRaised,
                            focusedTextColor = MaterialTheme.colorScheme.onSurface,
                            unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                            focusedLabelColor = AlphaAccentInk,
                            unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            cursorColor = AlphaAccentInk,
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Button(
                        onClick = onStartCreator,
                        enabled = creatorHasDuration,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AlphaCobalt,
                            contentColor = Color.White,
                            disabledContainerColor = AlphaObsidianRaised,
                            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(START_TIMER_LABEL)
                    }
                }
            }
        }

        if (uiState.timers.isNotEmpty()) {
            item(key = "active-timers-label") {
                Text(
                    text = "ACTIVE TIMERS",
                    style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.1.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, top = 4.dp),
                )
            }
            items(uiState.timers, key = { it.id }) { timer ->
                TimerCard(
                    timer = timer,
                    onPause = { onPause(timer.id) },
                    onResume = { onResume(timer.id) },
                    onReset = { onReset(timer.id) },
                    onAddMinute = { onAddMinute(timer.id) },
                    onDelete = { onDelete(timer.id) },
                )
            }
        }
    }
}

@Composable
private fun DurationStepperUnit(
    label: String,
    value: Int,
    onIncrement: () -> Unit,
    onDecrement: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
            onClick = onIncrement,
            shape = CircleShape,
            color = AlphaObsidianRaised,
            border = BorderStroke(1.dp, AlphaHairline),
            modifier = Modifier.size(38.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text("+", color = AlphaAccentInk, fontSize = 18.sp, fontWeight = FontWeight.Medium)
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = value.toString().padStart(2, '0'),
            fontSize = 36.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Light,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Surface(
            onClick = onDecrement,
            shape = CircleShape,
            color = AlphaObsidianRaised,
            border = BorderStroke(1.dp, AlphaHairline),
            modifier = Modifier.size(38.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text("-", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 18.sp)
            }
        }
    }
}

@Composable
private fun TimerCard(
    timer: TimerRecord,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onReset: () -> Unit,
    onAddMinute: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = AlphaObsidianCard,
        border = BorderStroke(
            1.dp,
            if (timer.status == TimerStatus.RUNNING) AlphaAccentInk.copy(alpha = 0.65f) else AlphaHairline,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = timer.label.ifBlank { "Timer" },
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = timer.status.name.lowercase().replaceFirstChar { it.uppercase() },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (timer.status == TimerStatus.RUNNING) AlphaAccentInk else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.width(6.dp))
                IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Delete timer",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Text(
                text = AlarmScheduleCalculator.formatTimerDuration(timer.remainingMs),
                fontSize = 44.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Light,
                color = MaterialTheme.colorScheme.onSurface,
            )

            LinearProgressIndicator(
                progress = { timer.progress },
                color = AlphaAccentInk,
                trackColor = AlphaObsidianRaised,
                modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = if (timer.status == TimerStatus.RUNNING) onPause else onResume,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (timer.status == TimerStatus.RUNNING) AlphaObsidianRaised else AlphaCobalt,
                        contentColor = Color.White,
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = if (timer.status == TimerStatus.RUNNING) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (timer.status == TimerStatus.RUNNING) "Pause" else "Start")
                }

                OutlinedButton(
                    onClick = onAddMinute,
                    border = BorderStroke(1.dp, AlphaHairline),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Text("+1:00", color = AlphaAccentInk)
                }

                OutlinedButton(
                    onClick = onReset,
                    border = BorderStroke(1.dp, AlphaHairline),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = "Reset timer",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun StopwatchTabContent(
    stopwatch: StopwatchState,
    onToggle: () -> Unit,
    onLap: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(modifier = Modifier.height(14.dp))

        Surface(
            shape = RoundedCornerShape(24.dp),
            color = AlphaObsidianCard,
            border = BorderStroke(
                width = 1.dp,
                color = if (stopwatch.isRunning) AlphaAccentInk.copy(alpha = 0.7f) else AlphaHairline,
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(vertical = 36.dp, horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = AlarmScheduleCalculator.formatStopwatch(stopwatch.currentElapsedMs),
                    fontSize = 52.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Light,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                if (stopwatch.laps.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "${stopwatch.laps.size} lap(s) recorded",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(18.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (stopwatch.isRunning) {
                OutlinedButton(
                    onClick = onLap,
                    border = BorderStroke(1.dp, AlphaHairline),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.weight(1f).height(52.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Flag,
                        contentDescription = null,
                        tint = AlphaAccentInk,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(LAP_STOPWATCH_LABEL, color = MaterialTheme.colorScheme.onSurface)
                }
            } else if (stopwatch.currentElapsedMs > 0L) {
                OutlinedButton(
                    onClick = onReset,
                    border = BorderStroke(1.dp, AlphaHairline),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.weight(1f).height(52.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(RESET_STOPWATCH_LABEL, color = MaterialTheme.colorScheme.onSurface)
                }
            }

            Button(
                onClick = onToggle,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (stopwatch.isRunning) AlphaObsidianRaised else AlphaCobalt,
                    contentColor = Color.White,
                ),
                border = if (stopwatch.isRunning) BorderStroke(1.dp, AlphaHairline) else null,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.weight(1f).height(52.dp),
            ) {
                Icon(
                    imageVector = if (stopwatch.isRunning) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (stopwatch.isRunning) PAUSE_STOPWATCH_LABEL else START_STOPWATCH_LABEL)
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        if (stopwatch.laps.isNotEmpty()) {
            val fastest = stopwatch.fastestLapNumber
            val slowest = stopwatch.slowestLapNumber
            LazyColumn(
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                items(stopwatch.laps, key = { it.number }) { lap ->
                    val accentColor = when (lap.number) {
                        fastest -> AlphaOkGreen
                        slowest -> AlphaSlowRed
                        else -> MaterialTheme.colorScheme.onSurface
                    }
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = AlphaObsidianCard,
                        border = BorderStroke(1.dp, AlphaHairline),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Lap ${lap.number}",
                                style = MaterialTheme.typography.titleSmall,
                                color = accentColor,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "+${AlarmScheduleCalculator.formatStopwatch(lap.lapDurationMs)}",
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.bodyMedium,
                                color = accentColor,
                            )
                            Spacer(modifier = Modifier.width(16.dp))
                            Text(
                                text = AlarmScheduleCalculator.formatStopwatch(lap.totalElapsedMs),
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WorldClockTabContent(
    uiState: ClockUiState,
    onOpenAddCity: () -> Unit,
    onRemoveCity: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val localZone = remember { ZoneId.systemDefault() }
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        item(key = "local-hero") {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = AlphaObsidianCard,
                border = BorderStroke(1.dp, AlphaHairline),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(22.dp)) {
                    Text(
                        text = "LOCAL TIME",
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp),
                        color = AlphaAccentInk,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = AlarmScheduleCalculator.formatWorldTime(uiState.nowEpochMs, localZone.id),
                        fontSize = 44.sp,
                        fontWeight = FontWeight.Light,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = AlarmScheduleCalculator.formatLocalDate(uiState.nowEpochMs, localZone),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (uiState.worldCities.isEmpty()) {
            item(key = "world-empty") {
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
                        Text(
                            text = "Track time across time zones",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Add cities around the world to compare live local times at a glance.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        OutlinedButton(
                            onClick = onOpenAddCity,
                            border = BorderStroke(1.dp, AlphaHairline),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Text(ADD_CITY_LABEL, color = AlphaAccentInk)
                        }
                    }
                }
            }
        } else {
            items(uiState.worldCities, key = { it.id }) { city ->
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = AlphaObsidianCard,
                    border = BorderStroke(1.dp, AlphaHairline),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = city.city,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = AlarmScheduleCalculator.formatWorldOffsetRelative(
                                    epochMs = uiState.nowEpochMs,
                                    targetZoneId = city.timeZoneId,
                                    localZone = localZone,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = AlarmScheduleCalculator.formatWorldTime(uiState.nowEpochMs, city.timeZoneId),
                            fontSize = 26.sp,
                            fontWeight = FontWeight.Light,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        IconButton(onClick = { onRemoveCity(city.id) }, modifier = Modifier.size(32.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Remove ${city.city}",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AlarmEditorScreen(
    draft: AlarmDraft,
    onTimeChange: (Int, Int) -> Unit,
    onToggleDay: (Int) -> Unit,
    onLabelChange: (String) -> Unit,
    onVibrateChange: (Boolean) -> Unit,
    onPickRingtone: () -> Unit,
    onSilentRingtone: () -> Unit,
    onSnoozeChange: (Int) -> Unit,
    onDelete: () -> Unit,
    onClose: () -> Unit,
    onSave: () -> Unit,
) {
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
                        contentDescription = CANCEL_ALARM_LABEL,
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (draft.isEditing) "Edit alarm" else "New alarm",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = onSave,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AlphaCobalt,
                        contentColor = Color.White,
                    ),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Icon(imageVector = Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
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
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = AlphaObsidianCard,
                    border = BorderStroke(1.dp, AlphaHairline),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = AlarmScheduleCalculator.formatAlarmTime(draft.hour, draft.minute),
                            fontSize = 48.sp,
                            fontWeight = FontWeight.Light,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            EditorTimeStepChip("-1h") { onTimeChange(draft.hour - 1, draft.minute) }
                            EditorTimeStepChip("+1h") { onTimeChange(draft.hour + 1, draft.minute) }
                            EditorTimeStepChip("-5m") { onTimeChange(draft.hour, draft.minute - 5) }
                            EditorTimeStepChip("+5m") { onTimeChange(draft.hour, draft.minute + 5) }
                            EditorTimeStepChip("-1m") { onTimeChange(draft.hour, draft.minute - 1) }
                            EditorTimeStepChip("+1m") { onTimeChange(draft.hour, draft.minute + 1) }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val isAm = draft.hour < 12
                            Surface(
                                onClick = { if (!isAm) onTimeChange(draft.hour - 12, draft.minute) },
                                shape = RoundedCornerShape(12.dp),
                                color = if (isAm) AlphaCobalt else AlphaObsidianRaised,
                                border = BorderStroke(1.dp, if (isAm) AlphaCobalt else AlphaHairline),
                            ) {
                                Text(
                                    text = "AM",
                                    color = if (isAm) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.labelLarge,
                                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                                )
                            }
                            Surface(
                                onClick = { if (isAm) onTimeChange(draft.hour + 12, draft.minute) },
                                shape = RoundedCornerShape(12.dp),
                                color = if (!isAm) AlphaCobalt else AlphaObsidianRaised,
                                border = BorderStroke(1.dp, if (!isAm) AlphaCobalt else AlphaHairline),
                            ) {
                                Text(
                                    text = "PM",
                                    color = if (!isAm) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.labelLarge,
                                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                                )
                            }
                        }
                    }
                }

                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = AlphaObsidianCard,
                    border = BorderStroke(1.dp, AlphaHairline),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "Repeat: ${AlarmScheduleCalculator.formatRepeatSummary(draft.daysMask)}",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            for ((bit, label) in AlarmScheduleCalculator.dayLabels) {
                                val selected = (draft.daysMask and bit) != 0
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(CircleShape)
                                        .background(if (selected) AlphaCobalt else AlphaObsidianRaised)
                                        .border(1.dp, if (selected) AlphaCobalt else AlphaHairline, CircleShape)
                                        .clickable { onToggleDay(bit) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = draft.label,
                    onValueChange = onLabelChange,
                    label = { Text(ALARM_LABEL_FIELD) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = AlphaAccentInk,
                        unfocusedBorderColor = AlphaHairline,
                        focusedContainerColor = AlphaObsidianCard,
                        unfocusedContainerColor = AlphaObsidianCard,
                        focusedTextColor = MaterialTheme.colorScheme.onSurface,
                        unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                        focusedLabelColor = AlphaAccentInk,
                        unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        cursorColor = AlphaAccentInk,
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = AlphaObsidianCard,
                    border = BorderStroke(1.dp, AlphaHairline),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onPickRingtone() }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.MusicNote,
                                contentDescription = null,
                                tint = AlphaAccentInk,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Ringtone", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                                Text(draft.ringtoneTitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            EditorTimeStepChip("Silent") { onSilentRingtone() }
                        }

                        HorizontalDivider(color = AlphaHairline, thickness = 1.dp)

                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Vibration,
                                contentDescription = null,
                                tint = AlphaAccentInk,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = "Vibrate",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            Switch(
                                checked = draft.vibrate,
                                onCheckedChange = onVibrateChange,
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
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Snooze,
                                contentDescription = null,
                                tint = AlphaAccentInk,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = "Snooze",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                for (mins in listOf(5, 10, 15)) {
                                    val chosen = draft.snoozeMinutes == mins
                                    Surface(
                                        onClick = { onSnoozeChange(mins) },
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (chosen) AlphaCobalt else AlphaObsidianRaised,
                                        border = BorderStroke(1.dp, if (chosen) AlphaCobalt else AlphaHairline),
                                    ) {
                                        Text(
                                            text = "${mins}m",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (chosen) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (draft.isEditing) {
                    OutlinedButton(
                        onClick = onDelete,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth().height(46.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Delete,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Delete alarm", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@Composable
private fun EditorTimeStepChip(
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
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun AddWorldCityScreen(
    query: String,
    existingZones: Set<String>,
    nowEpochMs: Long,
    onQueryChange: (String) -> Unit,
    onSelectCity: (WorldClockCatalog.CitySpec) -> Unit,
    onClose: () -> Unit,
) {
    val matches = remember(query) { WorldClockCatalog.search(query) }

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = CANCEL_ALARM_LABEL,
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Add city",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }

            MaterialPillSearchBar(
                query = query,
                onQueryChange = onQueryChange,
                placeholder = SEARCH_CITY_LABEL,
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .border(1.dp, AlphaHairline, CircleShape),
            )

            Spacer(modifier = Modifier.height(10.dp))

            LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f),
            ) {
                items(matches, key = { "${it.city}-${it.timeZoneId}" }) { city ->
                    val alreadyAdded = city.city.lowercase() in existingZones
                    Surface(
                        onClick = { onSelectCity(city) },
                        shape = RoundedCornerShape(14.dp),
                        color = AlphaObsidianCard,
                        border = BorderStroke(1.dp, AlphaHairline),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = city.city,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "${city.region} | ${city.timeZoneId}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                text = if (alreadyAdded) "Added" else AlarmScheduleCalculator.formatWorldTime(nowEpochMs, city.timeZoneId),
                                style = MaterialTheme.typography.labelLarge,
                                color = if (alreadyAdded) MaterialTheme.colorScheme.onSurfaceVariant else AlphaAccentInk,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RingingAlertScreen(
    alert: RingingAlert,
    onDismiss: () -> Unit,
    onSnooze: () -> Unit,
) {
    Surface(
        color = Color.Black,
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Spacer(modifier = Modifier.height(24.dp))

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    modifier = Modifier
                        .size(88.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF141736))
                        .border(2.dp, AlphaAccentInk, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.NotificationsActive,
                        contentDescription = null,
                        tint = AlphaAccentInk,
                        modifier = Modifier.size(38.dp),
                    )
                }
                Spacer(modifier = Modifier.height(24.dp))
                Text(
                    text = alert.subtitle,
                    fontSize = 52.sp,
                    fontWeight = FontWeight.Light,
                    color = Color.White,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = alert.title,
                    style = MaterialTheme.typography.headlineSmall,
                    color = AlphaAccentInk,
                )
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
                    onClick = onDismiss,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AlphaCobalt,
                        contentColor = Color.White,
                    ),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                ) {
                    Text(DISMISS_ALERT_LABEL, style = MaterialTheme.typography.titleMedium)
                }
                OutlinedButton(
                    onClick = onSnooze,
                    border = BorderStroke(1.dp, AlphaHairline),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) {
                    Text(
                        text = if (alert.kind == RingingAlert.Kind.ALARM) SNOOZE_ALERT_LABEL else "+1 min",
                        style = MaterialTheme.typography.titleSmall,
                        color = Color.White,
                    )
                }
            }
        }
    }
}

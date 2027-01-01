package ai.alphacompute.nativeapp.clock

import ai.alphacompute.nativeapp.common.screen.CLEAR_SEARCH_LABEL
import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.screen.ScreenDock
import ai.alphacompute.nativeapp.common.screen.SearchPillFrames
import ai.alphacompute.nativeapp.common.screen.containsScreenRow
import ai.alphacompute.nativeapp.common.screen.showsGroup
import ai.alphacompute.nativeapp.common.screen.showsItem
import ai.alphacompute.nativeapp.common.ui.rememberAppBarOwnerInsets
import ai.alphacompute.nativeapp.common.ui.MaterialPillSearchBar
import ai.alphacompute.nativeui.theme.LocalAlphaDarkTheme
import android.content.res.Configuration
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.NightsStay
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.ZoneId

internal val CLOCK_ASK_ALPHA_DOCK_CLEARANCE = 108.dp

internal val Configuration.clockDock: ScreenDock
    get() = if (orientation == Configuration.ORIENTATION_LANDSCAPE) ScreenDock.WIDE else ScreenDock.WIDE_ABOVE_BAR

@Composable
private fun Modifier.clockDockPadding(visit: Any) =
    windowInsetsPadding(rememberAppBarOwnerInsets(visit, LocalConfiguration.current.clockDock))

internal val LocalClockScreenMounts = staticCompositionLocalOf<ClockScreenMounts?> { null }

internal class ClockControlMount(val label: String, val row: ClockRow?, val current: State<Boolean>?)

private fun LayoutCoordinates.popupBounds(root: View, rowBottom: Float): Rect? {
    val start = localToScreen(Offset.Zero)
    val end = localToScreen(Offset(size.width.toFloat(), size.height.toFloat()))
    if (!start.isSpecified || !end.isSpecified || !root.isShown) return null
    val window = android.graphics.Rect()
    root.getWindowVisibleDisplayFrame(window)
    val origin = IntArray(2)
    root.getLocationOnScreen(origin)
    val viewport = Rect(window.left.toFloat(), window.top.toFloat(), window.right.toFloat(), window.bottom.toFloat())
    return Rect(start.x, start.y, end.x, end.y).takeIf { viewport.containsScreenRow(it, origin[1] + rowBottom) }
}

internal class ClockScreenMounts(private val changed: () -> Unit) {
    private val controls = mutableMapOf<ClockControlMount, LayoutCoordinates>()
    private val fieldText = mutableMapOf<String, String>()
    private val covers = mutableSetOf<Any>()
    private val searchFrames = SearchPillFrames<ClockScreenPage.CityPicker> { it.query }

    val covered: Boolean get() = covers.isNotEmpty()

    fun visibleControls(page: ClockScreenPage, rowBottom: Float, root: View): Map<String, Any> = buildMap {
        val menu = page as? ClockScreenPage.AlarmOptions
        for ((token, placement) in controls) {
            val label = token.label
            if (menu != null && token.row != menu.row) continue
            if (!placement.isAttached || token.current?.value == false) continue
            val bounds = placement.boundsInWindow()
            val inWindow = placement.size.width > 0 && placement.size.height > 0 &&
                bounds.width + 1 >= placement.size.width && bounds.height + 1 >= placement.size.height
            if (!inWindow) continue
            val popup = menu != null && (label == menu.marker || label == EDIT_ALARM_OPTION)
            val visible = if (popup) {
                placement.popupBounds(root, rowBottom) ?: continue
            } else bounds.takeIf { it.bottom <= rowBottom } ?: continue
            val row = token.row
            if (row != null) {
                if (menu == null && row.page != page) continue
                if (!popup && row.label != label && (row !is TimerRow || row.cardKey != label) &&
                    (row !is AlarmRow || row.optionsLabel != label)) continue
                if (put(label, token to visible) != null) {
                    clear()
                    return@buildMap
                }
                continue
            }
            when (label) {
                ALARM_LABEL_FIELD -> if (page is ClockScreenPage.Alarm && fieldText[label] == page.draft.label) put(label, token)
                TIMER_LABEL_FIELD -> if (page is ClockScreenPage.TimerDraft && fieldText[label] == page.label) put(label, token)
                SEARCH_CITY_LABEL -> if (page is ClockScreenPage.CityPicker) {
                    val search = searchFrames.capture(page) ?: continue
                    put(label, token)
                    if (search.clearVisible) put(CLEAR_SEARCH_LABEL, token)
                }
                else -> put(label, token)
            }
        }
    }

    fun placed(token: ClockControlMount, placement: LayoutCoordinates) {
        controls[token] = placement
        changed()
    }

    fun remove(token: ClockControlMount) {
        controls.remove(token) ?: return
        fieldText.remove(token.label)
        changed()
    }

    fun textLaidOut(label: String, value: String) {
        fieldText[label] = value
        changed()
    }

    fun citySearchPlaced(pill: MountedSearchPill, placed: Boolean) {
        searchFrames.placed(pill, placed)
        changed()
    }

    fun foregroundChanged(visible: Boolean) {
        searchFrames.foregroundChanged(visible)
    }

    fun cover(token: Any, visible: Boolean) {
        if (if (visible) covers.add(token) else covers.remove(token)) changed()
    }
}

private class DrawnPlacement {
    var coordinates: LayoutCoordinates? = null
    var drawn = false
}

private data class ClockDrawingKey(val label: String, val row: ClockRow?, val drawing: Any?)

@Composable
private fun Modifier.clockControl(
    label: String,
    row: ClockRow? = null,
    drawing: Any? = null,
    current: (() -> Boolean)? = null,
): Modifier {
    val mounts = LocalClockScreenMounts.current ?: return this
    val visible = if (current == null) null else {
        val check = rememberUpdatedState(current)
        remember { derivedStateOf { check.value() } }
    }
    if (visible?.value == false) return this
    val token = remember(ClockDrawingKey(label, row, drawing), visible) { ClockControlMount(label, row, visible) }
    DisposableEffect(mounts, token) {
        onDispose { mounts.remove(token) }
    }
    if (drawing == null) return onGloballyPositioned { mounts.placed(token, it) }
    val layout = remember(token) { DrawnPlacement() }
    return onGloballyPositioned {
        layout.coordinates = it
        if (layout.drawn) mounts.placed(token, it)
    }.drawWithContent {
        drawContent()
        if (!layout.drawn) {
            layout.drawn = true
            layout.coordinates?.let { mounts.placed(token, it) }
        }
    }
}

@Composable
internal fun ClockMenuCover(visible: Boolean) {
    val mounts = LocalClockScreenMounts.current ?: return
    val token = remember { Any() }
    DisposableEffect(mounts, token, visible) {
        mounts.cover(token, visible)
        onDispose { mounts.cover(token, false) }
    }
}

private val AlphaElectricBlue = Color(0xFF0000FF)

@Immutable
private data class ClockPalette(
    val isDark: Boolean,
    val background: Color,
    val foreground: Color,
    val secondary: Color,
    val popover: Color,
    val accent: Color,
    val mutedForeground: Color,
    val border: Color,
    val input: Color,
    val ok: Color,
    val warn: Color,
    val destructive: Color,
    val info: Color,
)

@Composable
private fun rememberClockPalette(): ClockPalette {
    val isDark = LocalAlphaDarkTheme.current ?: isSystemInDarkTheme()
    return remember(isDark) {
        if (isDark) {
            ClockPalette(
                isDark = true,
                background = Color(0xFF000000),
                foreground = Color(0xFFFFFFFF),
                secondary = Color(0xFF151515),
                popover = Color(0xFF121212),
                accent = Color(0xFF262626),
                mutedForeground = Color(0xFF9A9A9A),
                border = Color(0xFF262626),
                input = Color(0xFF525252),
                ok = Color(0xFF05C853),
                warn = Color(0xFFE8A200),
                destructive = Color(0xFFFF453A),
                info = Color(0xFF3B82F6),
            )
        } else {
            ClockPalette(
                isDark = false,
                background = Color(0xFFFFFFFF),
                foreground = Color(0xFF000000),
                secondary = Color(0xFFF3F3F3),
                popover = Color(0xFFFFFFFF),
                accent = Color(0xFFE6E6E6),
                mutedForeground = Color(0xFF666666),
                border = Color(0xFFE5E5E5),
                input = Color(0xFF9E9E9E),
                ok = Color(0xFF147A38),
                warn = Color(0xFF8F5A00),
                destructive = Color(0xFFD93025),
                info = Color(0xFF0000B8),
            )
        }
    }
}

private val TabOrder: List<ClockTab> = listOf(
    ClockTab.WORLD,
    ClockTab.ALARMS,
    ClockTab.TIMER,
    ClockTab.STOPWATCH,
)


internal fun clockAccountHeaderLabel(accountActive: Boolean): String? =
    if (accountActive) "Alpha Clock" else null

@Composable
internal fun ClockScreen(
    uiState: ClockUiState,
    onSelectTab: (ClockTab) -> Unit,
    onNewAlarm: () -> Unit,
    onEditAlarm: (String) -> Unit,
    onOpenAlarmOptions: (AlarmRow) -> Unit,
    onCloseAlarmOptions: (ClockScreenPage.AlarmOptions) -> Boolean,
    onToggleAlarm: (AlarmRecord) -> Unit,
    onAcknowledgeMissed: (AlarmRecord) -> Unit,
    onDeleteAlarm: (AlarmDeletion) -> Unit,
    onDraftTimeChange: (Long, Int, Int) -> Unit,
    onDraftToggleDay: (Long, Int) -> Unit,
    onDraftSetDaysMask: (Long, Int) -> Unit,
    onDraftLabelChange: (Long, String) -> Unit,
    onDraftVibrateChange: (Long, Boolean) -> Unit,
    onDraftPickRingtone: (Long, String?) -> Unit,
    onDraftSilentRingtone: (Long) -> Unit,
    onOpenSnooze: (Long) -> Unit,
    onFinishSnooze: (Long, Int?) -> Unit,
    onCloseAlarmDraft: (Long) -> Unit,
    onSaveAlarmDraft: (Long) -> Unit,
    ringMuted: Boolean,
    onMuteRinging: () -> Unit,
    onDismissRinging: () -> Unit,
    onSnoozeRinging: () -> Unit,
    onOpenTimerCreator: () -> Unit,
    onCloseTimerCreator: () -> Unit,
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
    onAddCity: (CityResult) -> Unit,
    onOpenCityOptions: (CityRow) -> Unit,
    onCloseCityOptions: (ClockScreenPage.CityOptions) -> Unit,
    onRemoveCity: (ClockScreenPage.CityOptions) -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    onDismissStatusBanner: () -> Unit,
    onOpenAccount: (() -> Unit)? = null,
    onBackToClock: (() -> Unit)? = null,
    accountActive: Boolean = false,
    privateRing: Boolean = false,
) {
    val palette = rememberClockPalette()
    val snackbarHostState = remember { SnackbarHostState() }
    val timerVisit = uiState.timerCreatorVisit?.takeIf { uiState.selectedTab == ClockTab.TIMER }

    LaunchedEffect(uiState.statusBanner) {
        val message = uiState.statusBanner ?: return@LaunchedEffect
        val isRoutineSuccess = message.startsWith("Timer started") ||
            message.startsWith("Alarm set") ||
            message.startsWith("Added ") ||
            message.startsWith("Removed ")
        if (!isRoutineSuccess) {
            snackbarHostState.showSnackbar(message)
        }
        onDismissStatusBanner()
    }

    BackHandler(enabled = timerVisit != null && uiState.ringingAlert == null &&
        uiState.alarmDraft == null && !uiState.showAddCitySheet,
        onBack = onCloseTimerCreator,
    )

    val ringing = uiState.ringingAlert
    val alarmDraft = uiState.alarmDraft
    val picker = uiState.cityPicker

    BackHandler(enabled = ringing != null && uiState.hasOpenEditor) {}

    when {
        ringing != null -> RingingAlertScreen(
            alert = if (privateRing) ringing.copy(
                title = if (ringing.kind == RingingAlert.Kind.ALARM) "Alpha alarm" else "Alpha timer",
            ) else ringing,
            muted = ringMuted,
            onMute = onMuteRinging,
            onDismiss = onDismissRinging,
            onSnooze = onSnoozeRinging,
        )
        timerVisit != null && alarmDraft == null && !uiState.showAddCitySheet -> NewTimerPage(
            visit = timerVisit,
            uiState = uiState,
            palette = palette,
            onUpdateCreator = onUpdateTimerCreator,
            onBack = onCloseTimerCreator,
            onStart = onStartTimerFromCreator,
        )
        else -> Box(modifier = Modifier.fillMaxSize()) {
            ClockMainShell(
                uiState = uiState,
                palette = palette,
                onSelectTab = onSelectTab,
                onNewAlarm = onNewAlarm,
                onEditAlarm = onEditAlarm,
                onOpenAlarmOptions = onOpenAlarmOptions,
                onCloseAlarmOptions = onCloseAlarmOptions,
                onToggleAlarm = onToggleAlarm,
                onAcknowledgeMissed = onAcknowledgeMissed,
                onDeleteAlarm = onDeleteAlarm,
                onOpenNewTimerPage = onOpenTimerCreator,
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
                onOpenCityOptions = onOpenCityOptions,
                onCloseCityOptions = onCloseCityOptions,
                onRemoveCity = onRemoveCity,
                onOpenExactAlarmSettings = onOpenExactAlarmSettings,
                onOpenAccount = onOpenAccount,
                onBackToClock = onBackToClock,
                accountActive = accountActive,
            )

            if (alarmDraft != null) {
                AlarmEditorSheetOverlay(
                    draft = alarmDraft,
                    nowEpochMs = uiState.nowEpochMs,
                    palette = palette,
                    onTimeChange = { h, m -> onDraftTimeChange(alarmDraft.visit, h, m) },
                    onToggleDay = { bit -> onDraftToggleDay(alarmDraft.visit, bit) },
                    onSetDaysMask = { mask -> onDraftSetDaysMask(alarmDraft.visit, mask) },
                    onLabelChange = { onDraftLabelChange(alarmDraft.visit, it) },
                    onVibrateChange = { onDraftVibrateChange(alarmDraft.visit, it) },
                    onPickRingtone = { onDraftPickRingtone(alarmDraft.visit, alarmDraft.ringtoneUri) },
                    onSilentRingtone = { onDraftSilentRingtone(alarmDraft.visit) },
                    onOpenSnooze = { onOpenSnooze(alarmDraft.visit) },
                    onDelete = {
                        alarmDraft.original?.let { onDeleteAlarm(AlarmDeletion(it, alarmDraft.visit)) }
                    },
                    onClose = { onCloseAlarmDraft(alarmDraft.visit) },
                    onSave = { onSaveAlarmDraft(alarmDraft.visit) },
                )
                alarmDraft.snoozeVisit?.let { picker ->
                    SnoozePicker(palette, alarmDraft.snoozeMinutes) { onFinishSnooze(picker, it) }
                }
            } else if (picker != null) {
                AddWorldCitySheetOverlay(
                    picker = picker,
                    nowEpochMs = uiState.nowEpochMs,
                    palette = palette,
                    onQueryChange = onCitySearchChange,
                    onSelectCity = onAddCity,
                    onClose = onCloseAddCity,
                )
            }
        }
    }
    if (ringing == null && snackbarHostState.currentSnackbarData != null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.clockDockPadding(Unit),
            ) { data ->
                Snackbar(
                    snackbarData = data,
                    shape = RoundedCornerShape(16.dp),
                    containerColor = palette.secondary,
                    contentColor = palette.foreground,
                )
            }
        }
    }
}

@Composable
private fun ClockAccessRow(
    palette: ClockPalette,
    message: String,
    actionLabel: String,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = palette.warn.copy(alpha = 0.14f),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = message,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = palette.foreground,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onClick) {
                Text(
                    text = actionLabel,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.foreground,
                )
            }
        }
    }
}

@Composable
private fun ClockMainShell(
    uiState: ClockUiState,
    palette: ClockPalette,
    onSelectTab: (ClockTab) -> Unit,
    onNewAlarm: () -> Unit,
    onEditAlarm: (String) -> Unit,
    onOpenAlarmOptions: (AlarmRow) -> Unit,
    onCloseAlarmOptions: (ClockScreenPage.AlarmOptions) -> Boolean,
    onToggleAlarm: (AlarmRecord) -> Unit,
    onAcknowledgeMissed: (AlarmRecord) -> Unit,
    onDeleteAlarm: (AlarmDeletion) -> Unit,
    onOpenNewTimerPage: () -> Unit,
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
    onOpenCityOptions: (CityRow) -> Unit,
    onCloseCityOptions: (ClockScreenPage.CityOptions) -> Unit,
    onRemoveCity: (ClockScreenPage.CityOptions) -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    onOpenAccount: (() -> Unit)?,
    onBackToClock: (() -> Unit)?,
    accountActive: Boolean,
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
                .clockDockPadding(Unit),
        ) {
            if (!uiState.canScheduleExactAlarms && (uiState.selectedTab == ClockTab.ALARMS || uiState.selectedTab == ClockTab.TIMER)) {
                ClockAccessRow(palette, "Exact alarms off", "Open settings", onOpenExactAlarmSettings)
            }

            clockAccountHeaderLabel(accountActive)?.let { sourceLabel ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 4.dp, end = 16.dp, top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IconButton(
                        onClick = { onBackToClock?.invoke() },
                        enabled = onBackToClock != null,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                            contentDescription = "Back to Clock",
                            tint = palette.foreground,
                        )
                    }
                    Text(
                        text = sourceLabel,
                        color = palette.mutedForeground,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BoxWithConstraints(Modifier.weight(1f)) {
                    val scale = LocalDensity.current.fontScale
                    ClockTabsBar(
                        selectedTab = uiState.selectedTab,
                        palette = palette,
                        onSelectTab = onSelectTab,
                        showLabels = maxWidth >= 236.dp * scale,
                        showIcons = maxWidth >= 350.dp * scale || maxWidth < 236.dp * scale,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            Spacer(modifier = Modifier.height(12.dp))

            when (uiState.selectedTab) {
                ClockTab.WORLD -> WorldClockTabContent(
                    uiState = uiState,
                    onOpenAccount = onOpenAccount,
                    palette = palette,
                    onOpenAddCity = onOpenAddCity,
                    onOpenCityOptions = onOpenCityOptions,
                    onCloseCityOptions = onCloseCityOptions,
                    onRemoveCity = onRemoveCity,
                    modifier = Modifier.weight(1f),
                )
                ClockTab.ALARMS -> AlarmsTabContent(
                    uiState = uiState,
                    onOpenAccount = onOpenAccount,
                    palette = palette,
                    onEditAlarm = onEditAlarm,
                    onOpenAlarmOptions = onOpenAlarmOptions,
                    onCloseAlarmOptions = onCloseAlarmOptions,
                    onToggleAlarm = onToggleAlarm,
                    onAcknowledgeMissed = onAcknowledgeMissed,
                    onDeleteAlarm = onDeleteAlarm,
                    onNewAlarm = onNewAlarm,
                    modifier = Modifier.weight(1f),
                )
                ClockTab.TIMER -> TimerTabContent(
                    uiState = uiState,
                    onOpenAccount = onOpenAccount,
                    palette = palette,
                    onOpenNewTimerPage = onOpenNewTimerPage,
                    onStartPreset = onStartPresetTimer,
                    onPause = onPauseTimer,
                    onResume = onResumeTimer,
                    onReset = onResetTimer,
                    onAddMinute = onAddMinuteTimer,
                    onDelete = onDeleteTimer,
                    modifier = Modifier.weight(1f),
                )
                ClockTab.STOPWATCH -> StopwatchTabContent(
                    onOpenAccount = onOpenAccount,
                    stopwatch = uiState.stopwatch,
                    palette = palette,
                    onToggle = onToggleStopwatch,
                    onLap = onLapStopwatch,
                    onReset = onResetStopwatch,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun ClockTabsBar(
    showLabels: Boolean,
    showIcons: Boolean,
    selectedTab: ClockTab,
    palette: ClockPalette,
    onSelectTab: (ClockTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = CircleShape,
        color = palette.secondary,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            for (tab in TabOrder) {
                val selected = tab == selectedTab
                val icon: ImageVector = when (tab) {
                    ClockTab.WORLD -> Icons.Outlined.Public
                    ClockTab.ALARMS -> Icons.Outlined.Alarm
                    ClockTab.TIMER -> Icons.Outlined.Timer
                    ClockTab.STOPWATCH -> Icons.Outlined.Speed
                }
                val bg = if (selected) palette.foreground else Color.Transparent
                val fg = if (selected) palette.background else palette.mutedForeground
                val weight = if (tab == ClockTab.STOPWATCH) 1.28f else 0.92f
                Box(
                    modifier = Modifier
                        .weight(weight)
                        .height(42.dp)
                        .clip(CircleShape)
                        .background(bg)
                        .clickable { onSelectTab(tab) }
                        .semantics { contentDescription = tab.label }
                        .clockControl(tab.label),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(horizontal = 2.dp),
                    ) {
                        if (showIcons) Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = fg,
                            modifier = Modifier.size(14.dp),
                        )
                        if (showLabels) Text(
                            text = tab.label,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = fg,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Clip,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyState(
    icon: ImageVector,
    title: String,
    actionLabel: String,
    current: () -> Boolean,
    palette: ClockPalette,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 48.dp),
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
            fontWeight = FontWeight.Normal,
            color = palette.mutedForeground,
            textAlign = TextAlign.Center,
        )
        Button(
            onClick = onAction,
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = AlphaElectricBlue,
                contentColor = Color.White,
            ),
            contentPadding = PaddingValues(horizontal = 22.dp, vertical = 12.dp),
            modifier = Modifier.height(48.dp).clockControl(actionLabel, current = current),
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

private fun LazyListScope.accountItems(label: String, open: (() -> Unit)?) {
    if (open == null) return
    item(key = "account-items") {
        TextButton(onClick = open, modifier = Modifier.fillMaxWidth()) { Text(label) }
    }
}

@Composable
private fun WorldClockTabContent(
    uiState: ClockUiState,
    onOpenAccount: (() -> Unit)?,
    palette: ClockPalette,
    onOpenAddCity: () -> Unit,
    onOpenCityOptions: (CityRow) -> Unit,
    onCloseCityOptions: (ClockScreenPage.CityOptions) -> Unit,
    onRemoveCity: (ClockScreenPage.CityOptions) -> Unit,
    modifier: Modifier = Modifier,
) {
    val localZone = remember { ZoneId.systemDefault() }
    val (heroDigits, heroPeriod) = AlarmScheduleCalculator.formatLocalHeroTimeParts(uiState.nowEpochMs, localZone)
    val heroSubline = AlarmScheduleCalculator.formatLocalHeroDateAndZone(uiState.nowEpochMs, localZone)
    val list = rememberLazyListState()
    val cities = uiState.worldCities
    val page = uiState.overview
    val options = uiState.cityOptions
    var picking by remember { mutableStateOf<List<WorldCityRecord>?>(null) }
    LaunchedEffect(uiState.cityPickerVisit, cities) {
        val before = picking
        picking = cities.takeIf { uiState.showAddCitySheet }
        if (before != null && !uiState.showAddCitySheet && cities.size == before.size + 1 && cities.dropLast(1) == before) {
            list.scrollToItem(cities.size + 1)
        }
    }

    LazyColumn(
        state = list,
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 0.dp,
            bottom = 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        item(key = "local-hero") {
            Surface(
                shape = RoundedCornerShape(30.dp),
                color = palette.secondary,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = heroDigits,
                            fontSize = 40.sp,
                            lineHeight = 44.sp,
                            fontWeight = FontWeight.Light,
                            letterSpacing = (-0.6).sp,
                            color = palette.foreground,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                        )
                        Text(
                            text = heroPeriod,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.mutedForeground,
                            modifier = Modifier.padding(bottom = 5.dp),
                        )
                    }
                    Text(
                        text = heroSubline,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.mutedForeground,
                    )
                }
            }
        }

        if (uiState.worldCities.isEmpty() && onOpenAccount == null) {
            item(key = "world-empty") {
                EmptyState(
                    icon = Icons.Outlined.Public,
                    title = "No cities",
                    actionLabel = ADD_CITY_LABEL,
                    current = { list.showsGroup("world-empty", 1) },
                    palette = palette,
                    onAction = onOpenAddCity,
                )
            }
        } else {
            item(key = "world-add-row") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    Button(
                        onClick = onOpenAddCity,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AlphaElectricBlue,
                            contentColor = Color.White,
                        ),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                        modifier = Modifier.clockControl(ADD_CITY_LABEL) { list.showsItem("world-add-row", 1) }.height(44.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = ADD_CITY_LABEL,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            itemsIndexed(cities, key = { _, city -> city.id }) { index, city ->
                WorldCityCard(
                    row = CityRow(page, index),
                    menu = options?.takeIf { it.index == index },
                    current = { list.showsItem(city.id, index + 2) },
                    nowEpochMs = uiState.nowEpochMs,
                    localZone = localZone,
                    palette = palette,
                    onOpen = onOpenCityOptions,
                    onClose = onCloseCityOptions,
                    onRemove = onRemoveCity,
                )
            }
        }
        accountItems("Cities from Alpha", onOpenAccount)
    }
}

@Composable
private fun WorldCityCard(
    row: CityRow,
    menu: ClockScreenPage.CityOptions?,
    current: () -> Boolean,
    nowEpochMs: Long,
    localZone: ZoneId,
    palette: ClockPalette,
    onOpen: (CityRow) -> Unit,
    onClose: (ClockScreenPage.CityOptions) -> Unit,
    onRemove: (ClockScreenPage.CityOptions) -> Unit,
) {
    val city = row.city
    val isDaytime = AlarmScheduleCalculator.isDaytimeInZone(nowEpochMs, city.timeZoneId)
    val (timeDigits, timePeriod) = AlarmScheduleCalculator.formatWorldTimeParts(nowEpochMs, city.timeZoneId)
    val relative = AlarmScheduleCalculator.formatWorldOffsetRelative(nowEpochMs, city.timeZoneId, localZone)
        .replace(" | ", " \u00B7 ")
    val zoneAbbr = AlarmScheduleCalculator.formatWorldZoneAbbr(nowEpochMs, city.timeZoneId)
    if (menu != null) DisposableEffect(menu) {
        onDispose { onClose(menu) }
    }

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = palette.secondary,
        modifier = Modifier.fillMaxWidth().clockControl(city.cardKey, current = current),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(if (isDaytime) palette.warn.copy(alpha = 0.16f) else palette.info.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isDaytime) Icons.Outlined.WbSunny else Icons.Outlined.NightsStay,
                    contentDescription = if (isDaytime) "Daytime" else "Nighttime",
                    tint = if (isDaytime) palette.warn else palette.info,
                    modifier = Modifier.size(18.dp),
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = city.city,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "$relative \u00B7 $zoneAbbr",
                    fontSize = 12.sp,
                    color = palette.mutedForeground,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = timeDigits,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Light,
                    color = palette.foreground,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
                Text(
                    text = timePeriod,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.mutedForeground,
                    modifier = Modifier.padding(bottom = 3.dp),
                )
            }

            Box {
                IconButton(
                    onClick = { onOpen(row) },
                    modifier = Modifier.clockControl(row.label, row, drawing = row, current = current),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreHoriz,
                        contentDescription = "${city.city} options",
                        tint = palette.mutedForeground,
                        modifier = Modifier.size(20.dp),
                    )
                }
                DropdownMenu(
                    expanded = menu != null,
                    onDismissRequest = { menu?.let(onClose) },
                    containerColor = palette.popover,
                ) {
                    ClockMenuCover(menu == null)
                    DropdownMenuItem(
                        modifier = if (menu == null) Modifier else Modifier.clockControl(menu.marker, drawing = menu),
                        text = { Text("Remove", color = palette.destructive) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.Delete,
                                contentDescription = null,
                                tint = palette.destructive,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        onClick = { menu?.let(onRemove) },
                    )
                }
            }
        }
    }
}

@Composable
private fun AlarmsTabContent(
    uiState: ClockUiState,
    onOpenAccount: (() -> Unit)?,
    palette: ClockPalette,
    onEditAlarm: (String) -> Unit,
    onOpenAlarmOptions: (AlarmRow) -> Unit,
    onCloseAlarmOptions: (ClockScreenPage.AlarmOptions) -> Boolean,
    onToggleAlarm: (AlarmRecord) -> Unit,
    onAcknowledgeMissed: (AlarmRecord) -> Unit,
    onDeleteAlarm: (AlarmDeletion) -> Unit,
    onNewAlarm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val list = rememberLazyListState()
    val page = uiState.overview
    LazyColumn(
        state = list,
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 0.dp,
            bottom = 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        if (uiState.alarms.isEmpty() && onOpenAccount == null) {
            item(key = "alarms-empty") {
                EmptyState(
                    icon = Icons.Outlined.Alarm,
                    title = "No alarms",
                    actionLabel = NEW_ALARM_LABEL,
                    current = { list.showsGroup("alarms-empty", 0) },
                    palette = palette,
                    onAction = onNewAlarm,
                )
            }
        } else {
            item(key = "alarms-header-row") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    val next = uiState.nextScheduledAlarm
                    if (next != null) {
                        val nextTime = AlarmScheduleCalculator.formatAlarmTime(next.hour, next.minute)
                        val countdown = AlarmScheduleCalculator.formatCountdownUntil(next.nextTriggerEpochMs, uiState.nowEpochMs)
                        Surface(
                            shape = CircleShape,
                            color = palette.secondary,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Alarm,
                                    contentDescription = null,
                                    tint = palette.foreground,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = "$nextTime \u00B7 $countdown",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = palette.foreground,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                )
                            }
                        }
                    } else {
                        Spacer(modifier = Modifier.width(1.dp))
                    }

                    Button(
                        onClick = onNewAlarm,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AlphaElectricBlue,
                            contentColor = Color.White,
                        ),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                        modifier = Modifier.clockControl(NEW_ALARM_LABEL) { list.showsItem("alarms-header-row", 0) }.height(44.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = NEW_ALARM_LABEL,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            itemsIndexed(page.alarms, key = { _, alarm -> alarm.id }) { index, alarm ->
                val row = AlarmRow(page, index)
                AlarmCard(
                    row = row,
                    menu = uiState.alarmOptions?.takeIf { it.row == row },
                    palette = palette,
                    current = { list.showsItem(alarm.id, index + 1) },
                    onOpen = onOpenAlarmOptions,
                    onClose = onCloseAlarmOptions,
                    onClick = { onEditAlarm(alarm.id) },
                    onToggle = { onToggleAlarm(alarm) },
                    onAcknowledgeMissed = { onAcknowledgeMissed(alarm) },
                    onDelete = { onDeleteAlarm(AlarmDeletion(alarm)) },
                )
            }
        }
        accountItems("Alarms from Alpha", onOpenAccount)
    }
}

@Composable
private fun AlarmCard(
    row: AlarmRow,
    menu: ClockScreenPage.AlarmOptions?,
    palette: ClockPalette,
    current: () -> Boolean,
    onOpen: (AlarmRow) -> Unit,
    onClose: (ClockScreenPage.AlarmOptions) -> Boolean,
    onClick: () -> Unit,
    onToggle: () -> Unit,
    onAcknowledgeMissed: () -> Unit,
    onDelete: () -> Unit,
) {
    val alarm = row.alarm
    val (timeDigits, timePeriod) = AlarmScheduleCalculator.formatAlarmTimeParts(alarm.hour, alarm.minute)
    val repeatText = if (alarm.daysMask == 0) {
        if (alarm.label.isBlank()) "Once" else ""
    } else {
        AlarmScheduleCalculator.formatRepeatSummary(alarm.daysMask)
    }
    val customSound = alarm.ringtoneTitle.takeIf {
        it.isNotBlank() && !it.equals("Default alarm", ignoreCase = true)
    }.orEmpty()
    val detailLine = listOf(if (alarm.missed) "Missed alarm" else "", alarm.label.trim(), repeatText, customSound)
        .filter { it.isNotEmpty() }
        .joinToString(" \u00B7 ")
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = palette.secondary,
        modifier = Modifier.clockControl(row.label, row, drawing = row, current = current).fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(start = 16.dp, end = 6.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = timeDigits,
                        fontSize = 36.sp,
                        lineHeight = 40.sp,
                        fontWeight = FontWeight.Light,
                        letterSpacing = (-0.5).sp,
                        color = if (alarm.enabled) palette.foreground else palette.mutedForeground,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                    )
                    Text(
                        text = timePeriod,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.mutedForeground,
                        modifier = Modifier.padding(bottom = 5.dp),
                    )
                }
                if (detailLine.isNotEmpty()) {
                    Text(
                        text = detailLine,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.mutedForeground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Switch(
                checked = alarm.enabled,
                onCheckedChange = { onToggle() },
                colors = clockSwitchColors(palette),
            )

            Box {
                IconButton(
                    onClick = { onOpen(row) },
                    modifier = Modifier.clockControl(row.optionsLabel, row, drawing = row, current = current),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreHoriz,
                        contentDescription = row.optionsLabel,
                        tint = palette.mutedForeground,
                        modifier = Modifier.size(20.dp),
                    )
                }
                if (menu == null) return@Box
                DisposableEffect(menu) {
                    onDispose { onClose(menu) }
                }
                DropdownMenu(
                    expanded = true,
                    onDismissRequest = { onClose(menu) },
                    modifier = Modifier.clockControl(menu.marker, row, drawing = menu),
                    containerColor = palette.popover,
                ) {
                    if (alarm.missed) {
                        DropdownMenuItem(
                            text = { Text("Dismiss missed alarm", color = palette.foreground) },
                            onClick = { if (onClose(menu)) onAcknowledgeMissed() },
                        )
                    }
                    DropdownMenuItem(
                        modifier = Modifier.clockControl(EDIT_ALARM_OPTION, row, drawing = menu),
                        text = { Text(EDIT_ALARM_OPTION, color = palette.foreground) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.Edit,
                                contentDescription = null,
                                tint = palette.foreground,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        onClick = onClick,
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
                        onClick = { if (onClose(menu)) onDelete() },
                    )
                }
            }
        }
    }
}

@Composable
private fun TimerTabContent(
    uiState: ClockUiState,
    onOpenAccount: (() -> Unit)?,
    palette: ClockPalette,
    onOpenNewTimerPage: () -> Unit,
    onStartPreset: (Long, String) -> Unit,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onReset: (String) -> Unit,
    onAddMinute: (String) -> Unit,
    onDelete: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val list = rememberLazyListState()
    val page = uiState.overview
    LazyColumn(
        state = list,
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 0.dp,
            bottom = 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        item(key = "presets-row") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (preset in remember(page) { page.timerPresets() }) {
                    Surface(
                        onClick = { onStartPreset(preset.minutes * 60_000L, "${preset.duration} timer") },
                        shape = CircleShape,
                        color = palette.secondary,
                        modifier = Modifier
                            .weight(1f)
                            .clockControl(preset.label, preset, drawing = preset) { list.showsItem("presets-row", 0) }
                            .height(44.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = preset.duration,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.foreground,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                                maxLines = 1,
                            )
                        }
                    }
                }
                if (uiState.timers.isNotEmpty() || onOpenAccount != null) {
                    Surface(
                        onClick = onOpenNewTimerPage,
                        shape = CircleShape,
                        color = AlphaElectricBlue,
                        modifier = Modifier
                            .weight(1f)
                            .clockControl(NEW_TIMER_LABEL) { list.showsItem("presets-row", 0) }
                            .height(44.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = NEW_TIMER_LABEL,
                                tint = Color.White,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }

        if (uiState.timers.isEmpty() && onOpenAccount == null) {
            item(key = "timers-empty") {
                EmptyState(
                    icon = Icons.Outlined.Timer,
                    title = "No timers",
                    actionLabel = NEW_TIMER_LABEL,
                    current = { list.showsGroup("timers-empty", 1) },
                    palette = palette,
                    onAction = onOpenNewTimerPage,
                )
            }
        } else {
            itemsIndexed(uiState.timers, key = { _, timer -> timer.id }) { index, timer ->
                TimerCard(
                    timer = timer,
                    palette = palette,
                    row = page.timerRow(index),
                    visible = { list.showsItem(timer.id, index + 1) },
                    onPause = { onPause(timer.id) },
                    onResume = { onResume(timer.id) },
                    onReset = { onReset(timer.id) },
                    onAddMinute = { onAddMinute(timer.id) },
                    onDelete = { onDelete(timer.id) },
                )
            }
        }
        accountItems("Timers from Alpha", onOpenAccount)
    }
}

@Composable
private fun TimerCard(
    timer: TimerRecord,
    palette: ClockPalette,
    row: TimerRow?,
    visible: () -> Boolean,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onReset: () -> Unit,
    onAddMinute: () -> Unit,
    onDelete: () -> Unit,
) {
    val ringColor = when (timer.status) {
        TimerStatus.RINGING -> palette.destructive
        TimerStatus.RUNNING -> AlphaElectricBlue
        TimerStatus.PAUSED -> palette.warn
        TimerStatus.IDLE -> palette.mutedForeground
    }
    val dotColor = when (timer.status) {
        TimerStatus.RINGING -> palette.destructive
        TimerStatus.RUNNING -> palette.ok
        TimerStatus.PAUSED -> palette.warn
        TimerStatus.IDLE -> palette.mutedForeground
    }

    val actions = rememberScrollState()
    val card = if (row == null) Modifier else Modifier.clockControl(row.cardKey, row, drawing = row, current = visible)
    val toggle = if (row == null) Modifier else Modifier.clockControl(row.label, row, drawing = row) {
        visible() && !actions.isScrollInProgress && actions.value == 0
    }
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = palette.secondary,
        modifier = card.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    modifier = Modifier.size(56.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    val trackColor = palette.border
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val stroke = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
                        val inset = 4.dp.toPx()
                        val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
                        val topLeft = Offset(inset, inset)
                        drawArc(
                            color = trackColor,
                            startAngle = 0f,
                            sweepAngle = 360f,
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = stroke,
                        )
                        drawArc(
                            color = ringColor,
                            startAngle = -90f,
                            sweepAngle = 360f * timer.progress,
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = stroke,
                        )
                    }
                    Icon(
                        imageVector = Icons.Outlined.Timer,
                        contentDescription = null,
                        tint = if (timer.status == TimerStatus.RUNNING) palette.foreground else ringColor,
                        modifier = Modifier.size(18.dp),
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(dotColor),
                        )
                        Text(
                            text = timer.label.ifBlank { "Timer" },
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.mutedForeground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = AlarmScheduleCalculator.formatTimerDuration(timer.remainingMs),
                            fontSize = 36.sp,
                            lineHeight = 40.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Light,
                            color = if (timer.status == TimerStatus.RINGING) palette.destructive else palette.foreground,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                        )
                        if (timer.status == TimerStatus.RINGING) {
                            Text(
                                text = "Time's up",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.destructive,
                                modifier = Modifier.padding(bottom = 6.dp),
                            )
                        }
                    }
                }

                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription = "Delete timer",
                        tint = palette.mutedForeground,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(actions),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when (timer.status) {
                    TimerStatus.RUNNING -> Button(
                        onClick = onPause,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.background,
                            contentColor = palette.foreground,
                        ),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                        modifier = toggle.height(44.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Pause,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(timer.status.buttonLabel, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                    TimerStatus.PAUSED, TimerStatus.IDLE -> Button(
                        onClick = onResume,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AlphaElectricBlue,
                            contentColor = Color.White,
                        ),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                        modifier = toggle.height(44.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = timer.status.buttonLabel,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    TimerStatus.RINGING -> Button(
                        onClick = onReset,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.destructive,
                            contentColor = Color.White,
                        ),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                        modifier = Modifier.height(44.dp),
                    ) {
                        Text(timer.status.buttonLabel, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                }

                if (timer.status != TimerStatus.IDLE) {
                    OutlinedButton(
                        onClick = onAddMinute,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, palette.input),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                        modifier = Modifier.height(44.dp),
                    ) {
                        Text(
                            text = "+1:00",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.foreground,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                        )
                    }
                }

                if (timer.status == TimerStatus.RUNNING || timer.status == TimerStatus.PAUSED) {
                    TextButton(
                        onClick = onReset,
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                        modifier = Modifier.height(44.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = null,
                            tint = palette.foreground,
                            modifier = Modifier.size(17.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Reset",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.foreground,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NewTimerPage(
    visit: Long,
    uiState: ClockUiState,
    palette: ClockPalette,
    onUpdateCreator: (Int?, Int?, Int?, String?) -> Unit,
    onBack: () -> Unit,
    onStart: () -> Unit,
) {
    val creatorHasDuration = uiState.timerCreatorHours > 0 ||
        uiState.timerCreatorMinutes > 0 ||
        uiState.timerCreatorSeconds > 0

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
                .clockDockPadding(visit),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(start = 8.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack, modifier = Modifier.clockControl(BACK_TO_TIMERS_LABEL).size(44.dp)) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                        contentDescription = BACK_TO_TIMERS_LABEL,
                        tint = palette.foreground,
                        modifier = Modifier.size(28.dp),
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = NEW_TIMER_LABEL,
                    fontFamily = FontFamily.Default,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 19.sp,
                    letterSpacing = (-0.2).sp,
                    color = palette.foreground,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Button(
                    onClick = onStart,
                    enabled = creatorHasDuration,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AlphaElectricBlue,
                        contentColor = Color.White,
                        disabledContainerColor = palette.secondary,
                        disabledContentColor = palette.mutedForeground,
                    ),
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 0.dp),
                    modifier = Modifier.height(40.dp),
                ) {
                    Text(
                        text = START_TIMER_LABEL,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = palette.secondary,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 20.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TimerStepperColumn(
                            unit = TimerDraftUnit.HOURS,
                            value = uiState.timerCreatorHours,
                            palette = palette,
                            onIncrement = { onUpdateCreator(TimerDraftUnit.HOURS.adjusted(uiState.timerCreatorHours, true), null, null, null) },
                            onDecrement = { onUpdateCreator(TimerDraftUnit.HOURS.adjusted(uiState.timerCreatorHours, false), null, null, null) },
                        )
                        Text(
                            text = ":",
                            fontSize = 32.sp,
                            fontWeight = FontWeight.Light,
                            color = palette.mutedForeground,
                        )
                        TimerStepperColumn(
                            unit = TimerDraftUnit.MINUTES,
                            value = uiState.timerCreatorMinutes,
                            palette = palette,
                            onIncrement = { onUpdateCreator(null, TimerDraftUnit.MINUTES.adjusted(uiState.timerCreatorMinutes, true), null, null) },
                            onDecrement = { onUpdateCreator(null, TimerDraftUnit.MINUTES.adjusted(uiState.timerCreatorMinutes, false), null, null) },
                        )
                        Text(
                            text = ":",
                            fontSize = 32.sp,
                            fontWeight = FontWeight.Light,
                            color = palette.mutedForeground,
                        )
                        TimerStepperColumn(
                            unit = TimerDraftUnit.SECONDS,
                            value = uiState.timerCreatorSeconds,
                            palette = palette,
                            onIncrement = { onUpdateCreator(null, null, TimerDraftUnit.SECONDS.adjusted(uiState.timerCreatorSeconds, true), null) },
                            onDecrement = { onUpdateCreator(null, null, TimerDraftUnit.SECONDS.adjusted(uiState.timerCreatorSeconds, false), null) },
                        )
                    }
                }

                BorderlessInputField(
                    value = uiState.timerCreatorLabel,
                    onValueChange = { onUpdateCreator(null, null, null, it) },
                    label = TIMER_LABEL_FIELD,
                    palette = palette,
                )
            }
        }
    }
}

@Composable
private fun TimerStepperColumn(
    unit: TimerDraftUnit,
    value: Int,
    palette: ClockPalette,
    onIncrement: () -> Unit,
    onDecrement: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = unit.label,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = palette.mutedForeground,
        )
        val increase = unit.controlLabel(true)
        IconButton(onClick = onIncrement, modifier = Modifier.clockControl(increase).size(44.dp)) {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = increase,
                tint = palette.foreground,
                modifier = Modifier.size(20.dp),
            )
        }
        Text(
            text = value.toString().padStart(2, '0'),
            fontSize = 38.sp,
            fontWeight = FontWeight.Light,
            color = palette.foreground,
            style = TextStyle(fontFeatureSettings = "tnum"),
        )
        val decrease = unit.controlLabel(false)
        IconButton(onClick = onDecrement, modifier = Modifier.clockControl(decrease).size(44.dp)) {
            Icon(
                imageVector = Icons.Rounded.Remove,
                contentDescription = decrease,
                tint = palette.foreground,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun StopwatchTabContent(
    onOpenAccount: (() -> Unit)?,
    stopwatch: StopwatchState,
    palette: ClockPalette,
    onToggle: () -> Unit,
    onLap: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val toggleLabel = stopwatch.toggleLabel
    val isPaused = toggleLabel == RESUME_STOPWATCH_LABEL
    val lastLapTotal = stopwatch.laps.firstOrNull()?.totalElapsedMs ?: 0L
    val currentSplitMs = (stopwatch.currentElapsedMs - lastLapTotal).coerceAtLeast(0L)
    val list = rememberLazyListState()
    val controlsVisible = { list.showsItem("stopwatch-controls", 1) }

    LazyColumn(
        state = list,
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 0.dp,
            bottom = 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        item(key = "stopwatch-hero") {
            Surface(
                shape = RoundedCornerShape(30.dp),
                color = palette.secondary,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 40.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = AlarmScheduleCalculator.formatStopwatch(stopwatch.currentElapsedMs),
                        fontSize = 48.sp,
                        lineHeight = 52.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Light,
                        letterSpacing = (-0.8).sp,
                        color = palette.foreground,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                    )
                    if (stopwatch.laps.isNotEmpty()) {
                        Text(
                            text = "Lap ${stopwatch.laps.size + 1} \u00B7 ${AlarmScheduleCalculator.formatStopwatch(currentSplitMs)}",
                            fontSize = 14.sp,
                            fontFamily = FontFamily.Monospace,
                            color = palette.mutedForeground,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                        )
                    }
                }
            }
        }

        item(key = "stopwatch-controls") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (isPaused) {
                    Button(
                        onClick = onReset,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.secondary,
                            contentColor = palette.foreground,
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = RESET_STOPWATCH_LABEL,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                } else {
                    Button(
                        onClick = onLap,
                        enabled = stopwatch.canLap,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.secondary,
                            contentColor = palette.foreground,
                            disabledContainerColor = palette.secondary.copy(alpha = 0.5f),
                            disabledContentColor = palette.mutedForeground.copy(alpha = 0.6f),
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .then(if (stopwatch.canLap) Modifier.clockControl(LAP_STOPWATCH_LABEL, current = controlsVisible) else Modifier),
                    ) {
                        Text(
                            text = LAP_STOPWATCH_LABEL,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                Button(
                    onClick = onToggle,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (stopwatch.isRunning) palette.destructive else AlphaElectricBlue,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clockControl(toggleLabel, current = controlsVisible),
                ) {
                    Icon(
                        imageVector = if (stopwatch.isRunning) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = toggleLabel,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        if (stopwatch.laps.isNotEmpty()) {
            item(key = "stopwatch-laps-table") {
                val fastest = stopwatch.fastestLapNumber
                val slowest = stopwatch.slowestLapNumber
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = palette.secondary,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Lap",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.mutedForeground,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "Split",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.mutedForeground,
                                textAlign = TextAlign.End,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "Total",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.mutedForeground,
                                textAlign = TextAlign.End,
                                modifier = Modifier.weight(1f),
                            )
                        }

                        stopwatch.laps.forEach { lap ->
                            HorizontalDivider(
                                color = palette.border.copy(alpha = 0.6f),
                                thickness = 0.75.dp,
                            )
                            val isFastest = lap.number == fastest
                            val isSlowest = lap.number == slowest
                            val toneColor = when {
                                isFastest -> palette.ok
                                isSlowest -> palette.destructive
                                else -> palette.foreground
                            }
                            val weight = if (isFastest || isSlowest) FontWeight.SemiBold else FontWeight.Normal
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(if (lap === stopwatch.laps.first()) Modifier.clockControl(lap.rowLabel) {
                                        list.showsGroup("stopwatch-laps-table", 2)
                                    } else Modifier)
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = buildString {
                                        append("Lap ${lap.number}")
                                        if (isFastest) append(" \u00B7 Fastest")
                                        else if (isSlowest) append(" \u00B7 Slowest")
                                    },
                                    fontSize = 14.sp,
                                    fontWeight = weight,
                                    color = toneColor,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = AlarmScheduleCalculator.formatStopwatch(lap.lapDurationMs),
                                    fontSize = 14.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = weight,
                                    color = toneColor,
                                    textAlign = TextAlign.End,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = AlarmScheduleCalculator.formatStopwatch(lap.totalElapsedMs),
                                    fontSize = 14.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = palette.mutedForeground,
                                    textAlign = TextAlign.End,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }
        }
        accountItems("Alpha stopwatch", onOpenAccount)
    }
}

@Composable
private fun SnoozePicker(palette: ClockPalette, minutes: Int, finish: (Int?) -> Unit) {
    Box(
        modifier = Modifier.fillMaxSize()
            .background(Color.Black.copy(alpha = if (palette.isDark) 0.65f else 0.32f))
            .clickable(remember { MutableInteractionSource() }, indication = null) { finish(null) }
            .statusBarsPadding()
            .clockDockPadding(Unit)
            .padding(horizontal = 28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(shape = RoundedCornerShape(24.dp), color = palette.popover) {
            Column(modifier = Modifier.fillMaxWidth().padding(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = SNOOZE_DURATION_LABEL,
                        color = palette.foreground,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f).padding(start = 16.dp),
                    )
                    IconButton(onClick = { finish(null) }, modifier = Modifier.clockControl(CLOSE_SNOOZE_LABEL)) {
                        Icon(Icons.Rounded.Close, contentDescription = CLOSE_SNOOZE_LABEL, tint = palette.foreground)
                    }
                }
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    for (choice in SnoozeChoices) {
                        val label = "${choice}m"
                        val current = choice == minutes
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = label,
                                    color = palette.foreground,
                                    fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
                                )
                            },
                            modifier = Modifier.fillMaxWidth().clockControl(label)
                                .then(if (current) Modifier.background(palette.accent, RoundedCornerShape(14.dp)) else Modifier)
                                .semantics { selected = current; contentDescription = label },
                            onClick = { finish(choice) },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AlarmEditorSheetOverlay(
    draft: AlarmDraft,
    nowEpochMs: Long,
    palette: ClockPalette,
    onTimeChange: (Int, Int) -> Unit,
    onToggleDay: (Int) -> Unit,
    onSetDaysMask: (Int) -> Unit,
    onLabelChange: (String) -> Unit,
    onVibrateChange: (Boolean) -> Unit,
    onPickRingtone: () -> Unit,
    onSilentRingtone: () -> Unit,
    onOpenSnooze: () -> Unit,
    onDelete: () -> Unit,
    onClose: () -> Unit,
    onSave: () -> Unit,
) {
    val (timeDigits, timePeriod) = AlarmScheduleCalculator.formatAlarmTimeParts(draft.hour, draft.minute)
    val splitParts = timeDigits.split(":")
    val hourText = splitParts.getOrNull(0) ?: "7"
    val minuteText = splitParts.getOrNull(1) ?: "00"
    val countdown = if (draft.original?.enabled == false) {
        "This alarm will stay off."
    } else {
        val nextFireMs = AlarmScheduleCalculator.computeNextTriggerEpochMs(
            hour = draft.hour,
            minute = draft.minute,
            daysMask = draft.daysMask,
            afterEpochMs = nowEpochMs,
        )
        AlarmScheduleCalculator.formatCountdownUntil(nextFireMs, nowEpochMs)
    }
    fun adjustTime(unit: AlarmDraftUnit, increase: Boolean) {
        val (hour, minute) = unit.adjust(draft, increase)
        onTimeChange(hour, minute)
    }

    Box(
        modifier = Modifier
            .then(if (draft.snoozeVisit != null) Modifier.clearAndSetSemantics {} else Modifier)
            .fillMaxSize()
            .background(Color.Black.copy(alpha = if (palette.isDark) 0.65f else 0.32f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClose,
            ),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = palette.popover,
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(top = 24.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clockDockPadding(draft.visit),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp, bottom = 6.dp),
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
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = if (draft.isEditing) "Edit alarm" else "New alarm",
                            fontFamily = FontFamily.Default,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 19.sp,
                            lineHeight = 24.sp,
                            letterSpacing = (-0.2).sp,
                            color = palette.foreground,
                        )
                        Text(
                            text = countdown,
                            fontSize = 13.sp,
                            color = palette.mutedForeground,
                        )
                    }

                    Surface(
                        shape = RoundedCornerShape(22.dp),
                        color = palette.secondary,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                val increaseHour = AlarmDraftUnit.HOUR.controlLabel(true)
                                val decreaseHour = AlarmDraftUnit.HOUR.controlLabel(false)
                                IconButton(
                                    onClick = { adjustTime(AlarmDraftUnit.HOUR, true) },
                                    modifier = Modifier.clockControl(increaseHour).size(44.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Add,
                                        contentDescription = increaseHour,
                                        tint = palette.foreground,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                Text(
                                    text = hourText,
                                    fontSize = 40.sp,
                                    fontWeight = FontWeight.Light,
                                    color = palette.foreground,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                )
                                IconButton(
                                    onClick = { adjustTime(AlarmDraftUnit.HOUR, false) },
                                    modifier = Modifier.clockControl(decreaseHour).size(44.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Remove,
                                        contentDescription = decreaseHour,
                                        tint = palette.foreground,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }

                            Text(
                                text = ":",
                                fontSize = 32.sp,
                                fontWeight = FontWeight.Light,
                                color = palette.mutedForeground,
                                modifier = Modifier.padding(horizontal = 12.dp),
                            )

                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                val increaseMinute = AlarmDraftUnit.MINUTE.controlLabel(true)
                                val decreaseMinute = AlarmDraftUnit.MINUTE.controlLabel(false)
                                IconButton(
                                    onClick = { adjustTime(AlarmDraftUnit.MINUTE, true) },
                                    modifier = Modifier.clockControl(increaseMinute).size(44.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Add,
                                        contentDescription = increaseMinute,
                                        tint = palette.foreground,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                Text(
                                    text = minuteText,
                                    fontSize = 40.sp,
                                    fontWeight = FontWeight.Light,
                                    color = palette.foreground,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                )
                                IconButton(
                                    onClick = { adjustTime(AlarmDraftUnit.MINUTE, false) },
                                    modifier = Modifier.clockControl(decreaseMinute).size(44.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Remove,
                                        contentDescription = decreaseMinute,
                                        tint = palette.foreground,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.width(20.dp))

                            OutlinedButton(
                                onClick = { onTimeChange((draft.hour + 12) % 24, draft.minute) },
                                shape = CircleShape,
                                border = BorderStroke(1.dp, palette.input),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = palette.popover,
                                    contentColor = palette.foreground,
                                ),
                                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 0.dp),
                                modifier = Modifier.clockControl(timePeriod).height(44.dp),
                            ) {
                                Text(
                                    text = timePeriod,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            for (day in AlarmScheduleCalculator.repeatDays) {
                                val active = (draft.daysMask and day.bit) != 0
                                Box(
                                    modifier = Modifier
                                        .clockControl(day.label)
                                        .size(42.dp)
                                        .clip(CircleShape)
                                        .background(if (active) palette.foreground else palette.secondary)
                                        .semantics {
                                            contentDescription = day.label
                                            selected = active
                                        }
                                        .clickable { onToggleDay(day.bit) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = day.name.take(1),
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (active) palette.background else palette.foreground,
                                    )
                                }
                            }
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            for ((presetLabel, presetMask) in RepeatPresets) {
                                val selected = draft.daysMask == presetMask
                                Surface(
                                    onClick = { onSetDaysMask(presetMask) },
                                    modifier = Modifier.clockControl(presetLabel),
                                    shape = CircleShape,
                                    color = if (selected) palette.foreground else palette.secondary,
                                ) {
                                    Text(
                                        text = presetLabel,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (selected) palette.background else palette.foreground,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                    )
                                }
                            }
                        }
                    }

                    BorderlessInputField(
                        value = draft.label,
                        onValueChange = onLabelChange,
                        label = ALARM_LABEL_FIELD,
                        palette = palette,
                    )

                    Surface(
                        shape = RoundedCornerShape(22.dp),
                        color = palette.secondary,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = "Sound",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = palette.foreground,
                                    modifier = Modifier.width(68.dp),
                                )
                                Surface(
                                    onClick = onPickRingtone,
                                    shape = RoundedCornerShape(14.dp),
                                    color = palette.background,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(44.dp),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(horizontal = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = draft.ringtoneTitle,
                                            fontSize = 14.sp,
                                            color = palette.foreground,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Icon(
                                            imageVector = Icons.Rounded.KeyboardArrowDown,
                                            contentDescription = null,
                                            tint = palette.mutedForeground,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                                val soundLabel = if (draft.silent) SELECT_SOUND_LABEL else MUTE_SOUND_LABEL
                                IconButton(
                                    onClick = if (draft.silent) onPickRingtone else onSilentRingtone,
                                    modifier = Modifier.size(40.dp).clockControl(soundLabel, drawing = soundLabel),
                                ) {
                                    Icon(
                                        imageVector = if (draft.silent) Icons.AutoMirrored.Outlined.VolumeOff else Icons.AutoMirrored.Outlined.VolumeUp,
                                        contentDescription = soundLabel,
                                        tint = palette.foreground,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = "Snooze",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = palette.foreground,
                                    modifier = Modifier.width(68.dp),
                                )
                                Box(modifier = Modifier.weight(1f)) {
                                    Surface(
                                        onClick = onOpenSnooze,
                                        shape = RoundedCornerShape(14.dp),
                                        color = palette.background,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clockControl(SNOOZE_DURATION_LABEL, drawing = draft.snoozeMinutes to draft.snoozeVisit)
                                            .semantics { contentDescription = SNOOZE_DURATION_LABEL }
                                            .height(44.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .padding(horizontal = 14.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = "${draft.snoozeMinutes}m",
                                                fontSize = 14.sp,
                                                color = palette.foreground,
                                                style = TextStyle(fontFeatureSettings = "tnum"),
                                                modifier = Modifier.weight(1f),
                                            )
                                            Icon(
                                                imageVector = Icons.Rounded.KeyboardArrowDown,
                                                contentDescription = null,
                                                tint = palette.mutedForeground,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = VIBRATE_LABEL,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = palette.foreground,
                                )
                                Switch(
                                    checked = draft.vibrate,
                                    onCheckedChange = onVibrateChange,
                                    modifier = Modifier.clockControl(VIBRATE_LABEL, drawing = draft.vibrate).semantics { contentDescription = VIBRATE_LABEL },
                                    colors = clockSwitchColors(palette),
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(color = palette.border.copy(alpha = 0.5f), thickness = 0.75.dp)

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TextButton(
                        onClick = onClose,
                        shape = CircleShape,
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                            .clockControl(CANCEL_ALARM_LABEL, drawing = draft.visit),
                    ) {
                        Text(
                            text = CANCEL_ALARM_LABEL,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.foreground,
                        )
                    }
                    if (draft.isEditing) {
                        Button(
                            onClick = onDelete,
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = palette.destructive,
                                contentColor = Color.White,
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(50.dp),
                        ) {
                            Text(
                                text = "Delete",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    Button(
                        onClick = onSave,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AlphaElectricBlue,
                            contentColor = Color.White,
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
private fun AddWorldCitySheetOverlay(
    picker: ClockScreenPage.CityPicker,
    nowEpochMs: Long,
    palette: ClockPalette,
    onQueryChange: (String) -> Unit,
    onSelectCity: (CityResult) -> Unit,
    onClose: () -> Unit,
) {
    val matches = remember(picker) { picker.results() }
    val localZone = remember { ZoneId.systemDefault() }
    val screenMounts = LocalClockScreenMounts.current

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = if (palette.isDark) 0.65f else 0.32f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClose,
            ),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = palette.popover,
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(top = 48.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clockDockPadding(picker.visit),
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

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 10.dp, top = 4.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = ADD_CITY_LABEL,
                        fontFamily = FontFamily.Default,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 19.sp,
                        letterSpacing = (-0.2).sp,
                        color = palette.foreground,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onClose, modifier = Modifier.clockControl(CLOSE_CITY_PICKER_LABEL).size(44.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = CLOSE_CITY_PICKER_LABEL,
                            tint = palette.foreground,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                MaterialPillSearchBar(
                    query = picker.query,
                    onQueryChange = onQueryChange,
                    placeholder = SEARCH_CITY_LABEL,
                    onPlaced = { pill, placed -> screenMounts?.citySearchPlaced(pill, placed) },
                    modifier = Modifier.padding(horizontal = 20.dp)
                        .clockControl(SEARCH_CITY_LABEL),
                )

                Spacer(modifier = Modifier.height(12.dp))

                if (matches.isEmpty()) {
                    Text(
                        text = "No matching cities",
                        fontSize = 14.sp,
                        color = palette.mutedForeground,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                    )
                } else {
                    val list = rememberLazyListState()
                    LazyColumn(
                        state = list,
                        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false),
                    ) {
                        item(key = "city-list-group") {
                            Surface(
                                shape = RoundedCornerShape(22.dp),
                                color = palette.secondary,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    matches.forEachIndexed { idx, result ->
                                        if (idx > 0) {
                                            HorizontalDivider(
                                                color = palette.border.copy(alpha = 0.6f),
                                                thickness = 0.75.dp,
                                                modifier = Modifier.padding(start = 18.dp),
                                            )
                                        }
                                        val city = result.city
                                        val offset = AlarmScheduleCalculator.formatWorldOffsetRelative(
                                            nowEpochMs,
                                            city.timeZoneId,
                                            localZone,
                                        ).substringAfter(" | ", "")
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .then(if (result.enabled) Modifier.clockControl(result.label, result) {
                                                    list.showsGroup("city-list-group", 0)
                                                } else Modifier)
                                                .clickable(enabled = result.enabled) { onSelectCity(result) }
                                                .padding(horizontal = 18.dp, vertical = 14.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = city.city,
                                                    fontSize = 16.sp,
                                                    color = if (result.enabled) palette.foreground else palette.mutedForeground,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    text = if (offset.isNotEmpty()) "${city.region} \u00B7 $offset" else city.region,
                                                    fontSize = 12.sp,
                                                    color = palette.mutedForeground,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            Text(
                                                text = if (result.pinned) {
                                                    "Added"
                                                } else {
                                                    AlarmScheduleCalculator.formatWorldTime(nowEpochMs, city.timeZoneId)
                                                },
                                                fontSize = 14.sp,
                                                color = palette.mutedForeground,
                                                style = TextStyle(fontFeatureSettings = "tnum"),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
@Composable
internal fun RingingAlertScreen(
    alert: RingingAlert,
    muted: Boolean,
    onMute: () -> Unit,
    onDismiss: () -> Unit,
    onSnooze: () -> Unit,
) = key(alert.kind, alert.id, alert.occurrenceMs) {
    Surface(color = Color.Black, modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(
            Modifier.fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .displayCutoutPadding()
                .padding(bottom = CLOCK_ASK_ALPHA_DOCK_CLEARANCE),
        ) {
            val compact = maxHeight < 400.dp
            val showIcon = !compact && maxHeight >= 420.dp * LocalDensity.current.fontScale
            val padding = if (maxWidth < 380.dp) 16.dp else 28.dp
            val gap = if (compact) 8.dp else 12.dp
            val actions: @Composable (Modifier) -> Unit = { modifier ->
                val button = modifier.heightIn(min = 54.dp)
                val inset = PaddingValues(horizontal = if (compact) 4.dp else 12.dp, vertical = 6.dp)
                @Composable
                fun AlertAction(label: String, onClick: () -> Unit, primary: Boolean = false, enabled: Boolean = true) {
                    Button(
                        onClick = onClick,
                        enabled = enabled,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (primary) AlphaElectricBlue else Color(0xFF151515),
                            disabledContainerColor = Color(0xFF151515),
                        ),
                        shape = CircleShape,
                        contentPadding = inset,
                        modifier = button,
                    ) {
                        BasicText(
                            text = label,
                            style = TextStyle(
                                color = if (enabled) Color.White else Color(0xFF9A9A9A),
                                fontWeight = FontWeight.SemiBold,
                            ),
                            autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = 16.sp),
                            maxLines = 1,
                        )
                    }
                }
                AlertAction(DISMISS_ALERT_LABEL, onDismiss, primary = true)
                AlertAction(if (alert.kind == RingingAlert.Kind.ALARM) SNOOZE_ALERT_LABEL else "+1 min", onSnooze)
                AlertAction(if (muted) "Muted" else "Mute", onMute, enabled = !muted)
            }
            Column(
                modifier = Modifier.fillMaxSize().padding(horizontal = padding, vertical = if (compact) 8.dp else 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(gap),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    if (showIcon) {
                        Box(
                            modifier = Modifier.size(84.dp).clip(CircleShape).background(Color(0xFF151515)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.NotificationsActive,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(36.dp),
                            )
                        }
                        Spacer(Modifier.height(24.dp))
                    }
                    BasicText(
                        text = alert.subtitle,
                        style = TextStyle(fontWeight = FontWeight.Light, color = Color.White, fontFeatureSettings = "tnum"),
                        autoSize = TextAutoSize.StepBased(minFontSize = 20.sp, maxFontSize = if (compact) 28.sp else 52.sp),
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = alert.title,
                        fontFamily = FontFamily.Default,
                        fontWeight = FontWeight.Medium,
                        fontSize = 20.sp,
                        letterSpacing = (-0.2).sp,
                        textAlign = TextAlign.Center,
                        color = Color(0xFF9A9A9A),
                    )
                }
                if (compact) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                        actions(Modifier.weight(1f))
                    }
                } else {
                    actions(Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun BorderlessInputField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    palette: ClockPalette,
    modifier: Modifier = Modifier,
) {
    val screenMounts = LocalClockScreenMounts.current
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = palette.secondary,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) {
                Text(
                    text = label,
                    modifier = Modifier.clearAndSetSemantics {},
                    fontSize = 16.sp,
                    color = palette.mutedForeground,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                onTextLayout = { screenMounts?.textLaidOut(label, it.layoutInput.text.text) },
                singleLine = true,
                textStyle = TextStyle(
                    fontSize = 16.sp,
                    color = palette.foreground,
                    fontFamily = MaterialTheme.typography.bodyLarge.fontFamily,
                ),
                cursorBrush = SolidColor(palette.foreground),
                modifier = Modifier
                    .fillMaxWidth()
                    .clockControl(label)
                    .semantics { contentDescription = label },
            )
        }
    }
}

@Composable
private fun clockSwitchColors(palette: ClockPalette) = SwitchDefaults.colors(
    checkedTrackColor = AlphaElectricBlue,
    checkedThumbColor = Color.White,
    checkedBorderColor = Color.Transparent,
    uncheckedTrackColor = palette.accent,
    uncheckedThumbColor = Color.White,
    uncheckedBorderColor = Color.Transparent,
)

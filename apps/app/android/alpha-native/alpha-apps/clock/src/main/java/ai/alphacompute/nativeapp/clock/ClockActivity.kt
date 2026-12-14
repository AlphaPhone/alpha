package ai.alphacompute.nativeapp.clock

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlertAddress
import ai.alphacompute.nativeapp.common.ipc.AlertSession
import ai.alphacompute.nativeapp.common.ipc.canNavigateAlerts
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.forSession
import ai.alphacompute.nativeapp.common.ipc.openScopedAlert
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.rememberAlphaThemeMode
import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import android.content.pm.PackageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
internal class ClockAlertTarget(private val address: AlertAddress, intent: Intent) {
    private val kind = intent.getStringExtra(ClockAlertContract.EXTRA_ALERT_KIND)
    private val at = intent.getLongExtra(ClockAlertContract.EXTRA_OCCURRENCE, 0L)
    private val shortcut = !intent.hasExtra(ClockAlertContract.EXTRA_ALERT_KIND) &&
        !intent.hasExtra(ClockAlertContract.EXTRA_OCCURRENCE)

    suspend fun canSwitch(application: Application, current: () -> Boolean): Boolean {
        if (!shortcut && (at <= 0L || RingingAlert.Kind.entries.none { it.name == kind })) return false
        val valid = withContext(ClockAlarmForegroundService.storageReads) {
            if (!current()) return@withContext false
            AlphaClockDatabase(application, address.ownerScope).use { db ->
                val disk = SqliteClockPersistence(db)
                val target = RingingAlert.Occurrence(address.itemId, at)
                when {
                    shortcut -> disk.loadAlarms().any { it.id == address.itemId && it.enabled }
                    kind == RingingAlert.Kind.TIMER.name -> disk.loadTimers().any(target::matchesTimer)
                    else -> disk.loadAlarms().any {
                        it.enabled && target.matchesAlarm(it) && !it.timedOutAt(System.currentTimeMillis())
                    }
                }
            }
        }
        return valid && current()
    }

    fun open(store: ClockStore): Boolean {
        if (!shortcut) return store.openRingingAlert(address.itemId, kind, at)
        if (store.uiState.value.alarms.none { it.id == address.itemId && it.enabled }) return false
        store.selectTab(ClockTab.ALARMS)
        return true
    }
}

internal class ClockTask(application: Application) : AndroidViewModel(application) {
    val probe = AndroidBinderBrokerProbe(application)
    val transport: AlphaAgentTransport = ResilientAlphaAgentTransport(probe = probe)

    inner class Storage(val source: AlertSession?) {
        private val scope = CoroutineScope(viewModelScope.coroutineContext + SupervisorJob(viewModelScope.coroutineContext[Job]))
        private val database = AlphaClockDatabase(getApplication<Application>(), source?.ownerScope)
        private val scheduler = AndroidClockAlertScheduler(getApplication<Application>(), source?.ownerScope)
        val ringtoneKey = Any()
        val isCurrent get() = scope.isActive && (source == null || source === probe.alertSession.value)
        val store = ClockStore(
            persistence = SqliteClockPersistence(database),
            scheduler = scheduler,
            wallClockMs = { System.currentTimeMillis() },
            monotonicClockMs = { SystemClock.elapsedRealtime() },
            agentClient = source?.resident?.let { ClockAgentClient(probe.forSession(it)) },
            onSyncEvent = ::push,
        )

        fun audioRequest(alert: RingingAlert) = alert.audioRequest(source?.ownerScope)

        // spec/app/clock/index.md, "Muting silences alert audio while keeping the alert visible"
        fun mute(shown: RingingAlert) {
            if (isCurrent && store.isCurrentRing(shown)) ClockRingerController.mute(audioRequest(shown).identity)
        }

        private fun push(event: ClockSyncEvent) {
            if (source?.resident != null && isCurrent) scope.launch { store.pushSyncEvent(event) }
        }

        fun sync(initial: ClockRemoteSnapshot? = null) {
            if (source?.resident != null && isCurrent) scope.launch { store.syncWithAgent(initial) }
        }

        fun close() {
            scope.cancel()
            database.close()
        }
    }

    private val current = MutableStateFlow(Storage(null))
    val storage = current.asStateFlow()
    private class Ringtone(val key: Any, val visit: Long)
    private var ringtone: Ringtone? = null

    init {
        viewModelScope.launch {
            probe.alertSession.collect { available ->
                val selected = current.value.source ?: return@collect
                if (selected !== available) select(available?.takeIf { it.ownerScope == selected.ownerScope })
            }
        }
    }

    fun select(source: AlertSession?, initial: ClockRemoteSnapshot? = null) = select(source, initial) { true }

    private fun select(source: AlertSession?, initial: ClockRemoteSnapshot?, accept: (ClockStore) -> Boolean) {
        if (source != null && source !== probe.alertSession.value) return
        val old = current.value
        if (old.source === source) {
            accept(old.store)
            return
        }
        val next = Storage(source)
        try {
            if (!next.isCurrent || !accept(next.store) || !next.isCurrent) return
            current.value = next
            old.close()
        } finally {
            if (next !== current.value) next.close()
        }
        next.sync(initial)
    }

    // spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
    suspend fun openAlert(origin: Storage, source: AlertSession?, address: AlertAddress, intent: Intent) {
        fun currentTarget() = current.value === origin && origin.isCurrent && source?.ownerScope == address.ownerScope &&
            (source == null || source === probe.alertSession.value)
        if (!currentTarget()) return
        val target = ClockAlertTarget(address, intent)
        if (origin.source !== source && !target.canSwitch(getApplication(), ::currentTarget)) return
        select(source, null, target::open)
    }

    fun beginRingtone(origin: ClockStore, visit: Long): Boolean {
        val active = current.value
        if (ringtone != null || !active.isCurrent || active.store !== origin) return false
        val draft = origin.uiState.value.alarmDraft ?: return false
        if (draft.visit != visit || draft.snoozeVisit != null) return false
        ringtone = Ringtone(active.ringtoneKey, visit)
        return true
    }

    fun takeRingtone(): Long? {
        val pending = ringtone ?: return null
        ringtone = null
        val active = current.value
        return pending.visit.takeIf {
            active.isCurrent && active.ringtoneKey === pending.key && active.store.uiState.value.alarmDraft?.visit == it
        }
    }

    override fun onCleared() {
        current.value.close()
        transport.disconnect()
    }
}

internal fun ClockTab.canDiscoverAccount(foreground: Boolean, windowFocused: Boolean): Boolean =
    this == ClockTab.WORLD || (foreground && windowFocused)

class ClockActivity : ScreenActionActivity<ClockScreenFrame>() {
    private val task by viewModels<ClockTask>()
    private val brokerProbe get() = task.probe
    private val store get() = task.storage.value.store
    private val activeSource get() = task.storage.value.source
    private lateinit var ringer: ClockRingerController
    private lateinit var contextPublisher: AlphaContextPublisher
    private var openJob: Job? = null
    private var isActivityResumed by mutableStateOf(false)
    private var notificationAccess by mutableStateOf(ClockNotificationAccess())
    private val screenMounts = ClockScreenMounts(::captureScreen)
    private val screenFrames = ClockScreenFrames { page ->
        screenMounts.visibleControls(page, rowViewportBottom())
    }
    private var renderedClock: ClockUiState? = null
    private var screenForeground by mutableStateOf(false)
    private var keepDeviceStopwatch = false

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        refreshNotificationAccess()
    }

    private val ringtonePickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val visit = task.takeRingtone() ?: return@registerForActivityResult
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        @Suppress("DEPRECATION")
        val pickedUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            result.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
        } else {
            result.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
        }
        if (pickedUri == null) {
            store.silenceAlarmDraft(visit)
        } else {
            val title = runCatching {
                RingtoneManager.getRingtone(this, pickedUri)?.getTitle(this)
            }.getOrNull().orEmpty().ifBlank { "Custom ringtone" }
            store.updateAlarmDraftRingtone(visit, pickedUri.toString(), title)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        AndroidClockAlertScheduler.ensureChannels(applicationContext)
        ringer = ClockRingerController(applicationContext)
        contextPublisher = AlphaContextPublisher.create(applicationContext, "clock")
        lifecycleScope.launch {
            task.storage.collect { storage ->
                contextPublisher.clear()
                renderedClock = null
                screenFrames.clear()
                screenRendered(null)
                ringer.stop()
                val ringing = storage.isCurrent && storage.store.uiState.value.ringingAlert != null
                setShowWhenLocked(ringing)
                setTurnScreenOn(ringing)
            }
        }

        if (savedInstanceState != null) {
            keepDeviceStopwatch = savedInstanceState.getBoolean(STATE_KEEP_DEVICE_STOPWATCH)
            notificationAccess = ClockNotificationAccess(requested = savedInstanceState.getBoolean(STATE_PERMISSION_REQUESTED))
            if (lastNonConfigurationInstance == null && savedInstanceState.getBoolean(STATE_POSTED_ALERT) &&
                intent.action == null
            ) handleIntent(intent)
        } else {
            handleIntent(intent)
        }
        if (isFinishing) return

        setContent {
            val storage by task.storage.collectAsState()
            val available by brokerProbe.alertSession.collectAsState()
            if (storage.isCurrent && (storage.source == null || storage.source == available)) {
                key(storage) { AlertScreen(storage, available) }
            }
        }
    }

    @Composable
    private fun AlertScreen(storage: ClockTask.Storage, available: AlertSession?) {
        val store = storage.store
        val source = storage.source
        val activeTheme = rememberAlphaThemeMode(fallback = AlphaThemeMode.InkDark)
        AlphaAppTheme(themeMode = activeTheme) {
            val uiState = store.uiState.collectAsState().value
            val contextSnapshot = remember(uiState) { ClockContextBuilder.fromState(uiState) }

            PublishScreenContext(contextPublisher, isActivityResumed, contextSnapshot) {
                source?.resident != null && source === brokerProbe.alertSession.value
            }

            LaunchedEffect(isActivityResumed, uiState.agentLive) {
                while (isActive && isActivityResumed && uiState.agentLive) {
                    delay(10_000L)
                    store.syncWithAgent()
                }
            }

            val shown = uiState.ringingAlert
            val request = remember(shown) { shown?.let(storage::audioRequest) }
            val muted by ClockRingerController.mutedAlert.collectAsState()
            val ringMuted = request != null && request.identity == muted
            LaunchedEffect(request, ringMuted, uiState.selectedTimer, isActivityResumed) {
                setShowWhenLocked(request != null)
                setTurnScreenOn(request != null)
                if (request == null || shown == null || ringMuted || !isActivityResumed || !storage.isCurrent ||
                    ClockAlarmForegroundService.isRingingAlert(request.identity) || !store.isCurrentRing(shown)
                ) {
                    ringer.stop()
                    return@LaunchedEffect
                }
                if (ClockAlarmForegroundService.startRinging(applicationContext, request, selected = true)) ringer.stop()
                else ringer.syncRinging(request.toRingingAlert())
            }

            LaunchedEffect(
                isActivityResumed,
                uiState.stopwatch.isRunning,
                uiState.timers.any { it.status == TimerStatus.RUNNING },
            ) {
                val fastTick = uiState.stopwatch.isRunning
                val mediumTick = uiState.timers.any { it.status == TimerStatus.RUNNING }
                while (isActivityResumed) {
                    delay(
                        when {
                            fastTick -> 50L
                            mediumTick -> 250L
                            else -> 1000L
                        },
                    )
                    store.tick()
                }
            }

            val tab = uiState.selectedTab
            val browsing = uiState.canBrowseClock(tab)
            val window = LocalWindowInfo.current
            val focused = tab.canDiscoverAccount(screenForeground, window.isWindowFocused)
            var accountItems by remember(available, tab, isActivityResumed, focused) { mutableStateOf(false) }
            LaunchedEffect(available, tab, isActivityResumed, browsing, focused) {
                if (tab != ClockTab.STOPWATCH) keepDeviceStopwatch = false
                if (source != null || available == null || !isActivityResumed || !browsing || !focused) return@LaunchedEffect
                val client = available.resident?.let { ClockAgentClient(brokerProbe.forSession(it)) }
                fun current() = this@ClockActivity.store === store && isActivityResumed &&
                    tab.canDiscoverAccount(screenForeground, window.isWindowFocused) &&
                    available === brokerProbe.alertSession.value && store.uiState.value.canBrowseClock(tab)
                if (!current()) return@LaunchedEffect
                val present = ClockStore.discoverAccountItems(
                    tab = tab,
                    hasResident = client != null,
                    fetchRemoteSnapshot = { client?.fetchSnapshot() },
                    readStoredAccount = {
                        if (!current()) null
                        else withContext(Dispatchers.IO) {
                            readClockAccountStorageReadOnly(applicationContext, available.ownerScope)
                        }
                    },
                    onRunningStopwatch = { snapshot ->
                        if (current() && client?.isLive == true && hasWindowFocus() && screenForeground &&
                            !screenMounts.covered && !isFinishing && openJob?.isActive != true &&
                            canNavigateAlerts(activeSource, available, brokerProbe.alertSession.value) &&
                            store.canFollowStopwatch(uiState, keepDeviceStopwatch)
                        ) {
                            task.select(available, snapshot)
                            if (activeSource === available && task.storage.value.isCurrent) {
                                this@ClockActivity.store.selectTab(ClockTab.STOPWATCH)
                            }
                        }
                    },
                )
                if (!current()) return@LaunchedEffect
                accountItems = present
            }

            fun navigate(next: AlertSession?) {
                if (store !== this@ClockActivity.store || !task.storage.value.isCurrent || !isActivityResumed || !hasWindowFocus() ||
                    !canNavigateAlerts(source, next, brokerProbe.alertSession.value) || !store.uiState.value.canBrowseClock(tab)
                ) return
                if (next != null && !accountItems) return
                if (next == null && tab == ClockTab.STOPWATCH) keepDeviceStopwatch = true
                task.select(next)
                if (next === activeSource && task.storage.value.isCurrent) this@ClockActivity.store.selectTab(tab)
            }

            BackHandler(enabled = source != null && browsing) { navigate(null) }
            BackHandler(
                enabled = uiState.ringingAlert == null && (uiState.alarmDraft != null || uiState.showAddCitySheet),
            ) {
                val current = store.uiState.value
                if (store !== this@ClockActivity.store || !task.storage.value.isCurrent || current.ringingAlert != null) {
                    return@BackHandler
                }
                val picker = uiState.alarmDraft?.snoozeVisit
                when {
                    picker != null -> store.finishSnooze(picker, null)
                    uiState.alarmDraft != null && current.alarmDraft?.snoozeVisit == null ->
                        store.closeAlarmDraft(uiState.alarmDraft.visit)
                    uiState.showAddCitySheet && current.cityPickerVisit == uiState.cityPickerVisit -> store.closeAddCitySheet()
                }
            }

            fun respondToRing(snooze: Boolean) {
                if (store !== this@ClockActivity.store || !isActivityResumed || !task.storage.value.isCurrent) return
                if (!store.respondToRing(uiState.ringingAlert, snooze)) return
                setShowWhenLocked(store.uiState.value.ringingAlert != null)
                ringer.stop()
            }

            CompositionLocalProvider(LocalClockScreenMounts provides screenMounts) {
                ClockScreen(
                    uiState = uiState,
                    onOpenAccount = if (source == null && available != null && accountItems && browsing) {
                        { navigate(available) }
                    } else null,
                    onBackToClock = if (source != null && browsing) ({ navigate(null) }) else null,
                    accountActive = source != null,
                    privateRing = source != null,
                    onSelectTab = store::selectTab,
                    onNewAlarm = { store.openNewAlarmDraft() },
                    onEditAlarm = { store.openEditAlarmDraft(it, uiState.overview) },
                    onToggleAlarm = { store.toggleAlarm(it) },
                    onAcknowledgeMissed = { store.acknowledgeMissedAlarm(it) },
                    onDeleteAlarm = { store.deleteAlarm(it) },
                    onDraftTimeChange = store::updateAlarmDraftTime,
                    onDraftToggleDay = store::toggleAlarmDraftDay,
                    onDraftSetDaysMask = store::setAlarmDraftDaysMask,
                    onDraftLabelChange = store::updateAlarmDraftLabel,
                    onDraftVibrateChange = store::updateAlarmDraftVibrate,
                    onDraftPickRingtone = { visit, uri -> launchRingtonePicker(store, visit, uri) },
                    onDraftSilentRingtone = store::silenceAlarmDraft,
                    onOpenSnooze = store::openSnooze,
                    onFinishSnooze = store::finishSnooze,
                    onCloseAlarmDraft = { store.closeAlarmDraft(it) },
                    onSaveAlarmDraft = { store.saveAlarmDraft(it) },
                    ringMuted = ringMuted,
                    onMuteRinging = { if (isActivityResumed && shown != null) storage.mute(shown) },
                    onDismissRinging = { respondToRing(snooze = false) },
                    onSnoozeRinging = { respondToRing(snooze = true) },
                    onOpenTimerCreator = { store.openTimerCreator() },
                    onCloseTimerCreator = store::closeTimerCreator,
                    onUpdateTimerCreator = store::updateTimerCreator,
                    onStartTimerFromCreator = { store.startTimerFromCreator() },
                    onStartPresetTimer = { durationMs, label ->
                        store.createAndStartTimer(durationMs, label)
                    },
                    onPauseTimer = { store.pauseTimer(it) },
                    onResumeTimer = { store.resumeTimer(it) },
                    onResetTimer = { store.resetTimer(it) },
                    onAddMinuteTimer = { store.addMinuteToTimer(it) },
                    onDeleteTimer = { store.deleteTimer(it) },
                    onToggleStopwatch = store::toggleStopwatch,
                    onLapStopwatch = { store.recordStopwatchLap() },
                    onResetStopwatch = store::resetStopwatch,
                    onOpenAddCity = { store.openAddCitySheet() },
                    onCloseAddCity = store::closeAddCitySheet,
                    onCitySearchChange = store::updateCitySearch,
                    onAddCity = { store.selectCity(it) },
                    onRemoveCity = { store.removeWorldCity(it) },
                    notificationControl = notificationAccess.controlFor(uiState),
                    onNotificationControl = ::selectNotificationControl,
                    onOpenExactAlarmSettings = ::openExactAlarmSettings,
                    onDismissStatusBanner = store::clearStatusBanner,
                )
            }

            SideEffect {
                if (store === this@ClockActivity.store && task.storage.value.isCurrent) {
                    renderedClock = uiState
                    captureScreen()
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_KEEP_DEVICE_STOPWATCH, keepDeviceStopwatch)
        outState.putBoolean(STATE_PERMISSION_REQUESTED, notificationAccess.requested)
        val address = AlertAddress.parse(intent.getStringExtra(ClockAlertContract.EXTRA_ALERT_ID)) ?: return
        if (address.ownerScope == activeSource?.ownerScope && intent.action == null) {
            val selected = store.uiState.value.isSelectedRing(
                address.itemId,
                intent.getStringExtra(ClockAlertContract.EXTRA_ALERT_KIND),
                intent.getLongExtra(ClockAlertContract.EXTRA_OCCURRENCE, 0L),
            )
            outState.putBoolean(STATE_POSTED_ALERT, selected)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (task.storage.value.isCurrent) store.reloadFromPersistence()
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        task.transport.connect()
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        refreshNotificationAccess()
        val storage = task.storage.value
        if (!storage.isCurrent) return
        storage.store.reloadFromPersistence()
        storage.store.tick()
        storage.sync()
    }

    override fun onPause() {
        isActivityResumed = false
        captureScreen()
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        contextPublisher.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        ringer.release()
        openJob?.cancel()
        contextPublisher.close()
        super.onDestroy()
    }

    override fun onAppBarForegroundChanged(topResumed: Boolean) {
        screenForeground = topResumed
        screenMounts.foregroundChanged(topResumed)
        captureScreen()
    }

    private fun captureScreen() {
        val rendered = renderedClock
        if (rendered == null || !screenForeground || !isActivityResumed || screenMounts.covered) {
            screenFrames.clear()
            screenRendered(null)
        } else {
            screenFrames.rendered(rendered)
            screenRendered(currentScreen())
        }
    }

    override fun currentScreen(): ClockScreenFrame? {
        if (!isActivityResumed || !task.storage.value.isCurrent) return null
        return screenFrames.current(store.uiState.value)
    }

    override fun describeScreen(state: ClockScreenFrame) = store.clockScreenSurface(state, screenFrames)

    private fun launchRingtonePicker(origin: ClockStore, visit: Long, currentUri: String?) {
        if (!isActivityResumed || !task.beginRingtone(origin, visit)) return
        val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
            putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
            putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Select alarm ringtone")
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
            val parsed = currentUri?.takeIf { it.isNotBlank() && it != "silent" }?.let {
                runCatching { it.toUri() }.getOrNull()
            }
            putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, parsed)
        }
        runCatching { ringtonePickerLauncher.launch(intent) }.onFailure { task.takeRingtone() }
    }

    private fun openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                data = "package:$packageName".toUri()
            }
            runCatching { startActivity(intent) }
        }
    }

    private fun hasNotificationPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun refreshNotificationAccess() {
        val granted = hasNotificationPermission()
        val manager = getSystemService(NotificationManager::class.java)
        val enabled = granted && manager?.areNotificationsEnabled() == true
        val blockedChannel = enabled && manager?.notificationChannels?.any { channel ->
            channel.importance == NotificationManager.IMPORTANCE_NONE && (
                channel.id == ClockAlertContract.CHANNEL_ALARM ||
                    channel.id == ClockAlertContract.CHANNEL_ALARM_VIBRATE ||
                    channel.id == ClockAlertContract.CHANNEL_ALARM_RINGING
                )
        } == true
        notificationAccess = notificationAccess.refreshed(granted, enabled, blockedChannel)
    }

    private fun selectNotificationControl(shown: ClockNotificationControl) {
        if (!isActivityResumed || !hasWindowFocus() || isFinishing) return
        val state = store.uiState.value
        if (notificationAccess.controlFor(state) != shown) return
        refreshNotificationAccess()
        notificationAccess = notificationAccess.select(state, shown) ?: return
        runCatching {
            if (shown == ClockNotificationControl.REQUEST && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                })
            }
        }.onFailure { refreshNotificationAccess() }
    }

    private fun extractPositiveIntExtra(intent: Intent, key: String): Int? {
        if (!intent.hasExtra(key)) return null
        val intValue = intent.getIntExtra(key, -1)
        if (intValue > 0) return intValue
        val longValue = intent.getLongExtra(key, -1L)
        return if (longValue in 1L..Int.MAX_VALUE.toLong()) longValue.toInt() else null
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        openJob?.cancel()
        val agentOpen = intent.action == AlphaAgentOpenContract.ACTION_AGENT_OPEN
        val address = AlertAddress.parse(intent.getStringExtra(ClockAlertContract.EXTRA_ALERT_ID))
        val origin = task.storage.value
        if (agentOpen || address?.ownerScope != null) {
            openJob = lifecycleScope.launch {
                var verifiedSource: AlertSession? = null
                var target: AlertSession? = null
                brokerProbe.openScopedAlert(
                    intent,
                    address,
                    openStorage = { verifiedSource = it },
                    agentRoute = { verified ->
                        ClockAgentOpenHandler.apply(store, verified) {
                            val source = brokerProbe.alertSession.value
                            if (source == null || !verified.matchesSession(source.resident)) return@apply null
                            task.select(source)
                            store.takeIf { activeSource === source && task.storage.value.isCurrent }
                        }
                    },
                    openItem = { target = verifiedSource },
                )
                if (address != null) target?.let { task.openAlert(origin, it, address, intent) }
            }
            return
        }
        if (address != null) {
            openJob = lifecycleScope.launch { task.openAlert(origin, null, address, intent) }
        } else if (intent.action != Intent.ACTION_MAIN) {
            val parsed = parseClockIntent(intent) ?: return
            task.select(null)
            if (store.applyParsedIntent(parsed)) finish()
        }
    }

    private fun parseClockIntent(intent: Intent): ParsedClockIntent? {
        val daysExtra = intent.getIntegerArrayListExtra(AlarmClock.EXTRA_DAYS)
        if (intent.hasExtra(AlarmClock.EXTRA_DAYS) && daysExtra == null) return null
        val hourExtra = if (intent.hasExtra(AlarmClock.EXTRA_HOUR)) intent.getIntExtra(AlarmClock.EXTRA_HOUR, -1) else null
        val minuteExtra = if (intent.hasExtra(AlarmClock.EXTRA_MINUTES)) intent.getIntExtra(AlarmClock.EXTRA_MINUTES, -1) else null
        val lengthExtra = extractPositiveIntExtra(intent, AlarmClock.EXTRA_LENGTH)
        val snoozeExtra = extractPositiveIntExtra(intent, AlarmClock.EXTRA_ALARM_SNOOZE_DURATION)
        if (intent.hasExtra(AlarmClock.EXTRA_LENGTH) && lengthExtra == null) return null
        if (intent.hasExtra(AlarmClock.EXTRA_ALARM_SNOOZE_DURATION) && snoozeExtra == null) return null

        var hour = hourExtra
        if (intent.action == AlarmClock.ACTION_DISMISS_ALARM || intent.action == AlarmClock.ACTION_SNOOZE_ALARM) {
            val mode = intent.getStringExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE)
            val message = intent.getStringExtra(AlarmClock.EXTRA_MESSAGE)
            if (intent.hasExtra(AlarmClock.EXTRA_MESSAGE) && message.isNullOrBlank()) return null
            if (intent.data != null) return null
            when (mode) {
                null -> if (intent.hasExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE)) return null
                AlarmClock.ALARM_SEARCH_MODE_LABEL -> if (message.isNullOrBlank()) return null
                AlarmClock.ALARM_SEARCH_MODE_TIME -> if (hour == null) return null
                else -> return null
            }
            if (intent.hasExtra(AlarmClock.EXTRA_IS_PM)) {
                val pm = intent.getBooleanExtra(AlarmClock.EXTRA_IS_PM, false)
                if (hour == null || hour !in 1..12 || intent.getBooleanExtra(AlarmClock.EXTRA_IS_PM, true) != pm) return null
                hour = hour % 12 + if (pm) 12 else 0
            }
        }
        return ClockIntentParser.parse(
            action = intent.action,
            hour = hour,
            minute = minuteExtra,
            message = intent.getStringExtra(AlarmClock.EXTRA_MESSAGE),
            days = daysExtra,
            vibrate = intent.getBooleanExtra(AlarmClock.EXTRA_VIBRATE, true),
            ringtoneUri = intent.getStringExtra(AlarmClock.EXTRA_RINGTONE),
            skipUi = intent.getBooleanExtra(AlarmClock.EXTRA_SKIP_UI, false),
            lengthSeconds = lengthExtra,
            snoozeMinutes = snoozeExtra,
            dataUri = intent.dataString,
        )
    }

    companion object {
        private const val STATE_KEEP_DEVICE_STOPWATCH = "keep_device_stopwatch"
        private const val STATE_POSTED_ALERT = "clock_posted_alert"
        private const val STATE_PERMISSION_REQUESTED = "clock_notification_permission_requested"
    }
}

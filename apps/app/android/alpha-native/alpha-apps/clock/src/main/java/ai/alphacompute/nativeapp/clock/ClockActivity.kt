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
import androidx.lifecycle.lifecycleScope
import android.content.pm.PackageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class ClockActivity : ScreenActionActivity<ClockScreenFrame>() {
    private lateinit var brokerProbe: AndroidBinderBrokerProbe
    private lateinit var transport: AlphaAgentTransport
    private lateinit var database: AlphaClockDatabase
    private lateinit var scheduler: AndroidClockAlertScheduler
    private lateinit var ringer: ClockRingerController
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var store: ClockStore
    private var activeSource by mutableStateOf<AlertSession?>(null)
    private lateinit var sessionScope: CoroutineScope
    private var openJob: Job? = null
    private var isActivityResumed by mutableStateOf(false)
    private var pendingRingtoneDraftVisit: Long? = null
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
        val visit = pendingRingtoneDraftVisit ?: return@registerForActivityResult
        pendingRingtoneDraftVisit = null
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
        brokerProbe = AndroidBinderBrokerProbe(applicationContext)
        transport = ResilientAlphaAgentTransport(probe = brokerProbe)
        ringer = ClockRingerController(applicationContext)
        contextPublisher = AlphaContextPublisher.create(applicationContext, "clock")
        openStorage(null)

        if (savedInstanceState != null) {
            keepDeviceStopwatch = savedInstanceState.getBoolean(STATE_KEEP_DEVICE_STOPWATCH)
            notificationAccess = ClockNotificationAccess(requested = savedInstanceState.getBoolean(STATE_PERMISSION_REQUESTED))
            savedInstanceState.getString(STATE_SELECTED_TAB)?.let { savedTabName ->
                ClockTab.entries.firstOrNull { it.name == savedTabName }?.let { store.selectTab(it) }
            }
            if (savedInstanceState.getBoolean(STATE_POSTED_ALERT) && intent.action == null) handleIntent(intent)
        } else {
            handleIntent(intent)
        }
        if (isFinishing) return

        lifecycleScope.launch {
            brokerProbe.alertSession.collect { available ->
                val current = activeSource ?: return@collect
                if (current != available) openStorage(available?.takeIf { it.ownerScope == current.ownerScope })
            }
        }

        setContent {
            val source = activeSource
            val available by brokerProbe.alertSession.collectAsState()
            if (source == null || source == available) {
                key(source) { AlertScreen(store, source, available, scheduler) }
            }
        }
    }

    private fun openStorage(source: AlertSession?, initial: ClockRemoteSnapshot? = null) {
        if (source != null && source != brokerProbe.alertSession.value) return
        if (::database.isInitialized) {
            if (source == activeSource) return
            sessionScope.cancel()
            database.close()
            contextPublisher.clear()
            renderedClock = null
            screenFrames.clear()
            screenRendered(null)
        }
        sessionScope = CoroutineScope(lifecycleScope.coroutineContext + SupervisorJob(lifecycleScope.coroutineContext[Job]))
        pendingRingtoneDraftVisit = null
        setShowWhenLocked(false)
        setTurnScreenOn(false)
        ringer.stop()
        database = AlphaClockDatabase(applicationContext, source?.ownerScope)
        scheduler = AndroidClockAlertScheduler(applicationContext, source?.ownerScope)
        val scope = sessionScope
        lateinit var opened: ClockStore
        opened = ClockStore(
            persistence = SqliteClockPersistence(database),
            scheduler = scheduler,
            wallClockMs = { System.currentTimeMillis() },
            monotonicClockMs = { SystemClock.elapsedRealtime() },
            agentClient = source?.resident?.let { ClockAgentClient(brokerProbe.forSession(it)) },
            onSyncEvent = { event ->
                if (source?.resident != null) scope.launch { opened.pushSyncEvent(event) }
            },
        )
        store = opened
        val ringing = store.uiState.value.ringingAlert != null
        setShowWhenLocked(ringing)
        setTurnScreenOn(ringing)
        activeSource = source
        if (source?.resident != null) sessionScope.launch { opened.syncWithAgent(initial) }
    }

    @Composable
    private fun AlertScreen(
        store: ClockStore,
        source: AlertSession?,
        available: AlertSession?,
        scheduler: AndroidClockAlertScheduler,
    ) {
        val activeTheme = rememberAlphaThemeMode(fallback = AlphaThemeMode.InkDark)
        AlphaAppTheme(themeMode = activeTheme) {
            val uiState = store.uiState.collectAsState().value
            val contextSnapshot = remember(uiState) { ClockContextBuilder.fromState(uiState) }

            PublishScreenContext(contextPublisher, isActivityResumed, contextSnapshot) {
                source?.resident != null && source == brokerProbe.alertSession.value
            }

            LaunchedEffect(isActivityResumed, uiState.agentLive) {
                while (isActive && isActivityResumed && uiState.agentLive) {
                    delay(10_000L)
                    store.syncWithAgent()
                }
            }

            LaunchedEffect(uiState.ringingAlert, uiState.selectedTimer, isActivityResumed) {
                val alert = uiState.ringingAlert
                setShowWhenLocked(alert != null)
                setTurnScreenOn(alert != null)
                if (alert == null) {
                    ringer.stop()
                } else if (ClockAlarmForegroundService.isRingingAlert(scheduler.wireId(alert.id), alert)) {
                    ringer.stop()
                } else if (isActivityResumed) {
                    val startedService = ClockAlarmForegroundService.startRinging(
                        applicationContext,
                        ClockAlarmAudioRequest(
                            id = scheduler.wireId(alert.id),
                            kind = alert.kind,
                            occurrenceMs = alert.occurrenceMs,
                            title = if (source == null) alert.title else "Alpha alert",
                            subtitle = alert.subtitle,
                            ringtoneUri = alert.ringtoneUri,
                            vibrate = alert.vibrate,
                        ),
                    )
                    if (startedService) {
                        ringer.stop()
                    } else {
                        ringer.syncRinging(alert)
                    }
                } else {
                    ringer.stop()
                }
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
            var accountItems by remember(available, tab, isActivityResumed) { mutableStateOf(false) }
            val focused = tab != ClockTab.STOPWATCH || (screenForeground && LocalWindowInfo.current.isWindowFocused)
            LaunchedEffect(available, tab, isActivityResumed, browsing, focused) {
                if (tab != ClockTab.STOPWATCH) keepDeviceStopwatch = false
                if (source != null || available == null || !isActivityResumed || !browsing || !focused) return@LaunchedEffect
                val client = available.resident?.let { ClockAgentClient(brokerProbe.forSession(it)) }
                fun current() = this@ClockActivity.store === store && isActivityResumed &&
                    available == brokerProbe.alertSession.value && store.uiState.value.canBrowseClock(tab)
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
                            openStorage(available, snapshot)
                            if (activeSource == available) this@ClockActivity.store.selectTab(ClockTab.STOPWATCH)
                        }
                    },
                )
                if (!current()) return@LaunchedEffect
                accountItems = present
            }

            fun navigate(next: AlertSession?) {
                if (store !== this@ClockActivity.store || !isActivityResumed || !hasWindowFocus() ||
                    !canNavigateAlerts(source, next, brokerProbe.alertSession.value) || !store.uiState.value.canBrowseClock(tab)
                ) return
                if (next != null && !accountItems) return
                if (next == null && tab == ClockTab.STOPWATCH) keepDeviceStopwatch = true
                openStorage(next)
                if (next == activeSource) this@ClockActivity.store.selectTab(tab)
            }

            BackHandler(enabled = source != null && browsing) { navigate(null) }
            BackHandler(enabled = uiState.alarmDraft != null || uiState.showAddCitySheet) {
                val picker = uiState.alarmDraft?.snoozeVisit
                when {
                    picker != null -> store.finishSnooze(picker, null)
                    uiState.alarmDraft != null -> store.closeAlarmDraft()
                    uiState.showAddCitySheet -> store.closeAddCitySheet()
                }
            }

            fun respondToRing(snooze: Boolean) {
                if (store !== this@ClockActivity.store || !isActivityResumed) return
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
                    onEditAlarm = { store.openEditAlarmDraft(it) },
                    onToggleAlarm = { store.toggleAlarm(it) },
                    onAcknowledgeMissed = { store.acknowledgeMissedAlarm(it) },
                    onDeleteAlarm = { store.deleteAlarm(it) },
                    onDraftTimeChange = store::updateAlarmDraftTime,
                    onDraftToggleDay = store::toggleAlarmDraftDay,
                    onDraftSetDaysMask = store::setAlarmDraftDaysMask,
                    onDraftLabelChange = store::updateAlarmDraftLabel,
                    onDraftVibrateChange = store::updateAlarmDraftVibrate,
                    onDraftPickRingtone = ::launchRingtonePicker,
                    onDraftSilentRingtone = store::silenceAlarmDraft,
                    onOpenSnooze = store::openSnooze,
                    onFinishSnooze = store::finishSnooze,
                    onCloseAlarmDraft = { store.closeAlarmDraft(it) },
                    onSaveAlarmDraft = { store.saveAlarmDraft(it) },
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
                if (store === this@ClockActivity.store) {
                    renderedClock = uiState
                    captureScreen()
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_KEEP_DEVICE_STOPWATCH, keepDeviceStopwatch)
        outState.putString(STATE_SELECTED_TAB, store.uiState.value.selectedTab.name)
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
        store.reloadFromPersistence()
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        transport.connect()
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        refreshNotificationAccess()
        store.reloadFromPersistence()
        store.tick()
        if (activeSource?.resident != null) sessionScope.launch { store.syncWithAgent() }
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
        sessionScope.cancel()
        transport.disconnect()
        contextPublisher.close()
        database.close()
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
        if (!isActivityResumed || (activeSource != null && activeSource != brokerProbe.alertSession.value)) return null
        return screenFrames.current(store.uiState.value)
    }

    override fun describeScreen(state: ClockScreenFrame) = store.clockScreenSurface(state, screenFrames)

    private fun launchRingtonePicker(visit: Long, currentUri: String?) {
        pendingRingtoneDraftVisit = visit
        val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
            putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
            putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Select alarm ringtone")
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
            val parsed = currentUri?.takeIf { it.isNotBlank() && it != "silent" }?.let {
                runCatching { Uri.parse(it) }.getOrNull()
            }
            putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, parsed)
        }
        runCatching { ringtonePickerLauncher.launch(intent) }
    }

    private fun openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                data = Uri.parse("package:$packageName")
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
        if (agentOpen || address?.ownerScope != null) {
            openJob = lifecycleScope.launch {
                brokerProbe.openScopedAlert(
                    intent,
                    address,
                    openStorage = { source -> if (!agentOpen) openStorage(source) },
                    agentRoute = { verified ->
                        ClockAgentOpenHandler.apply(store, verified) {
                            val source = brokerProbe.alertSession.value
                            if (source == null || !verified.matchesSession(source.resident)) return@apply null
                            openStorage(source)
                            store.takeIf { activeSource == source && brokerProbe.alertSession.value == source }
                        }
                    },
                    openItem = { openAlert(intent, it) },
                )
            }
            return
        }
        if (address != null) {
            openStorage(null)
            openAlert(intent, address.itemId)
        } else if (intent.action != Intent.ACTION_MAIN) {
            val parsed = parseClockIntent(intent) ?: return
            openStorage(null)
            if (store.applyParsedIntent(parsed)) finish()
        }
    }

    private fun openAlert(intent: Intent, alertId: String?) {
        if (!alertId.isNullOrBlank()) {
            val kind = intent.getStringExtra(ClockAlertContract.EXTRA_ALERT_KIND)
            if (kind != null || intent.hasExtra(ClockAlertContract.EXTRA_OCCURRENCE)) {
                store.openRingingAlert(alertId, kind, intent.getLongExtra(ClockAlertContract.EXTRA_OCCURRENCE, 0L))
            } else if (store.uiState.value.alarms.any { it.id == alertId && it.enabled }) {
                store.selectTab(ClockTab.ALARMS)
            }
            return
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
        private const val STATE_SELECTED_TAB = "clock_selected_tab"
        private const val STATE_POSTED_ALERT = "clock_posted_alert"
        private const val STATE_PERMISSION_REQUESTED = "clock_notification_permission_requested"
    }
}

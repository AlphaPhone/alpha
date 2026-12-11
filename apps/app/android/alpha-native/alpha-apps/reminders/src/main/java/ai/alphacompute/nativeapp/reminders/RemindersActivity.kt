package ai.alphacompute.nativeapp.reminders

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlertAddress
import ai.alphacompute.nativeapp.common.ipc.AlertSession
import ai.alphacompute.nativeapp.common.ipc.AlertSourceSelector
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.forSession
import ai.alphacompute.nativeapp.common.ipc.openScopedAlert
import ai.alphacompute.nativeapp.common.ipc.DeviceAlertProbe
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.rememberAlphaThemeMode
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class RemindersActivity : ScreenActionActivity<RemindersScreenFrame>() {
    private lateinit var brokerProbe: AndroidBinderBrokerProbe
    private lateinit var transport: AlphaAgentTransport
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var database: AlphaRemindersDatabase
    private lateinit var store: RemindersStore
    private var activeSource by mutableStateOf<AlertSession?>(null)
    private lateinit var sessionScope: CoroutineScope
    private var openJob: Job? = null
    private var isActivityResumed by mutableStateOf(false)
    private var displayedState: RemindersUiState? = null
    private val screenFrames = RemindersScreenFrames()

    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) store.retryDueAlerts()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()
        AndroidReminderAlarmScheduler.ensureNotificationChannel(applicationContext)

        brokerProbe = AndroidBinderBrokerProbe(applicationContext)
        transport = ResilientAlphaAgentTransport(probe = brokerProbe)
        contextPublisher = AlphaContextPublisher.create(applicationContext, "reminders")
        openStorage(null)
        handleIncomingIntent(intent)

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
                key(source) { AlertScreen(store, source, available, sessionScope) }
            }
        }
    }

    private fun openStorage(source: AlertSession?) {
        if (source != null && source != brokerProbe.alertSession.value) return
        if (::database.isInitialized) {
            if (source == activeSource) return
            sessionScope.cancel()
            database.close()
            contextPublisher.clear()
            screenRendered(null)
        }
        sessionScope = CoroutineScope(lifecycleScope.coroutineContext + SupervisorJob(lifecycleScope.coroutineContext[Job]))
        displayedState = null
        database = AlphaRemindersDatabase(applicationContext, source?.ownerScope)
        store = RemindersStore(
            persistence = SqliteRemindersPersistence(database),
            agentClient = RemindersAgentClient(source?.resident?.let(brokerProbe::forSession) ?: DeviceAlertProbe),
            alarmScheduler = AndroidReminderAlarmScheduler(applicationContext, source?.ownerScope),
        )
        activeSource = source
        if (source?.resident != null) sessionScope.launch { store.syncWithAgent() }
    }

    @Composable
    private fun AlertScreen(
        store: RemindersStore,
        source: AlertSession?,
        available: AlertSession?,
        sessionScope: CoroutineScope,
    ) {
        val activeThemeMode = rememberAlphaThemeMode(fallback = AlphaThemeMode.InkDark)
        AlphaAppTheme(themeMode = activeThemeMode) {
            val uiState = store.uiState.collectAsState().value
            val contextSnapshot = remember(uiState) { RemindersContextBuilder.fromState(uiState) }

            LaunchedEffect(isActivityResumed, contextSnapshot) {
                if (isActivityResumed && source?.resident != null && source == brokerProbe.alertSession.value) {
                    contextPublisher.publish(contextSnapshot)
                }
            }

            val needsNotifications = uiState.items.any {
                it.notifiedAtMs == null && ReminderTimeMath.alertTriggerMs(it) != null
            }
            LaunchedEffect(isActivityResumed, needsNotifications) {
                if (Build.VERSION.SDK_INT >= 33 && isActivityResumed && needsNotifications &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    val prefs = getPreferences(MODE_PRIVATE)
                    if (!prefs.getBoolean("notifications_requested", false)) {
                        prefs.edit().putBoolean("notifications_requested", true).apply()
                        notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
            }

            BackHandler(
                enabled = uiState.editorDraft != null ||
                    uiState.searchQuery.isNotBlank() ||
                    uiState.navView != ReminderNavView.Overview,
            ) {
                when {
                    uiState.editorDraft != null -> store.closeEditor()
                    uiState.searchQuery.isNotBlank() -> store.updateSearch("")
                    uiState.navView != ReminderNavView.Overview -> store.navigateToOverview()
                }
            }

            RemindersScreen(
                uiState = uiState,
                sourceSelector = { AlertSourceSelector(source, available, ::openStorage) },
                onOpenSmartView = store::openSmartView,
                onOpenCustomList = store::openCustomList,
                onNavigateToOverview = store::navigateToOverview,
                onSetSortKey = store::setSortKey,
                onToggleShowCompleted = store::toggleShowCompleted,
                onSetPriorityFilter = store::setPriorityFilter,
                onSearchChange = store::updateSearch,
                onQuickTitleChange = store::updateQuickTitle,
                onQuickAddSubmit = { dueDate -> sessionScope.launch { store.quickCreateFromInput(dueDate) } },
                onOpenNewEditor = { store.openNewEditor() },
                onOpenEditEditor = { id -> store.openEditEditor(id) },
                onUpdateDraft = store::updateEditorDraft,
                onSaveDraft = { sessionScope.launch { store.saveEditorDraft() } },
                onCloseEditor = store::closeEditor,
                onToggleComplete = { id -> sessionScope.launch { store.toggleComplete(id) } },
                onSnooze = { id, mins -> sessionScope.launch { store.snoozeReminder(id, mins) } },
                onToggleFlag = { id -> sessionScope.launch { store.toggleFlag(id) } },
                onToggleSubtask = { id, subId -> sessionScope.launch { store.toggleSubtask(id, subId) } },
                onDelete = { id -> sessionScope.launch { store.deleteReminder(id) } },
                onUndoDelete = { sessionScope.launch { store.undoDelete() } },
                onDismissUndoDelete = store::dismissUndoDelete,
                onCreateList = { name, color, icon -> sessionScope.launch { store.createList(name, color, icon) } },
                onUpdateList = { id, name, color, icon -> sessionScope.launch { store.updateList(id, name, color, icon) } },
                onDeleteList = { id, mode -> sessionScope.launch { store.deleteList(id, mode) } },
                onClearCompleted = { sessionScope.launch { store.clearCompleted() } },
                onClearNotice = store::clearStatusNotice,
            )

            SideEffect {
                displayedState = uiState
                currentScreen()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        transport.connect()
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        store.reloadLocal()
        if (activeSource?.resident != null) sessionScope.launch { store.syncWithAgent() }
    }

    override fun onPause() {
        isActivityResumed = false
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        contextPublisher.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        openJob?.cancel()
        sessionScope.cancel()
        transport.disconnect()
        contextPublisher.close()
        database.close()
        super.onDestroy()
    }

    override fun currentScreen(): RemindersScreenFrame? {
        val state = displayedState?.takeIf {
            (activeSource == null || activeSource == brokerProbe.alertSession.value) && it === store.uiState.value
        }
        return screenFrames.capture(state).also(::screenRendered)
    }

    override fun describeScreen(state: RemindersScreenFrame) = store.remindersScreenSurface(state)

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        openJob?.cancel()
        val agentOpen = intent.action == AlphaAgentOpenContract.ACTION_AGENT_OPEN
        val address = AlertAddress.parse(intent.getStringExtra(ReminderAlarmContract.EXTRA_REMINDER_ID))
        if (agentOpen || address?.ownerScope != null) {
            openJob = lifecycleScope.launch {
                brokerProbe.openScopedAlert(
                    intent,
                    address,
                    openStorage = ::openStorage,
                    agentRoute = { RemindersAgentOpenHandler.apply(store, it) },
                    openItem = ::openAlert,
                )
            }
            return
        }
        if (address != null || intent.action != Intent.ACTION_MAIN) openStorage(null)
        openAlert(address?.itemId)
    }

    private fun openAlert(reminderId: String?) {
        if (!reminderId.isNullOrBlank()) {
            store.openEditEditor(reminderId)
        }
    }
}

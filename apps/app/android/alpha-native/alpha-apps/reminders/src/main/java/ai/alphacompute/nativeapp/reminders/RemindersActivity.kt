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
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal class RemindersTask(application: Application) : AndroidViewModel(application) {
    val probe = AndroidBinderBrokerProbe(application)
    val transport: AlphaAgentTransport = ResilientAlphaAgentTransport(probe = probe)

    inner class Storage(val source: AlertSession?) {
        val scope = CoroutineScope(viewModelScope.coroutineContext + SupervisorJob(viewModelScope.coroutineContext[Job]))
        private val database = AlphaRemindersDatabase(getApplication<Application>(), source?.ownerScope)
        val store = RemindersStore(
            persistence = SqliteRemindersPersistence(database),
            agentClient = RemindersAgentClient(source?.resident?.let(probe::forSession) ?: DeviceAlertProbe),
            alarmScheduler = AndroidReminderAlarmScheduler(getApplication<Application>(), source?.ownerScope),
            ownerScope = source?.ownerScope,
            sourceCurrent = { scope.isActive && (source == null || source == probe.alertSession.value) },
        )

        fun close() {
            scope.cancel()
            database.close()
        }
    }

    private val current = MutableStateFlow(Storage(null))
    val storage = current.asStateFlow()

    init {
        viewModelScope.launch {
            probe.alertSession.collect { available ->
                val selected = current.value.source ?: return@collect
                if (selected != available) {
                    select(available?.takeIf { it.ownerScope == selected.ownerScope })
                }
            }
        }
    }

    fun select(source: AlertSession?) {
        if (source != null && source != probe.alertSession.value) return
        val old = current.value
        if (old.source == source) return
        old.close()
        val next = Storage(source)
        next.store.restoreInteraction(old.store)
        current.value = next
        if (source?.resident != null) next.scope.launch { next.store.syncWithAgent() }
    }

    override fun onCleared() {
        current.value.close()
        transport.disconnect()
    }
}

class RemindersActivity : ScreenActionActivity<RemindersScreenFrame>() {
    private val task by viewModels<RemindersTask>()
    private val brokerProbe get() = task.probe
    private val store get() = task.storage.value.store
    private lateinit var contextPublisher: AlphaContextPublisher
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

        contextPublisher = AlphaContextPublisher.create(applicationContext, "reminders")
        lifecycleScope.launch {
            task.storage.collect {
                displayedState = null
                contextPublisher.clear()
                screenRendered(null)
            }
        }
        if (savedInstanceState == null) handleIncomingIntent(intent)

        setContent {
            val storage by task.storage.collectAsState()
            val available by brokerProbe.alertSession.collectAsState()
            if (storage.source == null || storage.source == available) {
                key(storage) { AlertScreen(storage.store, storage.source, available, storage.scope) }
            }
        }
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
                sourceSelector = {
                    AlertSourceSelector(source, available) { selected ->
                        if (store === this@RemindersActivity.store && !store.hasActiveDraft()) task.select(selected)
                    }
                },
                onUpdateListDraft = store::updateListDraft,
                onQuickPresetChange = store::updateQuickPreset,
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
        task.transport.connect()
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        val storage = task.storage.value
        storage.store.reloadLocal()
        if (storage.source?.resident != null) storage.scope.launch { storage.store.syncWithAgent() }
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
        contextPublisher.close()
        super.onDestroy()
    }

    override fun currentScreen(): RemindersScreenFrame? {
        val state = displayedState?.takeIf {
            isActivityResumed && store.sourceCurrent() && it === store.uiState.value &&
                it.listDraft == null && (it.editorDraft == null || it.editorDraft.subPage == EditorSubPage.FORM)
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
                    openStorage = { source -> if (!store.hasActiveDraft()) task.select(source) },
                    agentRoute = { verified ->
                        if (task.storage.value.source?.resident == null || !store.sourceCurrent()) {
                            verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                        } else {
                            RemindersAgentOpenHandler.apply(store, verified)
                        }
                    },
                    openItem = { id ->
                        if (task.storage.value.source?.ownerScope == address?.ownerScope) openAlert(id)
                    },
                )
            }
            return
        }
        if (address != null && !store.hasActiveDraft()) {
            task.select(null)
            openAlert(address.itemId)
        }
    }

    private fun openAlert(reminderId: String?) {
        if (!reminderId.isNullOrBlank() && store.sourceCurrent() && !store.hasActiveDraft()) {
            store.openEditEditor(reminderId)
        }
    }
}

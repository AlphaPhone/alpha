package ai.alphacompute.nativeapp.reminders

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.TransportMode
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class RemindersActivity : ScreenActionActivity<RemindersScreenFrame>() {
    private lateinit var brokerProbe: AndroidBinderBrokerProbe
    private lateinit var transport: AlphaAgentTransport
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var database: AlphaRemindersDatabase
    private lateinit var store: RemindersStore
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
        database = AlphaRemindersDatabase(applicationContext)
        store = RemindersStore(
            persistence = SqliteRemindersPersistence(database),
            agentClient = RemindersAgentClient(brokerProbe),
            alarmScheduler = AndroidReminderAlarmScheduler(applicationContext),
        )
        handleIncomingIntent(intent)

        lifecycleScope.launch {
            transport.connectionState.collect { conn ->
                val isLive = conn.mode == TransportMode.BINDER_LIVE
                store.setAgentLive(isLive)
                if (isLive) {
                    store.syncWithAgent()
                }
            }
        }

        setContent {
            val activeThemeMode = rememberAlphaThemeMode(fallback = AlphaThemeMode.InkDark)
            AlphaAppTheme(themeMode = activeThemeMode) {
                val uiState = store.uiState.collectAsState().value
                val contextSnapshot = remember(uiState) { RemindersContextBuilder.fromState(uiState) }

                LaunchedEffect(isActivityResumed, contextSnapshot) {
                    if (isActivityResumed) {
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
                    onOpenSmartView = store::openSmartView,
                    onOpenCustomList = store::openCustomList,
                    onNavigateToOverview = store::navigateToOverview,
                    onSetSortKey = store::setSortKey,
                    onToggleShowCompleted = store::toggleShowCompleted,
                    onSetPriorityFilter = store::setPriorityFilter,
                    onSearchChange = store::updateSearch,
                    onQuickTitleChange = store::updateQuickTitle,
                    onQuickAddSubmit = { dueDate -> lifecycleScope.launch { store.quickCreateFromInput(dueDate) } },
                    onOpenNewEditor = { store.openNewEditor() },
                    onOpenEditEditor = { id -> store.openEditEditor(id) },
                    onUpdateDraft = store::updateEditorDraft,
                    onSaveDraft = { lifecycleScope.launch { store.saveEditorDraft() } },
                    onCloseEditor = store::closeEditor,
                    onToggleComplete = { id -> lifecycleScope.launch { store.toggleComplete(id) } },
                    onSnooze = { id, mins -> lifecycleScope.launch { store.snoozeReminder(id, mins) } },
                    onToggleFlag = { id -> lifecycleScope.launch { store.toggleFlag(id) } },
                    onToggleSubtask = { id, subId -> lifecycleScope.launch { store.toggleSubtask(id, subId) } },
                    onDelete = { id -> lifecycleScope.launch { store.deleteReminder(id) } },
                    onUndoDelete = { lifecycleScope.launch { store.undoDelete() } },
                    onDismissUndoDelete = store::dismissUndoDelete,
                    onCreateList = { name, color, icon -> lifecycleScope.launch { store.createList(name, color, icon) } },
                    onUpdateList = { id, name, color, icon -> lifecycleScope.launch { store.updateList(id, name, color, icon) } },
                    onDeleteList = { id, mode -> lifecycleScope.launch { store.deleteList(id, mode) } },
                    onClearCompleted = { lifecycleScope.launch { store.clearCompleted() } },
                    onClearNotice = store::clearStatusNotice,
                )

                SideEffect {
                    displayedState = uiState
                    currentScreen()
                }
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
        lifecycleScope.launch { store.syncWithAgent() }
    }

    override fun onPause() {
        isActivityResumed = false
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        contextPublisher.disconnect()
        transport.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        contextPublisher.close()
        database.close()
        super.onDestroy()
    }

    override fun currentScreen(): RemindersScreenFrame? {
        val state = displayedState?.takeIf { it === store.uiState.value }
        return screenFrames.capture(state).also(::screenRendered)
    }

    override fun describeScreen(state: RemindersScreenFrame) = store.remindersScreenSurface(state)

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            RemindersAgentOpenHandler.apply(store, verified)
            return
        }
        val reminderId = intent.getStringExtra(ReminderAlarmContract.EXTRA_REMINDER_ID)
        if (!reminderId.isNullOrBlank()) {
            store.openEditEditor(reminderId)
        }
    }
}

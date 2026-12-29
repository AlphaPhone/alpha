package ai.alphacompute.nativeapp.reminders

import ai.alphacompute.nativeapp.common.ipc.AlertAddress
import ai.alphacompute.nativeapp.common.ipc.AlertSession
import ai.alphacompute.nativeapp.common.ipc.canNavigateAlerts
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.DeviceAlertProbe
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.forSession
import ai.alphacompute.nativeapp.common.ipc.openScopedAlert
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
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
import android.view.View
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class RemindersTask(application: Application) : AndroidViewModel(application) {
    val probe = AndroidBinderBrokerProbe(application)
    val transport: AlphaAgentTransport = ResilientAlphaAgentTransport(probe = probe)

    inner class Storage(val source: AlertSession?, scheduleOnCreate: Boolean = true) {
        val scope = CoroutineScope(viewModelScope.coroutineContext + SupervisorJob(viewModelScope.coroutineContext[Job]))
        private val database = AlphaRemindersDatabase(getApplication<Application>(), source?.ownerScope)
        private val persistence = SqliteRemindersPersistence(database)
        val store = RemindersStore(
            persistence = persistence,
            agentClient = RemindersAgentClient(source?.resident?.let(probe::forSession) ?: DeviceAlertProbe),
            alarmScheduler = AndroidReminderAlarmScheduler(getApplication<Application>(), source?.ownerScope, persistence::loadItem),
            ownerScope = source?.ownerScope,
            scheduleOnCreate = scheduleOnCreate,
            epoch = source?.resident?.epoch,
            elapsedProvider = android.os.SystemClock::elapsedRealtime,
            sourceCurrent = { scope.isActive && (source == null || source === probe.alertSession.value) },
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
                if (selected !== available) {
                    select(available?.takeIf { it.ownerScope == selected.ownerScope })
                }
            }
        }
    }

    fun select(source: AlertSession?) = select(source, null)

    private fun select(source: AlertSession?, banner: ReminderItem?) {
        if (source != null && source !== probe.alertSession.value) return
        val old = current.value
        if (old.source === source) {
            if (banner != null) old.store.openBanner(banner)
            return
        }
        val next = Storage(source, scheduleOnCreate = false)
        try {
            next.store.restoreInteraction(old.store)
            if (banner != null && !next.store.openBanner(banner)) return
            if (!next.store.sourceCurrent()) return
            current.value = next
            old.close()
        } finally {
            if (next !== current.value) next.close()
        }
        next.store.startAlerts()
        if (source?.resident != null) next.scope.launch { next.store.syncWithAgent() }
    }

    // spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"
    suspend fun openAlert(origin: Storage, source: AlertSession?, address: AlertAddress, intent: Intent) {
        fun currentTarget() = current.value === origin && origin.store.sourceCurrent() && !origin.store.hasActiveDraft() &&
            address.ownerScope == source?.ownerScope && (source == null || source === probe.alertSession.value)
        val uri = intent.data ?: return
        if (intent.action != null || !currentTarget()) return
        val saved = withContext(Dispatchers.IO) {
            if (source != null && source !== probe.alertSession.value) return@withContext null
            runCatching {
                AlphaRemindersDatabase(getApplication<Application>(), address.ownerScope).use { db ->
                    SqliteRemindersPersistence(db).loadItem(address.itemId)
                }
            }.getOrNull()
        } ?: return
        if (currentTarget() && ReminderAlarmContract.matchesOpen(address, saved, uri)) select(source, saved)
    }

    override fun onCleared() {
        current.value.close()
        transport.disconnect()
    }
}

// spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front"
internal fun Rect.insideReminderEditor(viewport: Rect?, rowBottom: Float): Boolean =
    viewport != null && left >= viewport.left && top >= viewport.top &&
        right <= viewport.right && bottom <= minOf(viewport.bottom, rowBottom)

class RemindersActivity : ScreenActionActivity<RemindersScreenFrame>() {
    private val task by viewModels<RemindersTask>()
    private val brokerProbe get() = task.probe
    private val store get() = task.storage.value.store
    private lateinit var contextPublisher: AlphaContextPublisher
    private var openJob: Job? = null
    private var isActivityResumed by mutableStateOf(false)
    private var displayedToday = ""
    private var displayedState: RemindersUiState? = null
    private val screenFrames = RemindersScreenFrames()
    private val foreground = MutableStateFlow<Any?>(null)
    private val renderedReminders = MutableStateFlow<RemindersScreenFrame?>(null)
    private data class PlacedRow(
        val state: RemindersUiState,
        val row: ReminderScreenRow,
        val coordinates: LayoutCoordinates,
        val current: () -> Boolean,
    )
    private data class PlacedControl(val visit: Long?, val coordinates: LayoutCoordinates, val current: () -> Boolean)
    private val placedRows = mutableMapOf<Int, PlacedRow>()
    private val placedControls = mutableMapOf<String, PlacedControl>()
    private val covers = mutableMapOf<Any, RemindersCover>()
    private var notice: LayoutCoordinates? = null
    private var editorViewport: Pair<Long, LayoutCoordinates>? = null
    private var displayedListDraft: ReminderListDraft? = null
    private val listControls = ScreenPlacements(0L) { currentScreen() }
    private var listWindow: View? = null
    private var savingDraft = false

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
                renderedReminders.value = null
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

            PublishScreenContext(contextPublisher, isActivityResumed, contextSnapshot) {
                source?.resident != null && source == brokerProbe.alertSession.value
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
                        prefs.edit { putBoolean("notifications_requested", true) }
                        notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
            }

            var accountLists by remember(store, available) { mutableStateOf(false) }
            val overview = source == null && uiState.canLeaveReminderOverview()
            LaunchedEffect(available, isActivityResumed, overview) {
                val account = available ?: return@LaunchedEffect
                if (!overview || !isActivityResumed || account != brokerProbe.alertSession.value) return@LaunchedEffect
                val present = try {
                    withContext(Dispatchers.IO) { hasStoredReminders(applicationContext, account.ownerScope) } ||
                        account.resident?.let { session ->
                            RemindersAgentClient(brokerProbe.forSession(session)).fetchSnapshotAndTasks().offersAccountLists()
                        } == true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    true
                }
                if (account == brokerProbe.alertSession.value && store === this@RemindersActivity.store) accountLists = present
            }
            fun openLists(next: AlertSession?) {
                if (isActivityResumed && !savingDraft && covers.isEmpty() && store === this@RemindersActivity.store &&
                    canNavigateAlerts(source, next, brokerProbe.alertSession.value) && store.canOpenOtherLists(uiState)
                ) task.select(next)
            }

            BackHandler(
                enabled = (source != null && uiState.canLeaveReminderOverview()) ||
                    uiState.editorDraft != null ||
                    uiState.sortMenuOpen ||
                    uiState.searchQuery.isNotBlank() ||
                    uiState.navView != ReminderNavView.Overview,
            ) {
                when {
                    uiState.editorDraft != null && uiState.editorPage != ReminderEditorPage.FORM ->
                        store.setEditorPage(ReminderEditorPage.FORM)
                    uiState.editorDraft != null -> store.closeEditor()
                    uiState.sortMenuOpen -> store.setSortMenuOpen(false)
                    uiState.searchQuery.isNotBlank() -> store.updateSearch("")
                    uiState.navView != ReminderNavView.Overview -> store.navigateToOverview()
                    source != null -> openLists(null)
                }
            }

            val today = store.editorToday()
            RemindersScreen(
                editorToday = today,
                onSetSortMenuOpen = store::setSortMenuOpen,
                onSetEditorPage = store::setEditorPage,
                uiState = uiState,
                accountActive = source != null,
                openAccountLists = if (overview && accountLists && available != null) ({ openLists(available) }) else null,
                onBackToLists = { openLists(null) },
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
                onQuickAddSubmit = { sessionScope.launch { store.quickCreateFromInput() } },
                onOpenNewEditor = { store.openNewEditor() },
                onOpenEditEditor = { id -> store.openEditEditor(id) },
                onUpdateDraft = store::updateEditorDraft,
                onSaveDraft = {
                    if (!savingDraft && store === this@RemindersActivity.store && store.sourceCurrent() &&
                        uiState.editorDraft === store.uiState.value.editorDraft
                    ) {
                        sessionScope.launch {
                            savingDraft = true
                            currentScreen()
                            try {
                                store.saveEditorDraft()
                            } finally {
                                savingDraft = false
                                currentScreen()
                            }
                        }
                    }
                },
                onCloseEditor = store::closeEditor,
                onToggleComplete = { id -> sessionScope.launch { store.toggleComplete(id) } },
                onSnooze = { id, mins -> sessionScope.launch { store.snoozeReminder(id, mins) } },
                onToggleFlag = { id -> sessionScope.launch { store.toggleFlag(id) } },
                onToggleSubtask = { id, subId -> sessionScope.launch { store.toggleSubtask(id, subId) } },
                onDelete = { id -> sessionScope.launch { store.deleteReminder(id) } },
                onUndoDelete = { sessionScope.launch { store.undoDelete() } },
                onUndoCompletion = { offer -> sessionScope.launch { store.undoCompletion(offer) } },
                onExpireCompletion = store::expireCompletion,
                onDismissUndoDelete = store::dismissUndoDelete,
                onOpenListEditor = store::openListEditor,
                onCloseListEditor = store::closeListEditor,
                onSaveList = { draft -> sessionScope.launch { store.saveListDraft(draft) } },
                listControls = listControls,
                onListRendered = { draft, root ->
                    displayedListDraft = draft
                    listWindow = root
                    currentScreen()
                },
                onDeleteList = { id, mode -> sessionScope.launch { store.deleteList(id, mode) } },
                onClearCompleted = { sessionScope.launch { store.clearCompleted() } },
                onClearNotice = store::clearStatusNotice,
                reportControl = { label, coordinates, current ->
                    placedControls[label] = PlacedControl(uiState.editorDraft?.visit, coordinates, current)
                    currentScreen()
                },
                reportRow = { row, coordinates, current ->
                    placedRows[row.position] = PlacedRow(uiState, row, coordinates, current)
                    currentScreen()
                },
                onNoticePlaced = { coordinates ->
                    notice = coordinates
                    currentScreen()
                },
                onEditorViewportPlaced = { coordinates ->
                    editorViewport = uiState.editorDraft?.let { it.visit to coordinates }
                    currentScreen()
                },
                onCoverChanged = { key, cover ->
                    if (cover == null) covers.remove(key) else covers[key] = cover
                    currentScreen()
                },
            )

            SideEffect {
                displayedToday = today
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

    override fun onAppBarForegroundChanged(topResumed: Boolean) {
        foreground.value = if (topResumed) foreground.value ?: Any() else null
        currentScreen()
    }

    private fun View.keyboardInset() = ViewCompat.getRootWindowInsets(this)?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        currentScreen()
    }

    override fun currentScreen(): RemindersScreenFrame? {
        val state = displayedState?.takeIf {
            isActivityResumed && foreground.value != null && store.sourceCurrent() && !savingDraft &&
                it === store.uiState.value && RemindersCover.OWNER !in covers.values &&
                it.sortMenuOpen == (RemindersCover.FILTERS in covers.values) &&
                it.listDraft === displayedListDraft && it.listDraft?.editingListId == null &&
                (it.listDraft == null || listWindow?.isAttachedToWindow == true)
        }
        val visit = state?.listDraft?.visit ?: state?.editorDraft?.visit
        val viewport = editorViewport?.takeIf { (owner, coordinates) ->
            visit == owner && coordinates.isAttached
        }?.second?.boundsInWindow()
        val availableBottom = listWindow?.let { it.height - it.keyboardInset() } ?: keyboardViewportBottom()
        val rowBottom = minOf(
            rowViewportBottom(),
            window.decorView.height - DockClearanceBottom.value * resources.displayMetrics.density,
        )
        val banner = notice?.takeIf { it.isAttached }?.boundsInWindow()
        placedRows.values.removeAll { !it.coordinates.isAttached }
        val rows = if (state == null || visit != null || state.sortMenuOpen || state.isSyncing) emptyList() else {
            placedRows.values.mapNotNull { (owner, row, coordinates, current) ->
                if (owner !== state || !current()) return@mapNotNull null
                val bounds = coordinates.boundsInWindow()
                row.takeIf {
                    !bounds.isEmpty && bounds.width + 1 >= coordinates.size.width &&
                        bounds.height + 1 >= coordinates.size.height && bounds.bottom <= rowBottom && banner?.overlaps(bounds) != true
                }
            }.sortedBy { it.position }
        }
        val quickAdd = state != null && visit == null && state.navView != ReminderNavView.Overview &&
            state.navView != ReminderNavView.Smart(ReminderSmartView.COMPLETED) && !state.sortMenuOpen
        val visible = if (state == null) emptySet() else if (state.listDraft != null) {
            listControls.visible(state.listDraft.visit) { _, bounds -> bounds.bottom <= availableBottom }
        } else placedControls.filter { (label, placement) ->
            val (owner, coordinates, current) = placement
            if (owner != visit || !coordinates.isAttached || !current()) return@filter false
            val bounds = coordinates.boundsInWindow()
            if (visit == null && !state.sortMenuOpen && banner?.overlaps(bounds) == true) return@filter false
            if (quickAdd && bounds.bottom > rowBottom &&
                (label == REMINDERS_QUICK_ADD_LABEL || QuickReminderDay.entries.any { it.label == label })
            ) return@filter false
            val inWindow = !bounds.isEmpty && bounds.width + 1 >= coordinates.size.width &&
                bounds.height + 1 >= coordinates.size.height && bounds.bottom <= availableBottom
            inWindow && (state.editorDraft == null || label == REMINDERS_BACK_LABEL || bounds.insideReminderEditor(viewport, rowBottom))
        }.keys
        val drawn = state?.takeIf { it.listDraft == null || visible.isNotEmpty() }
        val today = if (quickAdd) store.editorToday() else displayedToday
        return screenFrames.capture(drawn, visible, today, rows).also { frame ->
            screenRendered(frame)
            renderedReminders.value = frame
        }
    }

    override fun describeScreen(state: RemindersScreenFrame) = store.remindersScreenSurface(state) { matches ->
        val owner = store
        val visit = foreground.value
        val expected = owner.uiState.value
        fun confirmed(frame: RemindersScreenFrame?) = frame != null && frame.state === expected && matches(frame)
        val observed = combine(foreground, owner.uiState, renderedReminders) { active, live, frame ->
            if (active == null || active !== visit || live !== expected || owner !== store || !owner.sourceCurrent()) false else true.takeIf { confirmed(frame) }
        }.first { it != null }
        true.takeIf { observed == true && foreground.value === visit && owner === store && confirmed(currentScreen()) }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        openJob?.cancel()
        val agentOpen = intent.action == AlphaAgentOpenContract.ACTION_AGENT_OPEN
        val address = AlertAddress.parse(intent.getStringExtra(ReminderAlarmContract.EXTRA_REMINDER_ID))
        val origin = task.storage.value
        if (agentOpen || address?.ownerScope != null) {
            openJob = lifecycleScope.launch {
                var verifiedSource: AlertSession? = null
                var target: AlertSession? = null
                brokerProbe.openScopedAlert(
                    intent,
                    address,
                    openStorage = { source ->
                        verifiedSource = source
                        if (agentOpen && !store.hasActiveDraft()) task.select(source)
                    },
                    agentRoute = { verified ->
                        if (task.storage.value.source?.resident == null || !store.sourceCurrent()) {
                            verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                        } else {
                            RemindersAgentOpenHandler.apply(store, verified)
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
        }
    }
}

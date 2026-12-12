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
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class RemindersActivity : ScreenActionActivity<RemindersScreenFrame>() {
    private lateinit var brokerProbe: AndroidBinderBrokerProbe
    private lateinit var transport: AlphaAgentTransport
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var database: AlphaRemindersDatabase
    private lateinit var store: RemindersStore
    private var isActivityResumed by mutableStateOf(false)
    private var displayedToday = ""
    private var displayedState: RemindersUiState? = null
    private val screenFrames = RemindersScreenFrames()
    private val foreground = MutableStateFlow<Any?>(null)
    private val renderedReminders = MutableStateFlow<RemindersScreenFrame?>(null)
    private val placedControls = mutableMapOf<String, Pair<Long?, LayoutCoordinates>>()
    private val covers = mutableMapOf<Any, RemindersCover>()
    private var editorViewport: Pair<Long, LayoutCoordinates>? = null
    private var displayedListDraft: ReminderListDraft? = null
    private var listWindow: android.view.View? = null
    private var savingDraft = false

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

                BackHandler(
                    enabled = uiState.editorDraft != null ||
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
                    }
                }

                val today = store.editorToday()
                RemindersScreen(
                    editorToday = today,
                    uiState = uiState,
                    onOpenSmartView = store::openSmartView,
                    onOpenCustomList = store::openCustomList,
                    onNavigateToOverview = store::navigateToOverview,
                    onSetSortMenuOpen = store::setSortMenuOpen,
                    onSetSortKey = store::setSortKey,
                    onToggleShowCompleted = store::toggleShowCompleted,
                    onSetPriorityFilter = store::setPriorityFilter,
                    onSearchChange = store::updateSearch,
                    onQuickTitleChange = store::updateQuickTitle,
                    onQuickAddSubmit = { dueDate -> lifecycleScope.launch { store.quickCreateFromInput(dueDate) } },
                    onOpenNewEditor = { store.openNewEditor() },
                    onOpenEditEditor = { id -> store.openEditEditor(id) },
                    onUpdateDraft = store::updateEditorDraft,
                    onSetEditorPage = store::setEditorPage,
                    onSaveDraft = ::saveDraft,
                    onCloseEditor = store::closeEditor,
                    onToggleComplete = { id -> lifecycleScope.launch { store.toggleComplete(id) } },
                    onSnooze = { id, mins -> lifecycleScope.launch { store.snoozeReminder(id, mins) } },
                    onToggleFlag = { id -> lifecycleScope.launch { store.toggleFlag(id) } },
                    onToggleSubtask = { id, subId -> lifecycleScope.launch { store.toggleSubtask(id, subId) } },
                    onDelete = { id -> lifecycleScope.launch { store.deleteReminder(id) } },
                    onUndoDelete = { lifecycleScope.launch { store.undoDelete() } },
                    onDismissUndoDelete = store::dismissUndoDelete,
                    onOpenListEditor = store::openListEditor,
                    onUpdateListDraft = store::updateListDraft,
                    onCloseListEditor = store::closeListEditor,
                    onSaveList = { draft -> lifecycleScope.launch { store.saveListDraft(draft) } },
                    onListRendered = { draft, root ->
                        displayedListDraft = draft
                        listWindow = root
                        currentScreen()
                    },
                    onDeleteList = { id, mode -> lifecycleScope.launch { store.deleteList(id, mode) } },
                    onClearCompleted = { lifecycleScope.launch { store.clearCompleted() } },
                    onClearNotice = store::clearStatusNotice,
                    onControlPlaced = { label, coordinates ->
                        val owner = when (label) {
                            REMINDERS_LIST_HEADING, REMINDERS_LIST_NAME_LABEL, REMINDERS_CLOSE_LIST_LABEL -> uiState.listDraft?.visit
                            else -> uiState.editorDraft?.visit
                        }
                        placedControls[label] = owner to coordinates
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

    override fun onAppBarForegroundChanged(topResumed: Boolean) {
        foreground.value = if (topResumed) foreground.value ?: Any() else null
        currentScreen()
    }

    override fun currentScreen(): RemindersScreenFrame? {
        val state = displayedState?.takeIf {
            foreground.value != null && !savingDraft && it === store.uiState.value && RemindersCover.OWNER !in covers.values &&
                it.sortMenuOpen == (RemindersCover.FILTERS in covers.values) &&
                it.listDraft === displayedListDraft && it.listDraft?.editingListId == null &&
                (it.listDraft == null || listWindow?.isAttachedToWindow == true)
        }
        val visit = state?.listDraft?.visit ?: state?.editorDraft?.visit
        val viewport = editorViewport?.takeIf { (owner, coordinates) ->
            visit == owner && coordinates.isAttached
        }?.second?.boundsInWindow()
        val root = listWindow ?: window.decorView
        val ime = ViewCompat.getRootWindowInsets(root)?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
        val availableBottom = root.height - ime
        val visible = if (state == null) emptySet() else placedControls.filter { (label, placement) ->
            val (owner, coordinates) = placement
            if (owner != visit || !coordinates.isAttached) return@filter false
            val bounds = coordinates.boundsInWindow()
            val inWindow = !bounds.isEmpty && bounds.width + 1 >= coordinates.size.width &&
                bounds.height + 1 >= coordinates.size.height && bounds.bottom <= availableBottom
            inWindow && (state.editorDraft == null || label == REMINDERS_BACK_LABEL || (viewport != null &&
                bounds.left >= viewport.left && bounds.top >= viewport.top &&
                bounds.right <= viewport.right && bounds.bottom <= viewport.bottom))
        }.keys
        val drawn = state?.takeIf { it.listDraft == null || REMINDERS_LIST_HEADING in visible }
        return screenFrames.capture(drawn, visible, displayedToday).also { frame ->
            screenRendered(frame)
            renderedReminders.value = frame
        }
    }

    override fun describeScreen(state: RemindersScreenFrame) = store.remindersScreenSurface(state) { matches ->
        val visit = foreground.value
        val expected = store.uiState.value
        fun confirmed(frame: RemindersScreenFrame?) = frame != null && frame.state === expected && matches(frame)
        val observed = combine(foreground, store.uiState, renderedReminders) { active, live, frame ->
            if (active == null || active !== visit || live !== expected) false else true.takeIf { confirmed(frame) }
        }.first { it != null }
        true.takeIf { observed == true && foreground.value === visit && confirmed(currentScreen()) }
    }

    private fun saveDraft() {
        if (savingDraft) return
        savingDraft = true
        currentScreen()
        lifecycleScope.launch {
            try {
                store.saveEditorDraft()
            } finally {
                savingDraft = false
                currentScreen()
            }
        }
    }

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

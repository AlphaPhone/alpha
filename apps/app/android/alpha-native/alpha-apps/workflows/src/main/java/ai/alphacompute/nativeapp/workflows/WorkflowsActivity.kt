package ai.alphacompute.nativeapp.workflows

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.WorkflowNoticeChannel
import ai.alphacompute.nativeapp.common.ipc.isWorkflowTap
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.forSession
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeapp.common.ui.AlphaCoreWaitingScreen
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.rememberAlphaThemeMode
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.provider.AlarmClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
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
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal class WorkflowsTask(application: Application) : AndroidViewModel(application) {
    private val probe = AndroidBinderBrokerProbe(application)
    val transport: AlphaAgentTransport = ResilientAlphaAgentTransport(probe = probe)

    inner class Account(val session: ResidentSession) {
        val scope = CoroutineScope(viewModelScope.coroutineContext + SupervisorJob(viewModelScope.coroutineContext[Job]))
        val notices = WorkflowApprovalNotices()
        private val database = AlphaWorkflowsCacheDatabase(getApplication<Application>(), session)
        val store = WorkflowsStore(
            WorkflowsAgentClient(probe.forSession(session)),
            SqliteWorkflowsCachePersistence(database),
        )

        fun close() {
            scope.cancel()
            database.close()
        }
    }

    private val current = MutableStateFlow<Account?>(null)
    val account = current.asStateFlow()
    var pendingIntent: Intent? = null

    init {
        viewModelScope.launch {
            transport.ownerSession.collect { session ->
                if (current.value?.session !== session) {
                    current.value?.close()
                    current.value = session?.let { Account(it) }
                }
            }
        }
    }

    override fun onCleared() {
        current.value?.close()
        transport.disconnect()
    }
}

class WorkflowsActivity : ScreenActionActivity<WorkflowsScreenFrame>() {
    private val task by viewModels<WorkflowsTask>()
    private val transport get() = task.transport
    private lateinit var contextPublisher: AlphaContextPublisher
    private val account get() = task.account.value?.takeIf { it.session === transport.ownerSession.value }
    private var isActivityResumed by mutableStateOf(false)
    private var topResumed by mutableStateOf(false)
    private var noticeLaunch by mutableStateOf<Intent?>(null)
    private var windowFocused by mutableStateOf(false)
    private var noticeReview by mutableStateOf<ApprovalReview?>(null)
    private var displayedState: WorkflowsUiState? = null
    private val screenFrames = WorkflowsScreenFrames()
    private val placements = ScreenPlacements(WorkflowLayer.LIST) { currentScreen() }
    private data class PlacedRoutine(
        val owner: WorkflowsUiState,
        val routine: RoutineItem,
        val coordinates: LayoutCoordinates,
        val current: () -> Boolean,
    )
    private val placedRoutines = mutableMapOf<Int, PlacedRoutine>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        contextPublisher = AlphaContextPublisher.create(applicationContext, "workflows")
        if (intent?.isWorkflowTap() == true) noticeLaunch = intent
        else if (savedInstanceState == null) task.pendingIntent = intent
        lifecycleScope.launch {
            task.account.collect { current ->
                screenFrames.leave()
                screenFrames.pills.foregroundChanged(isActivityResumed && topResumed)
                displayedState = null
                currentScreen()
                contextPublisher.clear()
                if (current != null && isActivityResumed) refreshSession()
            }
        }

        setContent {
            val current = task.account.collectAsState().value
            val observed = transport.ownerSession.collectAsState().value
            if (current == null || current.session !== observed) {
                AlphaAppTheme {
                    AlphaCoreWaitingScreen(transport)
                }
                return@setContent
            }
            key(current.session) { AccountScreen(current.store, current.scope) }
        }
    }

    @Composable
    private fun AccountScreen(store: WorkflowsStore, sessionScope: CoroutineScope) {
        val activeThemeMode = rememberAlphaThemeMode(fallback = AlphaThemeMode.InkDark)
        AlphaAppTheme(themeMode = activeThemeMode) {
            val uiState = store.uiState.collectAsState().value
            val contextSnapshot = remember(uiState) { WorkflowsContextBuilder.fromState(uiState) }
            NoticeDelivery(store, uiState)

            LaunchedEffect(uiState.approvals, isActivityResumed) {
                if (!isActivityResumed) return@LaunchedEffect
                val deadline = uiState.approvals.mapNotNull { it.expiresAtMs }.minOrNull() ?: return@LaunchedEffect
                delay((deadline - System.currentTimeMillis()).coerceAtLeast(0L))
                store.expireApprovals()
            }

            PublishScreenContext(contextPublisher, isActivityResumed, contextSnapshot) {
                topResumed && account?.store === store
            }

            BackHandler(enabled = uiState.editorDraft != null || uiState.selectedRoutineId != null) {
                if (uiState.editorDraft != null) {
                    store.closeEditor()
                } else {
                    store.closeRoutineDetail()
                }
            }

            CompositionLocalProvider(LocalWorkflowPlacements provides placements) {
                WorkflowsScreen(
                    onPanel = store::showPanel,
                    onSearchPlaced = { pill, mounted ->
                        screenFrames.pills.placed(pill, mounted)
                        currentScreen()
                    },
                    onPickFilters = { store.pickFilters(uiState, it) },
                    onApplyFilters = { store.applyFilters(uiState) },
                    uiState = uiState,
                    onSelectTab = store::selectTab,
                    onSearchChange = store::updateSearch,
                    onRefresh = { sessionScope.launch { store.refreshAll() } },
                    onOpenRoutine = { id -> store.launchRoutineDetail(sessionScope, id) },
                    onRoutinePlaced = { position, routine, coordinates, current ->
                        placedRoutines[position] = PlacedRoutine(uiState, routine, coordinates, current)
                        currentScreen()
                    },
                    onCloseRoutine = store::closeRoutineDetail,
                    onReviewRoutine = { action ->
                        if (isActivityResumed && account?.store === store) store.reviewRoutine(uiState, action)
                    },
                    onConfirmRoutine = { review ->
                        if (isActivityResumed && account?.store === store) {
                            sessionScope.launch { store.confirmRoutine(review) }
                        }
                    },
                    onChangeTask = {
                        if (isActivityResumed && account?.store === store) sessionScope.launch { store.changeTask(uiState) }
                    },
                    onStopExecution = { runId, wfId ->
                        sessionScope.launch {
                            store.stopExecution(uiState, runId, wfId) { isActivityResumed && account?.store === store }
                        }
                    },
                    onReview = { if (isActivityResumed && account?.store === store) store.openReview(it) },
                    onDismissReview = store::dismissReview,
                    onDecideApproval = { review, approve ->
                        if (isActivityResumed && account?.store === store) {
                            sessionScope.launch { store.decideApproval(review, approve) }
                        }
                    },
                    onOpenNewTrigger = { store.openNewTriggerEditor() },
                    onOpenDigestEditor = store::openDigestEditor,
                    onOpenClockAlarms = ::launchClockAlarms,
                    onOpenPhoneReminders = ::launchPhoneReminders,
                    onOpenEditTrigger = { id -> store.openEditTriggerEditor(id) },
                    onUpdateDraft = store::updateEditorDraft,
                    onCloseEditor = store::closeEditor,
                    onClearNotice = store::clearStatusNotice,
                    onNoticeReview = { noticeReview = it },
                )
            }

            SideEffect {
                displayedState = uiState
                currentScreen()
            }
        }
    }

    // spec/app/workflows/approvals.md, "A tap reads the approval it names again from the agent, whatever the phone believed"
    @Composable
    private fun NoticeDelivery(store: WorkflowsStore, state: WorkflowsUiState) {
        val current = account?.takeIf { it.store === store } ?: return
        val review = noticeReview?.takeIf { it === state.review }
        val launch = noticeLaunch
        val foreground = isActivityResumed && topResumed
        val ready = foreground && windowFocused && state.readyForNotice()
        LaunchedEffect(current, foreground, review) {
            if (!foreground || review == null) return@LaunchedEffect
            WorkflowNoticeChannel.visit(this@WorkflowsActivity, current.session, {
                isActivityResumed && topResumed && account === current && noticeReview === review &&
                    store.uiState.value.review === review
            }) { current.notices.seen(it, review) }
        }
        LaunchedEffect(current, ready, launch, state.approvals, state.incomplete) {
            if (!ready || (launch == null && !current.notices.needsSync(state))) return@LaunchedEffect
            fun active() = isActivityResumed && topResumed && hasWindowFocus() && account === current &&
                store.uiState.value.readyForNotice() && noticeLaunch === launch
            val connected = WorkflowNoticeChannel.visit(this@WorkflowsActivity, current.session, ::active) { channel ->
                if (launch != null) {
                    if (current.notices.open(channel, store, launch, ::active)) {
                        if (noticeLaunch === launch) {
                            launch.data = null
                            noticeLaunch = null
                        }
                    } else if (active()) store.noticeUnavailable(false)
                } else {
                    current.notices.sync(channel, store, state) { active() && store.uiState.value.approvals == state.approvals }
                }
            }
            if (!connected && launch != null && active()) store.noticeUnavailable(false)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        screenFrames.leave()
        screenFrames.pills.foregroundChanged(isActivityResumed && topResumed)
        screenRendered(null)
        setIntent(intent)
        noticeLaunch = intent.takeIf { it.isWorkflowTap() }
        if (noticeLaunch != null) {
            task.pendingIntent = null
            return
        }
        account?.store?.dismissReview()
        task.pendingIntent = intent
        if (isActivityResumed) refreshSession()
    }

    override fun onStart() {
        super.onStart()
        transport.connect()
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        screenFrames.pills.foregroundChanged(topResumed)
        refreshSession()
    }

    private fun refreshSession() {
        val current = account ?: return
        val intent = task.pendingIntent
        task.pendingIntent = null
        val verified = intent?.let { AlphaNativeAgentOpenActivity.consumeHandoff(it, current.session) }
        current.scope.launch {
            if (!current.store.uiState.value.isLoading || verified != null) current.store.refreshAll()
        }
        if (verified != null) {
            WorkflowsAgentOpenHandler.apply(current.store, verified) { id ->
                current.store.launchRoutineDetail(current.scope, id)
            }
        }
    }

    override fun onPause() {
        isActivityResumed = false
        account?.store?.dismissReview()
        screenFrames.leave()
        screenRendered(null)
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        contextPublisher.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        contextPublisher.close()
        super.onDestroy()
    }

    override fun onAppBarForegroundChanged(topResumed: Boolean) {
        this.topResumed = topResumed
        if (topResumed) screenFrames.pills.foregroundChanged(isActivityResumed) else {
            screenFrames.leave()
            if (::contextPublisher.isInitialized) contextPublisher.clear()
        }
        currentScreen()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        windowFocused = hasFocus
        currentScreen()
    }

    override fun currentScreen(): WorkflowsScreenFrame? {
        placedRoutines.values.removeAll { !it.coordinates.isAttached }
        val state = displayedState?.takeIf {
            topResumed && isActivityResumed && it === account?.store?.uiState?.value
        }
        val visible = state?.layer()?.let { placements.visible(it) }.orEmpty()
        val rows = if (state?.offersRoutineRows() != true) emptyList() else {
            val bottom = rowViewportBottom()
            placedRoutines.mapNotNull { (position, placed) ->
                if (placed.owner !== state || !placed.current()) return@mapNotNull null
                val bounds = placed.coordinates.boundsInWindow()
                if (bounds.isEmpty || bounds.width + 1 < placed.coordinates.size.width ||
                    bounds.height + 1 < placed.coordinates.size.height || bounds.bottom > bottom
                ) return@mapNotNull null
                MountedRoutineRow(position, placed.routine, placed.coordinates)
            }.sortedBy { it.position }
        }
        return screenFrames.capture(state, visible, rows).also(::screenRendered)
    }

    override fun describeScreen(state: WorkflowsScreenFrame) =
        account?.takeIf { topResumed && isActivityResumed && it.store.uiState.value === state.state }
            ?.let { it.store.workflowsScreenSurface(state, screenFrames, it.scope) }

    private fun launchClockAlarms() {
        val alarmIntent = Intent(AlarmClock.ACTION_SHOW_ALARMS).apply {
            `package` = "ai.alphacompute.native.clock"
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launched = runCatching {
            startActivity(alarmIntent)
            true
        }.getOrDefault(false)
        if (!launched) {
            runCatching {
                startActivity(Intent(AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    private fun launchPhoneReminders() {
        val launcher = packageManager.getLaunchIntentForPackage("ai.alphacompute.native.reminders")
        if (launcher != null) {
            launcher.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { startActivity(launcher) }
        }
    }
}

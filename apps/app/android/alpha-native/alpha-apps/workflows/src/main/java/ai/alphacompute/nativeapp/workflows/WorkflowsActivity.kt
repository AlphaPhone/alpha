package ai.alphacompute.nativeapp.workflows

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.TransportMode
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.rememberAlphaThemeMode
import android.content.Intent
import android.os.Bundle
import android.provider.AlarmClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class WorkflowsActivity : ScreenActionActivity<WorkflowsScreenFrame>() {
    private lateinit var brokerProbe: AndroidBinderBrokerProbe
    private lateinit var transport: AlphaAgentTransport
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var cacheDb: AlphaWorkflowsCacheDatabase
    private lateinit var store: WorkflowsStore
    private var isActivityResumed by mutableStateOf(false)
    private var topResumed = false
    private var displayedState: WorkflowsUiState? = null
    private val screenFrames = WorkflowsScreenFrames()
    private val placements = ScreenPlacements(WorkflowLayer.LIST) { currentScreen() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        brokerProbe = AndroidBinderBrokerProbe(applicationContext)
        transport = ResilientAlphaAgentTransport(probe = brokerProbe)
        contextPublisher = AlphaContextPublisher.create(applicationContext, "workflows")
        cacheDb = AlphaWorkflowsCacheDatabase(applicationContext)
        store = WorkflowsStore(
            agentClient = WorkflowsAgentClient(brokerProbe),
            cache = SqliteWorkflowsCachePersistence(cacheDb),
        )
        handleIncomingIntent(intent)

        lifecycleScope.launch {
            transport.connectionState.collect { conn ->
                val live = conn.mode == TransportMode.BINDER_LIVE
                store.setAgentLive(live)
                if (live) {
                    store.refreshAll()
                }
            }
        }

        setContent {
            val activeThemeMode = rememberAlphaThemeMode(fallback = AlphaThemeMode.InkDark)
            AlphaAppTheme(themeMode = activeThemeMode) {
                val uiState = store.uiState.collectAsState().value
                val contextSnapshot = remember(uiState) { WorkflowsContextBuilder.fromState(uiState) }

                LaunchedEffect(isActivityResumed, contextSnapshot) {
                    if (isActivityResumed) {
                        contextPublisher.publish(contextSnapshot)
                    }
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
                        uiState = uiState,
                        onSelectTab = store::selectTab,
                        onPickFilters = { store.pickFilters(uiState, it) },
                        onApplyFilters = { store.applyFilters(uiState) },
                        onSearchChange = store::updateSearch,
                        onRefresh = { lifecycleScope.launch { store.refreshAll() } },
                        onOpenRoutine = { id -> lifecycleScope.launch { store.openRoutineDetail(id) } },
                        onCloseRoutine = store::closeRoutineDetail,
                        onToggleRoutine = { id -> lifecycleScope.launch { store.toggleRoutineEnabled(id) } },
                        onRunNow = { id -> lifecycleScope.launch { store.runRoutineNow(id) } },
                        onStopExecution = { runId, wfId -> lifecycleScope.launch { store.stopExecution(runId, wfId) } },
                        onDecideApproval = { id, approve -> lifecycleScope.launch { store.decideApproval(id, approve) } },
                        onOpenNewTrigger = { store.openNewTriggerEditor() },
                        onOpenDigestEditor = store::openDigestEditor,
                        onOpenClockAlarms = ::launchClockAlarms,
                        onOpenPhoneReminders = ::launchPhoneReminders,
                        onOpenEditTrigger = { id -> store.openEditTriggerEditor(id) },
                        onDeleteTrigger = { id -> lifecycleScope.launch { store.deleteTrigger(id) } },
                        onUpdateDraft = store::updateEditorDraft,
                        onSaveDraft = { lifecycleScope.launch { store.saveEditorDraft() } },
                        onCloseEditor = store::closeEditor,
                        onClearNotice = store::clearStatusNotice,
                    )
                }

                SideEffect {
                    displayedState = uiState
                    currentScreen()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        screenFrames.leave()
        screenFrames.pills.foregroundChanged(isActivityResumed && topResumed)
        screenRendered(null)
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
        screenFrames.pills.foregroundChanged(topResumed)
        lifecycleScope.launch { store.refreshAll() }
    }

    override fun onPause() {
        isActivityResumed = false
        screenFrames.leave()
        screenRendered(null)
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
        cacheDb.close()
        super.onDestroy()
    }

    override fun onAppBarForegroundChanged(topResumed: Boolean) {
        this.topResumed = topResumed
        if (topResumed) screenFrames.pills.foregroundChanged(isActivityResumed) else screenFrames.leave()
        currentScreen()
    }

    override fun currentScreen(): WorkflowsScreenFrame? {
        val state = displayedState?.takeIf { topResumed && isActivityResumed && it === store.uiState.value }
        val visible = state?.layer()?.let(placements::visible).orEmpty()
        return screenFrames.capture(state, visible).also(::screenRendered)
    }

    override fun describeScreen(state: WorkflowsScreenFrame) = store.workflowsScreenSurface(state, screenFrames)

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            WorkflowsAgentOpenHandler.apply(store, verified) { routineId ->
                lifecycleScope.launch { store.openRoutineDetail(routineId) }
            }
        }
    }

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

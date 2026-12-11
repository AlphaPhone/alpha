package ai.alphacompute.nativeapp.workflows

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.forSession
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.rememberAlphaThemeMode
import android.content.Intent
import android.os.Bundle
import android.provider.AlarmClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class WorkflowsActivity : ScreenActionActivity<WorkflowsScreenFrame>() {
    private lateinit var brokerProbe: AndroidBinderBrokerProbe
    private lateinit var transport: AlphaAgentTransport
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var cacheDb: AlphaWorkflowsCacheDatabase
    private lateinit var store: WorkflowsStore
    private var activeSession by mutableStateOf<ResidentSession?>(null)
    private lateinit var sessionScope: CoroutineScope
    private var pendingIntent: Intent? = null
    private var isActivityResumed by mutableStateOf(false)
    private var displayedState: WorkflowsUiState? = null
    private val screenFrames = WorkflowsScreenFrames()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        brokerProbe = AndroidBinderBrokerProbe(applicationContext)
        transport = ResilientAlphaAgentTransport(probe = brokerProbe)
        contextPublisher = AlphaContextPublisher.create(applicationContext, "workflows")
        pendingIntent = intent
        lifecycleScope.launch {
            transport.ownerSession.collect { session ->
                if (activeSession === session) return@collect
                closeSession()
                if (session == null) return@collect
                sessionScope = CoroutineScope(lifecycleScope.coroutineContext + SupervisorJob(lifecycleScope.coroutineContext[Job]))
                cacheDb = AlphaWorkflowsCacheDatabase(applicationContext, session)
                store = WorkflowsStore(
                    agentClient = WorkflowsAgentClient(brokerProbe.forSession(session)),
                    cache = SqliteWorkflowsCachePersistence(cacheDb),
                )
                activeSession = session
                if (isActivityResumed) refreshSession()
                pendingIntent?.let { queued ->
                    pendingIntent = null
                    handleIncomingIntent(queued)
                }
            }
        }

        setContent {
            val session = activeSession
            val observed = transport.ownerSession.collectAsState().value
            if (session == null || session !== observed) {
                AlphaAppTheme {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        TextButton(onClick = transport::connect) { Text("Waiting for Alpha. Retry") }
                    }
                }
                return@setContent
            }
            key(session) { AccountScreen(store, sessionScope) }
        }
    }

    @Composable
    private fun AccountScreen(store: WorkflowsStore, sessionScope: CoroutineScope) {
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

            WorkflowsScreen(
                uiState = uiState,
                onSelectTab = store::selectTab,
                onSearchChange = store::updateSearch,
                onRefresh = { sessionScope.launch { store.refreshAll() } },
                onOpenRoutine = { id -> sessionScope.launch { store.openRoutineDetail(id) } },
                onCloseRoutine = store::closeRoutineDetail,
                onToggleRoutine = { id -> sessionScope.launch { store.toggleRoutineEnabled(id) } },
                onRunNow = { id -> sessionScope.launch { store.runRoutineNow(id) } },
                onStopExecution = { runId, wfId -> sessionScope.launch { store.stopExecution(runId, wfId) } },
                onDecideApproval = { id, approve -> sessionScope.launch { store.decideApproval(id, approve) } },
                onOpenNewTrigger = { store.openNewTriggerEditor() },
                onOpenDigestEditor = {
                    store.openNewTriggerEditor(
                        initialName = "Daily digest",
                        initialInstructions = "Summarize my schedule and important messages.",
                    )
                },
                onOpenClockAlarms = ::launchClockAlarms,
                onOpenPhoneReminders = ::launchPhoneReminders,
                onOpenEditTrigger = { id -> store.openEditTriggerEditor(id) },
                onDeleteTrigger = { id -> sessionScope.launch { store.deleteTrigger(id) } },
                onUpdateDraft = store::updateEditorDraft,
                onSaveDraft = { sessionScope.launch { store.saveEditorDraft() } },
                onCloseEditor = store::closeEditor,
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
        if (activeSession == null || activeSession !== transport.ownerSession.value) pendingIntent = intent
        else handleIncomingIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        transport.connect()
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        refreshSession()
    }

    private fun refreshSession() {
        if (activeSession == null || activeSession !== transport.ownerSession.value) return
        sessionScope.launch { store.refreshAll() }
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

    private fun closeSession() {
        if (activeSession == null) return
        activeSession = null
        displayedState = null
        currentScreen()
        sessionScope.cancel()
        contextPublisher.clear()
        cacheDb.close()
    }

    override fun onDestroy() {
        closeSession()
        transport.disconnect()
        contextPublisher.close()
        super.onDestroy()
    }

    override fun currentScreen(): WorkflowsScreenFrame? {
        val state = displayedState?.takeIf {
            activeSession != null && activeSession === transport.ownerSession.value && it === store.uiState.value
        }
        return screenFrames.capture(state).also(::screenRendered)
    }

    override fun describeScreen(state: WorkflowsScreenFrame) = store.workflowsScreenSurface(state)

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent, activeSession)?.let { verified ->
            WorkflowsAgentOpenHandler.apply(store, verified) { routineId ->
                sessionScope.launch { store.openRoutineDetail(routineId) }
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

package ai.alphacompute.nativeapp.signal

import ai.alphacompute.nativeapp.chatkit.AlphaCommsTheme
import ai.alphacompute.nativeapp.chatkit.BinderResidentAgentClient
import ai.alphacompute.nativeapp.chatkit.ResidentAgentClient
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.TransportMode
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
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
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class SignalActivity : ScreenActionActivity<SignalScreenFrame>() {
    private lateinit var agentClient: ResidentAgentClient
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var store: SignalStore
    private val frameCache = SignalScreenFrameCache()
    private var renderedState: SignalUiState? = null
    private var isActivityResumed by mutableStateOf(false)
    private var pendingIntent: Intent? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        agentClient = BinderResidentAgentClient.create(applicationContext, "signal")
        contextPublisher = AlphaContextPublisher.create(applicationContext, "signal")
        store = SignalStore(SignalApiClient(agentClient))
        pendingIntent = intent

        setContent {
            AlphaCommsTheme {
                val uiState by store.uiState.collectAsState()
                val connectionState by agentClient.connectionState.collectAsState()
                val contextSnapshot = remember(uiState) { SignalContextBuilder.fromState(uiState) }

                LaunchedEffect(connectionState.mode) {
                    if (connectionState.mode == TransportMode.BINDER_LIVE) {
                        store.refreshStatusAndData()
                        pendingIntent?.let { queued ->
                            pendingIntent = null
                            handleIntent(queued)
                        }
                    }
                }

                LaunchedEffect(isActivityResumed, connectionState.mode, uiState.isLinkingFlow, uiState.isLinked) {
                    if (!isActivityResumed || connectionState.mode != TransportMode.BINDER_LIVE) return@LaunchedEffect
                    val intervalMs = when {
                        uiState.isLinkingFlow -> 2_000L
                        uiState.isLinked -> 5_000L
                        else -> return@LaunchedEffect
                    }
                    while (isActive) {
                        delay(intervalMs)
                        store.refreshStatusAndData()
                    }
                }

                LaunchedEffect(isActivityResumed, contextSnapshot) {
                    if (isActivityResumed) {
                        contextPublisher.publish(contextSnapshot)
                    }
                }

                BackHandler(enabled = uiState.activeChatId != null) {
                    lifecycleScope.launch { store.closeChat() }
                }

                SignalScreen(
                    uiState = uiState,
                    onRetryStatus = { lifecycleScope.launch { store.refreshStatusAndData() } },
                    onDeviceNameChange = store::updateDeviceName,
                    onStartLink = { lifecycleScope.launch { store.startDeviceLinking() } },
                    onPollLinkStatus = { lifecycleScope.launch { store.pollLinkStatus() } },
                    onFilterChange = { filter -> lifecycleScope.launch { store.setFilter(filter) } },
                    onSearchChange = store::updateSearchQuery,
                    onRunSearch = { lifecycleScope.launch { store.runSearch() } },
                    onOpenChat = { chatId -> lifecycleScope.launch { store.openChat(chatId) } },
                    onCloseChat = { lifecycleScope.launch { store.closeChat() } },
                    onComposerChange = store::updateComposer,
                    onSendMessage = { lifecycleScope.launch { store.sendMessage(userInitiatedTap = true) } },
                    onRequestAiDraft = { lifecycleScope.launch { store.generateAiDraftReply() } },
                    onInChatSearchToggle = store::setInChatSearchOpen,
                    onInChatSearchQueryChange = store::updateInChatSearchQuery,
                    onRunInChatSearch = { lifecycleScope.launch { store.runInChatSearch() } },
                    onApproveProposal = { lifecycleScope.launch { store.approvePendingProposal() } },
                    onDeclineProposal = { lifecycleScope.launch { store.declinePendingProposal() } },
                    onUnlinkConfirmChange = store::setUnlinkConfirmOpen,
                    onConfirmUnlink = { lifecycleScope.launch { store.unlinkDevice(wipe = true) } },
                    onDismissBanner = store::dismissBanner,
                )

                SideEffect {
                    renderedState = uiState
                    currentScreen()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        lifecycleScope.launch { handleIntent(intent) }
    }

    override fun onStart() {
        super.onStart()
        agentClient.connect()
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        lifecycleScope.launch { store.refreshStatusAndData() }
    }

    override fun onPause() {
        isActivityResumed = false
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        contextPublisher.disconnect()
        agentClient.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        contextPublisher.close()
        super.onDestroy()
    }

    override fun currentScreen(): SignalScreenFrame? {
        return frameCache.frame(store.uiState.value.takeIf { it === renderedState }).also(::screenRendered)
    }

    override fun describeScreen(state: SignalScreenFrame) = store.signalScreenSurface(state)

    private suspend fun handleIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            SignalAgentOpenHandler.apply(store, verified)
            return
        }
        val parsed = SignalIntentParser.parse(intent.action, intent.dataString) ?: return
        store.handleDeepLink(parsed)
    }
}

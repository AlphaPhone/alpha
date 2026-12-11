package ai.alphacompute.nativeapp.telegram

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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class TelegramActivity : ScreenActionActivity<TelegramScreenFrame>() {
    private lateinit var agentClient: ResidentAgentClient
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var store: TelegramStore
    private val frameCache = TelegramScreenFrameCache()
    private var renderedState: TelegramUiState? = null
    private val mountedState = MutableStateFlow<TelegramUiState?>(null)
    private var isActivityResumed by mutableStateOf(false)
    private var pendingIntent: Intent? = null
    private var pendingIntentVersion by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        agentClient = BinderResidentAgentClient.create(applicationContext, "telegram")
        contextPublisher = AlphaContextPublisher.create(applicationContext, "telegram")
        store = TelegramStore(TelegramApiClient(agentClient))
        pendingIntent = intent
        if (intent != null) {
            pendingIntentVersion += 1
        }

        setContent {
            AlphaCommsTheme {
                val uiState by store.uiState.collectAsState()
                val connectionState by agentClient.connectionState.collectAsState()
                val contextSnapshot = remember(uiState) { TelegramContextBuilder.fromState(uiState) }

                var binderReadyForQueuedIntents by remember { mutableStateOf(false) }

                LaunchedEffect(connectionState.mode) {
                    if (connectionState.mode == TransportMode.BINDER_LIVE) {
                        store.refreshStatusAndData()
                        binderReadyForQueuedIntents = true
                        pendingIntent?.let { queued ->
                            pendingIntent = null
                            handleIntent(queued)
                        }
                    } else {
                        binderReadyForQueuedIntents = false
                    }
                }

                LaunchedEffect(binderReadyForQueuedIntents, pendingIntentVersion) {
                    if (binderReadyForQueuedIntents) {
                        pendingIntent?.let { queued ->
                            pendingIntent = null
                            handleIntent(queued)
                        }
                    }
                }

                LaunchedEffect(
                    isActivityResumed,
                    connectionState.mode,
                    uiState.status?.stage,
                    uiState.status?.work,
                ) {
                    if (!isActivityResumed || connectionState.mode != TransportMode.BINDER_LIVE) return@LaunchedEffect
                    val stage = uiState.status?.stage
                    val work = uiState.status?.work
                    val pollMs = when {
                        stage == TelegramAuthStage.QR_PENDING -> 2_500L
                        stage == TelegramAuthStage.AUTHENTICATED -> 6_000L
                        work != null && work != "Idle" -> 2_500L
                        else -> return@LaunchedEffect
                    }
                    while (isActive) {
                        delay(pollMs)
                        store.refreshStatusAndData(isBackgroundPoll = true)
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

                TelegramScreen(
                    uiState = uiState,
                    onRetryStatus = { lifecycleScope.launch { store.refreshStatusAndData() } },
                    onSelectCountry = store::selectCountry,
                    onPhoneChange = store::updatePhoneInput,
                    onSubmitPhone = { lifecycleScope.launch { store.submitPhone() } },
                    onCodeChange = store::updateCodeInput,
                    onSubmitCode = { lifecycleScope.launch { store.submitCode() } },
                    onResendCode = { lifecycleScope.launch { store.resendCode() } },
                    onPasswordChange = store::updatePasswordInput,
                    onSubmitPassword = { lifecycleScope.launch { store.submitPassword() } },
                    onStartQr = { lifecycleScope.launch { store.startQrSignIn() } },
                    onBackToPhone = { lifecycleScope.launch { store.backToPhoneEntry() } },
                    onFilterChange = { filter -> lifecycleScope.launch { store.setFilter(filter) } },
                    onSearchChange = store::updateSearchQuery,
                    onRunSearch = { lifecycleScope.launch { store.runSearch() } },
                    onOpenChat = { chatId -> lifecycleScope.launch { store.openChat(chatId) } },
                    onCloseChat = { lifecycleScope.launch { store.closeChat() } },
                    onComposerChange = store::updateComposer,
                    onSendMessage = { lifecycleScope.launch { store.sendMessage(userInitiatedTap = true) } },
                    onRequestAiDraft = { lifecycleScope.launch { store.generateAiDraftReply() } },
                    onToggleMute = { lifecycleScope.launch { store.toggleMuteActiveChat() } },
                    onInChatSearchToggle = store::setInChatSearchOpen,
                    onInChatSearchQueryChange = store::updateInChatSearchQuery,
                    onRunInChatSearch = { lifecycleScope.launch { store.runInChatSearch() } },
                    onNewChatDialogChange = store::setNewChatDialogOpen,
                    onChatsMenuChange = store::setChatsMenuOpen,
                    onNewChatUsernameChange = store::updateNewChatUsername,
                    onResolveNewChat = {
                        lifecycleScope.launch { store.resolveAndOpenUsername(store.uiState.value.newChatUsername) }
                    },
                    onApproveProposal = { lifecycleScope.launch { store.approvePendingProposal() } },
                    onDeclineProposal = { lifecycleScope.launch { store.declinePendingProposal() } },
                    onSignOutConfirmChange = store::setSignOutConfirmOpen,
                    onSignOut = { lifecycleScope.launch { store.signOut() } },
                    onDismissBanner = store::dismissBanner,
                )

                SideEffect {
                    renderedState = uiState
                    currentScreen()
                    mountedState.value = uiState
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (agentClient.connectionState.value.mode == TransportMode.BINDER_LIVE) {
            lifecycleScope.launch { handleIntent(intent) }
        } else {
            pendingIntent = intent
            pendingIntentVersion += 1
        }
    }

    override fun onStart() {
        super.onStart()
        agentClient.connect()
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        if (agentClient.connectionState.value.mode == TransportMode.BINDER_LIVE) {
            lifecycleScope.launch { store.refreshStatusAndData() }
        }
    }

    override fun onPause() {
        isActivityResumed = false
        renderedState = null
        mountedState.value = null
        screenRendered(null)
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

    override fun currentScreen(): TelegramScreenFrame? {
        return frameCache.frame(store.uiState.value.takeIf { it === renderedState }).also(::screenRendered)
    }

    override fun describeScreen(state: TelegramScreenFrame) = store.telegramScreenSurface(state) { matches ->
        val drawn = mountedState.first { it == null || (it === store.uiState.value && matches(it)) }
        drawn != null
    }

    private suspend fun handleIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            TelegramAgentOpenHandler.apply(store, verified)
            return
        }
        val parsed = TelegramIntentParser.parse(intent.action, intent.dataString) ?: return
        store.handleDeepLink(parsed)
    }
}

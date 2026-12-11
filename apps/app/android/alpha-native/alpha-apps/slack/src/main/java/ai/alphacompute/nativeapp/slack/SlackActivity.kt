package ai.alphacompute.nativeapp.slack

import ai.alphacompute.nativeapp.chatkit.AlphaCommsTheme
import ai.alphacompute.nativeapp.chatkit.BinderResidentAgentClient
import ai.alphacompute.nativeapp.chatkit.ResidentAgentClient
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.TransportMode
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import android.content.Context
import android.content.Intent
import android.net.Uri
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

class SlackActivity : ScreenActionActivity<SlackScreenFrame>() {
    private lateinit var agentClient: ResidentAgentClient
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var store: SlackStore
    private val frameCache = SlackScreenFrameCache()
    private val renderedState = MutableStateFlow<SlackUiState?>(null)
    private var isActivityResumed by mutableStateOf(false)
    private var pendingIntent: Intent? = null
    private var pendingIntentVersion by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        agentClient = BinderResidentAgentClient.create(applicationContext, "slack")
        contextPublisher = AlphaContextPublisher.create(applicationContext, "slack")
        store = SlackStore(
            api = SlackApiClient(agentClient),
            oauthStateStore = SharedPrefsSlackOAuthStateStore(applicationContext),
        )
        pendingIntent = intent
        if (intent != null) {
            pendingIntentVersion += 1
        }

        setContent {
            AlphaCommsTheme {
                val uiState by store.uiState.collectAsState()
                val connectionState by agentClient.connectionState.collectAsState()
                val contextSnapshot = remember(uiState) { SlackContextBuilder.fromState(uiState) }

                var binderReadyForQueuedIntents by remember { mutableStateOf(false) }

                LaunchedEffect(connectionState.mode) {
                    if (connectionState.mode == TransportMode.BINDER_LIVE) {
                        val queued = pendingIntent
                        val queuedIsOAuth = queued != null && isOAuthCallbackIntent(queued)
                        if (queuedIsOAuth) {
                            pendingIntent = null
                            handleIntent(queued)
                            if (!store.uiState.value.isConnected) {
                                store.refreshAll(isBackgroundPoll = true)
                            }
                            binderReadyForQueuedIntents = true
                        } else {
                            store.refreshAll()
                            binderReadyForQueuedIntents = true
                            pendingIntent?.let { next ->
                                pendingIntent = null
                                handleIntent(next)
                            }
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

                LaunchedEffect(uiState.oauthAuthorizeUrlToOpen) {
                    val authUrl = uiState.oauthAuthorizeUrlToOpen ?: return@LaunchedEffect
                    store.consumeAuthorizeUrlEvent()
                    launchExternalOAuthBrowser(authUrl)
                }

                LaunchedEffect(isActivityResumed, connectionState.mode, uiState.isConnected) {
                    if (!isActivityResumed || connectionState.mode != TransportMode.BINDER_LIVE || !uiState.isConnected) {
                        return@LaunchedEffect
                    }
                    while (isActive) {
                        delay(8_000L)
                        store.refreshAll(isBackgroundPoll = true)
                    }
                }

                LaunchedEffect(isActivityResumed, contextSnapshot) {
                    if (isActivityResumed) {
                        contextPublisher.publish(contextSnapshot)
                    }
                }

                BackHandler(enabled = uiState.activeChannelId != null) {
                    if (uiState.activeThreadTs != null) {
                        store.closeThread()
                    } else {
                        lifecycleScope.launch { store.closeConversation() }
                    }
                }

                SlackScreen(
                    uiState = uiState,
                    onRetry = { lifecycleScope.launch { store.refreshAll() } },
                    onConnectWorkspace = { lifecycleScope.launch { store.startWorkspaceConnect() } },
                    onCancelConnect = store::cancelWorkspaceConnect,
                    onSelectWorkspace = { id -> lifecycleScope.launch { store.selectWorkspace(id) } },
                    onWorkspaceSwitcherChange = store::setWorkspaceSwitcherOpen,
                    onMenuChange = store::setMenuOpen,
                    onToggleChannelsCollapsed = store::toggleChannelsCollapsed,
                    onToggleDirectMessagesCollapsed = store::toggleDirectMessagesCollapsed,
                    onSectionChange = { section -> lifecycleScope.launch { store.setSection(section) } },
                    onSearchChange = store::updateSearchQuery,
                    onRunSearch = { lifecycleScope.launch { store.runSearch() } },
                    onOpenConversation = { ch -> lifecycleScope.launch { store.openConversation(ch) } },
                    onCloseConversation = { lifecycleScope.launch { store.closeConversation() } },
                    onOpenThread = { ts -> lifecycleScope.launch { store.openThread(ts) } },
                    onCloseThread = store::closeThread,
                    onComposerChange = store::updateComposer,
                    onSendMessage = { lifecycleScope.launch { store.sendMessage(userInitiatedTap = true) } },
                    onRequestAiDraft = { lifecycleScope.launch { store.generateAiDraftReply() } },
                    onToggleMute = { lifecycleScope.launch { store.toggleMuteActiveConversation() } },
                    onToggleReaction = { ts, name, mine ->
                        lifecycleScope.launch { store.toggleReaction(ts, name, mine) }
                    },
                    onNewDmDialogChange = store::setNewDmDialogOpen,
                    onNewDmQueryChange = { q -> lifecycleScope.launch { store.searchPeopleForDm(q) } },
                    onSelectDmUser = { uid -> lifecycleScope.launch { store.openDirectWithUser(uid) } },
                    onApproveDraft = { draft -> lifecycleScope.launch { store.approveDraft(draft) } },
                    onDeclineDraft = { draft -> lifecycleScope.launch { store.declineDraft(draft) } },
                    onSignOutConfirmChange = store::setSignOutConfirmOpen,
                    onSignOut = { lifecycleScope.launch { store.signOutActiveWorkspace() } },
                    onDismissBanner = store::dismissBanner,
                )

                SideEffect {
                    renderedState.value = uiState
                    currentScreen()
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
            lifecycleScope.launch { store.refreshAll() }
        }
    }

    override fun onPause() {
        isActivityResumed = false
        renderedState.value = null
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

    override fun currentScreen(): SlackScreenFrame? {
        return frameCache.frame(store.uiState.value.takeIf { it === renderedState.value }).also(::screenRendered)
    }

    override fun describeScreen(state: SlackScreenFrame) = store.slackScreenSurface(state) { matches ->
        renderedState.first { it == null || (it === store.uiState.value && matches(it)) } != null
    }

    private fun launchExternalOAuthBrowser(url: String) {
        if (!SlackOAuthValidator.isValidAuthorizeUrl(url)) {
            store.failWorkspaceConnect("Invalid Slack OAuth authorization URL returned by agent.")
            return
        }
        val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        val launched = runCatching {
            startActivity(browserIntent)
            true
        }.getOrDefault(false)
        if (!launched) {
            store.failWorkspaceConnect("No browser available to open Slack sign-in.")
        }
    }

    private fun isOAuthCallbackIntent(intent: Intent): Boolean {
        if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return false
        return SlackIntentParser.parse(intent.action, intent.dataString) is ParsedSlackIntent.OAuthCallback
    }

    private suspend fun handleIntent(intent: Intent?) {
        if (intent == null) return
        if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            SlackAgentOpenHandler.apply(store, verified)
            return
        }
        val rawUri = intent.dataString
        val parsed = SlackIntentParser.parse(intent.action, rawUri) ?: return
        when (parsed) {
            is ParsedSlackIntent.OAuthCallback -> {
                intent.data = null
                store.handleOAuthCallback(parsed)
            }
            is ParsedSlackIntent.DeepLink -> {
                intent.data = null
                store.handleDeepLink(parsed)
            }
        }
    }
}

private class SharedPrefsSlackOAuthStateStore(context: Context) : SlackOAuthStateStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): SlackPendingOAuthSession? {
        val state = prefs.getString(KEY_STATE, null)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val expiresAt = prefs.getLong(KEY_EXPIRES_AT, 0L)
        return SlackPendingOAuthSession(state = state, expiresAtMs = expiresAt)
    }

    override fun save(session: SlackPendingOAuthSession) {
        prefs.edit()
            .putString(KEY_STATE, session.state)
            .putLong(KEY_EXPIRES_AT, session.expiresAtMs)
            .apply()
    }

    override fun clear() {
        prefs.edit().remove(KEY_STATE).remove(KEY_EXPIRES_AT).apply()
    }

    companion object {
        private const val PREFS_NAME = "alpha_slack_oauth_state"
        private const val KEY_STATE = "pending_state"
        private const val KEY_EXPIRES_AT = "pending_expires_at_ms"
    }
}

package ai.alphacompute.nativeapp.slack

import ai.alphacompute.nativeapp.chatkit.AlphaCommsTheme
import ai.alphacompute.nativeapp.chatkit.BinderResidentAgentClient
import ai.alphacompute.nativeapp.chatkit.ResidentAgentClient
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.forSession
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.TransportMode
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SlackActivity : ScreenActionActivity<SlackScreenFrame>() {
    private lateinit var agentClient: ResidentAgentClient
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var store: SlackStore
    private var activeSession by mutableStateOf<ResidentSession?>(null)
    private val frameCache = SlackScreenFrameCache()
    private var renderedState: SlackUiState? = null
    private var isActivityResumed by mutableStateOf(false)
    private var pendingIntent: Intent? = null
    private var pendingImportVisit: Long? = null
    private var pendingIntentVersion by mutableIntStateOf(0)

    private val attachFileLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri != null) {
            importUploadFromUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        val probe = AndroidBinderBrokerProbe(applicationContext)
        agentClient = BinderResidentAgentClient(probe, "slack")
        contextPublisher = AlphaContextPublisher.create(applicationContext, "slack")
        lifecycleScope.launch {
            agentClient.ownerSession.collect { session ->
                if (activeSession === session) return@collect
                renderedState = null
                if (activeSession != null) pendingIntent = null
                pendingImportVisit = null
                contextPublisher.clear()
                if (session != null) {
                    val scopedClient = BinderResidentAgentClient(probe.forSession(session), "slack")
                    store = SlackStore(
                        api = SlackApiClient(scopedClient),
                        oauthStateStore = SharedPrefsSlackOAuthStateStore(applicationContext, session),
                    )
                }
                activeSession = session
                currentScreen()
            }
        }
        pendingIntent = intent
        if (intent != null) {
            pendingIntentVersion += 1
        }

        setContent {
            val session = activeSession
            val observed = agentClient.ownerSession.collectAsState().value
            if (session == null || session !== observed) {
                AlphaCommsTheme {
                    androidx.compose.material3.TextButton(onClick = agentClient::connect) {
                        androidx.compose.material3.Text("Waiting for Alpha. Retry")
                    }
                }
                return@setContent
            }
            androidx.compose.runtime.key(session) { AccountScreen(store) }
        }
    }

    @androidx.compose.runtime.Composable
    private fun AccountScreen(store: SlackStore) {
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
                if (isActivityResumed && store === this@SlackActivity.store &&
                    activeSession != null && activeSession === agentClient.ownerSession.value
                ) {
                    contextPublisher.publish(contextSnapshot)
                }
            }

            BackHandler(enabled = uiState.activeChannelId != null) {
                when {
                    uiState.editingMessage != null -> store.cancelEditMessage()
                    uiState.activeThreadTs != null -> store.closeThread()
                    else -> lifecycleScope.launch { store.closeConversation() }
                }
            }

            val accountRevision = store.accountRevision
            val avatarLoader = remember(store, accountRevision) {
                SlackAvatarLoader.createBitmapLoader()
            }
            androidx.compose.runtime.DisposableEffect(avatarLoader) {
                onDispose { avatarLoader.clear() }
            }
            SlackScreen(
                uiState = uiState,
                avatarLoader = avatarLoader,
                onRetry = { lifecycleScope.launch { store.refreshAll() } },
                onConnectWorkspace = { lifecycleScope.launch { store.startWorkspaceConnect() } },
                onCancelConnect = store::cancelWorkspaceConnect,
                onSelectWorkspace = { id -> lifecycleScope.launch { store.selectWorkspace(id) } },
                onWorkspaceSwitcherChange = store::setWorkspaceSwitcherOpen,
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
                onPickFile = ::launchFilePicker,
                onClearPendingUpload = store::clearPendingUpload,
                onBeginEditMessage = store::beginEditMessage,
                onCancelEditMessage = store::cancelEditMessage,
                onRequestDeleteMessage = store::requestDeleteMessage,
                onDismissDeleteMessage = store::dismissDeleteMessage,
                onConfirmDeleteMessage = { lifecycleScope.launch { store.confirmDeleteMessage() } },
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
                onSignOut = { lifecycleScope.launch { store.signOutActiveWorkspace(accountRevision) } },
                onDismissBanner = store::dismissBanner,
            )

            SideEffect {
                if (store === this@SlackActivity.store && activeSession != null && activeSession === agentClient.ownerSession.value) {
                    renderedState = uiState
                    currentScreen()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingIntent = intent
        pendingIntentVersion += 1
    }

    override fun onStart() {
        super.onStart()
        agentClient.connect()
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        if (activeSession != null && activeSession === agentClient.ownerSession.value &&
            agentClient.connectionState.value.mode == TransportMode.BINDER_LIVE
        ) {
            lifecycleScope.launch { store.refreshAll() }
        }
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
        agentClient.disconnect()
        contextPublisher.close()
        super.onDestroy()
    }

    override fun currentScreen(): SlackScreenFrame? {
        val state = if (activeSession != null && activeSession === agentClient.ownerSession.value) {
            store.uiState.value.takeIf { it === renderedState }
        } else null
        return frameCache.frame(state).also(::screenRendered)
    }

    override fun describeScreen(state: SlackScreenFrame) = store.slackScreenSurface(state)

    private fun launchFilePicker() {
        pendingImportVisit = store.chatVisit
        try {
            attachFileLauncher.launch("*/*")
        } catch (_: Exception) {
            store.reportError("File picker is unavailable on this device.")
        }
    }

    private fun importUploadFromUri(uri: Uri) {
        val session = activeSession ?: return
        val visit = pendingImportVisit ?: return
        pendingImportVisit = null
        if (visit != store.chatVisit || session !== agentClient.ownerSession.value) return
        lifecycleScope.launch {
            val outcome: Pair<SlackPendingUpload?, String?> = try {
                withContext(Dispatchers.IO) {
                    readBoundedUploadFromUri(uri)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: Exception) {
                null to (err.message ?: "Could not read selected file.")
            }
            if (session !== activeSession || session !== agentClient.ownerSession.value || visit != store.chatVisit) return@launch
            val (upload, errMsg) = outcome
            if (upload != null) {
                store.stageUpload(upload)
            } else {
                store.reportError(errMsg ?: "Could not read selected file.")
            }
        }
    }

    private fun readBoundedUploadFromUri(uri: Uri): Pair<SlackPendingUpload?, String?> {
        val rawName = resolveDisplayName(uri)
        val rawMime = contentResolver.getType(uri)
        val limit = SlackUploadPolicy.MAX_UPLOAD_BYTES
        val bytes = contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8_192)
            var total = 0
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                total += read
                if (total > limit) {
                    return null to "Attachments must be 4 MB or smaller."
                }
                out.write(buf, 0, read)
            }
            out.toByteArray()
        } ?: return null to "Unable to open selected file."
        return SlackUploadPolicy.validate(bytes, rawName, rawMime)
    }

    private fun resolveDisplayName(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) cursor.getString(idx)?.trim()?.takeIf { it.isNotEmpty() } else null
            } else {
                null
            }
        }
    } catch (_: Exception) {
        null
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
        AlphaNativeAgentOpenActivity.consumeHandoff(intent, activeSession)?.let { verified ->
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

private class SharedPrefsSlackOAuthStateStore(context: Context, session: ResidentSession) : SlackOAuthStateStore {
    private val prefs = context.applicationContext.getSharedPreferences("${PREFS_NAME}_${session.ownerScope}", Context.MODE_PRIVATE)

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

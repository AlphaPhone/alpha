package ai.alphacompute.nativeapp.inbox

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransportFactory
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.AlphaShareChoices
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.rememberAlphaThemeMode
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class InboxActivity : ScreenActionActivity<InboxScreenFrame>() {
    private lateinit var agentTransport: AlphaAgentTransport
    private lateinit var cloudProbe: AndroidPlatformCloudProbe
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var cacheDb: AlphaInboxCacheDatabase
    private lateinit var remoteImageLoader: InboxRemoteImageLoader
    private lateinit var avatarLoader: InboxSenderAvatarLoader
    private lateinit var store: InboxStore
    private var activeSession by mutableStateOf<ResidentSession?>(null)
    private lateinit var sessionScope: CoroutineScope
    private var pendingIntent: Intent? = null
    private var isActivityResumed by mutableStateOf(false)
    private var displayedState: InboxUiState? = null
    private val screenFrames = InboxScreenFrames()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        agentTransport = AlphaAgentTransportFactory.create(applicationContext)
        contextPublisher = AlphaContextPublisher.create(applicationContext, "inbox")
        remoteImageLoader = InboxRemoteImageLoader()
        avatarLoader = InboxSenderAvatarLoader(applicationContext, remoteImageLoader)
        pendingIntent = intent
        lifecycleScope.launch {
            agentTransport.ownerSession.collect { session ->
                if (activeSession === session) return@collect
                closeSession()
                if (session == null) return@collect
                sessionScope = CoroutineScope(lifecycleScope.coroutineContext + SupervisorJob(lifecycleScope.coroutineContext[Job]))
                cacheDb = AlphaInboxCacheDatabase(applicationContext, session)
                cloudProbe = AndroidPlatformCloudProbe(applicationContext) { agentTransport.ownerSession.value === session }
                store = InboxStore(
                    cloudClient = InboxCloudClient(cloudProbe),
                    cache = SqliteInboxCachePersistence(cacheDb),
                    attachmentSink = MediaStoreAttachmentSink(applicationContext),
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
            val observed = agentTransport.ownerSession.collectAsState().value
            if (session == null || session !== observed) {
                AlphaAppTheme {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        TextButton(onClick = agentTransport::connect) { Text("Waiting for Alpha. Retry") }
                    }
                }
                return@setContent
            }
            key(session) { AccountScreen(store, sessionScope) }
        }
    }

    @Composable
    private fun AccountScreen(store: InboxStore, sessionScope: CoroutineScope) {
        val activeThemeMode = rememberAlphaThemeMode(fallback = AlphaThemeMode.InkDark)
        AlphaAppTheme(themeMode = activeThemeMode) {
            val uiState = store.uiState.collectAsState().value
            val contextSnapshot = remember(uiState) { InboxContextBuilder.fromState(uiState) }

            LaunchedEffect(isActivityResumed, contextSnapshot) {
                if (isActivityResumed) {
                    contextPublisher.publish(contextSnapshot)
                }
            }

            LaunchedEffect(uiState.pendingAuthUrl) {
                val authUrl = uiState.pendingAuthUrl
                if (!authUrl.isNullOrBlank()) {
                    store.consumePendingAuthUrl()
                    openSafeHttpsUrl(authUrl)
                }
            }

            BackHandler(enabled = uiState.composeDraft != null || uiState.selectedMessageId != null) {
                if (uiState.composeDraft != null) {
                    store.closeCompose()
                } else {
                    store.closeMessage()
                }
            }

            InboxScreen(
                uiState = uiState,
                remoteImageLoader = remoteImageLoader,
                avatarLoader = avatarLoader,
                onSearchChange = store::updateSearchQuery,
                onSearchSubmit = { sessionScope.launch { store.submitSearch() } },
                onSelectAccount = { id -> sessionScope.launch { store.selectAccount(id) } },
                onSelectFolder = { folder -> sessionScope.launch { store.selectFolder(folder) } },
                onToggleUnreadOnly = {
                    store.toggleUnreadOnly()
                    sessionScope.launch { store.refreshFolderList() }
                },
                onShowImages = store::showImages,
                onRefresh = { sessionScope.launch { store.refreshAll() } },
                onLoadMore = { sessionScope.launch { store.refreshFolderList(loadMore = true) } },
                onOpenMessage = { id -> sessionScope.launch { store.openMessage(id) } },
                onCloseMessage = store::closeMessage,
                onToggleStar = { id -> sessionScope.launch { store.toggleStar(id) } },
                onArchive = { id -> sessionScope.launch { store.archiveMessage(id) } },
                onTrash = { id -> sessionScope.launch { store.trashMessage(id) } },
                onRestore = { id -> sessionScope.launch { store.restoreMessage(id) } },
                onUndoAction = { sessionScope.launch { store.undoLastAction() } },
                onClearPendingUndo = store::clearPendingUndo,
                onMarkUnread = { id -> sessionScope.launch { store.markReadState(id, unread = true) } },
                onDownloadAttachment = { msgId, att ->
                    sessionScope.launch { store.downloadAttachment(msgId, att) }
                },
                onOpenCompose = { store.openCompose() },
                onOpenReply = { summary, all -> store.openReply(summary, replyAll = all) },
                onOpenForward = { summary -> store.openForward(summary) },
                onUpdateDraft = store::updateComposeDraft,
                onSendDraft = { sessionScope.launch { store.sendCurrentDraft() } },
                onCloseCompose = store::closeCompose,
                onConnectGoogle = {
                    sessionScope.launch {
                        val url = store.startGoogleConnect()
                        if (url == null) {
                            openAlphaSettings()
                        }
                    }
                },
                onOpenSettings = ::openAlphaSettings,
                onOpenLink = ::openMailLink,
                onAskAlphaAboutMessage = { summary ->
                    val sender = MailTextUtils.senderDisplayName(summary.from)
                    AlphaCrossAppIntents.launchAskAlpha(
                        context = this,
                        initialPrompt = "Help me reply to \"$sender\" about \"${summary.subject}\"",
                    )
                },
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
        if (activeSession == null || activeSession !== agentTransport.ownerSession.value) pendingIntent = intent
        else handleIncomingIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        agentTransport.connect()
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        refreshSession()
    }

    private fun refreshSession() {
        val session = activeSession ?: return
        if (session !== agentTransport.ownerSession.value) return
        val store = store
        sessionScope.launch {
            val allowed = withContext(Dispatchers.IO) { AlphaShareChoices.readImagesAllowed(applicationContext) }
            if (!allowed) {
                remoteImageLoader.clear()
                avatarLoader.clearRemoteCache()
            }
            store.readSettingsImages(allowed)
        }
        val bound = cloudProbe.connect(
            onConnected = {
                if (activeSession === session) sessionScope.launch { store.refreshAll() }
            },
            onDisconnected = {
                if (activeSession === session && isActivityResumed) sessionScope.launch { store.refreshAll() }
            },
        )
        if (!bound) sessionScope.launch { store.refreshAll() }
    }

    override fun onPause() {
        isActivityResumed = false
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        contextPublisher.disconnect()
        if (activeSession != null) cloudProbe.disconnect()
        super.onStop()
    }

    private fun closeSession() {
        if (activeSession == null) return
        activeSession = null
        displayedState = null
        currentScreen()
        sessionScope.cancel()
        contextPublisher.clear()
        cloudProbe.disconnect()
        avatarLoader.clearAll()
        remoteImageLoader.clear()
        cacheDb.close()
    }

    override fun onDestroy() {
        closeSession()
        agentTransport.disconnect()
        contextPublisher.close()
        super.onDestroy()
    }

    override fun currentScreen(): InboxScreenFrame? {
        val state = displayedState?.takeIf {
            activeSession != null && activeSession === agentTransport.ownerSession.value && it === store.uiState.value
        }
        return screenFrames.capture(state).also(::screenRendered)
    }

    override fun describeScreen(state: InboxScreenFrame) = store.inboxScreenSurface(state)

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent, activeSession)?.let { verified ->
            InboxAgentOpenHandler.apply(store, verified) { msgId ->
                sessionScope.launch { store.openMessage(msgId) }
            }
            return
        }
        val uriStr = intent.dataString
        if (!uriStr.isNullOrBlank()) {
            MailtoIntentParser.parse(uriStr)?.let { draft ->
                store.openCompose(draft)
                return
            }
        }
        if (intent.action == Intent.ACTION_SENDTO) {
            val recipients = intent.getStringArrayExtra(Intent.EXTRA_EMAIL)?.joinToString(", ").orEmpty()
            val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty()
            val body = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            if (recipients.isNotEmpty() || subject.isNotEmpty() || body.isNotEmpty()) {
                store.openCompose(
                    ComposeDraft(
                        mode = ComposeMode.COMPOSE,
                        toText = recipients,
                        subject = subject,
                        bodyText = body,
                    ),
                )
            }
        }
    }

    private fun openSafeHttpsUrl(url: String) {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return
        if (!"https".equals(uri.scheme, ignoreCase = true) || uri.host.isNullOrBlank()) return
        runCatching { startActivity(browsableViewIntent(uri)) }
    }

    private fun openMailLink(url: String) {
        val safeUrl = InboxRichBodyParser.sanitizeLinkHref(url) ?: return
        val uri = runCatching { Uri.parse(safeUrl) }.getOrNull() ?: return
        try {
            startActivity(browsableViewIntent(uri).setPackage(NATIVE_BROWSER_PACKAGE))
        } catch (_: ActivityNotFoundException) {
            runCatching { startActivity(browsableViewIntent(uri)) }
        }
    }

    private fun browsableViewIntent(uri: Uri) = Intent(Intent.ACTION_VIEW, uri).apply {
        addCategory(Intent.CATEGORY_BROWSABLE)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun openAlphaSettings() {
        val osSettingsIntent = Intent(ACTION_OS_SETTINGS_OPEN).apply {
            setPackage(OS_SETTINGS_PACKAGE)
            putExtra(EXTRA_OS_SETTINGS_ROUTE, OS_SETTINGS_ROUTE_ACCOUNT)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (runCatching { startActivity(osSettingsIntent) }.isSuccess) return
        val legacySettingsIntent = Intent(AlphaBinderContract.ACTION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (runCatching { startActivity(legacySettingsIntent) }.isSuccess) return
        val systemSettingsIntent = Intent(android.provider.Settings.ACTION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { startActivity(systemSettingsIntent) }
    }

    companion object {
        const val OS_SETTINGS_PACKAGE = "ai.alphacompute.os.settings"
        const val NATIVE_BROWSER_PACKAGE = "ai.alphacompute.native.browser"
        const val ACTION_OS_SETTINGS_OPEN = "ai.alphacompute.os.settings.OPEN"
        const val EXTRA_OS_SETTINGS_ROUTE = "ai.alphacompute.os.settings.EXTRA_ROUTE"
        const val OS_SETTINGS_ROUTE_ACCOUNT = "account"
    }
}

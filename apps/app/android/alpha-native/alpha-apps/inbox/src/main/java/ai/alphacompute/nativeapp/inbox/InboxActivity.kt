package ai.alphacompute.nativeapp.inbox

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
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
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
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
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class InboxTask(application: Application) : AndroidViewModel(application) {
    val transport = AlphaAgentTransportFactory.create(application)
    private val current = MutableStateFlow<Mailbox?>(null)
    val mailbox = current.asStateFlow()

    inner class Mailbox(val owner: ResidentSession) {
        val scope = CoroutineScope(viewModelScope.coroutineContext + SupervisorJob(viewModelScope.coroutineContext[Job]))
        private val database = AlphaInboxCacheDatabase(getApplication<Application>(), owner)
        val cloud = AndroidPlatformCloudProbe(getApplication<Application>()) { transport.ownerSession.value === owner }
        val store = InboxStore(
            cloudClient = InboxCloudClient(cloud),
            cache = SqliteInboxCachePersistence(database),
            attachmentSink = MediaStoreAttachmentSink(getApplication<Application>()),
        )

        fun close() {
            scope.cancel()
            cloud.disconnect()
            database.close()
        }
    }

    init {
        viewModelScope.launch {
            transport.ownerSession.collect { owner ->
                current.value?.close()
                current.value = owner?.let { Mailbox(it) }
            }
        }
    }

    override fun onCleared() {
        current.value?.close()
        transport.disconnect()
    }
}

class InboxActivity : ScreenActionActivity<InboxScreenFrame>() {
    private val task by viewModels<InboxTask>()
    private val agentTransport get() = task.transport
    private lateinit var cloudProbe: AndroidPlatformCloudProbe
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var remoteImageLoader: InboxRemoteImageLoader
    private lateinit var avatarLoader: InboxSenderAvatarLoader
    private lateinit var store: InboxStore
    private var activeSession by mutableStateOf<ResidentSession?>(null)
    private lateinit var sessionScope: CoroutineScope
    private var pendingIntent: Intent? = null
    private var isActivityResumed by mutableStateOf(false)
    private var displayedState: InboxUiState? = null
    private val screenFrames = InboxScreenFrames()
    private var activeEmailReview by mutableStateOf<InboxEmailReview?>(null)
    private var noticeReceipt: String? = null
    private var openingNotice: Job? = null
    private var imageSettings: Job? = null
    private var imagesReady by mutableStateOf(false)
    private var noticeQuestion: InboxNotice? = null
    private var noticeSettings by mutableStateOf<GoogleMailAccount?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        contextPublisher = AlphaContextPublisher.create(applicationContext, "inbox")
        remoteImageLoader = InboxRemoteImageLoader()
        avatarLoader = InboxSenderAvatarLoader(applicationContext, remoteImageLoader)
        if (savedInstanceState == null) pendingIntent = intent
        lifecycleScope.launch {
            task.mailbox.collect { mailbox ->
                if (activeSession === mailbox?.owner) return@collect
                closeSession()
                if (mailbox == null || mailbox.owner !== agentTransport.ownerSession.value) return@collect
                sessionScope = mailbox.scope
                cloudProbe = mailbox.cloud
                store = mailbox.store
                activeSession = mailbox.owner
                pendingIntent?.let { queued ->
                    pendingIntent = null
                    handleIncomingIntent(queued)
                }
                if (isActivityResumed) refreshSession()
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
            key(session) { AccountScreen(store, sessionScope, session) }
        }
    }

    @Composable
    private fun AccountScreen(store: InboxStore, sessionScope: CoroutineScope, session: ResidentSession) {
        val activeThemeMode = rememberAlphaThemeMode(fallback = AlphaThemeMode.InkDark)
        AlphaAppTheme(themeMode = activeThemeMode) {
            val uiState = store.uiState.collectAsState().value
            val contextSnapshot = remember(uiState) { InboxContextBuilder.fromState(uiState) }

            LaunchedEffect(isActivityResumed, contextSnapshot) {
                if (isActivityResumed && session === agentTransport.ownerSession.value) {
                    contextPublisher.publish(contextSnapshot)
                }
            }

            LaunchedEffect(isActivityResumed, uiState.pendingAuthUrl) {
                if (!isActivityResumed || session !== agentTransport.ownerSession.value) return@LaunchedEffect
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
                uiState = if (imagesReady) uiState else uiState.copy(loadRemoteImages = false, shownImageMessageIds = emptySet()),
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
                onShowImages = { id ->
                    if (imagesReady && isActivityResumed && activeSession === session &&
                        session === agentTransport.ownerSession.value && uiState === store.uiState.value
                    ) store.showImages(id)
                },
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
                    lifecycleScope.launch {
                        if (!isActivityResumed || session !== agentTransport.ownerSession.value) return@launch
                        val url = store.startGoogleConnect()
                        if (url == null && isActivityResumed && session === agentTransport.ownerSession.value) {
                            openAlphaSettings()
                        }
                    }
                },
                onOpenSettings = ::openAlphaSettings,
                onNoticeSettings = {
                    if (isActivityResumed && activeSession === session && session === agentTransport.ownerSession.value &&
                        uiState === store.uiState.value
                    ) noticeSettings = uiState.activeAccount
                },
                onOpenLink = ::openMailLink,
                onAskAlphaAboutMessage = { summary ->
                    if (activeSession === session && session === agentTransport.ownerSession.value &&
                        uiState === store.uiState.value && isActivityResumed
                    ) activeEmailReview = store.reviewMessage(summary)
                },
                onClearNotice = store::clearStatusNotice,
            )

            val account = noticeSettings
            if (account != null && account == uiState.activeAccount && isActivityResumed && uiState.selectedMessageId == null &&
                uiState.composeDraft == null && activeEmailReview == null
            ) {
                InboxNoticePreferences(
                    account = account,
                    connected = uiState.connectionStatus == InboxConnectionStatus.CONNECTED,
                    request = { method ->
                        if (activeSession === session && session === agentTransport.ownerSession.value && noticeSettings === account &&
                            isActivityResumed && store.uiState.value.activeAccount == account && AlphaCrossAppIntents.isUnlocked(this)
                        ) cloudProbe.notice(session, method, account.connectionId) else null
                    },
                    onDismiss = { noticeSettings = null },
                )
            } else if (account != null) {
                SideEffect { if (noticeSettings === account) noticeSettings = null }
            }
            val review = activeEmailReview
            if (review != null && isActivityResumed && review.matches(uiState)) {
                InboxReviewDialog(
                    review = review,
                    onDismiss = { if (activeEmailReview === review) dismissReview() },
                    onSend = { turn ->
                        fun current() = activeEmailReview === review && isActivityResumed &&
                            session === activeSession && session === agentTransport.ownerSession.value &&
                            AlphaCrossAppIntents.isUnlocked(this) && review.matches(store.uiState.value)
                        val notice = noticeQuestion
                        val checked = current() && store.recheckMessage(review) && current()
                        val admitted = checked && (notice == null || notice.matches(review) &&
                            cloudProbe.notice(session, "consume", notice.token) != null)
                        if (admitted && current()) {
                            noticeQuestion = null
                            turn.launch(this, session)
                        } else false
                    },
                )
            } else if (review != null) {
                SideEffect { if (activeEmailReview === review) dismissReview() }
            }
            SideEffect {
                displayedState = uiState
                currentScreen()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        retireNotice()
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
        imageSettings?.cancel()
        imageSettings = lifecycleScope.launch {
            val allowed = withContext(Dispatchers.IO) { AlphaShareChoices.readImagesAllowed(applicationContext) }
            if (!isActivityResumed || session !== agentTransport.ownerSession.value || session !== activeSession) return@launch
            if (!allowed) {
                avatarLoader.clearRemoteCache()
                remoteImageLoader.clear()
            }
            store.readSettingsImages(allowed)
            imagesReady = true
        }
        val bound = cloudProbe.connect(
            onConnected = {
                if (activeSession === session && isActivityResumed && !openPendingNotice()) {
                    sessionScope.launch { store.refreshAll() }
                }
            },
            onDisconnected = {
                if (activeSession === session && isActivityResumed) sessionScope.launch { store.refreshAll() }
            },
        )
        if (!bound) sessionScope.launch { store.refreshAll() }
    }

    private fun suspendImages() {
        imageSettings?.cancel()
        imageSettings = null
        imagesReady = false
    }

    override fun onPause() {
        suspendImages()
        avatarLoader.clearRemoteCache()
        remoteImageLoader.retireRequests()
        retireNotice()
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
        retireNotice()
        suspendImages()
        activeSession = null
        displayedState = null
        currentScreen()
        contextPublisher.clear()
        cloudProbe.disconnect()
        avatarLoader.clearAll()
        remoteImageLoader.clear()
    }

    override fun onDestroy() {
        closeSession()
        contextPublisher.close()
        super.onDestroy()
    }

    override fun currentScreen(): InboxScreenFrame? {
        val state = displayedState?.takeIf {
            noticeSettings == null && activeEmailReview == null && activeSession != null && activeSession === agentTransport.ownerSession.value &&
                it === store.uiState.value
        }
        return screenFrames.capture(state).also(::screenRendered)
    }

    override fun describeScreen(state: InboxScreenFrame) = store.inboxScreenSurface(state)

    private fun dismissReview() {
        activeEmailReview = null
        val notice = noticeQuestion ?: return
        noticeQuestion = null
        val session = activeSession ?: return
        val probe = cloudProbe
        sessionScope.launch(start = CoroutineStart.UNDISPATCHED) {
            probe.notice(session, "releaseQuestion", notice.token)
        }
    }

    private fun retireNotice() {
        noticeSettings = null
        openingNotice?.cancel()
        openingNotice = null
        noticeReceipt = null
        dismissReview()
    }

    private fun openPendingNotice(): Boolean {
        if (openingNotice?.isActive == true) return true
        val receipt = noticeReceipt ?: return false
        val session = activeSession ?: return false
        val probe = cloudProbe
        val mailbox = store
        fun current() = isActivityResumed && session === activeSession && session === agentTransport.ownerSession.value &&
            noticeReceipt == receipt && AlphaCrossAppIntents.isUnlocked(this)
        if (!current() || !probe.isConnected) return false
        openingNotice = lifecycleScope.launch {
            try {
                val notice = InboxNotice.parse(probe.notice(session, "claimNativeTap", receipt))
                if (!current()) return@launch
                if (notice == null) {
                    mailbox.noticeUnavailable()
                    return@launch
                }
                if (notice.question) noticeQuestion = notice
                val message = mailbox.openNotice(notice, ::current)
                if (!current()) return@launch
                if (message == null) {
                    dismissReview()
                    mailbox.noticeUnavailable()
                } else if (notice.question) {
                    val review = mailbox.reviewMessage(message)
                    if (review == null || !notice.matches(review)) dismissReview() else activeEmailReview = review
                } else if (probe.notice(session, "consume", notice.token) == null && current()) {
                    mailbox.noticeUnavailable()
                }
            } finally {
                if (noticeReceipt == receipt) noticeReceipt = null
            }
        }
        return true
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent, activeSession)?.let { verified ->
            val target = verified.parseTarget()
            if (target?.host == "inbox" && target.firstSegment() == "notice") {
                val receipt = target.secondSegment()
                if (target.pathSegments.size != 2 || !InboxNotice.validReceipt(receipt) || !store.acceptsExternalNavigation()) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                } else {
                    noticeReceipt = receipt
                    openPendingNotice()
                }
                return
            }
            InboxAgentOpenHandler.apply(store, verified) { msgId ->
                val target = store
                sessionScope.launch { target.openMessage(msgId) }
            }
            return
        }
        if (!store.acceptsExternalNavigation()) return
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

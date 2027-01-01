package ai.alphacompute.nativeapp.inbox

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransportFactory
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.AlphaShareChoices
import ai.alphacompute.nativeapp.common.screen.CLEAR_SEARCH_LABEL
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import ai.alphacompute.nativeapp.common.screen.SearchPillFrames
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeapp.common.ui.AlphaCoreWaitingScreen
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.rememberAlphaThemeMode
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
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
import androidx.core.net.toUri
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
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

        private val unwatch = InboxGrantProvider.watch(store, owner.ownerScope)

        fun close() {
            unwatch()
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
    private var boundMailbox: InboxTask.Mailbox? = null
    private val cloudProbe get() = checkNotNull(boundMailbox).cloud
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var remoteImageLoader: InboxRemoteImageLoader
    private lateinit var avatarLoader: InboxSenderAvatarLoader
    private val store get() = checkNotNull(boundMailbox).store
    private var activeSession by mutableStateOf<ResidentSession?>(null)
    private val sessionScope get() = checkNotNull(boundMailbox).scope
    private var pendingIntent: Intent? = null
    private var isActivityResumed by mutableStateOf(false)
    private var displayedState: InboxUiState? = null
    private var activeEmailReview by mutableStateOf<InboxEmailReview?>(null)
    private var pendingNotice by mutableStateOf<InboxNoticeOpening?>(null)
    private var imageSettings: Job? = null
    private var imagesReady by mutableStateOf(false)
    private var noticeQuestion: InboxNotice? = null
    private var noticeSettings by mutableStateOf<GoogleMailAccount?>(null)
    private var screenForeground by mutableStateOf(false)
    private val covered get() = noticeSettings != null || activeEmailReview != null || pendingNotice != null
    private val visit = MutableStateFlow<InboxVisit?>(null)
    private val placements = ScreenPlacements(InboxGroup.MAIN) { currentScreen() }
    private val mail = InboxMailPlacements { currentScreen() }
    private val mounted = MutableStateFlow<InboxScreenFrame?>(null)
    private val searchPills = SearchPillFrames<InboxUiState> { it.searchQuery }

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
                boundMailbox = mailbox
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
                    AlphaCoreWaitingScreen(agentTransport)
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
            val obscured = covered
            val contextSnapshot = remember(uiState, obscured) { InboxContextBuilder.fromState(uiState, obscured) }
            SideEffect {
                if (contextSnapshot.sensitive) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                else if (session === agentTransport.ownerSession.value) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }

            PublishScreenContext(contextPublisher, isActivityResumed, contextSnapshot, uiState) {
                screenForeground && obscured == covered && session === activeSession &&
                    session === agentTransport.ownerSession.value && uiState === store.uiState.value
            }

            LaunchedEffect(isActivityResumed, uiState.pendingAuthUrl) {
                if (!isActivityResumed || session !== agentTransport.ownerSession.value) return@LaunchedEffect
                val authUrl = uiState.pendingAuthUrl
                if (!authUrl.isNullOrBlank()) {
                    store.consumePendingAuthUrl()
                    openSafeHttpsUrl(authUrl)
                }
            }

            fun currentComposer() = isActivityResumed && !covered && activeSession === session &&
                session === agentTransport.ownerSession.value && store.uiState.value === uiState &&
                AlphaCrossAppIntents.isUnlocked(this)

            BackHandler(enabled = uiState.composeDraft != null || uiState.selectedMessageId != null) {
                when {
                    uiState.composeDraft != null && !currentComposer() -> Unit
                    uiState.pendingComposeDraft != null -> store.dismissPendingComposeDraft()
                    uiState.isSending -> Unit
                    uiState.discarding -> store.answerDiscard(uiState, discard = false)
                    uiState.composeDraft != null -> store.closeCompose(uiState)
                    else -> store.closeMessage()
                }
            }

            CompositionLocalProvider(LocalInboxPlacements provides placements, LocalInboxMail provides mail) {
                InboxScreen(
                    uiState = if (imagesReady) uiState else uiState.copy(loadRemoteImages = false, shownImageMessageIds = emptySet()),
                    remoteImageLoader = remoteImageLoader,
                    avatarLoader = avatarLoader,
                    onSearchOpen = store::setSearchOpen,
                    onMenuOpen = store::setMenuOpen,
                    onSearchPlaced = { pill, visible ->
                        searchPills.placed(pill, visible)
                        currentScreen()
                    },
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
                    onRefresh = {
                        avatarLoader.refreshContacts()
                        sessionScope.launch { store.refreshAll() }
                    },
                    onLoadMore = { sessionScope.launch { store.refreshFolderList(loadMore = true) } },
                    onOpenMessage = { id -> sessionScope.launch { store.openMessage(id) } },
                    onCloseMessage = store::closeMessage,
                    onToggleStar = { id -> sessionScope.launch { store.toggleStar(id) } },
                    onArchive = { id -> sessionScope.launch { store.archiveMessage(id) } },
                    onTrash = { id -> sessionScope.launch { store.trashMessage(id) } },
                    onRestore = { id -> sessionScope.launch { store.restoreMessage(id) } },
                    onUndoAction = { sessionScope.launch { store.undoLastAction() } },
                    onClearPendingUndo = store::clearPendingUndo,
                    onToggleRead = {
                        sessionScope.launch {
                            if (isActivityResumed && !covered && activeSession === session &&
                                session === agentTransport.ownerSession.value
                            ) store.toggleRead(uiState)
                        }
                    },
                    onDownloadAttachment = { msgId, att ->
                        sessionScope.launch { store.downloadAttachment(msgId, att) }
                    },
                    onOpenCompose = { store.openCompose() },
                    onOpenReply = { summary, all -> store.openReply(summary, replyAll = all) },
                    onOpenForward = { summary -> store.openForward(summary) },
                    onUpdateDraft = store::updateComposeDraft,
                    onSendDraft = { againAfter ->
                        sessionScope.launch {
                            if (isActivityResumed && !covered && activeSession === session &&
                                session === agentTransport.ownerSession.value && AlphaCrossAppIntents.isUnlocked(this@InboxActivity)
                            ) store.sendCurrentDraft(uiState, againAfter)
                        }
                    },
                    onCloseCompose = { if (currentComposer()) store.closeCompose(uiState) },
                    onAnswerDiscard = { discard -> if (currentComposer()) store.answerDiscard(uiState, discard) },
                    onConfirmReplaceDraft = {
                        if (isActivityResumed && session === agentTransport.ownerSession.value) {
                            uiState.pendingComposeDraft?.let { store.confirmReplaceComposeDraft(it) }
                        }
                    },
                    onDismissPendingDraft = store::dismissPendingComposeDraft,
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
                        if (isActivityResumed && !covered && activeSession === session && session === agentTransport.ownerSession.value &&
                            uiState === store.uiState.value
                        ) noticeSettings = uiState.activeAccount
                    },
                    onOpenLink = ::openMailLink,
                    onAskAlphaAboutMessage = { summary ->
                        if (activeSession === session && session === agentTransport.ownerSession.value &&
                            uiState === store.uiState.value && isActivityResumed && !covered
                        ) activeEmailReview = store.reviewMessage(summary)
                    },
                    onClearNotice = store::clearStatusNotice,
                )
            }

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
                displayedState = uiState.takeIf {
                    isActivityResumed && session === activeSession && session === agentTransport.ownerSession.value
                }
                currentScreen()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        retireScreenVisit()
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
        avatarLoader.refreshContacts()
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
        fun disconnected() {
            if (activeSession !== session || session !== agentTransport.ownerSession.value || !isActivityResumed) return
            val opening = pendingNotice
            if (opening != null) opening.cancelOpening(unavailable = true)
            else sessionScope.launch { store.refreshAll() }
        }
        val bound = cloudProbe.connect(
            onConnected = {
                if (activeSession === session && isActivityResumed && !openPendingNotice()) {
                    sessionScope.launch { store.refreshAll() }
                }
            },
            onDisconnected = ::disconnected,
        )
        if (!bound) disconnected()
    }

    private fun suspendImages() {
        imageSettings?.cancel()
        imageSettings = null
        imagesReady = false
    }

    override fun onPause() {
        if (activeSession != null) store.answerDiscard(store.uiState.value, discard = false)
        suspendImages()
        avatarLoader.clearRemoteCache()
        remoteImageLoader.retireRequests()
        retireNotice()
        isActivityResumed = false
        displayedState = null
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
        boundMailbox = null
        avatarLoader.clearAll()
        remoteImageLoader.clear()
    }

    override fun onDestroy() {
        closeSession()
        contextPublisher.close()
        super.onDestroy()
    }

    private fun retireScreenVisit() {
        visit.value?.active = false
        visit.value = null
        screenRendered(null)
        mounted.value = null
        searchPills.foregroundChanged(false)
        if (activeSession != null) store.invalidateListRead()
    }

    override fun onAppBarForegroundChanged(topResumed: Boolean) {
        screenForeground = topResumed
        if (!topResumed) contextPublisher.clear()
        if (!topResumed) retireScreenVisit() else currentScreen()
    }

    override fun currentScreen(): InboxScreenFrame? {
        if (!screenForeground || !isActivityResumed || activeSession == null ||
            activeSession !== agentTransport.ownerSession.value || covered
        ) {
            if (visit.value != null) retireScreenVisit()
            return null
        }
        if (visit.value == null) visit.value = InboxVisit()
        searchPills.foregroundChanged(true)
        val active = visit.value
        val state = displayedState?.takeIf { it === store.uiState.value }
        val search = searchPills.capture(state?.takeIf {
            it.showsSearch && !it.menuOpen && it.composeDraft == null && it.selectedMessageId == null
        })
        val frame = if (state == null || active == null) null else {
            val group = if (state.menuOpen) InboxGroup.MENU else InboxGroup.MAIN
            val visible = placements.visible(group).toMutableSet()
            val pending = state.pendingUndo
            if (pending != null && visible.remove("Undo-${pending.id}")) visible.add("Undo")
            if (search != null && INBOX_CLOSE_SEARCH in visible) {
                visible.add(INBOX_SEARCH_LABEL)
                if (search.clearVisible) visible.add(CLEAR_SEARCH_LABEL)
            }
            val rows = if (state.selectedMessageId == null && state.composeDraft == null && !state.menuOpen) {
                mail.visible(rowViewportBottom())
            } else emptyList()
            val body = if (state.selectedMessageId != null && state.composeDraft == null) mail.renderedBody() else null
            mounted.value?.takeIf {
                it.visit === active && it.state === state && it.visible == visible && it.search === search &&
                    it.rows == rows && it.body === body
            } ?: InboxScreenFrame(state, visible, search, active, rows, body)
        }
        screenRendered(frame)
        mounted.value = frame
        return frame
    }

    override fun describeScreen(state: InboxScreenFrame): ai.alphacompute.nativeapp.common.screen.ScreenSurface? {
        if (!state.visit.active || visit.value !== state.visit || activeSession !== agentTransport.ownerSession.value) return null
        val mailbox = store
        val current = actionVisitCurrent {
            state.visit.active && visit.value === state.visit && screenForeground && isActivityResumed && !covered &&
                activeSession != null && activeSession === agentTransport.ownerSession.value && AlphaCrossAppIntents.isUnlocked(this)
        }
        return mailbox.inboxScreenSurface(state, sessionScope, avatarLoader::refreshContacts, current) { expected, matches ->
            fun confirmed(frame: InboxScreenFrame?) =
                frame != null && frame.visit === state.visit && frame.state === expected && matches(frame)
            val result = combine(visit, mailbox.uiState, mounted) { active, live, rendered ->
                if (active !== state.visit || live !== expected) false else true.takeIf { confirmed(rendered) }
            }.first { it != null }
            true.takeIf { result == true && confirmed(currentScreen()) }
        }
    }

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
        val opening = pendingNotice
        pendingNotice = null
        opening?.cancelOpening()
        dismissReview()
    }

    private fun awaitNotice(receipt: String) {
        val session = activeSession ?: return
        val mailbox = store
        pendingNotice = InboxNoticeOpening(lifecycleScope, receipt, mailbox.noticeVisit) { opening, unavailable ->
            if (pendingNotice === opening) {
                pendingNotice = null
                if (noticeQuestion != null && activeEmailReview == null) dismissReview()
                if (unavailable && isActivityResumed && session === activeSession &&
                    session === agentTransport.ownerSession.value && AlphaCrossAppIntents.isUnlocked(this)
                ) {
                    sessionScope.launch { mailbox.noticeUnavailable() }
                }
                currentScreen()
            }
        }
        openPendingNotice()
    }

    private fun openPendingNotice(): Boolean {
        val opening = pendingNotice ?: return false
        val session = activeSession ?: return false
        val probe = cloudProbe
        val mailbox = store
        fun current() = isActivityResumed && session === activeSession && session === agentTransport.ownerSession.value &&
            pendingNotice === opening && AlphaCrossAppIntents.isUnlocked(this)
        if (!current() || !probe.isConnected) return false
        opening.start {
            if (opening.reader != mailbox.noticeVisit) return@start
            val notice = InboxNotice.parse(probe.notice(session, "claimNativeTap", opening.receipt))
            if (!current()) return@start
            if (notice == null) return@start opening.reject()
            if (notice.question) noticeQuestion = notice
            if (opening.reader != mailbox.noticeVisit) return@start
            val message = mailbox.openNotice(notice, opening.reader, ::current)
            if (!current()) return@start
            if (message == null) return@start opening.reject()
            if (notice.question) {
                val review = mailbox.reviewMessage(message)
                if (review == null || !notice.matches(review)) dismissReview() else activeEmailReview = review
            } else if (probe.notice(session, "consume", notice.token) == null && current()) {
                opening.reject()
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
                if (target.pathSegments.size != 2 || receipt == null || !InboxNotice.validReceipt(receipt) || !store.acceptsExternalNavigation()) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                } else {
                    awaitNotice(receipt)
                }
                return
            }
            InboxAgentOpenHandler.apply(store, verified) { msgId ->
                val target = store
                sessionScope.launch { target.openMessage(msgId) }
            }
            return
        }
        if (store.uiState.value.isSending) return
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
        val uri = runCatching { url.toUri() }.getOrNull() ?: return
        if (!"https".equals(uri.scheme, ignoreCase = true) || uri.host.isNullOrBlank()) return
        runCatching { startActivity(browsableViewIntent(uri)) }
    }

    private fun openMailLink(url: String) {
        val safeUrl = InboxRichBodyParser.sanitizeLinkHref(url) ?: return
        val uri = runCatching { safeUrl.toUri() }.getOrNull() ?: return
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
        val fallbackSettingsIntent = Intent(AlphaBinderContract.ACTION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (runCatching { startActivity(fallbackSettingsIntent) }.isSuccess) return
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

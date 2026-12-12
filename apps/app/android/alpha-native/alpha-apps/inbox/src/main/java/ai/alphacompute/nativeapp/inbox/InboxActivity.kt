package ai.alphacompute.nativeapp.inbox

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransportFactory
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.AlphaShareChoices
import ai.alphacompute.nativeapp.common.screen.CLEAR_SEARCH_LABEL
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import ai.alphacompute.nativeapp.common.screen.SearchPillFrames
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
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
    private var isActivityResumed by mutableStateOf(false)
    private var displayedState: InboxUiState? = null
    private val visit = MutableStateFlow<InboxVisit?>(null)
    private val placements = ScreenPlacements(InboxGroup.MAIN) { currentScreen() }
    private val mounted = MutableStateFlow<InboxScreenFrame?>(null)
    private val searchPills = SearchPillFrames<InboxUiState> { it.searchQuery }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        agentTransport = AlphaAgentTransportFactory.create(applicationContext)
        cloudProbe = AndroidPlatformCloudProbe(applicationContext)
        contextPublisher = AlphaContextPublisher.create(applicationContext, "inbox")
        cacheDb = AlphaInboxCacheDatabase(applicationContext)
        remoteImageLoader = InboxRemoteImageLoader()
        avatarLoader = InboxSenderAvatarLoader(applicationContext, remoteImageLoader)
        store = InboxStore(
            cloudClient = InboxCloudClient(cloudProbe),
            cache = SqliteInboxCachePersistence(cacheDb),
            attachmentSink = MediaStoreAttachmentSink(applicationContext),
        )
        handleIncomingIntent(intent)

        setContent {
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
                    when {
                        uiState.pendingComposeDraft != null -> store.dismissPendingComposeDraft()
                        uiState.composeDraft != null -> store.closeCompose()
                        else -> store.closeMessage()
                    }
                }

                CompositionLocalProvider(LocalInboxPlacements provides placements) {
                    InboxScreen(
                        uiState = uiState,
                        remoteImageLoader = remoteImageLoader,
                        avatarLoader = avatarLoader,
                        onSearchOpen = store::setSearchOpen,
                        onMenuOpen = store::setMenuOpen,
                        onSearchPlaced = { pill, visible ->
                            searchPills.placed(pill, visible)
                            currentScreen()
                        },
                        onSearchChange = store::updateSearchQuery,
                        onSearchSubmit = { lifecycleScope.launch { store.submitSearch() } },
                        onSelectAccount = { id -> lifecycleScope.launch { store.selectAccount(id) } },
                        onSelectFolder = { folder -> lifecycleScope.launch { store.selectFolder(folder) } },
                        onToggleUnreadOnly = {
                            store.toggleUnreadOnly()
                            lifecycleScope.launch { store.refreshFolderList() }
                        },
                        onShowImages = store::showImages,
                        onRefresh = { lifecycleScope.launch { store.refreshAll() } },
                        onLoadMore = { lifecycleScope.launch { store.refreshFolderList(loadMore = true) } },
                        onOpenMessage = { id -> lifecycleScope.launch { store.openMessage(id) } },
                        onCloseMessage = store::closeMessage,
                        onToggleStar = { id -> lifecycleScope.launch { store.toggleStar(id) } },
                        onArchive = { id -> lifecycleScope.launch { store.archiveMessage(id) } },
                        onTrash = { id -> lifecycleScope.launch { store.trashMessage(id) } },
                        onRestore = { id -> lifecycleScope.launch { store.restoreMessage(id) } },
                        onUndoAction = { lifecycleScope.launch { store.undoLastAction() } },
                        onClearPendingUndo = store::clearPendingUndo,
                        onDownloadAttachment = { msgId, att ->
                            lifecycleScope.launch { store.downloadAttachment(msgId, att) }
                        },
                        onMarkUnread = { id -> lifecycleScope.launch { store.markReadState(id, unread = true) } },
                        onOpenCompose = { store.openCompose() },
                        onOpenReply = { summary, all -> store.openReply(summary, replyAll = all) },
                        onOpenForward = { summary -> store.openForward(summary) },
                        onUpdateDraft = store::updateComposeDraft,
                        onSendDraft = { lifecycleScope.launch { store.sendCurrentDraft() } },
                        onCloseCompose = store::closeCompose,
                        onConfirmReplaceDraft = { store.confirmReplaceComposeDraft() },
                        onDismissPendingDraft = store::dismissPendingComposeDraft,
                        onConnectGoogle = {
                            lifecycleScope.launch {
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
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        agentTransport.connect()
        contextPublisher.connect()
        val bound = cloudProbe.connect(
            onConnected = {
                lifecycleScope.launch { store.refreshAll() }
            },
            onDisconnected = {},
        )
        if (!bound) {
            lifecycleScope.launch { store.refreshAll() }
        }
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        lifecycleScope.launch {
            val allowed = withContext(Dispatchers.IO) { AlphaShareChoices.readImagesAllowed(applicationContext) }
            if (!allowed) {
                remoteImageLoader.clear()
                avatarLoader.clearRemoteCache()
            }
            store.readSettingsImages(allowed)
        }
        if (cloudProbe.isConnected) {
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
        cloudProbe.disconnect()
        agentTransport.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        avatarLoader.clearAll()
        remoteImageLoader.clear()
        contextPublisher.close()
        cacheDb.close()
        super.onDestroy()
    }

    override fun onAppBarForegroundChanged(topResumed: Boolean) {
        if (topResumed && visit.value == null) visit.value = InboxVisit()
        if (!topResumed && visit.value != null) {
            visit.value?.active = false
            visit.value = null
            store.invalidateListRead()
        }
        searchPills.foregroundChanged(topResumed)
        currentScreen()
    }

    override fun currentScreen(): InboxScreenFrame? {
        val active = visit.value
        val state = displayedState?.takeIf { active != null && it === store.uiState.value }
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
            mounted.value?.takeIf { it.visit === active && it.state === state && it.visible == visible && it.search === search }
                ?: InboxScreenFrame(state, visible, search, active)
        }
        screenRendered(frame)
        mounted.value = frame
        return frame
    }

    override fun describeScreen(state: InboxScreenFrame) =
        store.inboxScreenSurface(state, lifecycleScope) { expected, matches ->
            fun confirmed(frame: InboxScreenFrame?) =
                frame != null && frame.visit === state.visit && frame.state === expected && matches(frame)
            val result = combine(visit, store.uiState, mounted) { active, live, rendered ->
                if (active !== state.visit || live !== expected) false else true.takeIf { confirmed(rendered) }
            }.first { it != null }
            true.takeIf { result == true && confirmed(currentScreen()) }
        }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            InboxAgentOpenHandler.apply(store, verified) { msgId ->
                lifecycleScope.launch { store.openMessage(msgId) }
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

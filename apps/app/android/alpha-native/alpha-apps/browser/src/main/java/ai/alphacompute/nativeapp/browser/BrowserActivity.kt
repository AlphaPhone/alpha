package ai.alphacompute.nativeapp.browser

import ai.alphacompute.ipc.AlphaCameraCaptureHandoff
import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.ipc.IAlphaActionCallback
import ai.alphacompute.ipc.IAlphaBrowserPageReply
import ai.alphacompute.ipc.IAlphaBrowserPageSource
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransportFactory
import ai.alphacompute.nativeapp.common.ipc.AlphaContextContract
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.AlphaShareChoices
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderContextRegistryChannel
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.rememberAlphaThemeMode
import android.app.AlertDialog
import android.app.Application
import android.app.DownloadManager
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.lifecycleScope
import java.lang.ref.WeakReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class BrowserTask(application: Application) : AndroidViewModel(application) {
    val transport = AlphaAgentTransportFactory.create(application)
    var pending: BrowserRecreation? = null

    override fun onCleared() {
        transport.disconnect()
    }
}

class BrowserActivity : ScreenActionActivity<BrowserScreenFrame>() {
    private val task by viewModels<BrowserTask>()
    private val transport get() = task.transport
    private lateinit var overlayBridge: AndroidBrowserOverlayBridge
    private var contextPublisher: AlphaContextPublisher? = null
    private var pageSource: PageSource? = null
    private val topVisit = BrowserTopVisit(::openPageVisit, ::closePageVisit)
    private lateinit var database: AlphaBrowserDatabase
    private lateinit var store: BrowserStore
    private lateinit var webViewPool: BrowserWebViewPool
    private var isActivityResumed = false
    private lateinit var pageSharing: BrowserPageSharing
    private val shareObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = pageSharing.choiceChanged()
    }
    private var pendingAsk: Job? = null
    private var pendingSearch: Job? = null
    private lateinit var excerptReview: BrowserExcerptReview
    private var screenOff: AutoCloseable? = null
    private var privateReview: AlertDialog? = null
    private var reviewDialog: AlertDialog? = null
    private val displayedState = MutableStateFlow<BrowserUiState?>(null)
    private val tabCards = ScreenPlacements(Unit) { currentScreen() }
    private val screenFrames = BrowserScreenFrames(
        visibleTabs = {
            val bottom = rowViewportBottom()
            tabCards.visible(Unit) { _, bounds -> bounds.bottom <= bottom }
        },
        retainedPage = { if (pageSharing.permitsSelection(it)) webViewPool.retainedPage(it) else null },
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()
        lifecycleScope.launch(Dispatchers.IO) { LegacyBrowserIcons.clear(applicationContext.cacheDir) }

        overlayBridge = AndroidBrowserOverlayBridge(applicationContext)
        database = AlphaBrowserDatabase(applicationContext)
        store = BrowserStore(
            transport = transport,
            persistence = SqliteBrowserPersistence(database),
            askAlphaDispatcher = overlayBridge,
            privateBrowsingSupported = BrowserWebViewPool.supportsPrivateTabs(),
        )
        pageSharing = BrowserPageSharing(
            lifecycleScope, transport.ownerSession, store.uiState,
            readChoice = {
                withContext(Dispatchers.IO) {
                    AlphaCrossAppIntents.isUnlocked(applicationContext) &&
                        AlphaShareChoices.readBrowserPageAllowed(applicationContext)
                }
            },
            publish = { if (topVisit.active) contextPublisher?.publish(it) },
            clear = { contextPublisher?.clear() },
            revokeReview = {
                pendingAsk?.cancel()
                store.cancelLibraryRead()
                dismissBrowserReview()
                screenRendered(screenFrames.capture(null))
            },
            leaseRenewalMs = AlphaContextContract.DEFAULT_LEASE_MS * 3 / 4,
            renew = { if (topVisit.active) contextPublisher?.publish(it, force = true) },
        )
        webViewPool = BrowserWebViewPool(
            context = this,
            isCurrentTab = { store.uiState.value.activeTab === it },
            releaseBackgroundPage = store::releaseBackgroundPage,
            onAddressChanged = { pageSource?.addressChanged(it) },
            onPageStarted = store::onWebPageStarted,
            onProgressChanged = store::onWebProgressChanged,
            onTitleChanged = store::onWebTitleChanged,
            onPageFinished = store::onWebPageFinished,
            onNavigationError = store::onWebNavigationError,
            onFindMatches = store::onFindMatchesUpdated,
            onExternalScheme = ::openExternalLink,
            onReleaseDownload = ::reviewReleaseDownload,
            onPageTextExtracted = store::onWebPageTextExtracted,
            onAddressReplaced = store::onWebAddressReplaced,
            isCurrentSearch = store::isCurrentSearch,
            onSearchForm = { id, seq, form, field ->
                if (topVisit.active && isActivityResumed && AlphaCrossAppIntents.isUnlocked(this)) {
                    store.completeSiteSearch(id, seq, form, field) { from, to, query, search ->
                        reviewBrowserChange(
                            "Search $to?",
                            "You asked to search $from. Send “$query” to $to instead?",
                            "Search",
                            apply = search,
                        )
                    }
                }
            },
        )

        lifecycleScope.launch {
            transport.ownerSession.collect { store.ownerChanged() }
        }
        excerptReview = BrowserExcerptReview(webViewPool::readForReview)
        val pending = task.pending
        task.pending = null
        store.enter(savedInstanceState != null || lastNonConfigurationInstance != null, pending) { handleIncomingIntent(intent) }

        setContent {
            val themeMode = rememberAlphaThemeMode(fallback = AlphaThemeMode.InkDark)
            AlphaAppTheme(themeMode = themeMode) {
                val uiState by store.uiState.collectAsState()

                val tabIds = uiState.tabs.map { it.id }.toSet()
                LaunchedEffect(tabIds) {
                    webViewPool.pruneClosedTabs(tabIds, uiState.tabs.any { it.isPrivate })
                }

                BackHandler(
                    enabled = uiState.activeSheet != BrowserSheet.NONE ||
                        uiState.isEditingOmnibox ||
                        uiState.findState.active ||
                        uiState.activeTab?.canGoBack == true,
                ) {
                    when {
                        uiState.activeSheet != BrowserSheet.NONE -> store.setActiveSheet(BrowserSheet.NONE)
                        uiState.isEditingOmnibox -> store.setEditingOmnibox(false)
                        uiState.findState.active -> store.closeFindInPage()
                        uiState.activeTab?.canGoBack == true -> store.goBack()
                    }
                }

                val tabId = uiState.activeTabId
                BrowserScreen(
                    uiState = uiState,
                    webViewPool = webViewPool,
                    tabCards = tabCards,
                    onPageDrawn = screenFrames::pageDrawn,
                    onHomeQueryChange = store::updateHomeQuery,
                    onHomePlaced = { tab, pill, visible ->
                        screenFrames.homePlaced(tab, pill, visible)
                        currentScreen()
                    },
                    onOmniboxChange = { if (isActivityResumed) store.editAddress(tabId, it) },
                    onOmniboxFocusChange = { if (store.uiState.value.activeTabId == tabId) store.setEditingOmnibox(it) },
                    onSubmitOmnibox = { if (isActivityResumed) store.submitAddress(tabId, it) },
                    onBack = store::goBack,
                    onForward = store::goForward,
                    onReloadOrStop = store::reloadOrStop,
                    onRetryPage = { if (topVisit.active) store.retryFailedPage(it) },
                    onToggleBookmark = { store.toggleBookmarkForActiveTab() },
                    onAskAlphaPage = { if (!triggerAskAlphaAboutPage(it, ownerMenu = true)) pageChanged() },
                    onSharePage = ::sharePage,
                    onOpenPasswords = { openPasswordsManager() },
                    onOpenDownloads = { openDownloadsManager() },
                    onOpenSheet = store::setActiveSheet,
                    onDismissSheet = { store.setActiveSheet(BrowserSheet.NONE) },
                    onSelectTab = store::selectTab,
                    onCloseTab = store::closeTab,
                    onNewTab = { store.openNewTab(it) },
                    onCloseAllPrivate = store::closeAllPrivateTabs,
                    onTabSwitcherFilterChange = store::setTabSwitcherPrivateFilter,
                    onOpenUrl = { url ->
                        if (isActivityResumed && store.uiState.value.activeTabId == tabId) store.navigateActiveTab(url)
                    },
                    onRetryLibrary = { state ->
                        if (topVisit.active) lifecycleScope.launch { store.retryLibrary(state) }
                    },
                    onLibraryDrawn = screenFrames::libraryDrawn,
                    onReplaceBookmarks = ::confirmBookmarkRepair,
                    onDeleteBookmark = { store.deleteBookmark(it) },
                    onDeleteHistory = store::deleteHistoryEntry,
                    onClearHistory = ::confirmHistory,
                    onResetData = ::confirmReset,
                    onLibrarySearchChange = store::updateLibrarySearch,
                    onToggleDesktopMode = store::toggleDesktopMode,
                    onSetSearchEngine = store::setSearchEngine,
                    onOpenFindInPage = store::openFindInPage,
                    onUpdateFindQuery = store::updateFindQuery,
                    onFindNext = store::findNext,
                    onCloseFindInPage = store::closeFindInPage,
                    onDismissBanner = store::dismissStatusBanner,
                    onCoverChanged = ::coverChanged,
                )

                val review by excerptReview.state.collectAsState()
                review?.let { state ->
                    BrowserReviewDialog(excerptReview, state) {
                        if (excerptReview.state.value?.visit === state.visit) pendingAsk?.cancel()
                    }
                }

                SideEffect {
                    val secure = uiState.activeTab?.isPrivate == true ||
                        (uiState.activeSheet == BrowserSheet.TABS && uiState.privateTabs.isNotEmpty())
                    val flag = WindowManager.LayoutParams.FLAG_SECURE
                    window.setFlags(if (secure) flag else 0, flag)
                    displayedState.value = uiState
                    currentScreen()
                }
            }
        }
    }

    private class PageSource(activity: BrowserActivity) : IAlphaBrowserPageSource.Stub() {
        private val browser = WeakReference(activity)

        private var tabs: BrowserTabVisit? = null

        fun addressChanged(tabId: String) {
            tabs?.addressChanged(tabId)
        }

        private fun trustedHost(): BrowserActivity? = browser.get()?.takeIf {
            AlphaCrossAppIntents.hasTrustedCore(it) &&
                AlphaCameraCaptureHandoff.signedOnlyPackage(it, Binder.getCallingUid(), AlphaIpcContract.CORE_PACKAGE)
        }

        private fun onTabs(
            deadline: Long,
            ticket: String?,
            reply: IAlphaActionCallback?,
            result: String,
            change: (BrowserActivity, String) -> Boolean,
        ) {
            val host = trustedHost() ?: return
            if (reply == null || ticket == null || ticket.length != 36) return
            host.lifecycleScope.launch {
                val owner = host.transport.ownerSession.value
                fun current() = owner != null && owner === host.transport.ownerSession.value &&
                    host.pageSource === this@PageSource && host.topVisit.active && host.isActivityResumed &&
                    !host.isFinishing && !host.isDestroyed && host.pendingAsk?.isActive != true &&
                    host.privateReview == null && host.reviewDialog == null && reply.asBinder().isBinderAlive &&
                    AlphaCrossAppIntents.isUnlocked(host) && deadline - SystemClock.elapsedRealtime() in 1L..1_500L
                val before = host.store.uiState.value.activeTabId
                val ok = current() && change(host, ticket)
                if (ok && result != "ready") {
                    tabs = null
                    val expected = host.store.uiState.value
                    val drawn = awaitTabChangeConfirmation(
                        result = result,
                        beforeActiveTabId = before,
                        expected = expected,
                        retainedPage = host.webViewPool::retainedPage,
                        awaitSelection = host.screenFrames::awaitSelection,
                        awaitDisplayed = { target ->
                            withTimeoutOrNull(750L) { host.displayedState.first { it === target } } != null
                        },
                    )
                    if (!drawn || host.store.uiState.value !== expected || !current()) {
                        runCatching { reply.onResult(ticket, false, null, "Unconfirmed") }
                        return@launch
                    }
                }
                runCatching {
                    if (ok) reply.onResult(ticket, true, result, null)
                    else reply.onResult(ticket, false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                }
            }
        }

        override fun bindTabs(
            ownerScope: String?, epoch: Long, deadlineMs: Long, ticket: String?, tab: String?, revision: String?,
            reply: IAlphaActionCallback?,
        ) = onTabs(deadlineMs, ticket, reply, "ready") { host, id ->
            tabs = null
            val owner = host.transport.ownerSession.value ?: return@onTabs false
            if (owner.ownerScope != ownerScope || owner.epoch != epoch || tab == null || revision == null) return@onTabs false
            tabs = BrowserTabVisit.bind(id, owner, tab, revision, host.currentScreen())
            tabs != null
        }

        override fun changeTab(
            deadlineMs: Long, ticket: String?, operation: String?, target: String?, privateTab: Boolean, commit: Boolean,
            reply: IAlphaActionCallback?,
        ) = onTabs(deadlineMs, ticket, reply, if (commit) operation.orEmpty() else "ready") { host, id ->
            operation != null && tabs?.change(
                host.store, host.currentScreen(), host.transport.ownerSession.value,
                id, operation, target, privateTab, commit,
            ) { tab ->
                if (tab.id == host.store.uiState.value.activeTabId) {
                    host.pageSharing.permitsSelection(tab) && host.webViewPool.retainedPage(tab) != null
                } else {
                    host.pageSharing.permitsTabTarget(tab)
                }
            } == true
        }

        override fun readPage(
            ownerScope: String?, epoch: Long, tabId: String?, revision: String?, url: String?,
            reply: IAlphaBrowserPageReply?,
        ) {
            val deadline = BrowserReadDeadline(SystemClock::elapsedRealtime)
            val host = trustedHost() ?: return
            if (reply == null || ownerScope == null || tabId == null || revision == null || url == null) return
            host.lifecycleScope.launch {
                fun foreground() = deadline.remaining() > 0L && reply.asBinder().isBinderAlive &&
                    host.pageSource === this@PageSource && host.topVisit.active && host.pendingAsk?.isActive != true &&
                    !host.isFinishing && !host.isDestroyed && AlphaCrossAppIntents.isUnlocked(host)
                val fresh = if (foreground()) {
                    host.pageSharing.freshPage(ownerScope, epoch, tabId, revision, url, deadline, host.webViewPool::readPage)
                } else null
                runCatching { reply.onPage(fresh?.takeIf { foreground() }) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        screenRendered(screenFrames.capture(null))
        pendingAsk?.cancel()
        store.cancelLibraryRead()
        dismissBrowserReview()
        setIntent(intent)
        handleIncomingIntent(intent, existingWindow = true)
    }

    override fun onStart() {
        super.onStart()
        transport.connect()
        overlayBridge.connect()
    }

    protected override fun onAppBarForegroundChanged(topResumed: Boolean) {
        topVisit.foreground(topResumed)
        if (!topResumed) privateReview?.dismiss()
        currentScreen()
    }

    private fun openPageVisit() {
        val source = PageSource(this)
        pageSource = source
        contextPublisher = AlphaContextPublisher(
            "browser", AndroidBinderContextRegistryChannel(applicationContext, SystemClock.elapsedRealtimeNanos()),
            clientTokenProvider = { source },
        ).also { it.connect() }
        pageSharing.resume()
        screenFrames.foregroundChanged(true)
        currentScreen()
    }

    private fun closePageVisit() {
        pendingSearch?.cancel()
        pageSource = null
        screenFrames.foregroundChanged(false)
        screenRendered(null)
        pageSharing.pause()
        contextPublisher?.close()
        contextPublisher = null
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        screenOff = AlphaCrossAppIntents.onScreenOff(this) {
            topVisit.pause()
            privateReview?.dismiss()
        }
        webViewPool.onResume()
        try {
            for (key in listOf(AlphaIpcContract.KEY_PREFERENCES, AlphaIpcContract.KEY_LEGACY_PREFERENCES)) {
                contentResolver.registerContentObserver(AlphaIpcContract.preferenceKeyUri(key), false, shareObserver)
            }
            topVisit.resume()
        } catch (_: RuntimeException) {
            topVisit.pause()
            runCatching { contentResolver.unregisterContentObserver(shareObserver) }
        }
    }

    override fun onPause() {
        isActivityResumed = false
        pendingSearch?.cancel()
        topVisit.pause()
        screenOff?.close()
        screenOff = null
        privateReview?.dismiss()
        runCatching { contentResolver.unregisterContentObserver(shareObserver) }
        webViewPool.onPause()
        super.onPause()
    }

    override fun onStop() {
        overlayBridge.disconnect()
        if (!isChangingConfigurations) transport.disconnect()
        super.onStop()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW && ::webViewPool.isInitialized) {
            webViewPool.trimMemory(store.uiState.value.activeTabId)
        }
    }

    override fun onDestroy() {
        topVisit.pause()
        if (isChangingConfigurations) task.pending = store.forRecreation()
        webViewPool.destroyAll()
        database.close()
        super.onDestroy()
    }

    override fun currentScreen(): BrowserScreenFrame? {
        if (displayedState.value !== store.uiState.value) {
            screenRendered(null)
            return null
        }
        val state = displayedState.value?.takeIf {
            topVisit.active && reviewDialog == null && it.activeTab?.let { tab ->
                tab.isBlank || pageSharing.permitsScreen(tab)
            } == true
        }
        return screenFrames.capture(state).also(::screenRendered)
    }

    override fun describeScreen(state: BrowserScreenFrame) =
        store.browserScreenSurface(state, screenFrames)

    private fun coverChanged(token: Any, mounted: Boolean) {
        screenFrames.coverChanged(token, mounted)
        currentScreen()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        pendingSearch?.cancel()
        if (isActivityResumed && pendingAsk?.isActive != true) pageSharing.releaseDraft()
    }

    private fun triggerAskAlphaAboutPage(expected: BrowserTab?, ownerMenu: Boolean = false): Boolean {
        if (!isActivityResumed || !AlphaCrossAppIntents.isUnlocked(this) || expected == null ||
            (expected.isPrivate && !ownerMenu) || !expected.canReviewForChat || store.uiState.value.activeTab !== expected
        ) return false
        if (pendingAsk?.isActive == true) return true
        if (!pageSharing.permitsReview(expected)) {
            val reason = if (expected.isPrivate) {
                "Check Browser page sharing in Settings and open a private tab under your current account."
            } else "Check Browser page sharing or reload the page."
            Toast.makeText(this, reason, Toast.LENGTH_LONG).show()
            return true
        }
        val reviewed = store.uiState.value
        fun current() = topVisit.active && isActivityResumed && !isDestroyed && !isFinishing &&
            (!expected.isPrivate || (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0) &&
            AlphaCrossAppIntents.isUnlocked(this) && store.uiState.value === reviewed && pageSharing.permitsReview(expected)
        pendingAsk = lifecycleScope.launch outer@{
            coverChanged(excerptReview, true)
            if (!expected.isPrivate) pageSharing.withholdForDraft()
            val changed = launch {
                store.uiState.first { it !== reviewed }
                this@outer.cancel()
            }
            var opened = false
            try {
                opened = store.reviewForChat(expected, excerptReview, ::current)
                if (!opened && current()) {
                    Toast.makeText(this@BrowserActivity,
                        "Could not verify this page. It may have changed or contain sensitive information.",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            } finally {
                changed.cancel()
                coverChanged(excerptReview, false)
                if (!opened) pageSharing.releaseDraft()
            }
        }
        return true
    }

    private fun pageChanged() {
        Toast.makeText(this, "Page changed. Review it and try again.", Toast.LENGTH_SHORT).show()
    }

    private fun dismissBrowserReview() {
        store.cancelHistoryReview()
        val dialog = reviewDialog
        reviewDialog = null
        dialog?.dismiss()
    }

    private fun reviewBrowserChange(
        title: String,
        message: String,
        confirm: String,
        selection: HistoryReview? = null,
        apply: () -> Unit,
    ) {
        if (!topVisit.active || reviewDialog != null || !AlphaCrossAppIntents.isUnlocked(this)) {
            if (selection != null) store.cancelHistoryReview(selection)
            return
        }
        val owner = transport.ownerSession.value
        val visit = pageSource ?: return
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(confirm) { shown, _ ->
                if (shown === reviewDialog && topVisit.active && isActivityResumed && visit === pageSource &&
                    AlphaCrossAppIntents.isUnlocked(this) && owner === transport.ownerSession.value
                ) apply()
            }
            .setOnDismissListener { shown ->
                if (shown === reviewDialog) reviewDialog = null
                if (selection != null) store.cancelHistoryReview(selection)
            }
            .create()
        reviewDialog = dialog
        screenRendered(screenFrames.capture(null))
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
    }

    private fun confirmBookmarkRepair(expected: BrowserUiState) {
        if (store.uiState.value !== expected || expected.activeSheet != BrowserSheet.BOOKMARKS ||
            expected.libraryStatus != BrowserLibraryStatus.DAMAGED
        ) return
        reviewBrowserChange(
            "Replace unreadable bookmarks?",
            "This deletes every saved bookmark, including any readable entries. History and tabs will stay.",
            "Replace bookmarks",
        ) {
            if (store.uiState.value === expected) store.replaceDamagedBookmarks(expected) else pageChanged()
        }
    }

    private fun confirmHistory(expected: BrowserUiState, range: BrowserHistoryRange) {
        if (store.uiState.value !== expected) return
        val selection = store.reviewHistory(range) ?: return
        val count = if (selection.count == 1) "1 visit" else "${selection.count} visits"
        reviewBrowserChange(
            "Clear history?",
            "${range.label} · $count. Tabs, bookmarks, cookies and site data will stay.",
            "Clear history",
            selection,
        ) { store.confirmHistoryReview(selection) }
    }

    private fun confirmReset(expected: BrowserUiState) {
        if (store.uiState.value !== expected || expected.activeSheet != BrowserSheet.HISTORY ||
            expected.libraryStatus != BrowserLibraryStatus.READY
        ) return
        reviewBrowserChange(
            "Clear browsing data?",
            "Close normal tabs and clear all history, cache, cookies and site data? Bookmarks and private tabs will stay.",
            "Clear data",
        ) {
            if (store.uiState.value !== expected) pageChanged() else {
                store.clearAllBrowsingData()?.let { request ->
                    webViewPool.clearAllBrowsingData { ok -> store.finishClearingData(request, ok) }
                }
            }
        }
    }

    private fun leavePrivatePage(page: BrowserTab, action: String, proceed: () -> Unit) {
        if (!isActivityResumed || privateReview != null) return
        privateReview = AlertDialog.Builder(this)
            .setTitle(action)
            .setMessage("Another app will receive a link from ${page.displayHost} in this private tab.")
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton("Continue") { _, _ ->
                if (isActivityResumed && store.uiState.value.activeTab === page) proceed() else pageChanged()
            }
            .setOnDismissListener { privateReview = null }
            .create().also { it.show() }
    }

    // spec/release/index.md, "Story: Download the launcher and Pixel image for a version"
    private fun reviewReleaseDownload(tabId: String, url: String, name: String, current: () -> Boolean) {
        val page = store.uiState.value.activeTab ?: return
        if (page.id != tabId || !isActivityResumed || privateReview != null || !current()) return
        if (page.isPrivate || !page.isSecure) {
            Toast.makeText(this, "Open the release in a regular, secure tab to download it.", Toast.LENGTH_LONG).show()
            return
        }
        val kind = if (name.startsWith("alpha-phone-") && name.endsWith(".apk")) {
            "This is the standalone launcher. Installing it can replace Alpha Core."
        } else {
            "Downloading the file leaves your installed apps and system unchanged."
        }
        reviewBrowserChange(
            "Download $name?",
            "Android will save this public file from github.com/AlphaPhone/alpha to Downloads. $kind",
            "Download",
        ) {
            if (store.uiState.value.activeTab !== page || !current()) return@reviewBrowserChange pageChanged()
            val queued = runCatching {
                val request = DownloadManager.Request(Uri.parse(url))
                    .setTitle(name)
                    .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                getSystemService(DownloadManager::class.java)?.enqueue(request)
            }.getOrNull()
            val message = if (queued != null && queued > 0) "Download queued." else "Couldn’t start download."
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun openExternalLink(tabId: String, uri: Uri): Boolean {
        val page = store.uiState.value.activeTab ?: return true
        if (page.id != tabId || !isActivityResumed) return true
        if (!page.isPrivate) return BrowserWebViewPool.launchSafeExternalScheme(this, uri)
        leavePrivatePage(page, "Open in another app?") {
            if (!BrowserWebViewPool.launchSafeExternalScheme(this, uri)) {
                Toast.makeText(this, "No app could open this link.", Toast.LENGTH_SHORT).show()
            }
        }
        return true
    }

    private fun sharePage(expected: BrowserTab?) {
        if (!isActivityResumed) return
        val page = store.reviewedPage(expected) ?: return pageChanged()
        val url = BrowserUrlEngine.sanitizeWebUrl(page.url) ?: return
        fun share() {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, page.title)
                putExtra(Intent.EXTRA_TEXT, url)
            }
            runCatching { startActivity(Intent.createChooser(intent, "Share page")) }.onFailure {
                Toast.makeText(this, "Could not open sharing.", Toast.LENGTH_SHORT).show()
            }
        }
        if (page.isPrivate) leavePrivatePage(page, "Share private page?", ::share) else share()
    }

    private fun openPasswordsManager() {
        val alphaSettings = Intent(ACTION_OS_SETTINGS_OPEN).apply {
            setPackage(OS_SETTINGS_PACKAGE)
            putExtra(EXTRA_SETTINGS_ROUTE, ROUTE_PASSWORDS)
        }
        val openedAlpha = runCatching {
            if (alphaSettings.resolveActivity(packageManager) != null) {
                startActivity(alphaSettings)
                true
            } else {
                false
            }
        }.getOrDefault(false)
        if (!openedAlpha) {
            runCatching { startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }
        }
    }

    private fun openDownloadsManager() {
        val alphaFiles = Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).apply {
            setPackage(NATIVE_FILES_PACKAGE)
        }
        val openedAlpha = runCatching {
            if (alphaFiles.resolveActivity(packageManager) != null) {
                startActivity(alphaFiles)
                true
            } else {
                false
            }
        }.getOrDefault(false)
        if (!openedAlpha) {
            runCatching { startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)) }.onFailure {
                Toast.makeText(this, "No downloads app available.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    companion object {
        const val ACTION_OS_SETTINGS_OPEN = "ai.alphacompute.os.settings.OPEN"
        const val OS_SETTINGS_PACKAGE = "ai.alphacompute.os.settings"
        const val NATIVE_FILES_PACKAGE = "ai.alphacompute.native.files"
        const val EXTRA_SETTINGS_ROUTE = "ai.alphacompute.os.settings.EXTRA_ROUTE"
        const val ROUTE_PASSWORDS = "passwords"
    }

    private fun handleIncomingIntent(intent: Intent?, existingWindow: Boolean = false) {
        pendingSearch?.cancel()
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            val target = verified.parseTarget()
            if (target?.requiresLiveOwner() != true) {
                BrowserAgentOpenHandler.apply(store, verified, existingWindow = existingWindow)
                return
            }
            val immediateOwner = transport.ownerSession.value?.takeIf { verified.matchesSession(it) }
            if (!target.isBrowserSearch() && immediateOwner != null && AlphaCrossAppIntents.isUnlocked(this)) {
                BrowserAgentOpenHandler.apply(store, verified, immediateOwner, existingWindow = existingWindow)
                return
            }
            pendingSearch = lifecycleScope.launch {
                try {
                    val owner = store.awaitSearchOwner(verified::matchesSession)
                    if (owner != null && AlphaCrossAppIntents.isUnlocked(this@BrowserActivity)) {
                        BrowserAgentOpenHandler.apply(store, verified, owner, existingWindow = existingWindow)
                    } else {
                        verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                    }
                } catch (cancelled: CancellationException) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                    throw cancelled
                }
            }
            return
        }
        val parsed = BrowserIntentParser.parse(
            action = intent.action,
            dataUri = intent.dataString,
            searchQueryExtra = intent.getStringExtra(BrowserIntentParser.EXTRA_QUERY),
        ) ?: return
        val targetUrl = parsed.url ?: return
        if (BrowserUrlEngine.isAlphaAppLinkCallback(targetUrl) &&
            BrowserWebViewPool.launchSafeExternalScheme(this, targetUrl.toUri())
        ) {
            return
        }
        store.openIncomingUrl(targetUrl, allowCurrentPage = !parsed.openInNewTab)
    }
}

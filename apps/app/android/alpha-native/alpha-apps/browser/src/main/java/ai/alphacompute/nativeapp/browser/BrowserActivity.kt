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
import ai.eliza.plugins.browsersurface.BrowserBlobCapture
import ai.eliza.plugins.browsersurface.BrowserDownloads
import ai.eliza.plugins.browsersurface.BrowserExternalHandoff
import ai.eliza.plugins.browsersurface.BrowserExternalPage
import ai.eliza.plugins.browsersurface.BrowserSitePermissionRecord
import ai.eliza.plugins.browsersurface.BrowserSitePermissions
import ai.eliza.plugins.browsersurface.BrowserSitePrompt
import ai.eliza.plugins.browsersurface.BrowserTabHostConfig
import ai.eliza.plugins.browsersurface.BrowserWebOrigin
import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.app.DownloadManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Color
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.GeolocationPermissions
import android.webkit.HttpAuthHandler
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.MimeTypeMap
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.lifecycleScope
import java.io.File
import java.lang.ref.WeakReference
import java.util.UUID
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
    private lateinit var downloads: BrowserDownloads
    private var sitePermissions = BrowserSitePermissions()
    private val httpAuthAttempts = HashMap<String, Int>()
    private val knownPrivateTabs = HashSet<String>()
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
    private var activeSiteDialog: AlertDialog? = null
    private var activeSiteDialogTabId: String? = null
    private var activeSiteDialogCancel: (() -> Unit)? = null

    private lateinit var filePickerLauncher: ActivityResultLauncher<Intent>
    private lateinit var takePictureLauncher: ActivityResultLauncher<Uri>
    private lateinit var runtimePermissionsLauncher: ActivityResultLauncher<Array<String>>
    private var pendingFileCallback: ValueCallback<Array<Uri>>? = null
    private var pendingFileTabId: String? = null
    private var pendingFileGeneration: Long = 0L
    private var pendingCameraFile: File? = null
    private var pendingCameraUri: Uri? = null
    private var pendingRuntimePermissionCallback: ((Map<String, Boolean>) -> Unit)? = null
    private val privateCameraFiles = HashMap<String, MutableList<File>>()

    private var fullscreenView: View? = null
    private var fullscreenContainer: FrameLayout? = null
    private var fullscreenTabId: String? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private val inFullscreen = MutableStateFlow(false)

    private val displayedState = MutableStateFlow<BrowserUiState?>(null)
    private val sheetRows = ScreenPlacements(BrowserSheet.NONE) { currentScreen() }
    private val screenFrames = BrowserScreenFrames(
        visibleRows = { sheet ->
            val bottom = rowViewportBottom()
            sheetRows.visible(sheet) { _, bounds -> bounds.bottom <= bottom }
        },
        retainedPage = { if (pageSharing.permitsSelection(it)) webViewPool.retainedPage(it) else null },
        onCoverageChanged = { pageSharing.coverageChanged(it) },
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()
        lifecycleScope.launch(Dispatchers.IO) { CachedBrowserIcons.clear(applicationContext.cacheDir) }

        registerActivityLaunchers()
        loadSitePermissions()
        downloads = BrowserDownloads(this, BrowserDownloads.Config("alpha-native-browser-downloads", false))
        downloads.purgeStaleCaptures()
        purgeCameraCacheDir(privateCameraDirectory())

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
                dismissSiteDialog()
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
            onPageStarted = { tabId, url, seq ->
                downloads.cancelReview(tabId)
                httpAuthAttempts.clear()
                if (activeSiteDialogTabId == tabId) dismissSiteDialog()
                if (fullscreenTabId == tabId) exitFullscreen(tellPage = true)
                if (pendingFileTabId == tabId) cancelPendingFileChooser()
                store.onWebPageStarted(tabId, url, seq)
            },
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
            onCreatePopup = store::openPopupTab,
            onClosePopup = store::closeTab,
            onShowFileChooser = ::handleFileChooser,
            onDownloadRequested = ::handleDownloadRequested,
            onEnterFullscreen = ::enterFullscreen,
            onExitFullscreen = { tabId -> if (fullscreenTabId == tabId) exitFullscreen(tellPage = false) },
            onPermissionRequest = ::handlePermissionRequest,
            onPermissionRequestCanceled = { tabId, _ -> if (activeSiteDialogTabId == tabId) dismissSiteDialog() },
            onGeolocationPermission = ::handleGeolocationPermission,
            onGeolocationPermissionHide = { tabId -> if (activeSiteDialogTabId == tabId) dismissSiteDialog() },
            onJsDialog = ::handleJsDialog,
            onHttpAuthRequest = ::handleHttpAuthRequest,
            onFormResubmission = ::handleFormResubmission,
            onRendererGone = { tabId ->
                if (activeSiteDialogTabId == tabId) dismissSiteDialog()
                if (fullscreenTabId == tabId) exitFullscreen(tellPage = true)
                if (pendingFileTabId == tabId) cancelPendingFileChooser()
                store.onWebRendererGone(tabId)
            },
            onHttpError = store::onWebHttpError,
            onNotice = store::showNotice,
            onExternalIntent = ::handleExternalIntent,
            captureDirectory = { downloads.captureDirectory() },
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
                val fullscreenActive by inFullscreen.collectAsState()

                val tabIds = uiState.tabs.map { it.id }.toSet()
                LaunchedEffect(tabIds) {
                    webViewPool.pruneClosedTabs(tabIds, uiState.tabs.any { it.isPrivate })
                    purgeClosedPrivateCameraFiles(tabIds)
                }

                BackHandler(
                    enabled = fullscreenActive ||
                        uiState.activeSheet != BrowserSheet.NONE ||
                        uiState.isEditingOmnibox ||
                        uiState.findState.active ||
                        uiState.activeTab?.canGoBack == true,
                ) {
                    when {
                        fullscreenActive -> exitFullscreen(tellPage = true)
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
                    sheetRows = sheetRows,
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
                    onCloseTab = { closedId ->
                        downloads.cancelReview(closedId)
                        downloads.forgetPrivate(closedId)
                        if (fullscreenTabId == closedId) exitFullscreen(tellPage = true)
                        if (activeSiteDialogTabId == closedId) dismissSiteDialog()
                        if (pendingFileTabId == closedId) cancelPendingFileChooser()
                        store.closeTab(closedId)
                    },
                    onNewTab = { store.openNewTab(it) },
                    onCloseAllPrivate = {
                        store.uiState.value.privateTabs.forEach { downloads.forgetPrivate(it.id) }
                        store.closeAllPrivateTabs()
                    },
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
                    onOpenExternalBrowser = ::openInExternalBrowser,
                    onClearSiteData = ::confirmClearSiteData,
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

    private fun registerActivityLaunchers() {
        filePickerLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val callback = pendingFileCallback
            val tabId = pendingFileTabId
            val expectedGen = pendingFileGeneration
            pendingFileCallback = null
            pendingFileTabId = null
            if (callback == null) return@registerForActivityResult
            val active = store.uiState.value.activeTab
            if (result.resultCode != Activity.RESULT_OK || active == null || active.id != tabId ||
                active.navigationGeneration != expectedGen
            ) {
                callback.onReceiveValue(null)
                return@registerForActivityResult
            }
            val data = result.data
            val selected = LinkedHashSet<Uri>()
            if (data != null) {
                data.data?.let { selected.add(it) }
                data.clipData?.let { clip ->
                    for (index in 0 until clip.itemCount) {
                        clip.getItemAt(index)?.uri?.let { selected.add(it) }
                    }
                }
            }
            if (selected.isEmpty() || selected.size > 16 || selected.any { it.scheme != "content" }) {
                callback.onReceiveValue(null)
            } else {
                callback.onReceiveValue(selected.toTypedArray())
            }
        }

        takePictureLauncher = registerForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
            val callback = pendingFileCallback
            val tabId = pendingFileTabId
            val expectedGen = pendingFileGeneration
            val uri = pendingCameraUri
            val file = pendingCameraFile
            pendingFileCallback = null
            pendingFileTabId = null
            pendingCameraUri = null
            pendingCameraFile = null
            val active = store.uiState.value.activeTab
            val valid = saved && uri != null && callback != null && active != null &&
                active.id == tabId && active.navigationGeneration == expectedGen
            if (!valid) {
                file?.delete()
            }
            callback?.onReceiveValue(if (valid) arrayOf(requireNotNull(uri)) else null)
        }

        runtimePermissionsLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val callback = pendingRuntimePermissionCallback
            pendingRuntimePermissionCallback = null
            callback?.invoke(result)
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
                    host.privateReview == null && host.reviewDialog == null && host.activeSiteDialog == null &&
                    reply.asBinder().isBinderAlive && AlphaCrossAppIntents.isUnlocked(host) &&
                    deadline - SystemClock.elapsedRealtime() in 1L..1_500L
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
                    host.pageSource === this@PageSource && host.topVisit.active && host.isActivityResumed &&
                    host.pendingAsk?.isActive != true && host.privateReview == null &&
                    !host.isFinishing && !host.isDestroyed && AlphaCrossAppIntents.isUnlocked(host)
                val frame = if (foreground()) host.currentScreen()?.takeIf { it.layer == BrowserScreenLayer.PAGE } else null
                val fresh = if (frame != null) {
                    host.pageSharing.freshPage(ownerScope, epoch, tabId, revision, url, deadline, host.webViewPool::readPage)
                } else null
                runCatching { reply.onPage(fresh?.takeIf { foreground() && host.currentScreen() === frame }) }
            }
        }

        override fun controlPage(
            ownerScope: String?,
            epoch: Long,
            deadlineMs: Long,
            ticket: String?,
            tabId: String?,
            revision: String?,
            commandJson: String?,
            reply: IAlphaActionCallback?,
        ) {
            val host = trustedHost() ?: return
            if (reply == null || ticket == null || ticket.length != 36) return
            host.lifecycleScope.launch {
                val owner = host.transport.ownerSession.value
                fun authorizedSession(): Boolean {
                    val state = host.store.uiState.value
                    val active = state.activeTab ?: return false
                    return owner != null && owner === host.transport.ownerSession.value &&
                        owner.ownerScope == ownerScope && owner.epoch == epoch &&
                        host.pageSource === this@PageSource && host.topVisit.active && host.isActivityResumed &&
                        !host.isFinishing && !host.isDestroyed && host.pendingAsk?.isActive != true &&
                        host.privateReview == null && host.reviewDialog == null && host.activeSiteDialog == null &&
                        state.activeSheet == BrowserSheet.NONE && !state.clearing &&
                        !state.isEditingOmnibox && !state.findState.active &&
                        reply.asBinder().isBinderAlive && AlphaCrossAppIntents.isUnlocked(host) &&
                        deadlineMs - SystemClock.elapsedRealtime() in 1L..5_000L &&
                        active.id == tabId && host.pageSharing.isApprovedFor(owner)
                }
                fun current(): Boolean {
                    val active = host.store.uiState.value.activeTab ?: return false
                    return authorizedSession() && !active.isPrivate && active.shareable && active.isSecure &&
                        host.pageSharing.permits(active)
                }
                if (ownerScope.isNullOrBlank() || tabId.isNullOrBlank() || revision == null || commandJson.isNullOrBlank()) {
                    runCatching { reply.onResult(ticket, false, null, "INVALID_REQUEST") }
                    return@launch
                }
                val active = host.store.uiState.value.activeTab
                val gateFailure = evaluateControlPageGate(
                    authorizedSession = authorizedSession(),
                    isPrivate = active?.isPrivate == true,
                    shareable = active?.shareable == true,
                    url = active?.url,
                    permitsPage = active != null && current(),
                    expectedRevision = revision,
                    actualRevision = active?.pageTextRevision?.toString().orEmpty(),
                )
                if (gateFailure != null) {
                    runCatching { reply.onResult(ticket, false, gateFailure.detailJson, gateFailure.errorCode) }
                    return@launch
                }
                host.webViewPool.controlPage(tabId, commandJson, ::current) { outcome ->
                    runCatching {
                        when (outcome) {
                            is PageControlOutcome.Success -> reply.onResult(ticket, true, outcome.resultJson, null)
                            is PageControlOutcome.Failure -> reply.onResult(ticket, false, outcome.detailJson, outcome.errorCode)
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        screenRendered(screenFrames.capture(null))
        pendingAsk?.cancel()
        store.cancelLibraryRead()
        dismissBrowserReview()
        dismissSiteDialog()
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
        if (!topResumed) {
            privateReview?.dismiss()
            dismissSiteDialog()
        }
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
            dismissSiteDialog()
        }
        webViewPool.onResume()
        try {
            for (key in listOf(AlphaIpcContract.KEY_PREFERENCES, AlphaIpcContract.KEY_STORED_PREFERENCES)) {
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
        dismissSiteDialog()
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
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN && ::webViewPool.isInitialized) {
            webViewPool.trimMemory(store.uiState.value.activeTabId)
        }
    }

    override fun onDestroy() {
        topVisit.pause()
        exitFullscreen(tellPage = true)
        dismissSiteDialog()
        val pendingPermission = pendingRuntimePermissionCallback
        pendingRuntimePermissionCallback = null
        pendingPermission?.invoke(emptyMap())
        cancelPendingFileChooser()
        purgeCameraCacheDir(privateCameraDirectory())
        if (::downloads.isInitialized) downloads.destroy()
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
            topVisit.active && reviewDialog == null && activeSiteDialog == null && it.activeTab?.let { tab ->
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

    // ---- Site dialogs, JS dialogs, HTTP auth, form resubmission, permissions, file upload, downloads, fullscreen ----

    private fun showSiteDialog(tabId: String, dialog: AlertDialog, onCancel: () -> Unit) {
        coverChanged(dialog, true)
        dismissSiteDialog()
        activeSiteDialog = dialog
        activeSiteDialogTabId = tabId
        activeSiteDialogCancel = onCancel
        dialog.setOnDismissListener { shown ->
            if (activeSiteDialog === shown) {
                val pending = activeSiteDialogCancel
                activeSiteDialog = null
                activeSiteDialogTabId = null
                activeSiteDialogCancel = null
                pending?.invoke()
            }
            coverChanged(shown, false)
        }
        dialog.show()
    }

    private fun dismissSiteDialog() {
        val dialog = activeSiteDialog ?: return
        val pending = activeSiteDialogCancel
        activeSiteDialog = null
        activeSiteDialogTabId = null
        activeSiteDialogCancel = null
        runCatching { dialog.dismiss() }
        pending?.invoke()
    }

    private fun handleJsDialog(
        tabId: String,
        kind: JsDialogKind,
        url: String?,
        message: String?,
        defaultValue: String?,
        result: JsResult,
        promptResult: JsPromptResult?,
    ): Boolean {
        val active = store.uiState.value.activeTab
        if (!isActivityResumed || isFinishing || isDestroyed || active == null || active.id != tabId) {
            result.cancel()
            return true
        }
        val host = BrowserUrlEngine.displayHost(url).ifBlank { "This page" }
        val body = (message ?: "").take(1_000)
        var answered = false
        val cancelOnce: () -> Unit = {
            if (!answered) {
                answered = true
                result.cancel()
            }
        }
        val builder = AlertDialog.Builder(this)
            .setTitle(if (kind == JsDialogKind.BEFORE_UNLOAD) "Leave $host?" else "$host says")
            .setMessage(if (body.isEmpty() && kind == JsDialogKind.BEFORE_UNLOAD) "Changes you made may not be saved." else body)

        val input: EditText? = if (kind == JsDialogKind.PROMPT && promptResult != null) {
            EditText(this).apply {
                isSingleLine = true
                if (defaultValue != null) setText(defaultValue)
            }.also { builder.setView(it) }
        } else null

        builder.setPositiveButton(if (kind == JsDialogKind.BEFORE_UNLOAD) "Leave" else getString(android.R.string.ok)) { _, _ ->
            if (!answered) {
                answered = true
                activeSiteDialogCancel = null
                if (promptResult != null) {
                    promptResult.confirm(input?.text?.toString().orEmpty())
                } else {
                    result.confirm()
                }
            }
        }
        if (kind != JsDialogKind.ALERT) {
            builder.setNegativeButton(if (kind == JsDialogKind.BEFORE_UNLOAD) "Stay" else getString(android.R.string.cancel)) { _, _ ->
                activeSiteDialogCancel = null
                cancelOnce()
            }
        }
        showSiteDialog(tabId, builder.create(), cancelOnce)
        return true
    }

    private fun handleHttpAuthRequest(
        tabId: String,
        handler: HttpAuthHandler,
        host: String,
        realm: String,
        pageUrl: String?,
    ) {
        val active = store.uiState.value.activeTab
        val pageOrigin = BrowserWebOrigin.of(pageUrl)
        val secure = pageOrigin != null && pageOrigin.startsWith("https://")
        if (!secure) {
            handler.cancel()
            store.onWebNavigationError(tabId, "This site asks for a password over an insecure connection. It was not sent.", null)
            return
        }
        if (!isActivityResumed || isFinishing || isDestroyed || active == null || active.id != tabId) {
            handler.cancel()
            return
        }
        val attemptKey = "${host.lowercase(java.util.Locale.ROOT)}\u0000$realm"
        val attempts = (httpAuthAttempts[attemptKey] ?: 0) + 1
        httpAuthAttempts[attemptKey] = attempts
        if (attempts > 3) {
            handler.cancel()
            store.onWebNavigationError(tabId, "Sign-in failed. Reload to try again.", null)
            return
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val userField = EditText(this).apply {
            hint = "Username"
            isSingleLine = true
        }
        val passField = EditText(this).apply {
            hint = "Password"
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        form.addView(userField)
        form.addView(passField)
        val label = BrowserTabHostConfig.realmLabel(realm)
        val promptMessage = if (label.isNotBlank()) "Sign in to $host ($label)." else "Sign in to $host."
        var answered = false
        val cancelOnce: () -> Unit = {
            if (!answered) {
                answered = true
                handler.cancel()
            }
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Sign in")
            .setMessage(promptMessage)
            .setView(form)
            .setPositiveButton("Sign in") { _, _ ->
                if (!answered) {
                    answered = true
                    activeSiteDialogCancel = null
                    handler.proceed(userField.text.toString(), passField.text.toString())
                }
            }
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                activeSiteDialogCancel = null
                cancelOnce()
            }
            .create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        showSiteDialog(tabId, dialog, cancelOnce)
    }

    private fun handleFormResubmission(tabId: String, dontResend: Message, resend: Message) {
        val active = store.uiState.value.activeTab
        if (!isActivityResumed || isFinishing || isDestroyed || active == null || active.id != tabId) {
            dontResend.sendToTarget()
            return
        }
        var answered = false
        val cancelOnce: () -> Unit = {
            if (!answered) {
                answered = true
                dontResend.sendToTarget()
            }
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Confirm form resubmission")
            .setMessage("Reloading this page will send the information you entered again.")
            .setPositiveButton("Send again") { _, _ ->
                if (!answered) {
                    answered = true
                    activeSiteDialogCancel = null
                    resend.sendToTarget()
                }
            }
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                activeSiteDialogCancel = null
                cancelOnce()
            }
            .create()
        showSiteDialog(tabId, dialog, cancelOnce)
    }

    private fun handleFileChooser(
        tabId: String,
        callback: ValueCallback<Array<Uri>>,
        params: WebChromeClient.FileChooserParams,
    ): Boolean {
        val active = store.uiState.value.activeTab
        if (!isActivityResumed || active == null || active.id != tabId || !active.committed ||
            params.mode == WebChromeClient.FileChooserParams.MODE_SAVE
        ) {
            callback.onReceiveValue(null)
            return true
        }
        cancelPendingFileChooser()
        pendingFileCallback = callback
        pendingFileTabId = tabId
        pendingFileGeneration = active.navigationGeneration
        if (params.isCaptureEnabled && BrowserTabHostConfig.captureType(params.acceptTypes)) {
            val host = active.displayHost.ifBlank { "This site" }
            val dialog = AlertDialog.Builder(this)
                .setTitle("Add photo")
                .setMessage("$host wants to attach a photo.")
                .setPositiveButton("Take photo") { _, _ ->
                    activeSiteDialogCancel = null
                    launchCameraForFileChooser(tabId, active.isPrivate, active.navigationGeneration)
                }
                .setNeutralButton("Choose file") { _, _ ->
                    activeSiteDialogCancel = null
                    launchDocumentPicker(active.displayHost, params)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .create()
            showSiteDialog(tabId, dialog, ::cancelPendingFileChooser)
        } else {
            launchDocumentPicker(active.displayHost, params)
        }
        return true
    }

    private fun launchDocumentPicker(host: String, params: WebChromeClient.FileChooserParams) {
        val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val types = resolveFileChooserMimeTypes(params.acceptTypes) { ext ->
                MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            }
            if (types != null && types.isNotEmpty()) putExtra(Intent.EXTRA_MIME_TYPES, types)
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE)
        }
        runCatching {
            filePickerLauncher.launch(Intent.createChooser(picker, "Choose files for ${host.ifBlank { "page" }}"))
        }.onFailure {
            cancelPendingFileChooser()
            store.showNotice("No file picker available.")
        }
    }

    private fun launchCameraForFileChooser(tabId: String, isPrivate: Boolean, generation: Long) {
        val launchCamera: (Boolean) -> Unit = launch@{ granted ->
            if (!granted || pendingFileTabId != tabId || pendingFileGeneration != generation) {
                cancelPendingFileChooser()
                if (!granted) store.showNotice("Allow Camera permission in Android Settings to take photos.")
                return@launch
            }
            runCatching {
                val dir = if (isPrivate) privateCameraDirectory() else cameraDirectory()
                if (!dir.isDirectory && !dir.mkdirs()) throw IllegalStateException("camera cache dir")
                val file = File(dir, "browser-${UUID.randomUUID().toString().substring(0, 8)}.jpg")
                val uri = FileProvider.getUriForFile(this, "$packageName.browser.fileprovider", file)
                pendingCameraFile = file
                pendingCameraUri = uri
                if (isPrivate) {
                    privateCameraFiles.getOrPut(tabId) { mutableListOf() }.add(file)
                }
                takePictureLauncher.launch(uri)
            }.onFailure {
                pendingCameraFile?.delete()
                pendingCameraFile = null
                pendingCameraUri = null
                cancelPendingFileChooser()
                store.showNotice("Camera is unavailable.")
            }
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            launchCamera(true)
            return
        }
        if (pendingRuntimePermissionCallback != null) {
            cancelPendingFileChooser()
            return
        }
        pendingRuntimePermissionCallback = {
            launchCamera(
                ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
            )
        }
        runCatching { runtimePermissionsLauncher.launch(arrayOf(Manifest.permission.CAMERA)) }.onFailure {
            pendingRuntimePermissionCallback = null
            cancelPendingFileChooser()
        }
    }

    private fun cancelPendingFileChooser() {
        val callback = pendingFileCallback
        pendingFileCallback = null
        pendingFileTabId = null
        pendingCameraFile?.delete()
        pendingCameraFile = null
        pendingCameraUri = null
        callback?.onReceiveValue(null)
    }

    private fun cameraDirectory(): File = File(cacheDir, "browser-camera")
    private fun privateCameraDirectory(): File = File(cacheDir, "browser-private-camera")

    private fun purgeCameraCacheDir(dir: File) {
        dir.listFiles()?.forEach { runCatching { it.delete() } }
    }

    private fun purgeClosedPrivateCameraFiles(liveTabIds: Set<String>) {
        val closedPrivate = knownPrivateTabs.filter { it !in liveTabIds }
        for (closed in closedPrivate) {
            knownPrivateTabs.remove(closed)
            if (::downloads.isInitialized) downloads.forgetPrivate(closed)
        }
        store.uiState.value.tabs.filter { it.isPrivate }.mapTo(knownPrivateTabs) { it.id }
        val iter = privateCameraFiles.entries.iterator()
        while (iter.hasNext()) {
            val (tabId, files) = iter.next()
            if (tabId !in liveTabIds) {
                files.forEach { runCatching { it.delete() } }
                iter.remove()
            }
        }
    }

    private fun handleDownloadRequested(
        tabId: String,
        url: String,
        userAgent: String,
        disposition: String,
        mime: String,
        contentLength: Long,
        pageOrigin: String?,
        isPrivate: Boolean,
        readCookie: () -> String?,
        blobCapture: BrowserBlobCapture?,
    ) {
        val active = store.uiState.value.activeTab ?: return
        if (!isActivityResumed || active.id != tabId) return
        val expectedGen = active.navigationGeneration
        val current = java.util.function.BooleanSupplier {
            isActivityResumed && !isFinishing && !isDestroyed &&
                store.uiState.value.activeTab?.let { it.id == tabId && it.navigationGeneration == expectedGen } == true
        }
        val source = BrowserDownloads.Source(tabId, isPrivate, pageOrigin, readCookie, userAgent)
        if (url.startsWith("blob:", ignoreCase = true)) {
            if (blobCapture == null) {
                store.showNotice("Cannot download blob files on this WebView.")
                return
            }
            if (!downloads.ignoring(tabId)) {
                blobCapture.capture(
                    url,
                    { file, capturedMime ->
                        if (current.asBoolean) {
                            val effectiveMime = if (BrowserDownloads.validMime(mime)) mime else capturedMime
                            val name = BrowserDownloads.safeName("download", disposition, effectiveMime)
                            downloads.reviewCaptured(source, file, name, effectiveMime, current)
                        } else {
                            file.delete()
                        }
                    },
                    { reason -> store.showNotice(reason) },
                )
            }
        } else {
            downloads.request(source, url, disposition, mime, contentLength, current)
        }
    }

    private fun enterFullscreen(tabId: String, view: View, callback: WebChromeClient.CustomViewCallback) {
        val active = store.uiState.value.activeTab
        if (fullscreenView != null || !isActivityResumed || active == null || active.id != tabId) {
            callback.onCustomViewHidden()
            return
        }
        coverChanged(view, true)
        fullscreenView = view
        fullscreenCallback = callback
        fullscreenTabId = tabId
        val container = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        fullscreenContainer = container
        (findViewById<ViewGroup>(android.R.id.content)).addView(
            container,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        inFullscreen.value = true
    }

    private fun exitFullscreen(tellPage: Boolean) {
        val view = fullscreenView ?: return
        val callback = fullscreenCallback
        val container = fullscreenContainer
        fullscreenView = null
        fullscreenCallback = null
        fullscreenContainer = null
        fullscreenTabId = null
        inFullscreen.value = false
        container?.removeView(view)
        (container?.parent as? ViewGroup)?.removeView(container)
        coverChanged(view, false)
        WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
        if (tellPage && callback != null) {
            runCatching { callback.onCustomViewHidden() }
        }
    }

    private fun handlePermissionRequest(
        tabId: String,
        request: PermissionRequest,
        committedUrl: String?,
        currentUrl: String?,
        isPrivate: Boolean,
    ) {
        val origin = BrowserSitePrompt.origin(committedUrl, currentUrl, request.origin?.toString(), false)
        if (origin == null) {
            request.deny()
            return
        }
        val resources = request.resources.orEmpty()
        val wantsProtectedMedia = PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID in resources
        val mediaKinds = buildList {
            if (PermissionRequest.RESOURCE_VIDEO_CAPTURE in resources) add(BrowserSitePrompt.CAMERA)
            if (PermissionRequest.RESOURCE_AUDIO_CAPTURE in resources) add(BrowserSitePrompt.MICROPHONE)
        }
        if (!wantsProtectedMedia && mediaKinds.isEmpty()) {
            request.deny()
            return
        }

        // Widevine EME DRM (Spotify / YouTube): prompt once per origin (or immediately if remembered on normal tab).
        if (wantsProtectedMedia && mediaKinds.isEmpty()) {
            val active = store.uiState.value.activeTab
            if (!isActivityResumed || active == null || active.id != tabId) {
                request.deny()
                return
            }
            val storedDrm = if (isPrivate) null else readProtectedMediaDecision(origin)
            if (storedDrm == true) {
                runCatching { request.grant(arrayOf(PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID)) }
                return
            }
            if (storedDrm == false) {
                request.deny()
                return
            }
            var answered = false
            val denyOnce: () -> Unit = {
                if (!answered) {
                    answered = true
                    runCatching { request.deny() }
                }
            }
            val host = BrowserWebOrigin.host(origin) ?: origin
            val dialog = AlertDialog.Builder(this)
                .setTitle("Allow protected media?")
                .setMessage("$host wants to play protected audio or video on this device.")
                .setPositiveButton("Allow") { _, _ ->
                    if (!answered) {
                        answered = true
                        activeSiteDialogCancel = null
                        if (!isPrivate) saveProtectedMediaDecision(origin, true)
                        runCatching { request.grant(arrayOf(PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID)) }
                    }
                }
                .setNegativeButton("Don't allow") { _, _ ->
                    if (!answered) {
                        answered = true
                        activeSiteDialogCancel = null
                        if (!isPrivate) saveProtectedMediaDecision(origin, false)
                        runCatching { request.deny() }
                    }
                }
                .create()
            showSiteDialog(tabId, dialog, denyOnce)
            return
        }

        requestSitePermissions(tabId, origin, mediaKinds, isPrivate) { granted ->
            val out = mutableListOf<String>()
            if (BrowserSitePrompt.CAMERA in granted) out += PermissionRequest.RESOURCE_VIDEO_CAPTURE
            if (BrowserSitePrompt.MICROPHONE in granted) out += PermissionRequest.RESOURCE_AUDIO_CAPTURE
            if (wantsProtectedMedia && out.isNotEmpty()) out += PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID
            runCatching {
                if (out.isEmpty()) request.deny() else request.grant(out.toTypedArray())
            }
        }
    }

    private fun handleGeolocationPermission(
        tabId: String,
        requestedOrigin: String,
        callback: GeolocationPermissions.Callback,
        committedUrl: String?,
        currentUrl: String?,
        isPrivate: Boolean,
    ) {
        val origin = BrowserSitePrompt.origin(committedUrl, currentUrl, requestedOrigin, false)
        if (origin == null) {
            callback.invoke(requestedOrigin, false, false)
            return
        }
        requestSitePermissions(tabId, origin, listOf(BrowserSitePrompt.LOCATION), isPrivate) { granted ->
            callback.invoke(requestedOrigin, BrowserSitePrompt.LOCATION in granted, false)
        }
    }

    private fun requestSitePermissions(
        tabId: String,
        origin: String,
        kinds: List<String>,
        isPrivate: Boolean,
        onResult: (Set<String>) -> Unit,
    ) {
        val active = store.uiState.value.activeTab
        val promptable = isActivityResumed && !isFinishing && !isDestroyed && active != null && active.id == tabId
        val expectedGen = active?.navigationGeneration ?: -1L
        fun tabStillCurrent(): Boolean {
            val currentTab = store.uiState.value.activeTab
            return isRuntimePermissionTargetCurrent(
                isFinishing = isFinishing,
                isDestroyed = isDestroyed,
                activeTabId = currentTab?.id,
                activeNavigationGeneration = currentTab?.navigationGeneration,
                expectedTabId = tabId,
                expectedGeneration = expectedGen,
            )
        }
        fun current(): Boolean = isActivityResumed && tabStillCurrent()

        val plan = BrowserSitePrompt.plan(
            origin,
            kinds,
            promptable,
            isPrivate,
            { kind -> BrowserSitePrompt.androidPermissions(kind).any(::isPermissionDeclared) },
            { reqOrigin, kind -> sitePermissions.decision(reqOrigin, kind, isPrivate) },
        )
        for (unavailable in plan.unavailable) {
            store.showNotice(BrowserSitePrompt.unavailableNotice(unavailable))
        }
        var delivered = false
        val deliver: (Set<String>) -> Unit = { set ->
            if (!delivered) {
                delivered = true
                onResult(set)
            }
        }
        val checkRuntime: (Set<String>) -> Unit = check@{ decided ->
            if (decided.isEmpty() || !tabStillCurrent()) {
                deliver(emptySet())
                return@check
            }
            val missing = decided
                .filterNot { isAndroidKindGranted(it) }
                .flatMap { BrowserSitePrompt.androidPermissions(it).filter(::isPermissionDeclared) }
                .distinct()
            if (missing.isEmpty()) {
                deliver(decided)
                return@check
            }
            if (pendingRuntimePermissionCallback != null) {
                deliver(emptySet())
                return@check
            }
            pendingRuntimePermissionCallback = {
                // ActivityResultLauncher delivers results before onResume(), so check tabStillCurrent() rather than isActivityResumed.
                if (!tabStillCurrent()) {
                    deliver(emptySet())
                } else {
                    val finalGranted = decided.filterTo(LinkedHashSet()) { isAndroidKindGranted(it) }
                    for (kind in decided) {
                        if (kind !in finalGranted) {
                            store.showNotice("Allow Alpha Browser to use your $kind in Android Settings.")
                        }
                    }
                    deliver(finalGranted)
                }
            }
            runCatching { runtimePermissionsLauncher.launch(missing.toTypedArray()) }.onFailure {
                pendingRuntimePermissionCallback = null
                deliver(emptySet())
            }
        }
        if (plan.asked.isEmpty()) {
            checkRuntime(plan.granted(false))
            return
        }
        val host = BrowserWebOrigin.host(origin) ?: origin
        val dialog = AlertDialog.Builder(this)
            .setTitle(BrowserSitePrompt.title(plan.asked))
            .setMessage(BrowserSitePrompt.message(host, plan.asked, isPrivate))
            .setPositiveButton("Allow") { _, _ ->
                activeSiteDialogCancel = null
                if (!current()) {
                    deliver(emptySet())
                    return@setPositiveButton
                }
                if (!isPrivate) {
                    for (kind in plan.asked) sitePermissions.record(origin, kind, true, false)
                    persistSitePermissions()
                }
                checkRuntime(plan.granted(true))
            }
            .setNegativeButton("Don't allow") { _, _ ->
                activeSiteDialogCancel = null
                if (!isPrivate) {
                    for (kind in plan.asked) sitePermissions.record(origin, kind, false, false)
                    persistSitePermissions()
                }
                checkRuntime(plan.granted(false))
            }
            .create()
        showSiteDialog(tabId, dialog) { deliver(emptySet()) }
    }

    private fun isPermissionDeclared(permission: String): Boolean = runCatching {
        @Suppress("DEPRECATION")
        val requested = packageManager.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS).requestedPermissions
        requested?.contains(permission) == true
    }.getOrDefault(false)

    private fun isAndroidKindGranted(kind: String): Boolean =
        BrowserSitePrompt.androidPermissions(kind).any { perm ->
            isPermissionDeclared(perm) &&
                ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED
        }

    private fun sitePermissionPrefs() =
        getSharedPreferences("alpha-native-browser-site-permissions", Context.MODE_PRIVATE)

    private fun loadSitePermissions() {
        val raw = sitePermissionPrefs().getString("decisions", null) ?: return
        runCatching {
            sitePermissions = BrowserSitePermissionRecord.read(raw)
        }
    }

    private fun persistSitePermissions() {
        runCatching {
            sitePermissionPrefs().edit()
                .putString("decisions", BrowserSitePermissionRecord.write(sitePermissions))
                .apply()
        }
    }

    private fun readProtectedMediaDecision(origin: String): Boolean? {
        val prefs = sitePermissionPrefs()
        val key = "drm:$origin"
        return if (prefs.contains(key)) prefs.getBoolean(key, false) else null
    }

    private fun saveProtectedMediaDecision(origin: String, allow: Boolean) {
        sitePermissionPrefs().edit().putBoolean("drm:$origin", allow).apply()
    }

    private fun clearProtectedMediaDecisions(host: String?) {
        val prefs = sitePermissionPrefs()
        val editor = prefs.edit()
        for (key in prefs.all.keys) {
            if (!key.startsWith("drm:")) continue
            val origin = key.removePrefix("drm:")
            if (host == null || BrowserWebOrigin.withinSite(origin, host)) {
                editor.remove(key)
            }
        }
        editor.apply()
    }

    private fun handleExternalIntent(tabId: String, rawUrl: String, intent: Intent): Boolean {
        val page = store.uiState.value.activeTab ?: return false
        if (page.id != tabId || !isActivityResumed) return false
        val launch: () -> Boolean = {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching {
                startActivity(intent)
                true
            }.getOrDefault(false)
        }
        if (!page.isPrivate) return launch()
        leavePrivatePage(page, "Open in another app?") {
            if (!launch()) {
                val fallback = BrowserUrlEngine.intentFallbackUrl(rawUrl)
                if (fallback != null) store.navigateActiveTab(fallback)
                else Toast.makeText(this, R.string.browser_toast_no_app_for_link, Toast.LENGTH_SHORT).show()
            }
        }
        return true
    }

    // spec/app/browser/share.md, "Story: Open the page in another browser"
    private fun openInExternalBrowser(expected: BrowserTab?) {
        if (!isActivityResumed) return
        val page = store.reviewedPage(expected) ?: return pageChanged()
        val url = BrowserUrlEngine.sanitizeWebUrl(page.url) ?: return
        if (!page.isSecure || !url.startsWith("https://", ignoreCase = true)) {
            store.showNotice("Only secure HTTPS pages can open in another browser.")
            return
        }
        fun launch() {
            val probe = BrowserExternalHandoff.browserProbe()
            @Suppress("DEPRECATION")
            val candidates = packageManager.queryIntentActivities(
                probe,
                PackageManager.MATCH_DEFAULT_ONLY or PackageManager.GET_RESOLVED_FILTER,
            ).filter { info ->
                val activity = info.activityInfo ?: return@filter false
                BrowserExternalPage.eligible(
                    packageName,
                    activity.packageName,
                    activity.enabled,
                    activity.exported,
                    BrowserExternalHandoff.genericHttps(info.filter),
                )
            }
            if (candidates.isEmpty()) {
                store.showNotice("No other browser is installed on this phone.")
                return
            }
            val targetIntent = Intent(Intent.ACTION_VIEW, url.toUri()).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                if (candidates.size == 1) {
                    setPackage(candidates.first().activityInfo.packageName)
                }
            }
            runCatching {
                startActivity(if (candidates.size == 1) targetIntent else Intent.createChooser(targetIntent, "Open in another browser"))
            }.onFailure {
                store.showNotice("Could not open another browser.")
            }
        }
        if (page.isPrivate) leavePrivatePage(page, "Open private page in another browser?", ::launch) else launch()
    }

    // spec/app/browser/site.md, "Story: Clear a site's data"
    private fun confirmClearSiteData(expected: BrowserTab?) {
        val page = store.reviewedPage(expected) ?: return pageChanged()
        if (page.isPrivate) return
        val host = page.displayHost.ifBlank { return }
        val url = page.url
        reviewBrowserChange(
            "Clear site data?",
            "Clear cookies, storage and site permissions for $host?",
            "Clear site data",
        ) {
            if (store.uiState.value.activeTab !== page) {
                pageChanged()
            } else {
                sitePermissions.clearSite(host)
                persistSitePermissions()
                clearProtectedMediaDecisions(host)
                downloads.clearSite(host)
                webViewPool.clearSiteData(url) { ok ->
                    store.showNotice(if (ok) "Cleared site data for $host." else "Could not clear site data for $host.")
                }
            }
        }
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
                        R.string.browser_toast_verify_page_failed,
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
        Toast.makeText(this, R.string.browser_toast_page_changed, Toast.LENGTH_SHORT).show()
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
                coverChanged(shown, false)
            }
            .create()
        reviewDialog = dialog
        coverChanged(dialog, true)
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
                    sitePermissions.clear()
                    persistSitePermissions()
                    clearProtectedMediaDecisions(null)
                    downloads.clearHistory()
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
            .setOnDismissListener { shown ->
                privateReview = null
                coverChanged(shown, false)
            }
            .create().also {
                coverChanged(it, true)
                it.show()
            }
    }

    // spec/release/index.md, "Story: Download the launcher and Pixel image for a version"
    private fun reviewReleaseDownload(tabId: String, url: String, name: String, current: () -> Boolean) {
        val page = store.uiState.value.activeTab ?: return
        if (page.id != tabId || !isActivityResumed || privateReview != null || !current()) return
        if (page.isPrivate || !page.isSecure) {
            Toast.makeText(this, R.string.browser_toast_release_secure_tab, Toast.LENGTH_LONG).show()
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
                val request = DownloadManager.Request(url.toUri())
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
                Toast.makeText(this, R.string.browser_toast_no_app_for_link, Toast.LENGTH_SHORT).show()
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
                Toast.makeText(this, R.string.browser_toast_share_failed, Toast.LENGTH_SHORT).show()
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
                Toast.makeText(this, R.string.browser_toast_no_downloads_app, Toast.LENGTH_SHORT).show()
            }
        }
    }

    companion object {
        const val ACTION_OS_SETTINGS_OPEN = "ai.alphacompute.os.settings.OPEN"
        const val OS_SETTINGS_PACKAGE = "ai.alphacompute.os.settings"
        const val NATIVE_FILES_PACKAGE = "ai.alphacompute.native.files"
        const val EXTRA_SETTINGS_ROUTE = "ai.alphacompute.os.settings.EXTRA_ROUTE"
        const val ROUTE_PASSWORDS = "passwords"
        private val MIME_TYPE_REGEX = Regex("[A-Za-z0-9!#$&^_.+-]+/[A-Za-z0-9!#$&^_.+*\\-]+")

        /**
         * Authorize `PageSource.controlPage` BEFORE inspecting tab privacy or URL classification.
         * Returns null when execution may proceed into the isolated control channel.
         */
        internal fun evaluateControlPageGate(
            authorizedSession: Boolean,
            isPrivate: Boolean,
            shareable: Boolean,
            url: String?,
            permitsPage: Boolean,
            expectedRevision: String,
            actualRevision: String,
        ): PageControlOutcome.Failure? {
            if (!authorizedSession) {
                return PageControlOutcome.Failure(AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            }
            if (isPrivate) {
                return PageControlOutcome.Failure(AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            }
            if (shareable) {
                val urlHandoff = BrowserPageControlPolicy.classifyUrlHandoff(url)
                if (urlHandoff != null) {
                    return PageControlOutcome.Failure(
                        urlHandoff,
                        BrowserPageControlPolicy.urlHandoffDetailJson(urlHandoff, url),
                    )
                }
            }
            if (!permitsPage) {
                return PageControlOutcome.Failure(AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            }
            if (expectedRevision.isNotEmpty() && actualRevision != expectedRevision) {
                return PageControlOutcome.Failure("STALE_REF")
            }
            return null
        }

        /**
         * Map WebView `FileChooserParams.acceptTypes` (MIME types and `.ext` extensions) to Android
         * `EXTRA_MIME_TYPES`. Returns `null` (keep wildcard MIME) if any entry is unmapped or
         * wildcard so accepted file types such as `.pdf` are never dropped.
         */
        internal fun resolveFileChooserMimeTypes(
            acceptTypes: Array<String?>?,
            extensionToMime: (String) -> String?,
        ): Array<String>? {
            if (acceptTypes == null || acceptTypes.isEmpty()) return null
            val resolved = LinkedHashSet<String>()
            for (rawEntry in acceptTypes) {
                val entry = rawEntry ?: continue
                for (token in entry.split(',')) {
                    val trimmed = token.trim()
                    if (trimmed.isEmpty()) continue
                    if (trimmed == "*/*") return null
                    if (MIME_TYPE_REGEX.matches(trimmed)) {
                        resolved += trimmed
                    } else if (trimmed.startsWith(".") && trimmed.length > 1) {
                        val ext = trimmed.substring(1).lowercase(java.util.Locale.ROOT)
                        val mapped = extensionToMime(ext)?.trim()
                        if (mapped.isNullOrEmpty() || !MIME_TYPE_REGEX.matches(mapped)) {
                            return null
                        }
                        resolved += mapped
                    } else {
                        return null
                    }
                }
            }
            return if (resolved.isEmpty()) null else resolved.toTypedArray()
        }

        /**
         * Lifecycle check for runtime permission results delivered via ActivityResultLauncher
         * (which runs during onActivityResult before onResume sets isActivityResumed = true).
         */
        internal fun isRuntimePermissionTargetCurrent(
            isFinishing: Boolean,
            isDestroyed: Boolean,
            activeTabId: String?,
            activeNavigationGeneration: Long?,
            expectedTabId: String,
            expectedGeneration: Long,
        ): Boolean = !isFinishing && !isDestroyed &&
            activeTabId == expectedTabId &&
            activeNavigationGeneration == expectedGeneration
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

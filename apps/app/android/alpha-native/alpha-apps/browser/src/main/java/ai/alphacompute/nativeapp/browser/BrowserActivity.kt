package ai.alphacompute.nativeapp.browser

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransportFactory
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.AlphaShareChoices
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.rememberAlphaThemeMode
import android.app.DownloadManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BrowserActivity : ScreenActionActivity<BrowserScreenFrame>() {
    private lateinit var transport: AlphaAgentTransport
    private lateinit var overlayBridge: AndroidBrowserOverlayBridge
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var database: AlphaBrowserDatabase
    private lateinit var store: BrowserStore
    private lateinit var webViewPool: BrowserWebViewPool
    private var isActivityResumed by mutableStateOf(false)
    private var browserPageShared by mutableStateOf(false)
    private val screenFrames = BrowserScreenFrames()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        transport = AlphaAgentTransportFactory.create(applicationContext)
        overlayBridge = AndroidBrowserOverlayBridge(applicationContext)
        contextPublisher = AlphaContextPublisher.create(applicationContext, "browser")
        database = AlphaBrowserDatabase(applicationContext)
        store = BrowserStore(
            transport = transport,
            persistence = SqliteBrowserPersistence(database),
            askAlphaDispatcher = overlayBridge,
        )
        webViewPool = BrowserWebViewPool(
            context = this,
            onPageStarted = store::onWebPageStarted,
            onProgressChanged = store::onWebProgressChanged,
            onTitleChanged = store::onWebTitleChanged,
            onPageFinished = store::onWebPageFinished,
            onNavigationError = store::onWebNavigationError,
            onFindMatches = store::onFindMatchesUpdated,
            onExternalScheme = { uri -> BrowserWebViewPool.launchSafeExternalScheme(this, uri) },
            onPageTextExtracted = store::onWebPageTextExtracted,
        )

        handleIncomingIntent(intent)

        setContent {
            val themeMode = rememberAlphaThemeMode(fallback = AlphaThemeMode.InkDark)
            AlphaAppTheme(themeMode = themeMode) {
                val uiState by store.uiState.collectAsState()
                val thumbnails by webViewPool.thumbnails.collectAsState()
                val faviconsByHost by webViewPool.faviconsByHost.collectAsState()
                val contextSnapshot = remember(uiState, browserPageShared) { BrowserContextBuilder.fromState(uiState, browserPageShared) }

                LaunchedEffect(isActivityResumed, contextSnapshot) {
                    if (isActivityResumed) {
                        contextPublisher.publish(contextSnapshot)
                    }
                }

                LaunchedEffect(uiState.tabs) {
                    webViewPool.pruneClosedTabs(uiState.tabs.map { it.id }.toSet())
                }

                LaunchedEffect(uiState.privateDataClearNonce) {
                    if (uiState.privateDataClearNonce > 0L) {
                        webViewPool.clearPrivateSessionData()
                    }
                }

                LaunchedEffect(uiState.allDataClearNonce) {
                    if (uiState.allDataClearNonce > 0L) {
                        webViewPool.clearAllBrowsingData()
                    }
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

                BrowserScreen(
                    uiState = uiState,
                    webViewPool = webViewPool,
                    thumbnails = thumbnails,
                    faviconsByHost = faviconsByHost,
                    onEnsureFavicon = webViewPool::ensureFaviconForUrl,
                    onHomeQueryChange = store::updateHomeQuery,
                    onHomePlaced = { tabId, pill, visible ->
                        screenFrames.homePlaced(tabId, pill, visible)
                        currentScreen()
                    },
                    onOmniboxChange = store::updateOmniboxText,
                    onOmniboxFocusChange = store::setEditingOmnibox,
                    onSubmitOmnibox = { store.submitOmnibox() },
                    onBack = store::goBack,
                    onForward = store::goForward,
                    onReloadOrStop = store::reloadOrStop,
                    onToggleBookmark = { store.toggleBookmarkForActiveTab() },
                    onAskAlphaPage = { triggerAskAlphaAboutActivePage() },
                    onSharePage = { shareActivePage() },
                    onOpenPasswords = { openPasswordsManager() },
                    onOpenDownloads = { openDownloadsManager() },
                    onOpenSheet = ::openBrowserSheet,
                    onDismissSheet = { store.setActiveSheet(BrowserSheet.NONE) },
                    onSelectTab = { tabId ->
                        store.uiState.value.activeTab?.let { tab ->
                            if (!tab.isBlank && !tab.isPrivate) webViewPool.captureThumbnail(tab.id)
                        }
                        store.selectTab(tabId)
                    },
                    onCloseTab = store::closeTab,
                    onNewTab = { isPrivate -> openBrowserTab(isPrivate) },
                    onCloseAllPrivate = store::closeAllPrivateTabs,
                    onTabSwitcherFilterChange = store::setTabSwitcherPrivateFilter,
                    onOpenUrl = { url -> store.navigateActiveTab(url) },
                    onDeleteBookmark = store::deleteBookmark,
                    onDeleteHistory = store::deleteHistoryEntry,
                    onClearAllData = store::clearAllBrowsingData,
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

                SideEffect {
                    screenFrames.rendered(uiState)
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
        transport.connect()
        overlayBridge.connect()
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        webViewPool.onResume()
        lifecycleScope.launch {
            browserPageShared = withContext(Dispatchers.IO) { AlphaShareChoices.readBrowserPageAllowed(applicationContext) }
        }
    }

    override fun onPause() {
        isActivityResumed = false
        browserPageShared = false
        contextPublisher.clear()
        webViewPool.onPause()
        super.onPause()
    }

    override fun onStop() {
        contextPublisher.disconnect()
        overlayBridge.disconnect()
        transport.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        webViewPool.destroyAll()
        contextPublisher.close()
        database.close()
        super.onDestroy()
    }

    override fun onAppBarForegroundChanged(topResumed: Boolean) {
        screenFrames.foregroundChanged(topResumed)
        currentScreen()
    }

    override fun currentScreen(): BrowserScreenFrame? =
        screenFrames.current(store.uiState.value).also(::screenRendered)

    override fun describeScreen(state: BrowserScreenFrame) =
        store.browserScreenSurface(state, screenFrames, ::openBrowserSheet) {
            openBrowserTab(isPrivate = false, editAddress = true)
        }

    private fun openBrowserSheet(sheet: BrowserSheet) {
        if (sheet == BrowserSheet.TABS) captureActiveThumbnail()
        store.setActiveSheet(sheet)
    }

    private fun openBrowserTab(isPrivate: Boolean, editAddress: Boolean = false): String {
        captureActiveThumbnail()
        return store.openNewTab(isPrivate, editAddress = editAddress)
    }

    private fun captureActiveThumbnail() {
        val tab = store.uiState.value.activeTab ?: return
        if (!tab.isBlank && !tab.isPrivate) webViewPool.captureThumbnail(tab.id)
    }

    private fun coverChanged(token: Any, mounted: Boolean) {
        screenFrames.coverChanged(token, mounted)
        currentScreen()
    }

    private fun triggerAskAlphaAboutActivePage(): Boolean {
        if (store.buildAskAlphaPromptForActivePage() == null) return false
        lifecycleScope.launch { store.askAlphaAboutActivePage() }
        return true
    }

    private fun shareActivePage() {
        val active = store.uiState.value.activeTab ?: return
        val url = BrowserUrlEngine.sanitizeWebUrl(active.url) ?: return
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, active.title)
            putExtra(Intent.EXTRA_TEXT, url)
        }
        runCatching { startActivity(Intent.createChooser(shareIntent, "Share page")) }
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
        runCatching { startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)) }
    }

    companion object {
        const val ACTION_OS_SETTINGS_OPEN = "ai.alphacompute.os.settings.OPEN"
        const val OS_SETTINGS_PACKAGE = "ai.alphacompute.os.settings"
        const val EXTRA_SETTINGS_ROUTE = "ai.alphacompute.os.settings.EXTRA_ROUTE"
        const val ROUTE_PASSWORDS = "passwords"
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            BrowserAgentOpenHandler.apply(store, verified)
            return
        }
        val parsed = BrowserIntentParser.parse(
            action = intent.action,
            dataUri = intent.dataString,
            searchQueryExtra = intent.getStringExtra(BrowserIntentParser.EXTRA_QUERY),
        ) ?: return
        val targetUrl = parsed.url ?: return
        if (BrowserUrlEngine.isAlphaAppLinkCallback(targetUrl) &&
            BrowserWebViewPool.launchSafeExternalScheme(this, Uri.parse(targetUrl))
        ) {
            return
        }
        if (parsed.openInNewTab) {
            val active = store.uiState.value.activeTab
            if (active != null && active.isBlank && !active.isPrivate) {
                store.navigateActiveTab(targetUrl)
            } else {
                store.openUrlInNewTab(targetUrl, isPrivate = false)
            }
        } else {
            store.navigateActiveTab(targetUrl)
        }
    }
}

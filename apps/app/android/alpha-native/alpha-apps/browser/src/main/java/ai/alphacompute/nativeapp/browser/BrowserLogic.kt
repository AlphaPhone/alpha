package ai.alphacompute.nativeapp.browser

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaContextContract
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.BrowserPageContext
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

sealed interface BrowserNavAction {
    data class LoadUrl(val url: String) : BrowserNavAction
    data object GoBack : BrowserNavAction
    data object GoForward : BrowserNavAction
    data object Reload : BrowserNavAction
    data object Stop : BrowserNavAction
    data class FindInPage(val query: String) : BrowserNavAction
    data class FindNext(val forward: Boolean) : BrowserNavAction
    data object ClearFind : BrowserNavAction
}

data class BrowserNavCommand(
    val seq: Long,
    val action: BrowserNavAction,
)

data class BrowserTab(
    val id: String,
    val url: String = "",
    val title: String = "New Tab",
    val isPrivate: Boolean = false,
    val isDesktopMode: Boolean = false,
    val isLoading: Boolean = false,
    val progress: Int = 0,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val isSecure: Boolean = false,
    val errorMessage: String? = null,
    val lastCommand: BrowserNavCommand? = null,
    val updatedEpochMs: Long = 0L,
    val pageText: String = "",
    val pageTextTruncated: Boolean = false,
    val pageTextCapturedAtMs: Long = 0L,
    val pageTextRevision: Long = 0L,
    val pageTextSensitive: Boolean = false,
    val committed: Boolean = false,
) {
    val isBlank: Boolean
        get() = url.isBlank()

    val shareable: Boolean
        get() = committed && !isLoading && !isBlank && errorMessage == null

    val canAskAlpha: Boolean
        get() = shareable && isSecure && !isPrivate && !pageTextSensitive &&
            !BrowserUrlEngine.isSensitivePageUrl(url) && AlphaContextContract.publishableHttpUrl(url) != null

    val displayHost: String
        get() = BrowserUrlEngine.displayHost(url)
}

enum class BrowserSheet {
    NONE,
    TABS,
    BOOKMARKS,
    HISTORY,
    MENU,
}

data class FindInPageState(
    val active: Boolean = false,
    val query: String = "",
    val activeMatchOrdinal: Int = 0,
    val numberOfMatches: Int = 0,
)

data class BrowserUiState(
    val tabs: List<BrowserTab> = emptyList(),
    val activeTabId: String = "",
    val omniboxText: String = "",
    val isEditingOmnibox: Boolean = false,
    val activeSheet: BrowserSheet = BrowserSheet.NONE,
    val tabSwitcherPrivateFilter: Boolean = false,
    val bookmarks: List<BookmarkEntry> = emptyList(),
    val history: List<HistoryEntry> = emptyList(),
    val librarySearchQuery: String = "",
    val searchEngine: BrowserSearchEngine = BrowserSearchEngine.GOOGLE,
    val findState: FindInPageState = FindInPageState(),
    val statusBanner: String? = null,
    val privateDataClearNonce: Long = 0L,
    val allDataClearNonce: Long = 0L,
    val clearing: Boolean = false,
) {
    val activeTab: BrowserTab?
        get() = tabs.firstOrNull { it.id == activeTabId } ?: tabs.firstOrNull()

    val normalTabs: List<BrowserTab>
        get() = tabs.filterNot { it.isPrivate }

    val privateTabs: List<BrowserTab>
        get() = tabs.filter { it.isPrivate }

    val isCurrentPageBookmarked: Boolean
        get() {
            val url = activeTab?.url?.takeIf { it.isNotBlank() } ?: return false
            return bookmarks.any { it.url == url }
        }
}

internal const val MAX_BROWSER_TABS = 8

class BrowserStore(
    private val transport: AlphaAgentTransport,
    private val persistence: BrowserPersistence = InMemoryBrowserPersistence(),
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val askAlphaDispatcher: BrowserAskAlphaDispatcher? = null,
    private val privateBrowsingSupported: Boolean = true,
) {
    private val ownerSession = transport.ownerSession
    private val _uiState: MutableStateFlow<BrowserUiState>
    val uiState: StateFlow<BrowserUiState>

    private var idSeq = 1L
    private var commandSeq = 1L

    init {
        val loadedBookmarks = persistence.loadBookmarks()
        val loadedHistory = persistence.loadHistory()
        val restoredTabs = persistence.loadTabs().mapNotNull { entry ->
            val safeUrl = if (entry.url.isBlank()) "" else BrowserUrlEngine.sanitizeWebUrl(entry.url) ?: return@mapNotNull null
            BrowserTab(
                id = entry.id,
                url = safeUrl,
                title = entry.title.ifBlank { if (safeUrl.isBlank()) "New Tab" else BrowserUrlEngine.displayHost(safeUrl) },
                isPrivate = false,
                isDesktopMode = entry.isDesktopMode,
                isSecure = BrowserUrlEngine.isSecureUrl(safeUrl),
                lastCommand = if (safeUrl.isNotBlank()) BrowserNavCommand(nextCommandSeq(), BrowserNavAction.LoadUrl(safeUrl)) else null,
                updatedEpochMs = entry.updatedEpochMs,
            )
        }
        val initialTabs = restoredTabs.filter { it.id.isNotBlank() }.distinctBy { it.id }.take(MAX_BROWSER_TABS).ifEmpty {
            listOf(createFreshTab(isPrivate = false))
        }
        val active = initialTabs.first()
        _uiState = MutableStateFlow(
            BrowserUiState(
                tabs = initialTabs,
                activeTabId = active.id,
                omniboxText = active.url,
                bookmarks = loadedBookmarks,
                history = loadedHistory,
            ),
        )
        uiState = _uiState.asStateFlow()
        persistNormalTabs()
    }

    fun updateOmniboxText(text: String) {
        _uiState.update { it.copy(omniboxText = text, statusBanner = null) }
    }

    fun setEditingOmnibox(editing: Boolean) {
        _uiState.update { state ->
            val activeUrl = state.activeTab?.url.orEmpty()
            state.copy(
                isEditingOmnibox = editing,
                omniboxText = if (editing) state.omniboxText.ifEmpty { activeUrl } else activeUrl,
            )
        }
    }

    fun submitOmnibox(rawInput: String = _uiState.value.omniboxText): Boolean {
        val resolution = BrowserUrlEngine.resolveOmniboxInput(rawInput, _uiState.value.searchEngine)
        return when (resolution) {
            is OmniboxResolution.Rejected -> {
                _uiState.update { it.copy(statusBanner = resolution.reason) }
                false
            }
            is OmniboxResolution.Navigate -> {
                navigateActiveTab(resolution.url)
            }
        }
    }

    fun navigateActiveTab(rawUrl: String): Boolean {
        if (_uiState.value.clearing && _uiState.value.activeTab?.isPrivate != true) return false
        val safeUrl = BrowserUrlEngine.sanitizeWebUrl(rawUrl)
        if (safeUrl == null) {
            _uiState.update { it.copy(statusBanner = "Blocked unsafe URL.") }
            return false
        }
        val activeId = _uiState.value.activeTab?.id ?: openNewTab(isPrivate = false) ?: return false
        val cmd = BrowserNavCommand(nextCommandSeq(), BrowserNavAction.LoadUrl(safeUrl))
        val stamp = nowMs()
        _uiState.update { state ->
            state.copy(
                tabs = state.tabs.map { tab ->
                    if (tab.id == activeId) {
                        tab.copy(
                            url = safeUrl,
                            title = tab.title.takeIf { it != "New Tab" } ?: BrowserUrlEngine.displayHost(safeUrl),
                            isLoading = true,
                            committed = false,
                            progress = 10,
                            isSecure = BrowserUrlEngine.isSecureUrl(safeUrl),
                            errorMessage = null,
                            lastCommand = cmd,
                            updatedEpochMs = stamp,
                            pageText = "",
                            pageTextTruncated = false,
                            pageTextCapturedAtMs = 0L,
                            pageTextSensitive = false,
                        )
                    } else {
                        tab
                    }
                },
                omniboxText = safeUrl,
                isEditingOmnibox = false,
                activeSheet = BrowserSheet.NONE,
                statusBanner = null,
            )
        }
        persistNormalTabs()
        return true
    }

    fun openUrlInNewTab(rawUrl: String, isPrivate: Boolean = false): String? {
        val safeUrl = BrowserUrlEngine.sanitizeWebUrl(rawUrl) ?: return null
        val tabId = openNewTab(isPrivate = isPrivate) ?: return null
        navigateActiveTab(safeUrl)
        return tabId
    }

    fun openNewTab(isPrivate: Boolean = false): String? {
        if (!isPrivate && _uiState.value.clearing) return null
        if (_uiState.value.tabs.size >= MAX_BROWSER_TABS) {
            _uiState.update { it.copy(statusBanner = "Close a tab before opening another. You can have up to eight tabs.") }
            return null
        }
        if (isPrivate && !privateBrowsingSupported) {
            _uiState.update { it.copy(statusBanner = "Update Android System WebView to use private tabs.") }
            return null
        }
        val tab = createFreshTab(isPrivate = isPrivate)
        _uiState.update { state ->
            state.copy(
                tabs = state.tabs + tab,
                activeTabId = tab.id,
                omniboxText = "",
                isEditingOmnibox = false,
                activeSheet = BrowserSheet.NONE,
                tabSwitcherPrivateFilter = isPrivate,
                findState = FindInPageState(),
                statusBanner = null,
            )
        }
        persistNormalTabs()
        return tab.id
    }

    fun selectTab(tabId: String) {
        val target = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
        _uiState.update { state ->
            state.copy(
                activeTabId = target.id,
                omniboxText = target.url,
                isEditingOmnibox = false,
                activeSheet = BrowserSheet.NONE,
                findState = FindInPageState(),
                statusBanner = null,
            )
        }
    }

    fun closeTab(tabId: String) {
        val stateBefore = _uiState.value
        val closing = stateBefore.tabs.firstOrNull { it.id == tabId } ?: return
        val remaining = stateBefore.tabs.filterNot { it.id == tabId }
        val closedLastPrivate = closing.isPrivate && remaining.none { it.isPrivate }
        val nextTabs = remaining.ifEmpty { listOf(createFreshTab(isPrivate = false)) }
        val nextActive = if (stateBefore.activeTabId == tabId) {
            nextTabs.lastOrNull { it.isPrivate == closing.isPrivate } ?: nextTabs.last()
        } else {
            nextTabs.firstOrNull { it.id == stateBefore.activeTabId } ?: nextTabs.last()
        }
        _uiState.update { state ->
            state.copy(
                tabs = nextTabs,
                activeTabId = nextActive.id,
                omniboxText = nextActive.url,
                isEditingOmnibox = false,
                findState = FindInPageState(),
                privateDataClearNonce = if (closedLastPrivate) state.privateDataClearNonce + 1 else state.privateDataClearNonce,
            )
        }
        persistNormalTabs()
    }

    fun closeAllPrivateTabs() {
        val stateBefore = _uiState.value
        val hadPrivate = stateBefore.tabs.any { it.isPrivate }
        if (!hadPrivate) return
        val normalOnly = stateBefore.tabs.filterNot { it.isPrivate }
            .ifEmpty { listOf(createFreshTab(isPrivate = false)) }
        val nextActive = normalOnly.firstOrNull { it.id == stateBefore.activeTabId } ?: normalOnly.last()
        _uiState.update { state ->
            state.copy(
                tabs = normalOnly,
                activeTabId = nextActive.id,
                omniboxText = nextActive.url,
                isEditingOmnibox = false,
                tabSwitcherPrivateFilter = false,
                findState = FindInPageState(),
                privateDataClearNonce = state.privateDataClearNonce + 1,
                statusBanner = "Private tabs closed.",
            )
        }
        persistNormalTabs()
    }

    fun goBack() = dispatchActiveCommand(BrowserNavAction.GoBack)

    fun goForward() = dispatchActiveCommand(BrowserNavAction.GoForward)

    fun reloadActiveTab(): Boolean {
        val active = _uiState.value.activeTab ?: return false
        if (active.isPrivate || active.isBlank) return false
        dispatchActiveCommand(BrowserNavAction.Reload)
        return true
    }

    fun reloadOrStop() {
        val active = _uiState.value.activeTab ?: return
        if (active.isLoading) {
            dispatchActiveCommand(BrowserNavAction.Stop)
        } else if (active.url.isNotBlank()) {
            dispatchActiveCommand(BrowserNavAction.Reload)
        }
    }

    fun toggleDesktopMode() {
        val active = _uiState.value.activeTab ?: return
        val nextDesktop = !active.isDesktopMode
        val reloadCmd = if (active.url.isNotBlank()) {
            BrowserNavCommand(nextCommandSeq(), BrowserNavAction.Reload)
        } else {
            active.lastCommand
        }
        _uiState.update { state ->
            state.copy(
                tabs = state.tabs.map { tab ->
                    if (tab.id == active.id) {
                        tab.copy(isDesktopMode = nextDesktop, lastCommand = reloadCmd)
                    } else {
                        tab
                    }
                },
                activeSheet = BrowserSheet.NONE,
                statusBanner = if (nextDesktop) "Desktop site enabled." else "Mobile site enabled.",
            )
        }
        persistNormalTabs()
    }

    fun onWebPageStarted(tabId: String, url: String) {
        val safeUrl = BrowserUrlEngine.sanitizeWebUrl(url) ?: return
        _uiState.update { state ->
            val updated = state.tabs.map { tab ->
                if (tab.id == tabId) {
                    tab.copy(
                        url = safeUrl,
                        isLoading = true,
                        committed = false,
                        progress = tab.progress.coerceAtLeast(15),
                        isSecure = BrowserUrlEngine.isSecureUrl(safeUrl),
                        errorMessage = null,
                        updatedEpochMs = nowMs(),
                        pageText = "",
                        pageTextTruncated = false,
                        pageTextCapturedAtMs = 0L,
                        pageTextSensitive = false,
                    )
                } else {
                    tab
                }
            }
            val shouldUpdateOmnibox = state.activeTabId == tabId && !state.isEditingOmnibox
            state.copy(
                tabs = updated,
                omniboxText = if (shouldUpdateOmnibox) safeUrl else state.omniboxText,
            )
        }
    }

    fun onWebProgressChanged(tabId: String, progress: Int) {
        val clamped = progress.coerceIn(0, 100)
        _uiState.update { state ->
            state.copy(
                tabs = state.tabs.map { tab ->
                    if (tab.id == tabId) {
                        tab.copy(progress = clamped, isLoading = clamped < 100)
                    } else {
                        tab
                    }
                },
            )
        }
    }

    fun onWebTitleChanged(tabId: String, title: String) {
        val cleaned = title.trim()
        if (cleaned.isEmpty()) return
        _uiState.update { state ->
            state.copy(
                tabs = state.tabs.map { tab ->
                    if (tab.id == tabId) tab.copy(title = cleaned) else tab
                },
            )
        }
        persistNormalTabs()
    }

    fun onWebPageFinished(
        tabId: String,
        url: String,
        title: String?,
        canGoBack: Boolean,
        canGoForward: Boolean,
    ) {
        val safeUrl = BrowserUrlEngine.sanitizeWebUrl(url)
        val stamp = nowMs()
        val targetBefore = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
        if (targetBefore.errorMessage != null) return
        val effectiveUrl = safeUrl ?: targetBefore.url
        val effectiveTitle = title?.trim()?.takeIf { it.isNotEmpty() }
            ?: targetBefore.title.takeIf { it != "New Tab" }
            ?: BrowserUrlEngine.displayHost(effectiveUrl).ifBlank { "New Tab" }

        if (!targetBefore.isPrivate && safeUrl != null) {
            val visit = HistoryEntry(
                id = "hist-${stamp}-${++idSeq}",
                url = safeUrl,
                title = effectiveTitle,
                visitedEpochMs = stamp,
            )
            persistence.recordHistory(visit)
        }

        val updatedHistory = if (!targetBefore.isPrivate && safeUrl != null) {
            persistence.loadHistory()
        } else {
            _uiState.value.history
        }

        val effectiveUrlChanged = AlphaContextContract.canonicalHttpUrl(effectiveUrl) !=
            AlphaContextContract.canonicalHttpUrl(targetBefore.url)
        val urlSensitive = !targetBefore.isPrivate &&
            effectiveUrl.isNotBlank() &&
            BrowserUrlEngine.isSensitivePageUrl(effectiveUrl)

        _uiState.update { state ->
            val updatedTabs = state.tabs.map { tab ->
                if (tab.id == tabId) {
                    val clearText = tab.isPrivate || urlSensitive || effectiveUrlChanged
                    tab.copy(
                        url = effectiveUrl,
                        title = effectiveTitle,
                        isLoading = false,
                        progress = 100,
                        committed = safeUrl != null,
                        canGoBack = canGoBack,
                        canGoForward = canGoForward,
                        isSecure = BrowserUrlEngine.isSecureUrl(effectiveUrl),
                        updatedEpochMs = stamp,
                        pageText = if (clearText) "" else tab.pageText,
                        pageTextTruncated = if (clearText) false else tab.pageTextTruncated,
                        pageTextCapturedAtMs = if (clearText) 0L else tab.pageTextCapturedAtMs,
                        pageTextSensitive = when {
                            tab.isPrivate -> false
                            urlSensitive -> true
                            effectiveUrlChanged -> false
                            else -> tab.pageTextSensitive
                        },
                    )
                } else {
                    tab
                }
            }
            val shouldSyncOmnibox = state.activeTabId == tabId && !state.isEditingOmnibox
            state.copy(
                tabs = updatedTabs,
                history = updatedHistory,
                omniboxText = if (shouldSyncOmnibox) effectiveUrl else state.omniboxText,
            )
        }
        persistNormalTabs()
    }

    fun onWebNavigationError(tabId: String, description: String) {
        val message = description.trim().ifEmpty { "Unable to load page." }
        _uiState.update { state ->
            state.copy(
                tabs = state.tabs.map { tab ->
                    if (tab.id == tabId) {
                        tab.copy(
                            isLoading = false,
                            progress = 0,
                            errorMessage = message,
                            committed = false,
                            pageText = "",
                            pageTextTruncated = false,
                            pageTextCapturedAtMs = 0L,
                        )
                    } else {
                        tab
                    }
                },
            )
        }
    }

    fun onWebPageTextExtracted(
        tabId: String,
        url: String,
        rawText: String,
        truncated: Boolean = false,
        sensitiveWithheld: Boolean = false,
    ) {
        val current = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
        if (current.isPrivate) return
        val expectedCanonical = AlphaContextContract.canonicalHttpUrl(url) ?: return
        val tabCanonical = AlphaContextContract.canonicalHttpUrl(current.url) ?: return
        if (expectedCanonical != tabCanonical) return

        val stamp = nowMs()
        if (sensitiveWithheld || BrowserUrlEngine.isSensitivePageUrl(expectedCanonical)) {
            _uiState.update { state ->
                state.copy(
                    tabs = state.tabs.map { tab ->
                        if (tab.id == tabId && !tab.isPrivate) {
                            tab.copy(
                                pageText = "",
                                pageTextTruncated = false,
                                pageTextCapturedAtMs = 0L,
                                pageTextSensitive = true,
                            )
                        } else {
                            tab
                        }
                    },
                )
            }
            return
        }

        val sanitized = BrowserPageTextSanitizer.sanitize(rawText, truncated)
        _uiState.update { state ->
            state.copy(
                tabs = state.tabs.map { tab ->
                    if (tab.id == tabId && !tab.isPrivate) {
                        val liveCanonical = AlphaContextContract.canonicalHttpUrl(tab.url)
                        if (liveCanonical != expectedCanonical) {
                            tab
                        } else if (sanitized.sensitiveWithheld) {
                            tab.copy(
                                pageText = "",
                                pageTextTruncated = false,
                                pageTextCapturedAtMs = 0L,
                                pageTextSensitive = true,
                            )
                        } else {
                            tab.copy(
                                pageText = sanitized.text,
                                pageTextTruncated = sanitized.truncated,
                                pageTextCapturedAtMs = stamp,
                                pageTextRevision = tab.pageTextRevision + 1L,
                                pageTextSensitive = false,
                            )
                        }
                    } else {
                        tab
                    }
                },
            )
        }
    }

    fun toggleBookmarkForActiveTab(): Boolean {
        val active = _uiState.value.activeTab ?: return false
        val safeUrl = BrowserUrlEngine.sanitizeWebUrl(active.url) ?: return false
        val alreadySaved = _uiState.value.bookmarks.any { it.url == safeUrl }
        if (alreadySaved) {
            persistence.deleteBookmarkByUrl(safeUrl)
        } else {
            val entry = BookmarkEntry(
                id = "bm-${nowMs()}-${++idSeq}",
                url = safeUrl,
                title = active.title.trim().ifEmpty { BrowserUrlEngine.displayHost(safeUrl) },
                createdEpochMs = nowMs(),
            )
            persistence.upsertBookmark(entry)
        }
        val refreshed = persistence.loadBookmarks()
        _uiState.update { state ->
            state.copy(
                bookmarks = refreshed,
                statusBanner = if (alreadySaved) "Removed bookmark." else "Bookmarked page.",
            )
        }
        return !alreadySaved
    }

    fun deleteBookmark(url: String) {
        persistence.deleteBookmarkByUrl(url)
        _uiState.update { it.copy(bookmarks = persistence.loadBookmarks()) }
    }

    fun deleteHistoryEntry(id: String) {
        persistence.deleteHistoryEntry(id)
        _uiState.update { it.copy(history = persistence.loadHistory()) }
    }

    fun clearAllBrowsingData(): Long? {
        val state = _uiState.value
        if (state.clearing) return null
        try {
            persistence.clearHistoryAndTabs()
        } catch (_: Exception) {
            _uiState.value = state.copy(statusBanner = "History could not be cleared.", activeSheet = BrowserSheet.NONE)
            return null
        }
        val currentPrivate = state.activeTab?.takeIf { it.isPrivate }
        val active = currentPrivate ?: createFreshTab(isPrivate = false)
        val request = state.allDataClearNonce + 1L
        _uiState.value = BrowserUiState(
            tabs = if (currentPrivate == null) state.privateTabs + active else state.privateTabs,
            activeTabId = active.id,
            omniboxText = active.url,
            bookmarks = state.bookmarks,
            searchEngine = state.searchEngine,
            privateDataClearNonce = state.privateDataClearNonce,
            allDataClearNonce = request,
            clearing = true,
            statusBanner = "History cleared. Clearing site data…",
        )
        return request
    }

    fun finishClearingData(request: Long, success: Boolean) {
        _uiState.update { state ->
            if (!state.clearing || state.allDataClearNonce != request) return@update state
            state.copy(
                clearing = false,
                statusBanner = if (success) "Browsing data cleared." else "History cleared. Some site data may remain.",
            )
        }
    }

    fun setActiveSheet(sheet: BrowserSheet) {
        _uiState.update { state ->
            state.copy(
                activeSheet = sheet,
                librarySearchQuery = if (sheet == BrowserSheet.NONE) "" else state.librarySearchQuery,
                tabSwitcherPrivateFilter = if (sheet == BrowserSheet.TABS) {
                    state.activeTab?.isPrivate == true
                } else {
                    state.tabSwitcherPrivateFilter
                },
            )
        }
    }

    fun setTabSwitcherPrivateFilter(showPrivate: Boolean) {
        _uiState.update { it.copy(tabSwitcherPrivateFilter = showPrivate) }
    }

    fun updateLibrarySearch(query: String) {
        _uiState.update { it.copy(librarySearchQuery = query) }
    }

    fun setSearchEngine(engine: BrowserSearchEngine) {
        _uiState.update { it.copy(searchEngine = engine, statusBanner = "Search engine: ${engine.label}") }
    }

    fun openFindInPage() {
        _uiState.update { state ->
            state.copy(
                activeSheet = BrowserSheet.NONE,
                findState = FindInPageState(active = true, query = ""),
            )
        }
    }

    fun updateFindQuery(query: String) {
        _uiState.update { state ->
            state.copy(findState = state.findState.copy(active = true, query = query))
        }
        dispatchActiveCommand(BrowserNavAction.FindInPage(query))
    }

    fun findNext(forward: Boolean) {
        dispatchActiveCommand(BrowserNavAction.FindNext(forward))
    }

    fun onFindMatchesUpdated(activeOrdinal: Int, totalMatches: Int) {
        _uiState.update { state ->
            state.copy(
                findState = state.findState.copy(
                    activeMatchOrdinal = activeOrdinal,
                    numberOfMatches = totalMatches,
                ),
            )
        }
    }

    fun closeFindInPage() {
        _uiState.update { it.copy(findState = FindInPageState()) }
        dispatchActiveCommand(BrowserNavAction.ClearFind)
    }

    fun dismissStatusBanner() {
        _uiState.update { it.copy(statusBanner = null) }
    }

    fun reviewedPage(expected: BrowserTab?): BrowserTab? =
        _uiState.value.activeTab?.takeIf { it === expected && it.shareable }

    fun buildAskAlphaPromptForActivePage(expected: BrowserTab? = _uiState.value.activeTab): String? {
        val active = reviewedPage(expected)?.takeIf { it.canAskAlpha } ?: return null
        return BrowserUrlEngine.buildAskAlphaPrompt(active.title, active.url)
    }

    suspend fun askAlphaAboutActivePage(expected: BrowserTab? = _uiState.value.activeTab): Boolean {
        val page = _uiState.value
        if (page.activeSheet != BrowserSheet.NONE || page.clearing || page.isEditingOmnibox) return false
        val prompt = buildAskAlphaPromptForActivePage(expected) ?: return false
        val owner = ownerSession.value
        val request = currentCoroutineContext()
        fun current() = request.isActive && _uiState.value === page && ownerSession.value === owner
        val unused = AtomicBoolean(true)
        val opened = try {
            owner != null && askAlphaDispatcher?.openPageDraft {
                if (unused.compareAndSet(true, false) && current()) prompt else null
            } == true
        } catch (e: CancellationException) {
            throw e
        } catch (_: RuntimeException) {
            false
        } finally {
            unused.set(false)
        }
        if (!opened && current()) {
            _uiState.update {
                if (it === page) it.copy(statusBanner = "Ask Alpha overlay is not available right now.") else it
            }
        }
        return opened
    }

    private fun dispatchActiveCommand(action: BrowserNavAction) {
        val activeId = _uiState.value.activeTab?.id ?: return
        val cmd = BrowserNavCommand(nextCommandSeq(), action)
        _uiState.update { state ->
            state.copy(
                tabs = state.tabs.map { tab ->
                    if (tab.id == activeId) tab.copy(lastCommand = cmd) else tab
                },
            )
        }
    }

    private fun persistNormalTabs() {
        if (_uiState.value.clearing) return
        val normal = _uiState.value.tabs
            .filterNot { it.isPrivate }
            .mapIndexed { index, tab ->
                PersistedTabEntry(
                    id = tab.id,
                    url = tab.url,
                    title = tab.title,
                    isDesktopMode = tab.isDesktopMode,
                    position = index,
                    updatedEpochMs = tab.updatedEpochMs,
                )
            }
        persistence.replaceTabs(normal)
    }

    private fun createFreshTab(isPrivate: Boolean): BrowserTab {
        val stamp = nowMs()
        return BrowserTab(
            id = "tab-${java.util.UUID.randomUUID()}",
            title = if (isPrivate) "Private Tab" else "New Tab",
            isPrivate = isPrivate,
            updatedEpochMs = stamp,
        )
    }

    private fun nextCommandSeq(): Long = ++commandSeq
}

data class SanitizedPageText(
    val text: String,
    val truncated: Boolean,
    val sensitiveWithheld: Boolean,
)

object BrowserPageTextSanitizer {
    const val MAX_TEXT_CHARS = AlphaContextContract.MAX_BROWSER_PAGE_TEXT_CHARS

    private val SECRET_PATTERN = Regex(
        """(?:api[\s_-]*key|access[\s_-]*token|refresh[\s_-]*token|bearer[\s_-]*token|client[\s_-]*secret|secret[\s_-]*key|private[\s_-]*key|seed[\s_-]*phrase|recovery[\s_-]*(?:code|key|phrase)s?|backup[\s_-]*codes?|one[\s-]*time[\s-]*(?:password|code)|verification[\s-]*code|security[\s-]*code|password|passcode)\s*(?:is\s*)?[:=]\s*\S|-----BEGIN [A-Z ]*PRIVATE KEY-----|\b(?:sk|rk|pk)_(?:live|test)_[A-Za-z0-9]{12,}|\b(?:ghp|gho|ghs|ghu|github_pat)_[A-Za-z0-9_]{20,}|\bxox[abprs]-[A-Za-z0-9-]{10,}|\bAKIA[0-9A-Z]{16}\b|\beyJ[A-Za-z0-9_-]{10,}\.eyJ[A-Za-z0-9_-]{10,}\.""",
        RegexOption.IGNORE_CASE,
    )
    private val OTP_DIGITS_PATTERN = Regex("""(?<![\d:/-])(?<!\d[.,])\d{6,8}(?![\d:/-])(?![.,]\d)""")

    fun sanitize(rawText: String, truncatedByExtractor: Boolean = false): SanitizedPageText {
        val (cleaned, cutFirst) = AlphaContextContract.sanitizeMultilineText(rawText, MAX_TEXT_CHARS)
        if (cleaned.isEmpty()) {
            return SanitizedPageText(
                text = "",
                truncated = false,
                sensitiveWithheld = false,
            )
        }
        if (SECRET_PATTERN.containsMatchIn(cleaned)) {
            return SanitizedPageText(
                text = "",
                truncated = false,
                sensitiveWithheld = true,
            )
        }
        val redacted = OTP_DIGITS_PATTERN.replace(cleaned, "[number]")
        val (bounded, cutSecond) = AlphaContextContract.sanitizeMultilineText(redacted, MAX_TEXT_CHARS)
        return SanitizedPageText(
            text = bounded,
            truncated = truncatedByExtractor || cutFirst || cutSecond,
            sensitiveWithheld = false,
        )
    }
}

object BrowserContextBuilder {
    fun fromState(state: BrowserUiState, browserPageShared: Boolean): ForegroundContextSnapshot {
        val active = state.activeTab
        if (active == null || active.isPrivate) {
            return ForegroundContextSnapshot(
                view = "browser",
                route = "/browser/private",
                screen = "private-tab",
                summary = "Private browsing active",
                sensitive = true,
                metadata = mapOf(
                    "private" to "true",
                    "tabCount" to state.tabs.size.toString(),
                ),
                browserPage = null,
            )
        }
        val canonicalUrl = AlphaContextContract.canonicalHttpUrl(active.url)
        val publishedUrl = AlphaContextContract.publishableHttpUrl(active.url)
        val isSensitivePage = active.pageTextSensitive ||
            (canonicalUrl != null && BrowserUrlEngine.isSensitivePageUrl(canonicalUrl))
        if (isSensitivePage) {
            return ForegroundContextSnapshot(
                view = "browser",
                route = "/browser/sensitive",
                screen = "sensitive-page",
                summary = "Protected page",
                sensitive = true,
                metadata = mapOf(
                    "tabCount" to state.tabs.size.toString(),
                ),
                browserPage = null,
            )
        }
        val host = active.displayHost
        val summary = when {
            active.isBlank -> "New tab"
            active.title.isNotBlank() && host.isNotBlank() -> "${active.title} ($host)"
            host.isNotBlank() -> host
            else -> "Browser"
        }
        val browserPage = if (browserPageShared && !active.isBlank && publishedUrl != null && state.activeSheet == BrowserSheet.NONE) {
            BrowserPageContext(
                tabId = active.id,
                revision = active.pageTextRevision.coerceAtLeast(1L).toString(),
                url = publishedUrl,
                title = active.title.ifBlank { host },
                text = active.pageText,
                truncated = active.pageTextTruncated,
                capturedAtMs = active.pageTextCapturedAtMs.takeIf { it > 0L } ?: active.updatedEpochMs,
            )
        } else {
            null
        }
        return ForegroundContextSnapshot(
            view = "browser",
            route = if (active.isBlank) "/browser/new-tab" else "/browser/tab/${active.id}",
            screen = when (state.activeSheet) {
                BrowserSheet.TABS -> "tab-switcher"
                BrowserSheet.BOOKMARKS -> "bookmarks"
                BrowserSheet.HISTORY -> "history"
                else -> if (active.isBlank) "new-tab" else "page"
            },
            focusedEntityId = active.id,
            summary = summary,
            sensitive = false,
            metadata = buildMap {
                put("tabCount", state.tabs.size.toString())
                put("secure", active.isSecure.toString())
                put("desktopMode", active.isDesktopMode.toString())
                if (host.isNotBlank()) put("host", host)
                if (publishedUrl != null) put("url", publishedUrl.take(96))
            },
            browserPage = browserPage,
        )
    }
}

object BrowserAgentOpenHandler {
    fun apply(store: BrowserStore, verified: VerifiedAgentOpen): Boolean {
        val target = verified.parseTarget()
        if (target == null || !AlphaAgentOpenRouter.hostMatchesView(target.host, "browser")) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        val segment = target.firstSegment()?.lowercase(Locale.ROOT)
        val rawUrl = target.queryOrPayload("url", "href")
        val rawQuery = target.queryOrPayload("q", "query", "search")

        when (segment) {
            "new" -> {
                if (store.openNewTab(isPrivate = false) == null) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                    return false
                }
                verified.reply(true, """{"view":"browser","action":"new"}""", null)
                return true
            }
            "private", "incognito" -> {
                if (store.openNewTab(isPrivate = true) == null) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                    return false
                }
                verified.reply(true, """{"view":"browser","action":"private"}""", null)
                return true
            }
            "tabs" -> {
                store.setActiveSheet(BrowserSheet.TABS)
                verified.reply(true, """{"view":"browser","sheet":"tabs"}""", null)
                return true
            }
            "bookmarks" -> {
                store.setActiveSheet(BrowserSheet.BOOKMARKS)
                verified.reply(true, """{"view":"browser","sheet":"bookmarks"}""", null)
                return true
            }
            "history" -> {
                store.setActiveSheet(BrowserSheet.HISTORY)
                verified.reply(true, """{"view":"browser","sheet":"history"}""", null)
                return true
            }
            "back", "forward", "reload", "refresh" -> {
                val active = store.uiState.value.activeTab
                if (active == null || active.isPrivate) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                    return false
                }
                if (active.isBlank) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                    return false
                }
                if ((segment == "back" && !active.canGoBack) || (segment == "forward" && !active.canGoForward)) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                    return false
                }
                store.setActiveSheet(BrowserSheet.NONE)
                val canonicalAction = when (segment) {
                    "back" -> {
                        store.goBack()
                        "back"
                    }
                    "forward" -> {
                        store.goForward()
                        "forward"
                    }
                    else -> {
                        store.reloadActiveTab()
                        "reload"
                    }
                }
                verified.reply(true, """{"view":"browser","action":"$canonicalAction","dispatched":true}""", null)
                return true
            }
            "open", "go", null -> {
                if (!rawUrl.isNullOrBlank()) {
                    val ok = store.openUrlInNewTab(rawUrl, isPrivate = false) != null
                    if (ok) {
                        val safe = BrowserUrlEngine.sanitizeWebUrl(rawUrl).orEmpty()
                        verified.reply(true, """{"view":"browser","url":"${BinderJsonCodec.escape(safe)}"}""", null)
                    } else {
                        verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                    }
                    return ok
                }
                if (!rawQuery.isNullOrBlank()) {
                    val ok = store.openNewTab(isPrivate = false) != null && store.submitOmnibox(rawQuery)
                    if (ok) {
                        verified.reply(true, """{"view":"browser","query":"${BinderJsonCodec.escape(rawQuery)}"}""", null)
                    } else {
                        verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                    }
                    return ok
                }
                verified.reply(true, """{"view":"browser"}""", null)
                return true
            }
            "search" -> {
                if (rawQuery.isNullOrBlank()) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                    return false
                }
                val ok = store.openNewTab(isPrivate = false) != null && store.submitOmnibox(rawQuery)
                if (ok) {
                    verified.reply(true, """{"view":"browser","query":"${BinderJsonCodec.escape(rawQuery)}"}""", null)
                } else {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                }
                return ok
            }
            else -> {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                return false
            }
        }
    }
}

package ai.alphacompute.nativeapp.browser

import ai.alphacompute.nativeapp.common.ipc.AgentOpenTarget
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaContextContract
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.BrowserPageContext
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

sealed interface BrowserNavAction {
    class AgentSearch internal constructor(val owner: ResidentSession, val siteQuery: String? = null)
    data class LoadUrl(val url: String, val search: AgentSearch? = null) : BrowserNavAction
    data object GoBack : BrowserNavAction
    data object GoForward : BrowserNavAction
    data object Reload : BrowserNavAction
    data object Stop : BrowserNavAction
    data object FindInPage : BrowserNavAction
    data class FindNext(val forward: Boolean) : BrowserNavAction
    data object ClearFind : BrowserNavAction
}

data class BrowserNavCommand(
    val seq: Long,
    val action: BrowserNavAction,
)

class BrowserLoad internal constructor(val tabId: String, val generation: Long, val requestedUrl: String) {
    fun matches(tab: BrowserTab): Boolean = tab.id == tabId && tab.navigationGeneration == generation
}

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
    val httpStatus: Int = 0,
    val errorMessage: String? = null,
    val lastCommand: BrowserNavCommand? = null,
    val updatedEpochMs: Long = 0L,
    val pageText: String = "",
    val pageTextTruncated: Boolean = false,
    val pageTextCapturedAtMs: Long = 0L,
    val pageTextRevision: Long = 0L,
    val pageTextSensitive: Boolean = false,
    val homeQuery: String = "",
    val committed: Boolean = false,
    val navigationGeneration: Long = 0L,
    internal val pendingSearch: BrowserNavAction.AgentSearch? = null,
    internal val failedLoadGeneration: Long? = null,
    internal val requestGeneration: Long = navigationGeneration,
    internal val ownerScope: String? = null,
    /** The committed page the WebView still shows until the issued navigation starts another document. */
    internal val shown: BrowserTab? = null,
) {
    val isBlank: Boolean
        get() = url.isBlank()

    internal val hasUnfinishedSearch: Boolean
        get() = pendingSearch != null || (!committed && (lastCommand?.action as? BrowserNavAction.LoadUrl)?.search != null)

    val stopped: Boolean
        get() = lastCommand?.action == BrowserNavAction.Stop

    internal fun issue(command: BrowserNavCommand, ownerScope: String? = this.ownerScope): BrowserTab = when (command.action) {
        BrowserNavAction.FindInPage, BrowserNavAction.ClearFind, is BrowserNavAction.FindNext -> copy(lastCommand = command)
        else -> copy(
            lastCommand = command,
            navigationGeneration = navigationGeneration + 1L,
            requestGeneration = navigationGeneration + 1L,
            ownerScope = if (isPrivate) null else ownerScope,
            shown = if (committed) this else shown,
            committed = false,
            isSecure = false,
            httpStatus = 0,
            isLoading = command.action != BrowserNavAction.Stop,
            progress = if (command.action == BrowserNavAction.Stop) 0 else 10,
            errorMessage = null,
            failedLoadGeneration = null,
            pageText = "",
            pageTextTruncated = false,
            pageTextCapturedAtMs = 0L,
            pageTextSensitive = false,
        )
    }

    // spec/app/browser/address.md, "Story: Go where I typed"
    internal val canEditFailedAddress: Boolean
        get() = failedLoadGeneration != null && failedLoadGeneration + 1L == navigationGeneration &&
            !isPrivate && !isLoading && !committed && !stopped && !errorMessage.isNullOrBlank() &&
            !pageTextSensitive && !hasUnfinishedSearch && BrowserUrlEngine.isEligibleForPageTextExtraction(url) &&
            !BrowserPageTextSanitizer.sensitiveDraft(url)

    val shareable: Boolean
        get() = committed && !isLoading && !isBlank && errorMessage == null

    val canAskAlpha: Boolean
        get() = shareable && isSecure && !isPrivate && !pageTextSensitive &&
            pageTextCapturedAtMs > 0 && pageTextRevision > 0 &&
            BrowserUrlEngine.isEligibleForPageTextExtraction(url) && publishedTitle != null

    internal val canReviewForChat: Boolean
        get() = if (!isPrivate) canAskAlpha else shareable && isSecure && !pageTextSensitive &&
            BrowserUrlEngine.isEligibleForPageTextExtraction(url) && publishedTitle != null

    val publishedTitle: String?
        get() = BrowserUrlEngine.publishableTitle(title, url)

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

enum class BrowserHistoryRange(val label: String, private val minutes: Long?) {
    FIFTEEN_MINUTES("Last 15 minutes", 15),
    HOUR("Last hour", 60),
    DAY("Last day", 24L * 60),
    WEEK("Last week", 7L * 24 * 60),
    YEAR("Last year", 365L * 24 * 60),
    ALL("All time", null);

    fun window(now: Long): LongRange? = minutes?.let { (now - it * 60_000L).coerceAtLeast(0L)..now }
}

internal class HistoryReview(val range: BrowserHistoryRange, val count: Int)

private const val FIND_NEEDS_PAGE = "Load a page before using Find in page."

data class FindInPageState(
    val active: Boolean = false,
    val query: String = "",
    val activeMatchOrdinal: Int = 0,
    val numberOfMatches: Int = 0,
    val searching: Boolean = false,
    val resultSequence: Long? = null,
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
    val librarySection: BrowserSheet = BrowserSheet.BOOKMARKS,
    val libraryStatus: BrowserLibraryStatus = BrowserLibraryStatus.READY,
    val searchEngine: BrowserSearchEngine = BrowserSearchEngine.GOOGLE,
    val findState: FindInPageState = FindInPageState(),
    val statusBanner: String? = null,
    val privateDataClearNonce: Long = 0L,
    val allDataClearNonce: Long = 0L,
    val clearing: Boolean = false,
) {
    val activeTab: BrowserTab?
        get() = tabs.firstOrNull { it.id == activeTabId } ?: tabs.firstOrNull()

    val canStepFind: Boolean
        get() = findState.active && findState.query.isNotBlank() && findState.numberOfMatches > 1 &&
            findState.activeMatchOrdinal in 1..findState.numberOfMatches &&
            findState.resultSequence != null && findState.resultSequence == activeTab?.lastCommand?.seq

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

internal class BrowserRecreation(
    val owner: ResidentSession?,
    val selected: PersistedTabEntry?,
    val address: String?,
    val homeQuery: String,
)

class BrowserStore(
    private val transport: AlphaAgentTransport,
    private val persistence: BrowserPersistence = InMemoryBrowserPersistence(),
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val askAlphaDispatcher: BrowserAskAlphaDispatcher? = null,
    private val privateBrowsingSupported: Boolean = true,
    private val maxPopupTabs: Int = MAX_POPUP_TABS,
) {
    companion object {
        // spec/app/browser/index.md, "A tab a page opens is as private as the page, is shown, and is closed again when eight are open or the tabs are not settled"
        const val MAX_POPUP_TABS = 8
    }
    private val ownerSession = transport.ownerSession
    private var draftOwner = ownerSession.value
    private val _uiState: MutableStateFlow<BrowserUiState>
    val uiState: StateFlow<BrowserUiState>

    private var commandSeq = 1L
    private var searchReview: Any? = null
    private var savedTabs: List<PersistedTabEntry>? = null
    private var damagedBookmarks: List<BookmarkEntry>? = null
    private var libraryRead: BrowserUiState? = null
    private class HistorySelection(
        val review: HistoryReview,
        val ids: Set<String>,
        val owner: ResidentSession?,
    )
    private var historySelection: HistorySelection? = null

    init {
        val library = BrowserLibraryRead.load(persistence::loadBookmarks, persistence::loadHistory)
        if (library.status == BrowserLibraryStatus.DAMAGED) damagedBookmarks = library.bookmarks
        savedTabs = try {
            persistence.loadTabs()
        } catch (_: Exception) {
            null
        }
        val restoredTabs = savedTabs.orEmpty().mapNotNull { entry ->
            if (BrowserUrlEngine.isAlphaAppLinkCallback(entry.url)) {
                return@mapNotNull BrowserTab(id = entry.id, updatedEpochMs = entry.updatedEpochMs)
            }
            val safeUrl = if (entry.url.isBlank()) "" else BrowserUrlEngine.sanitizeWebUrl(entry.url) ?: return@mapNotNull null
            BrowserTab(
                id = entry.id,
                url = safeUrl,
                title = entry.title.ifBlank { if (safeUrl.isBlank()) "New Tab" else BrowserUrlEngine.displayHost(safeUrl) },
                isPrivate = false,
                isDesktopMode = entry.isDesktopMode,
                isLoading = safeUrl.isNotBlank(),
                lastCommand = if (safeUrl.isNotBlank()) BrowserNavCommand(nextCommandSeq(), BrowserNavAction.LoadUrl(safeUrl)) else null,
                updatedEpochMs = entry.updatedEpochMs,
                ownerScope = entry.ownerScope,
            )
        }
        val initialTabs = restoredTabs.filter { it.id.isNotBlank() }.distinctBy { it.id }.ifEmpty {
            listOf(createFreshTab(isPrivate = false))
        }
        val selected = savedTabs?.singleOrNull { it.selected }?.id
        val active = initialTabs.firstOrNull { it.id == selected } ?: initialTabs.first()
        _uiState = MutableStateFlow(
            BrowserUiState(
                tabs = initialTabs,
                activeTabId = active.id,
                omniboxText = active.url,
                bookmarks = if (library.status == BrowserLibraryStatus.READY) library.bookmarks else emptyList(),
                history = library.history,
                libraryStatus = library.status,
                statusBanner = if (savedTabs == null) "Reopen Browser to try restoring saved tabs." else null,
            ),
        )
        uiState = _uiState.asStateFlow()
        if (savedTabs?.any { BrowserUrlEngine.isAlphaAppLinkCallback(it.url) } == true) persistNormalTabs()
    }

    private fun rememberDraftOwner() {
        val state = _uiState.value
        if (draftOwner == null || (!state.isEditingOmnibox && state.tabs.none { it.homeQuery.isNotEmpty() })) {
            draftOwner = ownerSession.value
        }
    }

    // spec/app/browser/index.md, "Story: Open, pick and close tabs"
    internal fun ownerChanged() {
        val before = draftOwner
        val next = ownerSession.value
        if (before != null && next != null && before.ownerScope != next.ownerScope) {
            _uiState.update { state ->
                state.copy(
                    tabs = state.tabs.map { if (it.homeQuery.isEmpty()) it else it.copy(homeQuery = "") },
                    isEditingOmnibox = false,
                    omniboxText = state.activeTab?.url.orEmpty(),
                )
            }
        }
        rememberDraftOwner()
        revokeStaleSearches()
    }

    internal fun forRecreation(): BrowserRecreation? {
        val state = _uiState.value
        val tab = state.activeTab ?: return null
        val saved = savedTabs ?: return null
        if (saved.isEmpty() && !state.isEditingOmnibox && tab.homeQuery.isEmpty()) return null
        val owner = ownerSession.value
        if ((draftOwner != null && draftOwner !== owner) || state.clearing || tab.isPrivate ||
            tab.pageTextSensitive || tab.hasUnfinishedSearch ||
            (!tab.isBlank && BrowserUrlEngine.isSensitivePageUrl(tab.url))
        ) return null
        val selected = saved.singleOrNull { it.id == tab.id }
        if (selected == null) {
            if (saved.isNotEmpty() || !tab.isBlank || state.tabs.size != 1) return null
        } else if (selected.url != tab.url || selected.updatedEpochMs != tab.updatedEpochMs ||
            selected.isDesktopMode != tab.isDesktopMode
        ) return null

        fun eligible(input: String) = input.length <= BrowserUrlEngine.MAX_INPUT_LENGTH &&
            !BrowserPageTextSanitizer.sensitiveDraft(input) &&
            ("://" !in input || !BrowserUrlEngine.isSensitivePageUrl(input.trim()))

        val address = state.omniboxText.takeIf { state.isEditingOmnibox && eligible(it) }
        val query = tab.homeQuery.takeIf { tab.isBlank && eligible(it) }.orEmpty()
        return BrowserRecreation(owner, selected, address, query)
    }

    internal fun enter(recreated: Boolean, previous: BrowserRecreation?, launch: () -> Unit) {
        if (!recreated) return launch()
        if (previous == null || previous.owner !== ownerSession.value) return
        val saved = savedTabs ?: return
        val state = _uiState.value
        val selected = previous.selected
        val tab = (if (selected == null) {
            if (saved.isNotEmpty()) return
            state.tabs.singleOrNull { it.isBlank }
        } else {
            if (saved.singleOrNull { it.id == selected.id } != selected) return
            state.tabs.singleOrNull { it.id == selected.id && it.url == selected.url }
        }) ?: return
        _uiState.value = state.copy(
            tabs = state.tabs.map { if (it === tab && it.isBlank) it.copy(homeQuery = previous.homeQuery) else it },
            activeTabId = tab.id,
            isEditingOmnibox = previous.address != null,
            omniboxText = previous.address ?: tab.url,
        )
    }

    internal fun editAddress(tabId: String, value: String) {
        val state = _uiState.value
        if (state.activeTabId == tabId && state.isEditingOmnibox) updateOmniboxText(value)
    }

    internal fun submitAddress(tabId: String, homeQuery: String?): Boolean {
        val state = _uiState.value
        val tab = state.activeTab ?: return false
        if (tab.id != tabId || state.activeSheet != BrowserSheet.NONE || state.findState.active) return false
        if (homeQuery == null) return state.isEditingOmnibox && submitOmnibox()
        return !state.isEditingOmnibox && tab.isBlank && tab.homeQuery == homeQuery && submitOmnibox(homeQuery)
    }

    internal fun updateHomeQuery(tabId: String, query: String) {
        replaceHomeQuery(tabId, query)
    }

    internal fun replaceHomeQueryOnScreen(before: BrowserUiState, query: String): BrowserUiState? =
        replaceHomeQuery(before.activeTabId, query, before)

    private fun replaceHomeQuery(tabId: String, query: String, expected: BrowserUiState? = null): BrowserUiState? {
        while (true) {
            val before = _uiState.value
            val tab = before.activeTab ?: return null
            if (tab.id != tabId || !tab.isBlank) return null
            if (expected != null && (before !== expected || tab.isPrivate || before.activeSheet != BrowserSheet.NONE ||
                    before.isEditingOmnibox || before.findState.active || before.clearing ||
                    BrowserPageTextSanitizer.sensitiveDraft(query))
            ) return null
            if (tab.homeQuery == query) return before
            if (tab.homeQuery.isEmpty()) rememberDraftOwner()
            val after = before.copy(tabs = before.tabs.map { if (it === tab) it.copy(homeQuery = query) else it })
            if (_uiState.compareAndSet(before, after)) return after
        }
    }

    fun updateOmniboxText(text: String) {
        _uiState.update { it.copy(omniboxText = text, statusBanner = null) }
    }

    fun setEditingOmnibox(editing: Boolean) {
        if (editing) rememberDraftOwner()
        _uiState.update { state ->
            val activeUrl = state.activeTab?.url.orEmpty()
            state.copy(
                isEditingOmnibox = editing,
                omniboxText = if (editing) state.omniboxText.ifEmpty { activeUrl } else activeUrl,
            )
        }
    }

    fun submitOmnibox(rawInput: String = _uiState.value.omniboxText): Boolean {
        if (revokeStaleSearches()) return false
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

    fun navigateActiveTab(rawUrl: String): Boolean = navigateActiveTab(rawUrl, null)

    internal fun matchesLiveOwner(owner: ResidentSession?): Boolean =
        owner != null && owner === ownerSession.value

    internal suspend fun awaitSearchOwner(matches: (ResidentSession) -> Boolean): ResidentSession? =
        withTimeoutOrNull(2_500L) { ownerSession.first { it != null } }
            ?.takeIf { matches(it) && it === ownerSession.value }

    internal fun searchFromAgent(query: String, site: String?, owner: ResidentSession?): Boolean {
        if (owner == null || owner !== ownerSession.value) return false
        val words = query.trim()
        if (words.isEmpty() || words.length > 512 || words.any { it.isISOControl() }) return false
        val target = BrowserUrlEngine.sanitizeWebUrl(site ?: _uiState.value.searchEngine.buildSearchUrl(words)) ?: return false
        if (site != null && (!BrowserUrlEngine.isSecureUrl(target) || BrowserUrlEngine.isSensitivePageUrl(target))) return false
        if (openNewTab(isPrivate = false) == null) return false
        return navigateActiveTab(target, BrowserNavAction.AgentSearch(owner, words.takeIf { site != null }))
    }

    /** Retire the WebView identity as well as the URL so an old redirect cannot revive the search.
     * Returns true if the active tab was replaced. Committed visits remain device history. */
    internal fun revokeStaleSearches(): Boolean {
        val owner = ownerSession.value
        val state = _uiState.value
        fun stale(tab: BrowserTab) = tab.pendingSearch?.let { it.owner !== owner } == true
        if (state.tabs.none(::stale)) return false
        val tabs = state.tabs.map { if (stale(it)) createFreshTab(isPrivate = false) else it }
        val active = tabs[state.tabs.indexOfFirst { it.id == state.activeTabId }.coerceAtLeast(0)]
        val replaced = active.id != state.activeTabId
        _uiState.value = if (replaced) state.copy(
            tabs = tabs,
            activeTabId = active.id,
            omniboxText = "",
            isEditingOmnibox = false,
            findState = FindInPageState(),
            statusBanner = "Search cancelled.",
        ) else state.copy(tabs = tabs)
        persistNormalTabs()
        return replaced
    }

    internal fun isCurrentSearch(tabId: String, seq: Long): Boolean {
        val state = _uiState.value
        val tab = state.activeTab ?: return false
        val command = tab.lastCommand ?: return false
        val search = (command.action as? BrowserNavAction.LoadUrl)?.search ?: return false
        return !state.clearing && !tab.isPrivate && tab.id == tabId && command.seq == seq &&
            search.owner === ownerSession.value
    }

    internal fun completeSiteSearch(
        tabId: String,
        seq: Long,
        form: String?,
        field: String?,
        reviewRedirect: (String, String, String, () -> Unit) -> Unit = { _, _, _, _ -> },
    ) {
        if (!isCurrentSearch(tabId, seq)) return
        val tab = _uiState.value.activeTab ?: return
        val action = tab.lastCommand?.action as? BrowserNavAction.LoadUrl ?: return
        val request = action.search ?: return
        val query = request.siteQuery ?: return
        fun origin(raw: String?): String? {
            val url = BrowserUrlEngine.sanitizeWebUrl(raw) ?: return null
            if (!BrowserUrlEngine.isEligibleForPageTextExtraction(url)) return null
            val parsed = java.net.URI(url)
            val port = BrowserUrlEngine.portOf(parsed).let { if (it in setOf(-1, 443)) "" else ":$it" }
            return BrowserUrlEngine.hostOf(parsed).lowercase(java.util.Locale.ROOT) + port
        }
        fun sameCanonicalSite(requestedOrigin: String, actualOrigin: String): Boolean {
            if (requestedOrigin == actualOrigin) return true
            fun splitOrigin(origin: String): Pair<String, String>? {
                if (origin.startsWith("[")) return null
                val colon = origin.lastIndexOf(':')
                val host = if (colon >= 0) origin.substring(0, colon) else origin
                val port = if (colon >= 0) origin.substring(colon) else ""
                if ('.' !in host || host.all { it.isDigit() || it == '.' }) return null
                return host to port
            }
            val (reqHost, reqPort) = splitOrigin(requestedOrigin) ?: return false
            val (actHost, actPort) = splitOrigin(actualOrigin) ?: return false
            if (reqPort != actPort) return false
            val apex = when {
                actHost == "www.$reqHost" -> reqHost
                reqHost == "www.$actHost" -> actHost
                else -> return false
            }
            return '.' in apex.trimEnd('.') && !apex.startsWith("www.")
        }
        val requested = origin(action.url) ?: return
        val shown = origin(tab.url) ?: return
        if (!tab.isSecure || !tab.committed || tab.isLoading || tab.pageTextSensitive || tab.errorMessage != null) return

        val engine = _uiState.value.searchEngine
        val fallback = form == null && field == null && sameCanonicalSite(requested, shown)
        val words = if (fallback) "$query $requested" else query
        val destination = when {
            fallback -> engine.buildSearchUrl(words)
            form != null && origin(form) == shown && field in setOf("q", "search", "query") &&
                '?' !in form && '#' !in form -> "$form?$field=${java.net.URLEncoder.encode(words, "UTF-8")}"
            else -> {
                _uiState.update { it.copy(statusBanner = "Check the site and use its search field to continue.") }
                return
            }
        }
        val recipient = if (fallback) java.net.URI(engine.queryUrlPrefix).host else shown
        val review = Any()
        searchReview = review
        fun search() {
            if (searchReview !== review) return
            searchReview = null
            val state = _uiState.value
            val current = state.activeTab ?: return
            if ((!fallback || state.searchEngine == engine) &&
                isCurrentSearch(tabId, seq) && current.navigationGeneration == tab.navigationGeneration &&
                current.url == tab.url && current.isSecure && current.committed &&
                !current.isLoading && !current.pageTextSensitive && current.errorMessage == null
            ) navigateActiveTab(destination, BrowserNavAction.AgentSearch(request.owner))
        }
        if (sameCanonicalSite(requested, recipient)) search()
        else if (isCurrentSearch(tabId, seq)) reviewRedirect(requested, recipient, words, ::search)
    }

    private fun navigateActiveTab(rawUrl: String, search: BrowserNavAction.AgentSearch?): Boolean {
        revokeStaleSearches()
        if (search != null && search.owner !== ownerSession.value) return false
        if (_uiState.value.clearing && _uiState.value.activeTab?.isPrivate != true) return false
        val safeUrl = BrowserUrlEngine.sanitizeWebUrl(rawUrl)
        if (safeUrl == null) {
            _uiState.update { it.copy(statusBanner = "Blocked unsafe URL.") }
            return false
        }
        val activeId = _uiState.value.activeTab?.id ?: openNewTab(isPrivate = false) ?: return false
        val cmd = BrowserNavCommand(nextCommandSeq(), BrowserNavAction.LoadUrl(safeUrl, search))
        val stamp = nowMs()
        val tabOwner = search?.owner?.ownerScope ?: ownerSession.value?.ownerScope
        _uiState.update { state ->
            state.copy(
                tabs = state.tabs.map { tab ->
                    if (tab.id == activeId) {
                        tab.issue(cmd, tabOwner).copy(
                            pendingSearch = search?.takeIf { it.siteQuery == null },
                            url = safeUrl,
                            homeQuery = "",
                            title = BrowserUrlEngine.displayHost(safeUrl),
                            updatedEpochMs = stamp,
                        )
                    } else {
                        tab
                    }
                },
                omniboxText = safeUrl,
                findState = FindInPageState(),
                isEditingOmnibox = false,
                activeSheet = BrowserSheet.NONE,
                statusBanner = null,
            )
        }
        persistNormalTabs()
        return true
    }

    // spec/app/browser/index.md, "Story: Open, pick and close tabs"
    internal fun openIncomingUrl(rawUrl: String, allowCurrentPage: Boolean): Boolean {
        val state = uiState.value
        val tab = state.activeTab
        val reusable = tab != null && !tab.isPrivate && (tab.isBlank || allowCurrentPage) &&
            state.activeSheet == BrowserSheet.NONE && !state.isEditingOmnibox && !state.findState.active &&
            tab.homeQuery.isEmpty() && !tab.hasUnfinishedSearch
        return if (reusable) navigateActiveTab(rawUrl) else openUrlInNewTab(rawUrl) != null
    }

    fun openUrlInNewTab(rawUrl: String, isPrivate: Boolean = false): String? {
        val safeUrl = BrowserUrlEngine.sanitizeWebUrl(rawUrl) ?: return null
        val tabId = openNewTab(isPrivate = isPrivate) ?: return null
        navigateActiveTab(safeUrl)
        return tabId
    }

    fun openNewTab(isPrivate: Boolean = false, editAddress: Boolean = false): String? {
        if (!isPrivate && _uiState.value.clearing) return null
        if (isPrivate && !privateBrowsingSupported) {
            _uiState.update { it.copy(statusBanner = "Update Android System WebView to use private tabs.") }
            return null
        }
        searchReview = null
        if (editAddress) rememberDraftOwner()
        val tab = createFreshTab(isPrivate = isPrivate)
        _uiState.update { state ->
            state.copy(
                tabs = state.tabs + tab,
                activeTabId = tab.id,
                omniboxText = "",
                isEditingOmnibox = editAddress,
                activeSheet = BrowserSheet.NONE,
                tabSwitcherPrivateFilter = isPrivate,
                findState = FindInPageState(),
                statusBanner = null,
            )
        }
        persistNormalTabs()
        return tab.id
    }

    // spec/app/browser/index.md, "A tab a page opens is as private as the page, is shown, and is closed again when eight are open or the tabs are not settled"
    fun openPopupTab(openerTabId: String): BrowserTab? {
        val stateBefore = _uiState.value
        val opener = stateBefore.tabs.firstOrNull { it.id == openerTabId } ?: return null
        if (!opener.isPrivate && stateBefore.clearing) return null
        if (stateBefore.tabs.size >= maxPopupTabs) {
            _uiState.update { it.copy(statusBanner = "Close a tab to open this link in a new tab.") }
            return null
        }
        if (opener.isPrivate && !privateBrowsingSupported) return null
        searchReview = null
        val stamp = nowMs()
        val popup = BrowserTab(
            id = "tab-${java.util.UUID.randomUUID()}",
            title = if (opener.isPrivate) "Private Tab" else "New Tab",
            isPrivate = opener.isPrivate,
            isDesktopMode = opener.isDesktopMode,
            isLoading = true,
            progress = 10,
            updatedEpochMs = stamp,
            ownerScope = if (opener.isPrivate) null else opener.ownerScope ?: ownerSession.value?.ownerScope,
        )
        _uiState.update { state ->
            state.copy(
                tabs = state.tabs + popup,
                activeTabId = popup.id,
                omniboxText = "",
                isEditingOmnibox = false,
                activeSheet = BrowserSheet.NONE,
                tabSwitcherPrivateFilter = opener.isPrivate,
                findState = FindInPageState(),
                statusBanner = null,
            )
        }
        persistNormalTabs()
        return popup
    }

    fun onWebRendererGone(tabId: String) {
        onWebNavigationError(tabId, "Browser renderer stopped. Reload or open a new tab.", null)
    }

    fun onWebHttpError(tabId: String, statusCode: Int, load: BrowserLoad? = null) {
        if (statusCode < 400) return
        _uiState.update { state ->
            state.copy(
                tabs = state.tabs.map { tab ->
                    if (tab.id == tabId && (load == null || load.matches(tab))) {
                        tab.copy(httpStatus = statusCode)
                    } else {
                        tab
                    }
                },
            )
        }
    }

    fun showNotice(message: String) {
        if (message.isBlank()) return
        _uiState.update { it.copy(statusBanner = message) }
    }

    internal fun releaseBackgroundPage(tabId: String): BrowserTab? {
        val state = _uiState.value
        if (tabId == state.activeTabId) return null
        val tab = state.tabs.firstOrNull { it.id == tabId } ?: return null
        val next = when {
            tab.hasUnfinishedSearch || BrowserUrlEngine.isAlphaAppLinkCallback(tab.url) ->
                BrowserTab(id = tab.id, isPrivate = tab.isPrivate, navigationGeneration = tab.navigationGeneration + 1)
            tab.isBlank -> tab
            else -> {
                val action = if (tab.stopped || tab.errorMessage != null) BrowserNavAction.Stop else BrowserNavAction.LoadUrl(tab.url)
                tab.issue(BrowserNavCommand(nextCommandSeq(), action)).copy(
                    canGoBack = false,
                    canGoForward = false,
                    errorMessage = tab.errorMessage,
                    requestGeneration = tab.requestGeneration,
                )
            }
        }
        _uiState.value = state.copy(tabs = state.tabs.map { if (it === tab) next else it })
        return next
    }

    fun selectTab(tabId: String) {
        val target = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
        if (target.id != _uiState.value.activeTabId) searchReview = null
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
        if (!target.isPrivate) persistNormalTabs()
    }

    // spec/app/browser/index.md, "Closing a tab closes its native tab, shows another open tab if it was the one shown, and leaves one new tab when it was the last"
    fun closeTab(tabId: String, instead: String? = null) {
        val stateBefore = _uiState.value
        val closing = stateBefore.tabs.firstOrNull { it.id == tabId } ?: return
        val remaining = stateBefore.tabs.filterNot { it.id == tabId }
        val closedLastPrivate = closing.isPrivate && remaining.none { it.isPrivate }
        val nextTabs = remaining.ifEmpty { listOf(createFreshTab(isPrivate = false)) }
        val nextActive = if (stateBefore.activeTabId == tabId) {
            nextTabs.firstOrNull { it.id == instead }
                ?: nextTabs.lastOrNull { it.isPrivate == closing.isPrivate } ?: nextTabs.last()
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

    private fun reloadAction(tab: BrowserTab) =
        if (tab.pendingSearch != null || tab.stopped || tab.errorMessage != null) {
            BrowserNavAction.LoadUrl(tab.url, tab.pendingSearch)
        } else BrowserNavAction.Reload

    fun reloadActiveTab(): Boolean {
        if (revokeStaleSearches()) return false
        val active = _uiState.value.activeTab ?: return false
        if (active.isPrivate || active.isBlank) return false
        dispatchActiveCommand(reloadAction(active))
        return true
    }

    fun stopActiveTab(): Boolean {
        if (revokeStaleSearches()) return false
        val active = _uiState.value.activeTab ?: return false
        if (active.isPrivate || !active.isLoading) return false
        dispatchActiveCommand(BrowserNavAction.Stop)
        return true
    }

    // spec/app/browser/index.md, "A tab gets its native tab when it is the one shown and loads a page, and loses it if Android cannot make one"
    internal fun retryFailedPage(expected: BrowserUiState) {
        if (_uiState.value !== expected || expected.activeTab?.errorMessage == null ||
            expected.isEditingOmnibox || expected.activeSheet != BrowserSheet.NONE || expected.clearing
        ) return
        reloadOrStop()
    }

    fun reloadOrStop() {
        if (revokeStaleSearches()) return
        val active = _uiState.value.activeTab ?: return
        if (active.isLoading) {
            dispatchActiveCommand(BrowserNavAction.Stop)
        } else if (active.url.isNotBlank()) {
            dispatchActiveCommand(reloadAction(active))
        }
    }

    fun toggleDesktopMode() {
        if (revokeStaleSearches()) return
        val active = _uiState.value.activeTab ?: return
        val nextDesktop = !active.isDesktopMode
        val reloadCmd = if (active.url.isNotBlank()) {
            BrowserNavCommand(nextCommandSeq(), reloadAction(active))
        } else {
            active.lastCommand
        }
        val activeOwner = ownerSession.value?.ownerScope
        _uiState.update { state ->
            state.copy(
                tabs = state.tabs.map { tab ->
                    if (tab.id == active.id) {
                        (reloadCmd?.let { tab.issue(it, activeOwner) } ?: tab).copy(isDesktopMode = nextDesktop)
                    } else {
                        tab
                    }
                },
                activeSheet = BrowserSheet.NONE,
                findState = FindInPageState(),
                statusBanner = if (nextDesktop) "Desktop site enabled." else "Mobile site enabled.",
            )
        }
        persistNormalTabs()
    }

    // spec/app/browser/address.md, "Stop ends the load under way, and its late answer is refused"; spec/app/browser/address.md, "A page can go on to another page by itself, through a link or a redirect"
    fun onWebPageStarted(
        tabId: String,
        url: String,
        commandSeq: Long? = null,
        requestedSinceCommand: Boolean = false,
    ): BrowserLoad? {
        revokeStaleSearches()
        val current = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return null
        val follows = current.stopped && requestedSinceCommand && current.lastCommand?.seq == commandSeq
        if ((current.stopped && !follows) || (commandSeq != null && current.isLoading &&
                (current.lastCommand?.seq ?: 0L) != commandSeq)) return null
        val safeUrl = BrowserUrlEngine.sanitizeWebUrl(url) ?: run {
            onWebNavigationError(tabId, "Blocked unsafe page address.")
            return null
        }
        _uiState.update { state ->
            val updated = state.tabs.map { tab ->
                if (tab.id == tabId) {
                    tab.copy(
                        homeQuery = "",
                        url = safeUrl,
                        lastCommand = if (follows) tab.lastCommand?.copy(action = BrowserNavAction.LoadUrl(safeUrl)) else tab.lastCommand,
                        shown = null,
                        isLoading = true,
                        committed = false,
                        navigationGeneration = tab.navigationGeneration + 1L,
                        requestGeneration = if (tab.isLoading) tab.requestGeneration else tab.navigationGeneration + 1L,
                        ownerScope = if (tab.isLoading) tab.ownerScope else if (tab.isPrivate) null else ownerSession.value?.ownerScope,
                        progress = 15,
                        isSecure = false,
                        title = BrowserUrlEngine.displayHost(safeUrl),
                        errorMessage = null,
                        failedLoadGeneration = null,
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
                findState = if (state.activeTabId == tabId) FindInPageState() else state.findState,
            )
        }
        return BrowserLoad(tabId, current.navigationGeneration + 1L, safeUrl)
    }

    fun onWebProgressChanged(tabId: String, progress: Int, load: BrowserLoad? = null) {
        val clamped = progress.coerceIn(0, 100)
        _uiState.update { state ->
            state.copy(
                tabs = state.tabs.map { tab ->
                    if (tab.id == tabId && tab.isLoading && (load == null || load.matches(tab))) {
                        tab.copy(progress = clamped)
                    } else tab
                },
            )
        }
    }

    fun onWebTitleChanged(tabId: String, title: String, load: BrowserLoad? = null) {
        val cleaned = title.trim()
        if (cleaned.isEmpty()) return
        _uiState.update { state ->
            state.copy(
                tabs = state.tabs.map { tab ->
                    if (tab.id == tabId && tab.shareable && (load == null || load.matches(tab))) {
                        tab.copy(title = cleaned)
                    } else tab
                },
            )
        }
        persistNormalTabs()
    }

    fun onWebPageFinished(
        load: BrowserLoad,
        url: String,
        title: String?,
        canGoBack: Boolean,
        canGoForward: Boolean,
        certificateAccepted: Boolean,
    ): Boolean {
        val tabId = load.tabId
        revokeStaleSearches()
        val targetBefore = _uiState.value.tabs.firstOrNull(load::matches) ?: return false
        if (!targetBefore.isLoading || targetBefore.errorMessage != null || targetBefore.stopped) return false
        val effectiveUrl = BrowserUrlEngine.sanitizeWebUrl(url) ?: run {
            onWebNavigationError(tabId, "Blocked unsafe page address.", load)
            return false
        }
        val stamp = nowMs()
        val effectiveTitle = title?.trim()?.takeIf { it.isNotEmpty() }
            ?: targetBefore.title.takeIf { it != "New Tab" }
            ?: BrowserUrlEngine.displayHost(effectiveUrl).ifBlank { "New Tab" }

        val before = _uiState.value
        var updatedHistory = before.history
        var historyFailed = false
        if (!targetBefore.isPrivate && before.libraryStatus == BrowserLibraryStatus.READY &&
            !BrowserUrlEngine.isAlphaAppLinkCallback(effectiveUrl)
        ) {
            val visit = HistoryEntry(java.util.UUID.randomUUID().toString(), effectiveUrl, effectiveTitle, stamp)
            try {
                persistence.recordHistory(visit)
                updatedHistory = (listOf(visit) + before.history.filterNot { it.url == visit.url })
                    .sortedByDescending { it.visitedEpochMs }.take(BrowserDbSchema.MAX_HISTORY_ENTRIES)
            } catch (_: Exception) {
                historyFailed = true
            }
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
                        committed = true,
                        shown = null,
                        pendingSearch = null,
                        canGoBack = canGoBack,
                        canGoForward = canGoForward,
                        isSecure = certificateAccepted && BrowserUrlEngine.isSecureUrl(effectiveUrl),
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
                statusBanner = if (historyFailed) "Could not save this visit." else
                    state.statusBanner?.takeUnless { it == FIND_NEEDS_PAGE && state.activeTabId == tabId },
                omniboxText = if (shouldSyncOmnibox) effectiveUrl else state.omniboxText,
                findState = if (state.activeTabId == tabId && effectiveUrlChanged) {
                    FindInPageState()
                } else {
                    state.findState
                },
            )
        }
        persistNormalTabs()
        return true
    }

    // spec/app/browser/address.md, "A page that replaces its own address at its own origin, without loading another document, is still the same load"
    fun onWebAddressReplaced(
        load: BrowserLoad,
        url: String,
        title: String?,
        canGoBack: Boolean,
        canGoForward: Boolean,
    ): Boolean {
        val tabId = load.tabId
        revokeStaleSearches()
        val targetBefore = _uiState.value.tabs.firstOrNull(load::matches) ?: return false
        if (!targetBefore.committed || targetBefore.isLoading || targetBefore.errorMessage != null || targetBefore.stopped) {
            return false
        }
        val effectiveUrl = BrowserUrlEngine.sanitizeWebUrl(url) ?: return false
        if (effectiveUrl == targetBefore.url) {
            _uiState.update { state ->
                state.copy(
                    tabs = state.tabs.map {
                        if (it.id == tabId) it.copy(canGoBack = canGoBack, canGoForward = canGoForward) else it
                    },
                )
            }
            return false
        }
        if (!BrowserUrlEngine.sameOrigin(targetBefore.url, effectiveUrl)) return false
        val stamp = nowMs()
        val effectiveTitle = title?.trim()?.takeIf { it.isNotEmpty() }
            ?: targetBefore.title.takeIf { it != "New Tab" }
            ?: BrowserUrlEngine.displayHost(effectiveUrl).ifBlank { "New Tab" }
        val urlSensitive = !targetBefore.isPrivate && BrowserUrlEngine.isSensitivePageUrl(effectiveUrl)
        val canonicalChanged = AlphaContextContract.canonicalHttpUrl(effectiveUrl) !=
            AlphaContextContract.canonicalHttpUrl(targetBefore.url)
        _uiState.update { state ->
            val updatedTabs = state.tabs.map { tab ->
                if (tab.id == tabId) {
                    tab.copy(
                        url = effectiveUrl,
                        title = effectiveTitle,
                        canGoBack = canGoBack,
                        canGoForward = canGoForward,
                        updatedEpochMs = stamp,
                        pageText = "",
                        pageTextTruncated = false,
                        pageTextCapturedAtMs = 0L,
                        pageTextSensitive = if (tab.isPrivate) false else urlSensitive || tab.pageTextSensitive,
                    )
                } else {
                    tab
                }
            }
            val shouldSyncOmnibox = state.activeTabId == tabId && !state.isEditingOmnibox
            state.copy(
                tabs = updatedTabs,
                omniboxText = if (shouldSyncOmnibox) effectiveUrl else state.omniboxText,
                findState = if (state.activeTabId == tabId && canonicalChanged) FindInPageState() else state.findState,
            )
        }
        persistNormalTabs()
        return true
    }

    fun onWebNavigationError(tabId: String, description: String, load: BrowserLoad? = null) {
        revokeStaleSearches()
        val tab = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
        if (tab.stopped || load != null && (!load.matches(tab) || !tab.isLoading)) return
        val message = description.trim().ifEmpty { "Unable to load page." }
        _uiState.update { state ->
            state.copy(
                findState = if (state.activeTabId == tabId) FindInPageState() else state.findState,
                tabs = state.tabs.map { tab ->
                    if (tab.id == tabId) {
                        tab.copy(
                            isLoading = false,
                            progress = 0,
                            errorMessage = message,
                            failedLoadGeneration = load?.takeIf {
                                it.matches(tab) && it.requestedUrl == tab.url && tab.isLoading && !tab.committed &&
                                    !tab.hasUnfinishedSearch && (state.activeTabId != tabId || !state.isEditingOmnibox)
                            }?.generation,
                            committed = false,
                            shown = null,
                            isSecure = false,
                            navigationGeneration = tab.navigationGeneration + 1L,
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

    /**
     * The page at [url] stays: the issued load never began, so the tab is that page again, or stopped on it if it had
     * not finished. A tab with no page to keep is a new tab again.
     */
    internal fun onWebNavigationDeclined(tabId: String, url: String?): BrowserLoad? {
        val tab = _uiState.value.tabs.firstOrNull { it.id == tabId && it.isLoading } ?: return null
        if (url == null) {
            val blank = createFreshTab(tab.isPrivate).copy(
                id = tab.id,
                isDesktopMode = tab.isDesktopMode,
                navigationGeneration = tab.navigationGeneration + 1L,
            )
            _uiState.update { state ->
                state.copy(
                    tabs = state.tabs.map { if (it.id == tabId) blank else it },
                    omniboxText = if (state.activeTabId == tabId && !state.isEditingOmnibox) "" else state.omniboxText,
                )
            }
            persistNormalTabs()
            return null
        }
        val command = tab.lastCommand ?: return null
        val safeUrl = BrowserUrlEngine.sanitizeWebUrl(url) ?: return null
        val kept = tab.shown?.takeIf { it.url == safeUrl }?.copy(
            isDesktopMode = tab.isDesktopMode,
            navigationGeneration = tab.navigationGeneration,
            lastCommand = command.copy(action = BrowserNavAction.LoadUrl(safeUrl)),
        ) ?: tab.issue(command.copy(action = BrowserNavAction.Stop)).copy(
            url = safeUrl,
            title = BrowserUrlEngine.displayHost(safeUrl),
            pendingSearch = null,
            shown = null,
        )
        _uiState.update { state ->
            state.copy(
                tabs = state.tabs.map { if (it.id == tabId) kept else it },
                omniboxText = if (state.activeTabId == tabId && !state.isEditingOmnibox) safeUrl else state.omniboxText,
            )
        }
        persistNormalTabs()
        return if (kept.committed) BrowserLoad(tabId, kept.navigationGeneration, safeUrl) else null
    }

    fun onWebPageTextExtracted(
        tabId: String,
        url: String,
        rawText: String,
        truncated: Boolean = false,
        sensitiveWithheld: Boolean = false,
    ) {
        val current = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
        if (current.isPrivate || !current.shareable || !current.isSecure || current.pageTextSensitive) return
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

    private fun libraryNotice(message: String): Boolean {
        _uiState.update { it.copy(statusBanner = message) }
        return false
    }

    internal fun cancelLibraryRead() {
        if (libraryRead == null) return
        libraryRead = null
        _uiState.update { it.copy(libraryStatus = BrowserLibraryStatus.FAILED) }
    }

    internal suspend fun retryLibraryControl(expected: BrowserUiState, frames: BrowserScreenFrames): Boolean? {
        val owner = ownerSession.value
        if (!retryLibrary(expected)) return false
        val ready = _uiState.value
        return frames.awaitLibrary(ready)?.takeIf { ownerSession.value === owner && _uiState.value === ready }
    }

    internal suspend fun retryLibrary(expected: BrowserUiState): Boolean {
        if (_uiState.value !== expected || expected.libraryStatus != BrowserLibraryStatus.FAILED ||
            expected.activeSheet !in setOf(BrowserSheet.BOOKMARKS, BrowserSheet.HISTORY) || expected.clearing
        ) return false
        val owner = ownerSession.value
        val reading = expected.copy(libraryStatus = BrowserLibraryStatus.RETRYING)
        libraryRead = reading
        _uiState.value = reading
        return try {
            val read = withTimeoutOrNull(2_000L) { persistence.retryLibrary() } ?: return false
            if (_uiState.value !== reading || libraryRead !== reading || ownerSession.value !== owner) return false
            damagedBookmarks = read.bookmarks.takeIf { read.status == BrowserLibraryStatus.DAMAGED }
            if (read.status != BrowserLibraryStatus.READY && damagedBookmarks == null) return false
            libraryRead = null
            _uiState.value = reading.copy(
                libraryStatus = read.status,
                bookmarks = if (damagedBookmarks == null) read.bookmarks else emptyList(),
                history = read.history,
                statusBanner = null,
            )
            read.status == BrowserLibraryStatus.READY
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        } finally {
            if (libraryRead === reading) cancelLibraryRead()
        }
    }

    internal fun replaceDamagedBookmarks(expected: BrowserUiState): Boolean {
        val damaged = damagedBookmarks ?: return false
        if (_uiState.value !== expected || expected.libraryStatus != BrowserLibraryStatus.DAMAGED ||
            expected.activeSheet != BrowserSheet.BOOKMARKS || expected.clearing
        ) return false
        val replaced = try {
            persistence.replaceDamagedBookmarks(damaged)
        } catch (_: Exception) {
            false
        }
        damagedBookmarks = null
        _uiState.value = expected.copy(
            libraryStatus = if (replaced) BrowserLibraryStatus.READY else BrowserLibraryStatus.FAILED,
            statusBanner = if (replaced) "Bookmarks reset." else "Could not replace bookmarks. Read the library again.",
        )
        return replaced
    }

    fun toggleBookmarkForActiveTab(): Boolean {
        val state = _uiState.value
        val active = state.activeTab ?: return false
        if (!active.shareable || active.isPrivate) return libraryNotice("Open a loaded normal page to bookmark it.")
        if (state.libraryStatus != BrowserLibraryStatus.READY || state.clearing) {
            return libraryNotice("Open Library to check your saved bookmarks.")
        }
        val safeUrl = BrowserUrlEngine.sanitizeWebUrl(active.url) ?: return libraryNotice("Check the page address.")
        if (BrowserUrlEngine.isAlphaAppLinkCallback(safeUrl)) return false
        if (state.isCurrentPageBookmarked) {
            if (deleteBookmark(safeUrl)) libraryNotice("Removed bookmark.")
            return false
        }
        if (!active.isSecure || !BrowserUrlEngine.isSecureUrl(safeUrl)) return libraryNotice("Only secure HTTPS pages can be bookmarked.")
        if (state.bookmarks.size >= BrowserDbSchema.MAX_BOOKMARKS) {
            return libraryNotice("Remove a bookmark before adding another. You can save up to 100.")
        }
        val entry = BookmarkEntry(
            id = java.util.UUID.randomUUID().toString(),
            url = safeUrl,
            title = active.title.trim().ifEmpty { BrowserUrlEngine.displayHost(safeUrl) },
            createdEpochMs = nowMs(),
        )
        try {
            persistence.upsertBookmark(entry)
        } catch (_: Exception) {
            return libraryNotice("Could not save bookmark.")
        }
        _uiState.value = state.copy(
            bookmarks = (listOf(entry) + state.bookmarks).sortedByDescending { it.createdEpochMs },
            statusBanner = "Bookmarked page.",
        )
        return true
    }

    fun deleteBookmark(url: String): Boolean {
        val state = _uiState.value
        if (state.clearing || state.libraryStatus != BrowserLibraryStatus.READY || state.bookmarks.none { it.url == url }) return false
        try {
            persistence.deleteBookmarkByUrl(url)
        } catch (_: Exception) {
            return libraryNotice("Could not remove bookmark.")
        }
        _uiState.value = state.copy(bookmarks = state.bookmarks.filterNot { it.url == url })
        return true
    }

    fun deleteHistoryEntry(id: String) {
        val state = _uiState.value
        if (historySelection != null || state.clearing || state.libraryStatus != BrowserLibraryStatus.READY ||
            state.history.none { it.id == id }
        ) return
        try {
            persistence.deleteHistoryEntries(setOf(id))
        } catch (_: Exception) {
            libraryNotice("Could not remove visit.")
            return
        }
        _uiState.value = state.copy(history = state.history.filterNot { it.id == id })
    }

    internal fun reviewHistory(range: BrowserHistoryRange): HistoryReview? {
        val state = _uiState.value
        if (historySelection != null || state.activeSheet != BrowserSheet.HISTORY ||
            state.clearing || state.libraryStatus != BrowserLibraryStatus.READY
        ) return null
        val owner = ownerSession.value
        val ids = try {
            persistence.historyIds(range.window(nowMs().coerceAtLeast(0L)))
        } catch (_: Exception) {
            libraryNotice("Could not read visits for this range.")
            return null
        }
        if (ids.isEmpty()) {
            libraryNotice("No visits in that range.")
            return null
        }
        if (_uiState.value !== state || owner !== ownerSession.value) return null
        val review = HistoryReview(range, ids.size)
        historySelection = HistorySelection(review, ids, owner)
        return review
    }

    internal fun cancelHistoryReview(review: HistoryReview? = null) {
        if (review == null || historySelection?.review === review) historySelection = null
    }

    internal fun confirmHistoryReview(review: HistoryReview): Boolean {
        val selection = historySelection?.takeIf { it.review === review } ?: return false
        historySelection = null
        val state = _uiState.value
        if (selection.owner !== ownerSession.value || state.activeSheet != BrowserSheet.HISTORY ||
            state.clearing || state.libraryStatus != BrowserLibraryStatus.READY
        ) return false
        try {
            persistence.deleteHistoryEntries(selection.ids)
        } catch (_: Exception) {
            return libraryNotice("Could not clear history.")
        }
        _uiState.value = state.copy(
            history = state.history.filterNot { it.id in selection.ids },
            statusBanner = "Selected history cleared.",
        )
        return true
    }

    fun clearAllBrowsingData(): Long? {
        val state = _uiState.value
        if (historySelection != null || state.clearing || state.libraryStatus != BrowserLibraryStatus.READY) return null
        try {
            persistence.clearHistoryAndTabs()
            savedTabs = emptyList()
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
        cancelHistoryReview()
        _uiState.update { state ->
            state.copy(
                activeSheet = sheet,
                librarySection = if (sheet == BrowserSheet.BOOKMARKS || sheet == BrowserSheet.HISTORY) sheet else state.librarySection,
                statusBanner = state.statusBanner?.takeUnless { it == FIND_NEEDS_PAGE },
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
            if (state.activeTab?.shareable != true) {
                return@update state.copy(statusBanner = FIND_NEEDS_PAGE)
            }
            state.copy(
                activeSheet = BrowserSheet.NONE,
                findState = if (state.findState.active) state.findState else FindInPageState(active = true),
                statusBanner = null,
            )
        }
    }

    fun updateFindQuery(query: String) {
        val find = _uiState.value.findState
        if (!find.active || query == find.query) return
        dispatchActiveCommand(
            if (query.isBlank()) BrowserNavAction.ClearFind else BrowserNavAction.FindInPage,
            FindInPageState(active = true, query = query, searching = query.isNotBlank()),
        )
    }

    fun findNext(forward: Boolean) {
        val find = _uiState.value.findState
        if (!_uiState.value.canStepFind) return
        dispatchActiveCommand(BrowserNavAction.FindNext(forward), find)
    }

    fun onFindMatchesUpdated(tabId: String, commandSeq: Long, activeOrdinal: Int, totalMatches: Int) {
        if (activeOrdinal !in 1..totalMatches && !(totalMatches == 0 && activeOrdinal == 0)) return
        _uiState.update { state ->
            val find = state.findState
            val tab = state.activeTab ?: return@update state
            val command = tab.lastCommand ?: return@update state
            if (tab.id != tabId || !tab.shareable || !find.active || command.seq != commandSeq ||
                find.resultSequence == commandSeq
            ) return@update state
            when (command.action) {
                BrowserNavAction.FindInPage -> if (!find.searching) return@update state
                is BrowserNavAction.FindNext -> if (totalMatches != find.numberOfMatches || totalMatches == 0) return@update state
                else -> return@update state
            }
            state.copy(
                findState = find.copy(
                    activeMatchOrdinal = activeOrdinal,
                    numberOfMatches = totalMatches,
                    searching = false,
                    resultSequence = commandSeq,
                ),
            )
        }
    }

    fun closeFindInPage() {
        if (_uiState.value.findState.active) dispatchActiveCommand(BrowserNavAction.ClearFind)
    }

    fun dismissStatusBanner() {
        _uiState.update { it.copy(statusBanner = null) }
    }

    fun reviewedPage(expected: BrowserTab?): BrowserTab? =
        _uiState.value.activeTab?.takeIf { it === expected && it.shareable }

    internal suspend fun askAlphaAboutActivePage(
        expected: BrowserTab?,
        review: suspend (BrowserTab) -> String?,
    ): Boolean = prepareDraft(expected, false) { page, _ -> review(page) }

    internal suspend fun reviewForChat(
        expected: BrowserTab,
        editor: BrowserExcerptReview,
        mayRead: () -> Boolean,
    ): Boolean = mayRead() && prepareDraft(expected, true) { page, current ->
        editor.reviewForChat(page) { current() && mayRead() }
    }

    private suspend fun prepareDraft(
        expected: BrowserTab?,
        allowPrivateReview: Boolean,
        review: suspend (BrowserTab, () -> Boolean) -> String?,
    ): Boolean {
        val page = _uiState.value
        if (page.activeSheet != BrowserSheet.NONE || page.clearing || page.isEditingOmnibox || page.findState.active) return false
        val tab = reviewedPage(expected)?.takeIf { it.canReviewForChat && (!it.isPrivate || allowPrivateReview) } ?: return false
        val owner = ownerSession.value
        val request = currentCoroutineContext()
        fun current() = request.isActive && _uiState.value === page && ownerSession.value === owner
        val unused = AtomicBoolean(true)
        val opened = try {
            val ticket = if (owner == null || !current()) null else askAlphaDispatcher?.begin(owner)
            if (ticket == null || !current()) false else {
                val prompt = review(tab, ::current)?.takeIf { it.isNotBlank() } ?: return false
                current() && ticket.add {
                    if (unused.compareAndSet(true, false) && current()) prompt else null
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: RuntimeException) {
            false
        } finally {
            unused.set(false)
        }
        if (!opened && current()) {
            _uiState.update {
                if (it === page) it.copy(statusBanner = if (tab.isPrivate) {
                    "Private excerpt was not added. Ask Alpha needs an available chat and an unprotected screen."
                } else "Ask Alpha overlay is not available right now.") else it
            }
        }
        return opened
    }

    private fun dispatchActiveCommand(action: BrowserNavAction, findState: FindInPageState = FindInPageState()) {
        val activeId = _uiState.value.activeTab?.id ?: return
        val cmd = BrowserNavCommand(nextCommandSeq(), action)
        val activeOwner = ownerSession.value?.ownerScope
        _uiState.update { state ->
            state.copy(
                findState = findState,
                statusBanner = when (action) {
                    BrowserNavAction.Stop -> "Loading stopped."
                    BrowserNavAction.Reload, is BrowserNavAction.LoadUrl, BrowserNavAction.GoBack, BrowserNavAction.GoForward -> null
                    else -> state.statusBanner
                },
                tabs = state.tabs.map { tab ->
                    if (tab.id == activeId) tab.issue(cmd, activeOwner) else tab
                },
            )
        }
    }

    private fun persistNormalTabs() {
        // An unread session is not an empty one. Never overwrite it with the fallback tab.
        val saved = savedTabs ?: return
        val state = _uiState.value
        if (state.clearing) return
        val selected = state.activeTab?.takeUnless { it.isPrivate }?.id ?: saved.firstOrNull { it.selected }?.id
        val normal = state.tabs
            .filterNot { it.isPrivate }
            .mapIndexed { index, tab ->
                val pending = tab.hasUnfinishedSearch
                val callback = BrowserUrlEngine.isAlphaAppLinkCallback(tab.url)
                val previous = if (pending) saved.firstOrNull { it.id == tab.id && !BrowserUrlEngine.isAlphaAppLinkCallback(it.url) } else null
                PersistedTabEntry(
                    id = tab.id,
                    url = if (pending || callback) previous?.url.orEmpty() else tab.url,
                    title = if (pending || callback) previous?.title.orEmpty() else tab.title,
                    isDesktopMode = tab.isDesktopMode,
                    position = index,
                    selected = tab.id == selected,
                    updatedEpochMs = tab.updatedEpochMs,
                    ownerScope = if (pending || callback) previous?.ownerScope else tab.ownerScope,
                )
            }
        if (normal == savedTabs) return
        try {
            persistence.updateTabs(saved, normal)
            savedTabs = normal
        } catch (_: Exception) {
            libraryNotice("Could not save tabs.")
        }
    }

    private fun createFreshTab(isPrivate: Boolean): BrowserTab {
        val stamp = nowMs()
        return BrowserTab(
            id = "tab-${java.util.UUID.randomUUID()}",
            title = if (isPrivate) "Private Tab" else "New Tab",
            isPrivate = isPrivate,
            updatedEpochMs = stamp,
            ownerScope = if (isPrivate) null else ownerSession.value?.ownerScope,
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
    const val MAX_SCAN_CHARS = 48_000
    const val MAX_REVIEW_CHARS = 4_000
    const val UNVERIFIED_NOTICE = "Unverified text reported by the page:\n"
    private val automaticLimit = AlphaContextContract.MAX_BROWSER_PAGE_TEXT_CHARS - UNVERIFIED_NOTICE.length

    private val SECRET_PATTERN = Regex(
        """(?:api[\s_-]*key|access[\s_-]*token|refresh[\s_-]*token|bearer[\s_-]*token|client[\s_-]*secret|secret[\s_-]*key|private[\s_-]*key|seed[\s_-]*phrase|recovery[\s_-]*(?:code|key|phrase)s?|backup[\s_-]*codes?|one[\s-]*time[\s-]*(?:password|code)|verification[\s-]*code|security[\s-]*code|password|passcode)\s*(?:is\s*)?[:=]\s*\S|-----BEGIN [A-Z ]*PRIVATE KEY-----|\b(?:sk|rk|pk)_(?:live|test)_[A-Za-z0-9]{12,}|\b(?:ghp|gho|ghs|ghu|github_pat)_[A-Za-z0-9_]{20,}|\bxox[abprs]-[A-Za-z0-9-]{10,}|\bAKIA[0-9A-Z]{16}\b|\beyJ[A-Za-z0-9_-]{10,}\.eyJ[A-Za-z0-9_-]{10,}\.""",
        RegexOption.IGNORE_CASE,
    )
    private val OTP_DIGITS_PATTERN = Regex("""(?<![\d:/-])(?<!\d[.,])\d{6,8}(?![\d:/-])(?![.,]\d)""")

    fun sensitiveDraft(text: String): Boolean =
        SECRET_PATTERN.containsMatchIn(text) || OTP_DIGITS_PATTERN.containsMatchIn(text)

    fun sanitize(
        rawText: String,
        truncatedByExtractor: Boolean = false,
        limit: Int = automaticLimit,
    ): SanitizedPageText {
        if (rawText.length > MAX_SCAN_CHARS) return SanitizedPageText("", truncated = false, sensitiveWithheld = true)
        val (cleaned, cutFirst) = AlphaContextContract.sanitizeMultilineText(rawText, MAX_SCAN_CHARS)
        if (cleaned.isEmpty()) {
            return SanitizedPageText(
                text = "",
                truncated = false,
                sensitiveWithheld = false,
            )
        }
        if (cutFirst || SECRET_PATTERN.containsMatchIn(cleaned) ||
            (cleaned != rawText && SECRET_PATTERN.containsMatchIn(rawText))
        ) {
            return SanitizedPageText(
                text = "",
                truncated = false,
                sensitiveWithheld = true,
            )
        }
        val redacted = OTP_DIGITS_PATTERN.replace(cleaned, "[number]")
        val (bounded, cutSecond) = AlphaContextContract.sanitizeMultilineText(redacted, limit)
        return SanitizedPageText(
            text = bounded,
            truncated = truncatedByExtractor || cutSecond,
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
        val publishedUrl = AlphaContextContract.publishableHttpUrl(active.url)
        if (!browserPageShared || publishedUrl == null || !active.canAskAlpha || state.clearing ||
            state.activeSheet != BrowserSheet.NONE || state.isEditingOmnibox || state.findState.active
        ) {
            return ForegroundContextSnapshot(
                view = "browser",
                route = "/browser/sensitive",
                screen = "sensitive-page",
                summary = "Protected page",
                sensitive = true,
            )
        }
        val host = active.displayHost
        val title = active.publishedTitle.orEmpty().ifBlank { host }
        val (text, clipped) = AlphaContextContract.sanitizeMultilineText(
            if (active.pageText.isBlank()) "" else BrowserPageTextSanitizer.UNVERIFIED_NOTICE + active.pageText,
        )
        return ForegroundContextSnapshot(
            view = "browser",
            route = "/browser/tab/${active.id}",
            screen = "page",
            focusedEntityId = active.id,
            summary = title,
            metadata = mapOf("host" to host, "url" to publishedUrl.take(96)),
            browserPage = BrowserPageContext(
                tabId = active.id,
                revision = active.pageTextRevision.toString(),
                url = publishedUrl,
                title = title,
                text = text,
                truncated = active.pageTextTruncated || clipped,
                capturedAtMs = active.pageTextCapturedAtMs,
            ),
        )
    }
}

internal fun AgentOpenTarget.isBrowserSearch(): Boolean = when (firstSegment()?.lowercase(Locale.ROOT)) {
    "search" -> true
    "open", "go", null -> queryOrPayload("url", "href").isNullOrBlank() && !queryOrPayload("q", "query", "search").isNullOrBlank()
    else -> false
}

internal fun AgentOpenTarget.requiresLiveOwner(): Boolean =
    isBrowserSearch() || firstSegment()?.lowercase(Locale.ROOT) in setOf("back", "forward", "reload", "refresh", "stop", "find")

object BrowserAgentOpenHandler {
    fun apply(
        store: BrowserStore,
        verified: VerifiedAgentOpen,
        searchOwner: ResidentSession? = null,
        existingWindow: Boolean = false,
        ownerMatches: (ResidentSession) -> Boolean = verified::matchesSession,
    ): Boolean {
        val target = verified.parseTarget()
        if (target == null || !AlphaAgentOpenRouter.hostMatchesView(target.host, "browser")) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        val segment = target.firstSegment()?.lowercase(Locale.ROOT)
        val rawUrl = target.queryOrPayload("url", "href")
        store.revokeStaleSearches()
        if (target.isBrowserSearch()) {
            val query = target.queryOrPayload("q", "query", "search").orEmpty()
            val site = target.queryOrPayload("site")
            val ok = store.searchFromAgent(query, site, searchOwner)
            if (ok) {
                val answer = JSONObject().put("view", "browser").put("query", query)
                if (site != null) answer.put("site", site)
                verified.reply(true, answer.toString(), null)
            } else {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            }
            return ok
        }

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
            "back", "forward", "reload", "refresh", "stop" -> {
                val owner = searchOwner?.takeIf { store.matchesLiveOwner(it) && ownerMatches(it) }
                val active = store.uiState.value.activeTab
                if (owner == null || active == null || active.isPrivate ||
                    active.ownerScope == null || active.ownerScope != owner.ownerScope
                ) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                    return false
                }
                if (active.isBlank) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                    return false
                }
                if (active.pageTextSensitive || BrowserUrlEngine.isSensitivePageUrl(active.url) ||
                    (segment == "back" && !active.canGoBack) ||
                    (segment == "forward" && !active.canGoForward) ||
                    (segment == "stop" && !active.isLoading)
                ) {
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
                    "stop" -> {
                        if (!store.stopActiveTab()) {
                            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                            return false
                        }
                        "stop"
                    }
                    else -> {
                        if (!store.reloadActiveTab()) {
                            verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                            return false
                        }
                        "reload"
                    }
                }
                verified.reply(true, """{"view":"browser","action":"$canonicalAction","dispatched":true}""", null)
                return true
            }
            "find" -> {
                val owner = searchOwner?.takeIf { store.matchesLiveOwner(it) && ownerMatches(it) }
                val active = store.uiState.value.activeTab
                if (owner == null || active == null || active.isPrivate ||
                    active.ownerScope == null || active.ownerScope != owner.ownerScope ||
                    active.pageTextSensitive || BrowserUrlEngine.isSensitivePageUrl(active.url)
                ) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                    return false
                }
                if (!active.shareable || !active.isSecure || !BrowserUrlEngine.isEligibleForPageTextExtraction(active.url)) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                    return false
                }
                val rawText = target.queryOrPayload("q", "query", "text")?.trim().orEmpty()
                if (rawText.isEmpty() || rawText.length > 256 ||
                    rawText.any { Character.isISOControl(it) || Character.getType(it) == Character.FORMAT.toInt() } ||
                    BrowserPageTextSanitizer.sensitiveDraft(rawText)
                ) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                    return false
                }
                store.openFindInPage()
                store.updateFindQuery(rawText)
                val answer = JSONObject().put("view", "browser").put("action", "find").put("text", rawText)
                verified.reply(true, answer.toString(), null)
                return true
            }
            "open", "go", null -> {
                if (!rawUrl.isNullOrBlank()) {
                    val reuse = existingWindow && target.payloadJson?.let { json ->
                        runCatching { JSONObject(json).opt("newTab") == false }.getOrDefault(false)
                    } == true
                    val ok = if (reuse) store.openIncomingUrl(rawUrl, allowCurrentPage = true)
                        else store.openUrlInNewTab(rawUrl) != null
                    if (ok) {
                        val safe = BrowserUrlEngine.sanitizeWebUrl(rawUrl).orEmpty()
                        verified.reply(true, """{"view":"browser","url":"${BinderJsonCodec.escape(safe)}"}""", null)
                    } else {
                        verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                    }
                    return ok
                }
                verified.reply(true, """{"view":"browser"}""", null)
                return true
            }
            else -> {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                return false
            }
        }
    }
}

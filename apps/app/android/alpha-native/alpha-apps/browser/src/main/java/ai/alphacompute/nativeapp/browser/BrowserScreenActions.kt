package ai.alphacompute.nativeapp.browser

import ai.alphacompute.ipc.AlphaIpcContract.MAX_RETAINED_BROWSER_PAGES
import ai.alphacompute.nativeapp.common.screen.DrawnSearchPill
import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import ai.alphacompute.nativeapp.common.screen.SearchPillFrames
import ai.alphacompute.nativeapp.common.screen.screenRowPositions
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlinx.coroutines.flow.first

internal const val BROWSER_HOME_SEARCH = "Search Google or type a URL"
internal const val BROWSER_EDIT_ADDRESS = "Edit address"
internal const val BROWSER_ADDRESS_FIELD = "Address"
internal const val BROWSER_CLEAR_ADDRESS = "Clear address"
internal const val BROWSER_CANCEL_EDITING = "Cancel editing"
internal const val BROWSER_TABS = "Tabs"
internal const val BROWSER_MENU = "Menu"
internal const val BROWSER_CLOSE_MENU = "Close menu"
internal const val BROWSER_LIBRARY = "Library"
internal const val BROWSER_BOOKMARKS = "Bookmarks"
internal const val BROWSER_HISTORY = "History"
internal const val BROWSER_BACK_TO_PAGE = "Back to page"
internal const val BROWSER_NEW_TAB = "New tab"
internal const val BROWSER_FIND = "Find in page"
internal const val BROWSER_CLOSE_FIND = "Close find in page"
internal const val BROWSER_PREVIOUS_MATCH = "Previous match"
internal const val BROWSER_NEXT_MATCH = "Next match"

internal enum class BrowserScreenLayer(val key: String) {
    HOME("browser-home"),
    PAGE("browser-page"),
    FAILED("browser-failed"),
    ADDRESS("browser-address"),
    TABS("browser-tabs"),
    MENU("browser-menu"),
    BOOKMARKS("browser-bookmarks"),
    HISTORY("browser-history"),
    FIND("browser-find"),
}

internal data class BrowserVisit(val tabId: String, val committed: Long?, val failed: Long? = null)

private fun safeAddressDraft(value: String, failed: Boolean): Boolean =
    !BrowserPageTextSanitizer.sensitiveDraft(value) &&
        (!failed || "://" !in value || !BrowserUrlEngine.isSensitivePageUrl(value.trim()))

internal data class RetainedPage(val view: Any, val navigation: Long)

internal fun openTabLabel(position: Int) = "Open tab in position $position"

internal fun closeTabLabel(position: Int, title: String, current: Boolean, privateTab: Boolean) = when {
    current -> "Close current tab"
    privateTab -> "Close private tab $position"
    else -> "Close tab $position, $title"
}

internal data class TabCard(val position: Int, val tab: BrowserTab, val page: RetainedPage, val source: RetainedPage)

class BrowserScreenFrame internal constructor(
    internal val state: BrowserUiState,
    internal val visit: BrowserVisit,
    internal val layer: BrowserScreenLayer,
    internal val search: DrawnSearchPill<BrowserUiState>?,
    internal val cards: List<TabCard>,
    internal val menuRows: Set<String>,
)

internal class BrowserScreenFrames(
    private val visibleRows: (BrowserSheet) -> Set<String> = { emptySet() },
    private val retainedPage: (BrowserTab) -> RetainedPage? = { null },
    private val onCoverageChanged: (Boolean) -> Unit = {},
) {
    private val mounted = MutableStateFlow<BrowserScreenFrame?>(null)
    private var renderedState: BrowserUiState? = null
    private val covers = mutableSetOf<Any>()

    private class DrawRequest(val state: BrowserUiState, val page: RetainedPage?) {
        val drawn = CompletableDeferred<BrowserScreenFrame?>()
    }
    private var waiting: DrawRequest? = null

    suspend fun awaitLibrary(state: BrowserUiState): Boolean? {
        if (state.libraryStatus != BrowserLibraryStatus.READY ||
            (state.activeSheet != BrowserSheet.BOOKMARKS && state.activeSheet != BrowserSheet.HISTORY)
        ) return null
        return awaitDraw(state, null)
    }

    suspend fun awaitSelection(state: BrowserUiState, tab: BrowserTab, page: RetainedPage): Boolean? {
        if (state.activeTab !== tab || state.activeSheet != BrowserSheet.NONE ||
            state.isEditingOmnibox || state.findState.active || retainedPage(tab) != page
        ) return null
        return awaitDraw(state, page)?.takeIf { retainedPage(tab) == page }
    }

    private suspend fun awaitDraw(state: BrowserUiState, page: RetainedPage?): Boolean? {
        if (!foreground || waiting != null || covers.isNotEmpty()) return null
        val request = DrawRequest(state, page)
        waiting = request
        return try {
            val frame = withTimeoutOrNull(750L) { request.drawn.await() } ?: return null
            yield()
            true.takeIf { mounted.value === frame }
        } finally {
            waiting = null
        }
    }

    fun libraryDrawn(state: BrowserUiState) = drawn(state, null)

    fun pageDrawn(state: BrowserUiState, view: Any) = drawn(state, view)

    private fun drawn(state: BrowserUiState, view: Any?) {
        val request = waiting ?: return
        val rendered = mounted.value ?: return
        if (request.page?.view !== view || (view != null && rendered.layer != BrowserScreenLayer.PAGE)) return
        if (state === request.state && state === rendered.state) request.drawn.complete(rendered)
    }

    private val home = SearchPillFrames<BrowserUiState> { it.activeTab?.homeQuery.orEmpty() }
    private var homeTabId: String? = null
    private var foreground = false
    private var findSession = Any()

    fun foregroundChanged(visible: Boolean) {
        foreground = visible
        updateFrame()
    }

    fun homePlaced(tabId: String, pill: MountedSearchPill, visible: Boolean) {
        if (visible) homeTabId = tabId
        home.placed(pill, visible)
        updateFrame()
    }

    fun capture(state: BrowserUiState?): BrowserScreenFrame? {
        renderedState = state
        updateFrame()
        return mounted.value
    }

    fun coverChanged(token: Any, mounted: Boolean) {
        val covered = covers.isNotEmpty()
        if (mounted) covers.add(token) else covers.remove(token)
        updateFrame()
        if (covered != covers.isNotEmpty()) onCoverageChanged(covers.isNotEmpty())
    }

    fun current(frame: BrowserScreenFrame): Boolean = mounted.value === frame &&
        frame.cards == cards(frame.state) && frame.menuRows == menuRows(frame.state)

    private fun menuRows(state: BrowserUiState): Set<String> =
        if (state.activeSheet == BrowserSheet.MENU) visibleRows(BrowserSheet.MENU).toSet() else emptySet()

    private fun cards(state: BrowserUiState): List<TabCard> {
        if (state.activeSheet != BrowserSheet.TABS) return emptyList()
        val active = state.activeTab?.takeIf { it.canAskAlpha } ?: return emptyList()
        val source = retainedPage(active) ?: return emptyList()
        val placed = visibleRows(BrowserSheet.TABS)
        if (placed.isEmpty()) return emptyList()
        return state.tabs.asSequence().mapIndexedNotNull { index, tab ->
            val position = index + 1
            if (position !in screenRowPositions || tab.id == active.id || tab.id !in placed || !tab.canAskAlpha) null
            else retainedPage(tab)?.let { TabCard(position, tab, it, source) }
        }.take(MAX_RETAINED_BROWSER_PAGES - 1).toList()
    }

    suspend fun confirm(
        origin: BrowserVisit,
        destination: BrowserVisit,
        matches: (BrowserScreenFrame) -> Boolean,
    ): Boolean? {
        val observed = withTimeoutOrNull(1_000L) {
            mounted.first { frame ->
                frame == null || (frame.visit != origin && frame.visit != destination) ||
                    (frame.visit == destination && matches(frame))
            }
        } ?: return null
        return true.takeIf { mounted.value === observed && observed.visit == destination && matches(observed) }
    }

    suspend fun confirmFindStep(origin: BrowserScreenFrame, seq: Long, ordinal: Int): Boolean? {
        val session = findSession
        val expected = origin.state.findState.copy(activeMatchOrdinal = ordinal, resultSequence = seq)
        val result = mounted.first { frame ->
            frame !== origin && (frame == null || session !== findSession || frame.visit != origin.visit ||
                frame.state.activeTab?.lastCommand?.seq != seq || frame.state.findState != origin.state.findState)
        }
        return if (result != null && result.layer == BrowserScreenLayer.FIND && session === findSession &&
            result.visit == origin.visit &&
            result.state.canStepFind && result.state.findState == expected
        ) true else null
    }

    private fun updateFrame() {
        val rendered = renderedState
        home.foregroundChanged(foreground && covers.isEmpty())
        val next = if (foreground && rendered != null && covers.isEmpty()) screenFrame(rendered) else null
        if (mounted.value?.layer == BrowserScreenLayer.FIND &&
            (next == null || next.layer != BrowserScreenLayer.FIND || next.state.statusBanner != null)
        ) findSession = Any()
        if (next == null) home.capture(null)
        mounted.value = next
        waiting?.let { if (it.state !== next?.state) it.drawn.complete(null) }
    }

    private fun screenFrame(state: BrowserUiState): BrowserScreenFrame? {
        val tab = state.activeTab ?: return null
        val failed = tab.canEditFailedAddress
        if (state.clearing || tab.isPrivate || tab.isLoading || tab.pageTextSensitive ||
            (tab.errorMessage != null && !failed) || (!tab.isBlank && !failed && !tab.canAskAlpha) ||
            (failed && (state.activeSheet != BrowserSheet.NONE || state.findState.active || state.statusBanner != null)) ||
            (state.activeSheet == BrowserSheet.TABS && (state.tabSwitcherPrivateFilter || state.privateTabs.isNotEmpty())) ||
            (state.isEditingOmnibox && !safeAddressDraft(state.omniboxText, failed)) ||
            (state.findState.active && BrowserPageTextSanitizer.sensitiveDraft(state.findState.query)) ||
            (tab.isBlank && BrowserPageTextSanitizer.sensitiveDraft(tab.homeQuery))
        ) return null
        val layer = when (state.activeSheet) {
            BrowserSheet.TABS -> BrowserScreenLayer.TABS
            BrowserSheet.MENU -> BrowserScreenLayer.MENU
            BrowserSheet.BOOKMARKS -> BrowserScreenLayer.BOOKMARKS
            BrowserSheet.HISTORY -> BrowserScreenLayer.HISTORY
            BrowserSheet.NONE -> when {
                state.isEditingOmnibox -> BrowserScreenLayer.ADDRESS
                failed -> BrowserScreenLayer.FAILED
                state.findState.active -> BrowserScreenLayer.FIND
                tab.isBlank -> BrowserScreenLayer.HOME
                else -> BrowserScreenLayer.PAGE
            }
        }
        val search = home.capture(state.takeIf { layer == BrowserScreenLayer.HOME && tab.id == homeTabId })
        val cards = cards(state)
        val menuRows = menuRows(state)
        return mounted.value?.takeIf {
            it.state === state && it.search === search && it.cards == cards && it.menuRows == menuRows
        } ?: BrowserScreenFrame(state, BrowserVisit(
            tab.id, tab.navigationGeneration.takeIf { tab.committed }, tab.failedLoadGeneration,
        ), layer, search, cards, menuRows)
    }
}

internal fun BrowserStore.browserScreenSurface(
    frame: BrowserScreenFrame,
    frames: BrowserScreenFrames,
): ScreenSurface? {
    fun current() = frames.current(frame) && frame.state === uiState.value
    if (!current()) return null

    suspend fun confirm(test: (BrowserScreenFrame) -> Boolean): Boolean? = frames.confirm(frame.visit, frame.visit, test)

    fun layerButton(label: String, layer: BrowserScreenLayer, action: () -> Unit) =
        ScreenControl.Button(label) {
            if (!current()) return@Button false
            action()
            confirm { it.layer == layer }
        }

    fun sheetButton(label: String, layer: BrowserScreenLayer, sheet: BrowserSheet) =
        layerButton(label, layer) { setActiveSheet(sheet) }

    fun newTabButton() = ScreenControl.Button(BROWSER_NEW_TAB) {
        if (!current()) return@Button false
        val newTabId = openNewTab(editAddress = true) ?: return@Button false
        frames.confirm(frame.visit, BrowserVisit(newTabId, null)) { it.layer == BrowserScreenLayer.ADDRESS }
    }

    fun findStep(label: String, forward: Boolean) = ScreenControl.Button(label) {
        if (!current()) return@Button false
        val find = frame.state.findState
        val ordinal = when {
            forward && find.activeMatchOrdinal == find.numberOfMatches -> 1
            forward -> find.activeMatchOrdinal + 1
            find.activeMatchOrdinal == 1 -> find.numberOfMatches
            else -> find.activeMatchOrdinal - 1
        }
        findNext(forward)
        val command = uiState.value.activeTab?.lastCommand
        if (command != null && command.action == BrowserNavAction.FindNext(forward) && command.seq != find.resultSequence) {
            frames.confirmFindStep(frame, command.seq, ordinal)
        } else null
    }

    val page = if (frame.visit.committed == null) BrowserScreenLayer.HOME else BrowserScreenLayer.PAGE
    val uncovered = when {
        frame.state.isEditingOmnibox -> BrowserScreenLayer.ADDRESS
        frame.state.findState.active -> BrowserScreenLayer.FIND
        else -> page
    }
    val controls: List<ScreenControl> = when (frame.layer) {
        BrowserScreenLayer.FAILED -> listOf(
            layerButton(BROWSER_EDIT_ADDRESS, BrowserScreenLayer.ADDRESS) { setEditingOmnibox(true) },
        )
        BrowserScreenLayer.HOME, BrowserScreenLayer.PAGE -> buildList {
            add(layerButton(BROWSER_EDIT_ADDRESS, BrowserScreenLayer.ADDRESS) { setEditingOmnibox(true) })
            if (frame.state.privateTabs.isEmpty()) add(sheetButton(BROWSER_TABS, BrowserScreenLayer.TABS, BrowserSheet.TABS))
            add(sheetButton(BROWSER_MENU, BrowserScreenLayer.MENU, BrowserSheet.MENU))
            frame.search?.let { search ->
                add(search.fillField(BROWSER_HOME_SEARCH, uiState, ::replaceHomeQueryOnScreen))
                search.clearButton(uiState, ::replaceHomeQueryOnScreen)?.let(::add)
            }
        }
        BrowserScreenLayer.ADDRESS -> buildList {
            add(ScreenControl.Field(BROWSER_ADDRESS_FIELD) { value ->
                if (!current() || !safeAddressDraft(value, frame.visit.failed != null)) return@Field false
                updateOmniboxText(value)
                confirm { it.layer == BrowserScreenLayer.ADDRESS && it.state.omniboxText == value }
            })
            if (frame.state.omniboxText.isNotEmpty()) {
                add(ScreenControl.Button(BROWSER_CLEAR_ADDRESS) {
                    if (!current()) return@Button false
                    updateOmniboxText("")
                    confirm { it.layer == BrowserScreenLayer.ADDRESS && it.state.omniboxText.isEmpty() }
                })
            }
            add(ScreenControl.Button(BROWSER_CANCEL_EDITING) {
                if (!current()) return@Button false
                setEditingOmnibox(false)
                confirm { !it.state.isEditingOmnibox && (frame.visit.failed == null || it.layer == BrowserScreenLayer.FAILED) }
            })
        }
        BrowserScreenLayer.MENU -> buildList {
            add(sheetButton(BROWSER_CLOSE_MENU, uncovered, BrowserSheet.NONE))
            if (BROWSER_LIBRARY in frame.menuRows) {
                val section = frame.state.librarySection
                val layer = if (section == BrowserSheet.HISTORY) BrowserScreenLayer.HISTORY else BrowserScreenLayer.BOOKMARKS
                add(sheetButton(BROWSER_LIBRARY, layer, section))
            }
            if (BROWSER_NEW_TAB in frame.menuRows) add(newTabButton())
            if (BROWSER_FIND in frame.menuRows && frame.visit.committed != null) {
                add(layerButton(BROWSER_FIND, BrowserScreenLayer.FIND) { openFindInPage() })
            }
        }
        BrowserScreenLayer.TABS -> buildList {
            add(sheetButton(BROWSER_BACK_TO_PAGE, uncovered, BrowserSheet.NONE))
            add(newTabButton())
            for (card in frame.cards) {
                add(ScreenControl.Button(openTabLabel(card.position)) {
                    if (!current()) return@Button false
                    selectTab(card.tab.id)
                    val selected = uiState.value
                    frames.awaitSelection(selected, card.tab, card.page)?.takeIf { uiState.value === selected }
                })
            }
        }
        BrowserScreenLayer.BOOKMARKS, BrowserScreenLayer.HISTORY -> buildList {
            add(sheetButton(BROWSER_BACK_TO_PAGE, uncovered, BrowserSheet.NONE))
            add(sheetButton(BROWSER_BOOKMARKS, BrowserScreenLayer.BOOKMARKS, BrowserSheet.BOOKMARKS))
            add(sheetButton(BROWSER_HISTORY, BrowserScreenLayer.HISTORY, BrowserSheet.HISTORY))
            if (frame.state.libraryStatus == BrowserLibraryStatus.FAILED) {
                add(ScreenControl.Button("Retry") {
                    if (current()) retryLibraryControl(frame.state, frames) else false
                })
            }
        }
        BrowserScreenLayer.FIND -> buildList {
            add(ScreenControl.Field(BROWSER_FIND) { value ->
                if (!current() || value.isBlank() || BrowserPageTextSanitizer.sensitiveDraft(value)) return@Field false
                updateFindQuery(value)
                confirm { it.layer == BrowserScreenLayer.FIND && it.state.findState.query == value }
            })
            if (frame.state.canStepFind && frame.visit.committed != null && frame.state.statusBanner == null) {
                add(findStep(BROWSER_PREVIOUS_MATCH, false))
                add(findStep(BROWSER_NEXT_MATCH, true))
            }
            add(layerButton(BROWSER_CLOSE_FIND, page, ::closeFindInPage))
        }
    }
    val layer = if (frame.state.libraryStatus == BrowserLibraryStatus.FAILED &&
        (frame.layer == BrowserScreenLayer.BOOKMARKS || frame.layer == BrowserScreenLayer.HISTORY)
    ) "browser-library" else frame.layer.key
    return ScreenSurface(view = "browser", layer = layer, controls = controls)
}

internal suspend fun awaitTabChangeConfirmation(
    result: String,
    beforeActiveTabId: String,
    expected: BrowserUiState,
    retainedPage: (BrowserTab) -> RetainedPage?,
    awaitSelection: suspend (BrowserUiState, BrowserTab, RetainedPage) -> Boolean?,
    awaitDisplayed: suspend (BrowserUiState) -> Boolean,
): Boolean {
    if (result == "browser_tab_switch" && beforeActiveTabId != expected.activeTabId) {
        val tab = expected.activeTab ?: return false
        val page = retainedPage(tab)
        return if (page != null) {
            awaitSelection(expected, tab, page) == true
        } else {
            awaitDisplayed(expected)
        }
    }
    return awaitDisplayed(expected)
}

package ai.alphacompute.nativeapp.browser

import ai.alphacompute.nativeapp.common.screen.DrawnSearchPill
import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import ai.alphacompute.nativeapp.common.screen.SearchPillFrames
import kotlinx.coroutines.flow.MutableStateFlow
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
internal const val BROWSER_PREVIOUS_MATCH = "Previous match"
internal const val BROWSER_NEXT_MATCH = "Next match"
internal const val BROWSER_CLOSE_FIND = "Close find in page"

internal enum class BrowserScreenLayer(val key: String) {
    HOME("browser-home"),
    PAGE("browser-page"),
    ADDRESS("browser-address"),
    TABS("browser-tabs"),
    MENU("browser-menu"),
    BOOKMARKS("browser-bookmarks"),
    HISTORY("browser-history"),
    FIND("browser-find"),
}

internal data class BrowserVisit(val tabId: String, val committed: Long?)

class BrowserScreenFrame internal constructor(
    internal val state: BrowserUiState,
    internal val visit: BrowserVisit,
    internal val layer: BrowserScreenLayer,
    internal val search: DrawnSearchPill<BrowserUiState>?,
)

internal class BrowserScreenFrames {
    private val mounted = MutableStateFlow<BrowserScreenFrame?>(null)
    private var renderedState: BrowserUiState? = null
    private val covers = mutableSetOf<Any>()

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

    fun rendered(state: BrowserUiState) {
        renderedState = state
        updateFrame()
    }

    fun coverChanged(token: Any, mounted: Boolean) {
        if (mounted) covers.add(token) else covers.remove(token)
        updateFrame()
    }

    fun current(state: BrowserUiState): BrowserScreenFrame? {
        if (state !== renderedState) return null
        if (mounted.value?.layer == BrowserScreenLayer.HOME) updateFrame()
        return mounted.value
    }

    suspend fun confirm(
        origin: BrowserVisit,
        destination: BrowserVisit,
        matches: (BrowserScreenFrame) -> Boolean,
    ): Boolean? {
        val observed = mounted.first { frame ->
            frame == null || (frame.visit != origin && frame.visit != destination) ||
                (frame.visit == destination && matches(frame))
        }
        return if (observed != null && observed.visit == destination && matches(observed)) true else null
    }

    suspend fun confirmFindStep(origin: BrowserScreenFrame, seq: Long, ordinal: Int): Boolean? {
        val session = findSession
        val expected = origin.state.findState.copy(activeMatchOrdinal = ordinal, settledCommand = seq)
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
    }

    private fun screenFrame(state: BrowserUiState): BrowserScreenFrame? {
        val tab = state.activeTab ?: return null
        if (tab.isPrivate || tab.isLoading || tab.errorMessage != null || tab.pageTextSensitive ||
            (!tab.isBlank && (!tab.isSecure || tab.committedVisit == null || tab.classifiedVisit != tab.committedVisit ||
                BrowserUrlEngine.isSensitivePageUrl(tab.url))) ||
            (state.activeSheet == BrowserSheet.TABS && state.tabSwitcherPrivateFilter)
        ) return null
        val layer = when (state.activeSheet) {
            BrowserSheet.TABS -> BrowserScreenLayer.TABS
            BrowserSheet.MENU -> BrowserScreenLayer.MENU
            BrowserSheet.BOOKMARKS -> BrowserScreenLayer.BOOKMARKS
            BrowserSheet.HISTORY -> BrowserScreenLayer.HISTORY
            BrowserSheet.NONE -> when {
                state.isEditingOmnibox -> BrowserScreenLayer.ADDRESS
                state.findState.active -> BrowserScreenLayer.FIND
                tab.isBlank -> BrowserScreenLayer.HOME
                else -> BrowserScreenLayer.PAGE
            }
        }
        val search = home.capture(state.takeIf { layer == BrowserScreenLayer.HOME && tab.id == homeTabId })
        return mounted.value?.takeIf { it.state === state && it.search === search }
            ?: BrowserScreenFrame(state, BrowserVisit(tab.id, tab.committedVisit), layer, search)
    }
}

internal fun BrowserStore.browserScreenSurface(
    frame: BrowserScreenFrame,
    frames: BrowserScreenFrames,
    openSheet: (BrowserSheet) -> Unit,
    openNormalTab: () -> String,
): ScreenSurface {
    suspend fun confirm(test: (BrowserScreenFrame) -> Boolean): Boolean? = frames.confirm(frame.visit, frame.visit, test)

    fun layerButton(label: String, layer: BrowserScreenLayer, action: () -> Unit) =
        ScreenControl.Button(label) {
            action()
            confirm { it.layer == layer }
        }

    fun sheetButton(label: String, layer: BrowserScreenLayer, sheet: BrowserSheet) =
        layerButton(label, layer) { openSheet(sheet) }

    fun newTabButton() = ScreenControl.Button(BROWSER_NEW_TAB) {
        val newTabId = openNormalTab()
        frames.confirm(frame.visit, BrowserVisit(newTabId, null)) { it.layer == BrowserScreenLayer.ADDRESS }
    }

    fun findStep(label: String, forward: Boolean) = ScreenControl.Button(label) {
        val find = frame.state.findState
        val ordinal = when {
            forward && find.activeMatchOrdinal == find.numberOfMatches -> 1
            forward -> find.activeMatchOrdinal + 1
            find.activeMatchOrdinal == 1 -> find.numberOfMatches
            else -> find.activeMatchOrdinal - 1
        }
        findNext(forward)
        val command = uiState.value.activeTab?.lastCommand
        if (command != null && command.action == BrowserNavAction.FindNext(forward) && command.seq != find.settledCommand) {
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
        BrowserScreenLayer.HOME, BrowserScreenLayer.PAGE -> buildList {
            add(layerButton(BROWSER_EDIT_ADDRESS, BrowserScreenLayer.ADDRESS) { setEditingOmnibox(true) })
            add(sheetButton(BROWSER_TABS, BrowserScreenLayer.TABS, BrowserSheet.TABS))
            add(sheetButton(BROWSER_MENU, BrowserScreenLayer.MENU, BrowserSheet.MENU))
            frame.search?.let { search ->
                add(search.fillField(BROWSER_HOME_SEARCH, uiState, ::replaceHomeQueryOnScreen))
                search.clearButton(uiState, ::replaceHomeQueryOnScreen)?.let(::add)
            }
        }
        BrowserScreenLayer.ADDRESS -> buildList {
            add(ScreenControl.Field(BROWSER_ADDRESS_FIELD) { value ->
                updateOmniboxText(value)
                confirm { it.layer == BrowserScreenLayer.ADDRESS && it.state.omniboxText == value }
            })
            if (frame.state.omniboxText.isNotEmpty()) {
                add(ScreenControl.Button(BROWSER_CLEAR_ADDRESS) {
                    updateOmniboxText("")
                    confirm { it.layer == BrowserScreenLayer.ADDRESS && it.state.omniboxText.isEmpty() }
                })
            }
            add(ScreenControl.Button(BROWSER_CANCEL_EDITING) {
                setEditingOmnibox(false)
                confirm { !it.state.isEditingOmnibox }
            })
        }
        BrowserScreenLayer.MENU -> buildList {
            add(sheetButton(BROWSER_CLOSE_MENU, uncovered, BrowserSheet.NONE))
            add(sheetButton(BROWSER_LIBRARY, BrowserScreenLayer.BOOKMARKS, BrowserSheet.BOOKMARKS))
            add(newTabButton())
            if (frame.visit.committed != null) {
                add(layerButton(BROWSER_FIND, BrowserScreenLayer.FIND) { openFindInPage() })
            }
        }
        BrowserScreenLayer.TABS -> listOf(
            sheetButton(BROWSER_BACK_TO_PAGE, uncovered, BrowserSheet.NONE),
            newTabButton(),
        )
        BrowserScreenLayer.BOOKMARKS, BrowserScreenLayer.HISTORY -> listOf(
            sheetButton(BROWSER_BACK_TO_PAGE, uncovered, BrowserSheet.NONE),
            sheetButton(BROWSER_BOOKMARKS, BrowserScreenLayer.BOOKMARKS, BrowserSheet.BOOKMARKS),
            sheetButton(BROWSER_HISTORY, BrowserScreenLayer.HISTORY, BrowserSheet.HISTORY),
        )
        BrowserScreenLayer.FIND -> buildList {
            add(ScreenControl.Field(BROWSER_FIND) { value ->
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
    return ScreenSurface(view = "browser", layer = frame.layer.key, controls = controls)
}

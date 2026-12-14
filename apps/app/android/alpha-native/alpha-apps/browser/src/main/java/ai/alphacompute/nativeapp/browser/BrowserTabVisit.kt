package ai.alphacompute.nativeapp.browser

import ai.alphacompute.nativeapp.common.ipc.AlphaContextContract
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import java.util.Locale

// spec/app/browser/index.md, "Story: Let the agent open a page"
/** The foreground Browser owns tab selection. A review is valid only for the exact frame that was requested. */
internal class BrowserTabVisit private constructor(
    private val ticket: String,
    private val owner: ResidentSession,
    private val frame: BrowserScreenFrame,
) {
    private data class Request(val operation: String, val target: String?, val privateTab: Boolean)
    private data class Prepared(val request: Request, val destination: BrowserTab?)
    private var prepared: Prepared? = null
    private var spent = false

    companion object {
        fun bind(ticket: String, owner: ResidentSession, tab: String, revision: String, frame: BrowserScreenFrame?): BrowserTabVisit? {
            if (frame == null || frame.layer != BrowserScreenLayer.PAGE || frame.state.privateTabs.isNotEmpty()) return null
            val active = frame.state.activeTab ?: return null
            if (active.id != tab || active.pageTextRevision.toString() != revision || !active.canAskAlpha) return null
            return BrowserTabVisit(ticket, owner, frame)
        }

        private val filler = setOf("the", "tab", "www", "http", "https", "com", "org", "net")
        private val words = Regex("[\\p{L}\\p{N}]+")
        private fun terms(s: String) = words.findAll(s).map { it.value }.filterNot { it in filler }.toList()

        private fun match(state: BrowserUiState, raw: String): BrowserTab? {
            val needle = raw.lowercase(Locale.ROOT)
            val tabs = state.tabs
            if (needle.all(Char::isDigit)) return needle.toIntOrNull()?.let { tabs.getOrNull(it - 1) }
            if (needle == "next" || needle == "previous" || needle == "prev") {
                val index = tabs.indexOfFirst { it.id == state.activeTabId }
                if (index < 0 || tabs.size < 2) return null
                return tabs[(index + if (needle == "next") 1 else tabs.size - 1) % tabs.size]
            }
            val query = terms(needle)
            var best = 0
            var found: BrowserTab? = null
            for (tab in tabs) {
                val title = tab.publishedTitle.orEmpty().lowercase(Locale.ROOT)
                val address = AlphaContextContract.publishableHttpUrl(tab.url).orEmpty().lowercase(Locale.ROOT)
                val host = tab.displayHost.lowercase(Locale.ROOT)
                val labels = terms(host)
                val score = when {
                    needle == title || needle == address || needle == host -> 3
                    query.isEmpty() -> 0
                    query.all { it in labels } -> 2
                    query.all { it in title || it in address } -> 1
                    else -> 0
                }
                if (score > best) {
                    best = score
                    found = tab
                } else if (score == best) found = null
            }
            return found
        }
    }

    fun addressChanged(tabId: String) {
        if (frame.visit.tabId == tabId || prepared?.destination?.id == tabId) spent = true
    }

    fun change(
        store: BrowserStore,
        current: BrowserScreenFrame?,
        session: ResidentSession?,
        id: String,
        operation: String,
        target: String?,
        privateTab: Boolean,
        commit: Boolean,
        permitted: (BrowserTab) -> Boolean,
    ): Boolean {
        if (spent || ticket != id || session !== owner || current !== frame || store.uiState.value !== frame.state) return false
        val request = Request(operation, target, privateTab)
        val bound = prepared
        if ((bound != null && request != bound.request) || (commit && bound == null)) return false
        if (target != null && (target.isBlank() || target.length > 128 || target.any(Char::isISOControl))) return false
        val state = frame.state
        val active = state.activeTab ?: return false
        if (!permitted(active)) return false
        val destination = if (bound != null) bound.destination else when (operation) {
            "browser_tab_new" -> if (target == null) null else return false
            "browser_tab_close" -> if (privateTab) return false else if (target == null) active else match(state, target) ?: return false
            "browser_tab_switch" -> if (privateTab || target == null) return false else match(state, target)
            else -> return false
        }
        if (destination != null && !permitted(destination)) return false
        if (!commit) {
            if (bound == null) prepared = Prepared(request, destination)
            return true
        }
        spent = true
        return when (operation) {
            "browser_tab_new" -> store.openNewTab(isPrivate = privateTab) != null
            "browser_tab_close" -> {
                val tab = destination ?: return false
                store.closeTab(tab.id)
                store.uiState.value.tabs.none { it.id == tab.id }
            }
            else -> if (destination == null) {
                store.setActiveSheet(BrowserSheet.TABS)
                store.uiState.value.activeSheet == BrowserSheet.TABS
            } else {
                store.selectTab(destination.id)
                store.uiState.value.activeTabId == destination.id
            }
        }
    }
}

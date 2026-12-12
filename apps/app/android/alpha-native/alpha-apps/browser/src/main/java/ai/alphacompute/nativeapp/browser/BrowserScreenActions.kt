package ai.alphacompute.nativeapp.browser

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

internal const val BROWSER_OMNIBOX_LABEL = "Search or enter URL"

class BrowserScreenFrame internal constructor(
    internal val state: BrowserUiState,
    internal val frames: BrowserScreenFrames? = null,
)

internal class BrowserScreenFrames {
    private var current: BrowserScreenFrame? = null
    private val covers = mutableSetOf<Any>()
    private class LibraryDraw(val state: BrowserUiState) {
        val drawn = CompletableDeferred<BrowserScreenFrame?>()
    }
    private var waiting: LibraryDraw? = null

    suspend fun awaitLibrary(state: BrowserUiState): Boolean? {
        if (waiting != null || covers.isNotEmpty() || state.libraryStatus != BrowserLibraryStatus.READY ||
            (state.activeSheet != BrowserSheet.BOOKMARKS && state.activeSheet != BrowserSheet.HISTORY)
        ) return null
        val request = LibraryDraw(state)
        waiting = request
        return try {
            val frame = withTimeoutOrNull(750L) { request.drawn.await() } ?: return null
            yield() // Leave the draw callback before replying to the assistant.
            true.takeIf { current === frame }
        } finally {
            waiting = null
        }
    }

    fun libraryDrawn(state: BrowserUiState) {
        val request = waiting ?: return
        val rendered = current ?: return
        if (state === request.state && state === rendered.state) request.drawn.complete(rendered)
    }

    fun coverChanged(token: Any, mounted: Boolean) {
        if (mounted) covers.add(token) else covers.remove(token)
        capture(null)
    }

    fun capture(state: BrowserUiState?): BrowserScreenFrame? {
        if (state == null || covers.isNotEmpty()) {
            current = null
        } else if (current?.state !== state) {
            current = BrowserScreenFrame(state, this)
        }
        waiting?.let { if (it.state !== current?.state) it.drawn.complete(null) }
        return current
    }
}

internal fun BrowserStore.browserScreenSurface(
    frame: BrowserScreenFrame,
    onAskAlpha: () -> Boolean,
): ScreenSurface? {
    val state = frame.state
    val active = state.activeTab ?: return null
    if (state !== uiState.value || active.isPrivate || state.clearing || state.isEditingOmnibox) return null
    if (!active.isBlank && !active.canAskAlpha) return null
    fun sheet(label: String, next: BrowserSheet) = ScreenControl.Button(label) {
        if (uiState.value !== state) return@Button false
        setActiveSheet(next)
        uiState.value.activeSheet == next
    }
    if (state.activeSheet != BrowserSheet.NONE) {
        if (active.isBlank || state.findState.active) return null
        return when (state.activeSheet) {
            BrowserSheet.MENU -> ScreenSurface("browser", "browser-menu", listOf(
                sheet("Close menu", BrowserSheet.NONE),
                sheet("Library", state.librarySection),
                ScreenControl.Button("Find in page") {
                    if (uiState.value !== state) return@Button false
                    openFindInPage()
                    uiState.value.activeSheet == BrowserSheet.NONE && uiState.value.findState.active
                },
            ))
            BrowserSheet.BOOKMARKS, BrowserSheet.HISTORY -> ScreenSurface("browser", "browser-library", buildList {
                add(sheet("Back to page", BrowserSheet.NONE))
                add(sheet("Bookmarks", BrowserSheet.BOOKMARKS))
                add(sheet("History", BrowserSheet.HISTORY))
                if (state.libraryStatus == BrowserLibraryStatus.FAILED && frame.frames != null) {
                    add(ScreenControl.Button("Retry") { retryLibraryControl(state, frame.frames) })
                }
            })
            else -> null
        }
    }
    if (state.findState.active) {
        if (active.isBlank) return null
        return ScreenSurface("browser", "browser-find", listOf(
            ScreenControl.Field("Find in page") { value ->
                if (uiState.value !== state || value.isBlank() || BrowserPageTextSanitizer.sensitiveDraft(value)) {
                    return@Field false
                }
                updateFindQuery(value)
                uiState.value.findState.let { it.active && it.query == value }
            },
            ScreenControl.Button("Close find in page") {
                if (uiState.value !== state) return@Button false
                closeFindInPage()
                !uiState.value.findState.active
            },
        ))
    }

    val controls = buildList {
        add(
            ScreenControl.Field(BROWSER_OMNIBOX_LABEL) { value ->
                submitOmnibox(value)
            },
        )
        if (active.canGoBack) {
            add(
                ScreenControl.Button("Back") {
                    goBack()
                    true
                },
            )
        }
        if (active.canGoForward) {
            add(
                ScreenControl.Button("Forward") {
                    goForward()
                    true
                },
            )
        }
        if (active.url.isNotBlank()) {
            add(
                ScreenControl.Button(if (active.isLoading) "Stop" else "Reload") {
                    reloadOrStop()
                    true
                },
            )
            if (state.libraryStatus == BrowserLibraryStatus.READY) {
                add(
                    ScreenControl.Button(if (state.isCurrentPageBookmarked) "Remove bookmark" else "Bookmark page") {
                        if (uiState.value !== state) return@Button false
                        toggleBookmarkForActiveTab()
                        uiState.value.isCurrentPageBookmarked != state.isCurrentPageBookmarked
                    },
                )
            }
        }
        if (active.canAskAlpha) {
            add(sheet("Menu", BrowserSheet.MENU))
            add(
                ScreenControl.Button("Ask Alpha") {
                    onAskAlpha()
                },
            )
        }
        add(
            ScreenControl.Button("New tab") {
                val created = openNewTab(isPrivate = false)
                uiState.value.activeTabId == created
            },
        )
        add(
            ScreenControl.Button("Tabs") {
                setActiveSheet(BrowserSheet.TABS)
                uiState.value.activeSheet == BrowserSheet.TABS
            },
        )
    }
    return ScreenSurface(
        view = "browser",
        layer = if (active.isBlank) "browser-home" else "browser-page",
        controls = controls,
    )
}

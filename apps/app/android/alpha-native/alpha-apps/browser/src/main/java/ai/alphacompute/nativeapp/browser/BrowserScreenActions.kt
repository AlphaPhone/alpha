package ai.alphacompute.nativeapp.browser

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface

internal const val BROWSER_OMNIBOX_LABEL = "Search or enter URL"

class BrowserScreenFrame internal constructor(
    internal val state: BrowserUiState,
)

internal class BrowserScreenFrames {
    private var current: BrowserScreenFrame? = null
    private val covers = mutableSetOf<Any>()

    fun coverChanged(token: Any, mounted: Boolean) {
        if (mounted) covers.add(token) else covers.remove(token)
        current = null
    }

    fun capture(state: BrowserUiState?): BrowserScreenFrame? {
        if (state == null || covers.isNotEmpty()) {
            current = null
        } else if (current?.state !== state) {
            current = BrowserScreenFrame(state)
        }
        return current
    }
}

internal fun BrowserStore.browserScreenSurface(
    frame: BrowserScreenFrame,
    onAskAlpha: () -> Boolean,
): ScreenSurface? {
    val state = frame.state
    val active = state.activeTab ?: return null
    if (active.isPrivate || state.clearing) return null
    if (state.activeSheet != BrowserSheet.NONE) {
        return ScreenSurface(
            view = "browser",
            layer = "browser-${state.activeSheet.name.lowercase()}",
            controls = listOf(
                ScreenControl.Button("Close") {
                    setActiveSheet(BrowserSheet.NONE)
                    uiState.value.activeSheet == BrowserSheet.NONE
                },
            ),
        )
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
            add(
                ScreenControl.Button(if (state.isCurrentPageBookmarked) "Remove bookmark" else "Bookmark page") {
                    toggleBookmarkForActiveTab()
                    true
                },
            )
        }
        if (active.canAskAlpha) {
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

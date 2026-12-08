package ai.alphacompute.nativeapp.browser

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout

class BrowserWebViewPool(
    private val context: Context,
    private val onPageStarted: (tabId: String, url: String) -> Unit,
    private val onProgressChanged: (tabId: String, progress: Int) -> Unit,
    private val onTitleChanged: (tabId: String, title: String) -> Unit,
    private val onPageFinished: (tabId: String, url: String, title: String?, canGoBack: Boolean, canGoForward: Boolean) -> Unit,
    private val onNavigationError: (tabId: String, description: String) -> Unit,
    private val onFindMatches: (activeOrdinal: Int, totalMatches: Int) -> Unit,
    private val onExternalScheme: (uri: Uri) -> Unit,
) {
    private data class ManagedWebView(
        val webView: WebView,
        val defaultUserAgent: String,
        val isPrivate: Boolean,
        var isDesktopMode: Boolean = false,
        var lastExecutedCommandSeq: Long = 0L,
    )

    private val entries = LinkedHashMap<String, ManagedWebView>()

    fun attachTabToContainer(container: FrameLayout, tab: BrowserTab) {
        val managed = entries.getOrPut(tab.id) { createManagedWebView(tab) }
        applyCookiePolicy(tab.isPrivate)
        applyDesktopMode(managed, tab.isDesktopMode)

        if (managed.webView.parent !== container) {
            (managed.webView.parent as? ViewGroup)?.removeView(managed.webView)
            container.removeAllViews()
            container.addView(
                managed.webView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        }

        val cmd = tab.lastCommand
        if (cmd != null && cmd.seq > managed.lastExecutedCommandSeq) {
            managed.lastExecutedCommandSeq = cmd.seq
            executeCommand(managed.webView, cmd.action)
        }
    }

    fun pruneClosedTabs(liveTabIds: Set<String>) {
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val (tabId, managed) = iterator.next()
            if (tabId !in liveTabIds) {
                destroyManaged(managed)
                iterator.remove()
            }
        }
    }

    fun clearPrivateSessionData() {
        entries.values.filter { it.isPrivate }.forEach { managed ->
            managed.webView.clearCache(true)
            managed.webView.clearHistory()
            managed.webView.clearFormData()
        }
        runCatching {
            val cm = CookieManager.getInstance()
            cm.removeSessionCookies(null)
            cm.flush()
        }
    }

    fun clearAllBrowsingData() {
        entries.values.forEach { managed ->
            managed.webView.clearCache(true)
            managed.webView.clearHistory()
            managed.webView.clearFormData()
        }
        runCatching {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies(null)
            cm.flush()
        }
        runCatching {
            WebStorage.getInstance().deleteAllData()
        }
    }

    fun onPause() {
        entries.values.forEach { it.webView.onPause() }
    }

    fun onResume() {
        entries.values.forEach { it.webView.onResume() }
    }

    fun destroyAll() {
        entries.values.forEach(::destroyManaged)
        entries.clear()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createManagedWebView(tab: BrowserTab): ManagedWebView {
        val webView = WebView(context).apply {
            setBackgroundColor(Color.BLACK)
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = !tab.isPrivate
                allowFileAccess = false
                allowContentAccess = false
                @Suppress("DEPRECATION")
                allowFileAccessFromFileURLs = false
                @Suppress("DEPRECATION")
                allowUniversalAccessFromFileURLs = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                safeBrowsingEnabled = true
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                builtInZoomControls = true
                displayZoomControls = false
                loadWithOverviewMode = true
                useWideViewPort = true
                cacheMode = if (tab.isPrivate) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
                @Suppress("DEPRECATION")
                saveFormData = false
            }

            runCatching {
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
            }

            setFindListener { activeMatchOrdinal, numberOfMatches, isDoneCounting ->
                if (isDoneCounting) {
                    val ordinal = if (numberOfMatches > 0) activeMatchOrdinal + 1 else 0
                    onFindMatches(ordinal, numberOfMatches)
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    onProgressChanged(tab.id, newProgress)
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    if (!title.isNullOrBlank()) {
                        onTitleChanged(tab.id, title)
                    }
                }
            }

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): Boolean {
                    val rawUrl = request?.url?.toString().orEmpty()
                    return when (BrowserUrlEngine.classifyNavigationUrl(rawUrl)) {
                        WebNavigationPolicy.ALLOW_IN_WEBVIEW -> false
                        WebNavigationPolicy.EXTERNAL_HANDOFF -> {
                            request?.url?.let(onExternalScheme)
                            true
                        }
                        WebNavigationPolicy.BLOCK -> {
                            onNavigationError(tab.id, "Blocked unsafe navigation target.")
                            true
                        }
                    }
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    if (!url.isNullOrBlank()) {
                        onPageStarted(tab.id, url)
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    onPageFinished(
                        tab.id,
                        url.orEmpty(),
                        view?.title,
                        view?.canGoBack() == true,
                        view?.canGoForward() == true,
                    )
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?,
                ) {
                    if (request?.isForMainFrame == true) {
                        val desc = error?.description?.toString().orEmpty()
                        onNavigationError(tab.id, desc.ifBlank { "Unable to reach page." })
                    }
                }
            }
        }

        val defaultUa = webView.settings.userAgentString.orEmpty()
        return ManagedWebView(
            webView = webView,
            defaultUserAgent = defaultUa,
            isPrivate = tab.isPrivate,
            isDesktopMode = tab.isDesktopMode,
        ).also { managed ->
            applyDesktopMode(managed, tab.isDesktopMode)
        }
    }

    private fun applyCookiePolicy(isPrivate: Boolean) {
        runCatching {
            CookieManager.getInstance().setAcceptCookie(!isPrivate)
        }
    }

    private fun applyDesktopMode(managed: ManagedWebView, desktop: Boolean) {
        if (managed.isDesktopMode == desktop && managed.webView.settings.userAgentString.isNotEmpty()) {
            return
        }
        managed.isDesktopMode = desktop
        managed.webView.settings.userAgentString = if (desktop) {
            BrowserUrlEngine.DESKTOP_USER_AGENT
        } else {
            managed.defaultUserAgent
        }
    }

    private fun executeCommand(webView: WebView, action: BrowserNavAction) {
        when (action) {
            is BrowserNavAction.LoadUrl -> {
                val safe = BrowserUrlEngine.sanitizeWebUrl(action.url) ?: return
                webView.loadUrl(safe)
            }
            BrowserNavAction.GoBack -> if (webView.canGoBack()) webView.goBack()
            BrowserNavAction.GoForward -> if (webView.canGoForward()) webView.goForward()
            BrowserNavAction.Reload -> webView.reload()
            BrowserNavAction.Stop -> webView.stopLoading()
            is BrowserNavAction.FindInPage -> {
                if (action.query.isBlank()) {
                    webView.clearMatches()
                    onFindMatches(0, 0)
                } else {
                    webView.findAllAsync(action.query)
                }
            }
            is BrowserNavAction.FindNext -> webView.findNext(action.forward)
            BrowserNavAction.ClearFind -> {
                webView.clearMatches()
                onFindMatches(0, 0)
            }
        }
    }

    private fun destroyManaged(managed: ManagedWebView) {
        (managed.webView.parent as? ViewGroup)?.removeView(managed.webView)
        managed.webView.stopLoading()
        if (managed.isPrivate) {
            managed.webView.clearCache(true)
            managed.webView.clearHistory()
            managed.webView.clearFormData()
        }
        managed.webView.destroy()
    }

    companion object {
        fun launchSafeExternalScheme(context: Context, uri: Uri) {
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(intent) }
        }
    }
}

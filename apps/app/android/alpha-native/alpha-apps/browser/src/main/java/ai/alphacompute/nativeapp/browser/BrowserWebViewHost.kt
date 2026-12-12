package ai.alphacompute.nativeapp.browser

import ai.alphacompute.nativeapp.common.ipc.AlphaContextContract
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.view.View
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class ExtractedPagePayload(
    val text: String,
    val truncated: Boolean,
    val sensitiveWithheld: Boolean,
)

object BrowserAutofillPolicy {
    fun importantForAutofill(isPrivate: Boolean): Int =
        if (isPrivate) {
            View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        } else {
            View.IMPORTANT_FOR_AUTOFILL_AUTO
        }
}

object BrowserPageExtractionCodec {
    const val HYDRATION_RETRY_DELAY_MS: Long = 450L

    val PAGE_TEXT_EXTRACTION_SCRIPT: String = """
        (()=>{
          const deadline=performance.now()+300,late=()=>performance.now()>deadline;
          if(!['text/html','application/xhtml+xml','text/plain'].includes(document.contentType||'')){
            return {text:'',truncated:false};
          }
          const shown=e=>{
            if(!e)return false;
            if(e.checkVisibility&&!e.checkVisibility({checkOpacity:true,checkVisibilityCSS:true}))return false;
            const s=getComputedStyle(e);
            if(s.display==='none'||s.visibility!=='visible'||Number(s.opacity)===0)return false;
            return Array.from(e.getClientRects()).some(r=>r.width>1&&r.height>1);
          };
          const sensitiveField=/(?:^|[^a-z0-9])(?:otp|totp|mfa|2fa|cvc|cvv|csc)(?:$|[^a-z0-9])|password|passcode|one[\s_-]*time|verification[\s_-]*code|security[\s_-]*code|auth(?:entication)?[\s_-]*code|cc-(?:number|csc|exp)|card[\s_-]*number/i;
          let count=0;
          for(const input of document.querySelectorAll('input')){
            if(++count>1500||late())return {withheld:'sensitive-page'};
            const type=(input.getAttribute('type')||'text').toLowerCase();
            if(type==='hidden')continue;
            const labels=['autocomplete','id','name','aria-label','placeholder'].map(a=>String(input.getAttribute(a)||'')).join(' ');
            if((type==='password'||sensitiveField.test(labels))&&shown(input)){
              return {withheld:'sensitive-page'};
            }
          }
          const regions=[...document.querySelectorAll('main,[role="main"]')].filter(shown);
          const root=regions.length===1?regions[0]:document.body;
          if(!root)return {text:'',truncated:false};
          const raw=String(root.innerText||'');
          const cap=8000;
          const truncated=raw.length>cap;
          return {text:truncated?raw.slice(0,cap):raw,truncated};
        })()
    """.trimIndent()

    fun parseEvaluateJavascriptResult(rawResult: String?): ExtractedPagePayload? {
        val trimmed = rawResult?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed == "null" || trimmed == "undefined") return null
        val json = if (trimmed.startsWith('"') && trimmed.endsWith('"') && trimmed.length >= 2) {
            decodeJsonStringLiteral(trimmed) ?: return null
        } else {
            trimmed
        }
        val cleanJson = json.trim()
        if (!cleanJson.startsWith('{') || !cleanJson.endsWith('}')) return null
        val withheld = extractStringValue(cleanJson, "withheld")
        if (withheld == "sensitive-page") {
            return ExtractedPagePayload(text = "", truncated = false, sensitiveWithheld = true)
        }
        val text = extractStringValue(cleanJson, "text") ?: return null
        val truncated = extractBooleanValue(cleanJson, "truncated") ?: false
        return ExtractedPagePayload(text = text, truncated = truncated, sensitiveWithheld = false)
    }

    private fun extractStringValue(json: String, key: String): String? {
        val needle = "\"$key\""
        var i = 0
        while (i < json.length) {
            if (json[i] == '"') {
                val end = findStringEnd(json, i)
                if (end < 0) return null
                val token = json.substring(i, end + 1)
                var j = end + 1
                while (j < json.length && json[j].isWhitespace()) j += 1
                if (j < json.length && json[j] == ':') {
                    j += 1
                    while (j < json.length && json[j].isWhitespace()) j += 1
                    if (token == needle && j < json.length && json[j] == '"') {
                        val valEnd = findStringEnd(json, j)
                        if (valEnd < 0) return null
                        return decodeJsonStringLiteral(json.substring(j, valEnd + 1))
                    }
                    i = j
                    continue
                }
                i = end + 1
            } else {
                i += 1
            }
        }
        return null
    }

    private fun extractBooleanValue(json: String, key: String): Boolean? {
        val pattern = Regex(""""${Regex.escape(key)}"\s*:\s*(true|false)""")
        val match = pattern.find(json) ?: return null
        return match.groupValues[1] == "true"
    }

    private fun findStringEnd(raw: String, openQuote: Int): Int {
        var i = openQuote + 1
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '\\') {
                i += 2
            } else if (ch == '"') {
                return i
            } else {
                i += 1
            }
        }
        return -1
    }

    private fun decodeJsonStringLiteral(literal: String): String? {
        if (literal.length < 2 || literal.first() != '"' || literal.last() != '"') return null
        val out = StringBuilder(literal.length - 2)
        var i = 1
        val end = literal.length - 1
        while (i < end) {
            val ch = literal[i]
            if (ch != '\\') {
                out.append(ch)
                i += 1
                continue
            }
            if (i + 1 >= end) return null
            when (val esc = literal[i + 1]) {
                '"' -> { out.append('"'); i += 2 }
                '\\' -> { out.append('\\'); i += 2 }
                '/' -> { out.append('/'); i += 2 }
                'b' -> { out.append('\b'); i += 2 }
                'f' -> { out.append('\u000C'); i += 2 }
                'n' -> { out.append('\n'); i += 2 }
                'r' -> { out.append('\r'); i += 2 }
                't' -> { out.append('\t'); i += 2 }
                'u' -> {
                    if (i + 6 > end) return null
                    val code = literal.substring(i + 2, i + 6).toIntOrNull(16) ?: return null
                    out.append(code.toChar())
                    i += 6
                }
                else -> { out.append(esc); i += 2 }
            }
        }
        return out.toString()
    }
}

class BrowserWebViewPool(
    private val context: Context,
    private val onPageStarted: (tabId: String, url: String) -> Unit,
    private val onProgressChanged: (tabId: String, progress: Int) -> Unit,
    private val onTitleChanged: (tabId: String, title: String) -> Unit,
    private val onPageFinished: (tabId: String, url: String, title: String?, canGoBack: Boolean, canGoForward: Boolean) -> Unit,
    private val onNavigationError: (tabId: String, description: String) -> Unit,
    private val onFindMatches: (tabId: String, seq: Long, activeOrdinal: Int, totalMatches: Int) -> Unit,
    private val onExternalScheme: (uri: Uri) -> Boolean,
    private val onPageTextExtracted: (tabId: String, url: String, text: String, truncated: Boolean, sensitiveWithheld: Boolean) -> Unit = { _, _, _, _, _ -> },
) {
    private data class ManagedWebView(
        val webView: WebView,
        val mobileUserAgent: String,
        val isPrivate: Boolean,
        var isDesktopMode: Boolean = false,
        var lastExecutedCommandSeq: Long = 0L,
        var navigationGen: Long = 0L,
        var runningFind: Long? = null,
        var queuedFind: BrowserNavCommand? = null,
    )

    private val entries = LinkedHashMap<String, ManagedWebView>()
    private val faviconCache = BrowserFaviconCache(context)
    private val _thumbnails = MutableStateFlow<Map<String, Bitmap>>(emptyMap())
    val thumbnails: StateFlow<Map<String, Bitmap>> = _thumbnails.asStateFlow()
    val faviconsByHost: StateFlow<Map<String, Bitmap>> = faviconCache.faviconsByHost

    fun ensureFaviconForUrl(rawUrl: String) {
        faviconCache.ensureFavicon(rawUrl)
    }

    fun captureThumbnail(tabId: String) {
        val managed = entries[tabId] ?: return
        if (managed.isPrivate) return
        val webView = managed.webView
        val w = webView.width
        val h = webView.height
        if (w <= 0 || h <= 0) return
        val targetW = 360
        val targetH = ((targetW.toFloat() * h.toFloat()) / w.toFloat()).toInt().coerceIn(240, 520)
        runCatching {
            val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val scale = targetW.toFloat() / w.toFloat()
            canvas.scale(scale, scale)
            canvas.translate(-webView.scrollX.toFloat(), -webView.scrollY.toFloat())
            webView.draw(canvas)
            _thumbnails.update { current -> current + (tabId to bmp) }
        }
    }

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
            executeCommand(managed, cmd)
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
        _thumbnails.update { current -> current.filterKeys { it in liveTabIds } }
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
        _thumbnails.value = emptyMap()
        faviconCache.close()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createManagedWebView(tab: BrowserTab): ManagedWebView {
        val webView = WebView(context).apply {
            setBackgroundColor(Color.BLACK)
            importantForAutofill = BrowserAutofillPolicy.importantForAutofill(tab.isPrivate)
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
                if (!isDoneCounting) return@setFindListener
                val managed = entries[tab.id]?.takeIf { it.webView === this } ?: return@setFindListener
                val seq = managed.runningFind ?: return@setFindListener
                managed.runningFind = null
                val queued = managed.queuedFind
                managed.queuedFind = null
                if (queued != null) {
                    executeCommand(managed, queued)
                } else {
                    val ordinal = if (numberOfMatches > 0) activeMatchOrdinal + 1 else 0
                    onFindMatches(tab.id, seq, ordinal, numberOfMatches)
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

                override fun onReceivedIcon(view: WebView?, icon: Bitmap?) {
                    if (!tab.isPrivate && icon != null) {
                        val pageUrl = view?.url.orEmpty()
                        if (pageUrl.isNotBlank()) {
                            faviconCache.recordBitmap(pageUrl, icon)
                        }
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
                            val uri = request?.url ?: return true
                            if (request.isForMainFrame == false) return true
                            val launched = onExternalScheme(uri)
                            if (BrowserUrlEngine.isAlphaAppLinkCallback(rawUrl)) launched else true
                        }
                        WebNavigationPolicy.BLOCK -> {
                            onNavigationError(tab.id, "Blocked unsafe navigation target.")
                            true
                        }
                    }
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    entries[tab.id]?.let {
                        it.navigationGen += 1L
                        it.runningFind = null
                        it.queuedFind = null
                    }
                    if (!url.isNullOrBlank()) {
                        onPageStarted(tab.id, url)
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    val managed = entries[tab.id]
                    val expectedGen = if (managed != null) {
                        managed.navigationGen += 1L
                        managed.navigationGen
                    } else {
                        0L
                    }
                    val finishedUrl = url.orEmpty()
                    onPageFinished(
                        tab.id,
                        finishedUrl,
                        view?.title,
                        view?.canGoBack() == true,
                        view?.canGoForward() == true,
                    )
                    if (!tab.isPrivate && managed != null && view != null && finishedUrl.isNotBlank()) {
                        view.postDelayed({ captureThumbnail(tab.id) }, 250L)
                        view.postDelayed({ captureThumbnail(tab.id) }, 900L)
                        runCatching {
                            view.evaluateJavascript(BrowserFaviconCodec.FAVICON_URL_EXTRACTION_SCRIPT) { raw ->
                                val iconUrl = BrowserFaviconCodec.parseExtractedFaviconUrl(raw)
                                faviconCache.ensureFavicon(finishedUrl, iconUrl)
                            }
                        }
                    }
                    if (!tab.isPrivate &&
                        managed != null &&
                        view != null &&
                        finishedUrl.isNotBlank() &&
                        BrowserUrlEngine.isEligibleForPageTextExtraction(finishedUrl)
                    ) {
                        extractVisiblePageText(
                            managed = managed,
                            tabId = tab.id,
                            expectedUrl = finishedUrl,
                            expectedGen = expectedGen,
                            allowHydrationRetry = true,
                        )
                    }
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

        val mobileUa = BrowserUrlEngine.sanitizeMobileUserAgent(webView.settings.userAgentString)
        return ManagedWebView(
            webView = webView,
            mobileUserAgent = mobileUa,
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
        val targetUa = if (desktop) {
            BrowserUrlEngine.DESKTOP_USER_AGENT
        } else {
            managed.mobileUserAgent
        }
        if (managed.isDesktopMode == desktop && managed.webView.settings.userAgentString == targetUa) {
            return
        }
        managed.isDesktopMode = desktop
        managed.webView.settings.userAgentString = targetUa
    }

    private fun executeCommand(managed: ManagedWebView, command: BrowserNavCommand) {
        val webView = managed.webView
        val action = command.action
        if (action is BrowserNavAction.FindInPage || action is BrowserNavAction.FindNext || action == BrowserNavAction.ClearFind) {
            if (managed.runningFind != null) {
                managed.queuedFind = command
                return
            }
        } else {
            managed.queuedFind = null
        }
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
                } else {
                    managed.runningFind = command.seq
                    webView.findAllAsync(action.query)
                }
            }
            is BrowserNavAction.FindNext -> {
                managed.runningFind = command.seq
                webView.findNext(action.forward)
            }
            BrowserNavAction.ClearFind -> webView.clearMatches()
        }
    }

    private fun extractVisiblePageText(
        managed: ManagedWebView,
        tabId: String,
        expectedUrl: String,
        expectedGen: Long,
        allowHydrationRetry: Boolean,
    ) {
        if (entries[tabId] !== managed || managed.isPrivate || managed.navigationGen != expectedGen) return
        val expectedCanonical = AlphaContextContract.canonicalHttpUrl(expectedUrl) ?: return
        if (!BrowserUrlEngine.isEligibleForPageTextExtraction(expectedCanonical)) return
        val webView = managed.webView
        runCatching {
            webView.evaluateJavascript(BrowserPageExtractionCodec.PAGE_TEXT_EXTRACTION_SCRIPT) { raw ->
                if (entries[tabId] !== managed || managed.isPrivate || managed.navigationGen != expectedGen) return@evaluateJavascript
                val currentUrl = webView.url
                if (currentUrl != null && AlphaContextContract.canonicalHttpUrl(currentUrl) != expectedCanonical) {
                    return@evaluateJavascript
                }
                val parsed = BrowserPageExtractionCodec.parseEvaluateJavascriptResult(raw) ?: return@evaluateJavascript
                if (parsed.sensitiveWithheld) {
                    onPageTextExtracted(tabId, expectedCanonical, "", false, true)
                    return@evaluateJavascript
                }
                if (parsed.text.isBlank() && allowHydrationRetry) {
                    webView.postDelayed(
                        {
                            extractVisiblePageText(
                                managed = managed,
                                tabId = tabId,
                                expectedUrl = expectedCanonical,
                                expectedGen = expectedGen,
                                allowHydrationRetry = false,
                            )
                        },
                        BrowserPageExtractionCodec.HYDRATION_RETRY_DELAY_MS,
                    )
                    return@evaluateJavascript
                }
                onPageTextExtracted(tabId, expectedCanonical, parsed.text, parsed.truncated, false)
            }
        }
    }

    private fun destroyManaged(managed: ManagedWebView) {
        managed.navigationGen += 1L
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
        fun launchSafeExternalScheme(context: Context, uri: Uri): Boolean {
            val rawUrl = uri.toString()
            if (BrowserUrlEngine.classifyNavigationUrl(rawUrl) != WebNavigationPolicy.EXTERNAL_HANDOFF) {
                return false
            }
            val targetPackage = BrowserUrlEngine.targetPackageForExternalHandoff(rawUrl)
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (targetPackage != null) {
                    setPackage(targetPackage)
                }
            }
            if (targetPackage != null && intent.resolveActivity(context.packageManager) == null) {
                return false
            }
            return runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
        }
    }
}

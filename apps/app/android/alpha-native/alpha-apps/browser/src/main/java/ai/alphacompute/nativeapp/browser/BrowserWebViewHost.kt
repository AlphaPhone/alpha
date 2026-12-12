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
import androidx.webkit.ProfileStore
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import org.json.JSONTokener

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
    private val fieldChecks = """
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
    """.trimIndent()

    val PAGE_FIELD_CHECK_SCRIPT = fieldChecks + "\nreturn {text:'',truncated:false};\n})()"

    val PAGE_TEXT_EXTRACTION_SCRIPT = fieldChecks + "\n" + """
          const regions=[...document.querySelectorAll('main,[role="main"]')].filter(shown);
          const root=regions.length===1?regions[0]:document.body;
          if(!root)return {text:'',truncated:false};
          const omit='input,select,textarea,button,form,iframe,frame,nav,script,style,noscript,template,'+
                     '[hidden],[aria-hidden="true"],[contenteditable],[role="navigation"],[role="textbox"]';
          const visible=document.createTreeWalker(root,NodeFilter.SHOW_TEXT);
          const lines=[],cap=${BrowserPageTextSanitizer.MAX_SCAN_CHARS};
          let length=0,visited=0;
          for(let node;node=visible.nextNode();){
            if(++visited>10000||late())return {withheld:'sensitive-page'};
            const parent=node.parentElement;
            if(!parent||parent.closest(omit)||parent.isContentEditable||!shown(parent))continue;
            const text=node.data.trim();
            if(!text)continue;
            length+=text.length+(lines.length?1:0);
            if(length>cap)return {withheld:'sensitive-page'};
            lines.push(text);
          }
          if(late())return {withheld:'sensitive-page'};
          return {text:lines.join('\n'),truncated:false};
        })()
    """.trimIndent()

    fun completeScan(rawResult: String?): ExtractedPagePayload? =
        parseEvaluateJavascriptResult(rawResult)?.takeUnless { it.truncated }

    fun parseEvaluateJavascriptResult(rawResult: String?): ExtractedPagePayload? {
        if (rawResult.isNullOrBlank() || rawResult.length > 65_536) return null
        fun decode(value: String): Any? = runCatching {
            val tokens = JSONTokener(value)
            tokens.nextValue().takeIf { tokens.nextClean() == '\u0000' }
        }.getOrNull()
        val raw = decode(rawResult)
        val json = (if (raw is String) decode(raw) else raw) as? JSONObject ?: return null
        if (json.has("withheld")) {
            if (json.opt("withheld") != "sensitive-page") return null
            return ExtractedPagePayload(text = "", truncated = false, sensitiveWithheld = true)
        }
        val text = json.opt("text") as? String ?: return null
        val truncated = json.opt("truncated") as? Boolean ?: return null
        if (text.length > BrowserPageTextSanitizer.MAX_SCAN_CHARS || json.length() != 2) return null
        return ExtractedPagePayload(text, truncated, false)
    }
}

class BrowserWebViewPool(
    private val context: Context,
    private val onPageStarted: (tabId: String, url: String) -> Unit,
    private val onProgressChanged: (tabId: String, progress: Int) -> Unit,
    private val onTitleChanged: (tabId: String, title: String) -> Unit,
    private val onPageFinished: (tabId: String, url: String, title: String?, canGoBack: Boolean, canGoForward: Boolean) -> Unit,
    private val onNavigationError: (tabId: String, description: String) -> Unit,
    private val onFindMatches: (tabId: String, commandSeq: Long, activeOrdinal: Int, totalMatches: Int) -> Unit,
    private val onExternalScheme: (tabId: String, uri: Uri) -> Boolean,
    private val onPageTextExtracted: (tabId: String, url: String, text: String, truncated: Boolean, sensitiveWithheld: Boolean) -> Unit = { _, _, _, _, _ -> },
) {
    private data class ManagedWebView(
        val webView: WebView,
        val mobileUserAgent: String,
        val isPrivate: Boolean,
        var isDesktopMode: Boolean = false,
        var lastExecutedCommandSeq: Long = 0L,
        var findSeq: Long? = null,
        var navigationGen: Long = 0L,
    )

    private val entries = LinkedHashMap<String, ManagedWebView>()
    private var privateProfile: String? = null

    init {
        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                val profiles = ProfileStore.getInstance()
                profiles.allProfileNames.filter { it.startsWith(PRIVATE_PREFIX) && it !in activeProfiles }
                    .forEach { name -> runCatching { profiles.deleteProfile(name) } }
            }
        }
    }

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

    fun attachTabToContainer(container: FrameLayout, tab: BrowserTab, find: FindInPageState) {
        val managed = entries.getOrPut(tab.id) {
            createManagedWebView(tab) ?: run {
                container.removeAllViews()
                onNavigationError(tab.id, "Private browsing unavailable. Update Android System WebView and try again.")
                return
            }
        }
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

        if (!find.active || find.query.isBlank()) clearFind(managed)
        val cmd = tab.lastCommand
        if (cmd != null && cmd.seq > managed.lastExecutedCommandSeq) {
            managed.lastExecutedCommandSeq = cmd.seq
            executeCommand(tab.id, managed, cmd, find)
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
        if (entries.values.none { it.isPrivate }) releasePrivateProfile()
    }

    private fun releasePrivateProfile(): Boolean {
        val name = privateProfile ?: return true
        privateProfile = null
        activeProfiles.remove(name)
        return runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) &&
                ProfileStore.getInstance().deleteProfile(name)
        }.getOrDefault(false)
    }

    fun clearAllBrowsingData(onComplete: (Boolean) -> Unit) {
        val cacheCleared = runCatching {
            entries.values.filterNot { it.isPrivate }.forEach {
                it.webView.stopLoading()
                it.webView.clearCache(true)
                it.webView.clearHistory()
                it.webView.clearFormData()
            }
            if (entries.values.none { !it.isPrivate }) {
                val scratch = WebView(context)
                try {
                    scratch.clearCache(true)
                } finally {
                    scratch.destroy()
                }
            }
        }.isSuccess
        val normalIds = entries.filterValues { !it.isPrivate }.keys
        normalIds.forEach { entries.remove(it)?.let(::destroyManaged) }
        _thumbnails.value = emptyMap()
        val faviconsCleared = faviconCache.clear()
        val ok = cacheCleared && faviconsCleared
        runCatching {
            val storage = WebStorage.getInstance()
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
                WebStorageCompat.deleteBrowsingData(storage) { onComplete(ok) }
            } else {
                storage.deleteAllData()
                val cookies = CookieManager.getInstance()
                cookies.removeAllCookies {
                    onComplete(ok && runCatching { cookies.flush() }.isSuccess)
                }
            }
        }.onFailure { onComplete(false) }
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
        releasePrivateProfile()
        faviconCache.close()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createManagedWebView(tab: BrowserTab): ManagedWebView? {
        val webView = WebView(context).apply {
            if (tab.isPrivate) {
                val name = privateProfile ?: (PRIVATE_PREFIX + UUID.randomUUID()).also {
                    privateProfile = it
                    activeProfiles.add(it)
                }
                val attached = runCatching {
                    if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return@runCatching false
                    WebViewCompat.setProfile(this, name)
                    true
                }.getOrDefault(false)
                if (!attached) {
                    destroy()
                    if (entries.values.none { it.isPrivate }) releasePrivateProfile()
                    return null
                }
            }
            setBackgroundColor(Color.BLACK)
            importantForAutofill = BrowserAutofillPolicy.importantForAutofill(tab.isPrivate)
            if (tab.isPrivate && android.os.Build.VERSION.SDK_INT >= 30) {
                importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
            }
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

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    if (entries[tab.id]?.webView === view) onProgressChanged(tab.id, newProgress)
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    if (!title.isNullOrBlank() && entries[tab.id]?.webView === view) {
                        onTitleChanged(tab.id, title)
                    }
                }

                override fun onReceivedIcon(view: WebView?, icon: Bitmap?) {
                    if (!tab.isPrivate && icon != null && entries[tab.id]?.webView === view) {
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
                            if (entries[tab.id]?.webView !== view) return true
                            val launched = onExternalScheme(tab.id, uri)
                            if (BrowserUrlEngine.isAlphaAppLinkCallback(rawUrl)) launched else true
                        }
                        WebNavigationPolicy.BLOCK -> {
                            onNavigationError(tab.id, "Blocked unsafe navigation target.")
                            true
                        }
                    }
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    val current = entries[tab.id]?.takeIf { it.webView === view } ?: return
                    current.navigationGen += 1L
                    clearFind(current)
                    if (!url.isNullOrBlank()) {
                        onPageStarted(tab.id, url)
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    val managed = entries[tab.id]?.takeIf { it.webView === view } ?: return
                    val finishedUrl = url?.takeIf { it == managed.webView.url } ?: return
                    val expectedGen = ++managed.navigationGen
                    onPageFinished(
                        tab.id,
                        finishedUrl,
                        view?.title,
                        view?.canGoBack() == true,
                        view?.canGoForward() == true,
                    )
                    if (!tab.isPrivate && view != null && finishedUrl.isNotBlank()) {
                        view.postDelayed({ captureThumbnail(tab.id) }, 250L)
                        view.postDelayed({ captureThumbnail(tab.id) }, 900L)
                        runCatching {
                            view.evaluateJavascript(BrowserFaviconCodec.FAVICON_URL_EXTRACTION_SCRIPT) { raw ->
                                if (entries[tab.id] !== managed || managed.navigationGen != expectedGen) return@evaluateJavascript
                                val iconUrl = BrowserFaviconCodec.parseExtractedFaviconUrl(raw)
                                faviconCache.ensureFavicon(finishedUrl, iconUrl)
                            }
                        }
                    }
                    if (!tab.isPrivate &&
                        view != null &&
                        finishedUrl.isNotBlank() &&
                        BrowserUrlEngine.isEligibleForPageTextExtraction(finishedUrl)
                    ) {
                        checkPageFields(
                            managed = managed,
                            tabId = tab.id,
                            expectedUrl = finishedUrl,
                            expectedGen = expectedGen,
                        )
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?,
                ) {
                    if (request?.isForMainFrame == true && entries[tab.id]?.webView === view) {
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

    private fun clearFind(managed: ManagedWebView) {
        if (managed.findSeq == null) return
        managed.findSeq = null
        managed.webView.setFindListener(null)
        managed.webView.clearMatches()
    }

    private fun executeCommand(tabId: String, managed: ManagedWebView, command: BrowserNavCommand, find: FindInPageState) {
        val webView = managed.webView
        when (val action = command.action) {
            is BrowserNavAction.LoadUrl -> {
                val safe = BrowserUrlEngine.sanitizeWebUrl(action.url) ?: return
                webView.loadUrl(safe)
            }
            BrowserNavAction.GoBack -> if (webView.canGoBack()) webView.goBack()
            BrowserNavAction.GoForward -> if (webView.canGoForward()) webView.goForward()
            BrowserNavAction.Reload -> webView.reload()
            BrowserNavAction.Stop -> webView.stopLoading()
            BrowserNavAction.FindInPage, is BrowserNavAction.FindNext -> {
                if (!find.active || find.query.isBlank()) return
                if (action == BrowserNavAction.FindInPage) clearFind(managed)
                managed.findSeq = command.seq
                webView.setFindListener { index, count, complete ->
                    if (complete && entries[tabId] === managed && managed.findSeq == command.seq) {
                        onFindMatches(tabId, command.seq, if (count > 0) index + 1 else 0, count)
                    }
                }
                if (action is BrowserNavAction.FindNext) webView.findNext(action.forward)
                else webView.findAllAsync(find.query)
            }
            BrowserNavAction.ClearFind -> clearFind(managed)
        }
    }

    internal suspend fun readPage(page: BrowserTab): ExtractedPagePayload? =
        if (page.isPrivate) null else readForReview(page)

    internal suspend fun readForReview(page: BrowserTab): ExtractedPagePayload? {
        val managed = entries[page.id] ?: return null
        val generation = managed.navigationGen
        val view = managed.webView
        val profile = privateProfile
        fun current() = entries[page.id] === managed && managed.isPrivate == page.isPrivate &&
            (!managed.isPrivate || (profile != null && privateProfile == profile)) &&
            managed.navigationGen == generation && view.isShown && BrowserUrlEngine.sanitizeWebUrl(view.url) == page.url
        if (!page.canReviewForChat || !current()) return null
        return suspendCancellableCoroutine { result ->
            runCatching {
                view.evaluateJavascript(BrowserPageExtractionCodec.PAGE_TEXT_EXTRACTION_SCRIPT) { raw ->
                    if (!result.isActive) return@evaluateJavascript
                    result.resume(if (current()) BrowserPageExtractionCodec.completeScan(raw) else null)
                }
            }.onFailure { if (result.isActive) result.resume(null) }
        }
    }

    private fun checkPageFields(
        managed: ManagedWebView,
        tabId: String,
        expectedUrl: String,
        expectedGen: Long,
    ) {
        if (entries[tabId] !== managed || managed.isPrivate || managed.navigationGen != expectedGen) return
        val expectedCanonical = AlphaContextContract.canonicalHttpUrl(expectedUrl) ?: return
        if (!BrowserUrlEngine.isEligibleForPageTextExtraction(expectedCanonical)) return
        val webView = managed.webView
        runCatching {
            webView.evaluateJavascript(BrowserPageExtractionCodec.PAGE_FIELD_CHECK_SCRIPT) { raw ->
                if (entries[tabId] !== managed || managed.isPrivate || managed.navigationGen != expectedGen) return@evaluateJavascript
                val currentUrl = webView.url
                if (AlphaContextContract.canonicalHttpUrl(currentUrl) != expectedCanonical) {
                    return@evaluateJavascript
                }
                val parsed = BrowserPageExtractionCodec.completeScan(raw) ?: return@evaluateJavascript
                onPageTextExtracted(tabId, expectedCanonical, "", false, parsed.sensitiveWithheld)
            }
        }
    }

    private fun destroyManaged(managed: ManagedWebView) {
        managed.navigationGen += 1L
        clearFind(managed)
        (managed.webView.parent as? ViewGroup)?.removeView(managed.webView)
        managed.webView.stopLoading()
        if (managed.isPrivate) {
            managed.webView.clearHistory()
            managed.webView.clearFormData()
        }
        managed.webView.destroy()
    }

    companion object {
        private const val PRIVATE_PREFIX = "alpha_private_"
        private val activeProfiles = mutableSetOf<String>()

        fun supportsPrivateTabs(): Boolean = runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        }.getOrDefault(false)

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

package ai.alphacompute.nativeapp.browser

import ai.alphacompute.nativeapp.common.ipc.AlphaContextContract
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
import android.os.Parcel
import android.util.LruCache
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.webkit.ProfileStore
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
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

    val SEARCH_FORM_SCRIPT = fieldChecks + "\n" + """
          if (document.hidden || document.querySelector('input[type=password],input[type=file],[autocomplete^="cc-"],[autocomplete="one-time-code"]')) return null;
          const fields = document.querySelectorAll('input[type=search],input[role=searchbox],form[role=search] input[type=text]');
          if (late()) return null;
          if (!fields.length) return {missing:true};
          let collapsed = null;
          for (const field of fields) {
            if (late()) return null;
            const form = field.form;
            if (!form || field.disabled || field.readOnly || !/^(q|search|query)$/.test(field.name) ||
                !/^(search|text)$/.test(field.type) || field.closest('[hidden],[inert],[data-secret]')) continue;
            if (form.method !== 'get' || (form.target && form.target !== '_self')) continue;
            const target = new URL(form.action, location.href);
            if (target.origin !== location.origin || target.username || target.password || target.search || target.hash) continue;
            const candidate = {address:target.href, field:field.name};
            if (shown(field)) return candidate;
            if (!collapsed && (field.type === 'search' || field.getAttribute('role') === 'searchbox' || field.closest('form[role=search]'))) {
              collapsed = candidate;
            }
          }
          return collapsed || {missing:true};
        })()
    """.trimIndent()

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

/** Previous versions retained decoded icons by host. No current surface writes or reads those files. */
internal object CachedBrowserIcons {
    private val generatedName = Regex("""(?:[a-f0-9]{64}\.png|favicon-?[0-9]+\.tmp)""")

    fun clear(cacheRoot: File): Boolean = runCatching {
        val directory = File(cacheRoot.canonicalFile, "browser_favicons")
        if (!directory.exists()) return true
        if (directory.canonicalFile != directory || !directory.isDirectory) return false
        val entries = directory.listFiles() ?: return false
        entries.filter { it.isFile && generatedName.matches(it.name) }.forEach { it.delete() }
        directory.delete() || !directory.exists()
    }.getOrDefault(false)
}

private fun stripFragment(url: String?): String? =
    BrowserUrlEngine.sanitizeWebUrl(url)?.substringBefore('#')

// spec/app/browser/address.md, "A page that replaces its own address at its own origin, without loading another document, is still the same load"
internal fun resolveSameDocumentAddress(
    visibleUrl: String?,
    baseUrl: String?,
    startedUrl: String?,
    pendingMainUrl: String?,
): String? {
    val visibleRaw = visibleUrl?.takeIf { it.isNotBlank() } ?: return null
    val visible = BrowserUrlEngine.sanitizeWebUrl(visibleRaw) ?: return null
    val base = BrowserUrlEngine.sanitizeWebUrl(baseUrl) ?: return null
    val started = BrowserUrlEngine.sanitizeWebUrl(startedUrl) ?: return null
    if (!BrowserUrlEngine.sameOrigin(base, visible)) return null
    if (!BrowserUrlEngine.sameOrigin(started, visible)) return null
    if (pendingMainUrl != null) {
        val pending = stripFragment(pendingMainUrl)
        if (pending != stripFragment(started) && pending != stripFragment(base)) return null
    }
    return visibleRaw
}

internal fun resolveFinishedPageUrl(
    callbackUrl: String?,
    visibleUrl: String?,
    startedUrl: String?,
    pendingMainUrl: String?,
): String? {
    if (callbackUrl.isNullOrBlank() || visibleUrl.isNullOrBlank()) return null
    if (callbackUrl == visibleUrl) return callbackUrl
    if (startedUrl == null || callbackUrl != startedUrl) return null
    return resolveSameDocumentAddress(
        visibleUrl = visibleUrl,
        baseUrl = callbackUrl,
        startedUrl = startedUrl,
        pendingMainUrl = pendingMainUrl,
    )
}

// spec/app/browser/address.md, "A page that replaces its own address at its own origin, without loading another document, is still the same load"
internal class PendingMainAddress {
    // shouldInterceptRequest can report a new request on another thread, even for the same URL.
    private class Request(val url: String)
    private val latest = AtomicReference<Request?>(null)

    fun set(url: String?) = latest.set(url?.let(::Request))

    fun commitReplacement(
        visibleUrl: String?,
        baseUrl: String,
        startedUrl: String?,
        accept: (String) -> Boolean,
    ): String? {
        val pending = latest.get()
        val url = resolveSameDocumentAddress(visibleUrl, baseUrl, startedUrl, pending?.url) ?: return null
        if (!accept(url)) return null
        if (pending != null && stripFragment(pending.url) == stripFragment(url)) {
            latest.compareAndSet(pending, null)
        }
        return url
    }

    fun commitFinish(
        callbackUrl: String?,
        visibleUrl: String?,
        startedUrl: String?,
        accept: (String) -> Boolean,
    ): String? {
        val pending = latest.get()
        val url = resolveFinishedPageUrl(callbackUrl, visibleUrl, startedUrl, pending?.url) ?: return null
        if (!accept(url)) return null
        if (pending != null && stripFragment(pending.url) == stripFragment(startedUrl)) {
            latest.compareAndSet(pending, null)
        }
        return url
    }
}

// spec/app/browser/index.md, "A tab gets its native tab when it is the one shown and loads a page, and loses it if Android cannot make one"
internal inline fun <T : Any> BrowserTab.createNativePage(
    onError: (String, String, BrowserLoad?) -> Unit,
    create: () -> T?,
): T? {
    if (!isLoading || stopped || errorMessage != null) return null
    val page = try {
        create()
    } catch (_: RuntimeException) {
        null
    } catch (_: LinkageError) {
        null
    }
    if (page == null) {
        val reason = if (isPrivate) "Private browsing unavailable." else "Browser unavailable."
        onError(id, "$reason Update Android System WebView and try again.", BrowserLoad(id, navigationGeneration, url))
    }
    return page
}

class BrowserWebViewPool(
    private val context: Context,
    private val isCurrentTab: (BrowserTab) -> Boolean,
    private val releaseBackgroundPage: (String) -> BrowserTab?,
    private val onAddressChanged: (String) -> Unit,
    private val onPageStarted: (tabId: String, url: String, commandSeq: Long?) -> BrowserLoad?,
    private val onProgressChanged: (tabId: String, progress: Int, load: BrowserLoad?) -> Unit,
    private val onTitleChanged: (tabId: String, title: String, load: BrowserLoad?) -> Unit,
    private val onPageFinished: (BrowserLoad, String, String?, Boolean, Boolean, Boolean) -> Boolean,
    private val onNavigationError: (tabId: String, description: String, load: BrowserLoad?) -> Unit,
    private val onFindMatches: (tabId: String, commandSeq: Long, activeOrdinal: Int, totalMatches: Int) -> Unit,
    private val onExternalScheme: (tabId: String, uri: Uri) -> Boolean,
    private val onReleaseDownload: (tabId: String, url: String, name: String, current: () -> Boolean) -> Unit,
    private val isCurrentSearch: (String, Long) -> Boolean,
    private val onSearchForm: (String, Long, String?, String?) -> Unit,
    private val onPageTextExtracted: (tabId: String, url: String, text: String, truncated: Boolean, sensitiveWithheld: Boolean) -> Unit = { _, _, _, _, _ -> },
    private val onAddressReplaced: (BrowserLoad, String, String?, Boolean, Boolean) -> Boolean = { _, _, _, _, _ -> false },
) {
    private data class ManagedWebView(
        val webView: WebView,
        val mobileUserAgent: String,
        val isPrivate: Boolean,
        var isDesktopMode: Boolean = false,
        var lastExecutedCommandSeq: Long = 0L,
        var pendingSearch: Boolean = false,
        var findSeq: Long? = null,
        var navigationGen: Long = 0L,
        var committedAddress: String? = null,
        var startedAddress: String? = null,
        val pendingMainAddress: PendingMainAddress,
        var load: BrowserLoad? = null,
    )

    private data class Navigation(val command: Long, val data: Bundle, val bytes: Int)

    private val navigation = object : LruCache<String, Navigation>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Navigation) = value.bytes
    }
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

    internal fun retainedPage(tab: BrowserTab): RetainedPage? {
        val managed = entries[tab.id] ?: return null
        if (!tab.canAskAlpha || tab.pendingSearch != null || managed.isPrivate || managed.pendingSearch ||
            managed.load?.matches(tab) != true || managed.lastExecutedCommandSeq != (tab.lastCommand?.seq ?: 0L) ||
            managed.isDesktopMode != tab.isDesktopMode || managed.webView.settings.userAgentString != managed.userAgent ||
            BrowserUrlEngine.sanitizeWebUrl(managed.webView.url) != tab.url
        ) return null
        return RetainedPage(managed.webView, managed.navigationGen)
    }

    fun attachTabToContainer(container: FrameLayout, tab: BrowserTab, find: FindInPageState) {
        if (!isCurrentTab(tab)) return
        entries.forEach { (id, previous) -> if (id != tab.id) previous.pendingSearch = false }
        val existing = entries.remove(tab.id)
        if (existing == null && tab.isLoading) trimBackgroundPages(tab.id, LIVE_PAGES - 1)
        val managed = existing ?: tab.createNativePage(onNavigationError) { createManagedWebView(tab) } ?: run {
            container.removeAllViews()
            return
        }
        entries[tab.id] = managed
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
            val history = navigation.remove(tab.id)
            if (history == null || tab.isPrivate || history.command != cmd.seq ||
                runCatching { managed.webView.restoreState(history.data) }.getOrNull() == null
            ) executeCommand(tab, managed, cmd, find)
        }
    }

    private fun rememberNavigation(managed: ManagedWebView, next: BrowserTab) {
        val command = next.lastCommand ?: return
        if (managed.isPrivate || command.action !is BrowserNavAction.LoadUrl || managed.pendingSearch) return
        val page = managed.webView
        if (!page.canGoBack() && !page.canGoForward()) return
        runCatching {
            val state = Bundle()
            val history = page.saveState(state) ?: return
            if (BrowserUrlEngine.sanitizeWebUrl(history.currentItem?.url) != next.url) return
            if ((0 until history.size).any { BrowserUrlEngine.isSensitivePageUrl(history.getItemAtIndex(it)?.url) }) return
            val parcel = Parcel.obtain()
            val size = try {
                parcel.writeBundle(state)
                parcel.dataSize()
            } finally {
                parcel.recycle()
            }
            if (size in 1..512 * 1024) navigation.put(next.id, Navigation(command.seq, state, size))
        }
    }

    private fun trimBackgroundPages(activeId: String, keep: Int) {
        while (entries.size > keep) {
            val id = entries.keys.firstOrNull { it != activeId } ?: break
            val managed = entries.remove(id) ?: continue
            val next = releaseBackgroundPage(id)
            if (next != null && keep > 1) rememberNavigation(managed, next)
            destroyManaged(managed)
        }
    }

    internal fun trimMemory(activeId: String) {
        navigation.evictAll()
        trimBackgroundPages(activeId, 1)
    }

    fun pruneClosedTabs(liveTabIds: Set<String>, hasPrivateTabs: Boolean) {
        navigation.snapshot().keys.filterNot(liveTabIds::contains).forEach { navigation.remove(it) }
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val (tabId, managed) = iterator.next()
            if (tabId !in liveTabIds) {
                iterator.remove()
                destroyManaged(managed)
            }
        }
        if (!hasPrivateTabs) releasePrivateProfile()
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
        navigation.evictAll()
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
        val iconsCleared = CachedBrowserIcons.clear(context.cacheDir)
        val ok = cacheCleared && iconsCleared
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
        entries.values.forEach { it.pendingSearch = false; it.webView.onPause() }
    }

    fun onResume() {
        entries.values.forEach { it.webView.onResume() }
    }

    fun destroyAll() {
        navigation.evictAll()
        val retired = entries.values.toList()
        entries.clear()
        retired.forEach(::destroyManaged)
        releasePrivateProfile()
    }

    private fun createManagedWebView(tab: BrowserTab): ManagedWebView? {
        val view = WebView(context)
        val firstPrivate = tab.isPrivate && privateProfile == null
        var managed: ManagedWebView? = null
        try {
            managed = configureWebView(tab, view)
            return managed
        } finally {
            if (managed == null) {
                runCatching { view.destroy() }
                if (firstPrivate) releasePrivateProfile()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView(tab: BrowserTab, pageView: WebView): ManagedWebView? {
        val pendingMainAddress = PendingMainAddress()
        val webView = pageView.apply {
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
                if (!attached) return null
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
                    val load = entries[tab.id]?.takeIf { it.webView === view }?.load ?: return
                    onProgressChanged(tab.id, newProgress, load)
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    val load = entries[tab.id]?.takeIf { it.webView === view }?.load ?: return
                    if (!title.isNullOrBlank() && title == view?.title) onTitleChanged(tab.id, title, load)
                }
            }

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): Boolean {
                    val rawUrl = request?.url?.toString().orEmpty()
                    if (request?.isForMainFrame == true && (!request.isRedirect || request.hasGesture() ||
                            !BrowserUrlEngine.isSecureUrl(rawUrl) || BrowserUrlEngine.isSensitivePageUrl(rawUrl))) {
                        entries[tab.id]?.takeIf { it.webView === view }?.pendingSearch = false
                    }
                    return when (BrowserUrlEngine.classifyNavigationUrl(rawUrl)) {
                        WebNavigationPolicy.ALLOW_IN_WEBVIEW -> {
                            val name = BrowserUrlEngine.releaseDownloadName(rawUrl)
                            if (name == null) {
                                if (request?.isForMainFrame == true && rawUrl.isNotBlank()) {
                                    pendingMainAddress.set(rawUrl)
                                }
                                return false
                            }
                            if (view == null || request?.isForMainFrame != true || request.isRedirect ||
                                !request.hasGesture() || request.method != "GET"
                            ) return true
                            val managed = entries[tab.id]?.takeIf { it.webView === view } ?: return true
                            val address = managed.committedAddress ?: return true
                            val generation = managed.navigationGen
                            fun current() = entries[tab.id] === managed && managed.navigationGen == generation &&
                                managed.committedAddress == address && view.url == address && view.isShown
                            if (current()) onReleaseDownload(tab.id, rawUrl, name, ::current)
                            true
                        }
                        WebNavigationPolicy.EXTERNAL_HANDOFF -> {
                            val uri = request?.url ?: return true
                            if (request.isForMainFrame == false) return true
                            if (entries[tab.id]?.webView !== view) return true
                            val launched = onExternalScheme(tab.id, uri)
                            if (BrowserUrlEngine.isAlphaAppLinkCallback(rawUrl)) launched else true
                        }
                        WebNavigationPolicy.BLOCK -> {
                            if (request?.isForMainFrame == true && entries[tab.id]?.webView === view) {
                                onNavigationError(tab.id, "Blocked unsafe navigation target.", null)
                            }
                            true
                        }
                    }
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): WebResourceResponse? {
                    if (view === pageView && request?.isForMainFrame == true) {
                        request.url?.toString()?.takeIf { it.isNotBlank() }?.let(pendingMainAddress::set)
                    }
                    return super.shouldInterceptRequest(view, request)
                }

                override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                    val current = entries[tab.id]?.takeIf { it.webView === view } ?: return
                    val committed = current.committedAddress ?: return
                    if (committed == url) return
                    current.navigationGen += 1L
                    onAddressChanged(tab.id)
                    if (isReload) return
                    val load = current.load ?: return
                    val page = current.webView
                    val replacedUrl = current.pendingMainAddress.commitReplacement(
                        visibleUrl = url?.takeIf { it == page.url },
                        baseUrl = committed,
                        startedUrl = current.startedAddress,
                    ) { address ->
                        onAddressReplaced(load, address, page.title, page.canGoBack(), page.canGoForward())
                    } ?: return
                    current.committedAddress = replacedUrl
                    val expectedGen = ++current.navigationGen
                    val secure = BrowserUrlEngine.isSecureUrl(replacedUrl) &&
                        runCatching { page.certificate != null }.getOrDefault(false)
                    if (!tab.isPrivate && secure && BrowserUrlEngine.isEligibleForPageTextExtraction(replacedUrl)) {
                        checkPageFields(
                            managed = current,
                            tabId = tab.id,
                            expectedUrl = replacedUrl,
                            expectedGen = expectedGen,
                        )
                    }
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    val current = entries[tab.id]?.takeIf { it.webView === view } ?: return
                    current.committedAddress = null
                    current.startedAddress = url?.takeIf { it.isNotBlank() }
                    current.navigationGen += 1L
                    clearFind(current)
                    current.load = current.startedAddress?.let {
                        onPageStarted(tab.id, it, current.lastExecutedCommandSeq)
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    val managed = entries[tab.id]?.takeIf { it.webView === view } ?: return
                    val load = managed.load ?: return
                    val page = managed.webView
                    var secure = false
                    val finishedUrl = managed.pendingMainAddress.commitFinish(url, page.url, managed.startedAddress) { address ->
                        secure = BrowserUrlEngine.isSecureUrl(address) && runCatching { page.certificate != null }.getOrDefault(false)
                        onPageFinished(load, address, page.title, page.canGoBack(), page.canGoForward(), secure)
                    } ?: return
                    managed.committedAddress = finishedUrl
                    val expectedGen = ++managed.navigationGen
                    if (managed.pendingSearch && !managed.isPrivate && secure && page.isShown &&
                        isCurrentSearch(tab.id, managed.lastExecutedCommandSeq) &&
                        BrowserUrlEngine.isEligibleForPageTextExtraction(finishedUrl)
                    ) {
                        val seq = managed.lastExecutedCommandSeq
                        page.evaluateJavascript(BrowserPageExtractionCodec.SEARCH_FORM_SCRIPT) { answer ->
                            if (entries[tab.id] === managed && managed.pendingSearch && page.isShown &&
                                managed.lastExecutedCommandSeq == seq && managed.navigationGen == expectedGen &&
                                page.url == finishedUrl && isCurrentSearch(tab.id, seq)
                            ) {
                                managed.pendingSearch = false
                                val form = runCatching { JSONObject(answer) }.getOrNull()
                                if (form?.optBoolean("missing") == true) {
                                    onSearchForm(tab.id, seq, null, null)
                                } else if (form != null && form.has("address") && form.has("field")) {
                                    onSearchForm(tab.id, seq, form.optString("address"), form.optString("field"))
                                }
                            }
                        }
                    }
                    if (!tab.isPrivate && secure &&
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

                override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                    handler?.cancel()
                    val managed = entries[tab.id]?.takeIf { it.webView === view } ?: return
                    val load = managed.load ?: return
                    val failed = error?.url ?: return
                    if (failed == load.requestedUrl || failed == managed.webView.url) {
                        onNavigationError(tab.id, "A secure connection could not be verified.", load)
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?,
                ) {
                    if (request?.isForMainFrame != true) return
                    val managed = entries[tab.id]?.takeIf { it.webView === view } ?: return
                    val load = managed.load ?: return
                    if (request.url.toString() != load.requestedUrl && request.url.toString() != managed.webView.url) return
                    val desc = error?.description?.toString().orEmpty()
                    onNavigationError(tab.id, desc.ifBlank { "Unable to reach page." }, load)
                }
            }
        }

        val mobileUa = BrowserUrlEngine.sanitizeMobileUserAgent(webView.settings.userAgentString)
        return ManagedWebView(
            webView = webView,
            mobileUserAgent = mobileUa,
            isPrivate = tab.isPrivate,
            isDesktopMode = tab.isDesktopMode,
            pendingMainAddress = pendingMainAddress,
        ).also { managed ->
            applyDesktopMode(managed, tab.isDesktopMode)
        }
    }

    private val ManagedWebView.userAgent: String
        get() = if (isDesktopMode) BrowserUrlEngine.DESKTOP_USER_AGENT else mobileUserAgent

    private fun applyDesktopMode(managed: ManagedWebView, desktop: Boolean) {
        if (managed.isDesktopMode == desktop && managed.webView.settings.userAgentString == managed.userAgent) return
        managed.isDesktopMode = desktop
        managed.webView.settings.userAgentString = managed.userAgent
    }

    private fun clearFind(managed: ManagedWebView) {
        if (managed.findSeq == null) return
        managed.findSeq = null
        managed.webView.setFindListener(null)
        managed.webView.clearMatches()
    }

    private fun executeCommand(tab: BrowserTab, managed: ManagedWebView, command: BrowserNavCommand, find: FindInPageState) {
        val tabId = tab.id
        val webView = managed.webView
        managed.pendingSearch = false
        when (command.action) {
            BrowserNavAction.FindInPage, is BrowserNavAction.FindNext, BrowserNavAction.ClearFind -> Unit
            else -> {
                managed.load = null
                managed.committedAddress = null
                managed.startedAddress = null
                managed.pendingMainAddress.set(null)
                managed.navigationGen += 1L
            }
        }
        when (val action = command.action) {
            is BrowserNavAction.LoadUrl -> {
                val safe = BrowserUrlEngine.sanitizeWebUrl(action.url) ?: return
                if (action.search != null && (managed.isPrivate || !isCurrentSearch(tabId, command.seq))) {
                    onNavigationError(tabId, "Search cancelled.", BrowserLoad(tabId, tab.navigationGeneration, safe))
                    return
                }
                if (action.search?.siteQuery != null) {
                    managed.pendingSearch = true
                    webView.postDelayed({
                        if (entries[tabId] === managed && managed.lastExecutedCommandSeq == command.seq &&
                            managed.pendingSearch
                        ) {
                            managed.pendingSearch = false
                            if (isCurrentSearch(tabId, command.seq)) {
                                onSearchForm(tabId, command.seq, null, null)
                            }
                        }
                    }, 10_000L)
                }
                webView.loadUrl(safe)
            }
            BrowserNavAction.GoBack -> if (webView.canGoBack()) webView.goBack()
                else onNavigationError(tabId, "No previous page is available.", null)
            BrowserNavAction.GoForward -> if (webView.canGoForward()) webView.goForward()
                else onNavigationError(tabId, "No next page is available.", null)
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
        private const val LIVE_PAGES = 8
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

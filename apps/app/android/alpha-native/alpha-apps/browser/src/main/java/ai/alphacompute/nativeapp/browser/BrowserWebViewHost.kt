package ai.alphacompute.nativeapp.browser

import ai.alphacompute.alphaphone.browser.SiteSearch
import ai.alphacompute.alphaphone.browser.TabNavigation
import ai.alphacompute.nativeapp.common.ipc.AlphaContextContract
import ai.eliza.plugins.browsersurface.BrowserBlobCapture
import ai.eliza.plugins.browsersurface.BrowserEffectWatch
import ai.eliza.plugins.browsersurface.BrowserExternalHandoff
import ai.eliza.plugins.browsersurface.BrowserExternalLinkPolicy
import ai.eliza.plugins.browsersurface.BrowserPageReading
import ai.eliza.plugins.browsersurface.BrowserReadingWorld
import ai.eliza.plugins.browsersurface.BrowserWebOrigin
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Parcel
import android.security.NetworkSecurityPolicy
import android.util.LruCache
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.HttpAuthHandler
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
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

enum class JsDialogKind { ALERT, CONFIRM, PROMPT, BEFORE_UNLOAD }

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

    fun parseIsolatedReadingResult(rawResult: String?): ExtractedPagePayload? {
        if (rawResult.isNullOrBlank() || rawResult == "null" || rawResult.length > 65_536) return null
        fun decode(value: String): Any? = runCatching {
            val tokens = JSONTokener(value)
            tokens.nextValue().takeIf { tokens.nextClean() == '\u0000' }
        }.getOrNull()
        val raw = decode(rawResult)
        val json = (if (raw is String) decode(raw) else raw) as? JSONObject ?: return null
        if (json.optBoolean("blocked", false)) {
            return ExtractedPagePayload(text = "", truncated = false, sensitiveWithheld = true)
        }
        val text = json.opt("text") as? String ?: return null
        val truncated = json.opt("truncated") as? Boolean ?: false
        if (text.length > BrowserPageTextSanitizer.MAX_SCAN_CHARS) return null
        return ExtractedPagePayload(text = text, truncated = truncated, sensitiveWithheld = false)
    }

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
    private var replacements = 0

    fun set(url: String?) = latest.set(url?.let(::Request))

    fun requested(): Boolean = latest.get() != null

    /** A request took the place of any before it, whose end WebView has already queued ahead of what [post] queues. */
    fun replaced(post: (Runnable) -> Boolean) {
        replacements += 1
        post(Runnable { replacements -= 1 })
    }

    /** Whether the latest request was for [url], which ended without a page and is waited on no longer. */
    fun end(url: String?): Boolean {
        if (replacements > 0) return false
        val pending = latest.get() ?: return false
        return url != null && pending.url.substringBefore('#') == url.substringBefore('#') &&
            latest.compareAndSet(pending, null)
    }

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
    private val onPageStarted: (tabId: String, url: String, commandSeq: Long?, requestedSinceCommand: Boolean) -> BrowserLoad?,
    private val onProgressChanged: (tabId: String, progress: Int, load: BrowserLoad?) -> Unit,
    private val onTitleChanged: (tabId: String, title: String, load: BrowserLoad?) -> Unit,
    private val onPageFinished: (BrowserLoad, String, String?, Boolean, Boolean, Boolean) -> Boolean,
    private val onNavigationError: (tabId: String, description: String, load: BrowserLoad?) -> Unit,
    private val onNavigationDeclined: (tabId: String, shownUrl: String?) -> BrowserLoad?,
    private val onFindMatches: (tabId: String, commandSeq: Long, activeOrdinal: Int, totalMatches: Int) -> Unit,
    private val onExternalScheme: (tabId: String, uri: Uri) -> Boolean,
    private val onReleaseDownload: (tabId: String, url: String, name: String, current: () -> Boolean) -> Unit,
    private val isCurrentSearch: (String, Long) -> Boolean,
    private val onSearchForm: (String, Long, String?, String?) -> Unit,
    private val onPageTextExtracted: (tabId: String, url: String, text: String, truncated: Boolean, sensitiveWithheld: Boolean) -> Unit = { _, _, _, _, _ -> },
    private val onAddressReplaced: (BrowserLoad, String, String?, Boolean, Boolean) -> Boolean = { _, _, _, _, _ -> false },
    private val onCreatePopup: (openerTabId: String) -> BrowserTab? = { null },
    private val onClosePopup: (tabId: String, openerTabId: String) -> Unit = { _, _ -> },
    private val onShowFileChooser: (tabId: String, callback: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams) -> Boolean = { _, cb, _ ->
        cb.onReceiveValue(null)
        true
    },
    private val onDownloadRequested: (
        tabId: String,
        url: String,
        userAgent: String,
        disposition: String,
        mime: String,
        contentLength: Long,
        pageOrigin: String?,
        isPrivate: Boolean,
        readCookie: () -> String?,
        blobCapture: BrowserBlobCapture?,
    ) -> Unit = { _, _, _, _, _, _, _, _, _, _ -> },
    private val onEnterFullscreen: (tabId: String, view: View, callback: WebChromeClient.CustomViewCallback) -> Unit = { _, _, cb ->
        cb.onCustomViewHidden()
    },
    private val onExitFullscreen: (tabId: String) -> Unit = {},
    private val onPermissionRequest: (tabId: String, request: PermissionRequest, committedUrl: String?, currentUrl: String?, isPrivate: Boolean) -> Unit = { _, req, _, _, _ ->
        req.deny()
    },
    private val onPermissionRequestCanceled: (tabId: String, request: PermissionRequest) -> Unit = { _, _ -> },
    private val onGeolocationPermission: (tabId: String, origin: String, callback: GeolocationPermissions.Callback, committedUrl: String?, currentUrl: String?, isPrivate: Boolean) -> Unit = { _, origin, cb, _, _, _ ->
        cb.invoke(origin, false, false)
    },
    private val onGeolocationPermissionHide: (tabId: String) -> Unit = {},
    private val onJsDialog: (tabId: String, kind: JsDialogKind, url: String?, message: String?, defaultValue: String?, result: JsResult, promptResult: JsPromptResult?) -> Boolean = { _, _, _, _, _, res, _ ->
        res.cancel()
        true
    },
    private val onHttpAuthRequest: (tabId: String, handler: HttpAuthHandler, host: String, realm: String, pageUrl: String?) -> Unit = { _, handler, _, _, _ ->
        handler.cancel()
    },
    private val onFormResubmission: (tabId: String, dontResend: Message, resend: Message) -> Unit = { _, dontResend, _ ->
        dontResend.sendToTarget()
    },
    private val onRendererGone: (tabId: String) -> Unit = {},
    private val onHttpError: (tabId: String, statusCode: Int, load: BrowserLoad?) -> Unit = { _, _, _ -> },
    private val onNotice: (String) -> Unit = {},
    private val onExternalIntent: (tabId: String, rawUrl: String, intent: Intent) -> Boolean = { _, _, _ -> false },
    private val captureDirectory: () -> File = { File(context.cacheDir, "browser-blob-captures") },
) {
    private data class ManagedWebView(
        val webView: WebView,
        val mobileUserAgent: String,
        val isPrivate: Boolean,
        val openerTabId: String? = null,
        val readingWorld: BrowserReadingWorld? = null,
        val blobCapture: BrowserBlobCapture? = null,
        val effectWatch: BrowserEffectWatch = BrowserEffectWatch(),
        val controlChannel: BrowserPageControlChannel? = null,
        var isDesktopMode: Boolean = false,
        var lastExecutedCommandSeq: Long = 0L,
        var pendingSearch: Boolean = false,
        var pendingSiteQuery: String? = null,
        var findSeq: Long? = null,
        var navigationGen: Long = 0L,
        var committedAddress: String? = null,
        var startedAddress: String? = null,
        var shownAddress: String? = null,
        var upgradedHost: String? = null,
        var loadTimeout: Runnable? = null,
        val pendingMainAddress: PendingMainAddress,
        var load: BrowserLoad? = null,
        /** The load the latest command asked for, whether or not a document started for it. */
        var issued: BrowserLoad? = null,
    )

    private data class Navigation(val command: Long, val data: Bundle, val bytes: Int)

    private val navigation = object : LruCache<String, Navigation>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Navigation) = value.bytes
    }
    private val mainThread = Handler(Looper.getMainLooper())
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

    internal fun controlPage(
        tabId: String,
        commandJson: String,
        isCurrent: () -> Boolean,
        callback: (PageControlOutcome) -> Unit,
    ) {
        val managed = entries[tabId]
        if (managed == null || managed.isPrivate || !isCurrent()) {
            callback(PageControlOutcome.Failure("UNAVAILABLE"))
            return
        }
        val channel = managed.controlChannel
        if (channel == null) {
            callback(PageControlOutcome.Failure("UNAVAILABLE"))
            return
        }
        channel.execute(tabId, commandJson, isCurrent, callback)
    }

    fun attachTabToContainer(container: FrameLayout, tab: BrowserTab, find: FindInPageState) {
        if (!isCurrentTab(tab)) return
        entries.forEach { (id, previous) ->
            if (id != tab.id) {
                previous.pendingSearch = false
                previous.pendingSiteQuery = null
            }
        }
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

    private fun normalCookieManager(): CookieManager = runCatching {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            ProfileStore.getInstance().getOrCreateProfile(BrowserUrlEngine.PERSISTENT_PROFILE).cookieManager
        } else {
            CookieManager.getInstance()
        }
    }.getOrElse { CookieManager.getInstance() }

    private fun normalWebStorage(): WebStorage = runCatching {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            ProfileStore.getInstance().getOrCreateProfile(BrowserUrlEngine.PERSISTENT_PROFILE).webStorage
        } else {
            WebStorage.getInstance()
        }
    }.getOrElse { WebStorage.getInstance() }

    // spec/app/browser/site.md, "Story: Clear a site's data"
    fun clearSiteData(url: String, onComplete: (Boolean) -> Unit) {
        val origin = BrowserWebOrigin.of(url)
        val host = BrowserWebOrigin.host(url)
        if (origin == null || host.isNullOrBlank()) {
            onComplete(false)
            return
        }
        val ok = runCatching {
            val storage = normalWebStorage()
            val cookies = normalCookieManager()
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
                WebStorageCompat.deleteBrowsingDataForSite(storage, host) {
                    onComplete(runCatching { cookies.flush() }.isSuccess)
                }
                return
            }
            storage.deleteOrigin(origin)
            val expired = "Max-Age=0; Path=/" + if (BrowserUrlEngine.isSecureUrl(url)) "; Secure" else ""
            val domains = generateSequence(host) { it.substringAfter('.', "") }.takeWhile { it == host || '.' in it }.toList()
            for (pair in cookies.getCookie(url).orEmpty().split(';')) {
                val name = pair.substringBefore('=').trim()
                if (name.isEmpty()) continue
                cookies.setCookie(origin, "$name=; $expired")
                domains.forEach { cookies.setCookie(origin, "$name=; $expired; Domain=$it") }
            }
            cookies.flush()
            cookies.getCookie(url).isNullOrBlank()
        }.getOrDefault(false)
        onComplete(ok)
    }

    fun clearAllBrowsingData(onComplete: (Boolean) -> Unit) {
        navigation.evictAll()
        val cacheCleared = runCatching {
            entries.values.filterNot { it.isPrivate }.forEach {
                clearLoadTimeout(it)
                it.webView.stopLoading()
                it.webView.clearCache(true)
                it.webView.clearHistory()
                it.webView.clearFormData()
            }
            if (entries.values.none { !it.isPrivate }) {
                val scratch = WebView(context)
                try {
                    if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                        runCatching { WebViewCompat.setProfile(scratch, BrowserUrlEngine.PERSISTENT_PROFILE) }
                    }
                    scratch.clearCache(true)
                } finally {
                    scratch.destroy()
                }
            }
        }.isSuccess
        val normalIds = entries.filterValues { !it.isPrivate }.keys.toList()
        normalIds.forEach { entries.remove(it)?.let(::destroyManaged) }
        val iconsCleared = CachedBrowserIcons.clear(context.cacheDir)
        val ok = cacheCleared && iconsCleared
        runCatching {
            val storage = normalWebStorage()
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
                WebStorageCompat.deleteBrowsingData(storage) {
                    val cookies = normalCookieManager()
                    cookies.removeAllCookies {
                        onComplete(ok && runCatching { cookies.flush() }.isSuccess)
                    }
                }
            } else {
                storage.deleteAllData()
                val cookies = normalCookieManager()
                cookies.removeAllCookies {
                    onComplete(ok && runCatching { cookies.flush() }.isSuccess)
                }
            }
        }.onFailure { onComplete(false) }
    }

    fun onPause() {
        entries.values.forEach {
            it.pendingSearch = false
            it.pendingSiteQuery = null
            clearLoadTimeout(it)
            it.webView.onPause()
        }
        runCatching { normalCookieManager().flush() }
        runCatching { CookieManager.getInstance().flush() }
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

    private fun clearLoadTimeout(managed: ManagedWebView) {
        managed.loadTimeout?.let { managed.webView.removeCallbacks(it) }
        managed.loadTimeout = null
    }

    private fun armLoadTimeout(tabId: String, managed: ManagedWebView) {
        clearLoadTimeout(managed)
        val generation = managed.navigationGen
        val timeout = Runnable {
            if (entries[tabId] !== managed || managed.navigationGen != generation || managed.committedAddress != null) {
                return@Runnable
            }
            managed.loadTimeout = null
            managed.webView.stopLoading()
            onNavigationError(tabId, "This page is taking too long. Check your connection and try again.", managed.load)
        }
        managed.loadTimeout = timeout
        managed.webView.postDelayed(timeout, LOAD_TIMEOUT_MS)
    }

    /** The owner answered Stay or Cancel. A command that waited on that answer left the tab's own document in place. */
    internal fun navigationDeclined(tabId: String) {
        val managed = entries[tabId]?.takeIf { it.startedAddress == null } ?: return
        managed.pendingSearch = false
        managed.pendingSiteQuery = null
        managed.upgradedHost = null
        val shown = managed.shownAddress
            ?: return onNavigationError(tabId, "Loading stopped. Reload to try again.", null)
        val load = onNavigationDeclined(tabId, shown) ?: return
        managed.load = load
        managed.committedAddress = shown
        managed.startedAddress = shown
    }

    // spec/app/browser/index.md, "A tab a page opens is as private as the page, is shown, and is closed again when eight are open or the tabs are not settled"
    /** Closes a pop-up whose only link was no page, and names the tab that opened it. */
    private fun closeEmptyPopup(tabId: String, managed: ManagedWebView): String? {
        val opener = managed.openerTabId?.takeIf(entries::containsKey) ?: return null
        if (managed.startedAddress != null || managed.lastExecutedCommandSeq != 0L) return null
        onClosePopup(tabId, opener)
        return opener
    }

    // spec/app/browser/address.md, "A page that replaces its own address at its own origin, without loading another document, is still the same load"
    private fun settleInDocument(tabId: String, managed: ManagedWebView, url: String?) {
        val load = managed.issued ?: return
        val page = managed.webView
        if (url == null || url != page.url || !TabNavigation.settlesInDocument(
                !managed.pendingMainAddress.requested(),
                managed.startedAddress != null,
                managed.shownAddress,
                BrowserUrlEngine.sameOrigin(url, managed.shownAddress),
            )
        ) return
        val secure = BrowserUrlEngine.isSecureUrl(url) && runCatching { page.certificate != null }.getOrDefault(false)
        if (!onPageFinished(load, url, page.title, page.canGoBack(), page.canGoForward(), secure)) return
        managed.load = load
        managed.committedAddress = url
        managed.startedAddress = url
        managed.upgradedHost = null
        val expectedGen = ++managed.navigationGen
        if (secure) checkPageFields(managed, tabId, url, expectedGen)
    }

    private fun upgradedAddress(url: String): String? {
        val host = BrowserUrlEngine.httpHost(url) ?: return null
        val cleartext = runCatching {
            NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted(host)
        }.getOrDefault(false)
        return BrowserUrlEngine.httpsUpgrade(url, cleartext)
    }

    private fun createManagedWebView(tab: BrowserTab, openerTabId: String? = null): ManagedWebView? {
        val view = WebView(context)
        val firstPrivate = tab.isPrivate && privateProfile == null
        var managed: ManagedWebView? = null
        try {
            managed = configureWebView(tab, view, openerTabId)
            return managed
        } finally {
            if (managed == null) {
                runCatching { view.destroy() }
                if (firstPrivate) releasePrivateProfile()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView(tab: BrowserTab, pageView: WebView, openerTabId: String?): ManagedWebView? {
        val pendingMainAddress = PendingMainAddress()
        val effectWatch = BrowserEffectWatch()
        var readingWorld: BrowserReadingWorld? = null
        var blobCapture: BrowserBlobCapture? = null
        var controlChannel: BrowserPageControlChannel? = null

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
            } else if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                runCatching { WebViewCompat.setProfile(this, BrowserUrlEngine.PERSISTENT_PROFILE) }
            }

            applyProductionWebViewSettings(this, tab.isPrivate)

            runCatching {
                val cookies = if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                    WebViewCompat.getProfile(this).cookieManager
                } else {
                    CookieManager.getInstance()
                }
                cookies.setAcceptCookie(true)
                cookies.setAcceptThirdPartyCookies(this, !tab.isPrivate)
            }

            blobCapture = runCatching { BrowserBlobCapture(this, captureDirectory()) }.getOrNull()
            if (!tab.isPrivate) {
                readingWorld = runCatching { BrowserReadingWorld(this) }.getOrNull()
                val script = BrowserPageControlChannel.loadScript(context)
                if (script != null && BrowserPageControlChannel.supported()) {
                    val hostView = this
                    val controlHost = object : PageControlHost {
                        override val currentUrl: String?
                            get() = hostView.url

                        override fun attachChannel(
                            worldName: String,
                            channelName: String,
                            script: String,
                            onMessage: (data: String?, origin: Uri, mainFrame: Boolean, reply: (String) -> Unit) -> Unit,
                        ) {
                            val world = WebViewCompat.getExecutionWorld(hostView, worldName)
                            WebViewCompat.addWebMessageListener(
                                hostView,
                                channelName,
                                setOf("*"),
                                world,
                            ) { _, message, origin, mainFrame, reply ->
                                onMessage(message.data, origin, mainFrame, reply::postMessage)
                            }
                            WebViewCompat.addJavaScriptOnEvent(
                                hostView,
                                script,
                                WebViewCompat.INJECTION_EVENT_DOCUMENT_START,
                                setOf("*"),
                                world,
                            )
                        }

                        override fun detachChannel(worldName: String, channelName: String) {
                            val world = WebViewCompat.getExecutionWorld(hostView, worldName)
                            WebViewCompat.removeWebMessageListener(hostView, world, channelName)
                        }

                        override fun postDelayed(action: Runnable, delayMs: Long) {
                            hostView.postDelayed(action, delayMs)
                        }

                        override fun removeCallbacks(action: Runnable) {
                            hostView.removeCallbacks(action)
                        }
                    }
                    controlChannel = BrowserPageControlChannel(controlHost, script, effectWatch)
                }
            }

            setDownloadListener { url, userAgent, contentDisposition, mimetype, contentLength ->
                val own = entries[tab.id]?.takeIf { it.webView === this } ?: return@setDownloadListener
                clearLoadTimeout(own)
                val requested = own.pendingMainAddress.requested()
                val becameDownload = (own.pendingMainAddress.end(url) || !requested) && own.startedAddress == null
                val openerId = if (becameDownload) closeEmptyPopup(tab.id, own) else null
                if (becameDownload && openerId == null) {
                    if (own.shownAddress != null) navigationDeclined(tab.id) else onNavigationDeclined(tab.id, null)
                }
                val sourceId = openerId ?: tab.id
                val managed = entries[sourceId] ?: return@setDownloadListener
                val origin = BrowserWebOrigin.of(managed.committedAddress ?: managed.webView.url)
                val readCookie: () -> String? = {
                    if (entries[sourceId] !== managed) null else runCatching {
                        val cookies = if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                            WebViewCompat.getProfile(managed.webView).cookieManager
                        } else {
                            CookieManager.getInstance()
                        }
                        cookies.getCookie(url)
                    }.getOrNull()
                }
                onDownloadRequested(
                    sourceId,
                    url.orEmpty(),
                    userAgent.orEmpty(),
                    contentDisposition.orEmpty(),
                    mimetype.orEmpty(),
                    contentLength,
                    origin,
                    managed.isPrivate,
                    readCookie,
                    managed.blobCapture,
                )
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

                override fun onCreateWindow(
                    view: WebView?,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: Message?,
                ): Boolean {
                    val opener = entries[tab.id]?.takeIf { it.webView === view } ?: return false
                    if (!isUserGesture) {
                        onNotice("Blocked a pop-up that opened without a tap.")
                        return false
                    }
                    val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                    val popupTab = onCreatePopup(tab.id) ?: return false
                    val child = createManagedWebView(popupTab, openerTabId = tab.id) ?: run {
                        onClosePopup(popupTab.id, tab.id)
                        return false
                    }
                    entries[popupTab.id] = child
                    applyDesktopMode(child, opener.isDesktopMode)
                    transport.webView = child.webView
                    resultMsg.sendToTarget()
                    return true
                }

                override fun onCloseWindow(window: WebView?) {
                    val managed = entries[tab.id]?.takeIf { it.webView === window } ?: return
                    managed.openerTabId?.let { onClosePopup(tab.id, it) }
                }

                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?,
                ): Boolean {
                    if (filePathCallback == null) return false
                    if (entries[tab.id]?.webView !== webView || fileChooserParams == null) {
                        filePathCallback.onReceiveValue(null)
                        return true
                    }
                    return onShowFileChooser(tab.id, filePathCallback, fileChooserParams)
                }

                override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                    if (view == null) {
                        callback?.onCustomViewHidden()
                        return
                    }
                    if (callback == null) return
                    if (entries[tab.id]?.webView == null) {
                        callback.onCustomViewHidden()
                        return
                    }
                    onEnterFullscreen(tab.id, view, callback)
                }

                override fun onHideCustomView() {
                    onExitFullscreen(tab.id)
                }

                override fun onPermissionRequest(request: PermissionRequest?) {
                    if (request == null) return
                    val managed = entries[tab.id] ?: run {
                        request.deny()
                        return
                    }
                    onPermissionRequest(
                        tab.id,
                        request,
                        managed.committedAddress ?: managed.startedAddress,
                        managed.webView.url,
                        managed.isPrivate,
                    )
                }

                override fun onPermissionRequestCanceled(request: PermissionRequest?) {
                    if (request != null) onPermissionRequestCanceled(tab.id, request)
                }

                override fun onGeolocationPermissionsShowPrompt(
                    origin: String?,
                    callback: GeolocationPermissions.Callback?,
                ) {
                    if (origin == null || callback == null) return
                    val managed = entries[tab.id] ?: run {
                        callback.invoke(origin, false, false)
                        return
                    }
                    onGeolocationPermission(
                        tab.id,
                        origin,
                        callback,
                        managed.committedAddress ?: managed.startedAddress,
                        managed.webView.url,
                        managed.isPrivate,
                    )
                }

                override fun onGeolocationPermissionsHidePrompt() {
                    onGeolocationPermissionHide(tab.id)
                }

                override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                    if (result == null) return true
                    return onJsDialog(tab.id, JsDialogKind.ALERT, url, message, null, result, null)
                }

                override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                    if (result == null) return true
                    return onJsDialog(tab.id, JsDialogKind.CONFIRM, url, message, null, result, null)
                }

                override fun onJsPrompt(
                    view: WebView?,
                    url: String?,
                    message: String?,
                    defaultValue: String?,
                    result: JsPromptResult?,
                ): Boolean {
                    if (result == null) return true
                    return onJsDialog(tab.id, JsDialogKind.PROMPT, url, message, defaultValue, result, result)
                }

                override fun onJsBeforeUnload(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                    if (result == null) return true
                    return onJsDialog(tab.id, JsDialogKind.BEFORE_UNLOAD, url, message, null, result, null)
                }
            }

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): Boolean {
                    val rawUrl = request?.url?.toString().orEmpty()
                    if (request?.isForMainFrame == true && request.isRedirect) pendingMainAddress.set(null)
                    if (request?.isForMainFrame == true && (!request.isRedirect || request.hasGesture() ||
                            !BrowserUrlEngine.isSecureUrl(rawUrl) || BrowserUrlEngine.isSensitivePageUrl(rawUrl))) {
                        entries[tab.id]?.takeIf { it.webView === view }?.let {
                            it.pendingSearch = false
                            it.pendingSiteQuery = null
                        }
                    }

                    // Handle intent:// links with safe external handoff or S.browser_fallback_url.
                    if (rawUrl.startsWith("intent:", ignoreCase = true)) {
                        val managed = entries[tab.id]?.takeIf { it.webView === view } ?: return true
                        if (request?.isForMainFrame != true) return true
                        val fallback = BrowserUrlEngine.intentFallbackUrl(rawUrl)
                        if (request.hasGesture()) {
                            val intent = BrowserExternalHandoff.intentFor(
                                rawUrl,
                                context.packageName,
                                BrowserUrlEngine.HOST_CONFIG,
                            )
                            if (intent != null && onExternalIntent(tab.id, rawUrl, intent)) {
                                if (!managed.isPrivate) closeEmptyPopup(tab.id, managed)
                                return true
                            }
                        }
                        if (fallback != null && view != null) {
                            managed.readingWorld?.prepare(fallback)
                            view.loadUrl(fallback)
                            pendingMainAddress.replaced(mainThread::post)
                            return true
                        }
                        closeEmptyPopup(tab.id, managed)
                        onNotice("This link type is not supported.")
                        return true
                    }

                    // Handle third-party app links (e.g. market:, whatsapp:, zoommtg:) via BrowserExternalHandoff.
                    if (BrowserExternalHandoff.external(rawUrl, BrowserUrlEngine.HOST_CONFIG) &&
                        BrowserUrlEngine.classifyNavigationUrl(rawUrl) == WebNavigationPolicy.BLOCK
                    ) {
                        val managed = entries[tab.id]?.takeIf { it.webView === view } ?: return true
                        if (request?.isForMainFrame != true) return true
                        if (!request.hasGesture()) {
                            closeEmptyPopup(tab.id, managed)
                            onNotice("Blocked a link to another app that opened without a tap.")
                            return true
                        }
                        val intent = BrowserExternalHandoff.intentFor(
                            rawUrl,
                            context.packageName,
                            BrowserUrlEngine.HOST_CONFIG,
                        )
                        val sourceId = closeEmptyPopup(tab.id, managed) ?: tab.id
                        if (intent != null && onExternalIntent(sourceId, rawUrl, intent)) {
                            return true
                        }
                        onNotice("No app on this device can open this link.")
                        return true
                    }

                    return when (BrowserUrlEngine.classifyNavigationUrl(rawUrl)) {
                        WebNavigationPolicy.ALLOW_IN_WEBVIEW -> {
                            val name = BrowserUrlEngine.releaseDownloadName(rawUrl)
                            if (name == null) {
                                if (request?.isForMainFrame == true && rawUrl.isNotBlank()) {
                                    val upgraded = upgradedAddress(rawUrl)
                                    if (upgraded != null) {
                                        val managed = entries[tab.id]?.takeIf { it.webView === view }
                                        val host = BrowserUrlEngine.httpHost(rawUrl)
                                        if (managed != null && host != null && host == managed.upgradedHost) {
                                            onNavigationError(tab.id, "This site has no secure (HTTPS) connection.", managed.load)
                                        } else if (view != null) {
                                            managed?.upgradedHost = host
                                            managed?.readingWorld?.prepare(upgraded)
                                            view.loadUrl(upgraded)
                                            pendingMainAddress.replaced(mainThread::post)
                                        }
                                        return true
                                    }
                                    if (!request.isRedirect) pendingMainAddress.replaced(mainThread::post)
                                    pendingMainAddress.set(rawUrl)
                                }
                                return false
                            }
                            if (request?.isForMainFrame != true) return true
                            val own = entries[tab.id]?.takeIf { it.webView === view } ?: return true
                            val openerId = closeEmptyPopup(tab.id, own)
                            if (request.isRedirect || (openerId == null && !request.hasGesture()) ||
                                request.method != "GET"
                            ) return true
                            val sourceId = openerId ?: tab.id
                            val managed = entries[sourceId] ?: return true
                            val page = managed.webView
                            val address = managed.committedAddress ?: return true
                            val generation = managed.navigationGen
                            fun current() = entries[sourceId] === managed && managed.navigationGen == generation &&
                                managed.committedAddress == address && page.url == address && page.isShown
                            val review = Runnable {
                                if (current()) onReleaseDownload(sourceId, rawUrl, name, ::current)
                            }
                            if (openerId == null) review.run() else page.post(review)
                            true
                        }
                        WebNavigationPolicy.EXTERNAL_HANDOFF -> {
                            val uri = request?.url ?: return true
                            if (request.isForMainFrame == false) return true
                            val managed = entries[tab.id]?.takeIf { it.webView === view } ?: return true
                            if (BrowserUrlEngine.isAlphaAppLinkCallback(rawUrl)) return onExternalScheme(tab.id, uri)
                            val openerId = closeEmptyPopup(tab.id, managed)
                            if (openerId != null || request.hasGesture() || !BrowserExternalLinkPolicy.systemLink(rawUrl)) {
                                onExternalScheme(openerId ?: tab.id, uri)
                            } else onNotice("Blocked a link to another app that opened without a tap.")
                            true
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
                    if (view === pageView && request != null) {
                        val reqUrl = request.url?.toString().orEmpty()
                        if (reqUrl.isNotBlank()) {
                            effectWatch.observe(
                                reqUrl,
                                request.method,
                                request.isForMainFrame,
                                System.currentTimeMillis(),
                                request.requestHeaders?.get("Accept"),
                            )
                            if (request.isForMainFrame) {
                                pendingMainAddress.set(reqUrl)
                            }
                        }
                    }
                    return super.shouldInterceptRequest(view, request)
                }

                override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                    val current = entries[tab.id]?.takeIf { it.webView === view } ?: return
                    val committed = current.committedAddress ?: return settleInDocument(tab.id, current, url)
                    val page = current.webView
                    if (committed == url) {
                        current.load?.let { onAddressReplaced(it, committed, page.title, page.canGoBack(), page.canGoForward()) }
                        return
                    }
                    current.navigationGen += 1L
                    onAddressChanged(tab.id)
                    if (isReload) return
                    val load = current.load ?: return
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
                    current.shownAddress = null
                    current.startedAddress = url?.takeIf { it.isNotBlank() }
                    current.navigationGen += 1L
                    clearFind(current)
                    current.blobCapture?.cancel()
                    current.readingWorld?.pageStarted(url)
                    current.controlChannel?.interrupt("Navigation started", navigation = true)
                    current.load = current.startedAddress?.let {
                        onPageStarted(tab.id, it, current.lastExecutedCommandSeq, pendingMainAddress.requested())
                    }
                    armLoadTimeout(tab.id, current)
                }

                override fun onPageCommitVisible(view: WebView?, url: String?) {
                    val managed = entries[tab.id]?.takeIf { it.webView === view } ?: return
                    clearLoadTimeout(managed)
                    managed.upgradedHost = null
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    val managed = entries[tab.id]?.takeIf { it.webView === view } ?: return
                    clearLoadTimeout(managed)
                    managed.upgradedHost = null
                    val load = managed.load ?: run {
                        if (managed.pendingMainAddress.end(url)) navigationDeclined(tab.id)
                        return
                    }
                    val page = managed.webView
                    var secure = false
                    val finishedUrl = managed.pendingMainAddress.commitFinish(url, page.url, managed.startedAddress) { address ->
                        secure = BrowserUrlEngine.isSecureUrl(address) && runCatching { page.certificate != null }.getOrDefault(false)
                        onPageFinished(load, address, page.title, page.canGoBack(), page.canGoForward(), secure)
                    } ?: run {
                        if (url != page.url) managed.pendingMainAddress.end(url)
                        return
                    }
                    managed.committedAddress = finishedUrl
                    val expectedGen = ++managed.navigationGen
                    if (managed.pendingSearch && !managed.isPrivate && secure && page.isShown &&
                        isCurrentSearch(tab.id, managed.lastExecutedCommandSeq) &&
                        BrowserUrlEngine.isEligibleForPageTextExtraction(finishedUrl)
                    ) {
                        val seq = managed.lastExecutedCommandSeq
                        val query = managed.pendingSiteQuery
                        if (query != null && SiteSearch.valid(query)) {
                            runSpaSiteSearch(managed, tab.id, seq, expectedGen, finishedUrl, query, attempt = 0)
                        } else {
                            runFallbackSearchFormCheck(managed, tab.id, seq, expectedGen, finishedUrl)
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

                override fun onFormResubmission(view: WebView?, dontResend: Message?, resend: Message?) {
                    if (dontResend == null || resend == null) return
                    if (entries[tab.id]?.webView !== view) {
                        dontResend.sendToTarget()
                        return
                    }
                    onFormResubmission(tab.id, dontResend, resend)
                }

                override fun onReceivedHttpAuthRequest(
                    view: WebView?,
                    handler: HttpAuthHandler?,
                    host: String?,
                    realm: String?,
                ) {
                    if (handler == null) return
                    val managed = entries[tab.id]?.takeIf { it.webView === view } ?: run {
                        handler.cancel()
                        return
                    }
                    onHttpAuthRequest(tab.id, handler, host.orEmpty(), realm.orEmpty(), managed.startedAddress ?: managed.webView.url)
                }

                override fun onReceivedHttpError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    errorResponse: WebResourceResponse?,
                ) {
                    if (request?.isForMainFrame != true || errorResponse == null) return
                    val managed = entries[tab.id]?.takeIf { it.webView === view } ?: return
                    onHttpError(tab.id, errorResponse.statusCode, managed.load)
                }

                override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                    handler?.cancel()
                    val managed = entries[tab.id]?.takeIf { it.webView === view } ?: return
                    clearLoadTimeout(managed)
                    val load = managed.load ?: return
                    val failed = error?.url ?: return
                    if (BrowserUrlEngine.sanitizeWebUrl(failed) == load.requestedUrl || failed == managed.webView.url) {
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
                    clearLoadTimeout(managed)
                    val load = managed.load ?: return
                    val failed = request.url.toString()
                    if (BrowserUrlEngine.sanitizeWebUrl(failed) != load.requestedUrl && failed != managed.webView.url) return
                    val desc = error?.description?.toString().orEmpty()
                    onNavigationError(tab.id, desc.ifBlank { "Unable to reach page." }, load)
                }

                override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                    val managed = entries.remove(tab.id)?.takeIf { it.webView === view } ?: return true
                    destroyManaged(managed)
                    onRendererGone(tab.id)
                    return true
                }
            }
        }

        val mobileUa = BrowserUrlEngine.sanitizeMobileUserAgent(webView.settings.userAgentString)
        return ManagedWebView(
            webView = webView,
            mobileUserAgent = mobileUa,
            isPrivate = tab.isPrivate,
            openerTabId = openerTabId,
            readingWorld = readingWorld,
            blobCapture = blobCapture,
            effectWatch = effectWatch,
            controlChannel = controlChannel,
            isDesktopMode = tab.isDesktopMode,
            pendingMainAddress = pendingMainAddress,
        ).also { managed ->
            applyDesktopMode(managed, tab.isDesktopMode)
        }
    }

    private fun runSpaSiteSearch(
        managed: ManagedWebView,
        tabId: String,
        seq: Long,
        expectedGen: Long,
        finishedUrl: String,
        query: String,
        attempt: Int,
    ) {
        val page = managed.webView
        page.evaluateJavascript(SiteSearch.script(query)) { raw ->
            if (entries[tabId] !== managed || !managed.pendingSearch || !page.isShown ||
                managed.lastExecutedCommandSeq != seq || managed.navigationGen != expectedGen ||
                page.url != finishedUrl || !isCurrentSearch(tabId, seq)
            ) return@evaluateJavascript
            when (SiteSearch.answer(raw)) {
                SiteSearch.SUBMITTED -> {
                    managed.pendingSearch = false
                    managed.pendingSiteQuery = null
                }
                SiteSearch.LOADING -> {
                    if (attempt < MAX_SPA_SEARCH_RETRIES) {
                        page.postDelayed(
                            { runSpaSiteSearch(managed, tabId, seq, expectedGen, finishedUrl, query, attempt + 1) },
                            SPA_SEARCH_RETRY_MS,
                        )
                    } else {
                        runFallbackSearchFormCheck(managed, tabId, seq, expectedGen, finishedUrl)
                    }
                }
                else -> runFallbackSearchFormCheck(managed, tabId, seq, expectedGen, finishedUrl)
            }
        }
    }

    private fun runFallbackSearchFormCheck(
        managed: ManagedWebView,
        tabId: String,
        seq: Long,
        expectedGen: Long,
        finishedUrl: String,
    ) {
        val page = managed.webView
        page.evaluateJavascript(BrowserPageExtractionCodec.SEARCH_FORM_SCRIPT) { answer ->
            if (entries[tabId] === managed && managed.pendingSearch && page.isShown &&
                managed.lastExecutedCommandSeq == seq && managed.navigationGen == expectedGen &&
                page.url == finishedUrl && isCurrentSearch(tabId, seq)
            ) {
                managed.pendingSearch = false
                managed.pendingSiteQuery = null
                val form = runCatching { JSONObject(answer) }.getOrNull()
                if (form?.optBoolean("missing") == true) {
                    onSearchForm(tabId, seq, null, null)
                } else if (form != null && form.has("address") && form.has("field")) {
                    onSearchForm(tabId, seq, form.optString("address"), form.optString("field"))
                }
            }
        }
    }

    private val ManagedWebView.userAgent: String
        get() = if (isDesktopMode) BrowserUrlEngine.desktopUserAgent(mobileUserAgent) else mobileUserAgent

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
        managed.pendingSiteQuery = null
        when (command.action) {
            BrowserNavAction.FindInPage, is BrowserNavAction.FindNext, BrowserNavAction.ClearFind -> Unit
            else -> {
                clearLoadTimeout(managed)
                managed.load = null
                managed.issued = BrowserLoad(tabId, tab.navigationGeneration, tab.url)
                managed.shownAddress = managed.committedAddress ?: managed.startedAddress ?: managed.shownAddress
                managed.committedAddress = null
                managed.startedAddress = null
                managed.upgradedHost = null
                managed.pendingMainAddress.set(null)
                managed.controlChannel?.interrupt("Navigation command issued", navigation = true)
                managed.navigationGen += 1L
            }
        }
        when (val action = command.action) {
            is BrowserNavAction.LoadUrl -> {
                val rawSafe = BrowserUrlEngine.sanitizeWebUrl(action.url) ?: return
                val upgraded = upgradedAddress(rawSafe)
                val safe = upgraded ?: rawSafe
                if (upgraded != null) managed.upgradedHost = BrowserUrlEngine.httpHost(rawSafe)
                if (action.search != null && (managed.isPrivate || !isCurrentSearch(tabId, command.seq))) {
                    onNavigationError(tabId, "Search cancelled.", BrowserLoad(tabId, tab.navigationGeneration, safe))
                    return
                }
                if (action.search?.siteQuery != null) {
                    managed.pendingSearch = true
                    managed.pendingSiteQuery = action.search.siteQuery
                    webView.postDelayed({
                        if (entries[tabId] === managed && managed.lastExecutedCommandSeq == command.seq &&
                            managed.pendingSearch
                        ) {
                            managed.pendingSearch = false
                            managed.pendingSiteQuery = null
                            if (isCurrentSearch(tabId, command.seq)) {
                                onSearchForm(tabId, command.seq, null, null)
                            }
                        }
                    }, 10_000L)
                }
                managed.readingWorld?.prepare(safe)
                webView.loadUrl(safe)
            }
            BrowserNavAction.GoBack -> if (webView.canGoBack()) {
                managed.readingWorld?.prepareHistory(-1)
                webView.goBack()
            } else onNavigationError(tabId, "No previous page is available.", null)
            BrowserNavAction.GoForward -> if (webView.canGoForward()) {
                managed.readingWorld?.prepareHistory(1)
                webView.goForward()
            } else onNavigationError(tabId, "No next page is available.", null)
            BrowserNavAction.Reload -> {
                managed.readingWorld?.prepare(webView.url)
                webView.reload()
            }
            BrowserNavAction.Stop -> {
                clearLoadTimeout(managed)
                webView.stopLoading()
            }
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
        managed.pendingMainAddress.replaced(mainThread::post)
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

        // Prefer the isolated reading world when ready (spec/app/browser/reading.md).
        val world = managed.readingWorld
        if (!page.isPrivate && world != null && world.ready() && !BrowserPageReading.sensitiveUrl(page.url)) {
            val isolated = suspendCancellableCoroutine<ExtractedPagePayload?> { result ->
                world.evaluate(
                    BrowserPageReading.EXTRACT,
                    { raw ->
                        if (!result.isActive) return@evaluate
                        result.resume(if (current()) BrowserPageExtractionCodec.parseIsolatedReadingResult(raw) else null)
                    },
                    {
                        if (result.isActive) result.resume(null)
                    },
                )
            }
            if (isolated != null) return isolated
            if (!current()) return null
        }

        // Main-world unverified fallback when isolated reading world is unavailable.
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
        val expectedCanonical = AlphaContextContract.canonicalHttpUrl(BrowserUrlEngine.sanitizeWebUrl(expectedUrl)) ?: return
        if (!BrowserUrlEngine.isEligibleForPageTextExtraction(expectedCanonical)) return
        val webView = managed.webView
        runCatching {
            webView.evaluateJavascript(BrowserPageExtractionCodec.PAGE_FIELD_CHECK_SCRIPT) { raw ->
                if (entries[tabId] !== managed || managed.isPrivate || managed.navigationGen != expectedGen) return@evaluateJavascript
                val currentUrl = webView.url
                if (AlphaContextContract.canonicalHttpUrl(BrowserUrlEngine.sanitizeWebUrl(currentUrl)) != expectedCanonical) {
                    return@evaluateJavascript
                }
                val parsed = BrowserPageExtractionCodec.completeScan(raw) ?: return@evaluateJavascript
                onPageTextExtracted(tabId, expectedCanonical, "", false, parsed.sensitiveWithheld)
            }
        }
    }

    private fun destroyManaged(managed: ManagedWebView) {
        clearLoadTimeout(managed)
        managed.navigationGen += 1L
        clearFind(managed)
        managed.readingWorld?.close()
        managed.blobCapture?.close()
        managed.controlChannel?.close()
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
        private const val LOAD_TIMEOUT_MS = 30_000L
        private const val MAX_SPA_SEARCH_RETRIES = 3
        private const val SPA_SEARCH_RETRY_MS = 500L
        private const val PRIVATE_PREFIX = BrowserUrlEngine.PRIVATE_PROFILE_PREFIX
        private val activeProfiles = mutableSetOf<String>()

        fun supportsPrivateTabs(): Boolean = runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        }.getOrDefault(false)

        internal fun applyProductionWebViewSettings(webView: WebView, isPrivate: Boolean) {
            // Use a light canvas so pages omitting explicit body background don't render black-on-black text.
            webView.setBackgroundColor(Color.WHITE)
            webView.importantForAutofill = BrowserAutofillPolicy.importantForAutofill(isPrivate)
            if (isPrivate && android.os.Build.VERSION.SDK_INT >= 30) {
                webView.importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
            }
            webView.settings.apply {
                javaScriptEnabled = true
                // Private tabs live in an isolated ephemeral WebView profile purged on close,
                // so enabling DOM storage keeps modern SPAs working without leaking state.
                domStorageEnabled = true
                setGeolocationEnabled(true)
                allowFileAccess = false
                allowContentAccess = false
                @Suppress("DEPRECATION")
                allowFileAccessFromFileURLs = false
                @Suppress("DEPRECATION")
                allowUniversalAccessFromFileURLs = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                safeBrowsingEnabled = true
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(true)
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                loadWithOverviewMode = true
                useWideViewPort = true
                layoutAlgorithm = WebSettings.LayoutAlgorithm.TEXT_AUTOSIZING
                cacheMode = if (isPrivate) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
                @Suppress("DEPRECATION")
                saveFormData = false
            }
        }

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

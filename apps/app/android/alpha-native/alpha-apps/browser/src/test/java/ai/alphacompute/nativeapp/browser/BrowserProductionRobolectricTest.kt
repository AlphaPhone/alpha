package ai.alphacompute.nativeapp.browser

import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.eliza.plugins.browsersurface.BrowserExternalHandoff
import ai.eliza.plugins.browsersurface.BrowserSitePrompt
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.FrameLayout
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrowserProductionRobolectricTest {

    @Test
    fun productionManifestEnforcesNoCleartextNoDebugCertsAndDeclaresFileProvider() {
        val app = RuntimeEnvironment.getApplication()
        val appInfo = app.applicationInfo
        // Production manifest must set android:usesCleartextTraffic="false".
        assertEquals(
            "Production browser manifest must disable cleartext traffic",
            0,
            appInfo.flags and ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC,
        )

        // Network security config XML must exist, forbid cleartext, and contain zero debug/user/twins certs.
        val resId = app.resources.getIdentifier("browser_network_security_config", "xml", app.packageName)
        assertTrue("browser_network_security_config.xml must be packaged", resId != 0)
        val parser = app.resources.getXml(resId)
        val seenTags = mutableListOf<String>()
        var cleartextAttr: String? = null
        val certSources = mutableListOf<String>()
        var event = parser.eventType
        while (event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            if (event == org.xmlpull.v1.XmlPullParser.START_TAG) {
                seenTags += parser.name
                for (i in 0 until parser.attributeCount) {
                    val attrName = parser.getAttributeName(i)
                    val attrValue = parser.getAttributeValue(i)
                    if (parser.name == "base-config" && attrName == "cleartextTrafficPermitted") {
                        cleartextAttr = attrValue
                    }
                    if (parser.name == "certificates" && attrName == "src") {
                        certSources += attrValue
                    }
                }
            }
            event = parser.next()
        }
        assertEquals("false", cleartextAttr)
        assertEquals(listOf("system"), certSources)
        assertFalse("Production network security config must not contain debug-overrides", "debug-overrides" in seenTags)

        // FileProvider must be registered under ${applicationId}.browser.fileprovider.
        @Suppress("DEPRECATION")
        val pkgInfo = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PROVIDERS)
        val provider = pkgInfo.providers?.firstOrNull { it.authority == "${app.packageName}.browser.fileprovider" }
        assertNotNull("Expected FileProvider authority ${app.packageName}.browser.fileprovider", provider)
        assertFalse("FileProvider must not be exported", provider!!.exported)
        assertTrue("FileProvider must grant URI permissions", provider.grantUriPermissions)
    }

    @Test
    fun packagedAssetsIncludeReadPageAndGeneratedControlChannelScripts() {
        val assets = RuntimeEnvironment.getApplication().assets
        val readPage = assets.open("read-page.js").bufferedReader().use { it.readText() }
        val controlChannel = assets.open("control-channel.js").bufferedReader().use { it.readText() }
        assertTrue("read-page.js must be non-empty", readPage.length > 200)
        assertTrue("control-channel.js must be generated and non-empty", controlChannel.length > 50_000)
        assertTrue("control-channel.js must expose elizaSurfaceControl", controlChannel.contains("elizaSurfaceControl"))
    }

    @Test
    fun intentUriExtractsHttpsFallbackAndSanitizesExternalIntents() {
        val intentUri = "intent://open/item/42#Intent;scheme=exampleapp;package=com.example.app;S.browser_fallback_url=https%3A%2F%2Fshop.example.com%2Fitem%2F42;end"
        assertEquals("https://shop.example.com/item/42", BrowserUrlEngine.intentFallbackUrl(intentUri))

        // Unsafe javascript: fallback is rejected.
        val badFallback = "intent://open#Intent;scheme=exampleapp;S.browser_fallback_url=javascript%3Aalert(1);end"
        assertNull(BrowserUrlEngine.intentFallbackUrl(badFallback))

        val sanitized = BrowserExternalHandoff.intentFor(intentUri, "ai.alphacompute.native.browser", BrowserUrlEngine.HOST_CONFIG)
        assertNotNull(sanitized)
        assertEquals(Intent.ACTION_VIEW, sanitized!!.action)
        assertEquals("com.example.app", sanitized.`package`)
        assertNull(sanitized.component)
        assertEquals(0, sanitized.flags)

        // Addressing our own package via intent: is refused.
        val selfIntent = "intent://open#Intent;scheme=https;package=ai.alphacompute.native.browser;end"
        assertNull(BrowserExternalHandoff.intentFor(selfIntent, "ai.alphacompute.native.browser", BrowserUrlEngine.HOST_CONFIG))
    }

    private class PooledTab(persistence: BrowserPersistence = InMemoryBrowserPersistence()) {
        private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        private val container = FrameLayout(activity).also(activity::setContentView)
        private val mainThread = Handler(Looper.getMainLooper())
        val store = BrowserStore(
            ResilientAlphaAgentTransport(probe = object : BinderBrokerProbe {
                override val ownerSession = MutableStateFlow<ResidentSession?>(null)
                override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean = false
                override fun unbind() = Unit
            }),
            persistence,
        )
        val pool = BrowserWebViewPool(
            context = RuntimeEnvironment.getApplication(),
            isCurrentTab = { store.uiState.value.activeTab === it },
            releaseBackgroundPage = store::releaseBackgroundPage,
            onAddressChanged = {},
            onPageStarted = store::onWebPageStarted,
            onProgressChanged = store::onWebProgressChanged,
            onTitleChanged = store::onWebTitleChanged,
            onPageFinished = store::onWebPageFinished,
            onNavigationError = store::onWebNavigationError,
            onNavigationDeclined = store::onWebNavigationDeclined,
            onFindMatches = store::onFindMatchesUpdated,
            onExternalScheme = { id, uri -> opened.add(id to uri.toString()) },
            onReleaseDownload = { id, url, _, current -> if (current()) downloads.add(id to url) },
            isCurrentSearch = store::isCurrentSearch,
            onSearchForm = { _, _, _, _ -> },
            onAddressReplaced = store::onWebAddressReplaced,
            onCreatePopup = store::openPopupTab,
            onClosePopup = store::closeTab,
            onDownloadRequested = { id, url, _, _, _, _, _, _, _, _ -> downloads.add(id to url) },
            onGeolocationPermission = { _, origin, _, committed, current, _ ->
                asked.add(BrowserSitePrompt.origin(committed, current, origin, false))
            },
            onExternalIntent = { id, url, _ -> opened.add(id to url) },
        )
        val opened = mutableListOf<Pair<String, String>>()
        val downloads = mutableListOf<Pair<String, String>>()
        val asked = mutableListOf<String?>()
        val tab get() = requireNotNull(store.uiState.value.activeTab)
        val view get() = container.getChildAt(0) as WebView
        private val client get() = shadowOf(view).webViewClient

        fun draw() = pool.attachTabToContainer(container, tab, store.uiState.value.findState)
        fun idle() = shadowOf(Looper.getMainLooper()).idle()
        private fun mainFrame(url: String, tapped: Boolean) = object : WebResourceRequest {
            override fun getUrl() = Uri.parse(url)
            override fun isForMainFrame() = true
            override fun isRedirect() = false
            override fun hasGesture() = tapped
            override fun getMethod() = "GET"
            override fun getRequestHeaders() = emptyMap<String, String>()
        }
        fun open(url: String) {
            store.navigateActiveTab(url)
            draw()
            client.shouldInterceptRequest(view, mainFrame(url, tapped = false))
            idle()
        }
        fun replacing(url: String, next: () -> Unit) {
            mainThread.post { finished(url) }
            next()
        }
        fun started(url: String) = client.onPageStarted(view, url, null)
        fun finished(url: String) = client.onPageFinished(view, url)
        fun show(url: String) {
            open(url)
            shadowOf(view).pushEntryToHistory(url)
            started(url)
            finished(url)
        }
        fun request(url: String, tapped: Boolean = true, from: WebView = view) =
            shadowOf(from).webViewClient.shouldOverrideUrlLoading(from, mainFrame(url, tapped)).also { idle() }
        fun followLink(url: String) {
            request(url)
            shadowOf(view).pushEntryToHistory(url)
            started(url)
        }
        fun moveInDocument(url: String) {
            shadowOf(view).pushEntryToHistory(url)
            client.doUpdateVisitedHistory(view, url, false)
        }
        fun stepBack() {
            store.goBack()
            draw()
        }
        fun visited(url: String) = client.doUpdateVisitedHistory(view, url, false)
        fun download(url: String, from: WebView = view) =
            shadowOf(from).downloadListener.onDownloadStart(url, "", "", "application/zip", 1L)
        fun popup(): WebView {
            val transport = view.WebViewTransport()
            val message = Message.obtain(Handler(Looper.getMainLooper())).apply { obj = transport }
            assertTrue(shadowOf(view).webChromeClient.onCreateWindow(view, false, true, message))
            return requireNotNull(transport.webView)
        }
        fun askLocation(origin: String) =
            shadowOf(view).webChromeClient.onGeolocationPermissionsShowPrompt(origin) { _, _, _ -> }
    }

    // spec/app/browser/address.md, "Back and forward move through the tab's own pages"; spec/app/browser/address.md, "A page that replaces its own address at its own origin, without loading another document, is still the same load"
    @Test
    fun backInsideThePagesOwnDocumentShowsTheEntryItWentBackTo() {
        val page = PooledTab()
        page.show("https://spa.example/a")
        val generation = page.tab.navigationGeneration

        page.moveInDocument("https://spa.example/a")
        assertTrue(page.tab.canGoBack)
        assertEquals(generation, page.tab.navigationGeneration)
        page.stepBack()
        page.visited("https://spa.example/a")
        assertTrue(page.tab.shareable)

        page.moveInDocument("https://spa.example/b")
        page.stepBack()
        assertTrue(page.tab.isLoading)
        page.visited("https://other.example/")
        assertTrue(page.tab.isLoading)
        page.visited(requireNotNull(page.view.url))
        assertEquals("https://spa.example/a", page.tab.url)
        assertTrue(page.tab.shareable)
        page.moveInDocument("https://spa.example/c")
        assertEquals("https://spa.example/c", page.tab.url)
    }

    // spec/app/browser/address.md, "Story: Watch a page load"; spec/app/browser/index.md, "A tab a page opens is as private as the page, is shown, and is closed again when eight are open or the tabs are not settled"
    @Test
    fun anAddressThatEndsWithoutAPageLeavesTheTabOnItsOwnPage() {
        val file = "https://files.example/file.zip"
        val page = PooledTab()
        page.open(file)
        page.download(file)
        assertTrue(page.tab.isBlank)
        assertFalse(page.tab.isLoading)

        page.show("https://site.example/a")
        val id = page.tab.id
        page.open(file)
        page.download(file)
        assertEquals("https://site.example/a", page.tab.url)
        assertTrue(page.tab.shareable)

        shadowOf(page.view).pushEntryToHistory("https://site.example/a")
        page.request(file)
        page.download(file)
        page.moveInDocument("https://site.example/b")
        assertEquals("https://site.example/b", page.tab.url)
        page.request("https://site.example/empty")
        page.finished("https://site.example/empty")
        page.moveInDocument("https://site.example/c")
        assertEquals("https://site.example/c", page.tab.url)
        page.request("https://site.example/next")
        page.moveInDocument("https://site.example/d")
        assertEquals("https://site.example/c", page.tab.url)

        page.store.openNewTab()
        page.store.selectTab(id)
        val popup = page.popup()
        assertEquals(3, page.store.uiState.value.tabs.size)
        page.request(file, from = popup)
        page.download(file, popup)
        assertEquals(id, page.tab.id)
        assertEquals(2, page.store.uiState.value.tabs.size)
        assertEquals(List(4) { id to file }, page.downloads)

        page.show("https://site.example/e")
        val release = "https://github.com/AlphaPhone/alpha/releases/download/alpha-v12/alpha-app.apk"
        page.request(release)
        val releasePopup = page.popup()
        page.draw()
        page.request(release, from = releasePopup)
        page.draw()
        page.idle()
        assertEquals(id, page.tab.id)
        assertEquals(2, page.store.uiState.value.tabs.size)
        assertEquals(List(2) { id to release }, page.downloads.drop(4))
    }

    // spec/app/browser/address.md, "Story: Watch a page load"; spec/app/browser/address.md, "Stop ends the load under way, and its late answer is refused"
    @Test
    fun theLateEndOfAReplacedRequestLeavesTheNewOneForTheSameAddressLoading() {
        val slow = "https://slow.example/a"
        val page = PooledTab()
        page.open(slow)
        page.replacing(slow) { page.open(slow) }
        assertTrue(page.tab.isLoading)
        assertNull(page.tab.errorMessage)
        page.finished(slow)
        assertFalse(page.tab.isLoading)

        page.show("https://site.example/a")
        page.followLink("https://site.example/b")
        page.store.reloadOrStop()
        page.draw()
        page.request(slow)
        page.replacing(slow) { page.followLink(slow) }
        assertTrue(page.tab.isLoading)
        assertEquals(slow, page.tab.url)

        val shown = "https://site.example/c"
        page.show(shown)
        val release = "https://github.com/AlphaPhone/alpha/releases/download/alpha-v12/alpha-app.apk"
        for (link in listOf("mailto:a@site.example", "market://details?id=a.b", "intent://x#Intent;scheme=exampleapp;package=a.b;end", release)) {
            page.open(slow)
            page.replacing(slow) { assertTrue(page.request(link)) }
            assertFalse(link, page.tab.isLoading)
            assertEquals(link, shown, page.tab.url)
        }
    }

    // spec/app/browser/index.md, "A tab a page opens is as private as the page, is shown, and is closed again when eight are open or the tabs are not settled"
    @Test
    fun aMailOrPhoneLinkOpensAnotherAppOnlyFromATapAndClosesThePopupItCameIn() {
        val page = PooledTab()
        page.show("https://site.example/a")
        val id = page.tab.id
        assertTrue(page.request("tel:123", tapped = false))
        assertEquals(emptyList<Pair<String, String>>(), page.opened)
        assertTrue(page.request("tel:123"))
        assertTrue(page.request("mailto:a@site.example", tapped = false, from = page.popup()))
        assertEquals(listOf(id to "tel:123", id to "mailto:a@site.example"), page.opened)
        assertTrue(page.request("market://details?id=a.b", from = page.popup()))
        assertEquals(id to "market://details?id=a.b", page.opened.last())
        assertTrue(page.request("intent://x#Intent;scheme=exampleapp;package=a.b;end", from = page.popup()))
        assertEquals(listOf(id), page.store.uiState.value.tabs.map { it.id })
        assertTrue(page.request("alphaphone://callback/x", tapped = false))
        assertEquals(id to "alphaphone://callback/x", page.opened.last())
    }

    // spec/app/browser/address.md, "Story: Watch a page load"
    @Test
    fun aPageStillLoadingCanAskForLocationAndAnotherOriginCannot() {
        val page = PooledTab()
        page.open("https://site.example/a")
        page.askLocation("https://site.example")
        page.started("https://site.example/a")
        page.askLocation("https://site.example")
        page.askLocation("https://frame.example")
        page.finished("https://site.example/a")
        page.askLocation("https://site.example")
        assertEquals(listOf(null, "https://site.example", null, "https://site.example"), page.asked)
    }

    // spec/app/browser/address.md, "Stop ends the load under way, and its late answer is refused"; spec/app/browser/address.md, "A page can go on to another page by itself, through a link or a redirect"
    @Test
    fun aLinkFollowedAfterStopBecomesTheTabsPageButTheStoppedLoadsLateStartDoesNot() {
        val page = PooledTab()
        page.open("https://example.org/a")
        page.started("https://example.org/a")
        page.store.reloadOrStop()
        page.started("https://example.org/a")
        page.draw()
        page.started("https://example.org/a")
        page.finished("https://example.org/a")
        assertTrue(page.tab.stopped)
        assertFalse(page.tab.isLoading)

        page.followLink("https://other.example/b")
        assertEquals("https://other.example/b", page.store.uiState.value.omniboxText)
        assertTrue(page.tab.isLoading)
        page.finished("https://other.example/b")
        assertEquals("https://other.example/b", page.tab.url)
        assertTrue(page.tab.committed)
    }

    // spec/app/browser/address.md, "Story: Watch a page load"
    @Test
    fun aNavigationTheOwnerDeclinedLeavesTheTabOnThePageItStillShows() {
        val saved = InMemoryBrowserPersistence()
        val page = PooledTab(saved)
        val shown = "https://example.org/form"
        page.open(shown)
        page.started(shown)
        page.finished(shown)
        val before = page.tab

        page.open("https://other.example/")
        page.pool.navigationDeclined(before.id)
        page.store.reloadActiveTab()
        page.draw()
        page.pool.navigationDeclined(before.id)
        assertEquals(before.copy(lastCommand = page.tab.lastCommand, navigationGeneration = page.tab.navigationGeneration), page.tab)
        assertFalse(page.tab.stopped)
        assertEquals(shown, page.store.uiState.value.omniboxText)
        assertEquals(shown, saved.loadTabs().single().url)
        assertEquals(1, saved.loadHistory().size)
        page.pool.navigationDeclined(before.id)
        assertTrue(page.tab.committed)

        page.followLink("https://example.org/loading")
        page.open("https://other.example/")
        page.pool.navigationDeclined(before.id)
        assertEquals("https://example.org/loading", page.tab.url)
        assertFalse(page.tab.isLoading)
        assertNull(page.tab.errorMessage)
    }

    private class RecordingWebView(context: Context) : WebView(context) {
        var appliedBackgroundColor: Int? = null
        override fun setBackgroundColor(color: Int) {
            appliedBackgroundColor = color
            super.setBackgroundColor(color)
        }
    }

    @Test
    fun webViewHostConfiguresPopupsPrivateDomStorageTextAutosizingAndWhiteCanvas() {
        val app = RuntimeEnvironment.getApplication()
        val normalWebView = RecordingWebView(app)
        val privateWebView = RecordingWebView(app)

        // Mirror WebView pool configuration through BrowserWebViewPool helper.
        BrowserWebViewPool.applyProductionWebViewSettings(normalWebView, isPrivate = false)
        BrowserWebViewPool.applyProductionWebViewSettings(privateWebView, isPrivate = true)

        assertTrue(normalWebView.settings.javaScriptEnabled)
        assertTrue(normalWebView.settings.domStorageEnabled)
        assertTrue(normalWebView.settings.supportMultipleWindows())
        assertFalse(normalWebView.settings.javaScriptCanOpenWindowsAutomatically)
        assertEquals(WebSettings.LayoutAlgorithm.TEXT_AUTOSIZING, normalWebView.settings.layoutAlgorithm)
        assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, normalWebView.settings.mixedContentMode)
        assertEquals(Color.WHITE, normalWebView.appliedBackgroundColor)

        // Private tabs MUST have domStorageEnabled = true so modern SPAs work in ephemeral private profile!
        assertTrue("Private tabs must enable DOM storage on their isolated profile", privateWebView.settings.domStorageEnabled)
        assertTrue(privateWebView.settings.supportMultipleWindows())
        assertEquals(WebSettings.LayoutAlgorithm.TEXT_AUTOSIZING, privateWebView.settings.layoutAlgorithm)
        assertEquals(Color.WHITE, privateWebView.appliedBackgroundColor)
    }
}

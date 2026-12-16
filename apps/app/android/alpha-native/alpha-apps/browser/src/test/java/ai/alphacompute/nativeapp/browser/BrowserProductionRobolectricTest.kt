package ai.alphacompute.nativeapp.browser

import ai.eliza.plugins.browsersurface.BrowserExternalHandoff
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.webkit.WebSettings
import android.webkit.WebView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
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

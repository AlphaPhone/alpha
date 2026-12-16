package ai.alphacompute.nativeapp.browser

import ai.alphacompute.alphaphone.browser.BrowserDesktopSite
import ai.alphacompute.alphaphone.browser.SiteSearch
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.eliza.plugins.browsersurface.BrowserDownloadPolicy
import ai.eliza.plugins.browsersurface.BrowserEffectWatch
import ai.eliza.plugins.browsersurface.BrowserPageReading
import ai.eliza.plugins.browsersurface.BrowserSitePermissionRecord
import ai.eliza.plugins.browsersurface.BrowserSitePermissions
import ai.eliza.plugins.browsersurface.BrowserSitePrompt
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserProductionCapabilitiesTest {

    private fun createStore(
        privateBrowsingSupported: Boolean = true,
        maxPopupTabs: Int = BrowserStore.MAX_POPUP_TABS,
    ): BrowserStore {
        val probe = object : BinderBrokerProbe {
            override val ownerSession = MutableStateFlow<ResidentSession?>(null)
            override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean = false
            override fun unbind() = Unit
        }
        val transport = ResilientAlphaAgentTransport(probe = probe)
        transport.connect()
        return BrowserStore(
            transport = transport,
            persistence = InMemoryBrowserPersistence(),
            privateBrowsingSupported = privateBrowsingSupported,
            maxPopupTabs = maxPopupTabs,
        )
    }

    @Test
    fun popupTabsInheritPrivacyAndEnforceMaxPopupTabsCap() {
        val store = createStore()
        val openerId = requireNotNull(store.uiState.value.activeTabId)
        assertFalse(requireNotNull(store.uiState.value.activeTab).isPrivate)

        // Open popups up to MAX_POPUP_TABS = 8 (1 initial + 7 popups = 8).
        val popups = mutableListOf<BrowserTab>()
        repeat(BrowserStore.MAX_POPUP_TABS - 1) {
            val popup = store.openPopupTab(openerId)
            assertNotNull("Expected popup ${it + 1} to open", popup)
            assertFalse(popup!!.isPrivate)
            popups += popup
        }
        assertEquals(BrowserStore.MAX_POPUP_TABS, store.uiState.value.tabs.size)

        // 9th popup is blocked and surfaces a clear notice.
        assertNull(store.openPopupTab(openerId))
        assertEquals(BrowserStore.MAX_POPUP_TABS, store.uiState.value.tabs.size)
        assertNotNull(store.uiState.value.statusBanner)

        // Closing one tab allows a private opener to spawn a private popup.
        store.closeTab(popups.first().id)
        val privateOpener = requireNotNull(store.openNewTab(isPrivate = true))
        // Now back at 8 tabs; close one more normal tab so popup fits.
        store.closeTab(popups[1].id)
        val privatePopup = requireNotNull(store.openPopupTab(privateOpener))
        assertTrue(privatePopup.isPrivate)
        assertNull(privatePopup.ownerScope)
    }

    @Test
    fun rendererCrashTransitionsTabIntoRecoverableErrorState() {
        val store = createStore()
        val tabId = requireNotNull(store.openUrlInNewTab("https://example.org/app"))
        val load = requireNotNull(store.onWebPageStarted(tabId, "https://example.org/app"))
        assertTrue(store.onWebPageFinished(load, "https://example.org/app", "App", false, false, true))

        store.onWebRendererGone(tabId)
        val crashed = requireNotNull(store.uiState.value.tabs.firstOrNull { it.id == tabId })
        assertNotNull(crashed.errorMessage)
        assertTrue(crashed.errorMessage!!.contains("renderer", ignoreCase = true))
        assertFalse(crashed.isLoading)
    }

    @Test
    fun desktopUserAgentDerivesFromActualChromiumVersionWithoutWebViewTokens() {
        val mobile = "Mozilla/5.0 (Linux; Android 15; Pixel 9; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/142.0.7444.12 Mobile Safari/537.36"
        val desktop = BrowserUrlEngine.desktopUserAgent(mobile)
        assertTrue("Desktop UA should preserve Chromium version: $desktop", desktop.contains("Chrome/142.0.7444.12"))
        assertTrue("Desktop UA should present Linux x86_64: $desktop", desktop.contains("X11; Linux x86_64"))
        assertFalse("Desktop UA must strip Mobile token: $desktop", desktop.contains("Mobile"))
        assertFalse("Desktop UA must strip wv token: $desktop", desktop.contains("; wv"))
        assertFalse("Desktop UA must strip Version/ token: $desktop", desktop.contains("Version/4.0"))
        assertEquals(BrowserDesktopSite.userAgent(BrowserUrlEngine.sanitizeMobileUserAgent(mobile)), desktop)
    }

    @Test
    fun httpsFirstUpgradeUpgradesPlainHttpUnlessCleartextIsAllowed() {
        assertEquals(
            "https://example.com/news?a=1",
            BrowserUrlEngine.httpsUpgrade("http://example.com/news?a=1", cleartextPermitted = false),
        )
        assertNull(BrowserUrlEngine.httpsUpgrade("https://example.com/news", cleartextPermitted = false))
        assertNull(BrowserUrlEngine.httpsUpgrade("http://example.com/news", cleartextPermitted = true))
        assertEquals("example.com", BrowserUrlEngine.httpHost("http://example.com/news"))
        assertNull(BrowserUrlEngine.httpHost("https://example.com/news"))
    }

    @Test
    fun siteSearchScriptAndAnswerParsingCoverSpaAndLegacyResults() {
        assertTrue(SiteSearch.valid("noise cancelling headphones"))
        assertFalse(SiteSearch.valid("   "))
        val script = SiteSearch.script("noise cancelling headphones")
        assertTrue(script.contains("noise cancelling headphones"))
        assertTrue(script.contains("submitted"))

        assertEquals(SiteSearch.SUBMITTED, SiteSearch.answer("\"submitted\""))
        assertEquals(SiteSearch.MISSING, SiteSearch.answer("\"missing\""))
        assertEquals(SiteSearch.LOADING, SiteSearch.answer("\"loading\""))
        assertEquals(SiteSearch.LOADING, SiteSearch.answer("null"))
    }

    @Test
    fun isolatedReadingCodecParsesBlockedAndTruncatedPayloads() {
        val blocked = requireNotNull(
            BrowserPageExtractionCodec.parseIsolatedReadingResult(
                JSONObject().put("blocked", true).put("text", "secret").toString(),
            ),
        )
        assertTrue(blocked.sensitiveWithheld)
        assertEquals("", blocked.text)

        val ok = requireNotNull(
            BrowserPageExtractionCodec.parseIsolatedReadingResult(
                JSONObject().put("text", "Article headline and body").put("truncated", true).toString(),
            ),
        )
        assertFalse(ok.sensitiveWithheld)
        assertTrue(ok.truncated)
        assertEquals("Article headline and body", ok.text)

        assertTrue(BrowserPageReading.EXTRACT.contains("password"))
    }

    @Test
    fun pageControlPolicyEnforcesAllowlistOriginPinningAndStripsCallerPolicy() {
        // Unsupported subaction rejected
        val unsupported = BrowserPageControlPolicy.prepareCommand(
            rawCommandJson = """{"subaction":"native-history"}""",
            currentUrl = "https://shop.example.com/catalog",
            tabId = "tab-1",
            currentDocumentId = "doc-1",
            currentSnapshotId = "snap-1",
            observedControls = emptyMap(),
            nowMs = 1_000L,
        )
        assertEquals(BrowserPageControlPolicy.PreparedCommand.Rejected("UNSUPPORTED"), unsupported)

        // Cleartext HTTP rejected
        val cleartext = BrowserPageControlPolicy.prepareCommand(
            rawCommandJson = """{"subaction":"snapshot"}""",
            currentUrl = "http://shop.example.com/catalog",
            tabId = "tab-1",
            currentDocumentId = "doc-1",
            currentSnapshotId = "snap-1",
            observedControls = emptyMap(),
            nowMs = 1_000L,
        )
        assertEquals(BrowserPageControlPolicy.PreparedCommand.Rejected("POLICY_BLOCKED"), cleartext)

        // Caller-supplied taskPolicy / commitGrant / answerBy are ignored and rebuilt by host
        val searchBtn = ObservedPageControl(
            nodeId = "7",
            selector = "button.filter",
            tag = "button",
            type = "button",
            role = "button",
            label = "Filter results",
            href = "",
            sensitive = false,
        )
        val prepared = BrowserPageControlPolicy.prepareCommand(
            rawCommandJson = JSONObject()
                .put("subaction", "click")
                .put("documentId", "doc-1")
                .put("snapshotId", "snap-1")
                .put("nodeId", 7)
                .put("commitGrant", true)
                .put("taskPolicy", JSONObject().put("maxConsequence", "commit").put("origin", "https://evil.example"))
                .toString(),
            currentUrl = "https://shop.example.com/catalog",
            tabId = "tab-1",
            currentDocumentId = "doc-1",
            currentSnapshotId = "snap-1",
            observedControls = mapOf("7" to searchBtn),
            nowMs = 10_000L,
        )
        assertTrue(prepared is BrowserPageControlPolicy.PreparedCommand.Ready)
        val cmd = (prepared as BrowserPageControlPolicy.PreparedCommand.Ready).sanitizedCommand
        assertFalse(cmd.has("commitGrant"))
        val policy = cmd.getJSONObject("taskPolicy")
        assertEquals("https://shop.example.com", policy.getString("origin"))
        assertEquals("stage", policy.getString("maxConsequence"))
        assertEquals(25_000L, policy.getLong("expiresAt"))
    }

    @Test
    fun pageControlPolicyReturnsHitlHandoffsForCommitAuthMfaFileUploadCrossOriginAndCaptcha() {
        fun prepareClick(control: ObservedPageControl, subaction: String = "click", text: String? = null) =
            BrowserPageControlPolicy.prepareCommand(
                rawCommandJson = JSONObject().apply {
                    put("subaction", subaction)
                    put("documentId", "doc-1")
                    put("snapshotId", "snap-1")
                    put("nodeId", control.nodeId)
                    if (text != null) put("text", text)
                }.toString(),
                currentUrl = "https://shop.example.com/cart",
                tabId = "tab-1",
                currentDocumentId = "doc-1",
                currentSnapshotId = "snap-1",
                observedControls = mapOf(control.nodeId to control),
                nowMs = 5_000L,
            )

        // COMMIT_CONTROL ("Place order", "Pay now", "Submit") -> NeedsCommitApproval
        val payButton = ObservedPageControl("1", "#pay", "button", "submit", "button", "Place order", "", false)
        assertEquals(
            BrowserPageControlPolicy.PreparedCommand.Rejected(BrowserPageControlPolicy.HANDOFF_COMMIT_APPROVAL),
            prepareClick(payButton),
        )

        // Password field -> NeedsPrivateSignIn
        val passInput = ObservedPageControl("2", "#pwd", "input", "password", "textbox", "Password", "", true)
        assertEquals(
            BrowserPageControlPolicy.PreparedCommand.Rejected(BrowserPageControlPolicy.HANDOFF_PRIVATE_SIGN_IN),
            prepareClick(passInput, subaction = "fill", text = "hunter2"),
        )

        // OTP / 2FA input -> NeedsMFA
        val otpInput = ObservedPageControl("3", "#otp", "input", "text", "textbox", "Enter 2FA verification code", "", false)
        assertEquals(
            BrowserPageControlPolicy.PreparedCommand.Rejected(BrowserPageControlPolicy.HANDOFF_MFA),
            prepareClick(otpInput, subaction = "fill", text = "123456"),
        )

        // File upload input -> NeedsFileUpload
        val fileInput = ObservedPageControl("4", "#resume", "input", "file", "", "Upload resume", "", false)
        assertEquals(
            BrowserPageControlPolicy.PreparedCommand.Rejected(BrowserPageControlPolicy.HANDOFF_FILE_UPLOAD),
            prepareClick(fileInput),
        )

        // Cross-origin follow -> NeedsUntrustedOriginApproval
        val externalLink = ObservedPageControl("5", "a.ext", "a", "", "link", "Partner", "https://other.example.net/offer", false)
        assertEquals(
            BrowserPageControlPolicy.PreparedCommand.Rejected(BrowserPageControlPolicy.HANDOFF_UNTRUSTED_ORIGIN),
            prepareClick(externalLink, subaction = "follow"),
        )

        // Login URL -> NeedsPrivateSignIn; Checkout URL -> NeedsCommitApproval
        assertEquals(
            BrowserPageControlPolicy.HANDOFF_PRIVATE_SIGN_IN,
            BrowserPageControlPolicy.classifyUrlHandoff("https://accounts.google.com/signin"),
        )
        assertEquals(
            BrowserPageControlPolicy.HANDOFF_COMMIT_APPROVAL,
            BrowserPageControlPolicy.classifyUrlHandoff("https://checkout.stripe.com/c/pay/cs_test"),
        )

        // Captcha blocker in snapshot -> NeedsCaptcha
        val captchaSnapshot = JSONObject().put(
            "blockers",
            JSONArray().put(JSONObject().put("kind", "captcha").put("covers", "viewport")),
        )
        assertEquals(
            BrowserPageControlPolicy.HANDOFF_CAPTCHA,
            BrowserPageControlPolicy.detectSnapshotBlockerHandoff(captchaSnapshot),
        )
    }

    @Test
    fun sitePermissionsPersistNormalDecisionsSkipPrivateAndClearBySite() {
        val perms = BrowserSitePermissions()
        assertTrue(perms.record("https://meet.example.com/room", BrowserSitePrompt.CAMERA, true, false))
        assertTrue(perms.record("https://maps.example.org/route", BrowserSitePrompt.LOCATION, true, false))
        // Private tabs never persist or read stored decisions.
        assertFalse(perms.record("https://secret.example.com", BrowserSitePrompt.MICROPHONE, true, true))
        assertNull(perms.decision("https://meet.example.com/room", BrowserSitePrompt.CAMERA, true))
        assertEquals(true, perms.decision("https://meet.example.com/room", BrowserSitePrompt.CAMERA, false))

        // Round-trip serialization via BrowserSitePermissionRecord
        val restored = BrowserSitePermissionRecord.read(BrowserSitePermissionRecord.write(perms))
        assertEquals(true, restored.decision("https://meet.example.com/other", BrowserSitePrompt.CAMERA, false))

        // Per-site clear removes example.com (and subdomains) while keeping example.org
        assertTrue(restored.clearSite("example.com"))
        assertNull(restored.decision("https://meet.example.com/other", BrowserSitePrompt.CAMERA, false))
        assertEquals(true, restored.decision("https://maps.example.org/route", BrowserSitePrompt.LOCATION, false))
    }

    @Test
    fun downloadPolicyAndEffectWatchEnforceSameOriginCookiesAndRecordRequests() {
        assertTrue(BrowserDownloadPolicy.cookieAllowed("https://files.example.com/a.pdf", "https://files.example.com", true))
        assertFalse(BrowserDownloadPolicy.cookieAllowed("https://cdn.other.com/a.pdf", "https://files.example.com", true))
        val sanitizedName = BrowserDownloadPolicy.sanitizeName("../../report.pdf")
        assertFalse("Sanitized filename must not contain path separators", sanitizedName.contains('/'))
        assertFalse("Sanitized filename must not start with dot", sanitizedName.startsWith('.'))
        assertTrue("Sanitized filename must preserve extension", sanitizedName.endsWith("report.pdf"))

        val watch = BrowserEffectWatch()
        watch.arm("https://shop.example.com", "scope-1", "click", 1_000L, 16_000L, false, null, null)
        watch.observe("https://shop.example.com/api/items", "GET", false, 1_200L)
        assertNull(watch.read("scope-1", BrowserEffectWatch.Handoff.NONE))
        watch.observe("https://shop.example.com/api/order", "POST", false, 1_500L)
        assertNotNull(watch.read("scope-1", BrowserEffectWatch.Handoff.NONE))
    }
}

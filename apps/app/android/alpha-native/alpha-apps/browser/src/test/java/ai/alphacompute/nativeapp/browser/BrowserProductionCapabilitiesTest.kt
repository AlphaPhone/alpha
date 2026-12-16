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

        // COMMIT_CONTROL ("Place order", "Pay now", "Submit") -> NeedsCommitApproval with payment metadata
        val payButton = ObservedPageControl("1", "#pay", "button", "submit", "button", "Place order", "", false)
        val payRejected = prepareClick(payButton) as BrowserPageControlPolicy.PreparedCommand.Rejected
        assertEquals(BrowserPageControlPolicy.HANDOFF_COMMIT_APPROVAL, payRejected.errorCode)
        assertNotNull(payRejected.detailJson)
        val payDetail = JSONObject(payRejected.detailJson!!)
        assertEquals(BrowserPageControlPolicy.HANDOFF_COMMIT_APPROVAL, payDetail.getString("handoff"))
        assertEquals("payment", payDetail.getString("category"))
        assertEquals("Place order", payDetail.getString("label"))

        // Password field -> NeedsPrivateSignIn (never leaks sensitive label in detailJson)
        val passInput = ObservedPageControl("2", "#pwd", "input", "password", "textbox", "Password", "", true)
        val passRejected = prepareClick(passInput, subaction = "fill", text = "hunter2") as BrowserPageControlPolicy.PreparedCommand.Rejected
        assertEquals(BrowserPageControlPolicy.HANDOFF_PRIVATE_SIGN_IN, passRejected.errorCode)
        assertFalse(JSONObject(passRejected.detailJson!!).has("label"))

        // OTP / 2FA input -> NeedsMFA
        val otpInput = ObservedPageControl("3", "#otp", "input", "text", "textbox", "Enter 2FA verification code", "", false)
        assertEquals(
            BrowserPageControlPolicy.HANDOFF_MFA,
            (prepareClick(otpInput, subaction = "fill", text = "123456") as BrowserPageControlPolicy.PreparedCommand.Rejected).errorCode,
        )

        // File upload input -> NeedsFileUpload
        val fileInput = ObservedPageControl("4", "#resume", "input", "file", "", "Upload resume", "", false)
        assertEquals(
            BrowserPageControlPolicy.HANDOFF_FILE_UPLOAD,
            (prepareClick(fileInput) as BrowserPageControlPolicy.PreparedCommand.Rejected).errorCode,
        )

        // Cross-origin follow -> NeedsUntrustedOriginApproval with target origin metadata
        val externalLink = ObservedPageControl("5", "a.ext", "a", "", "link", "Partner", "https://other.example.net/offer", false)
        val crossOriginRejected = prepareClick(externalLink, subaction = "follow") as BrowserPageControlPolicy.PreparedCommand.Rejected
        assertEquals(BrowserPageControlPolicy.HANDOFF_UNTRUSTED_ORIGIN, crossOriginRejected.errorCode)
        assertEquals("https://other.example.net", JSONObject(crossOriginRejected.detailJson!!).getString("origin"))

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

    @Test
    fun pageControlMatchesRealPageCommandMjsWireShapeStringNodeIdsSensitiveStringsAndScrollWithoutNodeId() {
        val snapshot = JSONObject()
            .put(
                "elements",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("id", "0")
                            .put("tag", "html")
                            .put("role", JSONObject.NULL)
                            .put("type", JSONObject.NULL)
                            .put("label", "Page")
                            .put("placeholder", JSONObject.NULL)
                            .put("title", JSONObject.NULL)
                            .put("fieldName", JSONObject.NULL)
                            .put("href", JSONObject.NULL)
                            .put("sensitive", JSONObject.NULL)
                            .put("scrollOnly", true)
                            .put("scroll", JSONObject().put("document", true).put("maxY", 1200))
                            .put("targetSelector", "html"),
                    )
                    .put(
                        JSONObject()
                            .put("id", "7")
                            .put("tag", "button")
                            .put("role", JSONObject.NULL)
                            .put("type", "button")
                            .put("label", "Filter results")
                            .put("placeholder", JSONObject.NULL)
                            .put("title", JSONObject.NULL)
                            .put("fieldName", JSONObject.NULL)
                            .put("href", JSONObject.NULL)
                            .put("sensitive", JSONObject.NULL)
                            .put("consequence", "stage")
                            .put("targetSelector", "button.filter-btn"),
                    )
                    .put(
                        JSONObject()
                            .put("id", "8")
                            .put("tag", "input")
                            .put("role", JSONObject.NULL)
                            .put("type", "text")
                            .put("label", "Card")
                            .put("fieldName", "cc_num")
                            .put("sensitive", "payment-card")
                            .put("targetSelector", "input[name='cc_num']"),
                    )
                    .put(
                        JSONObject()
                            .put("id", "9")
                            .put("tag", "input")
                            .put("role", JSONObject.NULL)
                            .put("type", "text")
                            .put("label", "Secret")
                            .put("sensitive", "password")
                            .put("targetSelector", "input#secret"),
                    )
                    .put(
                        JSONObject()
                            .put("id", "10")
                            .put("tag", "input")
                            .put("role", JSONObject.NULL)
                            .put("type", "text")
                            .put("label", "Code")
                            .put("sensitive", "one-time-code")
                            .put("targetSelector", "input#code"),
                    ),
            )

        val controls = BrowserPageControlPolicy.extractObservedControls(snapshot)
        assertEquals(5, controls.size)
        val filterBtn = requireNotNull(controls["7"])
        assertEquals("button.filter-btn", filterBtn.selector)
        assertEquals("Filter results", filterBtn.label)
        assertEquals("", filterBtn.role)
        assertEquals("", filterBtn.href)
        assertFalse(filterBtn.label.contains("null"))
        assertFalse(filterBtn.sensitive)

        // String sensitive values from page-command.mjs MUST be detected as sensitive.
        assertTrue(requireNotNull(controls["8"]).sensitive)
        assertEquals("payment-card", controls["8"]!!.sensitiveKind)
        assertTrue(requireNotNull(controls["9"]).sensitive)
        assertEquals("password", controls["9"]!!.sensitiveKind)
        assertTrue(requireNotNull(controls["10"]).sensitive)
        assertEquals("one-time-code", controls["10"]!!.sensitiveKind)

        // Numeric nodeId MUST remain a JSON String (never Long) for JS Map.get(command.nodeId).
        val preparedClick = BrowserPageControlPolicy.prepareCommand(
            rawCommandJson = JSONObject()
                .put("subaction", "click")
                .put("documentId", "doc-1")
                .put("snapshotId", "snap-1")
                .put("nodeId", "7")
                .toString(),
            currentUrl = "https://shop.example.com/catalog",
            tabId = "tab-1",
            currentDocumentId = "doc-1",
            currentSnapshotId = "snap-1",
            observedControls = controls,
            nowMs = 10_000L,
        ) as BrowserPageControlPolicy.PreparedCommand.Ready
        assertEquals("7", preparedClick.sanitizedCommand.opt("nodeId"))
        assertTrue("nodeId must be a String, not Number", preparedClick.sanitizedCommand.opt("nodeId") is String)
        val clickPolicy = preparedClick.sanitizedCommand.getJSONObject("taskPolicy")
        assertEquals("button.filter-btn", clickPolicy.getString("expectedSelector"))
        assertEquals("button.filter-btn", clickPolicy.getJSONArray("targets").getJSONObject(0).getString("selector"))

        // Sensitive string types trigger exact HITL handoffs even when input type="text".
        val cardRejected = BrowserPageControlPolicy.prepareCommand(
            rawCommandJson = JSONObject()
                .put("subaction", "fill")
                .put("documentId", "doc-1")
                .put("snapshotId", "snap-1")
                .put("nodeId", "8")
                .put("text", "4242")
                .toString(),
            currentUrl = "https://shop.example.com/catalog",
            tabId = "tab-1",
            currentDocumentId = "doc-1",
            currentSnapshotId = "snap-1",
            observedControls = controls,
            nowMs = 10_000L,
        ) as BrowserPageControlPolicy.PreparedCommand.Rejected
        assertEquals(BrowserPageControlPolicy.HANDOFF_COMMIT_APPROVAL, cardRejected.errorCode)
        assertEquals("payment", JSONObject(cardRejected.detailJson!!).getString("category"))
        assertFalse(JSONObject(cardRejected.detailJson!!).has("label"))

        val pwdRejected = BrowserPageControlPolicy.prepareCommand(
            rawCommandJson = JSONObject()
                .put("subaction", "fill")
                .put("documentId", "doc-1")
                .put("snapshotId", "snap-1")
                .put("nodeId", "9")
                .put("text", "pw")
                .toString(),
            currentUrl = "https://shop.example.com/catalog",
            tabId = "tab-1",
            currentDocumentId = "doc-1",
            currentSnapshotId = "snap-1",
            observedControls = controls,
            nowMs = 10_000L,
        ) as BrowserPageControlPolicy.PreparedCommand.Rejected
        assertEquals(BrowserPageControlPolicy.HANDOFF_PRIVATE_SIGN_IN, pwdRejected.errorCode)

        val otpRejected = BrowserPageControlPolicy.prepareCommand(
            rawCommandJson = JSONObject()
                .put("subaction", "fill")
                .put("documentId", "doc-1")
                .put("snapshotId", "snap-1")
                .put("nodeId", "10")
                .put("text", "123456")
                .toString(),
            currentUrl = "https://shop.example.com/catalog",
            tabId = "tab-1",
            currentDocumentId = "doc-1",
            currentSnapshotId = "snap-1",
            observedControls = controls,
            nowMs = 10_000L,
        ) as BrowserPageControlPolicy.PreparedCommand.Rejected
        assertEquals(BrowserPageControlPolicy.HANDOFF_MFA, otpRejected.errorCode)

        // Scroll without nodeId automatically resolves the document scrollable nodeId ("0" as String).
        val preparedScroll = BrowserPageControlPolicy.prepareCommand(
            rawCommandJson = JSONObject()
                .put("subaction", "scroll")
                .put("documentId", "doc-1")
                .put("snapshotId", "snap-1")
                .put("direction", "down")
                .toString(),
            currentUrl = "https://shop.example.com/catalog",
            tabId = "tab-1",
            currentDocumentId = "doc-1",
            currentSnapshotId = "snap-1",
            observedControls = controls,
            nowMs = 10_000L,
        ) as BrowserPageControlPolicy.PreparedCommand.Ready
        assertEquals("0", preparedScroll.sanitizedCommand.opt("nodeId"))
        assertTrue(preparedScroll.sanitizedCommand.opt("nodeId") is String)
        assertEquals("html", preparedScroll.sanitizedCommand.getJSONObject("taskPolicy").getString("expectedSelector"))
    }

    @Test
    fun controlPageGateEnforcesAuthBeforePrivacyAndRuntimePermissionFilePickerPopupHttpErrorHelpers() {
        // Unauthorized session MUST return RouteRefused even on private tabs or sensitive checkout/login URLs.
        val unauthPrivate = BrowserActivity.evaluateControlPageGate(
            authorizedSession = false,
            isPrivate = true,
            shareable = false,
            url = "https://accounts.google.com/signin",
            permitsPage = false,
            expectedRevision = "1",
            actualRevision = "1",
        )
        assertEquals("RouteRefused", unauthPrivate?.errorCode)
        assertNull(unauthPrivate?.detailJson)

        val unauthCheckout = BrowserActivity.evaluateControlPageGate(
            authorizedSession = false,
            isPrivate = false,
            shareable = true,
            url = "https://checkout.stripe.com/c/pay/cs_test",
            permitsPage = false,
            expectedRevision = "1",
            actualRevision = "1",
        )
        assertEquals("RouteRefused", unauthCheckout?.errorCode)

        // Authorized session on private tab returns RouteRefused (never leaks private tab existence).
        val authPrivate = BrowserActivity.evaluateControlPageGate(
            authorizedSession = true,
            isPrivate = true,
            shareable = false,
            url = "https://example.com/",
            permitsPage = false,
            expectedRevision = "1",
            actualRevision = "1",
        )
        assertEquals("RouteRefused", authPrivate?.errorCode)

        // Authorized session on checkout URL emits NeedsCommitApproval with category="payment".
        val authCheckout = BrowserActivity.evaluateControlPageGate(
            authorizedSession = true,
            isPrivate = false,
            shareable = true,
            url = "https://checkout.stripe.com/c/pay/cs_test",
            permitsPage = false,
            expectedRevision = "1",
            actualRevision = "1",
        )
        assertEquals(BrowserPageControlPolicy.HANDOFF_COMMIT_APPROVAL, authCheckout?.errorCode)
        assertEquals("payment", JSONObject(authCheckout?.detailJson!!).getString("category"))

        // Runtime permission result runs before onResume; helper must allow non-finishing/non-destroyed matching tab.
        assertTrue(
            BrowserActivity.isRuntimePermissionTargetCurrent(
                isFinishing = false,
                isDestroyed = false,
                activeTabId = "tab-1",
                activeNavigationGeneration = 3L,
                expectedTabId = "tab-1",
                expectedGeneration = 3L,
            ),
        )
        assertFalse(
            BrowserActivity.isRuntimePermissionTargetCurrent(
                isFinishing = false,
                isDestroyed = true,
                activeTabId = "tab-1",
                activeNavigationGeneration = 3L,
                expectedTabId = "tab-1",
                expectedGeneration = 3L,
            ),
        )

        // Mixed acceptTypes like ".pdf,image/*" map extensions instead of dropping .pdf; unknown extension falls back to null (*/*).
        val mapped = BrowserActivity.resolveFileChooserMimeTypes(arrayOf(".pdf", "image/*")) { ext ->
            if (ext == "pdf") "application/pdf" else null
        }
        assertNotNull(mapped)
        assertEquals(listOf("application/pdf", "image/*"), mapped!!.toList())
        assertNull(
            BrowserActivity.resolveFileChooserMimeTypes(arrayOf(".unknownext", "image/*")) { null },
        )

        // Popup inherits opener's desktop mode, and onWebHttpError records status code on the tab.
        val store = createStore()
        val openerId = requireNotNull(store.uiState.value.activeTabId)
        val load = requireNotNull(store.onWebPageStarted(openerId, "https://example.org/page"))
        assertTrue(store.onWebPageFinished(load, "https://example.org/page", "Page", false, false, true))
        store.toggleDesktopMode()
        assertTrue(requireNotNull(store.uiState.value.activeTab).isDesktopMode)
        val popup = requireNotNull(store.openPopupTab(openerId))
        assertTrue("Popup must inherit opener desktop mode", popup.isDesktopMode)

        val popupLoad = requireNotNull(store.onWebPageStarted(popup.id, "https://example.org/missing"))
        store.onWebHttpError(popup.id, 404, popupLoad)
        assertEquals(404, requireNotNull(store.uiState.value.tabs.first { it.id == popup.id }).httpStatus)
    }
}

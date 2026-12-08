package ai.alphacompute.os.settings.account

import ai.alphacompute.os.settings.bridge.CorePluginReply
import ai.alphacompute.os.settings.bridge.SettingsBrokerReply
import ai.alphacompute.os.settings.bridge.SettingsJson
import ai.alphacompute.os.settings.bridge.SettingsPlatformBridge
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AccountBillingControllerTest {
    private class FakeSettingsPlatformBridge : SettingsPlatformBridge {
        override var isPlatformConnected: Boolean = true
        override var isAgentConnected: Boolean = true

        var signInHandler: (String, String) -> String? = { _, _ -> null }
        var agentHandler: (String, String, String?) -> SettingsBrokerReply = { _, _, _ ->
            SettingsBrokerReply(status = 404, body = "{}")
        }
        var cloudHandler: (String, String, String, String, String?) -> SettingsBrokerReply = { _, _, _, _, _ ->
            SettingsBrokerReply(status = 404, body = "{}")
        }
        var corePluginHandler: (String, String, String) -> CorePluginReply = { _, _, _ ->
            CorePluginReply(ok = false, errorCode = "UNIMPLEMENTED", errorMessage = "unimplemented")
        }
        var googleConsentResult: Boolean = true
        val recordedCloudCalls = mutableListOf<Triple<String, String, String?>>()
        val recordedAgentCalls = mutableListOf<Pair<String, String>>()
        val recordedConsentCalls = mutableListOf<Pair<Boolean, Boolean>>()
        val openedUrls = mutableListOf<String>()

        override fun start() {}

        override fun close() {}

        override suspend fun agentRequest(
            method: String,
            path: String,
            bodyJson: String?,
            timeoutMs: Long,
        ): SettingsBrokerReply {
            recordedAgentCalls.add(method to path)
            return agentHandler(method, path, bodyJson)
        }

        override suspend fun cloudRequest(
            method: String,
            path: String,
            queryJson: String,
            headersJson: String,
            bodyJson: String?,
            expectedCredentialId: String?,
            timeoutMs: Long,
        ): SettingsBrokerReply {
            recordedCloudCalls.add(Triple(method, path, bodyJson))
            return cloudHandler(method, path, queryJson, headersJson, bodyJson)
        }

        override suspend fun signInCall(method: String, argsJson: String): String? =
            signInHandler(method, argsJson)

        override suspend fun corePluginCall(pluginName: String, method: String, argsJson: String): CorePluginReply =
            corePluginHandler(pluginName, method, argsJson)

        override suspend fun setAgentGoogleConsent(gmailChanges: Boolean, calendarEdits: Boolean): Boolean {
            recordedConsentCalls.add(gmailChanges to calendarEdits)
            return googleConsentResult
        }

        override suspend fun diagnosticsFactsJson(): String? = null

        override fun openExternalUrl(url: String): Boolean {
            openedUrls.add(url)
            return true
        }

        override fun observePlatformEvents(listener: (String, String) -> Unit): () -> Unit = {}
    }

    @Test
    fun refreshLoadsProfileBillingPlansInvoicesReferralsGoogleAndResidentOwner() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val bridge = FakeSettingsPlatformBridge().apply {
            signInHandler = { method, _ ->
                if (method == "status") {
                    """{"ok":true,"signedIn":true,"credentialId":"cred-1","account":{"signedIn":true,"userId":"user-1","organizationId":"org-1","credentialId":"cred-1","keyExpiresAt":1900000000000}}"""
                } else {
                    null
                }
            }
            agentHandler = { method, path, _ ->
                if (method == "GET" && path == "/api/auth/me") {
                    SettingsBrokerReply(
                        status = 200,
                        body = """{"identity":{"kind":"owner","id":"owner-local-1"},"access":{"role":"OWNER","mode":"local"}}""",
                    )
                } else {
                    SettingsBrokerReply(status = 404, body = "{}")
                }
            }
            cloudHandler = { method, path, _, _, _ ->
                when (method to path) {
                    "GET" to "/api/v1/user" -> SettingsBrokerReply(
                        status = 200,
                        body = """{"success":true,"data":{"id":"user-1","email":"owner@alpha.test","name":"Alpha Owner","organization_id":"org-1","organization":{"id":"org-1","name":"Alpha Org"}}}""",
                    )
                    "GET" to "/api/v1/billing/limits" -> SettingsBrokerReply(
                        status = 200,
                        body = """{"data":{"account":{"status":"active"},"balance":{"usdMicros":12500000},"plan":{"key":"plus_monthly","source":"subscription","effectiveUntil":1800000000000},"subscription":{"id":"sub-1","planKey":"plus_monthly","status":"active","periodEnd":1800000000000,"cancelAtPeriodEnd":false,"revision":3},"allowance":{"state":"open","granted":20000000,"available":8000000,"resetsAt":1800000000000},"funding":{"inference":"allowanceThenCredits"}}}""",
                    )
                    "GET" to "/api/v1/subscriptions/plans" -> SettingsBrokerReply(
                        status = 200,
                        body = """{"plans":[{"key":"pro_monthly","name":"Alpha Pro","amountCents":6000,"currency":"usd","interval":"month","allowance":{"amountUsd":"80"}},{"key":"plus_monthly","name":"Alpha Plus","amountCents":2000,"currency":"usd","interval":"month","allowance":{"amountUsd":"20"}}]}""",
                    )
                    "GET" to "/api/v1/billing/invoices" -> SettingsBrokerReply(
                        status = 200,
                        body = """{"invoices":[{"id":"inv-1","number":"INV-001","date":1700000000000,"status":"paid","amountDueCents":2000,"amountPaidCents":2000,"currency":"usd","hostedInvoiceUrl":"https://billing.stripe.test/inv/1"}]}""",
                    )
                    "GET" to "/api/v1/referrals" -> SettingsBrokerReply(
                        status = 200,
                        body = """{"code":"ALPHA-REF-7","total_referrals":4,"is_active":true}""",
                    )
                    "GET" to "/api/v1/eliza/google/accounts" -> SettingsBrokerReply(
                        status = 200,
                        body = """[{"connected":true,"identity":{"email":"owner@gmail.com"},"grantedCapabilities":["google.basic_identity","google.gmail.triage","google.gmail.manage","google.gmail.send","google.calendar.write"],"connectionId":"grant-9","linkedAt":"2026-12-01T00:00:00Z"}]""",
                    )
                    else -> SettingsBrokerReply(status = 404, body = "{}")
                }
            }
        }

        val controller = AccountBillingController(bridge, dispatcher) { "idem-1" }
        controller.refresh()
        advanceUntilIdle()

        val state = controller.state.value
        assertTrue(state.loaded)
        assertTrue(state.isSignedIn)
        assertEquals("owner-local-1", state.residentOwner?.id)
        assertEquals("Alpha Owner", state.profile?.name)
        assertEquals("owner@alpha.test", state.profile?.email)
        assertEquals("Alpha Plus", state.plan?.planDisplayName)
        assertEquals("$12.50", state.plan?.formattedBalance)
        assertEquals(60, state.plan?.usagePercent)
        assertEquals(listOf("plus_monthly", "pro_monthly"), state.offers.map { it.key })
        assertEquals(1, state.invoices.size)
        assertEquals("$20.00", state.invoices.first().formattedAmount)
        assertEquals("ALPHA-REF-7", state.referral?.code)
        assertEquals(4, state.referral?.totalReferrals)
        assertEquals(1, state.googleAccounts.size)
        assertEquals("owner@gmail.com", state.googleAccounts.first().email)
        assertTrue(state.googleAccounts.first().canSendMail)
        assertTrue(state.googleAccounts.first().canUseCalendar)
        controller.close()
    }

    @Test
    fun signedOutStateAndEmailOtpFlowSignInCleanly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var signedIn = false
        val bridge = FakeSettingsPlatformBridge().apply {
            signInHandler = { method, args ->
                when (method) {
                    "status" -> if (signedIn) {
                        """{"ok":true,"signedIn":true,"credentialId":"cred-2","account":{"signedIn":true,"userId":"u2","organizationId":"o2","credentialId":"cred-2","keyExpiresAt":1900000000000}}"""
                    } else {
                        """{"ok":true,"signedIn":false,"email":true,"google":true,"account":{"signedIn":false}}"""
                    }
                    "startEmail" -> {
                        val parsed = SettingsJson.parseObject(args)
                        assertEquals("nubs@alpha.test", parsed?.str("email"))
                        """{"ok":true,"attempt":7,"verdict":"code-on-its-way"}"""
                    }
                    "verifyCode" -> {
                        val parsed = SettingsJson.parseObject(args)
                        assertEquals("123456", parsed?.str("code"))
                        assertEquals(7, parsed?.int("attempt"))
                        signedIn = true
                        """{"ok":true,"verdict":"signed-in-as"}"""
                    }
                    else -> null
                }
            }
            cloudHandler = { _, path, _, _, _ ->
                if (!signedIn) {
                    SettingsBrokerReply(status = 401, body = """{"error":{"code":"credential_invalid"}}""")
                } else if (path == "/api/v1/user") {
                    SettingsBrokerReply(
                        status = 200,
                        body = """{"success":true,"data":{"id":"u2","email":"nubs@alpha.test","name":"Nubs","organization_id":"o2"}}""",
                    )
                } else {
                    SettingsBrokerReply(status = 200, body = "{}")
                }
            }
        }

        val controller = AccountBillingController(bridge, dispatcher)
        controller.refresh()
        advanceUntilIdle()
        assertFalse(controller.state.value.isSignedIn)
        assertNull(controller.state.value.profile)

        controller.openEmailSignInForm()
        controller.startEmailSignIn("nubs@alpha.test")
        advanceUntilIdle()
        assertTrue(controller.state.value.emailSignIn.awaitingCode)
        assertEquals(7, controller.state.value.emailSignIn.attemptId)

        controller.verifyEmailCode("123456")
        advanceUntilIdle()
        assertTrue(controller.state.value.isSignedIn)
        assertEquals("nubs@alpha.test", controller.state.value.profile?.email)
        controller.close()
    }

    @Test
    fun checkoutPortalCancelKeepRedeemReferralGoogleConnectDisconnectAndConsentWork() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var cancelAtPeriodEnd = false
        var googleConnected = true
        val bridge = FakeSettingsPlatformBridge().apply {
            signInHandler = { method, _ ->
                if (method == "status") {
                    """{"ok":true,"signedIn":true,"credentialId":"cred-1","account":{"signedIn":true,"userId":"u1","organizationId":"o1","credentialId":"cred-1"}}"""
                } else {
                    """{"ok":true}"""
                }
            }
            corePluginHandler = { plugin, method, args ->
                if (plugin == "ElizaCloud" && method == "openExternal") {
                    val url = SettingsJson.parseObject(args)?.str("url")
                    if (url != null) openedUrls.add(url)
                    CorePluginReply(ok = true, result = SettingsJson.parseObject("""{"opened":true}"""))
                } else {
                    CorePluginReply(ok = false)
                }
            }
            cloudHandler = { method, path, _, _, body ->
                when (method to path) {
                    "GET" to "/api/v1/user" -> SettingsBrokerReply(
                        status = 200,
                        body = """{"data":{"id":"u1","email":"u@alpha.test","name":"U","organization_id":"o1"}}""",
                    )
                    "GET" to "/api/v1/billing/limits" -> SettingsBrokerReply(
                        status = 200,
                        body = """{"data":{"account":{"status":"active"},"balance":{"usdMicros":0},"plan":{"key":"plus_monthly","source":"subscription"},"subscription":{"id":"sub-1","planKey":"plus_monthly","status":"active","cancelAtPeriodEnd":$cancelAtPeriodEnd,"revision":2}}}""",
                    )
                    "POST" to "/api/v1/subscriptions/checkout" -> {
                        val req = SettingsJson.parseObject(body)
                        assertEquals("pro_monthly", req?.str("planKey"))
                        assertEquals("mobile", req?.str("presentation"))
                        SettingsBrokerReply(
                            status = 200,
                            body = """{"status":"open","sessionId":"cs_1","checkoutUrl":"https://checkout.stripe.test/cs_1"}""",
                        )
                    }
                    "POST" to "/api/v1/subscriptions/portal" -> SettingsBrokerReply(
                        status = 200,
                        body = """{"url":"https://billing.stripe.test/portal"}""",
                    )
                    "POST" to "/api/v1/subscriptions/cancel" -> {
                        cancelAtPeriodEnd = true
                        SettingsBrokerReply(status = 200, body = """{"status":"succeeded"}""")
                    }
                    "GET" to "/api/v1/subscriptions/cancel/undo/review" -> SettingsBrokerReply(
                        status = 200,
                        body = """{"quoteId":"quote-undo-9"}""",
                    )
                    "POST" to "/api/v1/subscriptions/cancel/undo" -> {
                        val req = SettingsJson.parseObject(body)
                        assertEquals("quote-undo-9", req?.str("quoteId"))
                        cancelAtPeriodEnd = false
                        SettingsBrokerReply(status = 200, body = """{"status":"succeeded"}""")
                    }
                    "POST" to "/api/v1/subscription/redeem" -> {
                        val req = SettingsJson.parseObject(body)
                        assertEquals("ABCD2345EFGH", req?.str("code"))
                        SettingsBrokerReply(status = 200, body = """{"replayed":false}""")
                    }
                    "POST" to "/api/v1/referrals/apply" -> {
                        val req = SettingsJson.parseObject(body)
                        assertEquals("FRIEND-CODE", req?.str("code"))
                        SettingsBrokerReply(status = 200, body = """{"success":true}""")
                    }
                    "GET" to "/api/v1/eliza/google/accounts" -> SettingsBrokerReply(status = 404, body = "{}")
                    "GET" to "/api/v1/eliza/google/status" -> SettingsBrokerReply(
                        status = 200,
                        body = if (googleConnected) {
                            """{"connected":true,"identity":{"email":"fallback@gmail.com"},"grantedCapabilities":["google.gmail.mailbox"],"connectionId":"grant-fallback","linkedAt":"2026-12-01"}"""
                        } else {
                            """{"connected":false}"""
                        },
                    )
                    "POST" to "/api/v1/eliza/google/connect/initiate" -> SettingsBrokerReply(
                        status = 200,
                        body = """{"authUrl":"https://accounts.google.com/o/oauth2/v2/auth?state=ok"}""",
                    )
                    "POST" to "/api/v1/eliza/google/disconnect" -> {
                        googleConnected = false
                        SettingsBrokerReply(status = 200, body = """{"ok":true}""")
                    }
                    else -> SettingsBrokerReply(status = 200, body = "{}")
                }
            }
        }

        val controller = AccountBillingController(bridge, dispatcher) { "idem-key" }
        controller.refresh()
        advanceUntilIdle()

        assertEquals(1, controller.state.value.googleAccounts.size)
        assertEquals("fallback@gmail.com", controller.state.value.googleAccounts.first().email)

        controller.startPlanCheckout("pro_monthly")
        advanceUntilIdle()
        controller.openBillingPortal()
        advanceUntilIdle()
        controller.cancelSubscription()
        advanceUntilIdle()
        assertTrue(controller.state.value.plan?.cancelAtPeriodEnd == true)

        controller.keepSubscription()
        advanceUntilIdle()
        assertFalse(controller.state.value.plan?.cancelAtPeriodEnd == true)

        controller.redeemCode("abcd-2345 efgh")
        advanceUntilIdle()
        controller.applyReferralCode("FRIEND-CODE")
        advanceUntilIdle()

        controller.connectGoogleAccount()
        advanceUntilIdle()
        controller.disconnectGoogleAccount("grant-fallback")
        advanceUntilIdle()
        assertTrue(controller.state.value.googleAccounts.isEmpty())

        controller.updateAgentGoogleConsent(gmailChanges = true, calendarEdits = true)
        advanceUntilIdle()
        assertTrue(controller.state.value.agentGmailChangesAllowed)
        assertTrue(controller.state.value.agentCalendarEditsAllowed)
        assertEquals(listOf(true to true), bridge.recordedConsentCalls)
        assertEquals(
            listOf(
                "https://checkout.stripe.test/cs_1",
                "https://billing.stripe.test/portal",
                "https://accounts.google.com/o/oauth2/v2/auth?state=ok",
            ),
            bridge.openedUrls,
        )
        assertNotNull(controller.state.value.statusMessage)
        controller.close()
    }
}

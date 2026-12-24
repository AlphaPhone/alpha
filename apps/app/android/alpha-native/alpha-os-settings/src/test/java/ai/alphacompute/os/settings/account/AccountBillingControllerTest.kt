package ai.alphacompute.os.settings.account

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.os.settings.bridge.CorePluginReply
import ai.alphacompute.os.settings.bridge.SettingsBrokerReply
import ai.alphacompute.os.settings.bridge.SettingsJson
import ai.alphacompute.os.settings.bridge.SettingsPlatformBridge
import ai.alphacompute.os.settings.screens.CancellationReview
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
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
        fun session(epoch: Long) = requireNotNull(ResidentSession.read(
            """{"state":"running","ownerScope":"${"a".repeat(64)}","epoch":$epoch}""",
        ))
        override val residentSession = MutableStateFlow<ResidentSession?>(session(1))
        val mail = mutableListOf<Pair<String, Set<String>>>()
        override suspend fun reconcileMail(owner: String, readable: Set<String>, current: suspend () -> Boolean) {
            mail += owner to readable
        }
        val pauses = mutableMapOf<String, String>()
        override suspend fun calendarPause(owner: String) = pauses[owner]
        var savePause: (String, String?) -> Boolean = { _, _ -> true }
        override suspend fun keepCalendarPause(owner: String, receipt: String?): Boolean {
            if (!savePause(owner, receipt)) return false
            if (receipt == null) pauses.remove(owner) else pauses[owner] = receipt
            return true
        }
        override val agentStartReview = MutableStateFlow<String?>(null)
        var beforeLifecycle: () -> Unit = {}
        var beforeSignIn: suspend () -> Unit = {}

        var signInHandler: suspend (String, String) -> String? = { _, _ -> null }
        var agentHandler: (String, String, String?) -> SettingsBrokerReply = { _, _, _ ->
            SettingsBrokerReply(status = 404, body = "{}")
        }
        var cloudHandler: suspend (String, String, String, String, String?) -> SettingsBrokerReply = { _, _, _, _, _ ->
            SettingsBrokerReply(status = 404, body = "{}")
        }
        var corePluginHandler: suspend (String, String, String) -> CorePluginReply = { _, _, _ ->
            CorePluginReply(ok = false, errorCode = "UNIMPLEMENTED", errorMessage = "unimplemented")
        }
        var googleConsentResult: Boolean = true
        var lifecycleHandler: (String) -> SettingsBrokerReply = { command ->
            check(command.startsWith("reviewSignOut:") || command.startsWith("ensureAccount:"))
            SettingsBrokerReply(status = 200, body = """{"reviewed":true}""")
        }
        var agentStatusHandler: () -> String? = { """{"state":"running"}""" }
        val recordedCloudCalls = mutableListOf<Triple<String, String, String?>>()
        val recordedCloudCreds = mutableListOf<String?>()
        val recordedCloudCredPairs = mutableListOf<Pair<String, String?>>()
        val recordedSignInCalls = mutableListOf<Pair<String, String>>()
        val recordedAgentCalls = mutableListOf<Pair<String, String>>()
        val recordedLifecycleCalls = mutableListOf<String>()
        val recordedConsentCalls = mutableListOf<Pair<Boolean, Boolean>>()
        val scopedConsents = mutableListOf<Pair<String, AgentGoogleConsent>>()
        var onConsentSaved: () -> Unit = {}
        val openedUrls = mutableListOf<String>()
        var externalOpenResult = true
        var reconnectAgentCount: Int = 0
        private val platformListeners = mutableListOf<(String, String) -> Unit>()

        fun emitPlatformEvent(name: String, payloadJson: String = "{}") {
            platformListeners.toList().forEach { it(name, payloadJson) }
        }

        override fun start() {}

        override fun close() {}

        override suspend fun agentRequest(
            session: ResidentSession,
            method: String,
            path: String,
            bodyJson: String?,
            timeoutMs: Long,
        ): SettingsBrokerReply {
            check(session === residentSession.value)
            recordedAgentCalls.add(method to path)
            return agentHandler(method, path, bodyJson)
        }

        override suspend fun agentLifecycle(command: String, current: (() -> Boolean)?): SettingsBrokerReply {
            beforeLifecycle()
            if (current?.invoke() == false) return SettingsBrokerReply(errorCode = "stale")
            recordedLifecycleCalls.add(command)
            return lifecycleHandler(command)
        }

        override suspend fun agentStatusJson(): String? = agentStatusHandler()

        override fun reconnectAgent() {
            reconnectAgentCount += 1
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
            recordedCloudCreds.add(expectedCredentialId)
            recordedCloudCredPairs.add(path to expectedCredentialId)
            return cloudHandler(method, path, queryJson, headersJson, bodyJson)
        }

        override suspend fun signInCall(method: String, argsJson: String, current: (() -> Boolean)?): String? {
            beforeSignIn()
            if (!isPlatformConnected || current?.invoke() == false) return null
            recordedSignInCalls.add(method to argsJson)
            return signInHandler(method, argsJson)
        }

        override suspend fun corePluginCall(pluginName: String, method: String, argsJson: String): CorePluginReply =
            corePluginHandler(pluginName, method, argsJson)

        var diagnosticsFactsHandler: () -> String? = { null }

        override suspend fun setAgentGoogleConsent(gmailChanges: Boolean, calendarEdits: Boolean): Boolean {
            recordedConsentCalls.add(gmailChanges to calendarEdits)
            return googleConsentResult
        }

        override suspend fun setAgentGoogleConsentForAccount(
            expectedCredentialId: String, gmailChanges: Boolean, calendarEdits: Boolean, driveChanges: Boolean,
        ): Boolean {
            scopedConsents.add(expectedCredentialId to AgentGoogleConsent(gmailChanges, calendarEdits, driveChanges))
            onConsentSaved()
            return setAgentGoogleConsent(gmailChanges, calendarEdits)
        }

        override suspend fun diagnosticsFactsJson(): String? = diagnosticsFactsHandler()

        override fun openExternalUrl(url: String): Boolean {
            openedUrls.add(url)
            return externalOpenResult
        }

        override fun observePlatformEvents(listener: (String, String) -> Unit): () -> Unit {
            platformListeners.add(listener)
            return { platformListeners.remove(listener) }
        }
    }

    private val availablePlans = """{"plans":[{"key":"pro_monthly","name":"Alpha Pro","amountCents":6000,"currency":"usd","interval":"month","allowance":{"amountUsd":"80"},"includedPlanUsage":true},{"key":"plus_monthly","name":"Alpha Plus","amountCents":2000,"currency":"usd","interval":"month","allowance":{"amountUsd":"20"}}]}"""
    private val validGrant = """{"replayed":false,"grant":{"id":"g-1","family":"test","planKey":"pro_monthly","effectiveFrom":0,"effectiveUntil":null,"revoked":false},"entitlement":{"plan":{"key":"pro_monthly","source":"grant","effectiveUntil":null}}}"""
    private val freePlan = """{"data":{"account":{"status":"active"},"balance":{"usdMicros":0},"plan":{"key":"free","source":"free"},"subscription":null}}"""

    private fun freeAccountBridge() = populatedAccountBridge().apply {
        val base = cloudHandler
        cloudHandler = { method, path, query, headers, body ->
            if (path == AccountBillingController.PATH_BILLING_LIMITS) SettingsBrokerReply(status = 200, body = freePlan)
            else base(method, path, query, headers, body)
        }
    }

    private val checkedPlan = """{"data":{"schemaVersion":3,"observedAt":1000,"account":{"status":"active"},
        "balance":{"usdMicros":0,"revision":1},"plan":{"key":"free","source":"free","effectiveUntil":null},
        "subscription":null,"grant":null,"allowance":null,
        "funding":{"inference":"creditsOnly","speech":"creditsOnly","maps":"creditsOnly"}}}"""

    private fun codeAccountBridge(observedAt: Long = System.currentTimeMillis()) = freeAccountBridge().apply {
        val base = cloudHandler
        cloudHandler = { method, path, query, headers, body ->
            if (path == AccountBillingController.PATH_BILLING_LIMITS) SettingsBrokerReply(status = 200, body = checkedPlan.replace("""observedAt":1000""", """observedAt":$observedAt"""))
            else base(method, path, query, headers, body)
        }
    }

    private fun populatedAccountBridge(): FakeSettingsPlatformBridge {
        return FakeSettingsPlatformBridge().apply {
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
                        body = availablePlans,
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
    }

    // spec/app/account/session.md, "Story: Hold the account signed in"
    @Test
    fun accountLabelsWaitForContactDetailsInsteadOfUsingInternalIds() {
        val profile = CloudUserProfile("user-id", "", "", "", "org-id", "")
        assertNull(profile.primaryContact)
        assertNull(profile.organizationLabel)
        assertNull(profile.copy(name = profile.id, organizationName = profile.organizationId).displayName)
        assertNull(profile.copy(organizationName = profile.organizationId).organizationLabel)
        assertEquals("Test Owner", profile.copy(name = "Test Owner").primaryContact)
        assertEquals("owner@alpha.test", profile.copy(email = "owner@alpha.test", name = "Test Owner").primaryContact)
        assertEquals("Example", profile.copy(organizationName = "Example").organizationLabel)
        val state = AccountBillingUiState(signIn = SignInAccountInfo(signedIn = true, userId = profile.id), profile = profile)
        assertFalse(state.hubSummaryLine.contains(profile.id))
        assertFalse(state.hubSummaryLine.contains("null"))
    }

    @Test
    fun refreshLoadsProfileBillingPlansInvoicesReferralsGoogleAndResidentOwner() = runTest {
        val bridge = populatedAccountBridge()
        val controller = AccountBillingController(
            bridge = bridge,
            dispatcher = StandardTestDispatcher(testScheduler),
            idempotencyKeyProvider = { "idem-1" },
        )
        controller.enterBilling()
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
        assertEquals("$12.50 balance", state.plan?.usageLabel)
        assertEquals("$8.00 allowance left", state.plan?.allowanceLabel)
        assertEquals(listOf("plus_monthly", "pro_monthly"), state.offers.map { it.key })
        assertEquals("$20.00 / month - $20 monthly compute allowance", state.offers.first().priceAndUsage)
        assertEquals("$60.00 / month - Unlimited usage", state.offers.last().priceAndUsage)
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

    // spec/app/account/codes.md, "Story: Share or apply a referral"
    @Test
    fun onlyTheLatestActiveReferralCanLeaveTheCurrentAccountPage() = runTest {
        val bridge = populatedAccountBridge()
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
        val delivered = mutableListOf<String>()
        controller.enterBilling()
        advanceUntilIdle()
        val original = controller.state.value
        assertTrue(original.canUseCodes)
        controller.refresh()
        assertNull(controller.state.value.referral)
        assertFalse(controller.state.value.canUseCodes)
        controller.useReferral(original, { true }, delivered::add)
        advanceUntilIdle()
        controller.useReferral(original, { true }, delivered::add)
        advanceUntilIdle()
        val current = controller.state.value
        controller.useReferral(current, { false }, delivered::add)
        controller.useReferral(current, { true }, delivered::add)
        advanceUntilIdle()
        assertEquals(listOf("ALPHA-REF-7"), delivered)
        controller.useReferral(controller.state.value, { true }) { error("private test payload") }
        advanceUntilIdle()
        assertFalse(requireNotNull(controller.state.value.errorMessage).contains("private test payload"))
        val lookup = bridge.cloudHandler
        for (inactive in listOf(
            """{"code":"old"}""",
            """{"code":"old","is_active":false}""",
            """{"code":"old","is_active":false,"total_referrals":1}""",
            """{"code":"old","is_active":true,"total_referrals":1.5}""",
            """{"code":"old","is_active":true,"total_referrals":1,"error":"unavailable"}""",
        )) {
            bridge.cloudHandler = { method, path, query, headers, body ->
                if (path == "/api/v1/referrals") SettingsBrokerReply(status = 200, body = inactive)
                else lookup(method, path, query, headers, body)
            }
            controller.refresh()
            advanceUntilIdle()
            assertNull(controller.state.value.referral)
        }
        controller.close()
    }

    // spec/app/account/codes.md, "Story: Share or apply a referral"
    @Test
    fun leavingRetiresTheLoadedReferralUntilTheAccountPageReturns() = runTest {
        val bridge = populatedAccountBridge()
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
        val delivered = mutableListOf<String>()
        controller.enterBilling()
        advanceUntilIdle()
        val previous = controller.state.value
        assertEquals("ALPHA-REF-7", previous.referral?.code)
        controller.leaveBilling()
        assertNull(controller.state.value.referral)
        assertEquals(previous.plan, controller.state.value.plan)
        controller.refresh()
        advanceUntilIdle()
        assertNull(controller.state.value.referral)
        assertEquals(1, bridge.recordedCloudCalls.count { it.second == AccountBillingController.PATH_REFERRALS })

        controller.onActivityResumed()
        controller.enterBilling()
        advanceUntilIdle()
        controller.useReferral(previous, { true }, delivered::add)
        advanceUntilIdle()
        assertTrue(delivered.isEmpty())
        controller.useReferral(controller.state.value, { true }, delivered::add)
        advanceUntilIdle()
        assertEquals(listOf("ALPHA-REF-7"), delivered)
        assertEquals(2, bridge.recordedCloudCalls.count { it.second == AccountBillingController.PATH_REFERRALS })

        val oldControl = controller.state.value
        controller.leaveBilling()
        val cloud = bridge.cloudHandler
        val replacement = CompletableDeferred<SettingsBrokerReply>()
        bridge.cloudHandler = { method, path, query, headers, body ->
            if (path == AccountBillingController.PATH_REFERRALS) replacement.await()
            else cloud(method, path, query, headers, body)
        }
        controller.onActivityResumed()
        controller.enterBilling()
        controller.useReferral(oldControl, { true }, delivered::add)
        runCurrent()
        assertNull(controller.state.value.referral)
        controller.useReferral(controller.state.value, { true }, delivered::add)
        replacement.complete(SettingsBrokerReply(
            status = 200,
            body = """{"code":"ALPHA-REF-8","total_referrals":5,"is_active":true}""",
        ))
        advanceUntilIdle()
        assertEquals(listOf("ALPHA-REF-7"), delivered)
        controller.useReferral(controller.state.value, { true }, delivered::add)
        advanceUntilIdle()
        assertEquals(listOf("ALPHA-REF-7", "ALPHA-REF-8"), delivered)
        controller.close()
    }

    // spec/app/account/codes.md, "Story: Share or apply a referral"
    @Test
    fun leavingDuringAReferralReadRejectsItsAnswerWithoutDroppingOtherDetails() = runTest {
        val bridge = populatedAccountBridge()
        val cloud = bridge.cloudHandler
        val delayed = CompletableDeferred<SettingsBrokerReply>()
        bridge.cloudHandler = { method, path, query, headers, body ->
            if (path == AccountBillingController.PATH_REFERRALS) delayed.await()
            else cloud(method, path, query, headers, body)
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
        controller.enterBilling()
        runCurrent()
        assertEquals(AccountBillingController.PATH_REFERRALS, bridge.recordedCloudCalls.last().second)
        controller.leaveBilling()
        delayed.complete(SettingsBrokerReply(status = 200, body = """{"code":"OLD","total_referrals":1,"is_active":true}"""))
        advanceUntilIdle()
        assertNull(controller.state.value.referral)
        assertEquals("Alpha Plus", controller.state.value.plan?.planDisplayName)
        assertEquals("owner@gmail.com", controller.state.value.googleAccounts.single().email)

        bridge.cloudHandler = cloud
        controller.onActivityResumed()
        controller.enterBilling()
        advanceUntilIdle()
        assertEquals("ALPHA-REF-7", controller.state.value.referral?.code)
        controller.close()
    }

    // spec/app/account/codes.md, "Story: Keep codes to their sign-in"
    @Test
    fun leavingDuringVerificationOrChangingCredentialRetiresEveryCodeAction() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        for (action in listOf("copy", "redeem", "apply")) {
            val bridge = populatedAccountBridge()
            val controller = AccountBillingController(bridge, dispatcher)
            controller.enterBilling()
            advanceUntilIdle()
            val reviewed = controller.state.value
            assertTrue(reviewed.canSubmitCode)
            var foreground = true
            val delivered = mutableListOf<String>()
            fun submit() {
                when (action) {
                    "copy" -> controller.useReferral(reviewed, { foreground }, delivered::add)
                    "redeem" -> controller.redeemCode("GIFT", reviewed) { foreground }
                    else -> controller.applyReferralCode("FRIEND", reviewed) { foreground }
                }
            }
            val status = bridge.signInHandler
            val pending = CompletableDeferred<Unit>()
            bridge.signInHandler = { method, args -> pending.await(); status(method, args) }
            submit()
            runCurrent()
            assertNotNull(controller.state.value.busyAction)
            foreground = false
            pending.complete(Unit)
            advanceUntilIdle()
            assertTrue(delivered.isEmpty())
            assertTrue(bridge.recordedCloudCalls.none { it.first == "POST" })
            foreground = true
            bridge.signInHandler = { method, args -> status(method, args)?.replace("cred-1", "cred-2") }
            when (action) {
                "copy" -> controller.useReferral(controller.state.value, { true }, delivered::add)
                "redeem" -> controller.redeemCode("GIFT", controller.state.value) { true }
                else -> controller.applyReferralCode("FRIEND", controller.state.value) { true }
            }
            advanceUntilIdle()
            assertEquals("cred-2", controller.state.value.signIn.credentialId)
            assertNull(controller.state.value.referral)
            submit()
            advanceUntilIdle()
            assertTrue(delivered.isEmpty())
            assertTrue(bridge.recordedCloudCalls.none { it.first == "POST" })
            controller.close()
        }
    }

    // spec/app/account/codes.md, "Story: Keep codes to their sign-in"
    @Test
    fun aLostReplyPausesBillingUntilALaterPlanReadWithoutReplayingThatCode() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        for (redeem in listOf(false, true)) {
            var disk = emptyMap<String, String>()
            fun store() = CheckoutReservations(read = { disk }, write = { disk = it; true })
            val bridge = codeAccountBridge()
            val cloud = bridge.cloudHandler
            var planAvailable = true
            val pending = CompletableDeferred<Unit>()
            var sends = 0
            bridge.cloudHandler = { method, path, query, headers, body ->
                when {
                    method == "POST" -> {
                        sends++
                        assertEquals(sends, disk.size)
                        assertTrue(disk.keys.all { it.matches(Regex("code:[a-f0-9]{64}:[a-f0-9]{64}")) })
                        assertEquals(1, disk.values.count { it.matches(Regex("[a-f0-9-]{36}")) })
                        assertEquals(sends - 1, disk.values.count { it == "checked" })
                        pending.await()
                        SettingsBrokerReply(errorCode = "timeout")
                    }
                    path == AccountBillingController.PATH_BILLING_LIMITS && !planAvailable -> SettingsBrokerReply(status = 503)
                    else -> cloud(method, path, query, headers, body)
                }
            }
            fun screen(storage: CheckoutReservations) = AccountBillingController(
                bridge, dispatcher, reservations = storage,
            ).also { it.start() }
            val shared = store()
            val settings = screen(shared)
            val welcome = screen(shared)
            advanceUntilIdle()
            val old = welcome.state.value
            assertTrue(old.canChoosePlan(old.offers.first()))
            if (redeem) settings.redeemCode("o123-4567-89ab-cdef", settings.state.value) { true }
            else settings.applyReferralCode("\uFEFFmy-friend\uFEFF", settings.state.value) { true }
            runCurrent()
            assertEquals(1, sends)
            welcome.refresh()
            advanceUntilIdle()
            assertTrue(welcome.state.value.codePending)
            assertFalse(welcome.state.value.canChoosePlan(old.offers.first()))
            welcome.chooseBillingPlan(old.offers.first().key, old)
            welcome.redeemCode("DIFFERENT", welcome.state.value) { true }
            planAvailable = false
            pending.complete(Unit)
            advanceUntilIdle()
            assertNotNull(settings.state.value.codeNotice)
            assertEquals(1, sends)
            settings.close()
            welcome.close()
            val restarted = screen(store())
            advanceUntilIdle()
            assertNotNull(restarted.state.value.codeNotice)
            planAvailable = true
            restarted.onActivityResumed()
            advanceUntilIdle()
            assertFalse(restarted.state.value.codePending)
            assertTrue(restarted.state.value.canSubmitCode)
            assertTrue(restarted.state.value.statusMessage.orEmpty().contains("Could not confirm"))
            restarted.close()
            val checked = screen(store())
            advanceUntilIdle()
            val same = if (redeem) "0l23 4567 89AB CDEF" else " MY-FRIEND "
            assertNotNull(checked.state.value.codeIssue(same, redeem))
            if (!redeem) assertNotNull(checked.state.value.codeIssue("\uFEFFMY-FRIEND", redeem = false))
            assertNull(checked.state.value.codeIssue("DIFFERENT", redeem))
            if (redeem) checked.redeemCode("0l23 4567 89AB CDEF", checked.state.value) { true }
            else checked.applyReferralCode(" MY-FRIEND ", checked.state.value) { true }
            advanceUntilIdle()
            assertEquals(1, sends)
            assertNotNull(checked.state.value.errorMessage)
            checked.applyReferralCode("DIFFERENT", checked.state.value) { true }
            advanceUntilIdle()
            assertEquals(2, sends)
            val previous = bridge.signInHandler
            bridge.signInHandler = { method, args -> previous(method, args)?.replace("cred-1", "cred-2") }
            checked.refresh()
            advanceUntilIdle()
            assertTrue(disk.isEmpty())
            assertNull(checked.state.value.codeNotice)
            assertNull(checked.state.value.codeIssue(same, redeem))
            assertNull(checked.state.value.statusMessage)
            checked.close()
        }
    }

    // spec/app/account/codes.md, "Story: Keep codes to their sign-in"
    @Test
    fun resumingDuringTheOldVisitsPostChecksOnceAfterItEndsWithoutReplaying() = runTest {
        val bridge = codeAccountBridge()
        val cloud = bridge.cloudHandler
        val late = CompletableDeferred<Unit>()
        var plans = 0
        var posts = 0
        bridge.cloudHandler = { method, path, query, headers, body ->
            if (path == AccountBillingController.PATH_BILLING_LIMITS) plans++
            if (method == "POST") {
                posts++
                late.await()
                SettingsBrokerReply(status = 200, body = """{"success":true}""")
            } else cloud(method, path, query, headers, body)
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
        controller.start()
        controller.enterBilling()
        advanceUntilIdle()
        var visit = true
        controller.applyReferralCode("FRIEND", controller.state.value) { visit }
        runCurrent()
        visit = false
        controller.leaveBilling()
        controller.onActivityResumed()
        controller.enterBilling()
        runCurrent()
        assertEquals(1, plans)
        assertTrue(controller.state.value.codePending)
        late.complete(Unit)
        advanceUntilIdle()
        assertEquals(2, plans)
        assertEquals(1, posts)
        assertFalse(controller.state.value.codePending)
        assertTrue(controller.state.value.statusMessage.orEmpty().contains("Could not confirm"))
        assertNotNull(controller.state.value.codeIssue("friend", redeem = false))
        assertNull(controller.state.value.codeIssue("another", redeem = false))
        controller.close()
    }

    // spec/app/account/codes.md, "Story: Redeem a code"
    @Test
    fun anIncompleteOrContradictoryPlanCannotUnlockAnUnknownCode() = runTest {
        val bridge = codeAccountBridge(1000L)
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler), clockMs = { 1000L })
        controller.start()
        advanceUntilIdle()
        val cloud = bridge.cloudHandler
        var plan = """{"account":{"status":"active"},"plan":{"key":"free","source":"grant"}}"""
        bridge.cloudHandler = { method, path, query, headers, body ->
            when {
                method == "POST" -> SettingsBrokerReply(status = 200, body = validGrant.replace("""source":"grant""", """source":"free"""))
                path == AccountBillingController.PATH_BILLING_LIMITS -> SettingsBrokerReply(status = 200, body = plan)
                else -> cloud(method, path, query, headers, body)
            }
        }
        controller.redeemCode("0123456789ABCDEF", controller.state.value) { true }
        advanceUntilIdle()
        assertTrue(controller.state.value.codePending)
        assertTrue(controller.state.value.statusMessage.orEmpty().contains("Could not confirm"))
        for (invalid in listOf(
            checkedPlan.replace("schemaVersion", "oldSchema"),
            checkedPlan.replace("""schemaVersion":3""", """schemaVersion":2"""),
            checkedPlan.replace("""grant":null""", """grant":{"id":"g","family":"test","planKey":"plus_monthly","effectiveFrom":0,"effectiveUntil":null,"revoked":false}"""),
            checkedPlan.replace("""grant":null""", """grant":null,"includedPlanUsage":false"""),
            checkedPlan.replace("""grant":null""", """grant":null,"complimentaryCompute":{"priceMicros":1,"effectiveUntil":null}"""),
            checkedPlan.replace("observedAt", "invalid"),
            checkedPlan.replace("effectiveUntil", "missing"),
            checkedPlan.replace("free", "grant"),
            checkedPlan.replaceFirst("free", "pro_monthly").replace("free", "grant"),
            checkedPlan.replace("grant", "missingGrant"),
            checkedPlan.replace("creditsOnly", "invalid"),
            checkedPlan.replace("""allowance":null""", """allowance":{}"""),
        )) {
            plan = invalid
            controller.refresh()
            advanceUntilIdle()
            assertTrue(controller.state.value.codePending)
            assertFalse(controller.state.value.canSubmitCode)
            assertNull(controller.state.value.plan)
        }
        val paid = checkedPlan.replaceFirst("free", "pro_monthly")
        plan = paid.replace("free", "grant").replace("""grant":null""",
            """grant":{"id":"g-1","family":"test","planKey":"pro_monthly","effectiveFrom":1000,"effectiveUntil":null,"revoked":false}""")
        controller.refresh()
        advanceUntilIdle()
        assertTrue(controller.state.value.canSubmitCode)
        assertNotNull(controller.state.value.codeIssue("0123-4567-89AB-CDEF", redeem = true))
        assertEquals(1, bridge.recordedCloudCalls.count { it.first == "POST" })

        plan = paid.replace("free", "subscription").replace("""subscription":null""",
            """subscription":{"id":"sub-1","planKey":"pro_monthly","status":"active","periodStart":0,"periodEnd":2000,
                "cancelAtPeriodEnd":false,"pendingPlanKey":null,"dunningEndsAt":null,"revision":1,
                "control":{"action":"none","eligible":false,"expectedSubscriptionRevision":1}}""")
        val subscription = plan
        for (status in listOf("past_due", "unpaid")) {
            val overdue = subscription.replace("""status":"active","periodStart""", """status":"$status","periodStart""")
            val reported = requireNotNull(AccountBillingController.parseBillingSnapshot(overdue, checkingCode = true))
            assertEquals(status, reported.subscriptionStatus)
            assertNull(reported.effectiveUntilMs)
            assertEquals(2000L, reported.subscriptionPeriodEndMs)
        }
        plan = subscription.replace("""status":"active","periodStart""", """status":"canceled","periodStart""")
        controller.redeemCode("1123456789ABCDEF", controller.state.value) { true }
        advanceUntilIdle()
        assertTrue(controller.state.value.codePending)
        assertNull(controller.state.value.plan)
        plan = subscription
        controller.refresh()
        advanceUntilIdle()
        assertTrue(controller.state.value.canSubmitCode)
        assertNotNull(controller.state.value.codeIssue("1123456789ABCDEF", redeem = true))
        assertEquals(2, bridge.recordedCloudCalls.count { it.first == "POST" })
        controller.close()
    }

    // spec/app/account/codes.md, "Story: Keep codes to their sign-in"
    @Test
    fun aLateSuccessCannotSpeakForOrClearANewerSignIn() = runTest {
        var disk = emptyMap<String, String>()
        val bridge = codeAccountBridge()
        val shared = CheckoutReservations(write = { disk = it; true })
        val dispatcher = StandardTestDispatcher(testScheduler)
        val settings = AccountBillingController(bridge, dispatcher, reservations = shared)
        val welcome = AccountBillingController(bridge, dispatcher, reservations = shared)
        settings.start()
        welcome.start()
        advanceUntilIdle()
        val cloud = bridge.cloudHandler
        val late = CompletableDeferred<Unit>()
        var posts = 0
        bridge.cloudHandler = { method, path, query, headers, body ->
            if (method != "POST") cloud(method, path, query, headers, body)
            else if (++posts == 1) {
                late.await()
                SettingsBrokerReply(status = 200, body = """{"success":true}""")
            } else SettingsBrokerReply(errorCode = "timeout")
        }
        settings.applyReferralCode("TEST", settings.state.value) { true }
        runCurrent()
        assertEquals(1, posts)
        val original = bridge.signInHandler
        bridge.signInHandler = { method, args -> original(method, args)?.replace("cred-1", "cred-2") }
        welcome.refresh()
        advanceUntilIdle()
        assertTrue(welcome.state.value.canSubmitCode)
        welcome.applyReferralCode("TEST", welcome.state.value) { true }
        advanceUntilIdle()
        assertEquals(2, posts)
        val newerReceipt = disk
        assertEquals(1, newerReceipt.size)
        late.complete(Unit)
        advanceUntilIdle()
        assertEquals("cred-2", settings.state.value.signIn.credentialId)
        assertNull(settings.state.value.statusMessage)
        assertEquals(newerReceipt, disk)
        assertTrue(welcome.state.value.statusMessage.orEmpty().contains("Could not confirm"))
        settings.close()
        welcome.close()
    }

    // spec/app/account/codes.md, "Story: Redeem a code"
    @Test
    fun cancellationRetainsOnlyADispatchedCodeAndFailedPersistenceNeverSends() = runTest {
        for (stage in listOf("failed", "saving", "sent")) {
            val bridge = codeAccountBridge()
            val cloud = bridge.cloudHandler
            val pending = CompletableDeferred<Unit>()
            var disk = emptyMap<String, String>()
            val journal = CheckoutReservations(write = {
                if (stage == "saving") pending.await()
                if (stage != "failed") disk = it
                stage != "failed"
            })
            bridge.cloudHandler = { method, path, query, headers, body ->
                if (method == "POST") pending.await()
                cloud(method, path, query, headers, body)
            }
            val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler), reservations = journal)
            controller.start()
            advanceUntilIdle()
            val reviewed = controller.state.value
            controller.redeemCode("0123456789ABCDEF", reviewed) { true }
            runCurrent()
            if (stage == "failed") assertNotNull(controller.state.value.errorMessage)
            controller.close()
            pending.complete(Unit)
            advanceUntilIdle()
            assertEquals(stage == "sent", disk.isNotEmpty())
            assertEquals(stage == "sent", journal.checkable(reviewed.signIn) != null)
            assertEquals(stage == "sent", bridge.recordedCloudCalls.any { it.first == "POST" })
        }
    }

    // spec/app/account/codes.md, "Story: Share or apply a referral"
    @Test
    fun onlyAVerifiedLiveGrantOrTrueReferralReceiptReportsSuccess() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val bridge = codeAccountBridge(1000L)
        val cloud = bridge.cloudHandler
        var answer = SettingsBrokerReply(status = 200, body = """{"success":false}""")
        bridge.cloudHandler = { method, path, query, headers, body ->
            if (method == "POST") answer else cloud(method, path, query, headers, body)
        }
        val controller = AccountBillingController(bridge, dispatcher, clockMs = { 1000L })
        controller.start()
        advanceUntilIdle()
        controller.applyReferralCode("UNKNOWN", controller.state.value) { true }
        advanceUntilIdle()
        assertTrue(controller.state.value.statusMessage.orEmpty().contains("Could not confirm"))
        answer = SettingsBrokerReply(status = 409, body = """{"error":"referral_already_applied"}""")
        controller.applyReferralCode("ALREADY", controller.state.value) { true }
        advanceUntilIdle()
        assertTrue(controller.state.value.errorMessage.orEmpty().contains("already applied"))
        answer = SettingsBrokerReply(status = 200, body = """{"replayed":false}""")
        controller.redeemCode("MALFORMED", controller.state.value) { true }
        advanceUntilIdle()
        assertTrue(controller.state.value.statusMessage.orEmpty().contains("Could not confirm"))
        for ((index, value) in listOf(
            validGrant.replace("false}", "true}"),
            validGrant.replace("null,", "1000,"),
        ).withIndex()) {
            answer = SettingsBrokerReply(status = 200, body = value)
            controller.redeemCode("ENDED$index", controller.state.value) { true }
            advanceUntilIdle()
            assertEquals("Code could not be redeemed.", controller.state.value.errorMessage)
            assertNull(controller.state.value.statusMessage)
        }
        assertTrue(bridge.recordedCloudCredPairs.filter { it.first.endsWith("apply") || it.first.endsWith("redeem") }
            .map { it.second } == List(5) { "cred-1" })
        controller.close()
    }

    // spec/app/account/plan.md, "Time only moves on, and a member's or funded answer, or a kept record, runs out when its time comes"
    @Test
    fun staleFundingIsRetiredAndResumeRechecksTheSameOwner() = runTest {
        val bridge = codeAccountBridge(1000L)
        val base = bridge.cloudHandler
        var now = 1000L
        var limits = checkedPlan.replace("""usdMicros":0""", """usdMicros":3000000""")
        var requests = 0
        bridge.cloudHandler = { method, path, query, headers, body ->
            if (path == AccountBillingController.PATH_BILLING_LIMITS) {
                requests++
                SettingsBrokerReply(200, limits)
            } else base(method, path, query, headers, body)
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler), clockMs = { now })
        controller.start()
        runCurrent()
        assertTrue(requireNotNull(controller.state.value.plan).canFundChat)
        assertTrue(controller.state.value.cloudChatReady)
        now = 301_000
        advanceTimeBy(300_000)
        runCurrent()
        assertNotNull(controller.state.value.plan)
        now++
        advanceTimeBy(1)
        runCurrent()
        assertNull(controller.state.value.plan)
        assertFalse(controller.state.value.cloudChatReady)
        assertFalse(controller.state.value.hasPlanChoices)
        now = 1000L
        controller.onActivityResumed()
        runCurrent()
        assertNull(controller.state.value.plan)
        now = 302_000L
        limits = limits.replace("""observedAt":1000""", """observedAt":302000""")
        controller.onActivityResumed()
        runCurrent()
        assertEquals(3, requests)
        assertNotNull(controller.state.value.plan)
        assertTrue(controller.state.value.cloudChatReady)
        now = 603_000L
        controller.onActivityResumed()
        runCurrent()
        assertNull(controller.state.value.plan)
        assertFalse(controller.state.value.needsCloudPlan)
        controller.close()
    }

    // spec/app/account/plan.md, "Cloud's verified answer makes the plan a member's, funded, unfunded or refused; an answer already out of date counts as none"
    @Test
    fun cloudRecommendationsRequireVerifiedBillingForTheCurrentAccount() = runTest {
        val controller = AccountBillingController(codeAccountBridge(1000L), StandardTestDispatcher(testScheduler), clockMs = { 1000L })
        controller.start()
        runCurrent()
        val free = controller.state.value
        val profile = requireNotNull(free.profile)
        val funded = free.copy(plan = requireNotNull(free.plan).copy(balanceUsdMicros = 1000L))
        assertTrue(free.needsCloudPlan)
        assertTrue(funded.cloudChatReady)
        assertTrue(funded.copy(profile = null).cloudChatReady)
        for (wrong in listOf(profile.copy(id = "other"), profile.copy(organizationId = "other"))) {
            assertFalse(free.copy(profile = wrong).needsCloudPlan)
            assertFalse(funded.copy(profile = wrong).cloudChatReady)
        }
        assertFalse(free.copy(signIn = free.signIn.copy(credentialId = null)).needsCloudPlan)
        val freeSnapshot = requireNotNull(AccountBillingController.parseBillingSnapshot(freePlan))
        val credits = freeSnapshot.copy(balanceUsdMicros = 1000L, fundingInference = "creditsOnly")
        assertTrue(credits.canFundChat)
        assertFalse(free.copy(plan = freeSnapshot).needsCloudPlan)
        assertFalse(funded.copy(plan = credits).cloudChatReady)
        controller.close()
    }

    // spec/app/account/plan.md, "A verified answer is shown as a member's or funded only while it is still valid, and a plan is kept only until its record runs out"
    @Test
    fun aGrantEndAndAnAllowanceResetExpireBeforeTheBalanceDeadline() = runTest {
        val grant = checkedPlan.replaceFirst("free", "pro_monthly").replace("free", "grant")
            .replace("""effectiveUntil":null""", """effectiveUntil":2000""")
            .replace("""grant":null""", """includedPlanUsage":true,"grant":{"id":"g","family":"gift",
                "planKey":"pro_monthly","effectiveFrom":100,"effectiveUntil":2000,"revoked":false}""")
        val allowance = checkedPlan.replace("creditsOnly", "allowanceThenCredits").replace("""allowance":null""",
            """allowance":{"state":"open","periodStart":1,"resetsAt":2000,"granted":5,"adjustment":0,"available":5,
                "reserved":0,"settled":0,"expired":0,"clawedBack":0}""")
        for (body in listOf(grant, allowance)) {
            val bridge = codeAccountBridge(1000L)
            val base = bridge.cloudHandler
            bridge.cloudHandler = { method, path, query, headers, request ->
                if (path == AccountBillingController.PATH_BILLING_LIMITS) SettingsBrokerReply(200, body)
                else base(method, path, query, headers, request)
            }
            var now = 1000L
            val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler), clockMs = { now })
            controller.start()
            runCurrent()
            assertTrue(requireNotNull(controller.state.value.plan).canFundChat)
            assertEquals(2000L, controller.state.value.planRefreshAtMs)
            now = 2000L
            advanceTimeBy(1000L)
            runCurrent()
            assertNull(controller.state.value.plan)
            controller.close()
        }
    }

    // spec/app/account/plan.md, "Cloud AI runs only for a member, an account funded by credits or personal sponsorship, or a plan kept from its record"
    @Test
    fun creditsAndPersonalComputeKeepSeparateBalancesAndTheWinningGrantKeepsItsTerm() = runTest {
        val controller = AccountBillingController(codeAccountBridge(), StandardTestDispatcher(testScheduler))
        controller.start()
        advanceUntilIdle()
        val state = controller.state.value
        val offer = state.offers.first()
        assertTrue(state.canChoosePlan(offer))
        fun verified(body: String) = requireNotNull(AccountBillingController.parseBillingSnapshot(body, checkingCode = true))
        assertTrue(state.needsCloudPlan)
        assertTrue(state.hasPlanChoices)
        assertFalse(state.copy(offers = emptyList()).hasPlanChoices)
        assertFalse(state.copy(codePending = true).needsCloudPlan)
        assertFalse(state.copy(checkoutPendingUntil = Long.MAX_VALUE).needsCloudPlan)
        assertFalse(state.copy(loading = true).needsCloudPlan)
        val sponsoredChat = verified(checkedPlan.replace("""grant":null""", """grant":null,"sponsoredInference":true"""))
        assertTrue(sponsoredChat.canFundChat)
        assertNull(sponsoredChat.personalComputeLabel)
        assertFalse(state.copy(plan = sponsoredChat).needsCloudPlan)
        assertFalse(state.copy(plan = sponsoredChat).canChoosePlan(offer))
        val credits = verified(checkedPlan.replace("""usdMicros":0""", """usdMicros":3000000"""))
        assertEquals(3000000L, credits.balanceUsdMicros)
        assertNull(credits.personalComputeLabel)
        assertFalse(state.copy(plan = credits).canChoosePlan(offer))
        assertFalse(state.copy(plan = credits).hasPlanChoices)
        assertFalse(state.copy(plan = sponsoredChat).hasPlanChoices)
        val allowance = credits.copy(balanceUsdMicros = 0, fundingInference = "allowanceThenCredits",
            allowanceOpen = true, allowanceAvailableMicros = 20_000_000)
        assertEquals("$20.00 allowance left", allowance.usageLabel)
        assertEquals("$0.00 balance", allowance.copy(allowanceOpen = false).usageLabel)

        val sponsored = verified(checkedPlan.replace("""grant":null""",
            """grant":null,"sponsoredInference":true,"complimentaryCompute":{"priceMicros":0,"effectiveUntil":null}"""))
        assertEquals("free", sponsored.planKey)
        assertEquals(0L, sponsored.balanceUsdMicros)
        assertFalse(sponsored.includedPlanUsage)
        assertNotNull(sponsored.personalComputeLabel)
        assertFalse(state.copy(plan = sponsored).canChoosePlan(offer))

        val lifetime = verified(checkedPlan.replaceFirst("free", "pro_monthly").replace("free", "grant")
            .replace("creditsOnly", "allowanceThenCredits").replace("""grant":null""",
                """includedPlanUsage":true,"grant":{"id":"newer","family":"test","planKey":"plus_monthly",
                    "effectiveFrom":100,"effectiveUntil":2000,"revoked":false}"""))
        assertNull(lifetime.effectiveUntilMs)
        assertTrue(lifetime.lifetimePro)
        assertNull(AccountBillingController.parseBillingSnapshot(freePlan, checkingCode = true))
        assertNotNull(AccountBillingController.parseBillingSnapshot(freePlan))
        controller.close()
    }

    @Test
    fun includedPlanShowsUnlimitedUsageAtZeroAndKeepsSubscriptionControls() {
        val snapshot = """{
            "data": {
                "account": {"status":"active"},
                "balance": {"usdMicros":0},
                "plan": {"key":"pro_monthly","source":"grant","effectiveUntil":null},
                "grant": {"effectiveUntil":null},
                "subscription": {"id":"sub-1","planKey":"plus_monthly","periodEnd":1800000000000,"cancelAtPeriodEnd":true},
                "allowance": {"granted":20000000,"available":0},
                "includedPlanUsage": true
            }
        }"""
        val grant = requireNotNull(AccountBillingController.parseBillingSnapshot(snapshot))
        assertEquals("Unlimited usage", grant.usageLabel)
        assertNull(grant.usagePercent)
        assertNull(grant.effectiveUntilMs)
        assertTrue(grant.lifetimePro)
        assertEquals("Alpha Pro", grant.planDisplayName)
        assertEquals("sub-1", grant.subscriptionId)
        assertEquals("Alpha Plus", grant.subscriptionPlanName)
        assertTrue(grant.cancelAtPeriodEnd)

        val paid = requireNotNull(AccountBillingController.parseBillingSnapshot(
            snapshot.replace("\"source\":\"grant\"", "\"source\":\"subscription\""),
        ))
        assertEquals("Unlimited usage", paid.usageLabel)
        assertNull(paid.usagePercent)
        assertFalse(paid.lifetimePro)
        assertEquals(1800000000000L, paid.effectiveUntilMs)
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
                    "verify" -> {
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

    // spec/app/account/change.md, "Story: Change or cancel my plan"; spec/app/account/billing.md, "Story: Pay in the browser"
    @Test
    fun checkoutPortalCancelKeepRedeemReferralGoogleConnectDisconnectAndConsentWork() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var cancelAtPeriodEnd = false
        var revision = 2
        var lifetimePro = false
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
                        body = if (!lifetimePro) freePlan else """{"data":{"account":{"status":"active"},"balance":{"usdMicros":0},"includedPlanUsage":$lifetimePro,"plan":{"key":"${if (lifetimePro) "pro_monthly" else "plus_monthly"}","source":"${if (lifetimePro) "grant" else "subscription"}"},"subscription":{"id":"sub-1","planKey":"plus_monthly","status":"active","cancelAtPeriodEnd":$cancelAtPeriodEnd,"periodEnd":1900000000000,"revision":$revision,"control":{"eligible":true,"action":"${if (cancelAtPeriodEnd) "undo" else "cancel"}","expectedSubscriptionRevision":$revision}}}}""",
                    )
                    "GET" to "/api/v1/subscriptions/plans" -> SettingsBrokerReply(status = 200, body = availablePlans)
                    "GET" to "/api/v1/billing/invoices" -> SettingsBrokerReply(status = 200, body = """{"invoices":[{"id":"past"}]}""")
                    "POST" to "/api/v1/subscriptions/checkout" -> {
                        val req = SettingsJson.parseObject(body)
                        assertEquals("pro_monthly", req?.str("planKey"))
                        assertEquals("mobile", req?.str("presentation"))
                        SettingsBrokerReply(
                            status = 200,
                            body = """{"status":"open","commandId":"cmd_1","sessionId":"cs_1","checkoutUrl":"https://checkout.stripe.com/c/pay/cs_1","expiresAt":2000}""",
                        )
                    }
                    "POST" to "/api/v1/subscriptions/checkout/confirm" -> {
                        assertEquals("""{"sessionId":"cs_1"}""", body)
                        SettingsBrokerReply(status = 200, body = """{"status":"completed","commandId":"cmd_1"}""")
                    }
                    "POST" to "/api/v1/subscriptions/portal" -> SettingsBrokerReply(
                        status = 200,
                        body = """{"url":"https://billing.stripe.com/p/session/portal"}""",
                    )
                    "POST" to "/api/v1/subscriptions/cancel" -> {
                        val req = SettingsJson.parseObject(body)
                        assertEquals("sub-1", req?.str("subscriptionId"))
                        assertEquals(2, req?.int("expectedSubscriptionRevision"))
                        assertEquals("idem-cancel", req?.str("idempotencyKey"))
                        cancelAtPeriodEnd = true
                        revision++
                        SettingsBrokerReply(status = 200, body = """{"status":"succeeded","commandId":"cmd_0ca59ce67875fc1be32c51b518a62632","kind":"cancel","subscriptionId":"sub-1","expectedRevision":2,"resultRevision":3,"createdAt":1000}""")
                    }
                    "GET" to "/api/v1/subscriptions/cancel/undo/review" -> SettingsBrokerReply(
                        status = 200,
                        body = """{"kind":"renewal_estimate","quoteId":"quote-undo-9","subscriptionId":"sub-1","expectedSubscriptionRevision":3,"planKey":"plus_monthly","renewalAt":1900000000000,"expiresAt":2000}""",
                    )
                    "POST" to "/api/v1/subscriptions/cancel/undo" -> {
                        val req = SettingsJson.parseObject(body)
                        assertEquals("quote-undo-9", req?.str("quoteId"))
                        assertEquals("idem-undo", req?.str("idempotencyKey"))
                        assertEquals(3, req?.int("expectedSubscriptionRevision"))
                        cancelAtPeriodEnd = false
                        revision++
                        SettingsBrokerReply(status = 200, body = """{"status":"succeeded","commandId":"cmd_e715b184f2b5ed33454ce3e5dc6da784","kind":"undo","subscriptionId":"sub-1","expectedRevision":3,"resultRevision":4,"createdAt":1000}""")
                    }
                    "POST" to "/api/v1/subscription/redeem" -> {
                        val req = SettingsJson.parseObject(body)
                        assertEquals("ABCD2345EFGH", req?.str("code"))
                        SettingsBrokerReply(status = 200, body = validGrant)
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

        val controller = AccountBillingController(
            bridge = bridge,
            dispatcher = dispatcher,
            idempotencyKeyProvider = { if (!lifetimePro) "idem-key" else if (cancelAtPeriodEnd) "idem-undo" else "idem-cancel" },
            clockMs = { 1000L },
        )
        controller.refresh()
        advanceUntilIdle()

        assertEquals(1, controller.state.value.googleAccounts.size)
        assertEquals("fallback@gmail.com", controller.state.value.googleAccounts.first().email)

        controller.chooseBillingPlan("pro_monthly")
        advanceUntilIdle()
        assertTrue(controller.state.value.hasBillingCustomer)
        controller.openBillingPortal()
        advanceUntilIdle()
        assertTrue(bridge.recordedCloudCalls.none { it.second == AccountBillingController.PATH_SUBSCRIPTION_PORTAL })
        lifetimePro = true
        controller.onActivityResumed()
        advanceUntilIdle()
        assertTrue(controller.state.value.plan?.lifetimePro == true)
        assertEquals("Alpha Plus", controller.state.value.plan?.subscriptionPlanName)
        controller.openBillingPortal()
        advanceUntilIdle()
        controller.onActivityResumed()
        advanceUntilIdle()
        val beforeCancel = controller.state.value
        controller.cancelSubscription(beforeCancel)
        advanceUntilIdle()
        assertTrue(controller.state.value.plan?.cancelAtPeriodEnd == true)
        assertEquals("Subscription will end at the close of the current period.", controller.state.value.statusMessage)
        controller.keepSubscription(beforeCancel)
        advanceUntilIdle()
        assertTrue(bridge.recordedCloudCalls.none { it.second == AccountBillingController.PATH_SUBSCRIPTION_CANCEL_UNDO_REVIEW })

        controller.keepSubscription()
        advanceUntilIdle()
        assertFalse(controller.state.value.plan?.cancelAtPeriodEnd == true)
        assertEquals("Subscription renewal restored.", controller.state.value.statusMessage)
        assertTrue(bridge.recordedCloudCredPairs.any { it.first == AccountBillingController.PATH_SUBSCRIPTION_PLANS && it.second == null })
        assertTrue(bridge.recordedCloudCredPairs.filter { it.first.startsWith(AccountBillingController.PATH_SUBSCRIPTION_CANCEL) }
            .all { it.second == "cred-1" })

        controller.redeemCode("abcd-2345 efgh", controller.state.value) { true }
        advanceUntilIdle()
        assertTrue(controller.state.value.statusMessage.orEmpty().contains("Code redeemed"))
        controller.applyReferralCode("FRIEND-CODE", controller.state.value) { true }
        advanceUntilIdle()
        assertEquals("Referral code applied.", controller.state.value.statusMessage)

        controller.connectGoogleAccount()
        advanceUntilIdle()
        controller.onActivityResumed()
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
                "https://checkout.stripe.com/c/pay/cs_1",
                "https://billing.stripe.com/p/session/portal",
                "https://accounts.google.com/o/oauth2/v2/auth?state=ok",
            ),
            bridge.openedUrls,
        )
        assertNotNull(controller.state.value.statusMessage)
        controller.close()
    }

    @Test
    fun refreshLoadsSavedGoogleConsentFromCoreAndPreservesPeerSwitchOnToggle() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var persistedGmail = false
        var persistedCalendar = true
        val bridge = FakeSettingsPlatformBridge().apply {
            signInHandler = { method, _ ->
                if (method == "status") {
                    """{"ok":true,"signedIn":true,"credentialId":"cred-consent"}"""
                } else {
                    """{"ok":true}"""
                }
            }
            diagnosticsFactsHandler = {
                """{"appVersion":"1.0","agentGoogleConsent":{"saved":true,"gmailChanges":$persistedGmail,"calendarEdits":$persistedCalendar}}"""
            }
            cloudHandler = { _, path, _, _, _ ->
                when (path) {
                    AccountBillingController.PATH_USER -> SettingsBrokerReply(
                        status = 200,
                        body = """{"data":{"id":"u-1","email":"owner@alpha.test","name":"Owner"}}""",
                    )
                    AccountBillingController.PATH_GOOGLE_ACCOUNTS -> SettingsBrokerReply(
                        status = 200,
                        body = """{"accounts":[{"grantId":"g-1","email":"owner@gmail.com","connected":true}]}""",
                    )
                    else -> SettingsBrokerReply(status = 200, body = "{}")
                }
            }
        }

        val firstController = AccountBillingController(bridge = bridge, dispatcher = dispatcher, retryDelayMs = 0L)
        firstController.start()
        advanceUntilIdle()
        assertFalse(firstController.state.value.agentGmailChangesAllowed)
        assertTrue(firstController.state.value.agentCalendarEditsAllowed)

        firstController.updateAgentGoogleConsent(
            gmailChanges = true,
            calendarEdits = firstController.state.value.agentCalendarEditsAllowed,
        )
        advanceUntilIdle()
        assertEquals(listOf(true to true), bridge.recordedConsentCalls)
        persistedGmail = true
        persistedCalendar = true
        firstController.close()

        val reopenedController = AccountBillingController(bridge = bridge, dispatcher = dispatcher, retryDelayMs = 0L)
        reopenedController.start()
        advanceUntilIdle()
        assertTrue(reopenedController.state.value.agentGmailChangesAllowed)
        assertTrue(reopenedController.state.value.agentCalendarEditsAllowed)
        reopenedController.close()
    }

    @Test
    fun googleControlsWaitForTheActiveCredentialAndKnownAccountList() {
        val ready = AccountBillingUiState(
            loaded = true, platformConnected = true, googleAccountsKnown = true,
            signIn = SignInAccountInfo(signedIn = true, credentialId = "fixture"),
        )
        assertTrue(ready.canConnectGoogle)
        for (blocked in listOf(
            ready.copy(loading = true), ready.copy(busyAction = "connect-google"),
            ready.copy(loaded = false), ready.copy(platformConnected = false),
            ready.copy(signIn = ready.signIn.copy(credentialId = null)),
            ready.copy(signIn = ready.signIn.copy(signedIn = false)),
        )) {
            assertFalse(blocked.canEditGoogle)
            assertFalse(blocked.canConnectGoogle)
        }
        assertFalse(ready.copy(googleAccountsKnown = false).canConnectGoogle)
        assertFalse(ready.copy(googleLeaseUpgradeNeeded = true).canConnectGoogle)
        assertFalse(ready.copy(awaitingGoogleReturn = true).canConnectGoogle)
        assertTrue(ready.copy(googleLeaseUpgradeNeeded = true).canEditGoogle)
    }

    @Test
    fun accountSummarySeparatesDriveAvailabilityFromScopeAndMailDraftsFromManagement() {
        fun account(vararg caps: String, side: String = "owner", subject: String = "fixture") =
            AccountBillingController.parseGoogleAccounts(
                """[{"configured":true,"connected":true,"side":"$side","provider":"google","connectionId":"g",
                    "identity":{"email":"owner@example.invalid","id":"$subject"},
                    "grantedCapabilities":${SettingsJson.stringArray(caps.toList())}}]""",
            ).singleOrNull()
        val editor = requireNotNull(account("google.drive.read", "google.drive.write", "google.gmail.triage", "google.gmail.mailbox", "google.gmail.send"))
        assertTrue(editor.canDisconnect)
        assertFalse(editor.copy(grantId = "invalid grant").canDisconnect)
        assertTrue(editor.driveAvailable)
        assertTrue(editor.canModifyMail)
        assertEquals(listOf("Gmail · Read, manage and send", "Drive · Read and manage"), editor.permissionLines)
        val reader = requireNotNull(account("google.drive.read", "google.gmail.drafts", "google.calendar.read"))
        assertTrue(reader.driveAvailable)
        assertFalse(reader.canReadMail)
        assertFalse(reader.canModifyMail)
        for (cap in listOf("google.gmail.manage", "google.gmail.mailbox")) {
            val limited = requireNotNull(account(cap, "google.gmail.send"))
            assertFalse(limited.canReadMail)
            assertFalse(limited.canModifyMail)
            assertEquals(listOf("Gmail · Manage, Send"), limited.permissionLines)
            val full = requireNotNull(account("google.gmail.triage", cap))
            assertTrue(full.canReadMail)
            assertTrue(full.canModifyMail)
        }
        assertEquals(listOf("Gmail · Drafts", "Calendar · Read only", "Drive · Read only"), reader.permissionLines)
        val incomplete = requireNotNull(account("google.drive.write"))
        assertTrue(incomplete.canReadDrive)
        assertFalse(incomplete.driveAvailable)
        assertEquals(listOf("Drive · Access unverified"), incomplete.permissionLines)
        assertFalse(requireNotNull(account("google.drive.read", subject = "")).driveAvailable)
        assertNull(account("google.drive.read", side = "agent"))
    }

    @Test
    fun driveConnectFailureIsLocalToItsActionAndNeverDisplaysServerDetails() = runTest {
        assertTrue(AccountBillingController.isMailLeaseRefusal(SettingsBrokerReply(errorCode = "mail-lease-upgrade-required")))
        assertFalse(AccountBillingController.isMailLeaseRefusal(SettingsBrokerReply(403, """{"message":"Please try again"}""")))
        val bridge = FakeSettingsPlatformBridge().apply {
            signInHandler = { _, _ ->
                """{"ok":true,"signedIn":true,"credentialId":"fixture","account":{"signedIn":true,"credentialId":"fixture","userId":"a","organizationId":"b"}}"""
            }
            cloudHandler = { _, path, _, _, _ ->
                when (path) {
                    "/api/v1/user" -> SettingsBrokerReply(200, """{"data":{"id":"a","email":"reader@example.invalid"}}""")
                    AccountBillingController.PATH_GOOGLE_ACCOUNTS -> SettingsBrokerReply(200, "[]")
                    AccountBillingController.PATH_GOOGLE_STATUS -> SettingsBrokerReply(200, """{"connected":false}""")
                    AccountBillingController.PATH_GOOGLE_CONNECT_INITIATE -> SettingsBrokerReply(
                        400, """{"error":"invalid_request","message":"private fixture detail"}""",
                    )
                    else -> SettingsBrokerReply(200, "{}")
                }
            }
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler), retryDelayMs = 0L)
        controller.start()
        advanceUntilIdle()
        assertTrue(controller.state.value.googleAccountsKnown)
        controller.connectGoogleAccount(GoogleDriveAccess.READ)
        advanceUntilIdle()
        val failed = controller.state.value
        val issue = requireNotNull(failed.googleError)
        assertEquals(GoogleStep.DRIVE, issue.step)
        assertEquals("Couldn’t request Drive access. Try again.", issue.message)
        assertFalse(issue.message.contains("invalid_request") || issue.message.contains("private fixture detail"))
        assertNull(failed.errorMessage)
        assertFalse(failed.awaitingGoogleReturn)
        assertFalse(failed.agentDriveChangesAllowed)
        controller.clearFeedback()
        assertNull(controller.state.value.googleError)
        controller.close()
    }

    @Test
    fun driveConsentIsScopedToTheReviewedCredentialAndIgnoresLateSuccess() = runTest {
        var current = "owner-a"
        val bridge = FakeSettingsPlatformBridge().apply {
            signInHandler = { _, _ -> """{"signedIn":true,"credentialId":"$current"}""" }
            cloudHandler = { _, path, _, _, _ ->
                if (path == AccountBillingController.PATH_USER) SettingsBrokerReply(200, """{"data":{"id":"$current"}}""")
                else SettingsBrokerReply(200, "{}")
            }
            diagnosticsFactsHandler = {
                """{"agentGoogleConsent":{"saved":true,"gmailChanges":false,"calendarEdits":true,"driveChanges":${current == "owner-a"}}}"""
            }
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler), retryDelayMs = 0L)
        controller.refresh()
        advanceUntilIdle()
        val reviewed = controller.state.value.signIn
        assertTrue(controller.state.value.agentDriveChangesAllowed)
        controller.updateAgentGoogleConsent(true, true)
        advanceUntilIdle()
        assertEquals("owner-a" to AgentGoogleConsent(true, true, true), bridge.scopedConsents.single())
        controller.updateAgentGoogleConsent(true, true, false)
        current = "owner-b"
        advanceUntilIdle()
        assertEquals(1, bridge.scopedConsents.size)
        assertFalse(controller.state.value.agentDriveChangesAllowed)
        controller.updateAgentGoogleConsent(true, true, true, reviewed)
        advanceUntilIdle()
        assertEquals(1, bridge.scopedConsents.size)
        bridge.onConsentSaved = { current = "owner-c" }
        controller.updateAgentGoogleConsent(false, true, true)
        advanceUntilIdle()
        assertEquals("owner-b" to AgentGoogleConsent(false, true, true), bridge.scopedConsents.last())
        assertEquals("owner-c", controller.state.value.signIn.credentialId)
        assertFalse(controller.state.value.agentDriveChangesAllowed)
        controller.close()
    }

    @Test
    fun malformedOrUnconfirmedDriveConsentIsNotDisplayedAsEnabled() {
        fun parse(drive: String, saved: Boolean) = AccountBillingController.parseAgentGoogleConsent(
            """{"agentGoogleConsent":{"saved":$saved,"gmailChanges":true,"calendarEdits":false,"driveChanges":$drive}}""",
        )
        assertNull(parse("\"true\"", true))
        assertNull(parse("true", false))
        assertEquals(AgentGoogleConsent(true, false, true), parse("true", true))
    }

    // spec/app/account/google.md, "Story: Disconnect a Google account"
    @Test
    fun disconnectRequiresTheReviewedAccountAndGrantBeforeAndAfterDispatch() = runTest {
        var owner = "first"
        var dispatched = 0
        val bridge = FakeSettingsPlatformBridge().apply {
            signInHandler = { _, _ ->
                """{"signedIn":true,"credentialId":"$owner","account":{"signedIn":true,"userId":"$owner","organizationId":"org","credentialId":"$owner"}}"""
            }
            cloudHandler = { method, path, _, _, _ ->
                when (method to path) {
                    "GET" to "/api/v1/user" -> SettingsBrokerReply(200, """{"data":{"id":"$owner","email":"a@example.org"}}""")
                    "GET" to "/api/v1/eliza/google/accounts" -> SettingsBrokerReply(
                        200, """[{"connected":true,"identity":{"email":"a@example.org"},"grantedCapabilities":["google.gmail.triage"],"connectionId":"grant-1"}]""",
                    )
                    "POST" to "/api/v1/eliza/google/disconnect" -> {
                        dispatched++
                        owner = "third"
                        SettingsBrokerReply(200, """{"ok":true}""")
                    }
                    else -> SettingsBrokerReply(200, "{}")
                }
            }
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler), retryDelayMs = 0L)
        controller.refresh()
        advanceUntilIdle()
        controller.disconnectGoogleAccount("unknown")
        advanceUntilIdle()
        assertEquals(0, dispatched)
        controller.disconnectGoogleAccount("grant-1")
        owner = "second"
        advanceUntilIdle()
        assertEquals(0, dispatched)
        assertEquals("second", controller.state.value.signIn.credentialId)
        controller.disconnectGoogleAccount("grant-1")
        advanceUntilIdle()
        assertEquals(1, dispatched)
        assertEquals("third", controller.state.value.signIn.credentialId)
        assertEquals("grant-1", controller.state.value.googleAccounts.single().grantId)
        assertFalse(controller.state.value.statusMessage == "Google account disconnected.")
        controller.close()
    }

    // spec/app/account/google.md, "Story: Disconnect a Google account"
    @Test
    fun incompleteGoogleListsDoNotTellInboxToForgetMail() = runTest {
        val bridge = populatedAccountBridge()
        val cloud = bridge.cloudHandler
        val row = """{"connected":true,"connectionId":"grant","grantedCapabilities":["google.gmail.triage"]}"""
        var listing = "[$row]"
        bridge.cloudHandler = { method, path, query, headers, body ->
            if (path == AccountBillingController.PATH_GOOGLE_ACCOUNTS) SettingsBrokerReply(200, listing)
            else cloud(method, path, query, headers, body)
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler), retryDelayMs = 0L)
        controller.refresh()
        advanceUntilIdle()
        val (owner, readable) = bridge.mail.single()
        assertEquals("d97be5173ae9fea8919c98f7fd0fc27ed9b92e0d02abc34b458f35a60a2a1f41", owner)
        assertTrue(readable.single().matches(Regex("[a-f0-9]{64}")))
        val limited = "[$row]".replace("google.gmail.triage", "google.gmail.mailbox")
        for (broken in listOf(
            "{}", "[$row,$row]", """[{"connected":true,"connectionId":"grant"}]""",
            limited.replace("connectionId", "grantId"),
            limited.replace("connected", "unknown"),
            limited.replace("connectionId", """provider":true,"connectionId"""),
            limited.replace("google.gmail.mailbox", " google.gmail.triage"),
        )) {
            listing = broken
            controller.refresh(force = true)
            advanceUntilIdle()
            assertEquals(1, bridge.mail.size)
        }
        for (limitedGrant in listOf(limited, limited.replace("google.gmail.mailbox", "google.gmail.send"))) {
            listing = limitedGrant
            controller.refresh(force = true)
            advanceUntilIdle()
            assertEquals(owner to emptySet<String>(), bridge.mail.last())
        }
        controller.close()
    }

    // spec/app/account/google.md, "Story: Disconnect a Google account"
    @Test
    fun disconnectPausesOnlyTheReviewedCalendarAndRestoresOnlyItsOwnConfirmedPause() = runTest {
        for (scenario in listOf("still linked", "removed", "unconfirmed", "relinked", "other grant", "other owner",
            "already paused", "no grant", "stale pause", "control unavailable", "manual change",
            "missing permissions", "malformed permissions", "unverified permissions",
            "save failed", "save threw", "save delayed", "clear delayed", "failed save still linked",
        )) {
            val bridge = populatedAccountBridge()
            val owner = "d97be5173ae9fea8919c98f7fd0fc27ed9b92e0d02abc34b458f35a60a2a1f41"
            if (scenario != "other owner") {
                bridge.residentSession.value = requireNotNull(ResidentSession.read(
                    """{"state":"running","ownerScope":"$owner","epoch":1}""",
                ))
            }
            val account = """[{"connectionId":"grant-1","identity":{"email":"a@example.org"},"connected":true,
                "linkedAt":"original","grantedCapabilities":["google.calendar.write"]}]"""
            val malformed = account.replace("""["google.calendar.write"]""", """["google.calendar.write",false]""")
            var listing = if (scenario == "unverified permissions") malformed else account
            var revision = 7L
            var paused = scenario == "already paused"
            val writes = mutableListOf<Pair<String, String?>>()
            bridge.savePause = { key, receipt ->
                writes += key to receipt
                when (scenario) {
                    "save failed", "failed save still linked" -> writes.size > 1
                    "save threw" -> if (writes.size == 1) error("Storage unavailable") else true
                    "save delayed" -> writes.size > 2
                    "clear delayed" -> writes.size !in 2..3
                    else -> true
                }
            }
            val calls = mutableListOf<String>()
            val agent = bridge.agentHandler
            bridge.agentHandler = { method, path, body ->
                if (path != "/api/calendar/sync-control") agent(method, path, body)
                else if (scenario == "control unavailable") SettingsBrokerReply(errorCode = "network")
                else {
                    if (method == "POST") {
                        val command = org.json.JSONObject(requireNotNull(body))
                        val operation = command.getString("operation")
                        calls += operation
                        assertEquals(revision, command.getLong("expectedRevision"))
                        if (scenario != "stale pause") revision++
                        paused = operation == "pause"
                    }
                    val grant = when (scenario) {
                        "other grant" -> "grant-2"
                        "no grant" -> ""
                        else -> "grant-1"
                    }
                    SettingsBrokerReply(200, """{"revision":$revision,"paused":$paused,"pendingDispatch":null,
                        "destination":{"connectorAccountId":"link","providerCalendarId":"primary","grantId":"$grant"}}""")
                }
            }
            val cloud = bridge.cloudHandler
            bridge.cloudHandler = { method, path, query, headers, body ->
                when (path) {
                    AccountBillingController.PATH_GOOGLE_ACCOUNTS -> SettingsBrokerReply(200, listing)
                    AccountBillingController.PATH_GOOGLE_DISCONNECT -> {
                        calls += "disconnect"
                        if (scenario in setOf("save failed", "save threw", "save delayed", "failed save still linked")) {
                            assertEquals(1, writes.size)
                            assertTrue(bridge.pauses.isEmpty())
                        }
                        when (scenario) {
                            "removed", "clear delayed" -> listing = "[]"
                            "unconfirmed", "save failed", "save threw", "save delayed" -> listing = "{}"
                            "missing permissions" -> listing = account.replace("grantedCapabilities", "unknown")
                            "malformed permissions" -> listing = malformed
                            "relinked" -> listing = account.replace("original", "replacement")
                            "manual change" -> revision++
                        }
                        SettingsBrokerReply(errorCode = "network")
                    }
                    else -> cloud(method, path, query, headers, body)
                }
            }
            fun controller() = AccountBillingController(bridge, StandardTestDispatcher(testScheduler), retryDelayMs = 0L)
            val first = controller()
            first.refresh()
            advanceUntilIdle()
            first.disconnectGoogleAccount("grant-1")
            advanceUntilIdle()
            val expected = when (scenario) {
                "still linked", "failed save still linked" -> listOf("pause", "disconnect", "resume")
                "save failed", "save threw", "save delayed", "clear delayed",
                "removed", "unconfirmed", "relinked", "manual change", "stale pause",
                "missing permissions", "malformed permissions" -> listOf("pause", "disconnect")
                else -> listOf("disconnect")
            }
            assertEquals(scenario, expected, calls)
            first.close()
            if (scenario == "failed save still linked") {
                assertEquals(2, writes.size)
                assertNotNull(writes.first().second)
                assertNull(writes.last().second)
                assertFalse(paused)
            }
            if (scenario == "save delayed") {
                assertTrue(bridge.pauses.isEmpty())
                val signIn = bridge.signInHandler
                bridge.signInHandler = { method, args -> signIn(method, args)?.replace("cred-1", "replacement") }
                val replacement = controller()
                replacement.refresh()
                advanceUntilIdle()
                assertEquals("replacement", replacement.state.value.signIn.credentialId)
                replacement.close()
                assertEquals(2, writes.size)
                assertTrue(bridge.pauses.isEmpty())
                bridge.signInHandler = signIn
                val retry = controller()
                retry.refresh()
                advanceUntilIdle()
                retry.close()
                assertEquals(3, writes.size)
                assertEquals(expected, calls)
            }
            if (scenario == "clear delayed") {
                assertTrue(bridge.pauses.isNotEmpty())
                assertEquals(3, writes.size)
                assertTrue(writes.drop(1).all { it.second == null })
                listing = account
                val reopened = controller()
                reopened.refresh()
                advanceUntilIdle()
                reopened.close()
                assertEquals(4, writes.size)
                assertNull(writes.last().second)
                assertEquals(expected, calls)
                assertTrue(paused)
            }
            val lostWrite = scenario in setOf("save failed", "save threw", "save delayed")
            if (lostWrite) {
                assertEquals(if (scenario == "save delayed") 3 else 2, writes.size)
                assertEquals(1, writes.distinct().size)
                assertTrue(writes.first().first.matches(Regex("[a-f0-9]{64}")))
                assertTrue(requireNotNull(writes.first().second).matches(Regex("[a-f0-9]{64}:[a-f0-9]{64}:8")))
                assertEquals(writes.first().second, bridge.pauses[writes.first().first])
            }
            if (lostWrite || scenario in setOf("unconfirmed", "missing permissions", "malformed permissions")) {
                assertTrue(paused)
                assertFalse(bridge.pauses.values.single().contains("grant-1"))
                listing = account
                val reopened = controller()
                reopened.refresh()
                advanceUntilIdle()
                assertEquals(listOf("pause", "disconnect", "resume"), calls)
                assertFalse(paused)
                reopened.close()
            }
            assertTrue(scenario, bridge.pauses.isEmpty())
        }
    }

    // spec/app/account/google.md, "Story: Disconnect a Google account"
    @Test
    fun disconnectUsesTheReviewedLinkAndTellsOnlyWhatTheAccountListConfirms() = runTest {
        val bridge = populatedAccountBridge()
        val cloud = bridge.cloudHandler
        val row = """{"connectionId":"grant-1","identity":{"email":"a@example.org"},"connected":true,"linkedAt":"2026-01-01T00:00:00.000Z"}"""
        var links = "[$row]"
        var next = links
        var response = SettingsBrokerReply(200, """{"ok":true}""")
        var writes = 0
        bridge.cloudHandler = { method, path, query, headers, body ->
            when (path) {
                AccountBillingController.PATH_GOOGLE_ACCOUNTS -> SettingsBrokerReply(200, links)
                AccountBillingController.PATH_GOOGLE_DISCONNECT -> {
                    writes++
                    links = next
                    response
                }
                else -> cloud(method, path, query, headers, body)
            }
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler), retryDelayMs = 0L)
        controller.refresh()
        advanceUntilIdle()
        val first = controller.state.value
        controller.disconnectGoogleAccount("grant-1")
        advanceUntilIdle()
        assertEquals(1, writes)
        assertEquals(first.googleAccounts, controller.state.value.googleAccounts)
        assertNull(controller.state.value.statusMessage)
        assertEquals(GoogleStep.DISCONNECT, controller.state.value.googleError?.step)

        links = links.replace("2026-01-01", "2026-01-02")
        controller.disconnectGoogleAccount("grant-1")
        advanceUntilIdle()
        assertEquals(1, writes)
        assertEquals("2026-01-02T00:00:00.000Z", controller.state.value.googleAccounts.single().linkedAt)
        val reviewed = controller.state.value
        controller.disconnectGoogleAccount("grant-1", first)
        var visible = true
        controller.disconnectGoogleAccount("grant-1", reviewed) { visible }
        visible = false
        advanceUntilIdle()
        assertEquals(1, writes)

        val replacement = links
        for (damaged in listOf("{}", "[null]", "[$row,$row]", """[{"connectionId":" "}]""")) {
            next = damaged
            controller.disconnectGoogleAccount("grant-1")
            advanceUntilIdle()
            assertEquals(reviewed.googleAccounts, controller.state.value.googleAccounts)
            assertFalse(controller.state.value.googleAccountsKnown)
            assertNull(controller.state.value.statusMessage)
            assertEquals(GoogleStep.DISCONNECT, controller.state.value.googleError?.step)
            links = replacement
            controller.refresh(force = true)
            advanceUntilIdle()
        }
        assertEquals(5, writes)
        next = "[]"
        response = SettingsBrokerReply(errorCode = "network")
        controller.disconnectGoogleAccount("grant-1")
        advanceUntilIdle()
        assertEquals(6, writes)
        assertTrue(controller.state.value.googleAccountsKnown)
        assertTrue(controller.state.value.googleAccounts.isEmpty())
        assertNotNull(controller.state.value.statusMessage)
        assertNull(controller.state.value.googleError)
        controller.close()
    }

    // spec/app/account/google.md, "Story: Connect a Google account"
    @Test
    fun retiredGoogleVisitCannotOpenEitherBrowserPath() = runTest {
        val bridge = codeAccountBridge()
        val cloud = bridge.cloudHandler
        var active = true
        var leaveDuringInitiate = true
        var coreOpens = 0
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
        bridge.cloudHandler = { method, path, query, headers, body ->
            if (path == AccountBillingController.PATH_GOOGLE_CONNECT_INITIATE) {
                if (leaveDuringInitiate) controller.leaveBilling()
                SettingsBrokerReply(200, """{"authUrl":"https://accounts.google.com/o/oauth2/v2/auth?state=fixture"}""")
            } else cloud(method, path, query, headers, body)
        }
        bridge.corePluginHandler = { _, method, _ ->
            if (method == "openExternal") {
                coreOpens++
                active = false
            }
            CorePluginReply(ok = false)
        }
        controller.start()
        advanceUntilIdle()
        controller.connectGoogleAccount { active }
        advanceUntilIdle()
        assertEquals(0, coreOpens)
        assertFalse(controller.state.value.awaitingGoogleReturn)
        leaveDuringInitiate = false
        controller.connectGoogleAccount { active }
        advanceUntilIdle()
        assertEquals(1, coreOpens)
        assertTrue(bridge.openedUrls.isEmpty())
        assertFalse(controller.state.value.awaitingGoogleReturn)
        assertNull(controller.state.value.googleError)
        controller.close()
    }

    // spec/app/account/google.md, "Story: Keep Google to its sign-in"
    @Test
    fun aCancelledMailVerificationCannotConfirmAccessOrDisturbAnotherCodeInFlight() = runTest {
        val bridge = codeAccountBridge()
        val signIn = bridge.signInHandler
        val cloud = bridge.cloudHandler
        val posted = CompletableDeferred<Unit>()
        val stopped = """{"verdict":"ended","problem":"cancelled"}"""
        bridge.signInHandler = { method, args ->
            if (method == "upgradeMailLease") {
                bridge.emitPlatformEvent("signInSettled", stopped)
                stopped
            } else signIn(method, args)
        }
        bridge.cloudHandler = { method, path, query, headers, body ->
            when {
                path == AccountBillingController.PATH_GOOGLE_ACCOUNTS -> SettingsBrokerReply(errorCode = "mail-lease-upgrade-required")
                method == "POST" -> {
                    posted.await()
                    SettingsBrokerReply(200, """{"success":true}""")
                }
                else -> cloud(method, path, query, headers, body)
            }
        }
        val shared = CheckoutReservations()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val settings = AccountBillingController(bridge, dispatcher, reservations = shared)
        val welcome = AccountBillingController(bridge, dispatcher, reservations = shared)
        settings.start()
        welcome.start()
        advanceUntilIdle()
        welcome.applyReferralCode("FRIEND", welcome.state.value) { true }
        runCurrent()
        assertTrue(settings.state.value.codePending)
        settings.upgradeGoogleMailLease()
        runCurrent()
        assertTrue(settings.state.value.googleLeaseUpgradeNeeded)
        assertEquals(GoogleStep.VERIFY, settings.state.value.googleError?.step)
        assertNull(settings.state.value.statusMessage)
        assertTrue(bridge.recordedLifecycleCalls.isEmpty())
        settings.close()
        bridge.emitPlatformEvent("signInSettled", """{"verdict":"signed-in-as","credentialId":"stale"}""")
        runCurrent()
        assertTrue(bridge.recordedLifecycleCalls.isEmpty())
        posted.complete(Unit)
        advanceUntilIdle()
        assertEquals("Referral code applied.", welcome.state.value.statusMessage)
        assertFalse(welcome.state.value.codePending)
        assertEquals(1, bridge.recordedCloudCalls.count { it.first == "POST" })
        welcome.close()
    }

    // spec/app/account/google.md, "Story: Keep Google to its sign-in"; spec/app/account/codes.md, "Story: Keep codes to their sign-in"
    @Test
    fun credentialRetirementHidesAccountBeforeProofAndChecksTheJournalOnlyForAConfirmedOwner() = runTest {
        val bridge = codeAccountBridge()
        val signIn = bridge.signInHandler
        val cloud = bridge.cloudHandler
        var disk = emptyMap<String, String>()
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler),
            reservations = CheckoutReservations(write = { disk = it; true }))
        controller.start()
        controller.enterBilling()
        advanceUntilIdle()
        bridge.cloudHandler = { method, path, query, headers, body ->
            if (method == "POST") SettingsBrokerReply(errorCode = "timeout") else cloud(method, path, query, headers, body)
        }
        controller.applyReferralCode("FRIEND", controller.state.value) { true }
        advanceUntilIdle()
        assertTrue(controller.state.value.googleAccounts.isNotEmpty())
        assertNotNull(controller.state.value.referral)
        val original = disk
        assertEquals(1, original.size)
        val answer = CompletableDeferred<String?>()
        bridge.signInHandler = { _, _ -> answer.await() }
        bridge.emitPlatformEvent(AlphaIpcContract.CREDENTIAL_RETIRED)
        runCurrent()
        assertTrue(controller.state.value.googleAccounts.isEmpty())
        assertNull(controller.state.value.referral)
        assertFalse(controller.state.value.canSubmitCode)
        answer.complete(null)
        advanceUntilIdle()
        assertEquals(original, disk)
        assertFalse(controller.state.value.isSignedIn)
        bridge.signInHandler = signIn
        controller.refresh()
        advanceUntilIdle()
        assertNotNull(controller.state.value.codeIssue("FRIEND", redeem = false))
        bridge.signInHandler = { _, _ -> """{"signedIn":false}""" }
        bridge.emitPlatformEvent(AlphaIpcContract.CREDENTIAL_RETIRED)
        advanceUntilIdle()
        assertTrue(disk.isEmpty())
        assertFalse(controller.state.value.isSignedIn)
        controller.close()
    }

    @Test
    fun multipleGoogleAccountsConnectRedirectResumeLeaseUpgradeAndPerAccountDisconnectWork() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val serverAccounts = mutableListOf(
            """{"connected":true,"identity":{"email":"personal@gmail.com"},"grantedCapabilities":["google.gmail.mailbox","google.calendar.read"],"connectionId":"grant-1","linkedAt":"2026-12-01T00:00:00Z"}""",
            """{"connected":true,"identity":{"email":"work@company.com"},"grantedCapabilities":["google.gmail.manage","google.gmail.send","google.calendar.write"],"connectionId":"grant-2","linkedAt":"2026-12-02T00:00:00Z"}""",
            """{"connected":true,"identity":{"email":"work@company.com"},"grantedCapabilities":["google.gmail.manage"],"connectionId":"grant-2","linkedAt":"2026-12-02T00:00:00Z"}""",
            """{"connected":false,"identity":{"email":"revoked@gmail.com"},"grantedCapabilities":[],"connectionId":"grant-revoked"}""",
        )
        var requireMailLease = false
        var leaseUpgraded = false
        var capturedRedirectUrl: String? = null
        val bridge = FakeSettingsPlatformBridge().apply {
            signInHandler = { method, _ ->
                when (method) {
                    "status" -> """{"ok":true,"signedIn":true,"credentialId":"cred-multi","account":{"signedIn":true,"userId":"u1","organizationId":"o1","credentialId":"cred-multi"}}"""
                    "upgradeMailLease" -> {
                        requireMailLease = false
                        leaseUpgraded = true
                        """{"ok":true,"verdict":"signed-in-as"}"""
                    }
                    else -> """{"ok":true}"""
                }
            }
            cloudHandler = { method, path, _, _, body ->
                when (method to path) {
                    "GET" to "/api/v1/user" -> SettingsBrokerReply(
                        status = 200,
                        body = """{"data":{"id":"u1","email":"owner@alpha.test","name":"Owner"}}""",
                    )
                    "GET" to "/api/v1/eliza/google/accounts" -> if (requireMailLease) {
                        SettingsBrokerReply(status = 403, errorCode = "mail-lease-required", body = """{"error":"mail lease required"}""")
                    } else {
                        SettingsBrokerReply(status = 200, body = "[${serverAccounts.joinToString(",")}]")
                    }
                    "POST" to "/api/v1/eliza/google/connect/initiate" -> {
                        capturedRedirectUrl = SettingsJson.parseObject(body)?.str("redirectUrl")
                        SettingsBrokerReply(
                            status = 200,
                            body = """{"authUrl":"https://accounts.google.com/o/oauth2/v2/auth?client_id=alpha&state=s1"}""",
                        )
                    }
                    "POST" to "/api/v1/eliza/google/disconnect" -> {
                        val grantId = SettingsJson.parseObject(body)?.str("grantId")
                        serverAccounts.removeAll { it.contains(""""connectionId":"$grantId"""") }
                        SettingsBrokerReply(status = 200, body = """{"ok":true}""")
                    }
                    else -> SettingsBrokerReply(status = 200, body = "{}")
                }
            }
        }

        assertNull(AccountBillingController.parseGoogleAuthUrl("https://evil.example/o/oauth2/v2/auth"))
        assertNull(AccountBillingController.parseGoogleAuthUrl("https://user:pass@accounts.google.com/o/oauth2/v2/auth"))
        assertNull(AccountBillingController.parseGoogleAuthUrl("https://@accounts.google.com/o/oauth2/v2/auth"))
        assertNull(AccountBillingController.parseGoogleAuthUrl("https://accounts.google.com:8443/o/oauth2/v2/auth"))
        assertNull(AccountBillingController.parseGoogleAuthUrl("http://accounts.google.com/o/oauth2/v2/auth"))
        assertNotNull(AccountBillingController.parseGoogleAuthUrl("https://accounts.google.com/o/oauth2/v2/auth?state=1"))
        assertNotNull(AccountBillingController.parseGoogleAuthUrl("https://accounts.google.com:443/o/oauth2/v2/auth?state=1"))

        val controller = AccountBillingController(
            bridge = bridge,
            dispatcher = dispatcher,
            idempotencyKeyProvider = { "idem-google" },
            retryDelayMs = 0L,
        )
        controller.refresh()
        advanceUntilIdle()

        assertFalse(controller.state.value.googleAccountsKnown)
        assertFalse(controller.state.value.canConnectGoogle)
        assertTrue(controller.state.value.googleAccounts.isEmpty())
        serverAccounts.removeAt(2)
        controller.refresh(force = true)
        advanceUntilIdle()
        assertEquals(
            listOf("personal@gmail.com", "work@company.com"),
            controller.state.value.googleAccounts.map { it.email },
        )

        controller.connectGoogleAccount()
        advanceUntilIdle()
        val base = "https://cloud.alphaphone.dev/alphaphone/connect/return?state="
        val redirect = Regex(Regex.escape(base) + "[A-Za-z0-9_-]{43}")
        val initial = requireNotNull(capturedRedirectUrl)
        assertTrue(redirect.matches(initial))
        assertTrue(controller.state.value.awaitingGoogleReturn)

        fun capabilities(): List<String>? = SettingsJson.parseObject(
            bridge.recordedCloudCalls.last { it.second == AccountBillingController.PATH_GOOGLE_CONNECT_INITIATE }.third,
        )?.arr("capabilities")?.strings()
        assertEquals(AccountBillingController.DEFAULT_GOOGLE_CAPABILITIES, capabilities())
        assertFalse(capabilities().orEmpty().any { it.startsWith("google.drive.") })
        controller.connectGoogleAccount(GoogleDriveAccess.READ)
        advanceUntilIdle()
        assertEquals(initial, capturedRedirectUrl)
        controller.onActivityResumed()
        advanceUntilIdle()
        controller.connectGoogleAccount(GoogleDriveAccess.READ)
        advanceUntilIdle()
        assertEquals(listOf("google.basic_identity", "google.drive.read"), capabilities())
        val readReturn = requireNotNull(capturedRedirectUrl)
        assertTrue(redirect.matches(readReturn))
        assertFalse(readReturn == initial)
        controller.onActivityResumed()
        advanceUntilIdle()
        controller.connectGoogleAccount(GoogleDriveAccess.MANAGE)
        advanceUntilIdle()
        assertEquals(listOf("google.basic_identity", "google.drive.read", "google.drive.write"), capabilities())
        assertTrue(redirect.matches(requireNotNull(capturedRedirectUrl)))
        assertFalse(readReturn == capturedRedirectUrl)

        serverAccounts.add(
            """{"identity":{"email":"extra@domain.org"},"grantedCapabilities":["google.gmail.triage","google.calendar.write"],"id":"grant-3","linkedAt":"2026-12-08T00:00:00Z"}""",
        )
        controller.onActivityResumed()
        advanceUntilIdle()
        assertFalse(controller.state.value.awaitingGoogleReturn)
        assertEquals(
            listOf("personal@gmail.com", "work@company.com", "extra@domain.org"),
            controller.state.value.googleAccounts.map { it.email },
        )

        controller.disconnectGoogleAccount("grant-2")
        advanceUntilIdle()
        assertEquals(
            listOf("personal@gmail.com", "extra@domain.org"),
            controller.state.value.googleAccounts.map { it.email },
        )

        requireMailLease = true
        controller.refresh(force = true)
        advanceUntilIdle()
        assertTrue(controller.state.value.googleLeaseUpgradeNeeded)
        assertTrue(controller.state.value.googleAccounts.isEmpty())

        controller.upgradeGoogleMailLease()
        advanceUntilIdle()
        assertTrue(leaseUpgraded)
        assertFalse(controller.state.value.googleLeaseUpgradeNeeded)
        assertEquals(2, controller.state.value.googleAccounts.size)
        controller.close()
    }

    @Test
    fun signOutStopsAgentClearsSessionAndReLoginRehandshakesResidentAgent() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var signedIn = true
        var activeCred = "cred-a"
        var activeEmail = "first@alpha.test"
        var activeOwner = "owner-a"
        var meProbeCountAfterLogin = 0
        var signOutCallbackCount = 0
        val bridge = FakeSettingsPlatformBridge().apply {
            signInHandler = { method, args ->
                when (method) {
                    "status" -> if (signedIn) {
                        """{"ok":true,"signedIn":true,"credentialId":"$activeCred","account":{"signedIn":true,"userId":"$activeOwner","organizationId":"org-1","credentialId":"$activeCred"}}"""
                    } else {
                        """{"ok":true,"signedIn":false,"account":{"signedIn":false}}"""
                    }
                    "signOut" -> {
                        signedIn = false
                        activeCred = ""
                        """{"ok":true,"kind":"signedOut","signedIn":false}"""
                    }
                    "startEmail" -> """{"ok":true,"attempt":12}"""
                    "verify" -> {
                        assertEquals("654321", SettingsJson.parseObject(args)?.str("code"))
                        signedIn = true
                        activeCred = "cred-b"
                        activeEmail = "second@alpha.test"
                        activeOwner = "owner-b"
                        meProbeCountAfterLogin = 0
                        """{"ok":true,"verdict":"signed-in-as"}"""
                    }
                    else -> """{"ok":true}"""
                }
            }
            agentHandler = { method, path, _ ->
                if (method == "GET" && path == "/api/auth/me") {
                    if (!signedIn) {
                        SettingsBrokerReply(status = 0, errorCode = "disconnected", errorMessage = "stopped")
                    } else if (activeCred == "cred-b" && meProbeCountAfterLogin++ == 0) {
                        SettingsBrokerReply(status = 0, errorCode = "disconnected", errorMessage = "starting")
                    } else {
                        SettingsBrokerReply(
                            status = 200,
                            body = """{"identity":{"id":"$activeOwner"},"access":{"role":"OWNER","mode":"cloud"}}""",
                        )
                    }
                } else {
                    SettingsBrokerReply(status = 200, body = """{"ok":true}""")
                }
            }
            cloudHandler = { method, path, _, _, _ ->
                when (method to path) {
                    "GET" to "/api/v1/user" -> if (signedIn) {
                        SettingsBrokerReply(
                            status = 200,
                            body = """{"data":{"id":"$activeOwner","email":"$activeEmail","name":"User"}}""",
                        )
                    } else {
                        SettingsBrokerReply(status = 401, body = """{"error":"unauthenticated"}""")
                    }
                    "GET" to "/api/v1/eliza/google/accounts" -> if (activeCred == "cred-a") {
                        SettingsBrokerReply(
                            status = 200,
                            body = """[{"connected":true,"identity":{"email":"old@gmail.com"},"connectionId":"g-old","grantedCapabilities":["google.gmail.mailbox"]}]""",
                        )
                    } else {
                        SettingsBrokerReply(
                            status = 200,
                            body = """[{"connected":true,"identity":{"email":"new@gmail.com"},"connectionId":"g-new","grantedCapabilities":["google.gmail.mailbox"]}]""",
                        )
                    }
                    else -> SettingsBrokerReply(status = 200, body = "{}")
                }
            }
        }

        val controller = AccountBillingController(
            bridge = bridge,
            dispatcher = dispatcher,
            onSignOutCompleted = { signOutCallbackCount += 1 },
            retryDelayMs = 0L,
        )
        controller.start()
        advanceUntilIdle()
        assertEquals("owner-a", controller.state.value.residentOwner?.id)
        assertEquals(AgentRecoveryStatus.VERIFIED, controller.state.value.agentRecoveryStatus)
        assertEquals(listOf("old@gmail.com"), controller.state.value.googleAccounts.map { it.email })

        controller.updateAgentGoogleConsent(gmailChanges = true, calendarEdits = true)
        advanceUntilIdle()
        assertTrue(controller.state.value.agentGmailChangesAllowed)

        controller.signOut()
        advanceUntilIdle()
        assertFalse(controller.state.value.isSignedIn)
        assertNull(controller.state.value.profile)
        assertNull(controller.state.value.residentOwner)
        assertNull(controller.state.value.signIn.credentialId)
        assertTrue(controller.state.value.googleAccounts.isEmpty())
        assertFalse(controller.state.value.agentGmailChangesAllowed)
        assertFalse(controller.state.value.agentCalendarEditsAllowed)
        assertEquals(AgentRecoveryStatus.SIGNED_OUT, controller.state.value.agentRecoveryStatus)
        assertEquals(1, signOutCallbackCount)
        assertEquals(listOf("reviewSignOut:cred-a"), bridge.recordedLifecycleCalls)
        assertEquals(false to false, bridge.recordedConsentCalls.last())
        assertTrue(bridge.reconnectAgentCount >= 1)

        controller.openEmailSignInForm()
        controller.startEmailSignIn("second@alpha.test")
        advanceUntilIdle()
        controller.verifyEmailCode("654321")
        advanceUntilIdle()

        assertTrue(controller.state.value.isSignedIn)
        assertEquals("cred-b", controller.state.value.signIn.credentialId)
        assertEquals("second@alpha.test", controller.state.value.profile?.email)
        assertEquals("owner-b", controller.state.value.residentOwner?.id)
        assertEquals(AgentRecoveryStatus.VERIFIED, controller.state.value.agentRecoveryStatus)
        assertEquals(listOf("new@gmail.com"), controller.state.value.googleAccounts.map { it.email })
        assertEquals("ensureAccount:cred-b", bridge.recordedLifecycleCalls.last())
        assertEquals(
            "cred-b",
            bridge.recordedCloudCredPairs.last { !it.first.startsWith("/api/v1/eliza/google/") }.second,
        )
        val googleReads = bridge.recordedCloudCredPairs.filter { it.first.startsWith("/api/v1/eliza/google/") }
        assertEquals(listOf("cred-a", "cred-b"), googleReads.map { it.second }.distinct())
        assertEquals("cred-b", googleReads.last().second)
        controller.close()
    }

    @Test
    fun signOutRollbackNeverStartsAReplacementOwnersAgent() = runTest {
        for (replaceDuringStop in listOf(true, false)) {
            var user = "first"
            val bridge = FakeSettingsPlatformBridge().apply {
                signInHandler = { method, _ ->
                    when (method) {
                        "status" -> """{"signedIn":true,"credentialId":"cred-$user","account":{"signedIn":true,"userId":"$user","organizationId":"org","credentialId":"cred-$user"}}"""
                        "signOut" -> {
                            user = "second"
                            """{"ok":false,"error":"unavailable"}"""
                        }
                        else -> """{"ok":true}"""
                    }
                }
                lifecycleHandler = { command ->
                    if (command == "reviewSignOut:cred-first" && replaceDuringStop) user = "second"
                    SettingsBrokerReply(status = 200, body = """{"reviewed":true}""")
                }
                agentHandler = { _, _, _ ->
                    SettingsBrokerReply(status = 200, body = """{"identity":{"id":"$user"},"access":{"role":"OWNER","mode":"cloud"}}""")
                }
                cloudHandler = { _, _, _, _, _ -> SettingsBrokerReply(status = 200, body = """{"data":{"id":"$user"}}""") }
            }
            val controller = AccountBillingController(
                bridge = bridge, dispatcher = StandardTestDispatcher(testScheduler), retryDelayMs = 0L,
            )
            controller.start()
            advanceUntilIdle()
            assertEquals("cred-first", controller.state.value.signIn.credentialId)
            controller.signOut()
            advanceUntilIdle()
            assertEquals("second", user)
            assertEquals("cred-second", controller.state.value.signIn.credentialId)
            assertNull(controller.state.value.profile)
            assertNull(controller.state.value.residentOwner)
            assertEquals(AgentRecoveryStatus.NEEDS_RETRY, controller.state.value.agentRecoveryStatus)
            assertEquals(listOf("reviewSignOut:cred-first"), bridge.recordedLifecycleCalls)
            assertEquals(if (replaceDuringStop) 0 else 1, bridge.recordedSignInCalls.count { it.first == "signOut" })
            assertTrue(bridge.recordedConsentCalls.isEmpty())
            controller.close()
        }
    }

    @Test
    fun aSignedOutReceiptRetiresStaleBillingStatusUntilANewCredentialArrives() = runTest {
        for (answer in listOf("""{"account":{"signedIn":false}}""", """{"ok":true,"kind":"signedOut","signedIn":false}""")) {
            val bridge = populatedAccountBridge()
            val original = bridge.signInHandler
            val first = requireNotNull(original("status", "{}"))
            var status: String? = first
            val releaseStatus = CompletableDeferred<Unit>()
            var signedOut = false
            var completed = 0
            bridge.signInHandler = { method, args ->
                when (method) {
                    "status" -> {
                        if (signedOut) releaseStatus.await()
                        status
                    }
                    "signOut" -> {
                        signedOut = true
                        answer
                    }
                    else -> original(method, args)
                }
            }
            val controller = AccountBillingController(
                bridge = bridge, dispatcher = StandardTestDispatcher(testScheduler), retryDelayMs = 0L,
                onSignOutCompleted = { completed++ },
            )
            controller.start()
            advanceUntilIdle()
            assertTrue(controller.state.value.hasBillingCustomer)
            val reads = bridge.recordedCloudCalls.size
            controller.signOut()
            runCurrent()
            assertTrue(signedOut)
            assertFalse(controller.state.value.isSignedIn)
            assertNull(controller.state.value.profile)
            assertNull(controller.state.value.plan)
            releaseStatus.complete(Unit)
            advanceUntilIdle()
            assertEquals(1, completed)
            controller.enterBilling()
            controller.onActivityResumed()
            advanceUntilIdle()
            assertFalse(controller.state.value.isSignedIn)
            assertNull(controller.state.value.plan)
            assertEquals(reads, bridge.recordedCloudCalls.size)
            status = null
            controller.refresh(force = true)
            advanceUntilIdle()
            assertFalse(controller.state.value.isSignedIn)
            assertEquals(reads, bridge.recordedCloudCalls.size)
            status = first.replace("cred-1", "cred-2")
            bridge.emitPlatformEvent("signInSettled", """{"verdict":"signed-in-as","credentialId":"cred-2"}""")
            advanceUntilIdle()
            assertEquals("cred-2", controller.state.value.signIn.credentialId)
            assertTrue(controller.state.value.hasBillingCustomer)
            assertEquals(listOf("reviewSignOut:cred-1", "ensureAccount:cred-2"), bridge.recordedLifecycleCalls)
            assertEquals(1, completed)
            controller.close()
        }
    }

    @Test
    fun successfulSignOutCannotClearAReplacementOwnerOrResetDeviceSetup() = runTest {
        for (replaceDuringConsent in listOf(false, true)) {
            var user = "first"
            var completed = 0
            val answer = CompletableDeferred<Unit>()
            val bridge = FakeSettingsPlatformBridge().apply {
                signInHandler = { method, _ ->
                    when (method) {
                        "status" -> if (user.isEmpty()) """{"signedIn":false}""" else
                            """{"signedIn":true,"credentialId":"cred-$user","account":{"signedIn":true,"userId":"$user","organizationId":"org","credentialId":"cred-$user"}}"""
                        "signOut" -> {
                            answer.await()
                            if (replaceDuringConsent) user = ""
                            """{"ok":true,"kind":"signedOut","signedIn":false}"""
                        }
                        else -> """{"ok":true}"""
                    }
                }
                onConsentSaved = { if (replaceDuringConsent) user = "second" }
                agentHandler = { _, _, _ ->
                    SettingsBrokerReply(status = 200, body = """{"identity":{"id":"$user"},"access":{"role":"OWNER","mode":"cloud"}}""")
                }
                cloudHandler = { _, _, _, _, _ -> SettingsBrokerReply(status = 200, body = """{"data":{"id":"$user"}}""") }
            }
            val controller = AccountBillingController(
                bridge = bridge, dispatcher = StandardTestDispatcher(testScheduler), retryDelayMs = 0L,
                onSignOutCompleted = { completed++ },
            )
            controller.start()
            advanceUntilIdle()
            controller.signOut()
            runCurrent()
            assertEquals(1, bridge.recordedSignInCalls.count { it.first == "signOut" })
            if (!replaceDuringConsent) {
                user = "second"
                bridge.emitPlatformEvent("signInSettled", """{"verdict":"signed-in-as","credentialId":"cred-second"}""")
                advanceUntilIdle()
                assertEquals("cred-second", controller.state.value.signIn.credentialId)
            }
            answer.complete(Unit)
            advanceUntilIdle()
            assertEquals("cred-second", controller.state.value.signIn.credentialId)
            assertEquals("second", controller.state.value.residentOwner?.id)
            assertEquals(if (replaceDuringConsent) listOf("cred-first") else emptyList(), bridge.scopedConsents.map { it.first })
            assertEquals(0, completed)
            controller.close()
        }
    }

    @Test
    fun failedSignOutReleasesHeldAgentAndSignInSettledRecoversNewSession() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var signOutShouldFail = true
        var activeCred = "cred-1"
        var activeOwner = "owner-1"
        var agentOffline = false
        val bridge = FakeSettingsPlatformBridge().apply {
            signInHandler = { method, _ ->
                when (method) {
                    "status" -> """{"ok":true,"signedIn":true,"credentialId":"$activeCred","account":{"signedIn":true,"userId":"$activeOwner","organizationId":"org-1","credentialId":"$activeCred"}}"""
                    "signOut" -> if (signOutShouldFail) {
                        """{"ok":false,"error":"unavailable","message":"Network unavailable"}"""
                    } else {
                        """{"ok":true,"kind":"signedOut","signedIn":false}"""
                    }
                    else -> """{"ok":true}"""
                }
            }
            agentHandler = { method, path, _ ->
                if (agentOffline) {
                    SettingsBrokerReply(status = 0, errorCode = "disconnected", errorMessage = "offline")
                } else if (method == "GET" && path == "/api/auth/me") {
                    SettingsBrokerReply(
                        status = 200,
                        body = """{"identity":{"id":"$activeOwner"},"access":{"role":"OWNER","mode":"cloud"}}""",
                    )
                } else {
                    SettingsBrokerReply(status = 200, body = "{}")
                }
            }
            agentStatusHandler = { if (agentOffline) null else """{"state":"running"}""" }
            cloudHandler = { method, path, _, _, _ ->
                if (method == "GET" && path == "/api/v1/user") {
                    SettingsBrokerReply(status = 200, body = """{"data":{"id":"$activeOwner","email":"$activeOwner@alpha.test","name":"Owner"}}""")
                } else {
                    SettingsBrokerReply(status = 200, body = "{}")
                }
            }
        }

        val controller = AccountBillingController(
            bridge = bridge,
            dispatcher = dispatcher,
            retryDelayMs = 0L,
        )
        controller.start()
        advanceUntilIdle()

        controller.signOut()
        advanceUntilIdle()
        assertTrue(controller.state.value.isSignedIn)
        assertEquals(listOf("reviewSignOut:cred-1"), bridge.recordedLifecycleCalls)
        assertTrue(bridge.recordedConsentCalls.isEmpty())
        assertEquals("Sign-out could not be completed.", controller.state.value.errorMessage)

        assertFalse(AccountBillingController.isSignOutConfirmed(SettingsJson.parseObject("{}")))
        assertFalse(AccountBillingController.isSignOutConfirmed(SettingsJson.parseObject("""{"ok":true}""")))
        assertFalse(AccountBillingController.isSignOutConfirmed(SettingsJson.parseObject("""{"ok":false}""")))
        assertTrue(AccountBillingController.isSignOutConfirmed(SettingsJson.parseObject("""{"account":{"signedIn":false}}""")))
        assertNull(AccountBillingController.parseResidentOwner("""{"identity":{"id":"someone"}}"""))
        assertNull(AccountBillingController.parseResidentOwner("""{"identity":{"id":"someone"},"access":{"role":"GUEST","mode":"local"}}"""))
        assertFalse(AccountBillingController.isSignOutConfirmed(SettingsJson.parseObject("""{"ok":true,"kind":"signedIn"}""")))
        assertTrue(AccountBillingController.isSignOutConfirmed(SettingsJson.parseObject("""{"ok":true,"kind":"signedOut","signedIn":false}""")))

        val reviewed = controller.state.value.signIn
        val oldLifecycle = bridge.lifecycleHandler
        bridge.lifecycleHandler = { SettingsBrokerReply(status = 200, body = """{"state":"running"}""") }
        controller.signOut()
        advanceUntilIdle()
        assertTrue(controller.state.value.isSignedIn)
        assertEquals(1, bridge.recordedSignInCalls.count { it.first == "signOut" })
        bridge.lifecycleHandler = oldLifecycle
        activeCred = "cred-2"
        activeOwner = "owner-2"
        bridge.emitPlatformEvent("signInSettled", """{"verdict":"signed-in-as","credentialId":"cred-2"}""")
        advanceUntilIdle()
        assertEquals("cred-2", controller.state.value.signIn.credentialId)
        controller.signOut(reviewed)
        advanceUntilIdle()
        assertEquals(1, bridge.recordedSignInCalls.count { it.first == "signOut" })
        assertEquals("owner-2", controller.state.value.residentOwner?.id)
        assertEquals(AgentRecoveryStatus.VERIFIED, controller.state.value.agentRecoveryStatus)
        assertEquals("ensureAccount:cred-2", bridge.recordedLifecycleCalls.last())

        agentOffline = true
        bridge.residentSession.value = null
        controller.reconnectResidentAgent()
        advanceUntilIdle()
        assertEquals(AgentRecoveryStatus.NEEDS_RETRY, controller.state.value.agentRecoveryStatus)
        assertNotNull(controller.state.value.errorMessage)

        agentOffline = false
        bridge.residentSession.value = bridge.session(2)
        advanceUntilIdle()
        assertEquals(AgentRecoveryStatus.VERIFIED, controller.state.value.agentRecoveryStatus)
        assertNull(controller.state.value.errorMessage)
        controller.reconnectResidentAgent()
        advanceUntilIdle()
        assertEquals(AgentRecoveryStatus.VERIFIED, controller.state.value.agentRecoveryStatus)
        assertEquals("owner-2", controller.state.value.residentOwner?.id)
        controller.close()
    }

    // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
    @Test
    fun parkedTaskClearsCloudDetailsOnSignOutBeforeOrAfterResidentLoss() = runTest {
        for (signOutFirst in listOf(true, false)) {
            val bridge = populatedAccountBridge()
            val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
            controller.start()
            controller.enterBilling()
            advanceUntilIdle()
            controller.updateAgentGoogleConsent(true, true, true)
            advanceUntilIdle()
            val loaded = controller.state.value
            assertTrue(loaded.hubSummaryLine.contains("owner@alpha.test"))
            assertTrue(loaded.agentDriveChangesAllowed)
            assertNotNull(loaded.statusMessage)
            assertNotNull(loaded.referral)
            val calls = bridge.recordedCloudCalls.size

            val signedOut = """{"account":{"signedIn":false}}"""
            if (signOutFirst) bridge.signInHandler = { _, _ -> signedOut }
            bridge.residentSession.value = null
            advanceUntilIdle()
            if (!signOutFirst) {
                assertTrue(controller.state.value.isSignedIn)
                assertFalse(controller.state.value.agentConnected)
                bridge.signInHandler = { _, _ -> signedOut }
                controller.onActivityResumed()
                advanceUntilIdle()
            }

            val cleared = controller.state.value
            assertFalse(cleared.isSignedIn)
            assertEquals("Sign in", cleared.hubStatusPill)
            assertFalse(cleared.hubSummaryLine.contains("owner@alpha.test"))
            assertNull(cleared.signIn.credentialId)
            assertNull(cleared.residentOwner)
            assertEquals(AgentRecoveryStatus.SIGNED_OUT, cleared.agentRecoveryStatus)
            assertNull(cleared.plan)
            assertNull(cleared.referral)
            assertTrue(cleared.invoices.isEmpty() && cleared.offers.isEmpty() && cleared.googleAccounts.isEmpty())
            assertFalse(cleared.agentGmailChangesAllowed || cleared.agentCalendarEditsAllowed || cleared.agentDriveChangesAllowed)
            assertNull(cleared.statusMessage)
            assertEquals(calls, bridge.recordedCloudCalls.size)
            assertTrue(bridge.recordedLifecycleCalls.isEmpty())
            controller.close()
        }
    }

    // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
    @Test
    fun idleReplacementWithoutSignInEventRefreshesTheAccountAndResidentTogether() = runTest {
        val bridge = populatedAccountBridge()
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
        controller.start()
        advanceUntilIdle()
        assertEquals("owner@alpha.test", controller.state.value.profile?.email)

        bridge.signInHandler = { _, _ -> """{"account":{"signedIn":true,"credentialId":"next"}}""" }
        bridge.agentHandler = { _, _, _ ->
            SettingsBrokerReply(status = 200, body = """{"identity":{"id":"next"},"access":{"role":"OWNER","mode":"cloud"}}""")
        }
        bridge.cloudHandler = { _, route, _, _, _ ->
            if (route == AccountBillingController.PATH_USER) {
                SettingsBrokerReply(status = 200, body = """{"data":{"id":"next","email":"next@alpha.test"}}""")
            } else SettingsBrokerReply(status = 404)
        }
        bridge.residentSession.value = bridge.session(2)
        advanceUntilIdle()
        val current = controller.state.value
        assertEquals("next", current.signIn.credentialId)
        assertEquals("next", current.residentOwner?.id)
        assertEquals("next@alpha.test", current.profile?.email)
        assertNull(current.plan)
        assertTrue(current.googleAccounts.isEmpty())
        assertEquals(listOf("ensureAccount:next"), bridge.recordedLifecycleCalls)
        controller.close()
    }

    // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
    @Test
    fun ordinaryResumeDoesNotReloadAnUnchangedOrUnreadableAccountOrOverlapRefresh() = runTest {
        val bridge = populatedAccountBridge()
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
        controller.start()
        advanceUntilIdle()
        val loaded = controller.state.value
        val cloudCalls = bridge.recordedCloudCalls.size
        val status = bridge.signInHandler
        controller.onActivityResumed()
        advanceUntilIdle()
        val unreadable = listOf(
            null, "broken", "{}", """{"ok":false,"signedIn":false}""",
            """{"error":"unavailable"}""", """{"signedIn":true}""",
        )
        for (reply in unreadable) {
            bridge.signInHandler = { _, _ -> reply }
            controller.onActivityResumed()
            advanceUntilIdle()
            assertEquals(loaded, controller.state.value)
        }
        assertEquals(cloudCalls, bridge.recordedCloudCalls.size)
        assertTrue(bridge.recordedLifecycleCalls.isEmpty())

        val stale = CompletableDeferred<String>()
        bridge.signInHandler = { _, _ -> stale.await() }
        controller.onActivityResumed()
        runCurrent()
        val reads = bridge.recordedSignInCalls.size
        val releaseRefresh = CompletableDeferred<Unit>()
        bridge.signInHandler = { method, args ->
            releaseRefresh.await()
            status(method, args)
        }
        controller.refresh()
        runCurrent()
        controller.onActivityResumed()
        runCurrent()
        assertEquals(reads + 1, bridge.recordedSignInCalls.size)
        releaseRefresh.complete(Unit)
        advanceUntilIdle()
        stale.complete("""{"signedIn":false}""")
        advanceUntilIdle()
        assertEquals(loaded, controller.state.value)
        controller.close()
    }

    // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
    @Test
    fun replaceSessionDuringProbeAndBillingThenDisconnectWhileVerified() = runTest {
        val bridge = FakeSettingsPlatformBridge()
        bridge.signInHandler = { _, _ -> """{"signedIn":true,"credentialId":"cred"}""" }
        val stale = """{"identity":{"id":"stale"},"access":{"role":"OWNER","mode":"cloud"}}"""
        val fresh = stale.replace("stale", "fresh")
        var first = true
        bridge.agentHandler = { _, path, _ ->
            assertEquals("/api/auth/me", path)
            if (first) {
                first = false
                bridge.residentSession.value = bridge.session(2)
                SettingsBrokerReply(status = 403)
            } else SettingsBrokerReply(status = 200, body = fresh)
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
        controller.start()
        advanceUntilIdle()
        assertEquals("fresh", controller.state.value.residentOwner?.id)
        var replace = true
        bridge.agentHandler = { _, _, _ -> SettingsBrokerReply(status = 200, body = if (replace) stale else fresh) }
        bridge.cloudHandler = { _, _, _, _, _ ->
            if (replace) {
                replace = false
                bridge.residentSession.value = bridge.session(2)
            }
            SettingsBrokerReply(status = 200, body = "{}")
        }
        controller.refresh()
        advanceUntilIdle()
        assertEquals("fresh", controller.state.value.residentOwner?.id)
        assertEquals(AgentRecoveryStatus.VERIFIED, controller.state.value.agentRecoveryStatus)
        bridge.residentSession.value = null
        advanceUntilIdle()
        assertNull(controller.state.value.residentOwner)
        assertFalse(controller.state.value.agentConnected)
        assertEquals(AgentRecoveryStatus.NEEDS_RETRY, controller.state.value.agentRecoveryStatus)
        bridge.residentSession.value = bridge.session(3)
        advanceUntilIdle()
        assertEquals("fresh", controller.state.value.residentOwner?.id)
        controller.close()
    }

    // spec/app/account/records.md, "Story: Restart after a failure that kept records"
    @Test
    fun reviewKeptRecordsRequiresTheCurrentAccountScreenAndNeverStartsTheServiceDirectly() = runTest {
        val bridge = FakeSettingsPlatformBridge()
        var credential = "first"
        var ticket = AlphaIpcContract.RECORDS_REVIEW_PREFIX + "one"
        bridge.signInHandler = { _, _ -> """{"signedIn":true,"credentialId":"$credential"}""" }
        bridge.residentSession.value = null
        bridge.agentStatusHandler = { """{"state":"failed","failure":"storage","epoch":7,"agentStartReview":"$ticket"}""" }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
        controller.start()
        advanceUntilIdle()
        val shown = controller.state.value
        assertEquals("Review kept records", shown.agentStartReview?.label)
        val opened = mutableListOf<String>()
        var visible = true
        controller.reviewRecords(shown, { visible }) { opened += it }
        visible = false
        advanceUntilIdle()
        assertTrue(opened.isEmpty())
        controller.startResidentAgent(shown) { true }
        advanceUntilIdle()
        assertTrue(bridge.recordedLifecycleCalls.all { it.startsWith("ensureAccount:") })
        controller.reviewRecords(shown, { true }) { opened += it }
        advanceUntilIdle()
        assertEquals(listOf(ticket), opened)
        credential = "next"
        controller.reviewRecords(shown, { true }) { opened += it }
        advanceUntilIdle()
        ticket = AlphaIpcContract.RECORDS_RESTART_REQUIRED
        controller.reviewRecords(controller.state.value, { true }) { opened += it }
        advanceUntilIdle()
        val unknown = controller.state.value
        assertTrue(unknown.agentStartReview?.restartRequired == true)
        controller.reviewRecords(unknown, { true }) { opened += it }
        controller.startResidentAgent(unknown) { true }
        advanceUntilIdle()
        assertEquals(1, opened.size)
        assertTrue(bridge.recordedLifecycleCalls.all { it.startsWith("ensureAccount:") })
        controller.close()
    }

    // spec/app/account/index.md, "Only the owner can start the agent from Account when a retry needs their decision"
    @Test
    fun ownerStartRequiresTheCurrentAccountScreenAndCredential() = runTest {
        val bridge = FakeSettingsPlatformBridge()
        var credential = "first"
        bridge.signInHandler = { _, _ -> """{"signedIn":true,"credentialId":"$credential"}""" }
        bridge.residentSession.value = null
        bridge.agentStatusHandler = { """{"state":"stopped","agentStartReview":"ticket-$credential"}""" }
        bridge.agentHandler = { _, _, _ ->
            SettingsBrokerReply(status = 200, body = """{"identity":{"id":"owner"},"access":{"role":"OWNER","mode":"cloud"}}""")
        }
        bridge.lifecycleHandler = { command ->
            if (command.startsWith("startAccount:")) {
                bridge.residentSession.value = bridge.session(3)
                SettingsBrokerReply(status = 200, body = """{"requested":true}""")
            } else {
                check(command.startsWith("ensureAccount:"))
                SettingsBrokerReply(status = 200, body = "{}")
            }
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
        controller.start()
        advanceUntilIdle()
        controller.refresh(force = true, triggerAgentRehandshake = true)
        advanceUntilIdle()
        controller.reconnectResidentAgent()
        advanceUntilIdle()
        val first = controller.state.value
        assertEquals("ticket-first", first.agentStartReview?.ticket)
        assertTrue(bridge.recordedLifecycleCalls.isNotEmpty())
        assertTrue(bridge.recordedLifecycleCalls.all { it == "ensureAccount:first" })
        var showing = true
        controller.startResidentAgent(first) { showing }
        showing = false
        advanceUntilIdle()
        credential = "next"
        controller.startResidentAgent(first) { true }
        advanceUntilIdle()
        val next = controller.state.value
        assertEquals("ticket-next", next.agentStartReview?.ticket)
        controller.startResidentAgent(first) { true }
        controller.startResidentAgent(next) { true }
        advanceUntilIdle()
        assertEquals(listOf("startAccount:ticket-next:next"), bridge.recordedLifecycleCalls.filter { it.startsWith("startAccount:") })
        assertNull(controller.state.value.agentStartReview)
        assertTrue(controller.state.value.agentConnected)
        controller.close()
    }

    // spec/app/account/index.md, "Only the owner can start the agent from Account when a retry needs their decision"
    @Test
    fun exhaustedSignedOutLaunchOffersStartEvenWithoutAnInterveningSession() = runTest {
        val bridge = FakeSettingsPlatformBridge()
        bridge.signInHandler = { _, _ -> """{"signedIn":false}""" }
        bridge.residentSession.value = null
        bridge.agentStatusHandler = { null }
        bridge.lifecycleHandler = {
            bridge.agentStartReview.value = null
            SettingsBrokerReply(status = 200, body = """{"requested":true}""")
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
        controller.start()
        advanceUntilIdle()
        assertNull(controller.state.value.agentStartReview)
        bridge.agentStartReview.value = "exhausted"
        advanceUntilIdle()
        val first = controller.state.value
        assertNotNull(first.agentStartReview)
        assertFalse(first.toString().contains("exhausted"))
        var showing = true
        bridge.beforeLifecycle = { showing = false }
        controller.startResidentAgent(first) { showing }
        advanceUntilIdle()
        assertTrue(bridge.recordedLifecycleCalls.isEmpty())
        bridge.beforeLifecycle = {}
        controller.startResidentAgent(controller.state.value) { true }
        advanceUntilIdle()
        assertNull(controller.state.value.agentStartReview)
        bridge.agentStartReview.value = "again"
        advanceUntilIdle()
        assertEquals("again", controller.state.value.agentStartReview?.ticket)
        controller.startResidentAgent(first) { true }
        assertEquals(listOf("startAccount:exhausted:"), bridge.recordedLifecycleCalls)
        bridge.residentSession.value = bridge.session(5)
        advanceUntilIdle()
        assertNull(controller.state.value.agentStartReview)
        assertFalse(controller.state.value.isSignedIn)
        controller.close()
    }

    // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
    @Test
    fun delayedAccountAndReconnectResponsesCannotRestoreAnOldOwner() = runTest {
        val bridge = FakeSettingsPlatformBridge()
        var id = "before"
        bridge.signInHandler = { _, _ -> """{"signedIn":true,"credentialId":"$id"}""" }
        var replacing = false
        bridge.agentHandler = { _, _, _ ->
            val owner = id
            if (replacing) {
                id = "third"
                replacing = false
                bridge.residentSession.value = bridge.session(3)
            }
            SettingsBrokerReply(status = 200, body = """{"identity":{"id":"$owner"},"access":{"role":"OWNER","mode":"cloud"}}""")
        }
        bridge.cloudHandler = { _, _, _, _, _ ->
            val old = id == "before"
            if (old) {
                id = "after"
                bridge.residentSession.value = bridge.session(2)
            }
            SettingsBrokerReply(status = 200, body = if (old) """{"data":{"id":"stale","email":"stale@alpha.test"}}""" else "{}")
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
        controller.start()
        advanceUntilIdle()
        assertEquals("after", controller.state.value.signIn.credentialId)
        assertEquals("after", controller.state.value.residentOwner?.id)
        assertNull(controller.state.value.profile?.email)
        replacing = true
        controller.reconnectResidentAgent()
        advanceUntilIdle()
        assertEquals("third", controller.state.value.signIn.credentialId)
        assertEquals("third", controller.state.value.residentOwner?.id)
        assertNull(controller.state.value.statusMessage)
        controller.close()
    }

    @Test
    fun stoppedDaemonWithBoundCoreBinderReportsNeedsRetryAndOpenSignInRefreshesOnResume() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var signedIn = false
        var daemonRunning = false
        val bridge = FakeSettingsPlatformBridge().apply {
            residentSession.value = null
            signInHandler = { method, _ ->
                when (method) {
                    "status" -> if (signedIn) {
                        """{"ok":true,"signedIn":true,"credentialId":"cred-resumed","account":{"signedIn":true,"userId":"u-resumed","organizationId":"org-1","credentialId":"cred-resumed"}}"""
                    } else {
                        """{"ok":true,"signedIn":false,"account":{"signedIn":false}}"""
                    }
                    "startGoogle" -> """{"ok":true,"attempt":1}"""
                    else -> """{"ok":true}"""
                }
            }
            agentHandler = { method, path, _ ->
                if (!daemonRunning) {
                    SettingsBrokerReply(status = 0, errorCode = "NotReady", errorMessage = "NotReady")
                } else if (method == "GET" && path == "/api/auth/me") {
                    SettingsBrokerReply(
                        status = 200,
                        body = """{"identity":{"id":"owner-resumed"},"access":{"role":"OWNER","mode":"cloud"}}""",
                    )
                } else {
                    SettingsBrokerReply(status = 200, body = """{"ok":true}""")
                }
            }
            agentStatusHandler = {
                if (daemonRunning) """{"available":true,"state":"running"}""" else """{"available":true,"state":"stopped"}"""
            }
            cloudHandler = { method, path, _, _, _ ->
                if (signedIn && method == "GET" && path == "/api/v1/user") {
                    SettingsBrokerReply(status = 200, body = """{"data":{"id":"u-resumed","email":"resumed@alpha.test","name":"Resumed"}}""")
                } else {
                    SettingsBrokerReply(status = 200, body = "{}")
                }
            }
        }

        val controller = AccountBillingController(
            bridge = bridge,
            dispatcher = dispatcher,
            retryDelayMs = 0L,
        )
        controller.start()
        advanceUntilIdle()
        assertFalse(controller.state.value.isSignedIn)

        controller.openSignIn()
        advanceUntilIdle()
        assertTrue(controller.state.value.awaitingSignInReturn)
        assertTrue(bridge.recordedSignInCalls.any { it.first == "startGoogle" })
        assertTrue(bridge.recordedSignInCalls.none { it.first == "openSignIn" })

        signedIn = true
        daemonRunning = false
        controller.onActivityResumed()
        advanceUntilIdle()

        assertFalse(controller.state.value.awaitingSignInReturn)
        assertTrue(controller.state.value.isSignedIn)
        assertFalse(controller.state.value.agentConnected)
        assertEquals(AgentRecoveryStatus.NEEDS_RETRY, controller.state.value.agentRecoveryStatus)
        assertEquals("ensureAccount:cred-resumed", bridge.recordedLifecycleCalls.last())

        val existingHandler = bridge.agentHandler
        bridge.agentHandler = { _, _, _ -> SettingsBrokerReply(status = 403, errorCode = ai.alphacompute.ipc.AlphaIpcContract.FAIL_ROUTE_REFUSED) }
        bridge.agentStatusHandler = { """{"state":"running","epoch":12}""" }
        controller.refresh(force = true)
        advanceUntilIdle()
        assertFalse(controller.state.value.agentConnected)
        assertEquals(AgentRecoveryStatus.NEEDS_RETRY, controller.state.value.agentRecoveryStatus)
        bridge.residentSession.value = bridge.session(12)
        bridge.agentHandler = { _, path, _ ->
            if (path == "/api/status") SettingsBrokerReply(status = 200)
            else SettingsBrokerReply(status = 403)
        }
        controller.refresh(force = true)
        advanceUntilIdle()
        assertTrue(controller.state.value.agentConnected)
        assertNull(controller.state.value.residentOwner)
        assertEquals(AgentRecoveryStatus.CONNECTED_UNVERIFIED, controller.state.value.agentRecoveryStatus)

        bridge.agentHandler = existingHandler
        daemonRunning = true
        controller.reconnectResidentAgent()
        advanceUntilIdle()
        assertTrue(controller.state.value.agentConnected)
        assertEquals(AgentRecoveryStatus.VERIFIED, controller.state.value.agentRecoveryStatus)
        assertEquals("owner-resumed", controller.state.value.residentOwner?.id)
        controller.close()
    }

    // spec/app/account/change.md, "Story: Change or cancel my plan"; spec/app/account/change.md, "Story: Keep plan changes to their sign-in"
    @Test
    fun switchReviewsAreSingleUseAndBoundToTheOfferOwnerAndRevision() = runTest {
        for (upgrade in listOf(true, false)) {
            val source = if (upgrade) "plus_monthly" else "pro_monthly"
            val target = if (upgrade) "pro_monthly" else "plus_monthly"
            val kind = if (upgrade) "upgrade" else "downgrade"
            val path = "/api/v1/subscriptions/$kind"
            val price = if (upgrade) 6000 else 2000
            val due = if (upgrade) 375 else 0
            val effective = if (upgrade) 1000 else 5000
            val validPlan = """{"data":{"account":{"status":"active"},"plan":{"key":"$source","source":"subscription"},"subscription":{"id":"sub-1","planKey":"$source","status":"active","periodEnd":5000,"revision":3,"cancelAtPeriodEnd":false,"control":{"eligible":true,"action":"cancel","expectedSubscriptionRevision":3}}}}"""
            val validQuote = """{"quoteId":"q1","review":{"kind":"${kind}_estimate","targetPlanKey":"$target","dueNow":{"amountDueCents":$due},"recurringEstimate":{"amountDueCents":$price},"effectiveAt":$effective,"expiresAt":2000}}"""
            val cmd = "cmd_416c8219b65f76fe23792a2d5cba5832"
            val validReceipt = """{"commandId":"$cmd","kind":"$kind","subscriptionId":"sub-1","expectedRevision":3,"resultRevision":4,"createdAt":1000,"status":"succeeded"}"""
            val bridge = populatedAccountBridge()
            val original = bridge.cloudHandler
            var now = 1000L
            var plan = validPlan
            var catalog = availablePlans
            var quote = validQuote
            var receipt = validReceipt
            var reviews = 0
            var confirmations = 0
            var replaceOwner = false
            val invoice = "https://invoice.stripe.com/i/payment"
            var paymentUrl = "https://billing.stripe.com/not-invoice"
            bridge.cloudHandler = { method, route, query, headers, body ->
                when (route) {
                    AccountBillingController.PATH_BILLING_LIMITS -> SettingsBrokerReply(status = 200, body = plan)
                    AccountBillingController.PATH_SUBSCRIPTION_PLANS -> {
                        if (replaceOwner) bridge.signInHandler = { _, _ -> """{"account":{"signedIn":true,"credentialId":"replacement"}}""" }
                        SettingsBrokerReply(status = 200, body = catalog)
                    }
                    "$path/review" -> {
                        reviews++
                        assertEquals("POST", method)
                        val request = requireNotNull(SettingsJson.parseObject(body))
                        assertEquals(target, request.str("targetPlanKey"))
                        assertEquals("sub-1", request.str("subscriptionId"))
                        assertEquals(3, request.int("expectedSubscriptionRevision"))
                        SettingsBrokerReply(status = 200, body = quote)
                    }
                    "$path/confirm" -> {
                        confirmations++
                        assertEquals("POST", method)
                        val request = requireNotNull(SettingsJson.parseObject(body))
                        assertEquals("q1", request.str("quoteId"))
                        assertEquals("idem-1", request.str("idempotencyKey"))
                        assertEquals(3, request.int("expectedSubscriptionRevision"))
                        SettingsBrokerReply(status = 200, body = receipt)
                    }
                    "$path/$cmd/payment" -> SettingsBrokerReply(status = 200, body = """{"url":"$paymentUrl"}""")
                    else -> original(method, route, query, headers, body)
                }
            }
            val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler),
                idempotencyKeyProvider = { "idem-1" }, clockMs = { now })
            controller.start()
            advanceUntilIdle()
            controller.chooseBillingPlan(source)
            advanceUntilIdle()
            for (invalid in listOf(
                validPlan.replace("active", "dunning"), validPlan.replace("true", "false"),
                validPlan.replace("\"revision\":3", "\"revision\":4"),
                validPlan.replace("\"cancelAtPeriodEnd\":false", "\"cancelAtPeriodEnd\":true"),
                validPlan.replace("\"revision\":3", "\"revision\":3,\"pendingPlanKey\":\"plus_monthly\""),
            )) {
                plan = invalid
                controller.refresh()
                advanceUntilIdle()
                controller.chooseBillingPlan(target)
                advanceUntilIdle()
                assertNull(controller.state.value.planSwitch)
            }
            assertEquals(0, reviews)
            plan = validPlan
            controller.refresh()
            advanceUntilIdle()
            for (invalid in listOf(
                validQuote.replace("q1", ""), validQuote.replace(target, source),
                validQuote.replace("${kind}_estimate", "other"), validQuote.replace("\"expiresAt\":2000", "\"expiresAt\":1000"),
                validQuote.replace("\"amountDueCents\":$price", "\"amountDueCents\":99"),
                validQuote.replace("\"amountDueCents\":$due", "\"amountDueCents\":${if (upgrade) -1 else 1}"),
                validQuote.replace("\"effectiveAt\":$effective", "\"effectiveAt\":2000"),
            )) {
                quote = invalid
                controller.chooseBillingPlan(target)
                advanceUntilIdle()
                assertNull(controller.state.value.planSwitch)
            }
            quote = validQuote
            fun review(): PlanSwitchReview {
                controller.chooseBillingPlan(target)
                advanceUntilIdle()
                return requireNotNull(controller.state.value.planSwitch)
            }
            val skipped = review()
            controller.decidePlanSwitch(skipped, false)
            val expired = review()
            controller.decidePlanSwitch(skipped, true)
            now = 2000L
            controller.decidePlanSwitch(expired, true)
            advanceUntilIdle()
            now = 1000L
            val left = review()
            controller.leaveBilling()
            controller.decidePlanSwitch(left, true)
            val changed = review()
            catalog = availablePlans.replace("\"amountCents\":$price", "\"amountCents\":99")
            controller.decidePlanSwitch(changed, true)
            advanceUntilIdle()
            assertEquals(0, confirmations)
            catalog = availablePlans
            controller.refresh()
            advanceUntilIdle()
            val agreed = review()
            assertEquals(price, agreed.offer.amountCents)
            assertEquals(due, agreed.dueNowCents)
            assertEquals(effective.toLong(), agreed.effectiveAt)
            controller.decidePlanSwitch(agreed, true)
            controller.decidePlanSwitch(agreed, true)
            advanceUntilIdle()
            assertEquals(1, confirmations)
            assertEquals(if (upgrade) "Your plan was upgraded." else "Your plan will change at renewal.", controller.state.value.statusMessage)
            if (upgrade) {
                receipt = validReceipt.replace("succeeded", "awaiting_payment").replace("\"resultRevision\":4", "\"resultRevision\":null")
                controller.decidePlanSwitch(review(), true)
                advanceUntilIdle()
                assertTrue(bridge.openedUrls.isEmpty())
                paymentUrl = invoice
                controller.decidePlanSwitch(review(), true)
                advanceUntilIdle()
                assertEquals(listOf(invoice), bridge.openedUrls)
                assertTrue(controller.state.value.awaitingBillingPageReturn)
                controller.onActivityResumed()
                advanceUntilIdle()
                assertFalse(controller.state.value.awaitingBillingPageReturn)
            }
            val last = review()
            val sent = confirmations
            replaceOwner = true
            controller.decidePlanSwitch(last, true)
            advanceUntilIdle()
            assertEquals(sent, confirmations)
            assertEquals("replacement", controller.state.value.signIn.credentialId)
            assertNull(controller.state.value.planSwitch)
            assertTrue(bridge.recordedCloudCredPairs.filter { it.first.startsWith(path) }.all { it.second == "cred-1" })
            assertTrue(bridge.recordedCloudCalls.none { it.second.startsWith(AccountBillingController.PATH_SUBSCRIPTION_CHECKOUT) })
            controller.close()
        }
    }

    // spec/app/account/change.md, "Cancelling is reviewed with the date the plan stays until, and a plan set to end can be kept"
    @Test
    fun aPreviousCancellationCannotAcceptOrDismissTheNextQuestion() {
        val review = CancellationReview()
        review.enter()
        review.ask()
        val first = requireNotNull(review.shown)
        assertTrue(review.take(first))
        review.ask()
        val next = requireNotNull(review.shown)
        assertFalse(review.take(first))
        assertTrue(review.shown === next)
        assertTrue(review.take(next))
        assertFalse(review.take(next))

        review.ask()
        val left = requireNotNull(review.shown)
        review.leave()
        review.ask()
        assertNull(review.shown)
        assertFalse(review.take(left))
        review.enter()
        review.ask()
        assertFalse(review.take(left))
        assertTrue(review.take(requireNotNull(review.shown)))
    }

    // spec/app/account/change.md, "Cancelling is reviewed with the date the plan stays until, and a plan set to end can be kept"
    @Test
    fun leavingAccountOrChangingOwnerDuringVerificationRetiresTheCancellation() = runTest {
        for (replaceOwner in listOf(false, true)) {
            val bridge = populatedAccountBridge()
            val original = bridge.cloudHandler
            val control = """{"eligible":true,"action":"cancel","expectedSubscriptionRevision":3}"""
            var posted = 0
            bridge.cloudHandler = { method, path, query, headers, body ->
                if (path == AccountBillingController.PATH_SUBSCRIPTION_CANCEL) {
                    posted++
                    SettingsBrokerReply(status = 500, body = "{}")
                } else {
                    val reply = original(method, path, query, headers, body)
                    if (path != AccountBillingController.PATH_BILLING_LIMITS) reply else reply.copy(
                        body = reply.body.replace("\"cancelAtPeriodEnd\":false", "\"cancelAtPeriodEnd\":false,\"control\":$control"),
                    )
                }
            }
            val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler), clockMs = { 1000L })
            val verify = CompletableDeferred<Unit>()
            try {
                controller.start()
                advanceUntilIdle()
                val review = controller.state.value
                assertEquals(SubscriptionControl.CANCEL, review.availableSubscriptionControl)
                var waiting = false
                bridge.beforeSignIn = {
                    waiting = true
                    verify.await()
                }
                controller.cancelSubscription(review)
                runCurrent()
                assertTrue(waiting)
                if (replaceOwner) {
                    bridge.signInHandler = { _, _ -> """{"account":{"signedIn":true,"credentialId":"replacement"}}""" }
                } else {
                    controller.leaveBilling()
                    controller.enterBilling()
                }
                verify.complete(Unit)
                advanceUntilIdle()
                assertEquals(0, posted)
                assertNull(controller.state.value.busyAction)
            } finally {
                verify.complete(Unit)
                controller.close()
            }
        }
    }

    // spec/app/account/change.md, "Cancelling is reviewed with the date the plan stays until, and a plan set to end can be kept"
    @Test
    fun aRenewalQuoteCannotRestartBillingAfterLeavingAndReopeningTheSameAccount() = runTest {
        for (pause in listOf("sign-in", "quote", "none")) {
            val bridge = populatedAccountBridge()
            val original = bridge.cloudHandler
            val control = """{"eligible":true,"action":"undo","expectedSubscriptionRevision":3}"""
            val quote = """{"kind":"renewal_estimate","quoteId":"q1","subscriptionId":"sub-1","expectedSubscriptionRevision":3,"planKey":"plus_monthly","renewalAt":1800000000000,"expiresAt":2000}"""
            val release = CompletableDeferred<Unit>()
            var quoted = 0
            var posted = 0
            bridge.cloudHandler = { method, path, query, headers, body ->
                when (path) {
                    AccountBillingController.PATH_BILLING_LIMITS -> {
                        val reply = original(method, path, query, headers, body)
                        reply.copy(body = reply.body.replace("\"cancelAtPeriodEnd\":false", "\"cancelAtPeriodEnd\":true,\"control\":$control"))
                    }
                    AccountBillingController.PATH_SUBSCRIPTION_CANCEL_UNDO_REVIEW -> {
                        quoted++
                        if (pause == "quote") release.await()
                        SettingsBrokerReply(status = 200, body = quote)
                    }
                    AccountBillingController.PATH_SUBSCRIPTION_CANCEL_UNDO -> {
                        posted++
                        SettingsBrokerReply(status = 500, body = "{}")
                    }
                    else -> original(method, path, query, headers, body)
                }
            }
            val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler), clockMs = { 1000L })
            try {
                controller.start()
                controller.enterBilling()
                advanceUntilIdle()
                val review = controller.state.value
                assertEquals(SubscriptionControl.KEEP, review.availableSubscriptionControl)
                var checkingSignIn = false
                if (pause == "sign-in") bridge.beforeSignIn = {
                    checkingSignIn = true
                    release.await()
                }
                controller.keepSubscription(review)
                runCurrent()
                if (pause != "none") {
                    if (pause == "sign-in") assertTrue(checkingSignIn) else assertEquals(1, quoted)
                    assertEquals(0, posted)
                    controller.leaveBilling()
                    controller.enterBilling()
                }
                release.complete(Unit)
                advanceUntilIdle()
                assertEquals(if (pause == "sign-in") 0 else 1, quoted)
                assertEquals(if (pause == "none") 1 else 0, posted)
                assertNull(controller.state.value.busyAction)
            } finally {
                release.complete(Unit)
                controller.close()
            }
        }
    }

    // spec/app/account/change.md, "Story: Change or cancel my plan"; spec/app/account/change.md, "Story: Keep plan changes to their sign-in"
    @Test
    fun planChangesRequireTheCurrentControlQuoteAndMatchingCommandReceipt() = runTest {
        val bridge = populatedAccountBridge()
        val original = bridge.cloudHandler
        val validControl = """{"eligible":true,"action":"cancel","expectedSubscriptionRevision":3}"""
        var control = validControl
        val validQuote = """{"kind":"renewal_estimate","quoteId":"q1","subscriptionId":"sub-1","expectedSubscriptionRevision":3,"planKey":"plus_monthly","renewalAt":1800000000000,"expiresAt":2000}"""
        var quote = validQuote
        val receipt = """{"status":"succeeded","commandId":"cmd_416c8219b65f76fe23792a2d5cba5832","kind":"cancel","subscriptionId":"sub-1","expectedRevision":3,"resultRevision":4,"createdAt":1000}"""
        var answer = receipt
        var status = 200
        val recheck = CompletableDeferred<Unit>()
        var switchOnQuote = false
        var posted = 0
        var reads = 0
        bridge.cloudHandler = { method, path, query, headers, body ->
            when (path) {
                AccountBillingController.PATH_BILLING_LIMITS -> {
                    reads++
                    if (posted == 1) recheck.await()
                    val reply = original(method, path, query, headers, body)
                    val ending = control.contains("undo")
                    reply.copy(body = reply.body.replace("\"cancelAtPeriodEnd\":false", "\"cancelAtPeriodEnd\":$ending,\"control\":$control"))
                }
                AccountBillingController.PATH_SUBSCRIPTION_CANCEL_UNDO_REVIEW -> {
                    if (switchOnQuote) {
                        bridge.signInHandler = { _, _ -> """{"account":{"signedIn":true,"credentialId":"replacement"}}""" }
                    }
                    SettingsBrokerReply(status = 200, body = quote)
                }
                AccountBillingController.PATH_SUBSCRIPTION_CANCEL, AccountBillingController.PATH_SUBSCRIPTION_CANCEL_UNDO -> {
                    posted++
                    if (posted == 1) {
                        val available = bridge.signInHandler
                        bridge.signInHandler = { _, _ ->
                            bridge.signInHandler = available
                            null
                        }
                    }
                    SettingsBrokerReply(status = status, body = answer)
                }
                else -> original(method, path, query, headers, body)
            }
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler),
            idempotencyKeyProvider = { "idem-1" }, clockMs = { 1000L })
        controller.start()
        advanceUntilIdle()
        val originalReview = controller.state.value
        assertEquals(SubscriptionControl.CANCEL, originalReview.availableSubscriptionControl)
        for (invalid in listOf("null", validControl.replace("true", "false"), validControl.replace(":3", ":3.5"), validControl.replace(":3", ":4"))) {
            control = invalid
            controller.refresh()
            advanceUntilIdle()
            assertNull(controller.state.value.availableSubscriptionControl)
            controller.cancelSubscription(originalReview)
            advanceUntilIdle()
            assertEquals(0, posted)
        }
        control = validControl
        controller.refresh()
        advanceUntilIdle()
        val beforeRecheck = reads
        controller.cancelSubscription()
        runCurrent()
        assertEquals(beforeRecheck + 1, reads)
        assertNull(controller.state.value.statusMessage)
        controller.cancelSubscription()
        runCurrent()
        assertEquals(1, posted)
        recheck.complete(Unit)
        advanceUntilIdle()
        status = 429
        controller.cancelSubscription()
        advanceUntilIdle()
        assertEquals(2, posted)
        assertEquals(beforeRecheck + 2, reads)
        assertTrue(controller.state.value.billingManagementNotice.orEmpty().startsWith("Could not confirm"))
        status = 200
        for (bad in listOf(
            "{}", receipt.replace("cmd_41", "cmd_42"), receipt.replace("cancel", "undo"), receipt.replace("sub-1", "sub-2"),
            receipt.replace(":3", ":2"), receipt.replace(":4", ":3"), receipt.replace(":4", ":4.1"), receipt.replace("succeeded", "unknown"),
        )) {
            val before = reads
            answer = bad
            controller.cancelSubscription()
            advanceUntilIdle()
            assertEquals(before + 1, reads)
            assertTrue(controller.state.value.statusMessage.orEmpty().startsWith("Could not confirm"))
        }
        answer = receipt.replace("succeeded", "rejected")
        controller.cancelSubscription()
        advanceUntilIdle()
        assertTrue(controller.state.value.statusMessage.orEmpty().contains("declined"))
        answer = receipt.replace("succeeded", "dispatched")
        controller.cancelSubscription()
        advanceUntilIdle()
        assertTrue(controller.state.value.statusMessage.orEmpty().contains("pending"))

        val sent = posted
        control = validControl.replace("cancel", "undo")
        controller.refresh()
        advanceUntilIdle()
        assertEquals(SubscriptionControl.KEEP, controller.state.value.availableSubscriptionControl)
        for (invalid in listOf(
            validQuote.replace("q1", ""), validQuote.replace("sub-1", "sub-2"), validQuote.replace(":3", ":4"),
            validQuote.replace("plus_monthly", "pro_monthly"), validQuote.replace("1800000000000", "1800000000001"),
            validQuote.replace("2000", "1000"),
        )) {
            quote = invalid
            controller.keepSubscription()
            advanceUntilIdle()
            assertTrue(controller.state.value.billingManagementNotice.orEmpty().contains("Renewal details changed"))
            assertEquals(sent, posted)
        }
        quote = validQuote
        switchOnQuote = true
        controller.keepSubscription()
        advanceUntilIdle()
        assertEquals(sent, posted)
        assertEquals("replacement", controller.state.value.signIn.credentialId)
        assertNull(controller.state.value.plan)
        assertNull(controller.state.value.statusMessage)
        controller.close()
    }

    // spec/app/account/billing.md, "Story: Pay in the browser"
    @Test
    fun portalRequiresACustomerAndOpensOnlyTheReviewedBillingDestination() = runTest {
        val bridge = populatedAccountBridge()
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
        controller.start()
        advanceUntilIdle()
        val reviewed = controller.state.value
        val noPlan = reviewed.copy(plan = reviewed.plan?.copy(subscriptionId = null))
        assertTrue(reviewed.hasBillingCustomer)
        assertTrue(noPlan.hasBillingCustomer)
        val noCustomer = noPlan.copy(invoices = emptyList())
        assertFalse(noCustomer.hasBillingCustomer)
        var target = "https://billing.stripe.com/p/session/selected"
        var calls = 0
        var planReads = 0
        var cancelled = false
        val original = bridge.cloudHandler
        bridge.cloudHandler = { method, path, query, headers, body ->
            when (path) {
                AccountBillingController.PATH_SUBSCRIPTION_PORTAL -> {
                    calls++
                    assertEquals("{}", body)
                    SettingsBrokerReply(status = 200, body = """{"url":"$target"}""")
                }
                AccountBillingController.PATH_BILLING_LIMITS -> {
                    planReads++
                    val reply = original(method, path, query, headers, body)
                    reply.copy(body = reply.body.replace("\"cancelAtPeriodEnd\":false", "\"cancelAtPeriodEnd\":$cancelled"))
                }
                else -> original(method, path, query, headers, body)
            }
        }
        controller.openBillingPortal(noCustomer)
        advanceUntilIdle()
        assertEquals(0, calls)
        val valid = target
        for (wrong in listOf("https://invoice.stripe.com/i/not-portal", "https://checkout.stripe.com/c/pay/other", "https://example.test/portal")) {
            target = wrong
            controller.openBillingPortal(reviewed)
            advanceUntilIdle()
            assertTrue(bridge.openedUrls.isEmpty())
        }
        assertEquals(3, planReads)
        target = valid
        controller.openBillingPortal(reviewed)
        advanceUntilIdle()
        assertTrue(controller.state.value.awaitingBillingPageReturn)
        controller.openBillingPortal(reviewed)
        controller.chooseBillingPlan("pro_monthly", reviewed)
        bridge.emitPlatformEvent("billingReturned", """{"session":"cs_previous"}""")
        advanceUntilIdle()
        assertEquals(4, calls)
        assertEquals(3, planReads)
        assertEquals(listOf(valid), bridge.openedUrls)
        cancelled = true
        controller.onActivityResumed()
        advanceUntilIdle()
        assertFalse(controller.state.value.awaitingBillingPageReturn)
        assertEquals(true, controller.state.value.plan?.cancelAtPeriodEnd)
        controller.onActivityResumed()
        advanceUntilIdle()
        assertEquals(4, planReads)
        assertTrue(bridge.recordedCloudCalls.none { it.second.startsWith(AccountBillingController.PATH_SUBSCRIPTION_CHECKOUT) })
        bridge.signInHandler = { _, _ -> """{"account":{"signedIn":true,"credentialId":"replacement"}}""" }
        controller.openBillingPortal(reviewed)
        advanceUntilIdle()
        assertEquals(4, calls)
        assertFalse(controller.state.value.hasBillingCustomer)
        controller.close()
    }

    // spec/app/account/billing.md, "Story: Keep billing to its sign-in"
    @Test
    fun resumeDuringAnActionRechecksTheAccountAfterTheActionSettles() = runTest {
        val bridge = populatedAccountBridge()
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
        controller.start()
        advanceUntilIdle()
        val finish = CompletableDeferred<Unit>()
        bridge.cloudHandler = { _, _, _, _, _ ->
            finish.await()
            SettingsBrokerReply(status = 503)
        }
        controller.openBillingPortal()
        runCurrent()
        assertNotNull(controller.state.value.busyAction)
        bridge.signInHandler = { _, _ -> """{"account":{"signedIn":false}}""" }
        controller.onActivityResumed()
        runCurrent()
        finish.complete(Unit)
        advanceUntilIdle()
        assertFalse(controller.state.value.isSignedIn)
        assertTrue(controller.state.value.invoices.isEmpty())
        assertNull(controller.state.value.errorMessage)
        controller.close()
    }

    // spec/app/account/billing.md, "Only an owner Cloud says has no plan subscribes, from the plans shown, on Stripe's page, one visit at a time"
    @Test
    fun checkoutRequiresTheReviewedUnfundedAccountAgainAtDispatch() = runTest {
        val bridge = freeAccountBridge()
        val cloud = bridge.cloudHandler
        var current = freePlan
        bridge.cloudHandler = { method, path, query, headers, body ->
            if (path == AccountBillingController.PATH_BILLING_LIMITS) SettingsBrokerReply(status = 200, body = current)
            else cloud(method, path, query, headers, body)
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
        for (changed in listOf(
            freePlan.replace("usdMicros\":0", "usdMicros\":1"),
            freePlan.replace("usdMicros\":0", "usdMicros\":0.5"),
            freePlan.replace("balance", "unknown"),
            freePlan.replace("source", "unknown"),
            freePlan.replace("subscription\":null", "subscription\":{}"),
            freePlan.replace("key\":\"free", "key\":\"pro_monthly"),
        )) {
            current = freePlan
            controller.refresh()
            advanceUntilIdle()
            val reviewed = controller.state.value
            val offer = reviewed.offers.first()
            assertTrue(reviewed.canChoosePlan(offer))
            current = changed
            controller.chooseBillingPlan(offer.key, reviewed)
            advanceUntilIdle()
            assertFalse(controller.state.value.canChoosePlan(offer))
            assertNull(controller.state.value.checkoutPendingUntil)
        }
        assertTrue(bridge.recordedCloudCalls.none { it.second == AccountBillingController.PATH_SUBSCRIPTION_CHECKOUT })
        assertTrue(bridge.openedUrls.isEmpty())
        controller.close()
    }

    // spec/app/account/billing.md, "Story: Pay in the browser"; spec/app/account/billing.md, "Story: Keep billing to its sign-in"
    @Test
    fun settingsAndWelcomeShareAnUnknownCheckoutEvenAfterRestart() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var disk = emptyMap<String, String>()
        fun store() = CheckoutReservations(read = { disk }, write = { disk = it; true })
        val shared = store()
        var now = 1000L
        val bridge = freeAccountBridge()
        val cloud = bridge.cloudHandler
        val answer = CompletableDeferred<Unit>()
        var starts = 0
        bridge.cloudHandler = { method, path, query, headers, body ->
            when (path) {
                AccountBillingController.PATH_SUBSCRIPTION_CHECKOUT -> {
                    assertEquals(1, disk.size)
                    starts++
                    answer.await()
                    SettingsBrokerReply(errorCode = "timeout")
                }
                AccountBillingController.PATH_SUBSCRIPTION_CHECKOUT_CONFIRM -> error("No receipt to confirm")
                else -> cloud(method, path, query, headers, body)
            }
        }
        fun screen(storage: CheckoutReservations) = AccountBillingController(
            bridge, dispatcher, clockMs = { now }, reservations = storage,
        ).also { it.start() }
        val settings = screen(shared)
        val welcome = screen(shared)
        advanceUntilIdle()
        val stale = welcome.state.value
        settings.chooseBillingPlan("pro_monthly")
        welcome.chooseBillingPlan("plus_monthly")
        runCurrent()
        assertEquals(1, starts)
        assertFalse(welcome.state.value.canChoosePlan(stale.offers.first()))
        settings.onActivityResumed()
        welcome.openBillingPortal(stale)
        runCurrent()
        assertTrue(bridge.recordedCloudCalls.none { it.second == AccountBillingController.PATH_SUBSCRIPTION_PORTAL })
        answer.complete(Unit)
        advanceUntilIdle()
        assertTrue(settings.state.value.statusMessage.orEmpty().contains("Could not confirm"))
        welcome.chooseBillingPlan("plus_monthly", stale)
        advanceUntilIdle()
        assertEquals(1, starts)
        settings.close()
        welcome.close()
        assertTrue(disk.keys.single().matches(Regex("[a-f0-9]{64}")))
        assertTrue(disk.values.single().matches(Regex("[a-f0-9-]{36}:86401000")))
        val saved = disk
        val (owner, receipt) = saved.entries.single()
        val id = receipt.substringBefore(':')
        for (damaged in listOf(
            mapOf(owner.dropLast(1) to receipt),
            mapOf(owner to "1"),
            mapOf(owner to "invalid:1"),
            mapOf(owner to "$id:-1"),
            mapOf(owner to "$id:01"),
        )) {
            disk = damaged
            val blocked = screen(store())
            advanceUntilIdle()
            assertFalse(blocked.state.value.canChoosePlan(stale.offers.first()))
            blocked.chooseBillingPlan("plus_monthly")
            advanceUntilIdle()
            assertEquals(1, starts)
            assertEquals(damaged, disk)
            blocked.close()
        }
        disk = saved
        val restarted = screen(store())
        advanceUntilIdle()
        assertNotNull(restarted.state.value.checkoutNotice)
        assertFalse(restarted.state.value.canCheckPayment)
        restarted.checkPayment(restarted.state.value)
        bridge.emitPlatformEvent("billingReturned", """{"session":"cs_old"}""")
        restarted.chooseBillingPlan("plus_monthly", stale)
        advanceUntilIdle()
        assertEquals(1, starts)
        assertTrue(bridge.openedUrls.isEmpty())
        now += 86_400_000L
        restarted.onActivityResumed()
        advanceUntilIdle()
        assertNull(restarted.state.value.checkoutNotice)
        restarted.chooseBillingPlan("plus_monthly")
        advanceUntilIdle()
        assertEquals(2, starts)
        restarted.close()
    }

    // spec/app/account/billing.md, "Story: Keep billing to its sign-in"
    @Test
    fun closingSettingsDuringCheckoutReleasesOnlyAReservationNotYetDispatched() = runTest {
        for (beforeDispatch in listOf(true, false)) {
            val bridge = freeAccountBridge()
            val cloud = bridge.cloudHandler
            val finish = CompletableDeferred<Unit>()
            var disk = emptyMap<String, String>()
            val store = CheckoutReservations(write = {
                disk = it
                if (beforeDispatch) finish.await()
                true
            })
            bridge.cloudHandler = { method, path, query, headers, body ->
                if (path == AccountBillingController.PATH_SUBSCRIPTION_CHECKOUT) finish.await()
                cloud(method, path, query, headers, body)
            }
            val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler), reservations = store)
            controller.start()
            advanceUntilIdle()
            controller.chooseBillingPlan("pro_monthly")
            runCurrent()
            assertEquals(1, disk.size)
            controller.close()
            finish.complete(Unit)
            advanceUntilIdle()
            assertEquals(beforeDispatch, disk.isEmpty())
            assertEquals(beforeDispatch, bridge.recordedCloudCalls.none { it.second == AccountBillingController.PATH_SUBSCRIPTION_CHECKOUT })
        }
    }

    // spec/app/account/billing.md, "Story: Keep billing to its sign-in"
    @Test
    fun aSignInDuringCheckoutReleaseCannotRestoreTheReplacedOwner() = runTest {
        val bridge = freeAccountBridge()
        val cloud = bridge.cloudHandler
        val store = CheckoutReservations(write = {
            if (it.isEmpty()) bridge.signInHandler = { _, _ -> """{"account":{"signedIn":true,"credentialId":"replacement"}}""" }
            true
        })
        bridge.cloudHandler = { method, path, query, headers, body ->
            if (path == AccountBillingController.PATH_SUBSCRIPTION_CHECKOUT) {
                SettingsBrokerReply(status = 200, body = """{"status":"completed","commandId":"cmd"}""")
            } else cloud(method, path, query, headers, body)
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler), reservations = store)
        controller.start()
        advanceUntilIdle()
        controller.chooseBillingPlan("pro_monthly")
        advanceUntilIdle()
        assertEquals("replacement", controller.state.value.signIn.credentialId)
        assertNull(controller.state.value.checkoutNotice)
        assertTrue(bridge.openedUrls.isEmpty())
        controller.close()
    }

    // spec/app/account/billing.md, "Story: Keep billing to its sign-in"
    @Test
    fun aFailedSaveOrAChangedOwnerCannotDispatchAndAnOldAnswerCannotReleaseANewerCheckout() = runTest {
        val bridge = freeAccountBridge()
        val dispatcher = StandardTestDispatcher(testScheduler)
        var writeOk = false
        var changeOwner = false
        val shared = CheckoutReservations(write = {
            if (changeOwner) bridge.signInHandler = { _, _ -> """{"account":{"signedIn":true,"credentialId":"replacement"}}""" }
            writeOk
        })
        val controller = AccountBillingController(bridge, dispatcher, clockMs = { 1000L }, reservations = shared)
        controller.start()
        advanceUntilIdle()
        val original = controller.state.value.signIn
        controller.chooseBillingPlan("pro_monthly")
        advanceUntilIdle()
        assertNotNull(controller.state.value.billingManagementNotice)
        writeOk = true
        changeOwner = true
        controller.chooseBillingPlan("plus_monthly")
        advanceUntilIdle()
        assertEquals("replacement", controller.state.value.signIn.credentialId)
        assertTrue(bridge.recordedCloudCalls.none { it.second == AccountBillingController.PATH_SUBSCRIPTION_CHECKOUT })
        assertNull(shared.active(original, 1000L))
        controller.close()

        val first = requireNotNull(shared.reserve(original, 1000L, 2000L))
        val another = original.copy(credentialId = "different")
        assertNull(shared.active(another, 1000L))
        val next = requireNotNull(shared.reserve(original, 2000L, 3000L))
        assertFalse(shared.update(first))
        assertEquals(next, shared.active(original, 2000L))
    }

    // spec/app/account/billing.md, "Story: Pay in the browser"
    @Test
    fun leavingBeforeAHostedCheckoutAnswersCannotLaunchOrReplayIt() = runTest {
        val bridge = freeAccountBridge()
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler), clockMs = { 1000L })
        val initial = bridge.cloudHandler
        val finish = CompletableDeferred<Unit>()
        var starts = 0
        var confirmations = 0
        bridge.cloudHandler = { method, path, query, headers, body ->
            when (path) {
                AccountBillingController.PATH_SUBSCRIPTION_CHECKOUT -> {
                    starts++
                    finish.await()
                    SettingsBrokerReply(
                        status = 200,
                        body = """{"status":"open","commandId":"cmd","sessionId":"cs_1","checkoutUrl":"https://checkout.stripe.com/c/pay/cs_1","expiresAt":2000}""",
                    )
                }
                AccountBillingController.PATH_SUBSCRIPTION_CHECKOUT_CONFIRM -> {
                    confirmations++
                    SettingsBrokerReply(status = 503)
                }
                else -> initial(method, path, query, headers, body)
            }
        }
        controller.start()
        advanceUntilIdle()
        controller.chooseBillingPlan("pro_monthly")
        runCurrent()
        assertEquals(1, starts)
        controller.leaveBilling()
        finish.complete(Unit)
        advanceUntilIdle()
        controller.onActivityResumed()
        advanceUntilIdle()
        controller.chooseBillingPlan("plus_monthly")
        advanceUntilIdle()
        assertTrue(bridge.openedUrls.isEmpty())
        assertEquals(0, confirmations)
        assertEquals(1, starts)
        assertEquals("free", controller.state.value.plan?.planKey)
        controller.close()
    }

    // spec/app/account/billing.md, "Story: Keep billing to its sign-in"
    @Test
    fun invoiceRequiresTheReviewedAccountForBothBrowserPaths() = runTest {
        val invoice = "https://invoice.stripe.com/i/acct_alpha/live_101"
        for (throughPortal in listOf(true, false)) {
            var now = 1000L
            val bridge = freeAccountBridge()
            val cloud = bridge.cloudHandler
            bridge.cloudHandler = { method, path, query, headers, body ->
                when (path) {
                    "/api/v1/billing/invoices" -> SettingsBrokerReply(
                        status = 200,
                        body = """{"invoices":[{"id":"inv-1","hostedInvoiceUrl":"$invoice"}]}""",
                    )
                    "/api/v1/subscriptions/checkout" -> SettingsBrokerReply(
                        status = 200,
                        body = """{"status":"open","commandId":"cmd","sessionId":"cs_1","checkoutUrl":"https://checkout.stripe.com/c/pay/cs_1","expiresAt":2000}""",
                    )
                    "/api/v1/subscriptions/portal" -> SettingsBrokerReply(errorCode = "not-listed")
                    else -> cloud(method, path, query, headers, body)
                }
            }
            val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler), clockMs = { now })
            controller.start()
            advanceUntilIdle()
            val reviewed = controller.state.value
            assertEquals(invoice, reviewed.invoices.single().hostedInvoiceUrl)
            fun open() {
                if (throughPortal) controller.openBillingPortal(reviewed) else controller.openInvoice(invoice, reviewed)
            }
            controller.chooseBillingPlan("pro_monthly", reviewed)
            advanceUntilIdle()
            open()
            advanceUntilIdle()
            assertEquals(listOf("https://checkout.stripe.com/c/pay/cs_1"), bridge.openedUrls)
            bridge.openedUrls.clear()
            now = 2000L
            open()
            advanceUntilIdle()
            assertEquals(listOf(invoice), bridge.openedUrls)
            bridge.openedUrls.clear()
            bridge.corePluginHandler = { _, _, _ ->
                bridge.signInHandler = { _, _ -> """{"account":{"signedIn":true,"credentialId":"replacement"}}""" }
                CorePluginReply(ok = false)
            }
            open()
            advanceUntilIdle()
            assertTrue(bridge.openedUrls.isEmpty())
            assertEquals("replacement", controller.state.value.signIn.credentialId)
            assertTrue(controller.state.value.invoices.isEmpty())
            open()
            advanceUntilIdle()
            assertTrue(bridge.openedUrls.isEmpty())
            controller.close()
        }
    }

    // spec/app/account/billing.md, "Story: Keep billing to its sign-in"
    @Test
    fun policyDeniedBillingPortalCancelAndKeepFallBackToVerifiedStripeInvoiceAndSupportGuidance() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var portalRefusal = SettingsBrokerReply(status = 428, errorCode = "reauth-required")
        var invoicesBody =
            """{"invoices":[{"id":"inv-1","number":"INV-101","date":1700000000000,"status":"paid","amountDueCents":3000,"amountPaidCents":3000,"currency":"usd","hostedInvoiceUrl":"https://invoice.stripe.com/i/acct_alpha/live_101"}]}"""
        var cancelAtPeriodEnd = false
        val bridge = FakeSettingsPlatformBridge().apply {
            signInHandler = { method, _ ->
                if (method == "status") {
                    """{"ok":true,"signedIn":true,"credentialId":"cred-bill","account":{"signedIn":true,"userId":"u-bill","organizationId":"org-1","credentialId":"cred-bill"}}"""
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
            cloudHandler = { method, path, _, _, _ ->
                when (method to path) {
                    "GET" to "/api/v1/user" -> SettingsBrokerReply(
                        status = 200,
                        body = """{"data":{"id":"u-bill","email":"owner@alpha.test","name":"Owner","organization_id":"org-1"}}""",
                    )
                    "GET" to "/api/v1/billing/limits" -> SettingsBrokerReply(
                        status = 200,
                        body = """{"data":{"account":{"status":"active"},"balance":{"usdMicros":5000000},"plan":{"key":"plus_monthly","source":"subscription"},"subscription":{"id":"sub-9","planKey":"plus_monthly","status":"active","cancelAtPeriodEnd":$cancelAtPeriodEnd,"periodEnd":1900000000000,"revision":4,"control":{"eligible":true,"action":"${if (cancelAtPeriodEnd) "undo" else "cancel"}","expectedSubscriptionRevision":4}}}}""",
                    )
                    "GET" to "/api/v1/billing/invoices" -> SettingsBrokerReply(status = 200, body = invoicesBody)
                    "POST" to "/api/v1/subscriptions/portal" -> portalRefusal
                    "POST" to "/api/v1/subscriptions/cancel",
                    "POST" to "/api/v1/subscriptions/cancel/undo",
                    -> SettingsBrokerReply(status = 0, errorCode = "not-listed", errorMessage = "not-listed", body = "")
                    "GET" to "/api/v1/subscriptions/cancel/undo/review" ->
                        SettingsBrokerReply(status = 0, errorCode = "reauth-required", errorMessage = "reauth-required", body = "")
                    else -> SettingsBrokerReply(status = 200, body = "{}")
                }
            }
        }

        assertNotNull(AccountBillingController.parseStripeBillingUrl("https://invoice.stripe.com/i/acct_1/inv_1"))
        assertNotNull(AccountBillingController.parseStripeBillingUrl("https://billing.stripe.com/p/session/live_1"))
        assertNotNull(AccountBillingController.parseStripeBillingUrl("https://checkout.stripe.com/c/pay/cs_1"))
        assertNull(AccountBillingController.parseStripeBillingUrl("http://invoice.stripe.com/i/acct_1/inv_1"))
        assertNull(AccountBillingController.parseStripeBillingUrl("https://cloud.alphaphone.dev/billing"))
        assertNull(AccountBillingController.parseStripeBillingUrl("https://evil.example/i/acct_1/inv_1"))
        assertNull(AccountBillingController.parseStripeBillingUrl("https://invoice.stripe.com:8443/i/acct_1/inv_1"))
        assertNull(AccountBillingController.parseStripeBillingUrl("https://user:pass@invoice.stripe.com/i/acct_1/inv_1"))

        val controller = AccountBillingController(bridge = bridge, dispatcher = dispatcher, retryDelayMs = 0L)
        controller.refresh()
        advanceUntilIdle()

        controller.openBillingPortal()
        advanceUntilIdle()
        assertTrue(bridge.openedUrls.isEmpty())
        assertTrue(controller.state.value.billingManagementNotice.orEmpty().contains("Sign in again"))
        assertEquals(2, bridge.recordedCloudCalls.count { it.second == AccountBillingController.PATH_BILLING_LIMITS })

        portalRefusal = SettingsBrokerReply(errorCode = "not-listed")
        controller.openBillingPortal()
        advanceUntilIdle()
        assertEquals(listOf("https://invoice.stripe.com/i/acct_alpha/live_101"), bridge.openedUrls)
        assertNull(controller.state.value.errorMessage)
        assertEquals("Opened your latest Stripe invoice.", controller.state.value.statusMessage)
        assertTrue(controller.state.value.billingManagementNotice.orEmpty().contains(AccountBillingController.BILLING_SUPPORT_EMAIL))
        assertFalse(controller.state.value.billingManagementNotice.orEmpty().contains("Alpha Core suite policy"))

        bridge.openedUrls.clear()
        invoicesBody =
            """{"invoices":[{"id":"inv-2","number":"INV-102","date":1700000001000,"status":"paid","amountDueCents":3000,"amountPaidCents":3000,"currency":"usd","hostedInvoiceUrl":"https://untrusted.example/inv/2"}]}"""
        controller.refresh(force = true)
        advanceUntilIdle()
        assertNull(controller.state.value.invoices.single().hostedInvoiceUrl)
        controller.openInvoice("https://untrusted.example/inv/2", controller.state.value)
        advanceUntilIdle()
        assertTrue(bridge.openedUrls.isEmpty())

        controller.openBillingPortal()
        advanceUntilIdle()
        assertTrue(bridge.openedUrls.isEmpty())
        assertNull(controller.state.value.errorMessage)
        assertNull(controller.state.value.statusMessage)
        assertTrue(controller.state.value.billingManagementNotice.orEmpty().contains(AccountBillingController.BILLING_SUPPORT_EMAIL))
        assertFalse(controller.state.value.billingManagementNotice.orEmpty().contains("Alpha Core suite policy"))

        controller.cancelSubscription()
        advanceUntilIdle()
        assertNull(controller.state.value.errorMessage)
        assertTrue(controller.state.value.billingManagementNotice.orEmpty().contains(AccountBillingController.BILLING_SUPPORT_EMAIL))
        assertTrue(controller.state.value.billingManagementNotice.orEmpty().contains("cancel"))
        assertFalse(controller.state.value.billingManagementNotice.orEmpty().contains("Alpha Core suite policy"))

        cancelAtPeriodEnd = true
        controller.refresh(force = true)
        advanceUntilIdle()

        controller.keepSubscription()
        advanceUntilIdle()
        assertNull(controller.state.value.errorMessage)
        assertTrue(controller.state.value.billingManagementNotice.orEmpty().contains(AccountBillingController.BILLING_SUPPORT_EMAIL))
        assertTrue(controller.state.value.billingManagementNotice.orEmpty().contains("keep your plan"))
        assertFalse(controller.state.value.billingManagementNotice.orEmpty().contains("Alpha Core suite policy"))

        controller.clearFeedback()
        assertNull(controller.state.value.billingManagementNotice)
        controller.close()
    }

    // spec/app/account/signIn.md, "Story: Sign in with a code"
    @Test
    fun closingWhileEmailIsSentCancelsOnlyTheReturnedAttemptInTheSameSession() = runTest {
        for (scenario in listOf("closed", "replacement", "new session", "invalid receipt")) {
            val delivery = CompletableDeferred<String>()
            val bridge = FakeSettingsPlatformBridge().apply {
                signInHandler = { method, args ->
                    when (method) {
                        "startEmail" -> if (SettingsJson.parseObject(args)?.str("email") == "new@alpha.test") {
                            """{"attempt":24,"verdict":"code-on-its-way"}"""
                        } else delivery.await()
                        "cancel" -> """{"cancelled":true}"""
                        else -> null
                    }
                }
            }
            val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
            controller.startEmailSignIn("first@alpha.test")
            runCurrent()
            assertTrue(controller.state.value.emailSignIn.busy)
            controller.closeEmailSignInForm()
            if (scenario == "replacement") controller.startEmailSignIn("new@alpha.test")
            if (scenario == "new session") bridge.residentSession.value = bridge.session(2)
            runCurrent()
            delivery.complete(if (scenario == "invalid receipt") """{"attempt":23,"error":"unavailable"}"""
                else """{"attempt":23,"verdict":"code-on-its-way"}""")
            advanceUntilIdle()
            val cancelled = bridge.recordedSignInCalls.filter { it.first == "cancel" }.map {
                requireNotNull(SettingsJson.parseObject(it.second)?.int("attempt"))
            }
            assertEquals(if (scenario == "closed") listOf(23) else emptyList<Int>(), cancelled)
            val flow = controller.state.value.emailSignIn
            if (scenario == "replacement") {
                assertEquals(24, flow.attemptId)
                assertEquals("new@alpha.test", flow.email)
                assertTrue(flow.awaitingCode)
            } else assertEquals(EmailSignInFlowState(), flow)
            controller.close()
        }
    }

    // spec/app/account/signIn.md, "Story: Change my mind"
    @Test
    fun leavingDuringVerificationSuppressesLateSmsChallengesAndPluginRetries() = runTest {
        for (scenario in listOf("close", "rejected after close", "new session")) {
            val verification = CompletableDeferred<String>()
            val bridge = FakeSettingsPlatformBridge().apply {
                signInHandler = { method, _ ->
                    when (method) {
                        "startEmail" -> """{"attempt":23,"verdict":"code-on-its-way"}"""
                        "verify" -> verification.await()
                        "cancel" -> """{"cancelled":true}"""
                        else -> error("Unexpected sign-in call: $method")
                    }
                }
                corePluginHandler = { _, method, _ -> error("Unexpected fallback: $method") }
            }
            val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
            controller.startEmailSignIn("owner@alpha.test")
            runCurrent()
            controller.verifyEmailCode("123456")
            runCurrent()
            assertTrue(controller.state.value.emailSignIn.busy)
            if (scenario == "new session") bridge.residentSession.value = bridge.session(2)
            else controller.closeEmailSignInForm()
            runCurrent()
            verification.complete(if (scenario == "rejected after close") """{"error":"rejected"}"""
                else """{"attempt":23,"verdict":"factor-asked","factors":["sms"]}""")
            advanceUntilIdle()
            assertEquals(EmailSignInFlowState(), controller.state.value.emailSignIn)
            assertEquals(1, bridge.recordedSignInCalls.count { it.first == "verify" })
            assertTrue(bridge.recordedSignInCalls.none { it.first == "sendFactorCode" })
            assertEquals(if (scenario == "new session") 0 else 1, bridge.recordedSignInCalls.count { it.first == "cancel" })
            controller.close()
        }
    }

    // spec/app/account/signIn.md, "Story: Change my mind"
    @Test
    fun sessionReplacementCannotInheritOrCancelAnEmailAttempt() = runTest {
        for (stage in listOf("sending", "awaiting code", "closing")) {
            val delivery = CompletableDeferred<String>()
            val bridge = FakeSettingsPlatformBridge().apply {
                signInHandler = { method, _ ->
                    when (method) {
                        "status" -> """{"signedIn":false}"""
                        "startEmail" -> delivery.await()
                        else -> error("Unexpected sign-in call: $method")
                    }
                }
            }
            val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
            controller.start()
            runCurrent()
            controller.startEmailSignIn("owner@alpha.test")
            runCurrent()
            if (stage == "sending") bridge.residentSession.value = bridge.session(2)
            delivery.complete("""{"attempt":23,"verdict":"code-on-its-way"}""")
            runCurrent()
            if (stage != "sending") {
                assertTrue(controller.state.value.emailSignIn.awaitingCode)
                bridge.residentSession.value = bridge.session(2)
                if (stage == "closing") controller.closeEmailSignInForm()
            }
            advanceUntilIdle()
            assertEquals(EmailSignInFlowState(), controller.state.value.emailSignIn)
            assertTrue(bridge.recordedSignInCalls.none { it.first == "cancel" || it.first == "verify" })
            controller.close()
        }
    }

    // spec/app/account/signIn.md, "Story: Sign in with a code"
    @Test
    fun onlySixAsciiDigitsReachVerificationAndTransientFailuresKeepTheAttempt() = runTest {
        val bridge = FakeSettingsPlatformBridge().apply {
            signInHandler = { method, _ ->
                when (method) {
                    "startEmail" -> """{"attempt":41,"verdict":"code-on-its-way"}"""
                    "verify" -> """{"error":"unavailable"}"""
                    else -> null
                }
            }
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
        controller.startEmailSignIn("owner@alpha.test")
        advanceUntilIdle()
        for (bad in listOf("1234", "12345", "1234567", "ABC123", "１２３４５６", " 123456")) {
            controller.verifyEmailCode(bad)
            advanceUntilIdle()
            assertTrue(bridge.recordedSignInCalls.none { it.first == "verify" })
        }
        controller.verifyEmailCode("012345")
        advanceUntilIdle()
        val request = bridge.recordedSignInCalls.single { it.first == "verify" }
        assertEquals("012345", SettingsJson.parseObject(request.second)?.str("code"))
        val flow = controller.state.value.emailSignIn
        assertTrue(flow.awaitingCode && !flow.busy)
        assertEquals(41, flow.attemptId)
        controller.close()
    }

    // spec/app/account/signIn.md, "Story: Pass a second check"
    @Test
    fun terminalRejectionsAndMissingFactorsReleaseTheEmailForAnotherAttempt() = runTest {
        for ((verify, sms) in listOf(
            """{"error":"expired"}""" to null,
            """{"error":"cancelled"}""" to null,
            """{"error":"too-many-attempts"}""" to null,
            """{"error":"invalid-input"}""" to null,
            """{"attempt":51,"verdict":"factor-asked","factors":[]}""" to null,
            """{"attempt":51,"verdict":"factor-asked","factors":["other"]}""" to null,
            """{"attempt":51,"verdict":"factor-asked","factors":["sms"]}""" to """{"error":"invalid-input"}""",
            """{"attempt":51,"verdict":"factor-asked","factors":["sms"]}""" to """{"error":"expired"}""",
        )) {
            var attempt = 51
            val bridge = FakeSettingsPlatformBridge().apply {
                signInHandler = { method, _ ->
                    when (method) {
                        "startEmail" -> """{"attempt":$attempt,"verdict":"code-on-its-way"}"""
                        "verify" -> verify
                        "sendFactorCode" -> sms
                        else -> null
                    }
                }
            }
            val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
            controller.startEmailSignIn("owner@alpha.test")
            advanceUntilIdle()
            controller.verifyEmailCode("123456")
            advanceUntilIdle()
            val flow = controller.state.value.emailSignIn
            assertTrue(flow.active && !flow.busy && !flow.awaitingCode && !flow.awaitingSecondFactor)
            assertNull(flow.attemptId)
            assertNull(flow.secondFactorMethod)
            assertFalse(flow.feedback.isNullOrBlank())
            controller.retrySmsCode()
            controller.verifyEmailCode("123456")
            advanceUntilIdle()
            assertEquals(1, bridge.recordedSignInCalls.count { it.first == "verify" })
            assertEquals(if (sms == null) 0 else 1, bridge.recordedSignInCalls.count { it.first == "sendFactorCode" })
            attempt++
            controller.startEmailSignIn("new@alpha.test")
            advanceUntilIdle()
            assertEquals(attempt, controller.state.value.emailSignIn.attemptId)
            controller.close()
        }
    }

    // spec/app/account/signIn.md, "Story: Pass a second check"
    @Test
    fun failedOrStaleSmsDeliveryKeepsTheChallengeButDoesNotAskForAnUnsentCode() = runTest {
        for (receipt in listOf("""{"error":"unavailable"}""", """{"attempt":81}""", """{"attempt":82.5}""", """{"ok":true}""")) {
            var smsReceipt = receipt
            val bridge = FakeSettingsPlatformBridge().apply {
                signInHandler = { method, _ ->
                    when (method) {
                        "startEmail" -> """{"attempt":82,"verdict":"code-on-its-way"}"""
                        "verify" -> """{"attempt":82,"verdict":"factor-asked","factors":["sms"]}"""
                        "sendFactorCode" -> smsReceipt
                        else -> null
                    }
                }
            }
            val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
            controller.startEmailSignIn("owner@alpha.test")
            advanceUntilIdle()
            controller.verifyEmailCode("123456")
            advanceUntilIdle()
            val flow = controller.state.value.emailSignIn
            assertEquals(82, flow.attemptId)
            assertTrue(flow.awaitingSecondFactor)
            assertFalse(flow.awaitingCode)
            assertFalse(flow.busy)
            assertFalse(flow.feedback.isNullOrBlank())
            assertFalse(controller.state.value.isSignedIn)
            smsReceipt = """{"attempt":82}"""
            controller.retrySmsCode()
            controller.retrySmsCode()
            advanceUntilIdle()
            val retried = controller.state.value.emailSignIn
            assertTrue(retried.awaitingCode)
            assertTrue(retried.awaitingSecondFactor)
            assertEquals(82, retried.attemptId)
            assertEquals(2, bridge.recordedSignInCalls.count { it.first == "sendFactorCode" })
            controller.closeEmailSignInForm()
            advanceUntilIdle()
            assertFalse(controller.state.value.emailSignIn.active)
            controller.close()
        }
    }

    // spec/app/account/signIn.md, "Story: Sign in with Google"; spec/app/account/signIn.md, "Story: Pass a second check"
    @Test
    fun googleBrowserReturnContinuesTheSameChallengeForAuthenticatorOrSms() = runTest {
        for (method in listOf("totp", "sms")) {
            val bridge = FakeSettingsPlatformBridge().apply {
                signInHandler = { operation, args ->
                    when (operation) {
                        "status" -> """{"environment":"production","account":{"signedIn":false},"email":false,"google":true}"""
                        "startGoogle" -> {
                            val factors = if (method == "totp") """["sms","totp"]""" else """["sms"]"""
                            val receipt = """{"request":9,"attempt":73,"verdict":"factor-asked","factors":$factors}"""
                            emitPlatformEvent("signInSettled", receipt)
                            receipt
                        }
                        "sendFactorCode" -> """{"attempt":73}"""
                        "verify" -> {
                            val fields = requireNotNull(SettingsJson.parseObject(args))
                            assertEquals(73, fields.int("attempt"))
                            assertEquals(method, fields.str("method"))
                            assertEquals("392581", fields.str("code"))
                            """{"attempt":73,"verdict":"try-again","retry":"wrong-code"}"""
                        }
                        else -> null
                    }
                }
            }
            val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
            controller.start()
            advanceUntilIdle()
            controller.openSignIn()
            advanceUntilIdle()
            val returned = controller.state.value
            assertFalse(returned.awaitingSignInReturn)
            assertTrue(returned.emailSignIn.active)
            assertTrue(returned.emailSignIn.awaitingCode)
            assertTrue(returned.emailSignIn.awaitingSecondFactor)
            assertEquals(method, returned.emailSignIn.secondFactorMethod)
            assertEquals(73, returned.emailSignIn.attemptId)
            assertEquals(if (method == "sms") 1 else 0, bridge.recordedSignInCalls.count { it.first == "sendFactorCode" })
            controller.verifyEmailCode("392581")
            advanceUntilIdle()
            assertEquals(1, bridge.recordedSignInCalls.count { it.first == "verify" })
            assertEquals(73, controller.state.value.emailSignIn.attemptId)
            controller.closeEmailSignInForm()
            advanceUntilIdle()
            assertEquals(73, SettingsJson.parseObject(bridge.recordedSignInCalls.single { it.first == "cancel" }.second)?.int("attempt"))
            assertTrue(bridge.recordedSignInCalls.none { it.first == "startEmail" })
            assertFalse(controller.state.value.emailSignIn.active)
            controller.close()
        }
    }

    // spec/app/account/signIn.md, "Story: Sign in with Google"
    @Test
    fun aFinishedGoogleSignInLeavesNoReconnectingMessageOnceTheAgentIsVerified() = runTest {
        val bridge = populatedAccountBridge()
        val signedInReply = bridge.signInHandler
        var signedIn = false
        bridge.signInHandler = { method, args ->
            when {
                method == "startGoogle" -> {
                    signedIn = true
                    """{"attempt":5,"verdict":"signed-in-as"}"""
                }
                signedIn -> signedInReply(method, args)
                else -> """{"account":{"signedIn":false},"methodsKnown":true,"google":true}"""
            }
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
        controller.start()
        advanceUntilIdle()
        controller.startGoogleSignIn()
        advanceUntilIdle()
        assertTrue(controller.state.value.isSignedIn)
        assertEquals(AgentRecoveryStatus.VERIFIED, controller.state.value.agentRecoveryStatus)
        assertNull(controller.state.value.statusMessage)
        controller.close()
    }

    // spec/app/account/signIn.md, "Story: Sign in with Google"
    @Test
    fun theGoogleReturnNamesWelcomeOnlyWhenWelcomeStartedTheVisit() = runTest {
        for (fromWelcome in listOf(false, true)) {
            val bridge = FakeSettingsPlatformBridge().apply {
                signInHandler = { method, _ ->
                    if (method == "startGoogle") """{"attempt":4,"verdict":"factor-asked","factors":["totp"]}""" else null
                }
            }
            val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
            var returns = 0
            if (fromWelcome) controller.startGoogleSignIn { returns++ } else controller.startGoogleSignIn()
            advanceUntilIdle()
            assertEquals(if (fromWelcome) 1 else 0, returns)
            val request = requireNotNull(SettingsJson.parseObject(bridge.recordedSignInCalls.single { it.first == "startGoogle" }.second))
            assertEquals("production", request.str("environment"))
            assertEquals(fromWelcome, request.bool("ai.alphacompute.os.settings.EXTRA_RESUME_RETURN") == true)
            assertTrue(controller.state.value.emailSignIn.awaitingSecondFactor)
            controller.close()
        }
    }

    // spec/app/account/signIn.md, "Story: Sign in with Google"
    @Test
    fun missingOrRejectedGoogleRepliesWaitForTheOwnerToRetry() = runTest {
        for (failure in listOf(null, """{"ok":false,"error":"rejected"}""")) {
            val bridge = FakeSettingsPlatformBridge().apply {
                signInHandler = { _, _ -> failure }
                corePluginHandler = { _, method, _ -> error("Unexpected fallback: $method") }
            }
            val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
            controller.startGoogleSignIn()
            advanceUntilIdle()
            assertEquals(listOf("startGoogle"), bridge.recordedSignInCalls.map { it.first })
            assertFalse(controller.state.value.awaitingSignInReturn)
            assertTrue(controller.state.value.canSkipSignIn)
            assertNotNull(controller.state.value.errorMessage)
            bridge.signInHandler = { _, _ -> """{"attempt":4,"verdict":"factor-asked","factors":["totp"]}""" }
            controller.startGoogleSignIn()
            advanceUntilIdle()
            assertEquals(listOf("startGoogle", "startGoogle"), bridge.recordedSignInCalls.map { it.first })
            assertTrue(controller.state.value.emailSignIn.awaitingSecondFactor)
            controller.close()
        }
    }

    // spec/app/account/signIn.md, "Story: Change my mind"
    @Test
    fun backingOutWhileCoreConnectsDoesNotOpenGoogle() = runTest {
        val connected = CompletableDeferred<Unit>()
        val bridge = FakeSettingsPlatformBridge().apply {
            beforeSignIn = { connected.await() }
            signInHandler = { _, _ -> """{"attempt":4,"verdict":"factor-asked","factors":["totp"]}""" }
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
        controller.startGoogleSignIn { error("Welcome was closed") }
        runCurrent()
        assertTrue(controller.state.value.awaitingSignInReturn)
        controller.closeEmailSignInForm()
        connected.complete(Unit)
        advanceUntilIdle()
        assertEquals(emptyList<String>(), bridge.recordedSignInCalls.map { it.first })
        assertFalse(controller.state.value.awaitingSignInReturn)
        assertNull(controller.state.value.errorMessage)

        controller.startGoogleSignIn()
        advanceUntilIdle()
        assertEquals(listOf("startGoogle"), bridge.recordedSignInCalls.map { it.first })
        assertTrue(controller.state.value.emailSignIn.awaitingSecondFactor)
        controller.close()
    }

    // spec/app/account/signIn.md, "Story: Sign in with Google"
    @Test
    fun googleCanStartWhenTheFirstSessionArrivesWhileCoreConnects() = runTest {
        val bridge = FakeSettingsPlatformBridge().apply {
            residentSession.value = null
            beforeSignIn = { residentSession.value = session(1) }
            signInHandler = { _, _ -> """{"attempt":4,"verdict":"factor-asked","factors":["totp"]}""" }
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
        controller.startGoogleSignIn()
        advanceUntilIdle()
        assertEquals(listOf("startGoogle"), bridge.recordedSignInCalls.map { it.first })
        assertTrue(controller.state.value.emailSignIn.awaitingSecondFactor)
        controller.close()
    }

    // spec/app/account/signIn.md, "Story: Sign in with Google"
    @Test
    fun theFirstAgentSessionDoesNotHideAPlatformConnectionFailure() = runTest {
        val bridge = FakeSettingsPlatformBridge().apply {
            residentSession.value = null
            isPlatformConnected = false
            beforeSignIn = { residentSession.value = session(1) }
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
        controller.startGoogleSignIn()
        advanceUntilIdle()
        assertTrue(bridge.recordedSignInCalls.isEmpty())
        assertFalse(controller.state.value.awaitingSignInReturn)
        assertTrue(controller.state.value.canSkipSignIn)
        assertNotNull(controller.state.value.errorMessage)
        controller.close()
    }

    // spec/app/account/signIn.md, "Story: Sign in with Google"
    @Test
    fun aNewSessionDoesNotInheritAPendingGoogleLaunch() = runTest {
        val connected = CompletableDeferred<Unit>()
        val bridge = FakeSettingsPlatformBridge().apply {
            beforeSignIn = { connected.await() }
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
        controller.startGoogleSignIn()
        runCurrent()
        assertTrue(controller.state.value.awaitingSignInReturn)
        bridge.residentSession.value = bridge.session(2)
        connected.complete(Unit)
        advanceUntilIdle()
        assertEquals(emptyList<String>(), bridge.recordedSignInCalls.map { it.first })
        assertTrue(controller.state.value.canSkipSignIn)
        assertFalse(controller.state.value.awaitingSignInReturn)
        assertNull(controller.state.value.errorMessage)
        controller.close()
    }

    // spec/app/account/signIn.md, "Story: Change my mind"
    @Test
    fun leavingGoogleBeforeTheBrowserRepliesNeverRequestsAFactorCode() = runTest {
        val result = CompletableDeferred<String>()
        val bridge = FakeSettingsPlatformBridge().apply {
            signInHandler = { operation, _ -> if (operation == "startGoogle") result.await() else "{}" }
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
        var returned = false
        controller.startGoogleSignIn { returned = true }
        runCurrent()
        assertTrue(controller.state.value.awaitingSignInReturn)
        assertFalse(controller.state.value.canSkipSignIn)
        controller.onActivityResumed()
        runCurrent()
        assertFalse(controller.state.value.awaitingSignInReturn)
        assertFalse(controller.state.value.canSkipSignIn)
        controller.closeEmailSignInForm()
        assertTrue(controller.state.value.canSkipSignIn)
        assertEquals("google-sign-in", controller.state.value.busyAction)
        controller.startGoogleSignIn()
        controller.startEmailSignIn("owner@alpha.test")
        runCurrent()
        assertEquals(1, bridge.recordedSignInCalls.count { it.first.startsWith("start") })
        result.complete("""{"attempt":73,"verdict":"factor-asked","factors":["sms"]}""")
        advanceUntilIdle()
        assertFalse(returned)
        assertTrue(bridge.recordedSignInCalls.none { it.first == "sendFactorCode" })
        assertEquals(73, SettingsJson.parseObject(bridge.recordedSignInCalls.single { it.first == "cancel" }.second)?.int("attempt"))
        assertFalse(controller.state.value.emailSignIn.active)
        assertFalse(controller.state.value.awaitingSignInReturn)
        assertNull(controller.state.value.busyAction)
        assertTrue(controller.state.value.canSkipSignIn)
        controller.close()
    }

    // spec/app/account/signIn.md, "Story: Change my mind"
    @Test
    fun readinessChangesDoNotStrandAnAbandonedGoogleChallengeOrCancelAReplacement() = runTest {
        for (scenario in listOf("closed", "new session", "new form", "different owner")) {
            val result = CompletableDeferred<String>()
            var owner = "original"
            val bridge = FakeSettingsPlatformBridge().apply {
                signInHandler = { operation, _ ->
                    when (operation) {
                        "status" -> """{"account":{"signedIn":false,"userId":"$owner"},"methodsKnown":true,"google":true}"""
                        "startGoogle" -> result.await()
                        "cancel" -> """{"cancelled":true}"""
                        else -> error("Unexpected sign-in call: $operation")
                    }
                }
            }
            val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
            controller.start()
            runCurrent()
            controller.startGoogleSignIn()
            runCurrent()
            assertTrue(controller.state.value.awaitingSignInReturn)
            bridge.emitPlatformEvent("signInReadinessChanged",
                """{"environment":"production","methodsKnown":true,"google":true,"email":true}""")
            runCurrent()
            assertTrue(controller.state.value.signIn.emailEnabled)
            controller.closeEmailSignInForm()
            when (scenario) {
                "new session" -> bridge.residentSession.value = bridge.session(2)
                "new form" -> controller.openEmailSignInForm()
                "different owner" -> {
                    owner = "replacement"
                    controller.refresh(force = true)
                    runCurrent()
                    assertEquals(owner, controller.state.value.signIn.userId)
                }
            }
            result.complete("""{"attempt":73,"verdict":"factor-asked","factors":["sms"]}""")
            advanceUntilIdle()
            assertTrue(bridge.recordedSignInCalls.none { it.first == "sendFactorCode" })
            val cancelled = bridge.recordedSignInCalls.filter { it.first == "cancel" }
            if (scenario == "closed") assertEquals(73, SettingsJson.parseObject(cancelled.single().second)?.int("attempt"))
            else assertTrue(cancelled.isEmpty())
            assertEquals(scenario == "new form", controller.state.value.emailSignIn.active)
            assertNull(controller.state.value.emailSignIn.attemptId)
            controller.close()
        }
    }

    // spec/app/account/signIn.md, "Story: Choose how to sign in"
    @Test
    fun readinessUpdatesOnlyAvailableMethodsAndDoesNotRestartAnAttempt() = runTest {
        val bridge = FakeSettingsPlatformBridge().apply {
            signInHandler = { operation, _ ->
                when (operation) {
                    "status" -> """{"account":{"signedIn":false},"methodsKnown":true,"email":true,"sms":false,"google":false}"""
                    "startEmail" -> """{"attempt":72,"verdict":"code-on-its-way"}"""
                    else -> null
                }
            }
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
        controller.start()
        advanceUntilIdle()
        controller.startEmailSignIn("new@alpha.test")
        advanceUntilIdle()
        val receipt = controller.state.value.emailSignIn
        val ready = """{"environment":"production","methodsKnown":true,"google":true,"email":true,"sms":false}"""
        bridge.emitPlatformEvent("signInReadinessChanged", ready.replace("production", "staging"))
        advanceUntilIdle()
        assertFalse(controller.state.value.signIn.googleEnabled)
        bridge.emitPlatformEvent("signInReadinessChanged", ready)
        advanceUntilIdle()
        assertTrue(controller.state.value.signIn.googleEnabled)
        assertEquals(receipt, controller.state.value.emailSignIn)
        assertEquals(1, bridge.recordedSignInCalls.count { it.first.startsWith("start") })
        controller.close()
    }

    // spec/app/account/signIn.md, "Story: Sign in with Google"
    @Test
    fun malformedGoogleChallengesNeverDispatchSms() = runTest {
        for (receipt in listOf(
            """{"verdict":"factor-asked","factors":["sms"]}""",
            """{"attempt":0,"verdict":"factor-asked","factors":["sms"]}""",
            """{"attempt":4294967297,"verdict":"factor-asked","factors":["sms"]}""",
            """{"attempt":73,"verdict":"factor-asked","factors":["other"]}""",
            """{"attempt":73,"verdict":"factor-asked","factors":["sms"],"success":false}""",
            """{"attempt":73,"verdict":"factor-asked","factors":["sms"],"error":{"code":"unavailable"}}""",
            """{"attempt":73,"verdict":"factor-asked","factors":["sms"],"ok":"false"}""",
        )) {
            val bridge = FakeSettingsPlatformBridge().apply {
                signInHandler = { operation, _ -> if (operation == "startGoogle") receipt else null }
            }
            val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
            controller.startGoogleSignIn()
            advanceUntilIdle()
            assertFalse(controller.state.value.awaitingSignInReturn)
            assertFalse(controller.state.value.errorMessage.isNullOrBlank())
            assertFalse(controller.state.value.emailSignIn.awaitingCode)
            assertTrue(bridge.recordedSignInCalls.none { it.first == "sendFactorCode" })
            controller.close()
        }
    }

    // spec/app/account/signIn.md, "Story: Choose how to sign in"
    @Test
    fun refreshAfterConnectingToWifiRechecksUnavailableMethodsWithoutStartingSignIn() = runTest {
        val bridge = FakeSettingsPlatformBridge().apply {
            signInHandler = { operation, args ->
                if (operation == "status") {
                    val ready = SettingsJson.parseObject(args)?.bool("retry") == true
                    """{"environment":"production","methodsKnown":$ready,"email":$ready,"sms":false,"google":$ready,"account":{"signedIn":false}}"""
                } else null
            }
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
        controller.start()
        advanceUntilIdle()
        assertFalse(controller.state.value.signIn.googleEnabled)
        controller.refresh(force = true)
        advanceUntilIdle()
        assertTrue(controller.state.value.signIn.googleEnabled)
        assertTrue(controller.state.value.signIn.emailEnabled)
        assertTrue(bridge.recordedSignInCalls.none { it.first.startsWith("start") })
        controller.close()
    }

    // spec/app/account/signIn.md, "Story: Pass a second check"
    @Test
    fun authenticatorChallengeKeepsTheAttemptAndExpiresBackToEmail() = runTest {
        var attempt = 31
        val bridge = FakeSettingsPlatformBridge().apply {
            signInHandler = { method, args ->
                when (method) {
                    "startEmail" -> """{"attempt":$attempt,"verdict":"code-on-its-way"}"""
                    "verify" -> {
                        val request = SettingsJson.parseObject(args)
                        assertEquals(attempt, request?.int("attempt"))
                        if (request?.str("code") == "123456") {
                            assertNull(request.str("method"))
                            """{"attempt":$attempt,"verdict":"factor-asked","factors":["sms","totp"]}"""
                        } else {
                            assertEquals("totp", request?.str("method"))
                            """{"attempt":$attempt,"verdict":"ended","problem":"expired"}"""
                        }
                    }
                    else -> null
                }
            }
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
        controller.startEmailSignIn("owner@alpha.test")
        advanceUntilIdle()
        controller.verifyEmailCode("123456")
        advanceUntilIdle()
        val second = controller.state.value.emailSignIn
        assertTrue(second.awaitingSecondFactor && second.awaitingCode)
        assertEquals("totp", second.secondFactorMethod)
        assertTrue(bridge.recordedSignInCalls.none { it.first == "sendFactorCode" })
        controller.verifyEmailCode("999888")
        advanceUntilIdle()
        assertNull(controller.state.value.emailSignIn.attemptId)
        attempt++
        controller.startEmailSignIn("owner@alpha.test")
        advanceUntilIdle()
        val restarted = controller.state.value.emailSignIn
        assertEquals(attempt, restarted.attemptId)
        assertTrue(restarted.awaitingCode)
        assertFalse(restarted.awaitingSecondFactor)
        controller.close()
    }

    // spec/app/account/signIn.md, "Story: Sign in with a code"
    @Test
    fun anUnrecognizedVerificationReplyCannotCompleteSignIn() = runTest {
        for (reply in listOf("""{"ok":true}""", """{"verdict":"pending"}""", """{"verdict":"signed-in-as","attempt":88}""")) {
            val bridge = FakeSettingsPlatformBridge().apply {
                signInHandler = { method, _ ->
                    when (method) {
                        "startEmail" -> """{"attempt":89,"verdict":"code-on-its-way"}"""
                        "verify" -> reply
                        else -> null
                    }
                }
            }
            val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
            controller.startEmailSignIn("owner@alpha.test")
            advanceUntilIdle()
            controller.verifyEmailCode("123456")
            advanceUntilIdle()
            val state = controller.state.value
            assertTrue(state.emailSignIn.active)
            assertFalse(state.emailSignIn.busy)
            assertFalse(state.emailSignIn.feedback.isNullOrBlank())
            assertFalse(state.isSignedIn)
            assertNull(state.statusMessage)
            controller.close()
        }
    }

    @Test
    fun elizaSignInMethodNamesSecondFactorRetryCancelAndSignedOutPolicySuppression() = runTest {
        val allowedMethods = setOf(
            "status",
            "serviceInfo",
            "startEmail",
            "startPhone",
            "startGoogle",
            "reauthenticate",
            "upgradeMailLease",
            "cancelMailLeaseUpgrade",
            "resend",
            "verify",
            "sendFactorCode",
            "cancel",
            "signOut",
        )
        val dispatcher = StandardTestDispatcher(testScheduler)
        var signedIn = false
        var verifyStage = 0
        val bridge = FakeSettingsPlatformBridge().apply {
            signInHandler = { method, args ->
                assertTrue("Unexpected ElizaSignIn method: $method", method in allowedMethods)
                val parsed = SettingsJson.parseObject(args)
                when (method) {
                    "status" -> if (signedIn) {
                        """{"ok":true,"signedIn":true,"credentialId":"cred-otp","account":{"signedIn":true,"userId":"u-otp","organizationId":"org-1","credentialId":"cred-otp"}}"""
                    } else {
                        """{"ok":true,"signedIn":false,"email":true,"google":false,"account":{"signedIn":false}}"""
                    }
                    "startEmail" -> """{"request":1,"attempt":42,"verdict":"code-on-its-way"}"""
                    "verify" -> {
                        assertEquals(42, parsed?.int("attempt"))
                        when (verifyStage++) {
                            0 -> """{"request":2,"attempt":42,"verdict":"try-again","retry":"wrong-code"}"""
                            1 -> """{"request":3,"attempt":42,"verdict":"factor-asked","factors":["sms"]}"""
                            else -> {
                                assertEquals("sms", parsed?.str("method"))
                                assertEquals("999888", parsed?.str("code"))
                                signedIn = true
                                """{"request":4,"attempt":42,"verdict":"signed-in-as","credentialId":"cred-otp","google":"not-requested"}"""
                            }
                        }
                    }
                    "sendFactorCode" -> {
                        assertEquals(42, parsed?.int("attempt"))
                        """{"attempt":42}"""
                    }
                    "cancel" -> {
                        assertEquals(42, parsed?.int("attempt"))
                        """{"cancelled":true}"""
                    }
                    else -> """{"ok":true}"""
                }
            }
            cloudHandler = { _, _, _, _, _ ->
                if (!signedIn) {
                    SettingsBrokerReply(status = 0, errorCode = "not-listed", errorMessage = "Cloud route not permitted")
                } else {
                    SettingsBrokerReply(
                        status = 200,
                        body = """{"data":{"id":"u-otp","email":"owner@alpha.test","name":"Owner"}}""",
                    )
                }
            }
        }

        val controller = AccountBillingController(bridge = bridge, dispatcher = dispatcher, retryDelayMs = 0L)
        controller.refresh()
        advanceUntilIdle()
        assertFalse(controller.state.value.isSignedIn)
        assertNull(controller.state.value.cloudPolicyNotice)
        assertTrue(bridge.recordedCloudCalls.isEmpty())

        controller.openSignIn()
        advanceUntilIdle()
        assertTrue(controller.state.value.emailSignIn.active)
        assertTrue(bridge.recordedSignInCalls.none { it.first == "openSignIn" })

        controller.startEmailSignIn("owner@alpha.test")
        advanceUntilIdle()
        assertEquals(42, controller.state.value.emailSignIn.attemptId)
        assertTrue(controller.state.value.emailSignIn.awaitingCode)

        controller.closeEmailSignInForm()
        advanceUntilIdle()
        assertFalse(controller.state.value.emailSignIn.active)
        assertTrue(bridge.recordedSignInCalls.any { it.first == "cancel" })
        assertTrue(bridge.recordedSignInCalls.none { it.first == "cancelAttempt" })

        controller.openEmailSignInForm()
        controller.startEmailSignIn("owner@alpha.test")
        advanceUntilIdle()

        controller.verifyEmailCode("000000")
        advanceUntilIdle()
        assertFalse(controller.state.value.isSignedIn)
        assertTrue(controller.state.value.emailSignIn.awaitingCode)
        assertTrue(controller.state.value.emailSignIn.feedback.orEmpty().contains("Incorrect verification code"))
        assertTrue(bridge.recordedSignInCalls.none { it.first == "verifyCode" })

        controller.verifyEmailCode("123456")
        advanceUntilIdle()
        assertFalse(controller.state.value.isSignedIn)
        assertTrue(controller.state.value.emailSignIn.awaitingSecondFactor)
        assertEquals("sms", controller.state.value.emailSignIn.secondFactorMethod)
        assertTrue(bridge.recordedSignInCalls.any { it.first == "sendFactorCode" })

        controller.verifyEmailCode("999888")
        advanceUntilIdle()
        assertTrue(controller.state.value.isSignedIn)
        assertFalse(controller.state.value.emailSignIn.active)
        assertEquals("owner@alpha.test", controller.state.value.profile?.email)
        assertTrue(bridge.recordedSignInCalls.all { it.first in allowedMethods })
        controller.close()
    }

    // spec/app/account/billing.md, "Story: Pay in the browser"; spec/app/account/billing.md, "Story: Keep billing to its sign-in"
    @Test
    fun billingReturnConfirmsCheckoutSessionExactlyOnceAndFallsBackOnResume() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var activePlan = "free"
        var checkoutCounter = 0
        val confirmBodies = mutableListOf<String>()
        val bridge = FakeSettingsPlatformBridge().apply {
            signInHandler = { method, _ ->
                if (method == "status") {
                    """{"ok":true,"signedIn":true,"credentialId":"cred-bill","account":{"signedIn":true,"userId":"u1","organizationId":"o1","credentialId":"cred-bill"}}"""
                } else {
                    """{"ok":true}"""
                }
            }
            corePluginHandler = { plugin, method, args ->
                when (plugin to method) {
                    "ElizaCloud" to "openExternal" -> {
                        val url = SettingsJson.parseObject(args)?.str("url")
                        if (url != null) openedUrls.add(url)
                        CorePluginReply(ok = true, result = SettingsJson.parseObject("""{"opened":true}"""))
                    }
                    "AlphaDevice" to "takeBillingReturn" -> CorePluginReply(
                        ok = true,
                        result = SettingsJson.parseObject("""{"session":null}"""),
                    )
                    else -> CorePluginReply(ok = false)
                }
            }
            cloudHandler = { method, path, _, _, body ->
                when (method to path) {
                    "GET" to "/api/v1/user" -> SettingsBrokerReply(
                        status = 200,
                        body = """{"data":{"id":"u1","email":"bill@alpha.test","name":"Bill","organization_id":"o1"}}""",
                    )
                    "GET" to "/api/v1/billing/limits" -> SettingsBrokerReply(
                        status = 200,
                        body = if (activePlan == "free") freePlan else """{"data":{"account":{"status":"active"},"balance":{"usdMicros":0},"plan":{"key":"$activePlan","source":"subscription"}}}""",
                    )
                    "GET" to "/api/v1/subscriptions/plans" -> SettingsBrokerReply(status = 200, body = availablePlans)
                    "POST" to "/api/v1/subscriptions/checkout" -> {
                        checkoutCounter += 1
                        val sid = if (checkoutCounter == 1) "cs_test_event_123" else "cs_test_resume_456"
                        SettingsBrokerReply(
                            status = 200,
                            body = """{"status":"open","commandId":"cmd_$checkoutCounter","sessionId":"$sid","checkoutUrl":"https://checkout.stripe.com/c/pay/$sid","expiresAt":2000}""",
                        )
                    }
                    "POST" to "/api/v1/subscriptions/checkout/confirm" -> {
                        confirmBodies.add(body.orEmpty())
                        activePlan = if (checkoutCounter == 1) "plus_monthly" else "pro_monthly"
                        SettingsBrokerReply(status = 200, body = """{"status":"completed","commandId":"cmd_$checkoutCounter"}""")
                    }
                    else -> SettingsBrokerReply(status = 200, body = "{}")
                }
            }
        }

        val controller = AccountBillingController(bridge, dispatcher, retryDelayMs = 0L, clockMs = { 1000L })
        controller.start()
        advanceUntilIdle()
        assertEquals("free", controller.state.value.plan?.planKey)

        controller.chooseBillingPlan("plus_monthly")
        advanceUntilIdle()
        bridge.emitPlatformEvent("billingReturned", """{"session":"cs_other_visit"}""")
        bridge.emitPlatformEvent("billingReturned", """{"session":null}""")
        advanceUntilIdle()
        assertTrue(confirmBodies.isEmpty())
        bridge.emitPlatformEvent("billingReturned", """{"session":"cs_test_event_123"}""")
        bridge.emitPlatformEvent("billingReturned", """{"session":"cs_test_event_123"}""")
        advanceUntilIdle()
        controller.onActivityResumed()
        advanceUntilIdle()

        assertEquals(1, confirmBodies.size)
        assertTrue(confirmBodies[0].contains("cs_test_event_123"))
        assertEquals("plus_monthly", controller.state.value.plan?.planKey)
        assertTrue(controller.state.value.statusMessage.orEmpty().contains("Subscription confirmed"))

        activePlan = "free"
        controller.refresh()
        advanceUntilIdle()
        controller.chooseBillingPlan("pro_monthly")
        advanceUntilIdle()
        controller.onActivityResumed()
        advanceUntilIdle()

        assertEquals(2, confirmBodies.size)
        assertTrue(confirmBodies[1].contains("cs_test_resume_456"))
        assertEquals("pro_monthly", controller.state.value.plan?.planKey)

        activePlan = "free"
        controller.refresh()
        advanceUntilIdle()
        controller.chooseBillingPlan("plus_monthly")
        advanceUntilIdle()
        bridge.signInHandler = { _, _ -> """{"account":{"signedIn":true,"credentialId":"replacement"}}""" }
        bridge.emitPlatformEvent("billingReturned", """{"session":"cs_test_resume_456"}""")
        advanceUntilIdle()
        assertEquals(2, confirmBodies.size)
        assertEquals("replacement", controller.state.value.signIn.credentialId)
        assertNull(controller.state.value.statusMessage)

        controller.chooseBillingPlan("plus_monthly")
        advanceUntilIdle()
        controller.close()
        activePlan = "pro_monthly"
        val restarted = AccountBillingController(bridge, dispatcher, retryDelayMs = 0L)
        restarted.start()
        advanceUntilIdle()
        assertEquals("pro_monthly", restarted.state.value.plan?.planKey)
        activePlan = "plus_monthly"
        bridge.emitPlatformEvent("billingReturned", """{"session":"cs_test_resume_456"}""")
        advanceUntilIdle()
        assertEquals(2, confirmBodies.size)
        assertEquals("plus_monthly", restarted.state.value.plan?.planKey)
        restarted.close()
    }

    // spec/app/account/billing.md, "Story: Pay in the browser"; spec/app/account/billing.md, "Story: Keep billing to its sign-in"
    @Test
    fun onlyAMatchingCloudCommandCanConfirmAnUnexpiredHostedCheckout() = runTest {
        val bridge = freeAccountBridge()
        val cloud = bridge.cloudHandler
        val dispatcher = StandardTestDispatcher(testScheduler)
        var now = 1000L
        val hosted = """{"status":"open","commandId":"cmd","sessionId":"cs_123","checkoutUrl":"https://checkout.stripe.com/c/pay/cs_123","expiresAt":2000}"""
        val completed = """{"status":"completed","commandId":"cmd"}"""
        var start = hosted
        var startFailure: SettingsBrokerReply? = null
        val starts = mutableListOf<String>()
        var userUnavailable = false
        var confirmed = completed
        var confirms = 0
        var planReads = 0
        bridge.cloudHandler = { method, path, query, headers, body ->
            when (path) {
                "/api/v1/subscriptions/checkout" -> {
                    starts.add(requireNotNull(SettingsJson.parseObject(body)?.str("planKey")))
                    startFailure ?: SettingsBrokerReply(status = 200, body = start)
                }
                "/api/v1/subscriptions/checkout/confirm" -> {
                    assertEquals("""{"sessionId":"cs_123"}""", body)
                    confirms++
                    SettingsBrokerReply(status = 200, body = confirmed)
                }
                else -> {
                    if (path == "/api/v1/billing/limits") planReads++
                    if (userUnavailable && path == AccountBillingController.PATH_USER) SettingsBrokerReply(errorCode = "sign-in-required")
                    else cloud(method, path, query, headers, body)
                }
            }
        }
        val controller = AccountBillingController(bridge, dispatcher, clockMs = { now })
        controller.start()
        advanceUntilIdle()
        for (answer in listOf(
            completed, hosted.replace("2000", "1000"), hosted.replace("2000", "2000.5"),
            hosted.replace("2000", "-1"), hosted.replace("2000", "9007199254740992"),
            hosted.replace("checkout.stripe.com", "billing.stripe.com"),
            hosted.replace("checkout.stripe.com", "checkout.stripe.com.example"),
            hosted.replace("commandId", "id"), hosted.replace("cs_123", "invalid"),
            """{"status":"open","sessionId":"cs_123","checkoutUrl":"https://checkout.stripe.com/c/pay/cs_123"}""",
            """{"status":"open","uiMode":"embedded","commandId":"cmd","sessionId":"cs_123","expiresAt":2000}""",
        )) {
            start = answer
            val before = planReads
            controller.chooseBillingPlan("pro_monthly")
            advanceUntilIdle()
            assertTrue(bridge.openedUrls.isEmpty())
            assertEquals(before + 2, planReads) // Check before dispatch and reconcile after the answer.
            assertEquals("free", controller.state.value.plan?.planKey)
            assertFalse(controller.state.value.statusMessage.orEmpty().contains("Subscription confirmed"))
            if (answer != completed && answer != hosted.replace("2000", "1000")) {
                val previous = starts.toList()
                controller.chooseBillingPlan("plus_monthly")
                controller.onActivityResumed()
                advanceUntilIdle()
                assertEquals(previous, starts)
                assertEquals(0, confirms)
                now += 86_400_000L
                controller.onActivityResumed()
                advanceUntilIdle()
                now = 1000L
            }
        }
        start = hosted
        for (failure in listOf(
            SettingsBrokerReply(status = 503), SettingsBrokerReply(status = 429),
            SettingsBrokerReply(errorCode = "timeout"), SettingsBrokerReply(errorCode = "sign-in-required"),
        )) {
            val previous = starts.toList()
            val before = planReads
            startFailure = failure
            controller.chooseBillingPlan("pro_monthly")
            advanceUntilIdle()
            assertEquals(before + 2, planReads) // Check before dispatch and reconcile after the answer.
            startFailure = null
            if (failure.errorCode == "sign-in-required") {
                userUnavailable = true
                controller.onActivityResumed()
                advanceUntilIdle()
                assertNull(controller.state.value.plan)
                userUnavailable = false
                val status = bridge.signInHandler
                bridge.signInHandler = { _, _ -> """{"signedIn":true}""" }
                controller.refresh()
                advanceUntilIdle()
                assertNull(controller.state.value.plan)
                bridge.signInHandler = status
            }
            controller.onActivityResumed()
            advanceUntilIdle()
            assertNotNull(controller.state.value.plan)
            controller.chooseBillingPlan("plus_monthly")
            advanceUntilIdle()
            assertEquals(previous + "pro_monthly", starts)
            assertEquals(0, confirms)
            assertTrue(bridge.openedUrls.isEmpty())
            now += 86_400_000L
            controller.onActivityResumed()
            advanceUntilIdle()
            now = 1000L
        }
        startFailure = SettingsBrokerReply(status = 403)
        controller.chooseBillingPlan("pro_monthly")
        advanceUntilIdle()
        startFailure = null
        controller.chooseBillingPlan("pro_monthly")
        advanceUntilIdle()
        assertEquals(1, bridge.openedUrls.size)
        now = 2000L
        controller.onActivityResumed()
        advanceUntilIdle()
        assertEquals(0, confirms)
        assertTrue(controller.state.value.statusMessage.orEmpty().contains("expired"))

        start = hosted.replace("2000", "100000000")
        controller.chooseBillingPlan("pro_monthly")
        advanceUntilIdle()
        now += 86_400_000L
        controller.onActivityResumed()
        advanceUntilIdle()
        assertEquals(0, confirms)
        assertTrue(controller.state.value.statusMessage.orEmpty().contains("expired"))

        now = 1000L
        start = hosted
        controller.chooseBillingPlan("pro_monthly")
        advanceUntilIdle()
        val original = bridge.openedUrls.size
        for (answer in listOf("""{"status":"paid"}""", completed.replace("cmd", "earlier"), hosted.replace("cs_123", "cs_old"))) {
            confirmed = answer
            val before = confirms
            controller.onActivityResumed()
            advanceUntilIdle()
            assertEquals(before + 1, confirms)
            assertTrue(controller.state.value.statusMessage.orEmpty().contains("Could not confirm"))
            controller.chooseBillingPlan("pro_monthly")
            advanceUntilIdle()
            assertEquals(original, bridge.openedUrls.size)
        }
        confirmed = completed
        controller.onActivityResumed()
        advanceUntilIdle()
        assertTrue(controller.state.value.statusMessage.orEmpty().contains("Subscription confirmed"))

        for (answer in listOf(completed.replace("completed", "stale_intent"), completed.replace("completed", "expired"))) {
            confirmed = answer
            val before = confirms
            controller.chooseBillingPlan("pro_monthly")
            advanceUntilIdle()
            controller.onActivityResumed()
            advanceUntilIdle()
            assertEquals(before + 1, confirms)
            assertFalse(controller.state.value.statusMessage.orEmpty().contains("Subscription confirmed"))
        }
        confirmed = hosted
        controller.chooseBillingPlan("pro_monthly")
        advanceUntilIdle()
        controller.onActivityResumed()
        advanceUntilIdle()
        assertTrue(controller.state.value.statusMessage.orEmpty().contains("pending"))
        val openings = bridge.openedUrls.size
        controller.chooseBillingPlan("pro_monthly")
        advanceUntilIdle()
        assertEquals(openings, bridge.openedUrls.size)
        confirmed = completed
        bridge.emitPlatformEvent("billingReturned", """{"session":"cs_123"}""")
        advanceUntilIdle()
        assertTrue(controller.state.value.statusMessage.orEmpty().contains("Subscription confirmed"))
        controller.close()
    }

    // spec/app/account/billing.md, "Story: Pay in the browser"
    @Test
    fun unopenedCheckoutConfirmsOnceAndKeepsItsNoticeUntilPaid() = runTest {
        val bridge = freeAccountBridge()
        bridge.externalOpenResult = false
        val cloud = bridge.cloudHandler
        val hosted = """{"status":"open","commandId":"cmd","sessionId":"cs_1","checkoutUrl":"https://checkout.stripe.com/c/pay/cs_1","expiresAt":2000}"""
        var answer = hosted
        var confirmations = 0
        bridge.cloudHandler = { method, path, query, headers, body ->
            when (path) {
                AccountBillingController.PATH_SUBSCRIPTION_CHECKOUT -> SettingsBrokerReply(status = 200, body = hosted)
                AccountBillingController.PATH_SUBSCRIPTION_CHECKOUT_CONFIRM -> {
                    confirmations++
                    assertEquals("""{"sessionId":"cs_1"}""", body)
                    SettingsBrokerReply(status = 200, body = answer)
                }
                else -> cloud(method, path, query, headers, body)
            }
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler), clockMs = { 1000L })
        controller.start()
        advanceUntilIdle()
        controller.chooseBillingPlan("pro_monthly")
        advanceUntilIdle()
        assertEquals(1, confirmations)
        assertEquals("Could not open checkout link.", controller.state.value.statusMessage)
        assertTrue(controller.state.value.canCheckPayment)
        bridge.emitPlatformEvent("billingReturned", """{"session":"cs_1"}""")
        controller.chooseBillingPlan("pro_monthly")
        advanceUntilIdle()
        assertEquals(1, confirmations)
        answer = "{}"
        controller.onActivityResumed()
        advanceUntilIdle()
        assertEquals(2, confirmations)
        assertEquals("Could not open checkout link.", controller.state.value.statusMessage)
        answer = """{"status":"completed","commandId":"cmd"}"""
        controller.onActivityResumed()
        advanceUntilIdle()
        assertEquals(3, confirmations)
        assertTrue(controller.state.value.statusMessage.orEmpty().contains("Subscription confirmed"))
        assertFalse(controller.state.value.canCheckPayment)
        assertEquals(1, bridge.openedUrls.size)
        assertEquals(1, bridge.recordedCloudCalls.count { it.second == AccountBillingController.PATH_SUBSCRIPTION_CHECKOUT })
        controller.close()
    }

    // spec/app/account/billing.md, "Story: Pay in the browser"; spec/app/account/billing.md, "Story: Keep billing to its sign-in"
    @Test
    fun checkPaymentConfirmsOnlyTheDisplayedCheckoutAndNeverOpensAnotherPage() = runTest {
        val bridge = freeAccountBridge()
        val cloud = bridge.cloudHandler
        val hosted = """{"status":"open","commandId":"cmd","sessionId":"cs_existing","checkoutUrl":"https://checkout.stripe.com/c/pay/cs_existing","expiresAt":2000}"""
        val reply = CompletableDeferred<Unit>()
        var confirmations = 0
        var now = 1000L
        bridge.cloudHandler = { method, path, query, headers, body ->
            when (path) {
                AccountBillingController.PATH_SUBSCRIPTION_CHECKOUT -> SettingsBrokerReply(status = 200, body = hosted)
                AccountBillingController.PATH_SUBSCRIPTION_CHECKOUT_CONFIRM -> {
                    assertEquals("POST", method)
                    assertEquals("""{"sessionId":"cs_existing"}""", body)
                    confirmations++
                    reply.await()
                    SettingsBrokerReply(status = 200, body = hosted)
                }
                else -> cloud(method, path, query, headers, body)
            }
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler), clockMs = { now })
        controller.start()
        advanceUntilIdle()
        assertFalse(controller.state.value.canCheckPayment)
        controller.chooseBillingPlan("plus_monthly")
        advanceUntilIdle()
        val previous = controller.state.value
        val read = bridge.signInHandler
        bridge.signInHandler = { method, args ->
            read(method, args)?.replace("\"ok\":true", "\"ok\":true,\"google\":false")
        }
        controller.refresh(force = true)
        advanceUntilIdle()
        controller.checkPayment(previous)
        advanceUntilIdle()
        assertEquals(0, confirmations)
        val shown = controller.state.value
        assertFalse(shown.signIn.googleEnabled)
        assertTrue(shown.canCheckPayment)
        controller.checkPayment(shown)
        controller.checkPayment(shown)
        runCurrent()
        assertFalse(controller.state.value.canCheckPayment)
        controller.onActivityResumed()
        runCurrent()
        assertEquals(1, confirmations)
        reply.complete(Unit)
        advanceUntilIdle()
        val checked = controller.state.value
        assertTrue(checked.canCheckPayment)
        assertFalse(checked.canChoosePlan(checked.offers.first()))
        controller.checkPayment(shown)
        advanceUntilIdle()
        assertEquals(1, confirmations)
        now = 2000L
        controller.checkPayment(checked)
        advanceUntilIdle()
        assertEquals(1, confirmations)
        assertFalse(controller.state.value.canCheckPayment)
        assertEquals(1, bridge.openedUrls.size)
        assertEquals(1, bridge.recordedCloudCalls.count { it.second == AccountBillingController.PATH_SUBSCRIPTION_CHECKOUT })
        controller.close()
    }

    // spec/app/account/billing.md, "Story: Pay in the browser"; spec/app/account/billing.md, "Story: Keep billing to its sign-in"
    @Test
    fun uncertainConfirmationNeedsACurrentPlanBeforeRecheckingAndCannotCrossOwners() = runTest {
        val bridge = freeAccountBridge()
        val cloud = bridge.cloudHandler
        val opening = CompletableDeferred<Unit>()
        val complete = CompletableDeferred<Unit>()
        bridge.corePluginHandler = { _, method, _ ->
            if (method == "openExternal") opening.await()
            CorePluginReply(ok = false)
        }
        var confirmations = 0
        var invalidPlan = false
        bridge.cloudHandler = { method, path, query, headers, body ->
            when {
                path == AccountBillingController.PATH_SUBSCRIPTION_CHECKOUT -> SettingsBrokerReply(
                    status = 200,
                    body = """{"status":"open","commandId":"cmd","sessionId":"cs_1","checkoutUrl":"https://checkout.stripe.com/c/pay/cs_1","expiresAt":2000}""",
                )
                path == AccountBillingController.PATH_SUBSCRIPTION_CHECKOUT_CONFIRM -> {
                    confirmations++
                    assertEquals("""{"sessionId":"cs_1"}""", body)
                    if (confirmations == 1) SettingsBrokerReply(status = 503, body = "{}")
                    else {
                        complete.await()
                        SettingsBrokerReply(status = 200, body = """{"status":"completed","commandId":"cmd"}""")
                    }
                }
                path == AccountBillingController.PATH_BILLING_LIMITS && invalidPlan ->
                    SettingsBrokerReply(status = 200, body = """{"data":{"plan":{}}}""")
                else -> cloud(method, path, query, headers, body)
            }
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler), clockMs = { 1000L })
        controller.start()
        advanceUntilIdle()
        controller.chooseBillingPlan("pro_monthly")
        advanceUntilIdle()
        invalidPlan = true
        bridge.emitPlatformEvent("billingReturned", """{"session":"cs_1"}""")
        runCurrent()
        assertEquals(0, confirmations)
        opening.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, confirmations)
        assertNull(controller.state.value.plan)
        assertFalse(controller.state.value.canCheckPayment)
        controller.checkPayment(controller.state.value)
        advanceUntilIdle()
        assertEquals(1, confirmations)
        controller.onActivityResumed()
        advanceUntilIdle()
        assertEquals(1, confirmations)
        invalidPlan = false
        controller.onActivityResumed()
        advanceUntilIdle()
        assertNotNull(controller.state.value.plan)
        assertTrue(controller.state.value.canCheckPayment)
        bridge.emitPlatformEvent("billingReturned", """{"session":"cs_1"}""")
        controller.chooseBillingPlan("pro_monthly")
        advanceUntilIdle()
        assertEquals(1, confirmations)
        controller.onActivityResumed()
        runCurrent()
        assertEquals(2, confirmations)
        controller.onActivityResumed()
        controller.chooseBillingPlan("pro_monthly")
        bridge.signInHandler = { _, _ -> """{"account":{"signedIn":true,"credentialId":"replacement"}}""" }
        complete.complete(Unit)
        advanceUntilIdle()
        assertEquals(2, confirmations)
        assertEquals("replacement", controller.state.value.signIn.credentialId)
        assertFalse(controller.state.value.canCheckPayment)
        assertNull(controller.state.value.statusMessage)
        assertEquals(1, bridge.openedUrls.size)
        assertEquals(1, bridge.recordedCloudCalls.count { it.second == AccountBillingController.PATH_SUBSCRIPTION_CHECKOUT })
        controller.close()
    }

    // spec/app/account/google.md, "The accounts are read again on the owner's request, one read at a time, and only the newest read is taken"
    @Test
    fun googleAccountReadsRequireAConfirmedCredential() = runTest {
        val bridge = populatedAccountBridge()
        bridge.signInHandler = { _, _ ->
            """{"ok":true,"signedIn":true,"account":{"signedIn":true,"userId":"user-1","organizationId":"org-1"}}"""
        }
        val controller = AccountBillingController(bridge, StandardTestDispatcher(testScheduler), retryDelayMs = 0L)
        controller.refresh()
        advanceUntilIdle()
        assertTrue(bridge.recordedCloudCredPairs.none { it.first.startsWith("/api/v1/eliza/google/") })
        assertTrue(controller.state.value.googleAccounts.isEmpty())
        assertFalse(controller.state.value.googleAccountsKnown)
        controller.close()
    }

    // spec/app/account/google.md, "The accounts are read again on the owner's request, one read at a time, and only the newest read is taken"
    @Test
    fun googleAccountReadsPinTheSignInForBothListAndFallbackShapes() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val bridge = FakeSettingsPlatformBridge().apply {
            signInHandler = { method, _ ->
                if (method == "status") {
                    """{"ok":true,"signedIn":true,"credentialId":"cred-device-only","account":{"signedIn":true,"userId":"u1","organizationId":"o1","credentialId":"cred-device-only"}}"""
                } else {
                    """{"ok":true}"""
                }
            }
            cloudHandler = { method, path, _, _, _ ->
                when (method to path) {
                    "GET" to "/api/v1/user" -> SettingsBrokerReply(
                        status = 200,
                        body = """{"data":{"id":"u1","email":"nubs@elizaresearch.ai","name":"Nubs","organization_id":"o1"}}""",
                    )
                    "GET" to "/api/v1/eliza/google/accounts" -> SettingsBrokerReply(
                        status = 200,
                        body = "[]",
                    )
                    "GET" to "/api/v1/eliza/google/status" -> SettingsBrokerReply(
                        status = 200,
                        body = """{"data":{"connected":true,"connectionId":"conn-1","identity":{"email":"nubs@elizaresearch.ai"},"grantedCapabilities":["google.gmail.triage","google.gmail.mailbox","google.calendar.read"]}}""",
                    )
                    "POST" to "/api/v1/eliza/google/connect/initiate" -> SettingsBrokerReply(
                        status = 200,
                        body = """{"authUrl":"https://accounts.google.com/o/oauth2/v2/auth?client_id=alpha"}""",
                    )
                    "POST" to "/api/v1/eliza/google/disconnect" -> SettingsBrokerReply(
                        status = 200,
                        body = """{"ok":true}""",
                    )
                    else -> SettingsBrokerReply(status = 200, body = "{}")
                }
            }
        }

        val controller = AccountBillingController(
            bridge = bridge,
            dispatcher = dispatcher,
            idempotencyKeyProvider = { "state-1" },
            retryDelayMs = 0L,
        )
        controller.start()
        advanceUntilIdle()

        assertEquals(listOf("nubs@elizaresearch.ai"), controller.state.value.googleAccounts.map { it.email })
        assertTrue(controller.state.value.googleAccounts.first().canReadMail)
        assertTrue(controller.state.value.googleAccounts.first().canUseCalendar)
        val drive = AccountBillingController.parseGoogleAccounts(
            """[{"connected":true,"connectionId":"drv","grantedCapabilities":["google.drive.write"]}]""",
        ).single()
        assertTrue(drive.canReadDrive)
        assertTrue(drive.canManageDrive)
        assertFalse(drive.canReadMail)

        controller.connectGoogleAccount()
        advanceUntilIdle()
        controller.onActivityResumed()
        advanceUntilIdle()
        controller.disconnectGoogleAccount("conn-1")
        advanceUntilIdle()

        val googleCreds = bridge.recordedCloudCredPairs.filter { it.first.startsWith("/api/v1/eliza/google/") }
        assertTrue(googleCreds.map { it.first }.containsAll(
            listOf(
                "/api/v1/eliza/google/accounts",
                "/api/v1/eliza/google/status",
                "/api/v1/eliza/google/connect/initiate",
                "/api/v1/eliza/google/disconnect",
            ),
        ))
        assertTrue(googleCreds.all { (path, credential) ->
            if (path == AccountBillingController.PATH_GOOGLE_CONNECT_INITIATE) credential == null else credential == "cred-device-only"
        })
        val userCred = bridge.recordedCloudCredPairs.first { it.first == "/api/v1/user" }.second
        assertEquals("cred-device-only", userCred)

        val wrappedAccounts = AccountBillingController.parseGoogleAccounts(
            """{"data":{"connections":[{"connected":true,"connectionId":"c-2","email":"team@alpha.test","grantedCapabilities":["google.gmail.send"]}]}}""",
        )
        assertEquals(1, wrappedAccounts.size)
        assertEquals("team@alpha.test", wrappedAccounts.first().email)
        assertTrue(wrappedAccounts.first().canSendMail)
        controller.close()
    }
}

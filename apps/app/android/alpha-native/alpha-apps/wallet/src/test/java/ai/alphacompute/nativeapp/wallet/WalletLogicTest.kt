package ai.alphacompute.nativeapp.wallet

import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.forSession
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.imePadding
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.InspectableValue
import androidx.compose.ui.platform.isDebugInspectorInfoEnabled
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WalletLogicTest {

    private class FakeWalletAgentBroker(
        var connected: Boolean = true,
        var custody: String = "ready",
        var canHold: Boolean = true,
        var expiresAtMs: Long = 2_000_000_000_000L,
    ) : BinderBrokerProbe {
        override val ownerSession = MutableStateFlow<ResidentSession?>(null)
        val recordedCalls = mutableListOf<Pair<String, String>>()
        val recordedBodies = mutableListOf<String?>()
        var pendingRequestsJson: String = "[]"
        var approvalsRootKey: String = "approvals"
        var approvalsJson: String = "[]"
        var operationsJson: String = "[]"
        var intercept: suspend (BrokerRequestFrame) -> BrokerResponseFrame? = { null }

        override val isConnected: Boolean
            get() = connected

        override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean {
            if (!connected) return false
            onConnected("""{"model":"Gemma 4 E2B"}""")
            return true
        }

        override fun unbind() = Unit

        override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
            recordedCalls += frame.method to frame.path
            recordedBodies += frame.bodyJson
            intercept(frame)?.let { return it }
            return when {
                frame.method == "GET" && frame.path == WalletApiPaths.WALLET -> {
                    BrokerResponseFrame(frame.callId, 200, statusJson())
                }
                frame.method == "POST" && frame.path == WalletApiPaths.WALLET -> {
                    custody = "ready"
                    BrokerResponseFrame(frame.callId, 200, statusJson())
                }
                frame.method == "POST" && frame.path == WalletApiPaths.SWITCH -> {
                    custody = if (frame.bodyJson?.contains("true") == true) "ready" else "off"
                    BrokerResponseFrame(frame.callId, 200, statusJson())
                }
                frame.method == "GET" && frame.path == WalletApiPaths.HOLDINGS -> {
                    BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"holdings":[{"family":"evm","chainId":"1","asset":"native","symbol":"ETH","decimals":18,"atomicUnits":"2500000000000000000"},{"family":"solana","chainId":"mainnet","asset":"native","symbol":"SOL","decimals":9,"atomicUnits":"4000000000"}],"unread":[]}""",
                    )
                }
                frame.method == "GET" && frame.path == WalletApiPaths.REQUESTS -> {
                    BrokerResponseFrame(frame.callId, 200, """{"requests":$pendingRequestsJson}""")
                }
                frame.method == "POST" && frame.path == WalletApiPaths.REQUESTS -> {
                    BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"id":42,"family":"evm","asset":"native","symbol":"ETH","recipient":"0x52908400098527886E0F7030069857D2E4169EE7","amount":"0.5","asker":"owner"}""",
                    )
                }
                frame.method == "POST" && frame.path == WalletApiPaths.reviewRequest(42L) -> {
                    BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"requestId":42,"family":"evm","chainId":"1","asset":"native","network":"Ethereum","account":"0x1111111111111111111111111111111111111111","recipient":"0x52908400098527886E0F7030069857D2E4169EE7","symbol":"ETH","decimals":18,"atomicUnits":"500000000000000000","maximumFee":"21000000000000","feeSymbol":"ETH","feeDecimals":18,"intentId":"intent-42","commitment":"commit-42","expiresAt":$expiresAtMs}""",
                    )
                }
                frame.method == "POST" && frame.path == WalletApiPaths.decideRequest(42L) -> {
                    if (frame.bodyJson?.contains("approve") == true) {
                        operationsJson = """[{"intentId":"intent-42","family":"evm","symbol":"ETH","decimals":18,"atomicUnits":"500000000000000000","recipient":"0x52908400098527886E0F7030069857D2E4169EE7","reservedAt":1764700000000,"status":"pending","operationRef":"0xabc"}]"""
                        BrokerResponseFrame(frame.callId, 200, """{"status":"submitted","operationRef":"0xabc"}""")
                    } else {
                        BrokerResponseFrame(frame.callId, 200, """{"status":"declined"}""")
                    }
                }
                frame.method == "GET" && frame.path == WalletApiPaths.ACTIVITY -> {
                    BrokerResponseFrame(frame.callId, 200, """{"operations":$operationsJson}""")
                }
                frame.method == "GET" && frame.path == WalletApiPaths.APPROVALS_PENDING -> {
                    BrokerResponseFrame(frame.callId, 200, """{"$approvalsRootKey":$approvalsJson}""")
                }
                frame.method == "POST" && frame.path.startsWith("/api/approvals/") -> {
                    approvalsJson = "[]"
                    val rejected = frame.bodyJson?.contains(""""decision":"reject"""") == true
                    val responseJson = if (rejected) {
                        """{"decision":"reject","kind":"rejected","text":"Declined."}"""
                    } else {
                        """{"decision":"approve","kind":"succeeded","text":""}"""
                    }
                    BrokerResponseFrame(frame.callId, 200, responseJson)
                }
                else -> BrokerResponseFrame(frame.callId, 404, """{"error":"not_found"}""")
            }
        }

        private fun statusJson(): String {
            val accounts = if (custody == "none") {
                "[]"
            } else {
                """[{"family":"evm","chainId":"1","address":"0x1111111111111111111111111111111111111111","network":"Ethereum","nativeSymbol":"ETH","nativeDecimals":18,"connected":true,"canSend":${custody == "ready"}},{"family":"solana","chainId":"mainnet","address":"7EcDhSYGxXyscszYEp35KHN8vvw3svAuLKTzXwCFLtV","network":"Solana","nativeSymbol":"SOL","nativeDecimals":9,"connected":true,"canSend":${custody == "ready"}}]"""
            }
            return """{"custody":"$custody","canHold":$canHold,"accounts":$accounts}"""
        }
    }

    private class FakeBiometric(
        var available: Boolean = true,
        var outcome: BiometricGateOutcome = BiometricGateOutcome.AUTHENTICATED,
    ) : WalletBiometricAuthenticator {
        var promptsShown: Int = 0
        var duringPrompt: () -> Unit = {}
        override fun isDeviceBiometricAvailable(): Boolean = available
        override suspend fun authenticate(title: String, subtitle: String): BiometricGateOutcome {
            promptsShown += 1
            duringPrompt()
            return outcome
        }
    }

    @Test
    fun atomicUnitFormattingValidationAndQrCodeGenerationWorkExactly() {
        assertEquals("2.5", WalletUnits.formatAtomicUnits("2500000000000000000", 18))
        assertEquals("4", WalletUnits.formatAtomicUnits("4000000000", 9))
        assertEquals("0", WalletUnits.formatAtomicUnits("0", 18))
        assertEquals("500000000000000000", WalletUnits.parseHumanAmountToAtomic("0.5", 18))
        assertNull(WalletUnits.parseHumanAmountToAtomic("0", 18))
        assertNull(WalletUnits.parseHumanAmountToAtomic("-1.2", 18))
        assertNull(WalletUnits.parseHumanAmountToAtomic("0.1234567890", 9))

        assertTrue(WalletUnits.isValidRecipient(WalletFamily.EVM, "0x52908400098527886E0F7030069857D2E4169EE7"))
        assertFalse(WalletUnits.isValidRecipient(WalletFamily.EVM, "not-an-address"))
        assertTrue(WalletUnits.isValidRecipient(WalletFamily.SOLANA, "7EcDhSYGxXyscszYEp35KHN8vvw3svAuLKTzXwCFLtV"))

        val evmQr = WalletQrGenerator.encode("0x52908400098527886E0F7030069857D2E4169EE7")
        assertEquals(17 + 4 * evmQr.version, evmQr.size)
        assertTrue(evmQr.isDark(0, 0))
        assertTrue(evmQr.isDark(3, 3))
        assertFalse(evmQr.isDark(1, 1))
        assertTrue(evmQr.isDark(evmQr.size - 8, 8))

        val solQr = WalletQrGenerator.encode("7EcDhSYGxXyscszYEp35KHN8vvw3svAuLKTzXwCFLtV")
        assertEquals(17 + 4 * solQr.version, solQr.size)
        assertTrue(solQr.version in 3..5)
    }

    // spec/app/wallet/index.md, "Story: Receive"
    @Test
    fun anotherPhoneCanScanTheReceiveCode() {
        for (address in listOf("0x52908400098527886E0F7030069857D2E4169EE7", "7EcDhSYGxXyscszYEp35KHN8vvw3svAuLKTzXwCFLtV")) {
            val matrix = WalletQrGenerator.encode(address)
            val scale = 6
            val quiet = 2
            val side = (matrix.size + quiet * 2) * scale
            val pixels = IntArray(side * side) { index ->
                val row = index / side / scale - quiet
                val column = index % side / scale - quiet
                val dark = row in 0 until matrix.size && column in 0 until matrix.size && matrix.isDark(row, column)
                if (dark) 0xFF000000.toInt() else -1
            }
            val scanned = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(side, side, pixels))))
            assertEquals(address, scanned.text)
        }
    }

    @Test
    fun unlinkedAndSetupStatesDegradeGracefullyWithoutDummyBalances() = runTest {
        val disconnectedProbe = FakeWalletAgentBroker(connected = false)
        val api = BinderWalletApiClient(probe = disconnectedProbe)
        val store = WalletStore(apiClient = api, biometricAuthenticator = FakeBiometric())

        store.refresh()
        assertEquals(WalletCustody.UNLINKED, store.uiState.value.custody)
        assertTrue(store.uiState.value.holdings.isEmpty())
        assertTrue(store.uiState.value.operations.isEmpty())

        val setupProbe = FakeWalletAgentBroker(connected = true, custody = "none")
        val setupStore = WalletStore(
            apiClient = BinderWalletApiClient(probe = setupProbe),
            biometricAuthenticator = FakeBiometric(),
        )
        setupStore.refresh()
        assertEquals(WalletCustody.NONE, setupStore.uiState.value.custody)
        assertTrue(setupStore.uiState.value.canHold)

        setupStore.createWallet()
        assertEquals(WalletCustody.READY, setupStore.uiState.value.custody)
        assertEquals(2, setupStore.uiState.value.holdings.size)
        assertEquals("2.5 ETH", setupStore.uiState.value.primaryHeroBalanceText)
    }

    @Test
    fun staleWalletApprovalCannotUseTheNewAccountEvenAfterSuccessfulAuthentication() = runTest {
        val probe = FakeWalletAgentBroker()
        fun session(owner: String) = ResidentSession.read("""{"state":"running","ownerScope":"$owner","epoch":7}""")!!
        val original = session("a".repeat(64))
        probe.ownerSession.value = original
        val api = BinderWalletApiClient(probe.forSession(original))
        val biometric = FakeBiometric()
        val store = WalletStore(api, biometric, nowMs = { 1_764_700_000_000L })
        store.refresh()
        assertTrue(store.openTransferReview(42L))
        biometric.duringPrompt = { probe.ownerSession.value = session("b".repeat(64)) }
        assertFalse(store.approveActiveReview())
        assertFalse(api.isAgentLinked)
        assertFalse(store.uiState.value.isDeciding)
        assertFalse(probe.recordedCalls.any { it.second == WalletApiPaths.decideRequest(42L) })
    }

    @Test
    fun agentCannotClaimToOpenUnavailableSheets() {
        val store = WalletStore(BinderWalletApiClient(FakeWalletAgentBroker(false)), FakeBiometric())
        for (sheet in listOf("send", "receive")) {
            var failure: String? = null
            val request = VerifiedAgentOpen("alpha://wallet/$sheet", "claim", 1, null, null) { _, _, _, error ->
                failure = error
            }
            assertFalse(WalletAgentOpenHandler.apply(store, request))
            assertEquals("NotReady", failure)
            assertEquals(WalletSheet.NONE, store.uiState.value.activeSheet)
        }
    }

    @Test
    fun sendFlowRequiresReviewAndBiometricGateAndRespectsExpiry() = runTest {
        var now = 1_764_700_000_000L
        val probe = FakeWalletAgentBroker(connected = true, custody = "ready", expiresAtMs = now + 60_000L)
        val bio = FakeBiometric(available = true, outcome = BiometricGateOutcome.CANCELLED)
        val store = WalletStore(
            apiClient = BinderWalletApiClient(probe = probe),
            biometricAuthenticator = bio,
            nowMs = { now },
        )

        store.refresh()
        store.openSendSheet()
        store.updateSendRecipient("0x52908400098527886E0F7030069857D2E4169EE7")
        store.updateSendAmount("0.5")
        assertTrue(store.submitSendForReview())

        assertEquals(WalletSheet.REVIEW_TRANSFER, store.uiState.value.activeSheet)
        assertNotNull(store.uiState.value.activeReview)
        assertEquals("0.5", store.uiState.value.activeReview!!.formattedAmount)

        assertFalse(store.approveActiveReview())
        assertEquals(1, bio.promptsShown)
        assertFalse(probe.recordedCalls.any { it.second == WalletApiPaths.decideRequest(42L) })

        bio.outcome = BiometricGateOutcome.AUTHENTICATED
        now += 120_000L
        assertFalse(store.approveActiveReview())
        assertTrue(store.uiState.value.errorMessage!!.contains("expired", ignoreCase = true))

        now -= 100_000L
        bio.outcome = BiometricGateOutcome.UNAVAILABLE
        assertFalse(store.approveActiveReview())
        assertFalse(store.uiState.value.isDeciding)
        bio.outcome = BiometricGateOutcome.AUTHENTICATED
        bio.duringPrompt = store::closeSheet
        assertFalse(store.approveActiveReview())
        assertFalse(probe.recordedCalls.any { it.second == WalletApiPaths.decideRequest(42L) })
        bio.duringPrompt = {}
        assertTrue(store.openTransferReview(42L))
        assertTrue(store.approveActiveReview())
        assertEquals(4, bio.promptsShown)
        assertTrue(probe.recordedCalls.any { it.first == "POST" && it.second == WalletApiPaths.decideRequest(42L) })
        assertEquals(WalletSheet.NONE, store.uiState.value.activeSheet)
        assertEquals(1, store.uiState.value.operations.size)
    }

    // spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"
    // spec/app/wallet/index.md, "The agent's requests are shown first, then the owner's own, each exactly as it was asked"
    @Test
    fun agentApprovalsEndpointAndScreenActionsProtectReviewFromBypass() = runTest {
        val probe = FakeWalletAgentBroker(connected = true, custody = "ready").apply {
            approvalsJson = """[{"id":"appr-1","state":"pending","action":"wallet_transfer","revision":"r1","summary":"Send 10 USDC","expiresAt":"2099-01-01T00:00:00Z"},{"id":"appr-cal","state":"pending","action":"schedule_event","revision":"r1","summary":"Lunch"}]"""
            pendingRequestsJson = """[{"id":7,"family":"evm","symbol":"ETH","recipient":"0x52908400098527886E0F7030069857D2E4169EE7","amount":"1","asker":"owner"},{"id":8,"family":"evm","symbol":"ETH","recipient":"0x52908400098527886E0F7030069857D2E4169EE7","amount":"2","asker":"agent"}]"""
        }
        val bio = FakeBiometric(available = true, outcome = BiometricGateOutcome.AUTHENTICATED)
        val store = WalletStore(
            apiClient = BinderWalletApiClient(probe = probe),
            biometricAuthenticator = bio,
        )

        store.refresh()
        assertEquals(1, store.uiState.value.pendingAgentApprovals.size)
        assertEquals("appr-1", store.uiState.value.pendingAgentApprovals.single().id)
        assertEquals(listOf(8L, 7L), store.uiState.value.pendingRequests.map { it.id })

        bio.outcome = BiometricGateOutcome.UNAVAILABLE
        assertFalse(store.resolveAgentApproval(store.uiState.value.pendingAgentApprovals.single(), approve = true))
        assertFalse(probe.recordedCalls.any { it.second == WalletApiPaths.resolveApproval("appr-1") })
        bio.outcome = BiometricGateOutcome.AUTHENTICATED
        assertTrue(store.resolveAgentApproval(store.uiState.value.pendingAgentApprovals.single(), approve = true))
        assertEquals(2, bio.promptsShown)
        val resolveIdx = probe.recordedCalls.indexOfLast { it.second == WalletApiPaths.resolveApproval("appr-1") }
        assertTrue(resolveIdx >= 0)
        val resolveBody = requireNotNull(probe.recordedBodies[resolveIdx])
        assertEquals(
            """{"decision":"approve","revision":"r1"}""",
            resolveBody,
        )

        val assistant = Any()
        val frames = WalletScreenFrames()
        val actions = ScreenActions<Any, WalletScreenFrame> { frames.surface(store, it) }
        val tabs = setOf("Crypto", "Passes & Cards")
        val visible = tabs + "Receive"
        fun current(labels: Set<String> = visible) = frames.capture(store.uiState.value, labels)
        fun offer(labels: Set<String> = visible) = actions.offer(assistant, current(labels))
        fun press(id: String) = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(assistant, current(), id, ScreenInput.Press)
        }
        assertNull(offer(setOf("Receive")))
        val overview = requireNotNull(offer())
        assertEquals(setOf("Passes & Cards", "Receive"), overview.targets.map { it.label }.toSet())
        val stale = overview.targets.single { it.label == "Receive" }.id
        assertEquals("Passes & Cards", requireNotNull(offer(tabs)).targets.single().label)
        assertEquals(false, press(stale).await())
        val passes = press(requireNotNull(offer()).targets.single { it.label == "Passes & Cards" }.id)
        assertFalse(passes.isCompleted)
        assertEquals(WalletSectionTab.PASSES, store.uiState.value.activeTab)
        val back = requireNotNull(offer()).targets.single()
        assertEquals("Crypto", back.label)
        assertEquals(true, passes.await())
        store.openAddPassSheet()
        assertNull(offer())
        assertEquals(false, press(back.id).await())
        assertEquals(WalletSheet.ADD_PASS, store.uiState.value.activeSheet)
        store.closeSheet()
        store.setImportingPass(true)
        assertNull(offer())
        store.setImportingPass(false)
        assertEquals(false, press(back.id).await())
        val crypto = press(requireNotNull(offer()).targets.single { it.label == "Crypto" }.id)
        assertFalse(crypto.isCompleted)
        assertEquals(WalletSectionTab.CRYPTO, store.uiState.value.activeTab)
        val receiveId = requireNotNull(offer()).targets.single { it.label == "Receive" }.id
        assertEquals(true, crypto.await())
        val receive = press(receiveId)
        assertEquals(WalletSheet.RECEIVE, store.uiState.value.activeSheet)
        assertFalse(receive.isCompleted)
        val closeReceive = requireNotNull(offer(setOf("Close receive"))).targets.single()
        assertEquals("Close receive", closeReceive.label)
        assertEquals(true, receive.await())
        assertNull(offer())

        val receiveContext = WalletContextBuilder.fromState(store.uiState.value)
        assertTrue(receiveContext.sensitive)

        val replies = mutableListOf<Pair<Boolean, String?>>()
        val openSend = VerifiedAgentOpen(
            uri = "alpha://wallet/send?amount=0.25",
            claimId = "w-1",
            ticket = 1,
            nonce = "n-1",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies.add(switched to err) },
        )
        assertTrue(WalletAgentOpenHandler.apply(store, openSend))
        assertEquals(WalletSheet.SEND, store.uiState.value.activeSheet)
        assertEquals("0.25", store.uiState.value.sendDraft.amount)
        assertEquals(true to null, replies.last())
        assertNull(offer())

        assertTrue(store.openTransferReview(42L))
        assertNull(offer())
    }

    @Test
    fun failedRefreshNeverPresentsOldFundsAsSpendableOrUnknownBalancesAsZero() = runTest {
        val probe = FakeWalletAgentBroker()
        val store = WalletStore(BinderWalletApiClient(probe), FakeBiometric())
        store.refresh()
        assertTrue(store.uiState.value.canSend)
        assertTrue(store.openTransferReview(42L))
        probe.intercept = { frame ->
            if (frame.path == WalletApiPaths.HOLDINGS) BrokerResponseFrame(frame.callId, 503, "{}") else null
        }
        store.refresh()
        val unavailable = store.uiState.value
        assertEquals("Balance unavailable", unavailable.primaryHeroBalanceText)
        assertTrue(unavailable.accounts.all { it.family in unavailable.unreadFamilies })
        assertFalse(unavailable.canSend)
        assertTrue(unavailable.sendableHoldings.isEmpty())
        assertNull(unavailable.activeReview)
        assertFalse(store.approveActiveReview())
        assertFalse(probe.recordedCalls.any { it.second == WalletApiPaths.decideRequest(42L) })

        probe.intercept = { null }
        store.refresh()
        assertTrue(store.uiState.value.canSend)
        probe.intercept = { frame ->
            if (frame.path == WalletApiPaths.WALLET) BrokerResponseFrame(frame.callId, 403, "{}") else null
        }
        store.refresh()
        val refused = store.uiState.value
        assertFalse(refused.canSend || refused.canReceive)
        assertTrue(refused.accounts.isEmpty())
        assertEquals("Balance unavailable", refused.primaryHeroBalanceText)
        assertNotNull(refused.errorMessage)
        probe.intercept = { frame ->
            if (frame.path == WalletApiPaths.HOLDINGS) {
                BrokerResponseFrame(frame.callId, 200, """{"holdings":[],"unread":[]}""")
            } else null
        }
        store.refresh()
        assertEquals("0 ETH", store.uiState.value.primaryHeroBalanceText)
    }

    @Test
    fun switchWalletOffOnDeclineAndSendValidationWorkWithoutLeakingRequests() = runTest {
        val probe = FakeWalletAgentBroker(connected = true, custody = "ready")
        val store = WalletStore(
            apiClient = BinderWalletApiClient(probe = probe),
            biometricAuthenticator = FakeBiometric(),
        )

        store.refresh()
        store.openSendSheet()
        store.updateSendRecipient("bad-address")
        store.updateSendAmount("0.5")
        assertFalse(store.submitSendForReview())
        assertNotNull(store.uiState.value.sendDraft.error)
        assertFalse(probe.recordedCalls.any { it.first == "POST" && it.second == WalletApiPaths.REQUESTS })

        store.updateSendRecipient("0x52908400098527886E0F7030069857D2E4169EE7")
        store.updateSendAmount("0")
        assertFalse(store.submitSendForReview())
        assertNotNull(store.uiState.value.sendDraft.error)

        store.closeSheet()
        assertTrue(store.declineTransferRequest(42L))
        assertTrue(probe.recordedCalls.any { it.first == "POST" && it.second == WalletApiPaths.decideRequest(42L) })

        store.switchWallet(on = false)
        assertEquals(WalletCustody.OFF, store.uiState.value.custody)
        assertFalse(store.uiState.value.canSend)

        store.switchWallet(on = true)
        assertEquals(WalletCustody.READY, store.uiState.value.custody)
        assertTrue(store.uiState.value.canSend)
    }

    @Test
    fun refreshAndOtherCommandsCannotSupersedeWalletCreationOrSwitch() = runTest {
        for (creating in listOf(true, false)) {
            val probe = FakeWalletAgentBroker(custody = if (creating) "none" else "ready")
            val store = WalletStore(BinderWalletApiClient(probe), FakeBiometric())
            store.refresh()
            val gate = CompletableDeferred<Unit>()
            probe.intercept = { frame ->
                if (frame.method == "POST") gate.await()
                null
            }
            val operation = launch(start = CoroutineStart.UNDISPATCHED) {
                if (creating) store.createWallet() else store.switchWallet(false)
            }
            val busy = store.uiState.value
            assertTrue(busy.isMutatingCustody)
            assertFalse(busy.canReceive || busy.canSend)
            val frames = WalletScreenFrames()
            assertNull(frames.capture(busy, setOf("Crypto", "Passes & Cards", "Receive")))
            val calls = probe.recordedCalls.toList()
            probe.intercept = { null }
            store.refresh()
            store.createWallet()
            store.switchWallet(true)
            assertFalse(store.declineTransferRequest(42))
            assertFalse(store.openTransferReview(42))
            assertEquals(calls, probe.recordedCalls)
            gate.complete(Unit)
            operation.join()
            assertFalse(store.uiState.value.isCryptoBusy)
            assertEquals(if (creating) WalletCustody.READY else WalletCustody.OFF, store.uiState.value.custody)
        }
    }

    @Test
    fun onlyMountedCloseControlsAreAvailableOnReceiveAndUntouchedTransferDrafts() = runTest {
        val probe = FakeWalletAgentBroker()
        val store = WalletStore(BinderWalletApiClient(probe), FakeBiometric())
        store.refresh()
        val frames = WalletScreenFrames()
        val actions = ScreenActions<Any, WalletScreenFrame> { frames.surface(store, it) }
        val caller = Any()
        val overview = setOf("Crypto", "Passes & Cards")
        for (label in listOf("Close receive", "Close transfer draft")) {
            if (label == "Close receive") store.openReceiveSheet() else store.openSendSheet()
            assertNull(frames.capture(store.uiState.value, overview))
            fun current() = frames.capture(store.uiState.value, setOf(label))
            val offer = requireNotNull(actions.offer(caller, current()))
            assertEquals(label, offer.targets.single().label)
            assertFalse(offer.toString().contains("0x"))
            val close = async(start = CoroutineStart.UNDISPATCHED) {
                actions.perform(caller, current(), offer.targets.single().id, ScreenInput.Press)
            }
            assertFalse(close.isCompleted)
            frames.capture(store.uiState.value, overview)
            assertEquals(true, close.await())
        }
        store.openSendSheet()
        fun transfer() = frames.capture(store.uiState.value, setOf("Close transfer draft"))
        val stale = requireNotNull(actions.offer(caller, transfer())).targets.single()
        store.updateSendAmount("0.3")
        assertNull(transfer())
        assertEquals(false, actions.perform(caller, transfer(), stale.id, ScreenInput.Press))
        assertEquals("0.3", store.uiState.value.sendDraft.amount)
        store.updateSendAmount("")
        store.updateSendRecipient("draft")
        assertNull(transfer())
        assertTrue(probe.recordedCalls.all { it.first == "GET" })
    }

    @Test
    fun pendingRefreshBlocksCustodyChangesAndCancelledDetailsCanRetry() = runTest {
        val probe = FakeWalletAgentBroker(custody = "off")
        val store = WalletStore(BinderWalletApiClient(probe), FakeBiometric())
        val status = CompletableDeferred<Unit>()
        probe.intercept = { frame ->
            if (frame.method == "GET") status.await()
            null
        }
        val refresh = launch(start = CoroutineStart.UNDISPATCHED) { store.refresh() }
        assertTrue(store.uiState.value.isLoading)
        store.switchWallet(true)
        store.createWallet()
        assertEquals(listOf("GET" to WalletApiPaths.WALLET), probe.recordedCalls)
        status.complete(Unit)
        refresh.join()
        assertFalse(store.uiState.value.isCryptoBusy)
        val details = CompletableDeferred<Unit>()
        probe.intercept = { frame ->
            if (frame.path == WalletApiPaths.HOLDINGS) details.await()
            null
        }
        val switching = launch(start = CoroutineStart.UNDISPATCHED) { store.switchWallet(true) }
        assertTrue(store.uiState.value.isLoading)
        switching.cancel()
        switching.join()
        assertFalse(store.uiState.value.isCryptoBusy)
        probe.intercept = { null }
        store.refresh()
        assertTrue(store.uiState.value.canSend)
    }

    @Test
    fun failedSwitchAfterDetachCannotOverwriteNewWalletState() = runTest {
        val probe = FakeWalletAgentBroker()
        val store = WalletStore(BinderWalletApiClient(probe), FakeBiometric())
        store.refresh()
        val gate = CompletableDeferred<Unit>()
        probe.intercept = { frame ->
            if (frame.path == WalletApiPaths.SWITCH) {
                gate.await()
                BrokerResponseFrame(frame.callId, 409, """{"error":"stale"}""")
            } else null
        }
        val switching = launch(start = CoroutineStart.UNDISPATCHED) { store.switchWallet(false) }
        assertTrue(store.uiState.value.isMutatingCustody)
        store.detachCrypto()
        store.refresh()
        val fresh = store.uiState.value
        gate.complete(Unit)
        switching.join()
        assertTrue(store.uiState.value === fresh)
        assertFalse(fresh.isCryptoBusy)
        assertTrue(fresh.canSend)
    }

    @Test
    fun removedAssetOrChangedChainNeverSilentlySubstitutesAHolding() = runTest {
        val store = WalletStore(BinderWalletApiClient(FakeWalletAgentBroker()), FakeBiometric())
        store.refresh()
        store.openSendSheet()
        val state = store.uiState.value
        val holding = requireNotNull(WalletStore.resolveSelectedSendHolding(state))
        val other = state.holdings.filterNot { it == holding }
        assertTrue(state.copy(holdings = other).canSend)
        assertNull(WalletStore.resolveSelectedSendHolding(state.copy(holdings = other)))
        assertFalse(state.copy(accounts = state.accounts.filter { it.family == holding.family }, holdings = other).canSend)
        assertFalse(state.copy(holdings = listOf(holding.copy(chainId = "another"))).canSend)
        assertFalse(state.copy(holdings = listOf(holding.copy(atomicUnits = "0"))).canSend)
        assertFalse(state.copy(unreadFamilies = WalletFamily.entries).canSend)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun delayedReviewCannotReopenACancelledSheetOrReplaceANewDraft() = runTest {
        val probe = FakeWalletAgentBroker()
        val store = WalletStore(BinderWalletApiClient(probe), FakeBiometric())
        store.refresh()
        val waiting = CompletableDeferred<Unit>()
        probe.intercept = { frame ->
            if (frame.path == WalletApiPaths.reviewRequest(42)) waiting.await()
            null
        }
        val opening = launch { assertFalse(store.openTransferReview(42)) }
        advanceUntilIdle()
        assertTrue(store.uiState.value.isReviewLoading)
        store.closeSheet()
        store.openSendSheet()
        store.updateSendAmount("0.25")
        waiting.complete(Unit)
        opening.join()
        assertEquals(WalletSheet.SEND, store.uiState.value.activeSheet)
        assertEquals("0.25", store.uiState.value.sendDraft.amount)
        assertNull(store.uiState.value.activeReview)
    }

    @Test
    fun wrongRecipientOrMismatchedDecisionCannotBeReportedAsASuccess() = runTest {
        val probe = FakeWalletAgentBroker()
        val store = WalletStore(BinderWalletApiClient(probe), FakeBiometric())
        store.refresh()
        store.openSendSheet()
        store.updateSendRecipient("0x2222222222222222222222222222222222222222")
        store.updateSendAmount("0.5")
        assertFalse(store.submitSendForReview())
        assertFalse(probe.recordedCalls.any { it.second == WalletApiPaths.reviewRequest(42) })
        assertFalse(store.uiState.value.sendDraft.isSubmitting)
        store.closeSheet()
        assertTrue(store.openTransferReview(42))
        probe.intercept = { frame ->
            if (frame.path == WalletApiPaths.decideRequest(42)) {
                BrokerResponseFrame(frame.callId, 200, """{"status":"declined"}""")
            } else null
        }
        assertFalse(store.approveActiveReview())
        assertFalse(store.uiState.value.isDeciding)
        assertFalse(store.uiState.value.noticeMessage.orEmpty().contains("submitted"))
        assertTrue(store.uiState.value.operations.isEmpty())
    }

    // spec/app/wallet/transfer.md, "A request the agent took is opened for review at once; one it turned down leaves the form open, and an unknown answer closes it"
    // spec/app/wallet/transfer.md, "A decision ends as the agent says: submitted, signed but unresolved, declined, turned down, or unknown"
    @Test
    fun slowTransferAnswersAreAwaitedAndLostOnesAreNeverAskedAgain() = runTest {
        val agent = FakeWalletAgentBroker()
        var answering: suspend () -> Unit = {}
        val probe = object : BinderBrokerProbe by agent {
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long) = withTimeoutOrNull(timeoutMs) {
                agent.request(frame, timeoutMs).also { if (frame.method == "POST") answering() }
            }
        }
        suspend fun opened() = WalletStore(BinderWalletApiClient(probe), FakeBiometric()).apply { refresh() }
        fun WalletStore.draft() {
            openSendSheet()
            updateSendRecipient("0x52908400098527886E0F7030069857D2E4169EE7")
            updateSendAmount("0.5")
        }
        fun WalletStore.waiting() = uiState.value.pendingRequests.map { it.id }

        answering = { delay(40_000) }
        val slow = opened()
        slow.draft()
        assertTrue(slow.submitSendForReview())
        slow.closeSheet()
        assertEquals(listOf(42L), slow.waiting())
        assertTrue(slow.openTransferReview(42L))
        assertTrue(slow.approveActiveReview())
        assertEquals(1, slow.uiState.value.operations.size)

        agent.operationsJson = "[]"
        val lost = opened()
        lost.draft()
        agent.pendingRequestsJson =
            """[{"id":42,"family":"evm","asset":"native","symbol":"ETH","recipient":"0x52908400098527886E0F7030069857D2E4169EE7","amount":"0.5","asker":"owner"}]"""
        answering = { awaitCancellation() }
        assertFalse(lost.submitSendForReview())
        assertEquals(WalletSheet.NONE, lost.uiState.value.activeSheet)
        assertEquals(listOf(42L), lost.waiting())
        val asked = agent.recordedCalls.count { it == "POST" to WalletApiPaths.REQUESTS }
        assertFalse(lost.submitSendForReview())
        assertEquals(asked, agent.recordedCalls.count { it == "POST" to WalletApiPaths.REQUESTS })

        answering = {}
        assertTrue(lost.openTransferReview(42L))
        answering = { awaitCancellation() }
        assertFalse(lost.approveActiveReview())
        assertEquals(WalletSheet.NONE, lost.uiState.value.activeSheet)
        assertNull(lost.uiState.value.activeReview)
        assertNotNull(lost.uiState.value.unsureMessage)
        assertNull(lost.uiState.value.errorMessage)
        assertEquals(1, lost.uiState.value.operations.size)
        agent.intercept = { frame ->
            if (frame.path == WalletApiPaths.ACTIVITY) BrokerResponseFrame(frame.callId, 503, "{}") else null
        }
        lost.refresh()
        assertNotNull(lost.uiState.value.unsureMessage)
        assertNotNull(lost.uiState.value.errorMessage)
        assertTrue(lost.uiState.value.operationsUnread)
        agent.intercept = { null }
        answering = {}
        assertFalse(lost.openTransferReview(42L))
        assertTrue(lost.declineTransferRequest(42L))
        assertNull(lost.uiState.value.unsureMessage)

        answering = { delay(15_000) }
        val resumed = opened()
        resumed.draft()
        agent.intercept = { frame ->
            if (frame.path == WalletApiPaths.HOLDINGS) delay(5_000)
            null
        }
        val asking = async { resumed.submitSendForReview() }
        delay(12_000)
        val duringAsk = launch { resumed.refresh() }
        delay(15_000)
        val duringReview = launch { resumed.refresh() }
        assertTrue(asking.await())
        duringAsk.join()
        duringReview.join()
        assertNotNull(resumed.uiState.value.activeReview)
    }

    // spec/app/wallet/transfer.md, "When Alpha opens again, the form and any review are closed, and an asking or a decision that was sent is unknown"
    @Test
    fun anApprovalCutShortByRotationOrALostSessionIsToldAsUnsureAndSpent() = runTest {
        val probe = FakeWalletAgentBroker()
        probe.pendingRequestsJson =
            """[{"id":42,"family":"evm","asset":"native","symbol":"ETH","recipient":"0x52908400098527886E0F7030069857D2E4169EE7","amount":"0.5","asker":"owner"}]"""
        val store = WalletStore(BinderWalletApiClient(probe), FakeBiometric())
        store.refresh()
        assertTrue(store.openTransferReview(42L))
        probe.intercept = { frame ->
            if (frame.path == WalletApiPaths.decideRequest(42L)) awaitCancellation() else null
        }
        val approving = launch(start = CoroutineStart.UNDISPATCHED) { store.approveActiveReview() }
        assertNull(store.uiState.value.unsureMessage)
        approving.cancel()
        store.detachCrypto()
        approving.join()

        val rebound = WalletStore(BinderWalletApiClient(probe), FakeBiometric(), before = store.uiState.value)
        for (reopened in listOf(store, rebound)) {
            reopened.refresh()
            assertNotNull(reopened.uiState.value.unsureMessage)
            assertEquals(setOf(42L), reopened.uiState.value.spentRequests)
            assertFalse(reopened.openTransferReview(42L))
        }
        rebound.dismissNotice()
        assertNull(rebound.uiState.value.unsureMessage)
    }

    @Test
    fun reviewBindsExactAmountAndFeeWithoutInventingZeroFees() {
        val fixture = """{"requestId":42,"family":"evm","chainId":"1","asset":"native","network":"Ethereum","account":"0x1111111111111111111111111111111111111111","recipient":"0x52908400098527886E0F7030069857D2E4169EE7","symbol":"ETH","decimals":18,"atomicUnits":"1000000000000000001","maximumFee":"3","feeSymbol":"ETH","feeDecimals":18,"intentId":"intent-42","commitment":"commit-42","expiresAt":2000000000000}"""
        val terms = requireNotNull(WalletJsonCodec.parseReviewTerms(fixture))
        assertEquals("1.000000000000000001", terms.formattedAmount)
        assertEquals("0.000000000000000003", terms.formattedMaxFee)
        for (field in listOf("feeDecimals", "maximumFee", "chainId", "asset", "network", "symbol", "commitment")) {
            val incomplete = org.json.JSONObject(fixture).apply { remove(field) }
            assertNull(WalletJsonCodec.parseReviewTerms(incomplete.toString()))
        }
    }

    @Test
    fun holdingsParserPreservesUnreadFamiliesSeparatelyFromZeroBalances() {
        val payload = requireNotNull(
            WalletJsonCodec.parseHoldings(
                """{"holdings":[{"family":"evm","chainId":"1","asset":"native","symbol":"ETH","decimals":18,"atomicUnits":"1000000000000000000"}],"unread":["solana"]}""",
            ),
        )
        assertEquals(1, payload.holdings.size)
        assertEquals("1", payload.holdings.single().formattedAmount)
        assertEquals(listOf(WalletFamily.SOLANA), payload.unreadFamilies)
    }

    @Test
    fun approvalsParserHandlesApprovalsAndProposalsAndResolvePayloadMatchesLiveSchema() = runTest {
        val fromApprovals = WalletJsonCodec.parseApprovals(
            """{"ownerEntityId":"owner-1","approvals":[{"id":"appr-live","state":"pending","action":"wallet_swap","revision":"rev-7","summary":"Swap 0.1 ETH"}]}""",
        )
        assertEquals(1, fromApprovals.size)
        assertEquals("appr-live", fromApprovals.single().id)
        assertEquals("rev-7", fromApprovals.single().revision)

        val fromProposals = WalletJsonCodec.parseApprovals(
            """{"proposals":[{"proposalId":"prop-9","state":"pending","operation":"send_usdc","target":"wallet","description":"Send 25 USDC"}]}""",
        )
        assertEquals(1, fromProposals.size)
        assertEquals("prop-9", fromProposals.single().id)
        assertEquals("Send 25 USDC", fromProposals.single().summary)

        assertEquals(
            """{"decision":"approve","revision":"r1"}""",
            WalletJsonCodec.buildAgentApprovalResolveBody("r1", approve = true),
        )
        assertEquals(
            """{"decision":"reject","revision":"r\"2"}""",
            WalletJsonCodec.buildAgentApprovalResolveBody("""r"2""", approve = false),
        )
        assertEquals(
            """{"decision":"reject","revision":"1"}""",
            WalletJsonCodec.buildAgentApprovalResolveBody("   ", approve = false),
        )

        val probe = FakeWalletAgentBroker(connected = true, custody = "ready").apply {
            approvalsRootKey = "proposals"
            approvalsJson = """[{"id":"appr-2","state":"pending","action":"wallet_transfer","revision":"r2","summary":"Send 5 SOL"}]"""
        }
        val store = WalletStore(
            apiClient = BinderWalletApiClient(probe = probe),
            biometricAuthenticator = FakeBiometric(),
        )
        store.refresh()
        assertEquals(1, store.uiState.value.pendingAgentApprovals.size)
        assertTrue(store.resolveAgentApproval(store.uiState.value.pendingAgentApprovals.single(), approve = false))
        val declineIdx = probe.recordedCalls.indexOfLast { it.second == WalletApiPaths.resolveApproval("appr-2") }
        assertTrue(declineIdx >= 0)
        assertEquals(
            """{"decision":"reject","revision":"r2"}""",
            probe.recordedBodies[declineIdx],
        )
    }

    @Test
    fun qrEncoderSupportsVersionsOneThroughSixWithValidFinderPatterns() {
        val samples = listOf(
            "alpha123",
            "0x11112222333344445555",
            "0x52908400098527886E0F7030069857D2E4169EE7",
            "ethereum:0x52908400098527886E0F7030069857D2E4169EE7?value=1",
            "solana:7EcDhSYGxXyscszYEp35KHN8vvw3svAuLKTzXwCFLtV?amount=2.5&label=Alpha",
            "A".repeat(98),
        )
        samples.forEachIndexed { idx, sample ->
            val matrix = WalletQrGenerator.encode(sample)
            assertEquals(idx + 1, matrix.version)
            assertEquals(17 + 4 * matrix.version, matrix.size)
            assertTrue(matrix.isDark(0, 0))
            assertTrue(matrix.isDark(0, matrix.size - 1))
            assertTrue(matrix.isDark(matrix.size - 1, 0))
            assertTrue(matrix.isDark(matrix.size - 8, 8))
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun uninitializedWalletSuppressesSpuriousConnectionBannerWhilePreservingRealActionAndRpcErrors() = runTest {
        var linked = true
        var nextStatus: WalletApiResult<WalletStatusPayload> = WalletApiResult.Ok(
            WalletStatusPayload(custody = WalletCustody.NONE, canHold = true, accounts = emptyList()),
        )
        var nextCreate: WalletApiResult<WalletStatusPayload> = WalletApiResult.Unavailable("RPC unreachable")
        var statusGate: CompletableDeferred<WalletApiResult<WalletStatusPayload>>? = null

        val fakeClient = object : WalletApiClient {
            override val isAgentLinked: Boolean
                get() = linked

            override suspend fun getStatus(): WalletApiResult<WalletStatusPayload> {
                val gate = statusGate
                if (gate != null) {
                    statusGate = null
                    return gate.await()
                }
                return nextStatus
            }

            override suspend fun createWallet(): WalletApiResult<WalletStatusPayload> = nextCreate

            override suspend fun switchWallet(on: Boolean): WalletApiResult<WalletStatusPayload> = nextStatus

            override suspend fun getHoldings(): WalletApiResult<WalletHoldingsPayload> =
                WalletApiResult.Ok(WalletHoldingsPayload(emptyList(), emptyList()))

            override suspend fun getPendingRequests(): WalletApiResult<List<WalletPendingRequest>> =
                WalletApiResult.Ok(emptyList())

            override suspend fun getActivity(): WalletApiResult<List<WalletOperation>> =
                WalletApiResult.Ok(emptyList())

            override suspend fun submitSendRequest(
                family: WalletFamily,
                asset: String,
                recipient: String,
                amount: String,
            ): WalletApiResult<WalletPendingRequest> = WalletApiResult.Unavailable("Wallet is not connected.")

            override suspend fun openReview(requestId: Long): WalletApiResult<WalletReviewTerms> =
                WalletApiResult.Unavailable("Wallet is not connected.")

            override suspend fun decideTransfer(
                requestId: Long,
                approve: Boolean,
                intentId: String?,
                commitment: String?,
            ): WalletApiResult<String> = WalletApiResult.Unavailable("Wallet is not connected.")

            override suspend fun getPendingAgentApprovals(): WalletApiResult<List<AgentApprovalItem>> =
                WalletApiResult.Ok(emptyList())

            override suspend fun resolveAgentApproval(
                approvalId: String,
                revision: String,
                approve: Boolean,
            ): WalletApiResult<String> = WalletApiResult.Unavailable("Wallet is not connected.")
        }

        val store = WalletStore(apiClient = fakeClient, biometricAuthenticator = FakeBiometric())
        store.refresh()
        assertEquals(WalletCustody.NONE, store.uiState.value.custody)
        assertNull(store.uiState.value.errorMessage)
        assertFalse(shouldShowWalletBanner(WalletSectionTab.CRYPTO, store.uiState.value))

        nextStatus = WalletApiResult.Unavailable("Wallet is not connected.")
        store.refresh()
        assertEquals(WalletCustody.NONE, store.uiState.value.custody)
        assertNull(store.uiState.value.errorMessage)
        assertFalse(shouldShowWalletBanner(WalletSectionTab.CRYPTO, store.uiState.value))

        val slowInitialRefresh = CompletableDeferred<WalletApiResult<WalletStatusPayload>>()
        statusGate = slowInitialRefresh
        val firstJob = launch { store.refresh() }
        nextStatus = WalletApiResult.Ok(
            WalletStatusPayload(custody = WalletCustody.NONE, canHold = true, accounts = emptyList()),
        )
        val secondJob = launch { store.refresh() }
        advanceUntilIdle()
        slowInitialRefresh.complete(WalletApiResult.Unavailable("Wallet is not connected."))
        firstJob.join()
        secondJob.join()
        assertEquals(WalletCustody.NONE, store.uiState.value.custody)
        assertNull(store.uiState.value.errorMessage)
        assertFalse(shouldShowWalletBanner(WalletSectionTab.CRYPTO, store.uiState.value))

        nextCreate = WalletApiResult.Unavailable("Wallet is not connected.")
        store.createWallet()
        assertEquals("Wallet is not connected.", store.uiState.value.errorMessage)
        assertTrue(shouldShowWalletBanner(WalletSectionTab.CRYPTO, store.uiState.value))

        nextStatus = WalletApiResult.Ok(
            WalletStatusPayload(
                custody = WalletCustody.READY,
                canHold = true,
                accounts = listOf(
                    WalletAccount(
                        family = WalletFamily.EVM,
                        address = "0x1111111111111111111111111111111111111111",
                        network = "Ethereum",
                        nativeSymbol = "ETH",
                        nativeDecimals = 18,
                        connected = true,
                        canSend = true,
                    ),
                ),
            ),
        )
        store.refresh()
        assertEquals(WalletCustody.READY, store.uiState.value.custody)
        assertNull(store.uiState.value.errorMessage)

        nextStatus = WalletApiResult.Unavailable("RPC node unreachable.")
        store.refresh()
        assertEquals(WalletCustody.READY, store.uiState.value.custody)
        assertEquals("RPC node unreachable.", store.uiState.value.errorMessage)
        assertTrue(shouldShowWalletBanner(WalletSectionTab.CRYPTO, store.uiState.value))

        linked = false
        store.refresh()
        assertEquals(WalletCustody.UNLINKED, store.uiState.value.custody)
        assertNull(store.uiState.value.errorMessage)
        assertFalse(shouldShowWalletBanner(WalletSectionTab.CRYPTO, store.uiState.value))
    }

    @Test
    fun coldLaunchAgentOpenQueuesSendAndReceiveUntilRefreshCompletesAndFailsWhenIneligible() = runTest {
        val probe = FakeWalletAgentBroker(connected = false, custody = "ready")
        val owner = walletOwner()
        val pending = pendingOpen(owner)
        val store = WalletStore(
            apiClient = BinderWalletApiClient(probe),
            biometricAuthenticator = FakeBiometric(),
        )

        val sendReplies = mutableListOf<Pair<Boolean, String?>>()
        val coldSend = VerifiedAgentOpen(
            uri = "alpha://wallet/send?recipient=0x52908400098527886E0F7030069857D2E4169EE7&amount=0.42",
            claimId = "w-cold-send",
            ticket = 1,
            nonce = "n-cold-send",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> sendReplies += switched to err },
        )
        pending.replace(coldSend)
        pending.deliver(store, owner, owner, loaded = false, resumed = true)
        assertEquals(WalletSheet.NONE, store.uiState.value.activeSheet)
        assertTrue(sendReplies.isEmpty())

        store.refresh()
        pending.deliver(store, owner, owner, loaded = false, resumed = true)
        assertTrue(sendReplies.isEmpty())

        probe.connected = true
        store.refresh()
        pending.deliver(store, owner, owner, loaded = true, resumed = true)
        assertEquals(WalletSheet.SEND, store.uiState.value.activeSheet)
        assertEquals("0x52908400098527886E0F7030069857D2E4169EE7", store.uiState.value.sendDraft.recipient)
        assertEquals("0.42", store.uiState.value.sendDraft.amount)
        assertEquals(listOf(true to null), sendReplies)

        val receiveProbe = FakeWalletAgentBroker(connected = false, custody = "ready")
        val receiveStore = WalletStore(
            apiClient = BinderWalletApiClient(receiveProbe),
            biometricAuthenticator = FakeBiometric(),
        )
        val receiveReplies = mutableListOf<Pair<Boolean, String?>>()
        val coldReceive = VerifiedAgentOpen(
            uri = "alpha://wallet/receive?family=solana",
            claimId = "w-cold-recv",
            ticket = 2,
            nonce = "n-cold-recv",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> receiveReplies += switched to err },
        )
        pending.replace(coldReceive)
        pending.deliver(receiveStore, owner, owner, loaded = false, resumed = true)
        assertTrue(receiveReplies.isEmpty())

        receiveProbe.connected = true
        receiveStore.refresh()
        pending.deliver(receiveStore, owner, owner, loaded = true, resumed = true)
        assertEquals(WalletSheet.RECEIVE, receiveStore.uiState.value.activeSheet)
        assertEquals(WalletFamily.SOLANA, receiveStore.uiState.value.selectedReceiveFamily)
        assertEquals(listOf(true to null), receiveReplies)

        val noneProbe = FakeWalletAgentBroker(connected = false, custody = "none")
        val noneStore = WalletStore(
            apiClient = BinderWalletApiClient(noneProbe),
            biometricAuthenticator = FakeBiometric(),
        )
        val ineligibleReplies = mutableListOf<Pair<Boolean, String?>>()
        val coldIneligible = VerifiedAgentOpen(
            uri = "alpha://wallet/send?amount=1.0",
            claimId = "w-cold-none",
            ticket = 3,
            nonce = "n-cold-none",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> ineligibleReplies += switched to err },
        )
        pending.replace(coldIneligible)
        pending.deliver(noneStore, owner, owner, loaded = false, resumed = true)
        noneProbe.connected = true
        noneStore.refresh()
        pending.deliver(noneStore, owner, owner, loaded = true, resumed = true)
        assertEquals(WalletSheet.NONE, noneStore.uiState.value.activeSheet)
        assertEquals(listOf(false to AlphaAgentOpenContract.FAIL_NOT_READY), ineligibleReplies)
        assertTrue(listOf(probe, receiveProbe, noneProbe).all { p -> p.recordedCalls.all { it.first == "GET" } })
    }

    private fun walletOwner(epoch: Long = 7L) = requireNotNull(
        ResidentSession.read("""{"state":"running","ownerScope":"${"a".repeat(64)}","epoch":$epoch}"""),
    )

    private fun pendingOpen(owner: ResidentSession) = PendingWalletOpen<VerifiedAgentOpen> { request, current ->
        if (current === owner) request else {
            request.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
            null
        }
    }

    // spec/app/wallet/index.md, "Story: Receive"
    @Test
    fun onlyTheDisplayedAddressCanBeCopiedAndARejectedRetryRetiresSuccess() = runTest {
        val broker = FakeWalletAgentBroker()
        val store = WalletStore(BinderWalletApiClient(broker), FakeBiometric())
        store.refresh()
        store.openReceiveSheet(WalletFamily.EVM)
        val first = store.uiState.value
        val evm = requireNotNull(first.receiveAccount).address
        store.selectReceiveFamily(WalletFamily.SOLANA)
        val shown = store.uiState.value
        val solana = requireNotNull(shown.receiveAccount).address
        val writes = mutableListOf<String>()
        val write: (String) -> Boolean = { writes.add(it) }
        store.copyShown(first, evm, { true }, write)
        store.copyShown(shown, evm, { true }, write)
        val owner = walletOwner()
        var resident = owner
        val current = { shown.isForeground(true, owner, resident, store.uiState.value) }
        store.copyShown(shown, solana, current) {
            resident = walletOwner(epoch = 8)
            true
        }
        assertEquals(WalletCopy.READY, store.uiState.value.copyStatus)
        store.copyShown(shown, solana, current, write)
        assertTrue(writes.isEmpty())
        store.copyShown(shown, solana, { true }, write)
        assertEquals(listOf(solana), writes)
        assertEquals(WalletCopy.COPIED, store.uiState.value.copyStatus)
        store.copyShown(store.uiState.value, solana, { true }) { throw SecurityException() }
        assertEquals(WalletCopy.FAILED, store.uiState.value.copyStatus)
        store.hideReceive()
        assertEquals(WalletSheet.NONE, store.uiState.value.activeSheet)
        store.openReceiveSheet(WalletFamily.SOLANA)
        store.copyShown(shown, solana, { true }, write)
        assertEquals(listOf(solana), writes)
        assertEquals(WalletCopy.READY, store.uiState.value.copyStatus)
        val reopened = store.uiState.value
        broker.custody = "none"
        store.refresh()
        store.copyShown(reopened, solana, { true }, write)
        assertEquals(listOf(solana), writes)
        assertTrue(store.uiState.value.accounts.isEmpty())
    }

    @Test
    fun onlyTheCurrentForegroundWalletCanDescribeItsLandingAndReviewConcealsCounts() {
        val owner = walletOwner()
        val session = walletOwner(epoch = 8)
        val state = WalletUiState()
        val frames = WalletScreenFrames()
        val tabs = setOf("Crypto", "Passes & Cards")
        assertTrue(state.isForeground(true, owner, owner, state))
        assertFalse(state.isForeground(false, owner, owner, state))
        assertFalse(state.isForeground(true, owner, session, state))
        assertFalse(state.isForeground(true, owner, null, state))
        assertFalse(state.isForeground(true, null, null, state))
        assertFalse(state.isForeground(true, owner, owner, state.copy()))
        assertFalse(state.requiresSecureWindow)
        val first = requireNotNull(frames.capture(state, tabs))
        frames.leave()
        assertFalse(first === requireNotNull(frames.capture(state, tabs)))
        val transfer = state.copy(activeSheet = WalletSheet.SEND)
        assertNotNull(frames.capture(transfer, setOf(CLOSE_TRANSFER)))
        for (privateState in listOf(
            state.copy(activeSheet = WalletSheet.REVIEW_TRANSFER),
            state.copy(isReviewLoading = true),
            state.copy(isDeciding = true),
            transfer.copy(sendDraft = SendDraftState(recipient = "owner")),
            transfer.copy(sendDraft = SendDraftState(amount = "1")),
        )) {
            assertTrue(privateState.requiresSecureWindow)
            assertNull(frames.capture(privateState, tabs + CLOSE_TRANSFER))
            val snapshot = WalletContextBuilder.fromState(privateState)
            assertTrue(snapshot.sensitive)
            assertTrue(snapshot.metadata.isEmpty())
        }
    }

    @Test
    fun pendingOpenRejectsReplacedCancelledAndStaleOwnersWithoutTouchingDraft() = runTest {
        val owner = walletOwner()
        val probe = FakeWalletAgentBroker()
        val store = WalletStore(BinderWalletApiClient(probe), FakeBiometric())
        store.refresh()
        val pending = pendingOpen(owner)
        val replies = mutableListOf<Pair<String, String?>>()
        fun request(id: String) = VerifiedAgentOpen("alpha://wallet/send?amount=1", id, 1, "nonce", null) {
            claim, _, _, error -> replies += claim to error
        }
        pending.replace(request("replaced"))
        pending.replace(request("cancelled"))
        pending.cancel()
        pending.replace(request("stale"))
        pending.deliver(store, owner, walletOwner(8), loaded = true, resumed = true)
        pending.replace(request("draft"))
        pending.deliver(store, owner, owner, loaded = true, resumed = false)
        assertEquals(3, replies.size)
        assertEquals(WalletSheet.NONE, store.uiState.value.activeSheet)
        store.openSendSheet()
        store.updateSendAmount("0.7")
        pending.deliver(store, owner, owner, loaded = true, resumed = true)
        pending.deliver(store, owner, owner, loaded = true, resumed = true)
        assertEquals("0.7", store.uiState.value.sendDraft.amount)
        assertEquals(listOf("replaced", "cancelled", "stale", "draft").map { it to AlphaAgentOpenContract.FAIL_NOT_READY }, replies)
        assertTrue(probe.recordedCalls.all { it.first == "GET" })
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun warmOpenWaitsForRefreshAndOnlyOpensTheRequestedRouteAndNetwork() = runTest {
        val owner = walletOwner()
        val probe = FakeWalletAgentBroker()
        val store = WalletStore(BinderWalletApiClient(probe), FakeBiometric())
        store.refresh()
        val replies = mutableListOf<Pair<Boolean, String?>>()
        fun request(path: String) = VerifiedAgentOpen("alpha://wallet/$path", path, 1, "nonce", null) {
            _, switched, _, err -> replies += switched to err
        }
        for (path in listOf("receive/extra", "send/confirm", "receive?family=invalid", "send?chain=missing")) {
            assertFalse(WalletAgentOpenHandler.apply(store, request(path)))
            assertEquals(false to AlphaAgentOpenContract.FAIL_ROUTE_REFUSED, replies.last())
            assertEquals(WalletSheet.NONE, store.uiState.value.activeSheet)
        }
        val gate = CompletableDeferred<Unit>()
        probe.intercept = {
            gate.await()
            null
        }
        val job = launch { store.refresh() }
        advanceUntilIdle()
        assertTrue(store.uiState.value.isLoading)
        val pending = pendingOpen(owner)
        pending.replace(request("send?family=solana&amount=1"))
        pending.deliver(store, owner, owner, loaded = true, resumed = true)
        assertEquals(4, replies.size)
        gate.complete(Unit)
        job.join()
        pending.deliver(store, owner, owner, loaded = true, resumed = true)
        assertEquals(true to null, replies.last())
        assertEquals(WalletSheet.SEND, store.uiState.value.activeSheet)
        assertEquals(WalletFamily.SOLANA, WalletStore.resolveSelectedSendHolding(store.uiState.value)?.family)
        assertEquals("1", store.uiState.value.sendDraft.amount)
        assertTrue(probe.recordedCalls.all { it.first == "GET" })
    }

    // spec/app/wallet/transfer.md, "Story: Send"
    // spec/app/wallet/passes.md, "Story: Add or import a pass while rejecting raw payment card numbers"
    @Test
    fun sendAndAddPassSheetModifiersScrollVerticallyWithoutRedundantImePadding() {
        val previousInspector = isDebugInspectorInfoEnabled
        isDebugInspectorInfoEnabled = true
        try {
            fun inspect(modifier: Modifier): List<String> =
                modifier.foldIn(mutableListOf()) { acc, element ->
                    val name = (element as? InspectableValue)?.nameFallback
                    acc.apply { add("${element::class.java.name}:${name.orEmpty()}:$element") }
                }
            assertTrue(inspect(Modifier.imePadding()).any { it.contains(":imePadding:") })

            val outer = object : Modifier.Element {}
            val first = inspect(outer).single()
            val sendElements = inspect(outer.walletSendSheetContent(ScrollState(0)))
            assertEquals(first, sendElements.first())
            assertTrue(sendElements.any { it.contains("Scroll", ignoreCase = true) })
            assertFalse(sendElements.any { it.contains(":imePadding:") })

            val addPassElements = inspect(outer.walletAddPassSheetContent(ScrollState(0)))
            assertEquals(first, addPassElements.first())
            assertTrue(addPassElements.any { it.contains("Scroll", ignoreCase = true) })
            assertFalse(addPassElements.any { it.contains(":imePadding:") })
        } finally {
            isDebugInspectorInfoEnabled = previousInspector
        }
    }
}

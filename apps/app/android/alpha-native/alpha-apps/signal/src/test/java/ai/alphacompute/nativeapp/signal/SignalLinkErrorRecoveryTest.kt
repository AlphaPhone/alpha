package ai.alphacompute.nativeapp.signal

import ai.alphacompute.nativeapp.chatkit.BinderResidentAgentClient
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalLinkErrorRecoveryTest {

    @Test
    fun bridgeErrorStateStopsLinkingFlowClearsStaleQrAndAllowsRetry() = runTest {
        var statusPayload = """{"state":"disconnected","connected":false,"linking":false,"configured":true}"""
        var qrCounter = 0

        val probe = object : SignalAppTest.VerifiedProbe {
            override val isConnected: Boolean = true
            override fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean {
                onConnected("""{"model":"Gemma 4 E2B"}""")
                return true
            }
            override fun unbind() {}
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                return when (frame.path.substringBefore('?')) {
                    "/api/signal/account/status" -> BrokerResponseFrame(frame.callId, 200, statusPayload)
                    "/api/signal/account/sign-in/qr" -> {
                        qrCounter += 1
                        val uri = "sgnl://linkdevice?uuid=u-$qrCounter&pub_key=Key$qrCounter"
                        statusPayload = """{"state":"linking","connected":false,"linking":true,"provisioningUri":"$uri","configured":true}"""
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"provisioningUuid":"u-$qrCounter","provisioningUri":"$uri","deviceName":"Alpha Phone","expiresAt":9999999999999}""",
                        )
                    }
                    else -> BrokerResponseFrame(frame.callId, 404, """{}""")
                }
            }
        }

        val client = BinderResidentAgentClient(probe, "signal-link-err-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))

        store.refreshStatusAndData()
        assertTrue(store.startDeviceLinking())
        assertTrue(store.uiState.value.isLinkingFlow)
        assertFalse(store.uiState.value.hasLinkError)
        assertNotNull(store.uiState.value.activeProvisioningUri)

        statusPayload = """{"state":"error","connected":false,"linking":false,"provisioningUri":null,"error":"ProvisionMessage missing required ACI identity or provisioning code","configured":true}"""
        store.refreshStatusAndData(isBackgroundPoll = true)

        assertFalse(store.uiState.value.isLinkingFlow)
        assertTrue(store.uiState.value.hasLinkError)
        assertNull(store.uiState.value.activeLink)
        assertNull(store.uiState.value.activeProvisioningUri)
        assertEquals(SignalOnboardingChoice.LINK, store.uiState.value.onboardingChoice)
        assertEquals(
            "ProvisionMessage missing required ACI identity or provisioning code",
            store.uiState.value.errorBanner,
        )

        assertTrue(store.startDeviceLinking())
        assertTrue(store.uiState.value.isLinkingFlow)
        assertFalse(store.uiState.value.hasLinkError)
        assertNull(store.uiState.value.errorBanner)
        assertEquals("sgnl://linkdevice?uuid=u-2&pub_key=Key2", store.uiState.value.activeProvisioningUri)
    }

    @Test
    fun authEnvelopeLinkErrorAndExpiredQrStopBackgroundLinkingPoll() = runTest {
        var nowMs = 1_765_000_000_000L
        val expiresAt = nowMs + 60_000L
        var authPayload = """{"configured":true,"now":$nowMs,"auth":{"stage":"LinkSecondaryQr","mode":"LinkedDevice","deviceId":0,"qrExpiresAt":$expiresAt,"trouble":"Fine"},"qrUri":"sgnl://linkdevice?uuid=u1&pub_key=k1"}"""

        val probe = object : SignalAppTest.VerifiedProbe {
            override val isConnected: Boolean = true
            override fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean {
                onConnected("""{"model":"Gemma 4 E2B"}""")
                return true
            }
            override fun unbind() {}
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                return when (frame.path.substringBefore('?')) {
                    "/api/signal/account/status" -> BrokerResponseFrame(frame.callId, 200, authPayload)
                    "/api/signal/account/sign-in/qr" -> BrokerResponseFrame(frame.callId, 200, authPayload)
                    else -> BrokerResponseFrame(frame.callId, 404, """{}""")
                }
            }
        }

        val client = BinderResidentAgentClient(probe, "signal-auth-err-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))

        assertTrue(store.startDeviceLinking())
        assertTrue(store.uiState.value.isLinkingFlow)

        nowMs = expiresAt + 5_000L
        authPayload = """{"configured":true,"now":$nowMs,"auth":{"stage":"LinkSecondaryQr","mode":"LinkedDevice","deviceId":0,"qrExpiresAt":$expiresAt,"trouble":"Fine"},"qrUri":"sgnl://linkdevice?uuid=u1&pub_key=k1"}"""
        store.refreshStatusAndData(isBackgroundPoll = true)
        assertTrue(store.uiState.value.isQrExpired)
        assertFalse(store.uiState.value.isLinkingFlow)

        nowMs = expiresAt - 10_000L
        authPayload = """{"configured":true,"now":$nowMs,"state":"error","error":"Signal device link rejected with HTTP 422","auth":{"stage":"LinkSecondaryQr","mode":"LinkedDevice","deviceId":0,"qrExpiresAt":$expiresAt,"trouble":"Unreachable"},"qrUri":"sgnl://linkdevice?uuid=u1&pub_key=k1"}"""
        store.refreshStatusAndData(isBackgroundPoll = true)

        assertEquals(SignalConnectionState.ERROR, store.uiState.value.status?.state)
        assertNull(store.uiState.value.status?.provisioningUri)
        assertFalse(store.uiState.value.isLinkingFlow)
        assertTrue(store.uiState.value.hasLinkError)
        assertNull(store.uiState.value.activeLink)
        assertEquals("Signal device link rejected with HTTP 422", store.uiState.value.errorBanner)
    }

    @Test
    fun startDeviceLinkingClearsStaleQrExpiredTroubleAndResumesPolling() = runTest {
        var nowMs = 1_765_100_000_000L
        var qrExpiresAt = nowMs + 60_000L
        var trouble = "Fine"
        var stage = "LinkSecondaryQr"
        var qrUri: String? = "sgnl://linkdevice?uuid=u-old&pub_key=k-old"

        val probe = object : SignalAppTest.VerifiedProbe {
            override val isConnected: Boolean = true
            override fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean {
                onConnected("""{"model":"Gemma 4 E2B"}""")
                return true
            }
            override fun unbind() {}
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                val path = frame.path.substringBefore('?')
                if (path == "/api/signal/account/onboarding/cancel") {
                    stage = "ModeChoice"
                    qrExpiresAt = 0L
                }
                return when (path) {
                    "/api/signal/account/status", "/api/signal/account/onboarding/cancel" -> BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"configured":true,"now":$nowMs,"auth":{"stage":"$stage","mode":"LinkedDevice","deviceId":0,"qrExpiresAt":$qrExpiresAt,"trouble":"$trouble"}""" +
                            (if (qrUri != null) ""","qrUri":"$qrUri"}""" else "}"),
                    )
                    "/api/signal/account/sign-in/qr" -> BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"configured":true,"now":$nowMs,"auth":{"stage":"LinkSecondaryQr","mode":"LinkedDevice","deviceId":0,"qrExpiresAt":$qrExpiresAt,"trouble":"Fine"},"qrUri":"$qrUri"}""",
                    )
                    else -> BrokerResponseFrame(frame.callId, 404, """{}""")
                }
            }
        }

        val client = BinderResidentAgentClient(probe, "signal-qr-retry-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))

        assertTrue(store.startDeviceLinking())
        assertTrue(store.uiState.value.isLinkingFlow)
        assertFalse(store.uiState.value.isQrExpired)

        nowMs = qrExpiresAt + 10_000L
        stage = "SignedOut"
        trouble = "QrExpired"
        qrUri = null
        store.refreshStatusAndData(isBackgroundPoll = true)

        assertTrue(store.uiState.value.isQrExpired)
        assertFalse(store.uiState.value.isLinkingFlow)
        assertEquals("QrExpired", store.uiState.value.status?.troubleCode)

        val nextExpiresAt = nowMs + 120_000L
        qrExpiresAt = nextExpiresAt
        qrUri = "sgnl://linkdevice?uuid=u-new&pub_key=k-new"
        stage = "LinkSecondaryQr"
        trouble = "Fine"

        assertTrue(store.startDeviceLinking())
        assertFalse(store.uiState.value.isQrExpired)
        assertTrue(store.uiState.value.isLinkingFlow)
        assertNull(store.uiState.value.status?.troubleCode)
        assertEquals("LinkSecondaryQr", store.uiState.value.status?.authStage)
        assertEquals(nextExpiresAt, store.uiState.value.status?.qrExpiresAt)
        assertEquals("sgnl://linkdevice?uuid=u-new&pub_key=k-new", store.uiState.value.activeProvisioningUri)

        store.cancelOnboarding()
        assertEquals("ModeChoice", store.uiState.value.status?.authStage)
        val reopened = SignalStore(SignalApiClient(client))
        reopened.refreshStatusAndData()
        for (state in listOf(store.uiState.value, reopened.uiState.value)) {
            assertEquals(SignalOnboardingChoice.HUB, state.onboardingChoice)
            assertNull(state.activeProvisioningUri)
            assertFalse(state.isLinkingFlow)
        }
    }
}

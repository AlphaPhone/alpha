package ai.alphacompute.os.settings.bridge

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.ipc.PfdStreams
import ai.alphacompute.os.settings.account.AccountBillingController
import ai.alphacompute.os.settings.bridge.AndroidSettingsPlatformBridge.CloudBinding
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AlphaSettingsPlatformBridgeTest {
    // spec/app/account/change.md, "Story: Keep plan changes to their sign-in"; spec/app/account/billing.md, "Story: Keep billing to its sign-in"
    @Test
    fun onlyReviewedBillingOperationsTakeTheFreshSessionSlot() {
        val bind = AndroidSettingsPlatformBridge.Companion::cloudBinding
        for ((method, path) in listOf(
            "POST" to AccountBillingController.PATH_SUBSCRIPTION_PORTAL,
            "POST" to AccountBillingController.PATH_SUBSCRIPTION_CANCEL,
            "POST" to AccountBillingController.PATH_SUBSCRIPTION_CANCEL_UNDO,
            "GET" to AccountBillingController.PATH_SUBSCRIPTION_CANCEL_UNDO_REVIEW,
        )) {
            assertEquals(CloudBinding(session = "credential"), bind(method, path, "credential"))
            assertNull(bind(method, path, null))
            assertNull(bind(method, path, " "))
            assertNull(bind("DELETE", path, "credential"))
        }
        assertEquals(CloudBinding(key = "credential"), bind("POST", AccountBillingController.PATH_SUBSCRIPTION_CHECKOUT, "credential"))
        assertEquals(CloudBinding(key = "credential"), bind("GET", AccountBillingController.PATH_BILLING_INVOICES, "credential"))
        assertEquals(CloudBinding(), bind("GET", AccountBillingController.PATH_SUBSCRIPTION_PLANS, null))
    }

    @Test
    fun encodeOptionalCloudBodyReturnsNullForMissingOrEmptyGetBody() {
        assertNull(AndroidSettingsPlatformBridge.encodeOptionalCloudBody(null))
        assertNull(AndroidSettingsPlatformBridge.encodeOptionalCloudBody(""))

        PfdStreams.pack(
            AndroidSettingsPlatformBridge.encodeOptionalCloudBody(null),
            AlphaIpcContract.MAX_PFD_BODY_BYTES,
        ).use { payload ->
            assertNull(payload.inlineBody())
            assertNull(payload.bodyFd())
        }

        val json = """{"planKey":"plus_monthly"}"""
        val encoded = AndroidSettingsPlatformBridge.encodeOptionalCloudBody(json)
        assertArrayEquals(json.toByteArray(StandardCharsets.UTF_8), encoded)
    }
}

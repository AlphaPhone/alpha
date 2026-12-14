package ai.alphacompute.os.settings.bridge

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.ipc.PfdStreams
import ai.alphacompute.os.settings.account.AccountBillingController
import ai.alphacompute.os.settings.bridge.AndroidSettingsPlatformBridge.CloudBinding
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class AlphaSettingsPlatformBridgeTest {
    private class Core {
        var trusted = true
        var accepted = true
        var unavailable = false
        var reads = 0
        var releases = 0
        val observers = mutableListOf<String>()
        val attempts = mutableListOf<SettingsCoreBinding<String>.Connection>()
        val binding = SettingsCoreBinding<String>(
            trusted = {
                if (unavailable) throw SecurityException()
                trusted
            },
            bind = {
                attempts.add(it)
                accepted
            },
            unbind = { releases++ },
            resolve = { error("No binder expected") },
            observe = { observers.add(it) },
            retire = { observers.remove(it) },
        )

        fun deliver(packageName: String? = AlphaIpcContract.CORE_PACKAGE, attempt: Int = attempts.lastIndex) {
            attempts[attempt].deliver(packageName) {
                reads++
                "broker-$attempt"
            }
        }
    }

    // spec/app/settings/preferences.md, "Story: Decide whether Alpha asks before it acts"
    @Test
    fun untrustedOrUnavailableCoreNeverReceivesABindAndCanRecover() = runTest {
        val core = Core()
        core.trusted = false
        assertNull(core.binding.await(100))
        core.trusted = true
        core.unavailable = true
        core.binding.start()
        assertEquals(0, core.attempts.size)
        core.unavailable = false
        core.accepted = false
        assertNull(core.binding.await(100))
        core.accepted = true
        core.binding.start()
        core.deliver()
        assertEquals("broker-1", core.binding.await(100))
        assertEquals(listOf("broker-1"), core.observers)
        core.binding.close()
        assertEquals(emptyList<String>(), core.observers)
        assertNull(core.binding.await(100))
        assertEquals(2, core.attempts.size)
    }

    @Test
    fun wrongPackageOrChangedSignerCannotResolveAProxyOrRegisterAnObserver() = runTest {
        for (name in listOf(null, "ai.alphacompute.os.overlay", AlphaIpcContract.CORE_PACKAGE)) {
            val core = Core()
            val pending = async(start = CoroutineStart.UNDISPATCHED) { core.binding.await(100) }
            core.trusted = name != AlphaIpcContract.CORE_PACKAGE
            core.deliver(name)
            assertNull(pending.await())
            assertEquals(0, core.reads)
            assertEquals(0, core.observers.size)
            assertEquals(1, core.releases)
            core.trusted = true
            core.binding.start()
            core.deliver()
            assertEquals("broker-1", core.binding.await(100))
        }
    }

    @Test
    fun lateCallbacksCannotReplaceTheCurrentConnectionOrSurviveClose() = runTest {
        val core = Core()
        core.binding.start()
        core.binding.disconnect()
        core.binding.start()
        core.deliver(attempt = 0)
        core.attempts.first().onBindingDied(null)
        assertEquals(0, core.reads)
        core.deliver()
        assertEquals("broker-1", core.binding.await(100))
        core.attempts.last().onServiceDisconnected(null)
        core.trusted = false
        core.deliver()
        assertFalse(core.binding.connected)
        assertNull(core.binding.await(100))
        core.trusted = true
        core.binding.start()
        core.binding.close()
        core.deliver()
        assertEquals(1, core.reads)
        assertEquals(3, core.releases)
        assertNull(core.binding.await(100))
    }

    // spec/app/account/change.md, "Story: Keep plan changes to their sign-in"; spec/app/account/billing.md, "Story: Keep billing to its sign-in"
    @Test
    fun onlyReviewedBillingOperationsTakeTheFreshSessionSlot() {
        val bind = AndroidSettingsPlatformBridge.Companion::cloudBinding
        for ((method, path) in listOf(
            "POST" to AccountBillingController.PATH_SUBSCRIPTION_PORTAL,
            "POST" to AccountBillingController.PATH_SUBSCRIPTION_CANCEL,
            "POST" to AccountBillingController.PATH_SUBSCRIPTION_CANCEL_UNDO,
            "GET" to AccountBillingController.PATH_SUBSCRIPTION_CANCEL_UNDO_REVIEW,
            "POST" to "/api/v1/subscriptions/upgrade/review",
            "POST" to "/api/v1/subscriptions/upgrade/confirm",
            "POST" to "/api/v1/subscriptions/downgrade/review",
            "POST" to "/api/v1/subscriptions/downgrade/confirm",
            "POST" to "/api/v1/subscriptions/upgrade/cmd_416c8219b65f76fe23792a2d5cba5832/payment",
        )) {
            assertEquals(CloudBinding(session = "credential"), bind(method, path, "credential"))
            assertNull(bind(method, path, null))
            assertNull(bind(method, path, " "))
            assertNull(bind("DELETE", path, "credential"))
        }
        assertEquals(CloudBinding(key = "credential"), bind("POST", AccountBillingController.PATH_SUBSCRIPTION_CHECKOUT, "credential"))
        assertEquals(CloudBinding(key = "credential"), bind("GET", AccountBillingController.PATH_BILLING_INVOICES, "credential"))
        assertEquals(CloudBinding(), bind("GET", AccountBillingController.PATH_SUBSCRIPTION_PLANS, null))
        assertNull(bind("POST", "/api/v1/subscriptions/upgrade/cmd_invalid/payment", "credential")?.session)
        assertNull(bind("POST", "/api/v1/subscriptions/upgrade/review/other", "credential")?.session)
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

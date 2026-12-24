package ai.alphacompute.os.settings.device

import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.os.settings.bridge.SettingsBrokerReply
import android.telephony.TelephonyManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DevicePrivacyControllerTest {

    private fun owner(epoch: Int = 2, scope: String = "a") = requireNotNull(ResidentSession.read(
        """{"state":"running","epoch":$epoch,"ownerScope":"${scope.repeat(64)}"}""",
    ))

    // spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model"
    @Test fun localPiiOnlyShowsConfirmedChoicesAndRechecksUncertainWritesWithoutReplayingThem() = runTest {
        val owner = owner()
        val sent = mutableListOf<Pair<String, String?>>()
        val off = SettingsBrokerReply(200, """{"enabled":false,"loaded":false,"available":true}""")
        val on = SettingsBrokerReply(200, """{"enabled":true,"loaded":true,"available":true}""")
        val inactive = SettingsBrokerReply(200, """{"enabled":true,"loaded":false,"available":false}""")
        var reply = off
        val visit = LocalPiiVisit(this, owner, { true }) { session, method, path, body ->
            assertTrue(owner === session)
            assertEquals("/api/alpha/privacy/local-pii", path)
            sent.add(method to body)
            reply
        }
        visit.resume()
        testScheduler.runCurrent()
        val first = visit.row as LocalPiiRow.Status
        assertFalse(first.enabled)
        reply = on
        visit.setEnabled(first, false)
        visit.setEnabled(first, true)
        visit.setEnabled(first, true)
        assertTrue(visit.row is LocalPiiRow.Pending)
        testScheduler.runCurrent()
        val enabled = visit.row as LocalPiiRow.Status
        assertTrue(enabled.enabled && enabled.loaded && enabled.available)
        visit.setEnabled(first, true)
        reply = off
        visit.setEnabled(enabled, false)
        testScheduler.runCurrent()
        assertFalse((visit.row as LocalPiiRow.Status).enabled)
        assertEquals(listOf("GET" to null, "POST" to """{"enabled":true}""", "POST" to """{"enabled":false}"""), sent)

        for (bad in listOf(
            inactive.copy(status = 503), inactive, off,
            on.copy(body = """{"enabled":true,"loaded":false,"available":true}"""),
            on.copy(body = """{"enabled":true,"loaded":true,"available":false}"""),
            on.copy(body = """{"enabled":true,"loaded":true,"available":true,"error":"private"}"""),
            on.copy(errorCode = "unavailable", errorMessage = "private"),
        )) {
            reply = bad
            visit.setEnabled(visit.row as LocalPiiRow.Status, true)
            testScheduler.runCurrent()
            assertTrue((visit.row as LocalPiiRow.Unconfirmed).writing)
            reply = off
            visit.refresh(visit.row)
            testScheduler.runCurrent()
            assertEquals("GET" to null, sent.last())
            assertFalse((visit.row as LocalPiiRow.Status).enabled)
        }
        for (invalid in listOf("{}", """{"enabled":"true","loaded":true,"available":true}""",
            """{"enabled":false,"loaded":true,"available":true}""", """{"enabled":true,"loaded":false}""")) {
            reply = on.copy(body = invalid)
            visit.refresh(visit.row)
            testScheduler.runCurrent()
            assertFalse((visit.row as LocalPiiRow.Unconfirmed).writing)
        }
        reply = inactive
        visit.refresh(visit.row)
        testScheduler.runCurrent()
        val unavailable = visit.row as LocalPiiRow.Status
        assertTrue(unavailable.enabled && !unavailable.loaded && !unavailable.available)
        visit.pause()
    }

    // spec/app/settings/localPii.md, "Toggling local PII redaction loads the model when enabled and unloads it when disabled"
    @Test fun localPiiRetiresAnOwnerAndAnInterruptedVisitWithoutCarryingTheChoiceForward() = runTest {
        val original = owner()
        var current = original
        val off = SettingsBrokerReply(200, """{"enabled":false,"loaded":false,"available":true}""")
        val on = SettingsBrokerReply(200, """{"enabled":true,"loaded":true,"available":true}""")
        val writes = mutableListOf<String?>()
        val answer = CompletableDeferred<SettingsBrokerReply>()
        val visit = LocalPiiVisit(this, original, { original === current }) { _, method, _, body ->
            if (method == "GET") off else {
                writes.add(body)
                answer.await()
            }
        }
        visit.resume()
        testScheduler.runCurrent()
        val first = visit.row as LocalPiiRow.Status
        visit.setEnabled(first, true)
        visit.pause()
        testScheduler.runCurrent()
        assertTrue(writes.isEmpty())
        visit.resume()
        testScheduler.runCurrent()
        visit.setEnabled(first, true)
        testScheduler.runCurrent()
        assertTrue(writes.isEmpty())
        visit.setEnabled(visit.row as LocalPiiRow.Status, true)
        testScheduler.runCurrent()
        current = owner()
        answer.complete(on)
        testScheduler.runCurrent()
        assertTrue(visit.row === LocalPiiRow.Offline)
        assertEquals(listOf("""{"enabled":true}"""), writes)
        val offline = LocalPiiVisit(this, null, { true }) { _, _, _, _ -> error("No owner") }
        offline.resume()
        testScheduler.runCurrent()
        assertTrue(offline.row === LocalPiiRow.Offline)
        val timedOut = LocalPiiVisit(this, current, { true }) { _, _, _, _ ->
            CompletableDeferred<SettingsBrokerReply>().await()
        }
        timedOut.resume()
        testScheduler.advanceUntilIdle()
        assertFalse((timedOut.row as LocalPiiRow.Unconfirmed).writing)
    }

    // spec/app/settings/localPii.md, "Toggling local PII redaction loads the model when enabled and unloads it when disabled"
    @Test fun localPiiLoadsAnAvailableSelectionOncePerResidentAndNeverWarmsWhenOff() = runTest {
        val startup = LocalPiiStartup()
        val cold = SettingsBrokerReply(200, """{"enabled":true,"loaded":false,"available":true}""")
        val on = SettingsBrokerReply(200, """{"enabled":true,"loaded":true,"available":true}""")
        val off = SettingsBrokerReply(200, """{"enabled":false,"loaded":false,"available":true}""")
        val calls = mutableListOf<String>()
        var status = cold
        val original = owner()
        var current = original
        fun open(owner: ResidentSession) = LocalPiiVisit(this, owner, { owner === current }, startup) { _, method, _, body ->
            calls += body ?: method
            if (method == "GET") status else on
        }
        val visit = open(original)
        visit.resume()
        visit.resume()
        testScheduler.runCurrent()
        assertTrue((visit.row as LocalPiiRow.Status).loaded)
        assertEquals(listOf("GET", """{"enabled":true}"""), calls)
        visit.pause()
        visit.resume()
        testScheduler.runCurrent()
        visit.refresh(visit.row)
        testScheduler.runCurrent()
        visit.pause()
        val reopened = open(original)
        reopened.resume()
        testScheduler.runCurrent()
        assertEquals(listOf("GET", "GET", "GET"), calls.drop(2))
        reopened.pause()
        current = owner(epoch = 3)
        open(current).resume()
        testScheduler.runCurrent()
        assertEquals(listOf("GET", """{"enabled":true}"""), calls.takeLast(2))
        calls.clear()
        current = owner(epoch = 4)
        status = off
        open(current).resume()
        testScheduler.runCurrent()
        current = owner(epoch = 5)
        status = on
        open(current).resume()
        testScheduler.runCurrent()
        assertEquals(listOf("GET", "GET"), calls)
    }

    // spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model"
    @Test fun localPiiRetriesOnlyTheStillSelectedChoiceAfterAnUnconfirmedApply() = runTest {
        val cold = SettingsBrokerReply(200, """{"enabled":true,"loaded":false,"available":true}""")
        val unavailable = SettingsBrokerReply(200, """{"enabled":true,"loaded":false,"available":false}""")
        val off = SettingsBrokerReply(200, """{"enabled":false,"loaded":false,"available":true}""")
        val on = SettingsBrokerReply(200, """{"enabled":true,"loaded":true,"available":true}""")
        val calls = mutableListOf<String>()
        var get = cold
        var post = unavailable.copy(status = 503)
        val visit = LocalPiiVisit(this, owner(), { true }) { _, method, _, body ->
            calls += body ?: method
            if (method == "GET") get else post
        }
        visit.resume()
        testScheduler.runCurrent()
        assertTrue((visit.row as LocalPiiRow.Unconfirmed).writing)
        get = unavailable
        visit.refresh(visit.row)
        testScheduler.runCurrent()
        assertEquals(listOf("GET", """{"enabled":true}""", "GET"), calls)
        val shown = visit.row as LocalPiiRow.Status
        calls.clear()
        post = on
        visit.retry(shown)
        visit.retry(shown)
        testScheduler.runCurrent()
        assertTrue((visit.row as LocalPiiRow.Status).loaded)
        assertEquals(listOf("GET", """{"enabled":true}"""), calls)
        calls.clear()
        visit.refresh(visit.row)
        testScheduler.runCurrent()
        get = off
        visit.retry(visit.row as LocalPiiRow.Status)
        testScheduler.runCurrent()
        assertFalse((visit.row as LocalPiiRow.Status).enabled)
        assertEquals(listOf("GET", "GET"), calls)
        calls.clear()
        get = SettingsBrokerReply(200, """{"enabled":false,"loaded":false,"available":false}""")
        post = off
        visit.refresh(visit.row)
        testScheduler.runCurrent()
        visit.retry(visit.row as LocalPiiRow.Status)
        testScheduler.runCurrent()
        assertFalse((visit.row as LocalPiiRow.Status).unconfirmed)
        assertEquals(listOf("GET", "GET", """{"enabled":false}"""), calls)
    }

    // spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model"
    @Test fun localPiiRetiresTheReadBeforeItCanWarmAnotherOwnersDetector() = runTest {
        val first = owner()
        var current = first
        val calls = mutableListOf<String>()
        val reply = CompletableDeferred<SettingsBrokerReply>()
        val visit = LocalPiiVisit(this, first, { first === current }) { _, method, _, _ ->
            calls += method
            reply.await()
        }
        visit.resume()
        testScheduler.runCurrent()
        current = owner(scope = "b")
        reply.complete(SettingsBrokerReply(200, """{"enabled":true,"loaded":false,"available":true}"""))
        testScheduler.runCurrent()
        assertTrue(visit.row === LocalPiiRow.Offline)
        assertEquals(listOf("GET"), calls)
    }

    // spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model"
    @Test fun localPiiOfflineQueuesOnlyAReviewedChoiceAndRechecksRejectionsWithoutReplaying() = runTest {
        val calls = mutableListOf<Pair<String?, Boolean?>>()
        var reply: LocalPiiRow.Saved? = null
        val visit = LocalPiiVisit(this, null, { true }, preference = { token, choice ->
            calls.add(token to choice)
            reply
        }) { _, _, _, _ -> throw AssertionError("No resident session") }
        visit.resume()
        testScheduler.runCurrent()
        assertTrue(visit.row === LocalPiiRow.Offline)
        visit.pause()
        reply = LocalPiiRow.Saved("first", true, false, known = false)
        visit.refresh(visit.row)
        testScheduler.runCurrent()
        val first = visit.row as LocalPiiRow.Saved
        reply = LocalPiiRow.Saved("next", false, true)
        visit.setEnabled(first, false)
        visit.setEnabled(first, true)
        visit.setEnabled(first, false)
        testScheduler.runCurrent()
        val queued = visit.row as LocalPiiRow.Saved
        assertTrue(queued.pending && !queued.enabled)
        visit.setEnabled(first, false)
        reply = null
        visit.setEnabled(queued, true)
        testScheduler.runCurrent()
        assertTrue((visit.row as LocalPiiRow.Unconfirmed).writing)
        visit.refresh(visit.row)
        testScheduler.runCurrent()
        assertTrue(visit.row === LocalPiiRow.Offline)
        assertEquals(listOf(null to null, null to null, "first" to false, "next" to true, null to null), calls)
    }

    // spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model"
    @Test fun localPiiUnknownChoiceCanExplicitlyQueueTheDefault() = runTest {
        val first = LocalPiiRow.Saved("first", true, false, known = false)
        val visit = LocalPiiVisit(this, null, { true }, preference = { token, choice ->
            if (token == null) first else if (token == "first" && choice == true) LocalPiiRow.Saved("next", true, true) else null
        }) { _, _, _, _ -> throw AssertionError("No resident session") }
        visit.resume()
        testScheduler.runCurrent()
        visit.setEnabled(first, true)
        testScheduler.runCurrent()
        val queued = visit.row as LocalPiiRow.Saved
        assertTrue(queued.known && queued.pending && queued.enabled)
    }

    // spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model"
    @Test fun localPiiOfflineDropsLateChoicesWhenTheAccountOrSessionChanges() = runTest {
        var current = true
        val reply = CompletableDeferred<LocalPiiRow.Saved>()
        val visit = LocalPiiVisit(this, null, { current }, preference = { _, choice ->
            if (choice == null) LocalPiiRow.Saved("owner", false, false) else reply.await()
        }) { _, _, _, _ -> throw AssertionError("No resident session") }
        visit.resume()
        testScheduler.runCurrent()
        visit.setEnabled(visit.row as LocalPiiRow.Saved, true)
        testScheduler.runCurrent()
        assertTrue((visit.row as LocalPiiRow.Pending).writing)
        current = false
        reply.complete(LocalPiiRow.Saved("old", true, true))
        testScheduler.runCurrent()
        assertTrue(visit.row === LocalPiiRow.Offline)
    }

    private class FakeDevicePrivacyAdapter(
        var snapshot: DevicePrivacySnapshot = DevicePrivacySnapshot(),
    ) : DevicePrivacyAdapter {
        var openedWriteSettingsCount = 0
        var openedDisplayCount = 0
        var openedUsbCount = 0
        var openedBatteryCount = 0
        var openedMobileNetworkCount = 0
        var openedCellularSecurityCount = 0
        var openedSimLockCount = 0
        var openedSecurityCount = 0
        var lastPeakRefreshRate: Float? = null
        var lastAdaptiveBrightness: Boolean? = null
        var lastUsbProtection: Boolean? = null
        var lastBatteryLimit: Boolean? = null
        var lastDisable2g: Boolean? = null
        var failDisable2gWrite = false
        var keepPrevious2gState = false
        var lastAutoReboot: AutoRebootInterval? = null

        override fun readSnapshot(): DevicePrivacySnapshot = snapshot
        override fun readBattery() = BatteryReading(74, true)

        override fun setPeakRefreshRate(hz: Float): Boolean {
            if (!snapshot.canWriteSystemSettings) return false
            lastPeakRefreshRate = hz
            snapshot = snapshot.copy(peakRefreshRateHz = hz)
            return true
        }

        override fun setAdaptiveBrightness(enabled: Boolean): Boolean {
            if (!snapshot.canWriteSystemSettings) return false
            lastAdaptiveBrightness = enabled
            snapshot = snapshot.copy(adaptiveBrightnessEnabled = enabled)
            return true
        }

        override fun setLockedUsbProtection(enabled: Boolean): Boolean {
            if (snapshot.usbProtectionCapability != HardwareControlCapability.ENFORCED) return false
            lastUsbProtection = enabled
            snapshot = snapshot.copy(usbProtectionEnabled = enabled)
            return true
        }

        override fun setBatteryLimit80(enabled: Boolean): Boolean {
            if (snapshot.batteryLimitCapability != HardwareControlCapability.ENFORCED) return false
            lastBatteryLimit = enabled
            snapshot = snapshot.copy(batteryLimitEnabled = enabled)
            return true
        }

        override fun setDisable2g(disabled: Boolean): Boolean {
            if (snapshot.disable2gCapability != HardwareControlCapability.ENFORCED) return false
            if (failDisable2gWrite) return false
            lastDisable2g = disabled
            if (!keepPrevious2gState) snapshot = snapshot.copy(disable2gEnabled = disabled)
            return true
        }

        override fun setAutoRebootInterval(interval: AutoRebootInterval): Boolean {
            lastAutoReboot = interval
            snapshot = snapshot.copy(autoRebootInterval = interval)
            return snapshot.autoRebootEnforceable
        }

        override fun recordLockState(locked: Boolean, nowEpochMs: Long) {
            snapshot = snapshot.copy(
                lockedSinceEpochMs = if (locked) {
                    snapshot.lockedSinceEpochMs ?: nowEpochMs
                } else {
                    null
                },
            )
        }

        override fun openWriteSettingsPermission(): Boolean {
            openedWriteSettingsCount += 1
            return true
        }

        override fun openDisplaySettings(): Boolean {
            openedDisplayCount += 1
            return true
        }

        override fun openUsbSettings(): Boolean {
            openedUsbCount += 1
            return true
        }

        override fun openBatterySettings(): Boolean {
            openedBatteryCount += 1
            return true
        }

        override fun openMobileNetworkSettings(): Boolean {
            openedMobileNetworkCount += 1
            return true
        }

        override fun openCellularNetworkSecuritySettings(): Boolean {
            openedCellularSecurityCount += 1
            return true
        }

        override fun openSimLockSettings(): Boolean {
            openedSimLockCount += 1
            return true
        }

        override fun openSecurityLockSettings(): Boolean {
            openedSecurityCount += 1
            return true
        }
    }

    @Test
    fun routeMatchingAndIntervalParsingHandleCanonicalAndFallbackValues() {
        assertTrue(DevicePrivacyRoute.matches("device-privacy"))
        assertTrue(DevicePrivacyRoute.matches(" Device-Privacy "))
        assertTrue(DevicePrivacyRoute.matches("privacy"))
        assertTrue(DevicePrivacyRoute.matches("hardware"))
        assertFalse(DevicePrivacyRoute.matches("updates"))
        assertFalse(DevicePrivacyRoute.matches(null))

        assertEquals(AutoRebootInterval.OFF, AutoRebootInterval.fromHours(0))
        assertEquals(AutoRebootInterval.HOURS_12, AutoRebootInterval.fromHours(12))
        assertEquals(AutoRebootInterval.HOURS_18, AutoRebootInterval.fromHours(18))
        assertEquals(AutoRebootInterval.HOURS_24, AutoRebootInterval.fromHours(24))
        assertEquals(AutoRebootInterval.HOURS_72, AutoRebootInterval.fromHours(72))
        assertEquals(AutoRebootInterval.OFF, AutoRebootInterval.fromHours(99))
        assertEquals(AutoRebootInterval.HOURS_18, AutoRebootInterval.fromTimeoutMs(18 * 3_600_000L))
        assertEquals(AutoRebootInterval.OFF, AutoRebootInterval.fromTimeoutMs(0L))
    }

    // spec/app/settings/preferences.md, "Story: Check which device settings took effect"
    @Test
    fun smoothDisplayRespectsThePanelAndDoesNotPromptOnUnsupportedHardware() = runTest {
        val adapter = FakeDevicePrivacyAdapter(DevicePrivacySnapshot(maxRefreshRateHz = 60f, peakRefreshRateHz = 120f))
        val controller = DevicePrivacyController(adapter)
        controller.refresh()

        assertFalse(controller.state.value.smoothDisplayEnabled)
        assertFalse(controller.setSmoothDisplay(true))
        assertEquals(0, adapter.openedWriteSettingsCount)
        adapter.snapshot = adapter.snapshot.copy(canWriteSystemSettings = true)
        controller.refresh()
        assertFalse(controller.setSmoothDisplay(true))
        assertNull(adapter.lastPeakRefreshRate)

        for (rate in listOf(89.95f, 90f, 144f)) {
            adapter.snapshot = adapter.snapshot.copy(maxRefreshRateHz = rate, peakRefreshRateHz = 60f)
            controller.refresh()
            assertTrue(controller.setSmoothDisplay(true))
            assertEquals(rate, adapter.lastPeakRefreshRate)
            assertTrue(controller.state.value.smoothDisplayEnabled)
            assertTrue(controller.setSmoothDisplay(false))
            assertEquals(60f, adapter.lastPeakRefreshRate)
        }
    }

    // spec/app/settings/preferences.md, "Story: Check which device settings took effect"
    @Test
    fun smoothDisplayRequiresReadbackEvenWhenTheWriteWasAccepted() = runTest {
        val fake = FakeDevicePrivacyAdapter(DevicePrivacySnapshot(canWriteSystemSettings = true, maxRefreshRateHz = 120f))
        val controller = DevicePrivacyController(object : DevicePrivacyAdapter by fake {
            override fun setPeakRefreshRate(hz: Float) = true
        })
        controller.refresh()

        assertFalse(controller.setSmoothDisplay(true))
        assertFalse(controller.state.value.smoothDisplayEnabled)
        assertNotNull(controller.state.value.statusNote)
        fake.snapshot = fake.snapshot.copy(peakRefreshRateHz = 90f)
        assertFalse(controller.setSmoothDisplay(false))
        assertTrue(controller.state.value.smoothDisplayEnabled)
        assertTrue(controller.state.value.hubSummaryLine.contains("90 Hz display"))
        assertNotNull(controller.state.value.statusNote)
    }

    // spec/app/settings/preferences.md, "Story: Check which device settings took effect"
    @Test
    fun displayControlsWriteRealSettingsWhenPermittedAndOpenPermissionGateWhenDenied() = runTest {
        val adapter = FakeDevicePrivacyAdapter(
            DevicePrivacySnapshot(
                canWriteSystemSettings = false,
                maxRefreshRateHz = 120f,
                peakRefreshRateHz = 60f,
                adaptiveBrightnessEnabled = false,
            ),
        )
        val controller = DevicePrivacyController(adapter)
        controller.refresh()

        assertFalse(controller.state.value.smoothDisplayEnabled)
        assertFalse(controller.setSmoothDisplay(true))
        assertEquals(1, adapter.openedWriteSettingsCount)
        assertNull(adapter.lastPeakRefreshRate)
        assertFalse(controller.setAdaptiveBrightness(true))
        assertEquals(2, adapter.openedWriteSettingsCount)
        controller.refresh()
        assertNotNull(controller.state.value.statusNote)

        adapter.snapshot = adapter.snapshot.copy(canWriteSystemSettings = true)
        controller.refresh()
        assertNull(controller.state.value.statusNote)

        assertTrue(controller.setSmoothDisplay(true))
        assertEquals(120f, adapter.lastPeakRefreshRate)
        assertTrue(controller.state.value.smoothDisplayEnabled)
        assertNull(controller.state.value.statusNote)

        assertTrue(controller.setSmoothDisplay(false))
        assertEquals(60f, adapter.lastPeakRefreshRate)
        assertFalse(controller.state.value.smoothDisplayEnabled)

        assertTrue(controller.setAdaptiveBrightness(true))
        assertEquals(true, adapter.lastAdaptiveBrightness)
        assertTrue(controller.state.value.adaptiveBrightnessEnabled)
    }

    @Test
    fun hardwareControlsStayHonestWhenSystemManagedAndToggleCleanlyWhenEnforced() = runTest {
        val adapter = FakeDevicePrivacyAdapter(
            DevicePrivacySnapshot(
                usbProtectionCapability = HardwareControlCapability.SYSTEM_MANAGED,
                batteryLimitCapability = HardwareControlCapability.SYSTEM_MANAGED,
            ),
        )
        val reading = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val controller = DevicePrivacyController(object : DevicePrivacyAdapter by adapter {
            override fun readBattery(): BatteryReading {
                reading.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS))
                return adapter.readBattery()
            }
        })
        val battery = launch(start = CoroutineStart.UNDISPATCHED) { controller.refreshBattery() }
        try {
            reading.await()
            controller.refresh()
            assertTrue(controller.state.value.loaded)
            assertEquals(-1, controller.state.value.batteryLevelPercent)
        } finally {
            release.countDown()
        }
        battery.join()
        assertEquals(74, controller.state.value.batteryLevelPercent)
        assertTrue(controller.state.value.isCharging)

        assertFalse(controller.setLockedUsbProtection(true))
        assertEquals(1, adapter.openedUsbCount)
        assertFalse(controller.state.value.usbProtectionEnabled)

        assertFalse(controller.setBatteryLimit80(true))
        assertEquals(1, adapter.openedBatteryCount)
        assertFalse(controller.state.value.batteryLimitEnabled)

        adapter.snapshot = adapter.snapshot.copy(
            usbProtectionCapability = HardwareControlCapability.ENFORCED,
            batteryLimitCapability = HardwareControlCapability.ENFORCED,
        )
        controller.refresh()

        assertTrue(controller.setLockedUsbProtection(true))
        assertTrue(controller.state.value.usbProtectionEnabled)
        assertEquals("Protected", controller.state.value.hubStatusPill)

        assertTrue(controller.setBatteryLimit80(true))
        assertTrue(controller.state.value.batteryLimitEnabled)
        assertEquals(74, controller.state.value.batteryLevelPercent)
        assertTrue(controller.state.value.isCharging)
    }

    // spec/app/settings/preferences.md, "Story: Check which device settings took effect"
    @Test
    fun autoRebootTracksLockedInactivityAndRequiresEnforcementToMarkDue() = runTest {
        var nowMs = 1_000_000L
        val adapter = FakeDevicePrivacyAdapter(
            DevicePrivacySnapshot(
                isDeviceSecure = true,
                autoRebootEnforceable = false,
            ),
        )
        val controller = DevicePrivacyController(adapter, clockMs = { nowMs })
        controller.refresh()

        controller.selectAutoRebootInterval(AutoRebootInterval.HOURS_18)
        assertEquals(AutoRebootInterval.HOURS_18, controller.state.value.autoRebootInterval)
        assertNull(controller.state.value.hubStatusPill)

        controller.onScreenLockChanged(true)
        assertEquals(1_000_000L, controller.state.value.lockedSinceEpochMs)
        assertFalse(controller.state.value.hubSummaryLine.contains("Auto-reboot"))
        assertEquals(18 * 3_600_000L, controller.state.value.remainingAutoRebootMs(nowMs))
        assertFalse(controller.state.value.isAutoRebootDue(nowMs + 20 * 3_600_000L))

        adapter.snapshot = adapter.snapshot.copy(autoRebootEnforceable = true)
        controller.refresh()
        assertEquals("18h", controller.state.value.hubStatusPill)
        assertTrue(controller.state.value.hubSummaryLine.contains("Auto-reboot 18h"))
        assertFalse(controller.state.value.isAutoRebootDue(nowMs + 17 * 3_600_000L))
        assertTrue(controller.state.value.isAutoRebootDue(nowMs + 18 * 3_600_000L))

        controller.onScreenLockChanged(false)
        assertNull(controller.state.value.lockedSinceEpochMs)
        assertFalse(controller.state.value.isAutoRebootDue(nowMs + 24 * 3_600_000L))
    }

    // spec/app/settings/preferences.md, "Story: Check which device settings took effect"
    @Test
    fun unconfirmedRebootPreferenceKeepsThePreviousSelectionAndReportsTheFailure() = runTest {
        val fake = FakeDevicePrivacyAdapter(DevicePrivacySnapshot(autoRebootInterval = AutoRebootInterval.HOURS_12))
        val controller = DevicePrivacyController(object : DevicePrivacyAdapter by fake {
            override fun setAutoRebootInterval(interval: AutoRebootInterval) = true
        })
        controller.refresh()
        controller.selectAutoRebootInterval(AutoRebootInterval.HOURS_24)

        assertEquals(AutoRebootInterval.HOURS_12, controller.state.value.autoRebootInterval)
        assertNotNull(controller.state.value.statusNote)
        assertFalse(controller.state.value.hubSummaryLine.contains("Auto-reboot"))
        assertNull(controller.state.value.hubStatusPill)
    }

    @Test
    fun cellular2gControlFailsClosedWhenSystemManagedAndTogglesWhenEnforced() = runTest {
        val adapter = FakeDevicePrivacyAdapter(
            DevicePrivacySnapshot(
                hasTelephonyHardware = true,
                disable2gCapability = HardwareControlCapability.SYSTEM_MANAGED,
                disable2gEnabled = false,
                cellularSecuritySupported = true,
                simStatus = CellularSimStatus.READY,
                isDeviceSecure = true,
            ),
        )
        val controller = DevicePrivacyController(adapter)
        controller.refresh()

        assertFalse(controller.setDisable2g(true))
        assertEquals(1, adapter.openedMobileNetworkCount)
        assertNull(adapter.lastDisable2g)
        assertFalse(controller.state.value.disable2gEnabled)
        assertNull(controller.state.value.hubStatusPill)

        adapter.snapshot = adapter.snapshot.copy(
            disable2gCapability = HardwareControlCapability.ENFORCED,
        )
        controller.refresh()

        assertTrue(controller.setDisable2g(true))
        assertEquals(true, adapter.lastDisable2g)
        assertTrue(controller.state.value.disable2gEnabled)
        assertEquals("Protected", controller.state.value.hubStatusPill)
        assertTrue(controller.state.value.hubSummaryLine.contains("2G blocked"))
        assertNull(controller.state.value.statusNote)

        adapter.failDisable2gWrite = true
        assertFalse(controller.setDisable2g(false))
        assertNotNull(controller.state.value.statusNote)
        assertTrue(controller.state.value.disable2gEnabled)

        adapter.failDisable2gWrite = false
        adapter.keepPrevious2gState = true
        assertFalse(controller.setDisable2g(false))
        assertEquals(false, adapter.lastDisable2g)
        assertTrue(controller.state.value.disable2gEnabled)
        assertNotNull(controller.state.value.statusNote)

        adapter.keepPrevious2gState = false
        assertTrue(controller.setDisable2g(false))
        assertNull(controller.state.value.statusNote)
        assertFalse(controller.state.value.disable2gEnabled)
        assertNull(controller.state.value.hubStatusPill)
        assertNull(controller.state.value.statusNote)
    }

    @Test
    fun cellularSecurityBitmaskAndSimStateMappingMatchAospContract() {
        val framework2g = TelephonyManager.NETWORK_TYPE_BITMASK_GSM or
            TelephonyManager.NETWORK_TYPE_BITMASK_GPRS or TelephonyManager.NETWORK_TYPE_BITMASK_EDGE or
            TelephonyManager.NETWORK_TYPE_BITMASK_1xRTT or (1L shl 3) or (1L shl 10)
        assertEquals(framework2g, CellularSecurityPolicy.NETWORK_TYPE_BITMASK_2G)
        assertNull(CellularSecurityPolicy.usableAllowedMask(null))
        assertNull(CellularSecurityPolicy.usableAllowedMask(-1L))
        assertNull(CellularSecurityPolicy.usableAllowedMask(TelephonyManager.NETWORK_TYPE_BITMASK_UNKNOWN))
        assertFalse(CellularSecurityPolicy.is2gDisabledInBitmask(0L))
        assertNull(CellularSecurityPolicy.usableAllowedMask(
            CellularSecurityPolicy.applyDisable2gBitmask(framework2g, disable2g = true),
        ))
        val lteAndNrMask = TelephonyManager.NETWORK_TYPE_BITMASK_LTE or
            TelephonyManager.NETWORK_TYPE_BITMASK_NR
        val fullMask = lteAndNrMask or CellularSecurityPolicy.NETWORK_TYPE_BITMASK_2G

        assertFalse(CellularSecurityPolicy.is2gDisabledInBitmask(fullMask))
        val stripped = CellularSecurityPolicy.applyDisable2gBitmask(fullMask, disable2g = true)
        assertTrue(CellularSecurityPolicy.is2gDisabledInBitmask(stripped))
        assertEquals(lteAndNrMask, stripped)

        val restored = CellularSecurityPolicy.applyDisable2gBitmask(stripped, disable2g = false)
        assertFalse(CellularSecurityPolicy.is2gDisabledInBitmask(restored))
        assertEquals(fullMask, restored)

        assertEquals(CellularSimStatus.READY, CellularSecurityPolicy.mapSimState(TelephonyManager.SIM_STATE_READY))
        assertEquals(CellularSimStatus.PIN_LOCKED, CellularSecurityPolicy.mapSimState(TelephonyManager.SIM_STATE_PIN_REQUIRED))
        assertEquals(CellularSimStatus.PUK_LOCKED, CellularSecurityPolicy.mapSimState(TelephonyManager.SIM_STATE_PUK_REQUIRED))
        assertEquals(CellularSimStatus.ABSENT, CellularSecurityPolicy.mapSimState(TelephonyManager.SIM_STATE_ABSENT))
        assertEquals(CellularSimStatus.UNKNOWN, CellularSecurityPolicy.mapSimState(TelephonyManager.SIM_STATE_UNKNOWN))
    }

    @Test
    fun cellularSecurityAndSimSettingsDeepLinksDispatchCleanly() = runTest {
        val adapter = FakeDevicePrivacyAdapter(
            DevicePrivacySnapshot(
                hasTelephonyHardware = true,
                cellularSecuritySupported = true,
                simStatus = CellularSimStatus.PIN_LOCKED,
                isDeviceSecure = true,
            ),
        )
        val controller = DevicePrivacyController(adapter)
        controller.refresh()

        assertTrue(controller.state.value.hasTelephonyHardware)
        assertTrue(controller.state.value.cellularSecuritySupported)
        assertEquals(CellularSimStatus.PIN_LOCKED, controller.state.value.simStatus)

        controller.openMobileNetworkSettings()
        controller.openCellularNetworkSecuritySettings()
        controller.openSimLockSettings()

        assertEquals(1, adapter.openedMobileNetworkCount)
        assertEquals(1, adapter.openedCellularSecurityCount)
        assertEquals(1, adapter.openedSimLockCount)
    }
}

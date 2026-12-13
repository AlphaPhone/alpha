package ai.alphacompute.os.settings.device

import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.os.settings.bridge.SettingsBrokerReply
import android.telephony.TelephonyManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DevicePrivacyControllerTest {

    private fun owner() = requireNotNull(ResidentSession.read(
        """{"state":"running","epoch":2,"ownerScope":"${"a".repeat(64)}"}""",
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
        var lastAutoReboot: AutoRebootInterval? = null

        override fun readSnapshot(): DevicePrivacySnapshot = snapshot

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
            snapshot = snapshot.copy(disable2gEnabled = disabled)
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

    @Test
    fun displayControlsWriteRealSettingsWhenPermittedAndOpenPermissionGateWhenDenied() {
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

        adapter.snapshot = adapter.snapshot.copy(canWriteSystemSettings = true)
        controller.refresh()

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
    fun hardwareControlsStayHonestWhenSystemManagedAndToggleCleanlyWhenEnforced() {
        val adapter = FakeDevicePrivacyAdapter(
            DevicePrivacySnapshot(
                usbProtectionCapability = HardwareControlCapability.SYSTEM_MANAGED,
                batteryLimitCapability = HardwareControlCapability.SYSTEM_MANAGED,
                batteryLevelPercent = 74,
                isCharging = true,
            ),
        )
        val controller = DevicePrivacyController(adapter)
        controller.refresh()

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
    }

    @Test
    fun autoRebootTracksLockedInactivityAndRequiresPrivilegeToMarkDue() {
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
        assertEquals(18 * 3_600_000L, controller.state.value.remainingAutoRebootMs(nowMs))
        assertFalse(controller.state.value.isAutoRebootDue(nowMs + 20 * 3_600_000L))

        adapter.snapshot = adapter.snapshot.copy(autoRebootEnforceable = true)
        controller.refresh()
        assertEquals("18h", controller.state.value.hubStatusPill)
        assertFalse(controller.state.value.isAutoRebootDue(nowMs + 17 * 3_600_000L))
        assertTrue(controller.state.value.isAutoRebootDue(nowMs + 18 * 3_600_000L))

        controller.onScreenLockChanged(false)
        assertNull(controller.state.value.lockedSinceEpochMs)
        assertFalse(controller.state.value.isAutoRebootDue(nowMs + 24 * 3_600_000L))
    }

    @Test
    fun cellular2gControlFailsClosedWhenSystemManagedAndTogglesWhenEnforced() {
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
        assertTrue(controller.setDisable2g(false))
        assertFalse(controller.state.value.disable2gEnabled)
        assertNull(controller.state.value.hubStatusPill)
        assertNull(controller.state.value.statusNote)
    }

    @Test
    fun cellularSecurityBitmaskAndSimStateMappingMatchAospContract() {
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
    fun cellularSecurityAndSimSettingsDeepLinksDispatchCleanly() {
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

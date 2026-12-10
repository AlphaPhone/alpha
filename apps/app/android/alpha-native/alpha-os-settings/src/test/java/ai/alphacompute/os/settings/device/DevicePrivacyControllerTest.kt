package ai.alphacompute.os.settings.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DevicePrivacyControllerTest {

    private class FakeDevicePrivacyAdapter(
        var snapshot: DevicePrivacySnapshot = DevicePrivacySnapshot(),
    ) : DevicePrivacyAdapter {
        var openedWriteSettingsCount = 0
        var openedDisplayCount = 0
        var openedUsbCount = 0
        var openedBatteryCount = 0
        var openedSecurityCount = 0
        var lastPeakRefreshRate: Float? = null
        var lastAdaptiveBrightness: Boolean? = null
        var lastUsbProtection: Boolean? = null
        var lastBatteryLimit: Boolean? = null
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
}

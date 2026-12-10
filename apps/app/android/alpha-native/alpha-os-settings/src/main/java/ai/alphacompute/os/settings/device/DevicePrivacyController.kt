package ai.alphacompute.os.settings.device

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.Settings
import android.view.Display
import androidx.core.content.ContextCompat
import java.io.File
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.roundToInt

object DevicePrivacyRoute {
    const val ROUTE = "device-privacy"

    fun matches(raw: String?): Boolean {
        val normalized = raw?.trim()?.lowercase(Locale.ROOT) ?: return false
        return normalized == ROUTE || normalized == "privacy" || normalized == "hardware"
    }
}

enum class AutoRebootInterval(
    val hours: Int,
    val label: String,
    val shortLabel: String,
) {
    OFF(0, "Off", "Off"),
    HOURS_12(12, "12 hours", "12h"),
    HOURS_18(18, "18 hours", "18h"),
    HOURS_24(24, "24 hours", "24h"),
    HOURS_72(72, "72 hours", "72h"),
    ;

    val timeoutMs: Long
        get() = hours * 3_600_000L

    companion object {
        fun fromHours(hours: Int): AutoRebootInterval {
            return entries.firstOrNull { it.hours == hours } ?: OFF
        }

        fun fromTimeoutMs(ms: Long): AutoRebootInterval {
            if (ms <= 0L) return OFF
            val hours = (ms / 3_600_000L).toInt()
            return fromHours(hours)
        }
    }
}

enum class HardwareControlCapability {
    ENFORCED,
    NEEDS_WRITE_SETTINGS,
    SYSTEM_MANAGED,
}

data class DevicePrivacySnapshot(
    val canWriteSystemSettings: Boolean = false,
    val maxRefreshRateHz: Float = 60f,
    val peakRefreshRateHz: Float = 60f,
    val adaptiveBrightnessEnabled: Boolean = false,
    val isDeviceSecure: Boolean = false,
    val usbProtectionCapability: HardwareControlCapability = HardwareControlCapability.SYSTEM_MANAGED,
    val usbProtectionEnabled: Boolean = false,
    val batteryLevelPercent: Int = -1,
    val isCharging: Boolean = false,
    val batteryLimitCapability: HardwareControlCapability = HardwareControlCapability.SYSTEM_MANAGED,
    val batteryLimitEnabled: Boolean = false,
    val autoRebootEnforceable: Boolean = false,
    val autoRebootInterval: AutoRebootInterval = AutoRebootInterval.OFF,
    val lockedSinceEpochMs: Long? = null,
)

data class DevicePrivacyUiState(
    val loaded: Boolean = false,
    val canWriteSystemSettings: Boolean = false,
    val maxRefreshRateHz: Float = 60f,
    val peakRefreshRateHz: Float = 60f,
    val smoothDisplayEnabled: Boolean = false,
    val adaptiveBrightnessEnabled: Boolean = false,
    val isDeviceSecure: Boolean = false,
    val usbProtectionCapability: HardwareControlCapability = HardwareControlCapability.SYSTEM_MANAGED,
    val usbProtectionEnabled: Boolean = false,
    val batteryLevelPercent: Int = -1,
    val isCharging: Boolean = false,
    val batteryLimitCapability: HardwareControlCapability = HardwareControlCapability.SYSTEM_MANAGED,
    val batteryLimitEnabled: Boolean = false,
    val autoRebootEnforceable: Boolean = false,
    val autoRebootInterval: AutoRebootInterval = AutoRebootInterval.OFF,
    val lockedSinceEpochMs: Long? = null,
    val statusNote: String? = null,
) {
    val supportsHighRefreshRate: Boolean
        get() = maxRefreshRateHz >= 90f

    val targetHighRefreshRateHz: Float
        get() = maxRefreshRateHz.coerceAtLeast(120f)

    val hubSummaryLine: String
        get() = buildList {
            if (supportsHighRefreshRate) {
                add(if (smoothDisplayEnabled) "${maxRefreshRateHz.roundToInt()} Hz display" else "60 Hz display")
            } else {
                add(if (adaptiveBrightnessEnabled) "Adaptive brightness on" else "Manual brightness")
            }
            if (autoRebootInterval != AutoRebootInterval.OFF) {
                add("Auto-reboot ${autoRebootInterval.shortLabel}")
            } else if (batteryLimitCapability == HardwareControlCapability.ENFORCED && batteryLimitEnabled) {
                add("80% battery limit")
            } else if (usbProtectionCapability == HardwareControlCapability.ENFORCED && usbProtectionEnabled) {
                add("USB-C locked")
            }
        }.joinToString(" - ")

    val hubStatusPill: String?
        get() = when {
            autoRebootInterval != AutoRebootInterval.OFF && autoRebootEnforceable -> autoRebootInterval.shortLabel
            usbProtectionCapability == HardwareControlCapability.ENFORCED && usbProtectionEnabled -> "Protected"
            else -> null
        }

    fun remainingAutoRebootMs(nowEpochMs: Long): Long? {
        if (autoRebootInterval == AutoRebootInterval.OFF) return null
        val lockedAt = lockedSinceEpochMs ?: return null
        return (lockedAt + autoRebootInterval.timeoutMs - nowEpochMs).coerceAtLeast(0L)
    }

    fun isAutoRebootDue(nowEpochMs: Long): Boolean {
        val remaining = remainingAutoRebootMs(nowEpochMs) ?: return false
        return autoRebootEnforceable && remaining == 0L
    }
}

interface DevicePrivacyAdapter {
    fun readSnapshot(): DevicePrivacySnapshot
    fun setPeakRefreshRate(hz: Float): Boolean
    fun setAdaptiveBrightness(enabled: Boolean): Boolean
    fun setLockedUsbProtection(enabled: Boolean): Boolean
    fun setBatteryLimit80(enabled: Boolean): Boolean
    fun setAutoRebootInterval(interval: AutoRebootInterval): Boolean
    fun recordLockState(locked: Boolean, nowEpochMs: Long)
    fun openWriteSettingsPermission(): Boolean
    fun openDisplaySettings(): Boolean
    fun openUsbSettings(): Boolean
    fun openBatterySettings(): Boolean
    fun openSecurityLockSettings(): Boolean
}

class AndroidDevicePrivacyAdapter(
    context: Context,
) : DevicePrivacyAdapter {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun readSnapshot(): DevicePrivacySnapshot {
        val resolver = appContext.contentResolver
        val canWrite = runCatching { Settings.System.canWrite(appContext) }.getOrDefault(false)
        val maxHz = detectMaxDisplayRefreshRateHz()
        val storedPeakHz = runCatching {
            Settings.System.getFloat(resolver, KEY_PEAK_REFRESH_RATE, maxHz)
        }.getOrDefault(maxHz)
        val brightnessMode = runCatching {
            Settings.System.getInt(
                resolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
            )
        }.getOrDefault(Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)

        val keyguard = appContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val deviceSecure = runCatching { keyguard?.isDeviceSecure == true }.getOrDefault(false)

        val hasSecureWrite = hasPermission(Manifest.permission.WRITE_SECURE_SETTINGS)
        val hasManageUsb = hasPermission("android.permission.MANAGE_USB")
        val usbEnforceable = hasSecureWrite || hasManageUsb
        val usbEnabled = if (usbEnforceable) {
            runCatching {
                Settings.Secure.getInt(resolver, KEY_ALPHA_USB_LOCKED, 0) == 1
            }.getOrDefault(false)
        } else {
            false
        }

        val batteryIntent = runCatching {
            appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val rawLevel = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val rawScale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val batteryPct = if (rawLevel >= 0 && rawScale > 0) {
            ((rawLevel * 100f) / rawScale).roundToInt().coerceIn(0, 100)
        } else {
            -1
        }
        val chargeStatus = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = chargeStatus == BatteryManager.BATTERY_STATUS_CHARGING ||
            chargeStatus == BatteryManager.BATTERY_STATUS_FULL

        val writableSysfsNode = findWritableChargeStopNode()
        val batteryLimitEnforceable = writableSysfsNode != null || hasSecureWrite
        val batteryLimitEnabled = when {
            writableSysfsNode != null -> {
                val limit = runCatching { writableSysfsNode.readText().trim().toIntOrNull() }.getOrNull()
                limit != null && limit in 75..85
            }
            hasSecureWrite -> {
                runCatching {
                    Settings.Secure.getInt(resolver, KEY_CHARGE_OPTIMIZATION_MODE, 0) == CHARGE_LIMIT_80_MODE
                }.getOrDefault(false)
            }
            else -> false
        }

        val canReboot = hasPermission(Manifest.permission.REBOOT) || hasSecureWrite
        val savedHours = prefs.getInt(PREF_AUTO_REBOOT_HOURS, 0)
        val secureTimeoutMs = if (hasSecureWrite) {
            runCatching {
                Settings.Secure.getLong(resolver, KEY_ALPHA_AUTO_REBOOT_MS, -1L)
            }.getOrDefault(-1L)
        } else {
            -1L
        }
        val interval = if (secureTimeoutMs >= 0L) {
            AutoRebootInterval.fromTimeoutMs(secureTimeoutMs)
        } else {
            AutoRebootInterval.fromHours(savedHours)
        }
        val lockedAt = prefs.getLong(PREF_LOCKED_SINCE_MS, -1L).takeIf { it > 0L }

        return DevicePrivacySnapshot(
            canWriteSystemSettings = canWrite,
            maxRefreshRateHz = maxHz,
            peakRefreshRateHz = storedPeakHz,
            adaptiveBrightnessEnabled = brightnessMode == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC,
            isDeviceSecure = deviceSecure,
            usbProtectionCapability = if (usbEnforceable) {
                HardwareControlCapability.ENFORCED
            } else {
                HardwareControlCapability.SYSTEM_MANAGED
            },
            usbProtectionEnabled = usbEnabled,
            batteryLevelPercent = batteryPct,
            isCharging = isCharging,
            batteryLimitCapability = if (batteryLimitEnforceable) {
                HardwareControlCapability.ENFORCED
            } else {
                HardwareControlCapability.SYSTEM_MANAGED
            },
            batteryLimitEnabled = batteryLimitEnabled,
            autoRebootEnforceable = canReboot,
            autoRebootInterval = interval,
            lockedSinceEpochMs = lockedAt,
        )
    }

    override fun setPeakRefreshRate(hz: Float): Boolean {
        if (!runCatching { Settings.System.canWrite(appContext) }.getOrDefault(false)) return false
        return runCatching {
            val resolver = appContext.contentResolver
            val wrotePeak = Settings.System.putFloat(resolver, KEY_PEAK_REFRESH_RATE, hz)
            Settings.System.putFloat(resolver, KEY_MIN_REFRESH_RATE, 60f)
            wrotePeak
        }.getOrDefault(false)
    }

    override fun setAdaptiveBrightness(enabled: Boolean): Boolean {
        if (!runCatching { Settings.System.canWrite(appContext) }.getOrDefault(false)) return false
        val mode = if (enabled) {
            Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
        } else {
            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
        }
        return runCatching {
            Settings.System.putInt(appContext.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, mode)
        }.getOrDefault(false)
    }

    override fun setLockedUsbProtection(enabled: Boolean): Boolean {
        if (!hasPermission(Manifest.permission.WRITE_SECURE_SETTINGS) &&
            !hasPermission("android.permission.MANAGE_USB")
        ) {
            return false
        }
        return runCatching {
            Settings.Secure.putInt(
                appContext.contentResolver,
                KEY_ALPHA_USB_LOCKED,
                if (enabled) 1 else 0,
            )
        }.getOrDefault(false)
    }

    override fun setBatteryLimit80(enabled: Boolean): Boolean {
        val sysfs = findWritableChargeStopNode()
        if (sysfs != null) {
            val ok = runCatching {
                sysfs.writeText(if (enabled) "80" else "100")
                true
            }.getOrDefault(false)
            if (ok) return true
        }
        if (hasPermission(Manifest.permission.WRITE_SECURE_SETTINGS)) {
            return runCatching {
                Settings.Secure.putInt(
                    appContext.contentResolver,
                    KEY_CHARGE_OPTIMIZATION_MODE,
                    if (enabled) CHARGE_LIMIT_80_MODE else 0,
                )
            }.getOrDefault(false)
        }
        return false
    }

    override fun setAutoRebootInterval(interval: AutoRebootInterval): Boolean {
        prefs.edit().putInt(PREF_AUTO_REBOOT_HOURS, interval.hours).apply()
        if (hasPermission(Manifest.permission.WRITE_SECURE_SETTINGS)) {
            runCatching {
                Settings.Secure.putLong(
                    appContext.contentResolver,
                    KEY_ALPHA_AUTO_REBOOT_MS,
                    interval.timeoutMs,
                )
            }
            return true
        }
        return hasPermission(Manifest.permission.REBOOT)
    }

    override fun recordLockState(locked: Boolean, nowEpochMs: Long) {
        if (locked) {
            if (prefs.getLong(PREF_LOCKED_SINCE_MS, -1L) <= 0L) {
                prefs.edit().putLong(PREF_LOCKED_SINCE_MS, nowEpochMs).apply()
            }
        } else {
            prefs.edit().remove(PREF_LOCKED_SINCE_MS).apply()
        }
    }

    override fun openWriteSettingsPermission(): Boolean {
        val intent = Intent(
            Settings.ACTION_MANAGE_WRITE_SETTINGS,
            Uri.parse("package:${appContext.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return launchIntent(intent)
    }

    override fun openDisplaySettings(): Boolean {
        return launchIntent(Intent(Settings.ACTION_DISPLAY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun openUsbSettings(): Boolean {
        val candidates = listOf(
            Intent("android.settings.USB_SETTINGS"),
            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
        return candidates.any { launchIntent(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    override fun openBatterySettings(): Boolean {
        val candidates = listOf(
            Intent(Intent.ACTION_POWER_USAGE_SUMMARY),
            Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
        return candidates.any { launchIntent(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    override fun openSecurityLockSettings(): Boolean {
        val candidates = listOf(
            Intent(Settings.ACTION_SECURITY_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
        return candidates.any { launchIntent(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    private fun detectMaxDisplayRefreshRateHz(): Float {
        return runCatching {
            val dm = appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
            val maxMode = display?.supportedModes?.maxOfOrNull { it.refreshRate }
            val active = display?.refreshRate ?: 60f
            maxOf(maxMode ?: 60f, active).coerceAtLeast(60f)
        }.getOrDefault(60f)
    }

    private fun findWritableChargeStopNode(): File? {
        for (path in CHARGE_STOP_SYSFS_PATHS) {
            val file = File(path)
            if (runCatching { file.exists() && file.canWrite() }.getOrDefault(false)) {
                return file
            }
        }
        return null
    }

    private fun hasPermission(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun launchIntent(intent: Intent): Boolean {
        return runCatching {
            appContext.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    companion object {
        private const val PREFS_NAME = "alpha_device_privacy"
        private const val PREF_AUTO_REBOOT_HOURS = "auto_reboot_hours"
        private const val PREF_LOCKED_SINCE_MS = "locked_since_ms"
        private const val KEY_PEAK_REFRESH_RATE = "peak_refresh_rate"
        private const val KEY_MIN_REFRESH_RATE = "min_refresh_rate"
        private const val KEY_ALPHA_USB_LOCKED = "alpha_usb_data_locked"
        private const val KEY_ALPHA_AUTO_REBOOT_MS = "alpha_auto_reboot_timeout_ms"
        private const val KEY_CHARGE_OPTIMIZATION_MODE = "charge_optimization_mode"
        private const val CHARGE_LIMIT_80_MODE = 2
        private val CHARGE_STOP_SYSFS_PATHS = listOf(
            "/sys/devices/platform/google,charger/charge_stop_level",
            "/sys/class/power_supply/battery/charge_stop_level",
        )
    }
}

class DevicePrivacyController(
    private val adapter: DevicePrivacyAdapter,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val _state = MutableStateFlow(DevicePrivacyUiState())
    val state: StateFlow<DevicePrivacyUiState> = _state.asStateFlow()

    fun refresh() {
        val snap = adapter.readSnapshot()
        _state.update { current ->
            applySnapshot(snap, statusNote = current.statusNote)
        }
    }

    fun setSmoothDisplay(enabled: Boolean): Boolean {
        val current = _state.value
        if (!current.canWriteSystemSettings) {
            adapter.openWriteSettingsPermission()
            _state.update {
                it.copy(statusNote = "Allow Modify system settings to adjust display refresh rate.")
            }
            return false
        }
        val targetHz = if (enabled) current.targetHighRefreshRateHz else 60f
        val ok = adapter.setPeakRefreshRate(targetHz)
        val snap = adapter.readSnapshot()
        _state.value = applySnapshot(
            snap = snap,
            statusNote = if (ok) null else "Could not update display refresh rate.",
        )
        return ok
    }

    fun setAdaptiveBrightness(enabled: Boolean): Boolean {
        val current = _state.value
        if (!current.canWriteSystemSettings) {
            adapter.openWriteSettingsPermission()
            _state.update {
                it.copy(statusNote = "Allow Modify system settings to change adaptive brightness.")
            }
            return false
        }
        val ok = adapter.setAdaptiveBrightness(enabled)
        val snap = adapter.readSnapshot()
        _state.value = applySnapshot(
            snap = snap,
            statusNote = if (ok) null else "Could not update adaptive brightness.",
        )
        return ok
    }

    fun setLockedUsbProtection(enabled: Boolean): Boolean {
        val current = _state.value
        if (current.usbProtectionCapability != HardwareControlCapability.ENFORCED) {
            adapter.openUsbSettings()
            return false
        }
        val ok = adapter.setLockedUsbProtection(enabled)
        val snap = adapter.readSnapshot()
        _state.value = applySnapshot(
            snap = snap,
            statusNote = if (ok) null else "Could not update USB-C lockscreen protection.",
        )
        return ok
    }

    fun setBatteryLimit80(enabled: Boolean): Boolean {
        val current = _state.value
        if (current.batteryLimitCapability != HardwareControlCapability.ENFORCED) {
            adapter.openBatterySettings()
            return false
        }
        val ok = adapter.setBatteryLimit80(enabled)
        val snap = adapter.readSnapshot()
        _state.value = applySnapshot(
            snap = snap,
            statusNote = if (ok) null else "Could not update charging limit.",
        )
        return ok
    }

    fun selectAutoRebootInterval(interval: AutoRebootInterval) {
        adapter.setAutoRebootInterval(interval)
        val snap = adapter.readSnapshot()
        _state.value = applySnapshot(snap = snap, statusNote = null)
    }

    fun onScreenLockChanged(locked: Boolean) {
        adapter.recordLockState(locked, clockMs())
        refresh()
    }

    fun openWriteSettingsPermission() {
        adapter.openWriteSettingsPermission()
    }

    fun openDisplaySettings() {
        adapter.openDisplaySettings()
    }

    fun openUsbSettings() {
        adapter.openUsbSettings()
    }

    fun openBatterySettings() {
        adapter.openBatterySettings()
    }

    fun openSecurityLockSettings() {
        adapter.openSecurityLockSettings()
    }

    fun dismissStatusNote() {
        _state.update { it.copy(statusNote = null) }
    }

    private fun applySnapshot(
        snap: DevicePrivacySnapshot,
        statusNote: String?,
    ): DevicePrivacyUiState {
        val smoothEnabled = snap.peakRefreshRateHz >= 90f
        return DevicePrivacyUiState(
            loaded = true,
            canWriteSystemSettings = snap.canWriteSystemSettings,
            maxRefreshRateHz = snap.maxRefreshRateHz,
            peakRefreshRateHz = snap.peakRefreshRateHz,
            smoothDisplayEnabled = smoothEnabled,
            adaptiveBrightnessEnabled = snap.adaptiveBrightnessEnabled,
            isDeviceSecure = snap.isDeviceSecure,
            usbProtectionCapability = snap.usbProtectionCapability,
            usbProtectionEnabled = snap.usbProtectionEnabled,
            batteryLevelPercent = snap.batteryLevelPercent,
            isCharging = snap.isCharging,
            batteryLimitCapability = snap.batteryLimitCapability,
            batteryLimitEnabled = snap.batteryLimitEnabled,
            autoRebootEnforceable = snap.autoRebootEnforceable,
            autoRebootInterval = snap.autoRebootInterval,
            lockedSinceEpochMs = snap.lockedSinceEpochMs,
            statusNote = statusNote,
        )
    }
}

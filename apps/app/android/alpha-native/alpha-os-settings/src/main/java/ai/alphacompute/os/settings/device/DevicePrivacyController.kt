package ai.alphacompute.os.settings.device

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.os.settings.bridge.SettingsBrokerReply
import ai.alphacompute.os.settings.bridge.SettingsJson
import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.telephony.TelephonyManager
import android.view.Display
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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

// spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model"
internal sealed interface LocalPiiRow {
    data object Offline : LocalPiiRow
    class Saved(val token: String, val enabled: Boolean, val pending: Boolean, val known: Boolean = true) : LocalPiiRow
    class Pending(val writing: Boolean) : LocalPiiRow
    class Unconfirmed(val writing: Boolean) : LocalPiiRow
    class Status(val enabled: Boolean, val loaded: Boolean, val available: Boolean) : LocalPiiRow {
        val unconfirmed get() = !available || enabled != loaded
    }
}

@Suppress("DEPRECATION")
internal suspend fun localPiiPreference(
    context: Context, token: String?, choice: Boolean?,
): LocalPiiRow.Saved? = withContext(Dispatchers.IO) {
    val method = if (choice == null) AlphaIpcContract.LOCAL_PII_READ else AlphaIpcContract.LOCAL_PII_CHOOSE
    val args = choice?.let {
        Bundle().apply {
            putString("token", requireNotNull(token))
            putBoolean("enabled", it)
        }
    }
    val reply = context.contentResolver.call(AlphaIpcContract.PREFERENCES_URI_STRING.toUri(), method, null, args)
        ?: return@withContext null
    LocalPiiRow.Saved(
        reply.getString("token")?.takeIf { it.isNotBlank() } ?: return@withContext null,
        reply.get("enabled") as? Boolean ?: return@withContext null,
        reply.get("pending") as? Boolean ?: return@withContext null,
        reply.get("known") as? Boolean ?: return@withContext null,
    )
}

internal class LocalPiiStartup {
    private var observed: Pair<String, Long>? = null

    fun firstRead(session: ResidentSession): Boolean {
        val key = session.ownerScope to session.epoch
        if (observed == key) return false
        observed = key
        return true
    }
}

internal class LocalPiiVisit(
    private val scope: CoroutineScope,
    private val session: ResidentSession?,
    private val current: () -> Boolean,
    private val startup: LocalPiiStartup = LocalPiiStartup(),
    private val preference: suspend (String?, Boolean?) -> LocalPiiRow.Saved? = { _, _ -> null },
    private val request: suspend (ResidentSession, String, String, String?) -> SettingsBrokerReply,
) {
    var row by mutableStateOf<LocalPiiRow>(LocalPiiRow.Offline)
        private set
    private var work: Job? = null

    fun resume() {
        if (row === LocalPiiRow.Offline) submit(null, opening = true)
    }

    fun pause() {
        row = LocalPiiRow.Offline
        work?.cancel()
        work = null
    }

    fun refresh(shown: LocalPiiRow) {
        if (row === shown && (shown === LocalPiiRow.Offline || shown is LocalPiiRow.Unconfirmed || shown is LocalPiiRow.Status)) submit(null)
    }

    fun retry(shown: LocalPiiRow.Status) {
        if (row === shown && shown.unconfirmed) submit(null, retry = shown.enabled)
    }

    fun setEnabled(shown: LocalPiiRow.Status, enabled: Boolean) {
        if (row === shown && shown.enabled != enabled) submit(enabled)
    }

    fun setEnabled(shown: LocalPiiRow.Saved, enabled: Boolean) {
        if (row === shown && (!shown.known || shown.enabled != enabled)) submit(enabled)
    }

    private suspend fun exchange(owner: ResidentSession, choice: Boolean?): LocalPiiRow.Status? {
        val method = if (choice == null) "GET" else "POST"
        val body = choice?.let { SettingsJson.obj("enabled" to it.toString()) }
        return decode(request(owner, method, AlphaBinderContract.PATH_LOCAL_PII, body), choice)
    }

    private fun submit(choice: Boolean?, opening: Boolean = false, retry: Boolean? = null) {
        val owner = session
        val token = (row as? LocalPiiRow.Saved)?.token
        if (owner == null && choice != null && token == null) return
        if (!current()) return pause()
        var pending = LocalPiiRow.Pending(choice != null)
        row = pending
        work = scope.launch {
            if (row !== pending) return@launch
            if (!current()) {
                row = LocalPiiRow.Offline
                return@launch
            }
            val result = try {
                withTimeoutOrNull<LocalPiiRow?>(10_000L) {
                    if (owner == null) {
                        val saved = preference(token, choice)
                        if (choice == null) return@withTimeoutOrNull saved ?: LocalPiiRow.Offline
                        return@withTimeoutOrNull saved?.takeIf { it.known && it.pending && it.enabled == choice }
                    }
                    val status = exchange(owner, choice) ?: return@withTimeoutOrNull null
                    if (choice != null) return@withTimeoutOrNull status
                    ensureActive()
                    if (row !== pending || !current()) return@withTimeoutOrNull null
                    val start = startup.firstRead(owner) && opening && status.enabled && status.available
                    if (!status.unconfirmed || (!start && retry != status.enabled)) return@withTimeoutOrNull status
                    pending = LocalPiiRow.Pending(true)
                    row = pending
                    exchange(owner, status.enabled)
                }
            } catch (_: Exception) {
                null
            }
            ensureActive()
            if (row === pending) {
                row = if (!current()) LocalPiiRow.Offline else result ?: LocalPiiRow.Unconfirmed(pending.writing)
            }
        }
    }

    private fun decode(reply: SettingsBrokerReply, choice: Boolean?): LocalPiiRow.Status? {
        if (!reply.isSuccess || reply.status != 200 || reply.body.length > 1_024) return null
        val status = SettingsJson.parseObject(reply.body) ?: return null
        if (status.entries.size != 3) return null
        val enabled = status.bool("enabled") ?: return null
        val loaded = status.bool("loaded") ?: return null
        val available = status.bool("available") ?: return null
        if (loaded && (!enabled || !available)) return null
        if (choice != null && (!available || choice != enabled || choice != loaded)) return null
        return LocalPiiRow.Status(enabled, loaded, available)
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

enum class CellularSimStatus {
    READY,
    PIN_LOCKED,
    PUK_LOCKED,
    ABSENT,
    UNKNOWN,
}

object CellularSecurityPolicy {
    const val REASON_ENABLE_2G_FALLBACK: Int = 3
    private const val BITMASK_CDMA: Long = 1L shl 3
    private const val BITMASK_1XRTT: Long = 1L shl 6
    private const val BITMASK_IDEN: Long = 1L shl 10
    private fun radioBit(networkType: Int): Long = 1L shl (networkType - 1)

    val NETWORK_TYPE_BITMASK_2G: Long =
        radioBit(TelephonyManager.NETWORK_TYPE_GSM) or
            radioBit(TelephonyManager.NETWORK_TYPE_GPRS) or
            radioBit(TelephonyManager.NETWORK_TYPE_EDGE) or
            BITMASK_CDMA or
            BITMASK_1XRTT or
            BITMASK_IDEN

    internal fun usableAllowedMask(mask: Long?): Long? = mask?.takeIf { it > 0L }

    fun is2gDisabledInBitmask(allowedBitmask: Long): Boolean {
        return usableAllowedMask(allowedBitmask) != null && (allowedBitmask and NETWORK_TYPE_BITMASK_2G) == 0L
    }

    fun applyDisable2gBitmask(currentAllowedBitmask: Long, disable2g: Boolean): Long {
        return if (disable2g) {
            currentAllowedBitmask and NETWORK_TYPE_BITMASK_2G.inv()
        } else {
            currentAllowedBitmask or NETWORK_TYPE_BITMASK_2G
        }
    }

    fun mapSimState(simState: Int): CellularSimStatus = when (simState) {
        TelephonyManager.SIM_STATE_READY -> CellularSimStatus.READY
        TelephonyManager.SIM_STATE_PIN_REQUIRED -> CellularSimStatus.PIN_LOCKED
        TelephonyManager.SIM_STATE_PUK_REQUIRED -> CellularSimStatus.PUK_LOCKED
        TelephonyManager.SIM_STATE_ABSENT -> CellularSimStatus.ABSENT
        else -> CellularSimStatus.UNKNOWN
    }
}

data class BatteryReading(val percent: Int, val charging: Boolean)

data class DevicePrivacySnapshot(
    val canWriteSystemSettings: Boolean = false,
    val maxRefreshRateHz: Float = 60f,
    val peakRefreshRateHz: Float? = null,
    val adaptiveBrightnessEnabled: Boolean = false,
    val isDeviceSecure: Boolean = false,
    val usbProtectionCapability: HardwareControlCapability = HardwareControlCapability.SYSTEM_MANAGED,
    val usbProtectionEnabled: Boolean = false,
    val batteryLimitCapability: HardwareControlCapability = HardwareControlCapability.SYSTEM_MANAGED,
    val batteryLimitEnabled: Boolean = false,
    val hasTelephonyHardware: Boolean = false,
    val disable2gCapability: HardwareControlCapability = HardwareControlCapability.SYSTEM_MANAGED,
    val disable2gEnabled: Boolean = false,
    val cellularSecuritySupported: Boolean = false,
    val simStatus: CellularSimStatus = CellularSimStatus.UNKNOWN,
    val autoRebootEnforceable: Boolean = false,
    val autoRebootInterval: AutoRebootInterval = AutoRebootInterval.OFF,
    val lockedSinceEpochMs: Long? = null,
)

data class DevicePrivacyUiState(
    val loaded: Boolean = false,
    val canWriteSystemSettings: Boolean = false,
    val maxRefreshRateHz: Float = 60f,
    val peakRefreshRateHz: Float? = null,
    val adaptiveBrightnessEnabled: Boolean = false,
    val isDeviceSecure: Boolean = false,
    val usbProtectionCapability: HardwareControlCapability = HardwareControlCapability.SYSTEM_MANAGED,
    val usbProtectionEnabled: Boolean = false,
    val batteryLevelPercent: Int = -1,
    val isCharging: Boolean = false,
    val batteryLimitCapability: HardwareControlCapability = HardwareControlCapability.SYSTEM_MANAGED,
    val batteryLimitEnabled: Boolean = false,
    val hasTelephonyHardware: Boolean = false,
    val disable2gCapability: HardwareControlCapability = HardwareControlCapability.SYSTEM_MANAGED,
    val disable2gEnabled: Boolean = false,
    val cellularSecuritySupported: Boolean = false,
    val simStatus: CellularSimStatus = CellularSimStatus.UNKNOWN,
    val autoRebootEnforceable: Boolean = false,
    val autoRebootInterval: AutoRebootInterval = AutoRebootInterval.OFF,
    val lockedSinceEpochMs: Long? = null,
    val statusNote: String? = null,
) {
    val supportsHighRefreshRate: Boolean
        get() = maxRefreshRateHz.roundToInt() >= 90

    val displayPeakHz: Int?
        get() = peakRefreshRateHz?.coerceAtMost(maxRefreshRateHz)?.roundToInt()

    val smoothDisplayEnabled: Boolean
        get() = (displayPeakHz ?: 0) >= 90

    val hubSummaryLine: String
        get() = buildList {
            if (supportsHighRefreshRate) {
                add(displayPeakHz?.let { "$it Hz display" } ?: "System refresh rate")
            } else {
                add(if (adaptiveBrightnessEnabled) "Adaptive brightness on" else "Manual brightness")
            }
            if (autoRebootEnforceable && autoRebootInterval != AutoRebootInterval.OFF) {
                add("Auto-reboot ${autoRebootInterval.shortLabel}")
            } else if (batteryLimitCapability == HardwareControlCapability.ENFORCED && batteryLimitEnabled) {
                add("80% battery limit")
            } else if (usbProtectionCapability == HardwareControlCapability.ENFORCED && usbProtectionEnabled) {
                add("USB-C locked")
            } else if (disable2gCapability == HardwareControlCapability.ENFORCED && disable2gEnabled) {
                add("2G blocked")
            }
        }.joinToString(" - ")

    val hubStatusPill: String?
        get() = when {
            autoRebootInterval != AutoRebootInterval.OFF && autoRebootEnforceable -> autoRebootInterval.shortLabel
            usbProtectionCapability == HardwareControlCapability.ENFORCED && usbProtectionEnabled -> "Protected"
            disable2gCapability == HardwareControlCapability.ENFORCED && disable2gEnabled -> "Protected"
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
    fun readBattery(): BatteryReading
    fun readSnapshot(): DevicePrivacySnapshot
    fun setPeakRefreshRate(hz: Float): Boolean
    fun setAdaptiveBrightness(enabled: Boolean): Boolean
    fun setLockedUsbProtection(enabled: Boolean): Boolean
    fun setBatteryLimit80(enabled: Boolean): Boolean
    fun setDisable2g(disabled: Boolean): Boolean
    fun setAutoRebootInterval(interval: AutoRebootInterval): Boolean
    fun recordLockState(locked: Boolean, nowEpochMs: Long)
    fun openWriteSettingsPermission(): Boolean
    fun openDisplaySettings(): Boolean
    fun openUsbSettings(): Boolean
    fun openBatterySettings(): Boolean
    fun openMobileNetworkSettings(): Boolean
    fun openCellularNetworkSecuritySettings(): Boolean
    fun openSimLockSettings(): Boolean
    fun openSecurityLockSettings(): Boolean
}

class AndroidDevicePrivacyAdapter(
    context: Context,
) : DevicePrivacyAdapter {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences by lazy {
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    override fun readBattery(): BatteryReading {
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
        return BatteryReading(batteryPct, isCharging)
    }

    override fun readSnapshot(): DevicePrivacySnapshot {
        val resolver = appContext.contentResolver
        val canWrite = runCatching { Settings.System.canWrite(appContext) }.getOrDefault(false)
        val maxHz = detectMaxDisplayRefreshRateHz()
        val storedPeakHz = runCatching {
            Settings.System.getFloat(resolver, KEY_PEAK_REFRESH_RATE)
        }.getOrNull()?.takeIf { it.isFinite() && it > 0f }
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
        val hasTelephony = runCatching {
            appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)
        }.getOrDefault(false)
        val telephony = if (hasTelephony) {
            appContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        } else {
            null
        }
        val simStatus = if (telephony != null) {
            runCatching { CellularSecurityPolicy.mapSimState(telephony.simState) }
                .getOrDefault(CellularSimStatus.UNKNOWN)
        } else {
            CellularSimStatus.ABSENT
        }
        val cellularSecuritySupported = hasTelephony && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        val twoGState = read2gDisableState(telephony)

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
            batteryLimitCapability = if (batteryLimitEnforceable) {
                HardwareControlCapability.ENFORCED
            } else {
                HardwareControlCapability.SYSTEM_MANAGED
            },
            batteryLimitEnabled = batteryLimitEnabled,
            hasTelephonyHardware = hasTelephony,
            disable2gCapability = twoGState.first,
            disable2gEnabled = twoGState.second,
            cellularSecuritySupported = cellularSecuritySupported,
            simStatus = simStatus,
            autoRebootInterval = interval,
            lockedSinceEpochMs = lockedAt,
        )
    }

    override fun setPeakRefreshRate(hz: Float): Boolean {
        if (!runCatching { Settings.System.canWrite(appContext) }.getOrDefault(false)) return false
        return runCatching {
            val resolver = appContext.contentResolver
            Settings.System.putFloat(resolver, KEY_PEAK_REFRESH_RATE, hz) &&
                Settings.System.putFloat(resolver, KEY_MIN_REFRESH_RATE, 60f)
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

    override fun setDisable2g(disabled: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        if (!hasPermission(PERMISSION_MODIFY_PHONE_STATE)) return false
        val telephony = appContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return false
        val reason = resolveEnable2gReason()
        val currentAllowed = readAllowedNetworkTypesForReason(telephony, reason) ?: return false
        val updatedAllowed = CellularSecurityPolicy.usableAllowedMask(
            CellularSecurityPolicy.applyDisable2gBitmask(currentAllowed, disabled),
        ) ?: return false
        return runCatching {
            val setter = TelephonyManager::class.java.getMethod(
                "setAllowedNetworkTypesForReason",
                Int::class.javaPrimitiveType,
                Long::class.javaPrimitiveType,
            )
            setter.invoke(telephony, reason, updatedAllowed)
            true
        }.getOrDefault(false)
    }

    override fun setAutoRebootInterval(interval: AutoRebootInterval): Boolean {
        prefs.edit { putInt(PREF_AUTO_REBOOT_HOURS, interval.hours) }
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
                prefs.edit { putLong(PREF_LOCKED_SINCE_MS, nowEpochMs) }
            }
        } else {
            prefs.edit { remove(PREF_LOCKED_SINCE_MS) }
        }
    }

    override fun openWriteSettingsPermission(): Boolean {
        val intent = Intent(
            Settings.ACTION_MANAGE_WRITE_SETTINGS,
            "package:${appContext.packageName}".toUri(),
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
        return launchFirstResolvable(candidates)
    }

    override fun openMobileNetworkSettings(): Boolean {
        val candidates = listOf(
            Intent(Settings.ACTION_NETWORK_OPERATOR_SETTINGS),
            Intent(Settings.ACTION_DATA_ROAMING_SETTINGS),
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
        return launchFirstResolvable(candidates)
    }

    override fun openCellularNetworkSecuritySettings(): Boolean {
        val candidates = listOf(
            Intent(ACTION_CELLULAR_NETWORK_SECURITY),
            Intent(ACTION_MOBILE_NETWORK_SECURITY_SETTINGS),
            Intent(Settings.ACTION_NETWORK_OPERATOR_SETTINGS),
            Intent(Settings.ACTION_DATA_ROAMING_SETTINGS),
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
            Intent(Settings.ACTION_SECURITY_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
        return launchFirstResolvable(candidates)
    }

    override fun openSimLockSettings(): Boolean {
        val candidates = listOf(
            Intent(ACTION_SIM_LOCK_SETTINGS),
            Intent().setClassName(
                "com.android.settings",
                "com.android.settings.Settings\$IccLockSettingsActivity",
            ),
            Intent(Settings.ACTION_SECURITY_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
        return launchFirstResolvable(candidates)
    }

    override fun openSecurityLockSettings(): Boolean {
        val candidates = listOf(
            Intent(Settings.ACTION_SECURITY_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
        return launchFirstResolvable(candidates)
    }

    private fun read2gDisableState(telephony: TelephonyManager?): Pair<HardwareControlCapability, Boolean> {
        if (telephony == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return HardwareControlCapability.SYSTEM_MANAGED to false
        }
        val canModify = hasPermission(PERMISSION_MODIFY_PHONE_STATE)
        if (!canModify) {
            return HardwareControlCapability.SYSTEM_MANAGED to false
        }
        val reason = resolveEnable2gReason()
        val allowedMask = readAllowedNetworkTypesForReason(telephony, reason)
            ?: return HardwareControlCapability.SYSTEM_MANAGED to false
        val hasSetter = runCatching {
            TelephonyManager::class.java.getMethod(
                "setAllowedNetworkTypesForReason",
                Int::class.javaPrimitiveType,
                Long::class.javaPrimitiveType,
            )
            true
        }.getOrDefault(false)
        if (!hasSetter) {
            return HardwareControlCapability.SYSTEM_MANAGED to false
        }
        return HardwareControlCapability.ENFORCED to CellularSecurityPolicy.is2gDisabledInBitmask(allowedMask)
    }

    private fun resolveEnable2gReason(): Int {
        return runCatching {
            TelephonyManager::class.java
                .getField("ALLOWED_NETWORK_TYPES_REASON_ENABLE_2G")
                .getInt(null)
        }.getOrDefault(CellularSecurityPolicy.REASON_ENABLE_2G_FALLBACK)
    }

    private fun readAllowedNetworkTypesForReason(telephony: TelephonyManager, reason: Int): Long? {
        return runCatching {
            val getter = TelephonyManager::class.java.getMethod(
                "getAllowedNetworkTypesForReason",
                Int::class.javaPrimitiveType,
            )
            CellularSecurityPolicy.usableAllowedMask(getter.invoke(telephony, reason) as? Long)
        }.getOrNull()
    }

    private fun launchFirstResolvable(candidates: List<Intent>): Boolean {
        val pm = appContext.packageManager
        val unresolved = mutableListOf<Intent>()
        for (raw in candidates) {
            val candidate = Intent(raw).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val resolves = runCatching { pm.resolveActivity(candidate, 0) != null }.getOrDefault(false)
            if (!resolves) unresolved.add(candidate)
            else if (launchIntent(candidate)) return true
        }
        return unresolved.any(::launchIntent)
    }

    private fun detectMaxDisplayRefreshRateHz(): Float {
        return runCatching {
            val dm = appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
            val maxMode = display?.supportedModes?.maxOfOrNull { it.refreshRate }
            val active = display?.refreshRate ?: 60f
            maxOf(maxMode ?: 60f, active).takeIf { it.isFinite() && it >= 60f } ?: 60f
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
        private const val PERMISSION_MODIFY_PHONE_STATE = "android.permission.MODIFY_PHONE_STATE"
        private const val ACTION_CELLULAR_NETWORK_SECURITY = "android.settings.CELLULAR_NETWORK_SECURITY"
        private const val ACTION_MOBILE_NETWORK_SECURITY_SETTINGS = "android.settings.MOBILE_NETWORK_SECURITY_SETTINGS"
        private const val ACTION_SIM_LOCK_SETTINGS = "android.settings.SIM_LOCK_SETTINGS"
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

    private val settings = Dispatchers.IO.limitedParallelism(1)

    suspend fun refreshBattery() {
        val battery = withContext(Dispatchers.IO) { adapter.readBattery() }
        _state.update { it.copy(batteryLevelPercent = battery.percent, isCharging = battery.charging) }
    }

    suspend fun refresh() {
        val snap = withContext(settings) { adapter.readSnapshot() }
        _state.update { current ->
            applySnapshot(snap, statusNote = current.statusNote)
        }
    }

    // spec/app/settings/preferences.md, "Story: Check which device settings took effect"
    suspend fun setSmoothDisplay(enabled: Boolean): Boolean {
        val current = _state.value
        if (!current.supportsHighRefreshRate) return false
        if (!current.canWriteSystemSettings) {
            adapter.openWriteSettingsPermission()
            _state.update {
                it.copy(statusNote = "Allow Modify system settings to adjust display refresh rate.")
            }
            return false
        }
        val targetHz = if (enabled) current.maxRefreshRateHz else 60f
        val (written, snap) = withContext(settings) { adapter.setPeakRefreshRate(targetHz) to adapter.readSnapshot() }
        val confirmed = written && snap.peakRefreshRateHz == targetHz && snap.maxRefreshRateHz >= targetHz
        _state.value = applySnapshot(
            snap = snap,
            statusNote = if (confirmed) null else "Could not confirm the display refresh rate.",
        )
        return confirmed
    }

    suspend fun setAdaptiveBrightness(enabled: Boolean): Boolean {
        val current = _state.value
        if (!current.canWriteSystemSettings) {
            adapter.openWriteSettingsPermission()
            _state.update {
                it.copy(statusNote = "Allow Modify system settings to change adaptive brightness.")
            }
            return false
        }
        val (ok, snap) = withContext(settings) { adapter.setAdaptiveBrightness(enabled) to adapter.readSnapshot() }
        _state.value = applySnapshot(
            snap = snap,
            statusNote = if (ok) null else "Could not update adaptive brightness.",
        )
        return ok
    }

    suspend fun setLockedUsbProtection(enabled: Boolean): Boolean {
        val current = _state.value
        if (current.usbProtectionCapability != HardwareControlCapability.ENFORCED) {
            adapter.openUsbSettings()
            return false
        }
        val (ok, snap) = withContext(settings) { adapter.setLockedUsbProtection(enabled) to adapter.readSnapshot() }
        _state.value = applySnapshot(
            snap = snap,
            statusNote = if (ok) null else "Could not update USB-C lockscreen protection.",
        )
        return ok
    }

    suspend fun setBatteryLimit80(enabled: Boolean): Boolean {
        val current = _state.value
        if (current.batteryLimitCapability != HardwareControlCapability.ENFORCED) {
            adapter.openBatterySettings()
            return false
        }
        val (ok, snap) = withContext(settings) { adapter.setBatteryLimit80(enabled) to adapter.readSnapshot() }
        _state.value = applySnapshot(
            snap = snap,
            statusNote = if (ok) null else "Could not update charging limit.",
        )
        return ok
    }

    suspend fun setDisable2g(disabled: Boolean): Boolean {
        val current = _state.value
        if (current.disable2gCapability != HardwareControlCapability.ENFORCED) {
            adapter.openMobileNetworkSettings()
            return false
        }
        val (written, snap) = withContext(settings) { adapter.setDisable2g(disabled) to adapter.readSnapshot() }
        val confirmed = written && snap.disable2gCapability == HardwareControlCapability.ENFORCED &&
            snap.disable2gEnabled == disabled
        _state.value = applySnapshot(
            snap = snap,
            statusNote = if (confirmed) null else "Could not confirm the change to 2G connectivity protection.",
        )
        return confirmed
    }

    // spec/app/settings/preferences.md, "Story: Check which device settings took effect"
    suspend fun selectAutoRebootInterval(interval: AutoRebootInterval) {
        val snap = withContext(settings) {
            adapter.setAutoRebootInterval(interval)
            adapter.readSnapshot()
        }
        _state.value = applySnapshot(
            snap = snap,
            statusNote = if (snap.autoRebootInterval == interval) null else "Could not confirm the saved reboot preference.",
        )
    }

    suspend fun onScreenLockChanged(locked: Boolean) {
        withContext(settings) { adapter.recordLockState(locked, clockMs()) }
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

    fun openMobileNetworkSettings() {
        adapter.openMobileNetworkSettings()
    }

    fun openCellularNetworkSecuritySettings() {
        adapter.openCellularNetworkSecuritySettings()
    }

    fun openSimLockSettings() {
        adapter.openSimLockSettings()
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
        return DevicePrivacyUiState(
            loaded = true,
            canWriteSystemSettings = snap.canWriteSystemSettings,
            maxRefreshRateHz = snap.maxRefreshRateHz,
            peakRefreshRateHz = snap.peakRefreshRateHz,
            adaptiveBrightnessEnabled = snap.adaptiveBrightnessEnabled,
            isDeviceSecure = snap.isDeviceSecure,
            usbProtectionCapability = snap.usbProtectionCapability,
            usbProtectionEnabled = snap.usbProtectionEnabled,
            batteryLevelPercent = _state.value.batteryLevelPercent,
            isCharging = _state.value.isCharging,
            batteryLimitCapability = snap.batteryLimitCapability,
            batteryLimitEnabled = snap.batteryLimitEnabled,
            hasTelephonyHardware = snap.hasTelephonyHardware,
            disable2gCapability = snap.disable2gCapability,
            disable2gEnabled = snap.disable2gEnabled,
            cellularSecuritySupported = snap.cellularSecuritySupported,
            simStatus = snap.simStatus,
            autoRebootEnforceable = snap.autoRebootEnforceable,
            autoRebootInterval = snap.autoRebootInterval,
            lockedSinceEpochMs = snap.lockedSinceEpochMs,
            statusNote = statusNote,
        )
    }
}

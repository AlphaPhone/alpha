package ai.alphacompute.os.settings.oobe

import android.Manifest
import android.app.AppOpsManager
import android.app.KeyguardManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.telephony.euicc.EuiccManager
import androidx.core.content.edit
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean

object AlphaOobeContract {
    const val ACTION_WELCOME_SETUP = "ai.alphacompute.os.settings.ACTION_WELCOME_SETUP"
    const val EXTRA_AUTO_LAUNCH = "ai.alphacompute.os.settings.EXTRA_AUTO_LAUNCH"
    const val EXTRA_RESUME_RETURN = "ai.alphacompute.os.settings.EXTRA_RESUME_RETURN"
    const val EXTRA_PROVISION_MODE = "ai.alphacompute.os.settings.EXTRA_PROVISION_MODE"
    const val EXTRA_RESULT_THEME_MODE = "ai.alphacompute.os.settings.EXTRA_RESULT_THEME_MODE"
    const val EXTRA_RESULT_NAV_MODE = "ai.alphacompute.os.settings.EXTRA_RESULT_NAV_MODE"
    const val NAV_MODE_GESTURAL = "gestural"
    const val NAV_MODE_THREE_BUTTON = "three_button"
    const val SETTINGS_PACKAGE = "ai.alphacompute.os.settings"
    const val CORE_PACKAGE = "ai.alphacompute.alphaphone"
    const val PREFS_NAME = "alpha_oobe_prefs"
    const val KEY_OOBE_COMPLETED = "alpha_oobe_completed"
    const val KEY_OOBE_COMPLETED_AT_MS = "alpha_oobe_completed_at_ms"
    const val KEY_DEVICE_CONFIGURED = "alpha_device_configured"
    const val KEY_PREFERRED_ENGINE = "alpha_oobe_preferred_engine"
    const val KEY_PREFERRED_NAV_MODE = "alpha_oobe_preferred_nav_mode"
    const val KEY_ACTIVE_STEP = "alpha_oobe_active_step"
    const val KEY_OOBE_UPGRADE_PROMPTED_V1 = "oobe_upgrade_prompted_v1"
    const val PROVIDER_AUTHORITY = "ai.alphacompute.os.settings.oobe"
    const val PATH_STATUS = "/status"
    const val STATUS_URI = "content://ai.alphacompute.os.settings.oobe/status"
    const val COLUMN_OOBE_COMPLETED = "oobe_completed"
    const val COLUMN_CONFIGURED = "configured"
    const val MIME_TYPE_STATUS = "vnd.android.cursor.item/vnd.ai.alphacompute.os.settings.oobe"

    fun normalizeThemeWireId(themeId: String): String =
        themeId.trim().lowercase(Locale.ROOT).replace('-', '_')
}

interface OobePreferences {
    fun isOobeCompleted(): Boolean
    fun setOobeCompleted(completed: Boolean, completedAtMs: Long, preferredEngineId: String? = null)
    fun isDeviceConfiguredFlag(): Boolean
    fun setDeviceConfiguredFlag(configured: Boolean)
    fun preferredEngineId(): String?
    fun setPreferredEngineId(engineId: String)
    fun activeStepName(): String?
    fun setActiveStepName(stepName: String)
    fun preferredNavMode(): String? = null
    fun setPreferredNavMode(navMode: String) = Unit
    fun isUpgradePromptedV1(): Boolean = false
    fun setUpgradePromptedV1(prompted: Boolean) = Unit
}

class AndroidOobePreferences(context: Context) : OobePreferences {
    private val resolver = context.applicationContext.contentResolver
    private val prefs = context.applicationContext.getSharedPreferences(
        AlphaOobeContract.PREFS_NAME,
        Context.MODE_PRIVATE,
    )

    override fun isOobeCompleted(): Boolean =
        prefs.getBoolean(AlphaOobeContract.KEY_OOBE_COMPLETED, false)

    override fun setOobeCompleted(completed: Boolean, completedAtMs: Long, preferredEngineId: String?) {
        prefs.edit().apply {
            putBoolean(AlphaOobeContract.KEY_OOBE_COMPLETED, completed)
            putLong(AlphaOobeContract.KEY_OOBE_COMPLETED_AT_MS, completedAtMs)
            if (!preferredEngineId.isNullOrBlank()) {
                putString(AlphaOobeContract.KEY_PREFERRED_ENGINE, preferredEngineId)
            }
            apply()
        }
        runCatching { resolver.notifyChange(AlphaOobeContract.STATUS_URI.toUri(), null) }
    }

    override fun isDeviceConfiguredFlag(): Boolean =
        prefs.getBoolean(AlphaOobeContract.KEY_DEVICE_CONFIGURED, false)

    override fun setDeviceConfiguredFlag(configured: Boolean) {
        prefs.edit { putBoolean(AlphaOobeContract.KEY_DEVICE_CONFIGURED, configured) }
        runCatching { resolver.notifyChange(AlphaOobeContract.STATUS_URI.toUri(), null) }
    }

    override fun preferredEngineId(): String? =
        prefs.getString(AlphaOobeContract.KEY_PREFERRED_ENGINE, null)

    override fun setPreferredEngineId(engineId: String) {
        prefs.edit { putString(AlphaOobeContract.KEY_PREFERRED_ENGINE, engineId) }
    }

    override fun activeStepName(): String? =
        prefs.getString(AlphaOobeContract.KEY_ACTIVE_STEP, null)

    override fun setActiveStepName(stepName: String) {
        prefs.edit { putString(AlphaOobeContract.KEY_ACTIVE_STEP, stepName) }
    }

    override fun preferredNavMode(): String? =
        prefs.getString(AlphaOobeContract.KEY_PREFERRED_NAV_MODE, null)

    override fun setPreferredNavMode(navMode: String) {
        prefs.edit { putString(AlphaOobeContract.KEY_PREFERRED_NAV_MODE, navMode) }
    }

    override fun isUpgradePromptedV1(): Boolean =
        prefs.getBoolean(AlphaOobeContract.KEY_OOBE_UPGRADE_PROMPTED_V1, false)

    override fun setUpgradePromptedV1(prompted: Boolean) {
        prefs.edit { putBoolean(AlphaOobeContract.KEY_OOBE_UPGRADE_PROMPTED_V1, prompted) }
    }
}

interface OobeSystemAdapter {
    fun isUserUnlocked(): Boolean
    fun isDeviceProvisioned(): Boolean = true
    fun isUserSetupComplete(): Boolean
    fun disableFirstBootReceiver(): Boolean
    fun hasRecordAudioPermission(): Boolean
    fun canDrawOverlays(): Boolean
    fun openMicPermissionSettings(): Boolean = false
    fun openOverlayPermissionSettings(): Boolean
    fun openAndroidSettings(): Boolean = false
    fun launchHome(): Boolean
    fun readDeviceBasics(): OobeDeviceBasics = OobeDeviceBasics()
    fun observeConnectivity(onSnapshot: (OobeWifiSnapshot) -> Unit): () -> Unit = {}
    fun readSecurityStatus(): OobeSecurityStatus = OobeSecurityStatus()
    fun openLanguageSettings(): Boolean = false
    fun openDateTimeSettings(): Boolean = false
    fun openWifiSettings(): Boolean = false
    fun openAccessibilitySettings(): Boolean = false
    fun openSimSettings(): Boolean = false
    fun openScreenLockSetup(): Boolean = false
    fun openBiometricEnroll(): Boolean = false
}

class AndroidOobeSystemAdapter(context: Context) : OobeSystemAdapter {
    private val appContext = context.applicationContext

    override fun isUserUnlocked(): Boolean {
        val userManager = appContext.getSystemService(UserManager::class.java)
        return userManager?.isUserUnlocked ?: true
    }

    override fun isDeviceProvisioned(): Boolean = runCatching {
        Settings.Global.getInt(appContext.contentResolver, Settings.Global.DEVICE_PROVISIONED, 0) == 1
    }.getOrDefault(false)

    override fun isUserSetupComplete(): Boolean = runCatching {
        Settings.Secure.getInt(appContext.contentResolver, "user_setup_complete", 0) == 1
    }.getOrDefault(false)

    override fun disableFirstBootReceiver(): Boolean = runCatching {
        val component = ComponentName(appContext, AlphaFirstBootReceiver::class.java)
        appContext.packageManager.setComponentEnabledSetting(
            component,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
        true
    }.getOrDefault(false)

    override fun hasRecordAudioPermission(): Boolean {
        if (isPackageInstalled(AlphaOobeContract.CORE_PACKAGE)) {
            return runCatching {
                appContext.packageManager.checkPermission(
                    Manifest.permission.RECORD_AUDIO,
                    AlphaOobeContract.CORE_PACKAGE,
                ) == PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false)
        }
        return ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }

    override fun canDrawOverlays(): Boolean {
        if (isPackageInstalled(AlphaOobeContract.CORE_PACKAGE)) {
            if (hasCoreSystemAlertWindowPermission()) {
                return true
            }
            val enabledServices = runCatching {
                Settings.Secure.getString(
                    appContext.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                )
            }.getOrNull()
            return AlphaOobePolicy.isCoreAccessibilityOverlayEnabled(enabledServices)
        }
        return runCatching {
            Settings.canDrawOverlays(appContext)
        }.getOrDefault(false)
    }

    @Suppress("DEPRECATION")
    private fun hasCoreSystemAlertWindowPermission(): Boolean = runCatching {
        val appOps = appContext.getSystemService(AppOpsManager::class.java) ?: return false
        val info = appContext.packageManager.getApplicationInfo(AlphaOobeContract.CORE_PACKAGE, 0)
        appOps.unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW,
            info.uid,
            AlphaOobeContract.CORE_PACKAGE,
        ) == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    override fun openMicPermissionSettings(): Boolean {
        if (!isPackageInstalled(AlphaOobeContract.CORE_PACKAGE)) {
            return false
        }
        val details = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            "package:${AlphaOobeContract.CORE_PACKAGE}".toUri(),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val resolved = runCatching { details.resolveActivity(appContext.packageManager) }.getOrNull()
        if (resolved == null) return false
        return runCatching {
            appContext.startActivity(details)
            true
        }.getOrDefault(false)
    }

    override fun openOverlayPermissionSettings(): Boolean {
        val targetPackage = if (isPackageInstalled(AlphaOobeContract.CORE_PACKAGE)) {
            AlphaOobeContract.CORE_PACKAGE
        } else {
            appContext.packageName
        }
        val specific = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            "package:$targetPackage".toUri(),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { appContext.startActivity(specific); true }.getOrDefault(false)) {
            return true
        }
        val generic = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            appContext.startActivity(generic)
            true
        }.getOrDefault(false)
    }

    override fun launchHome(): Boolean {
        val home = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_HOME)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            appContext.startActivity(home)
            true
        }.getOrDefault(false)
    }

    override fun readDeviceBasics(): OobeDeviceBasics {
        val locale = Locale.getDefault()
        val languageLabel = OobeDeviceBasicsFormatter.formatLanguageLabel(locale.getDisplayName(locale))
        val tz = TimeZone.getDefault()
        val timeZoneDisplay = tz.getDisplayName(tz.inDaylightTime(Date()), TimeZone.LONG, locale)
        val timeZoneLabel = OobeDeviceBasicsFormatter.formatTimeZoneLabel(timeZoneDisplay.ifBlank { tz.id })
        val wifiSnapshot = readConnectivitySnapshot()
        val simSnapshot = readSimSnapshot()
        return OobeDeviceBasics(
            languageLabel = languageLabel,
            timeZoneLabel = timeZoneLabel,
            wifiStatusLabel = wifiSnapshot.statusLabel,
            wifiConnected = wifiSnapshot.wifiConnected,
            networkConnected = wifiSnapshot.networkConnected,
            wifiLimited = wifiSnapshot.wifiLimited,
            simStatusLabel = simSnapshot.statusLabel,
            simActive = simSnapshot.simActive,
            esimSupported = simSnapshot.esimSupported,
        )
    }

    override fun readSecurityStatus(): OobeSecurityStatus = runCatching {
        val keyguard = appContext.getSystemService(KeyguardManager::class.java)
        val deviceSecure = keyguard?.isDeviceSecure == true
        val biometric = appContext.getSystemService(BiometricManager::class.java)
        val authResult = if (biometric == null) {
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            biometric.canAuthenticate(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.BIOMETRIC_WEAK,
            )
        } else {
            @Suppress("DEPRECATION")
            biometric.canAuthenticate()
        }
        val hardwarePresent = authResult == BiometricManager.BIOMETRIC_SUCCESS ||
            authResult == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                authResult == BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED)
        val enrolled = authResult == BiometricManager.BIOMETRIC_SUCCESS
        OobeSecurityStatus(
            deviceSecure = deviceSecure,
            biometricHardwarePresent = hardwarePresent,
            biometricEnrolled = enrolled,
        )
    }.getOrElse { OobeSecurityStatus() }

    override fun openLanguageSettings(): Boolean =
        launchSystemSettingsIntent(Settings.ACTION_LOCALE_SETTINGS)

    override fun openDateTimeSettings(): Boolean =
        launchSystemSettingsIntent(Settings.ACTION_DATE_SETTINGS)

    override fun openWifiSettings(): Boolean =
        launchSystemSettingsIntent(Settings.ACTION_WIFI_SETTINGS)

    override fun openAccessibilitySettings(): Boolean =
        launchSystemSettingsIntent(Settings.ACTION_ACCESSIBILITY_SETTINGS)

    override fun openSimSettings(): Boolean {
        val simSnapshot = readSimSnapshot()
        if (simSnapshot.esimSupported && !simSnapshot.simActive) {
            if (launchSystemSettingsIntent(EuiccManager.ACTION_MANAGE_EMBEDDED_SUBSCRIPTIONS)) {
                return true
            }
        }
        return launchSystemSettingsIntent(Settings.ACTION_NETWORK_OPERATOR_SETTINGS) ||
            launchSystemSettingsIntent(Settings.ACTION_DATA_ROAMING_SETTINGS) ||
            launchSystemSettingsIntent(Settings.ACTION_WIRELESS_SETTINGS) ||
            launchSystemSettingsIntent(Settings.ACTION_SETTINGS)
    }

    override fun openScreenLockSetup(): Boolean =
        launchSystemSettingsIntent(DevicePolicyManager.ACTION_SET_NEW_PASSWORD) ||
            launchSystemSettingsIntent(Settings.ACTION_SECURITY_SETTINGS)

    override fun openBiometricEnroll(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val enrollIntent = Intent(Settings.ACTION_BIOMETRIC_ENROLL).apply {
                putExtra(
                    Settings.EXTRA_BIOMETRIC_AUTHENTICATORS_ALLOWED,
                    BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.BIOMETRIC_WEAK,
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (launchResolvedIntent(enrollIntent)) {
                return true
            }
        }
        @Suppress("DEPRECATION")
        if (launchSystemSettingsIntent(Settings.ACTION_FINGERPRINT_ENROLL)) {
            return true
        }
        return openScreenLockSetup()
    }

    override fun openAndroidSettings(): Boolean =
        launchSystemSettingsIntent(Settings.ACTION_SETTINGS)

    private fun launchSystemSettingsIntent(action: String): Boolean =
        launchResolvedIntent(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    private fun launchResolvedIntent(intent: Intent): Boolean {
        val resolved = runCatching { intent.resolveActivity(appContext.packageManager) }.getOrNull()
        if (resolved == null) return false
        return runCatching {
            appContext.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    private fun readSimSnapshot(): OobeSimSnapshot = runCatching {
        val euicc = appContext.getSystemService(EuiccManager::class.java)
        val esimSupported = euicc?.isEnabled == true
        val telephony = appContext.getSystemService(TelephonyManager::class.java)
        val subscriptionManager = appContext.getSystemService(SubscriptionManager::class.java)
        val activeSubCarrier = runCatching {
            @Suppress("MissingPermission")
            subscriptionManager?.activeSubscriptionInfoList
                ?.firstOrNull()
                ?.carrierName
                ?.toString()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        }.getOrNull()
        val simState = telephony?.simState ?: TelephonyManager.SIM_STATE_UNKNOWN
        val simReady = !activeSubCarrier.isNullOrBlank() || simState == TelephonyManager.SIM_STATE_READY
        val simLocked = simState == TelephonyManager.SIM_STATE_PIN_REQUIRED ||
            simState == TelephonyManager.SIM_STATE_PUK_REQUIRED ||
            simState == TelephonyManager.SIM_STATE_NETWORK_LOCKED
        val carrierName = activeSubCarrier
            ?: telephony?.simOperatorName?.trim()?.takeIf { it.isNotEmpty() }
            ?: telephony?.networkOperatorName?.trim()?.takeIf { it.isNotEmpty() }
        OobeDeviceBasicsFormatter.formatSimStatus(
            activeCarrierName = carrierName,
            simReady = simReady,
            simLocked = simLocked,
            esimSupported = esimSupported,
        )
    }.getOrElse {
        OobeDeviceBasicsFormatter.formatSimStatus(
            activeCarrierName = null,
            simReady = false,
            simLocked = false,
            esimSupported = false,
        )
    }

    override fun observeConnectivity(onSnapshot: (OobeWifiSnapshot) -> Unit): () -> Unit {
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return {}
        val active = AtomicBoolean(true)
        fun emit(snapshot: OobeWifiSnapshot) {
            if (active.get()) {
                onSnapshot(snapshot)
            }
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val capabilities = runCatching { cm.getNetworkCapabilities(network) }.getOrNull()
                emit(snapshotFromCapabilities(capabilities))
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                emit(snapshotFromCapabilities(networkCapabilities))
            }

            override fun onLost(network: Network) {
                val replacement = runCatching {
                    cm.activeNetwork?.takeIf { it != network }?.let { cm.getNetworkCapabilities(it) }
                }.getOrNull()
                emit(snapshotFromCapabilities(replacement))
            }

            override fun onUnavailable() {
                emit(snapshotFromCapabilities(null))
            }
        }
        val registered = runCatching {
            cm.registerDefaultNetworkCallback(callback, Handler(Looper.getMainLooper()))
            true
        }.getOrDefault(false)
        if (!registered) {
            active.set(false)
            return {}
        }
        return {
            if (active.compareAndSet(true, false)) {
                runCatching { cm.unregisterNetworkCallback(callback) }
            }
        }
    }

    private fun readConnectivitySnapshot(): OobeWifiSnapshot = runCatching {
        val cm = appContext.getSystemService(ConnectivityManager::class.java)
            ?: return snapshotFromCapabilities(null)
        val activeNetwork = cm.activeNetwork
        val capabilities = activeNetwork?.let { cm.getNetworkCapabilities(it) }
        snapshotFromCapabilities(capabilities)
    }.getOrElse {
        snapshotFromCapabilities(null)
    }

    private fun snapshotFromCapabilities(capabilities: NetworkCapabilities?): OobeWifiSnapshot {
        val wifiConnected = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val cellularConnected = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        val ethernetConnected = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
        val hasInternet = capabilities != null &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
            !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
        val rawSsid = (capabilities?.transportInfo as? WifiInfo)?.ssid
        return OobeDeviceBasicsFormatter.formatWifiStatus(
            wifiConnected = wifiConnected,
            hasInternet = hasInternet,
            wifiSsid = rawSsid,
            cellularConnected = cellularConnected,
            ethernetConnected = ethernetConnected,
        )
    }

    private fun isPackageInstalled(packageName: String): Boolean = runCatching {
        appContext.packageManager.getPackageInfo(packageName, 0)
        true
    }.getOrDefault(false)
}

object AlphaOobePolicy {
    fun isDeviceAlreadyConfigured(
        signedIn: Boolean,
        hasByokKey: Boolean,
        hasInstalledLocalModel: Boolean,
        cachedConfiguredFlag: Boolean = false,
    ): Boolean = signedIn || hasByokKey || hasInstalledLocalModel || cachedConfiguredFlag

    fun shouldAutoLaunchFirstBoot(
        userUnlocked: Boolean,
        userSetupComplete: Boolean,
        oobeCompleted: Boolean,
        alreadyConfigured: Boolean,
    ): Boolean = userUnlocked && userSetupComplete && !oobeCompleted && !alreadyConfigured

    fun shouldAutoLaunchOnUpgrade(
        userUnlocked: Boolean,
        deviceProvisioned: Boolean,
        userSetupComplete: Boolean,
        oobeCompleted: Boolean,
        alreadyConfigured: Boolean,
        upgradePromptedV1: Boolean,
    ): Boolean = userUnlocked &&
        deviceProvisioned &&
        userSetupComplete &&
        !oobeCompleted &&
        !alreadyConfigured &&
        !upgradePromptedV1

    fun isUpgradeAction(action: String?): Boolean =
        action == Intent.ACTION_MY_PACKAGE_REPLACED

    fun isSupportedBootAction(action: String?): Boolean =
        action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
            action == Intent.ACTION_USER_UNLOCKED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED

    fun isCoreAccessibilityOverlayEnabled(enabledServices: String?): Boolean {
        if (enabledServices.isNullOrBlank()) return false
        return enabledServices
            .split(':')
            .map { it.trim() }
            .any { entry ->
                entry.startsWith("${AlphaOobeContract.CORE_PACKAGE}/", ignoreCase = true) &&
                    entry.contains("AlphaAccessibilityService", ignoreCase = true)
            }
    }
}

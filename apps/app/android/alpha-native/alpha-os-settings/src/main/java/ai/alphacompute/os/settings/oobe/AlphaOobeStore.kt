package ai.alphacompute.os.settings.oobe

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.UserManager
import android.provider.Settings
import androidx.core.content.ContextCompat

object AlphaOobeContract {
    const val ACTION_WELCOME_SETUP = "ai.alphacompute.os.settings.ACTION_WELCOME_SETUP"
    const val EXTRA_AUTO_LAUNCH = "ai.alphacompute.os.settings.EXTRA_AUTO_LAUNCH"
    const val SETTINGS_PACKAGE = "ai.alphacompute.os.settings"
    const val CORE_PACKAGE = "ai.alphacompute.alphaphone"
    const val PREFS_NAME = "alpha_oobe_prefs"
    const val KEY_OOBE_COMPLETED = "alpha_oobe_completed"
    const val KEY_OOBE_COMPLETED_AT_MS = "alpha_oobe_completed_at_ms"
    const val KEY_DEVICE_CONFIGURED = "alpha_device_configured"
    const val KEY_PREFERRED_ENGINE = "alpha_oobe_preferred_engine"
    const val PROVIDER_AUTHORITY = "ai.alphacompute.os.settings.oobe"
    const val PATH_STATUS = "/status"
    const val STATUS_URI = "content://ai.alphacompute.os.settings.oobe/status"
    const val COLUMN_OOBE_COMPLETED = "oobe_completed"
    const val COLUMN_CONFIGURED = "configured"
    const val MIME_TYPE_STATUS = "vnd.android.cursor.item/vnd.ai.alphacompute.os.settings.oobe"
}

interface OobePreferences {
    fun isOobeCompleted(): Boolean
    fun setOobeCompleted(completed: Boolean, completedAtMs: Long, preferredEngineId: String? = null)
    fun isDeviceConfiguredFlag(): Boolean
    fun setDeviceConfiguredFlag(configured: Boolean)
    fun preferredEngineId(): String?
}

class AndroidOobePreferences(context: Context) : OobePreferences {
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
    }

    override fun isDeviceConfiguredFlag(): Boolean =
        prefs.getBoolean(AlphaOobeContract.KEY_DEVICE_CONFIGURED, false)

    override fun setDeviceConfiguredFlag(configured: Boolean) {
        prefs.edit().putBoolean(AlphaOobeContract.KEY_DEVICE_CONFIGURED, configured).apply()
    }

    override fun preferredEngineId(): String? =
        prefs.getString(AlphaOobeContract.KEY_PREFERRED_ENGINE, null)
}

interface OobeSystemAdapter {
    fun isUserUnlocked(): Boolean
    fun isUserSetupComplete(): Boolean
    fun disableFirstBootReceiver(): Boolean
    fun hasRecordAudioPermission(): Boolean
    fun canDrawOverlays(): Boolean
    fun openOverlayPermissionSettings(): Boolean
    fun launchHome(): Boolean
}

class AndroidOobeSystemAdapter(context: Context) : OobeSystemAdapter {
    private val appContext = context.applicationContext

    override fun isUserUnlocked(): Boolean {
        val userManager = appContext.getSystemService(UserManager::class.java)
        return userManager?.isUserUnlocked ?: true
    }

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

    override fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    override fun canDrawOverlays(): Boolean = runCatching {
        Settings.canDrawOverlays(appContext)
    }.getOrDefault(false)

    override fun openOverlayPermissionSettings(): Boolean {
        val targetPackage = if (isPackageInstalled(AlphaOobeContract.CORE_PACKAGE)) {
            AlphaOobeContract.CORE_PACKAGE
        } else {
            appContext.packageName
        }
        val specific = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$targetPackage"),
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

    fun isSupportedBootAction(action: String?): Boolean =
        action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_LOCKED_BOOT_COMPLETED
}

package ai.alphacompute.os.settings

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.nativeui.theme.AlphaThemeContract
import android.content.ContentProvider
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Process
import android.os.UserManager

internal enum class SettingsProviderReader {
    SETTINGS, CORE, ASSISTANT, OVERLAY, THEME_CLIENT, PROVISION;

    companion object {
        const val PROVISION_PACKAGE = "com.android.provision"

        fun resolve(
            sameUser: Boolean,
            callerUid: Int,
            packageName: String,
            packageUid: Int,
            suiteSigned: Boolean,
            solePackage: Boolean,
            systemUser: Boolean,
            preinstalled: Boolean,
            platformSigned: Boolean,
        ): SettingsProviderReader? {
            if (!sameUser || callerUid != packageUid) return null
            if (packageName == PROVISION_PACKAGE) {
                return PROVISION.takeIf { systemUser && preinstalled && platformSigned }
            }
            if (!suiteSigned || !solePackage) return null
            return when (packageName) {
                AlphaThemeContract.SETTINGS_PACKAGE -> SETTINGS
                AlphaIpcContract.CORE_PACKAGE -> CORE
                "ai.alphacompute.native.assistant" -> ASSISTANT
                "ai.alphacompute.os.overlay" -> OVERLAY
                else -> THEME_CLIENT
            }
        }
    }
}

internal fun ContentProvider.settingsReader(context: Context): SettingsProviderReader? = runCatching {
    val callerUid = Binder.getCallingUid()
    if (callerUid == Process.myUid()) return SettingsProviderReader.SETTINGS
    val name = callingPackage ?: return null
    val packages = context.packageManager
    val app = packages.getApplicationInfo(name, 0)
    val provision = name == SettingsProviderReader.PROVISION_PACKAGE
    SettingsProviderReader.resolve(
        sameUser = Binder.getCallingUserHandle() == Process.myUserHandle(),
        callerUid = callerUid,
        packageName = name,
        packageUid = app.uid,
        suiteSigned = !provision &&
            packages.checkSignatures(Process.myUid(), callerUid) == PackageManager.SIGNATURE_MATCH,
        solePackage = !provision && packages.getPackagesForUid(callerUid)?.singleOrNull() == name,
        systemUser = provision && context.getSystemService(UserManager::class.java)?.isSystemUser == true,
        preinstalled = app.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0,
        platformSigned = provision && packages.checkSignatures("android", name) == PackageManager.SIGNATURE_MATCH,
    )
}.getOrNull()

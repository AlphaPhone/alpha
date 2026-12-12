package ai.alphacompute.nativeapp.common.ipc

import ai.alphacompute.nativeui.theme.AlphaThemeContract
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.core.net.toUri

/** A read-only decision for each distinct package in the current digest, in request order. */
object NotificationDigestPolicy {
    const val METHOD = "notification_digest_policy"
    const val PACKAGES = "packages"
    const val ALLOWED = "allowed"
    val uri: Uri get() = "content://${AlphaThemeContract.AUTHORITY}/$METHOD".toUri()

    private val packageName = Regex("[a-zA-Z][a-zA-Z0-9_]*(?:[.][a-zA-Z][a-zA-Z0-9_]*)*")

    fun valid(packages: List<String>): Boolean = packages.size in 1..256 &&
        packages.all { it.length <= 255 && packageName.matches(it) } && packages.distinct().size == packages.size

    fun read(context: Context, packages: List<String>): BooleanArray? = runCatching {
        if (!valid(packages)) return null
        val manager = context.packageManager
        val provider = manager.resolveContentProvider(AlphaThemeContract.AUTHORITY, 0)
        if (provider?.packageName != AlphaThemeContract.SETTINGS_PACKAGE ||
            manager.checkSignatures(context.packageName, provider.packageName) != PackageManager.SIGNATURE_MATCH
        ) return null
        val request = Bundle().apply { putStringArray(PACKAGES, packages.toTypedArray()) }
        context.contentResolver.call(uri, METHOD, null, request)?.getBooleanArray(ALLOWED)
            ?.takeIf { it.size == packages.size }
    }.getOrNull()
}

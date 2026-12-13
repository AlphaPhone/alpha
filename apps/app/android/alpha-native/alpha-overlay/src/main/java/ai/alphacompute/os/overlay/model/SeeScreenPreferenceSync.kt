package ai.alphacompute.os.overlay.model

import ai.alphacompute.nativeui.theme.AlphaThemeContract
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.net.toUri
import java.util.Locale

/**
 * Live read-only synchronization for the Alpha OS Settings "See screen" privacy toggle exposed
 * via `content://ai.alphacompute.os.settings.theme/active` (`see_screen_enabled`, unavailable means withheld).
 */
object SeeScreenPreferenceSync {
    const val URI_STRING: String = AlphaThemeContract.ACTIVE_THEME_URI_STRING
    const val COLUMN_SEE_SCREEN_ENABLED: String = "see_screen_enabled"
    const val DEFAULT_ENABLED: Boolean = false

    val CONTENT_URI: Uri?
        get() = runCatching { URI_STRING.toUri() }.getOrNull()

    fun parseSeeScreenEnabled(
        rawValue: Any?,
        fallback: Boolean = DEFAULT_ENABLED,
    ): Boolean = when (rawValue) {
        null -> fallback
        is Boolean -> rawValue
        is Number -> rawValue.toDouble() == 1.0
        is String -> when (rawValue.trim().lowercase(Locale.ROOT)) {
            "0", "false", "off", "no" -> false
            "1", "true", "on", "yes" -> true
            else -> fallback
        }
        else -> fallback
    }

    fun readSeeScreenEnabled(
        context: Context,
        fallback: Boolean = DEFAULT_ENABLED,
    ): Boolean {
        val uri = CONTENT_URI ?: return fallback
        val resolver = context.applicationContext?.contentResolver ?: context.contentResolver
        return runCatching {
            val packages = context.packageManager
            val provider = packages.resolveContentProvider(AlphaThemeContract.AUTHORITY, 0)
            if (provider?.packageName != AlphaThemeContract.SETTINGS_PACKAGE ||
                packages.checkSignatures(context.packageName, provider.packageName) != PackageManager.SIGNATURE_MATCH
            ) return false
            resolver.query(
                uri,
                null,
                null,
                null,
                null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use fallback
                val colIdx = cursor.getColumnIndex(COLUMN_SEE_SCREEN_ENABLED)
                if (colIdx < 0 || cursor.isNull(colIdx)) return@use fallback
                val rawString = runCatching { cursor.getString(colIdx) }.getOrNull()
                if (rawString != null) {
                    parseSeeScreenEnabled(rawString, fallback)
                } else {
                    val rawInt = runCatching { cursor.getLong(colIdx) }.getOrNull()
                    parseSeeScreenEnabled(rawInt, fallback)
                }
            } ?: fallback
        }.getOrDefault(fallback)
    }

    fun registerObserver(
        context: Context,
        onChanged: (Boolean) -> Unit,
    ): ContentObserver? {
        val uri = CONTENT_URI ?: return null
        val appContext = context.applicationContext ?: context
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                onChanged(readSeeScreenEnabled(appContext))
            }

            override fun onChange(selfChange: Boolean, uri: Uri?) {
                onChanged(readSeeScreenEnabled(appContext))
            }
        }
        val registered = runCatching {
            appContext.contentResolver.registerContentObserver(uri, false, observer)
            true
        }.getOrDefault(false)
        return if (registered) observer else null
    }

    fun unregisterObserver(context: Context, observer: ContentObserver?) {
        if (observer == null) return
        val appContext = context.applicationContext ?: context
        runCatching {
            appContext.contentResolver.unregisterContentObserver(observer)
        }
    }
}

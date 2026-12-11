package ai.alphacompute.nativeui.theme

import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/**
 * Shared read-only ContentProvider contract exposing the active [AlphaThemeMode]
 * persisted by `ai.alphacompute.os.settings` to all standalone native Alpha APKs.
 */
object AlphaThemeContract {
    const val SETTINGS_PACKAGE: String = "ai.alphacompute.os.settings"
    const val AUTHORITY: String = "ai.alphacompute.os.settings.theme"
    const val PATH_ACTIVE: String = "active"
    const val COLUMN_THEME_MODE: String = "active_theme_mode"
    const val MIME_TYPE_ACTIVE_THEME: String =
        "vnd.android.cursor.item/vnd.ai.alphacompute.os.settings.theme"
    const val ACTIVE_THEME_URI_STRING: String = "content://$AUTHORITY/$PATH_ACTIVE"

    val ACTIVE_THEME_URI: Uri?
        get() = runCatching { ACTIVE_THEME_URI_STRING.toUri() }.getOrNull()

    fun matchesActiveThemePath(rawPath: String?): Boolean {
        val normalized = rawPath?.trim()?.trim('/') ?: return false
        return normalized == PATH_ACTIVE
    }

    internal fun acceptsProvider(providerPackage: String?, signature: Int): Boolean =
        providerPackage == SETTINGS_PACKAGE && signature == PackageManager.SIGNATURE_MATCH

    fun parseThemeMode(
        rawId: String?,
        fallback: AlphaThemeMode = AlphaThemeMode.Default,
    ): AlphaThemeMode = AlphaThemeMode.fromId(rawId) ?: fallback
}

/**
 * Cross-APK theme synchronization helper reading and notifying the active [AlphaThemeMode]
 * stored by `alpha-os-settings`, with safe fallback to [AlphaThemeMode.MaterialYou].
 */
object AlphaThemeSync {
    fun interface ThemeModeReader {
        fun readThemeModeId(): String?
    }

    fun readActiveThemeMode(
        reader: ThemeModeReader,
        fallback: AlphaThemeMode = AlphaThemeMode.Default,
    ): AlphaThemeMode {
        val rawId = runCatching { reader.readThemeModeId() }.getOrNull()
        return AlphaThemeContract.parseThemeMode(rawId, fallback)
    }

    fun readActiveThemeMode(
        context: Context,
        fallback: AlphaThemeMode = AlphaThemeMode.Default,
    ): AlphaThemeMode = readActiveThemeMode(
        reader = ThemeModeReader { queryThemeModeId(context) },
        fallback = fallback,
    )

    fun notifyThemeChanged(context: Context) {
        runCatching {
            val uri = AlphaThemeContract.ACTIVE_THEME_URI ?: return
            val resolver = context.applicationContext?.contentResolver ?: context.contentResolver
            resolver.notifyChange(uri, null)
        }
    }

    private fun queryThemeModeId(context: Context): String? {
        val uri = AlphaThemeContract.ACTIVE_THEME_URI ?: return null
        val packages = context.packageManager
        val provider = packages.resolveContentProvider(AlphaThemeContract.AUTHORITY, 0) ?: return null
        if (!AlphaThemeContract.acceptsProvider(provider.packageName, packages.checkSignatures(context.packageName, provider.packageName))) {
            return null
        }
        val resolver = context.applicationContext?.contentResolver ?: context.contentResolver
        return resolver.query(
            uri,
            arrayOf(AlphaThemeContract.COLUMN_THEME_MODE),
            null,
            null,
            null,
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val colIdx = cursor.getColumnIndex(AlphaThemeContract.COLUMN_THEME_MODE)
                .takeIf { it >= 0 } ?: return@use null
            cursor.getString(colIdx)
        }
    }
}

@Composable
fun rememberAlphaThemeMode(
    fallback: AlphaThemeMode = AlphaThemeMode.Default,
): AlphaThemeMode {
    if (LocalInspectionMode.current) return fallback

    val context = LocalContext.current.applicationContext
    val modes = remember(context, fallback) {
        callbackFlow<Unit> {
            val observer = object : ContentObserver(null) {
                override fun onChange(selfChange: Boolean) {
                    trySend(Unit)
                }
            }
            val uri = AlphaThemeContract.ACTIVE_THEME_URI
            val registered = uri != null && runCatching {
                context.contentResolver.registerContentObserver(uri, false, observer)
            }.isSuccess
            trySend(Unit)
            awaitClose {
                if (registered) runCatching { context.contentResolver.unregisterContentObserver(observer) }
            }
        }.conflate().map { AlphaThemeSync.readActiveThemeMode(context, fallback) }.flowOn(Dispatchers.IO)
    }
    return modes.collectAsStateWithLifecycle(initialValue = fallback).value
}

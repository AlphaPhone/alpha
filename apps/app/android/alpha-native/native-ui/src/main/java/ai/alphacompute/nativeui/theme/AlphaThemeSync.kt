package ai.alphacompute.nativeui.theme

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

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
        get() = runCatching { Uri.parse(ACTIVE_THEME_URI_STRING) }.getOrNull()

    fun matchesActiveThemePath(rawPath: String?): Boolean {
        val normalized = rawPath?.trim()?.trim('/') ?: return false
        return normalized == PATH_ACTIVE
    }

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
                .takeIf { it >= 0 } ?: 0
            cursor.getString(colIdx)
        }
    }
}

/**
 * Observes the active [AlphaThemeMode] exposed by `alpha-os-settings` via ContentObserver
 * and lifecycle resume refreshes, falling back to [fallback] when unset or unavailable.
 */
@Composable
fun rememberAlphaThemeMode(
    fallback: AlphaThemeMode = AlphaThemeMode.Default,
): AlphaThemeMode {
    if (LocalInspectionMode.current) return fallback

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var themeMode by remember(context, fallback) {
        mutableStateOf(AlphaThemeSync.readActiveThemeMode(context, fallback))
    }

    DisposableEffect(context, lifecycleOwner, fallback) {
        val appContext = context.applicationContext ?: context
        val mainHandler = Handler(Looper.getMainLooper())
        var disposed = false
        val refresh = {
            if (!disposed) {
                themeMode = AlphaThemeSync.readActiveThemeMode(appContext, fallback)
            }
        }
        val observer = object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean) {
                refresh()
            }

            override fun onChange(selfChange: Boolean, uri: Uri?) {
                refresh()
            }
        }
        var observerRegistered = false
        val uri = AlphaThemeContract.ACTIVE_THEME_URI
        if (uri != null) {
            observerRegistered = runCatching {
                appContext.contentResolver.registerContentObserver(uri, false, observer)
                true
            }.getOrDefault(false)
        }
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refresh()
            }
        }
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)
        refresh()

        onDispose {
            disposed = true
            mainHandler.removeCallbacksAndMessages(null)
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
            if (observerRegistered) {
                runCatching {
                    appContext.contentResolver.unregisterContentObserver(observer)
                }
            }
        }
    }

    return themeMode
}

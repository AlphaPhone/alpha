package ai.alphacompute.os.settings

import ai.alphacompute.nativeipc.AndroidSettingsPreferenceStore
import ai.alphacompute.nativeipc.SettingsPreferenceStore
import ai.alphacompute.nativeui.theme.AlphaThemeContract
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri

/**
 * Read-only ContentProvider exposing the active [AlphaThemeMode] and shared overlay
 * preferences (such as `see_screen_enabled` and `ask_before_acting_enabled`) directly
 * from `alpha_os_settings_prefs` so standalone native Alpha APKs and Core overlay
 * services stay synchronized with Alpha OS Settings without duplicating preference storage.
 */
class AlphaThemeProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        if (!matchesSupportedPath(uri.path)) return null
        val ctx = context ?: return null
        val prefs = runCatching { AndroidSettingsPreferenceStore(ctx) }.getOrNull()
        val mode = if (prefs != null) {
            runCatching { resolvePersistedThemeMode(prefs) }.getOrDefault(AlphaThemeMode.Default)
        } else {
            AlphaThemeMode.Default
        }
        val seeScreenEnabled = if (prefs != null) {
            runCatching { resolvePersistedSeeScreenEnabled(prefs) }.getOrDefault(DEFAULT_SEE_SCREEN_ENABLED)
        } else {
            DEFAULT_SEE_SCREEN_ENABLED
        }
        val askBeforeActingEnabled = if (prefs != null) {
            runCatching { resolvePersistedAskBeforeActingEnabled(prefs) }
                .getOrDefault(DEFAULT_ASK_BEFORE_ACTING_ENABLED)
        } else {
            DEFAULT_ASK_BEFORE_ACTING_ENABLED
        }

        val columns = resolveProjection(projection)
        val row = buildRowValues(columns, mode, seeScreenEnabled, askBeforeActingEnabled)
        return MatrixCursor(columns, 1).apply {
            addRow(row)
            val notifyUri = if (AlphaThemeContract.matchesActiveThemePath(uri.path)) {
                AlphaThemeContract.ACTIVE_THEME_URI
            } else {
                CURRENT_URI ?: AlphaThemeContract.ACTIVE_THEME_URI
            }
            if (notifyUri != null) {
                setNotificationUri(ctx.contentResolver, notifyUri)
            }
        }
    }

    override fun getType(uri: Uri): String? =
        if (matchesSupportedPath(uri.path)) {
            AlphaThemeContract.MIME_TYPE_ACTIVE_THEME
        } else {
            null
        }

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        throw UnsupportedOperationException("AlphaThemeProvider is read-only")
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        throw UnsupportedOperationException("AlphaThemeProvider is read-only")
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        throw UnsupportedOperationException("AlphaThemeProvider is read-only")
    }

    companion object {
        const val PATH_CURRENT: String = "current"
        const val CURRENT_URI_STRING: String =
            "content://${AlphaThemeContract.AUTHORITY}/$PATH_CURRENT"
        const val COLUMN_SEE_SCREEN_ENABLED: String = "see_screen_enabled"
        const val PREF_KEY_SEE_SCREEN_ENABLED: String = "see_screen_enabled"
        const val DEFAULT_SEE_SCREEN_ENABLED: Boolean = true
        const val COLUMN_ASK_BEFORE_ACTING_ENABLED: String = "ask_before_acting_enabled"
        const val PREF_KEY_ASK_BEFORE_ACTING_ENABLED: String = "ask_before_acting_enabled"
        const val DEFAULT_ASK_BEFORE_ACTING_ENABLED: Boolean = true

        val CURRENT_URI: Uri?
            get() = runCatching { Uri.parse(CURRENT_URI_STRING) }.getOrNull()

        fun matchesSupportedPath(rawPath: String?): Boolean {
            if (AlphaThemeContract.matchesActiveThemePath(rawPath)) return true
            val normalized = rawPath?.trim()?.trim('/') ?: return false
            return normalized == PATH_CURRENT
        }

        fun resolvePersistedThemeMode(prefs: SettingsPreferenceStore): AlphaThemeMode {
            val rawId = prefs.getString(SettingsPreferenceStore.KEY_THEME_MODE, AlphaThemeMode.Default.id)
            return AlphaThemeContract.parseThemeMode(rawId, AlphaThemeMode.Default)
        }

        fun resolvePersistedSeeScreenEnabled(prefs: SettingsPreferenceStore): Boolean =
            prefs.getBoolean(PREF_KEY_SEE_SCREEN_ENABLED, DEFAULT_SEE_SCREEN_ENABLED)

        fun persistSeeScreenEnabled(
            prefs: SettingsPreferenceStore,
            enabled: Boolean,
            onChanged: () -> Unit = {},
        ): Boolean {
            prefs.putBoolean(PREF_KEY_SEE_SCREEN_ENABLED, enabled)
            onChanged()
            return enabled
        }

        fun seeScreenColumnValue(enabled: Boolean): Int = if (enabled) 1 else 0

        fun resolvePersistedAskBeforeActingEnabled(prefs: SettingsPreferenceStore): Boolean =
            prefs.getBoolean(PREF_KEY_ASK_BEFORE_ACTING_ENABLED, DEFAULT_ASK_BEFORE_ACTING_ENABLED)

        fun persistAskBeforeActingEnabled(
            prefs: SettingsPreferenceStore,
            enabled: Boolean,
            onChanged: () -> Unit = {},
        ): Boolean {
            prefs.putBoolean(PREF_KEY_ASK_BEFORE_ACTING_ENABLED, enabled)
            onChanged()
            return enabled
        }

        fun askBeforeActingColumnValue(enabled: Boolean): Int = if (enabled) 1 else 0

        fun notifySettingsChanged(context: Context) {
            val resolver = context.applicationContext?.contentResolver ?: context.contentResolver
            AlphaThemeContract.ACTIVE_THEME_URI?.let { uri ->
                runCatching { resolver.notifyChange(uri, null) }
            }
            CURRENT_URI?.let { uri ->
                runCatching { resolver.notifyChange(uri, null) }
            }
        }

        fun resolveProjection(projection: Array<out String>?): Array<String> =
            if (projection.isNullOrEmpty()) {
                arrayOf(
                    AlphaThemeContract.COLUMN_THEME_MODE,
                    COLUMN_SEE_SCREEN_ENABLED,
                    COLUMN_ASK_BEFORE_ACTING_ENABLED,
                )
            } else {
                Array(projection.size) { index -> projection[index] }
            }

        fun buildRowValues(
            columns: Array<String>,
            mode: AlphaThemeMode,
            seeScreenEnabled: Boolean = DEFAULT_SEE_SCREEN_ENABLED,
            askBeforeActingEnabled: Boolean = DEFAULT_ASK_BEFORE_ACTING_ENABLED,
        ): Array<Any?> =
            Array(columns.size) { index ->
                when (columns[index]) {
                    AlphaThemeContract.COLUMN_THEME_MODE -> mode.id
                    COLUMN_SEE_SCREEN_ENABLED -> seeScreenColumnValue(seeScreenEnabled)
                    COLUMN_ASK_BEFORE_ACTING_ENABLED -> askBeforeActingColumnValue(askBeforeActingEnabled)
                    else -> null
                }
            }
    }
}

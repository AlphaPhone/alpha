package ai.alphacompute.os.settings

import ai.alphacompute.nativeipc.AndroidSettingsPreferenceStore
import ai.alphacompute.nativeipc.SettingsPreferenceStore
import ai.alphacompute.nativeui.theme.AlphaThemeContract
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri

/**
 * Read-only ContentProvider exposing the active [AlphaThemeMode] directly from
 * `alpha_os_settings_prefs` so standalone native Alpha APKs stay synchronized with
 * Alpha OS Settings without duplicating theme storage.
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
        if (!AlphaThemeContract.matchesActiveThemePath(uri.path)) return null
        val ctx = context ?: return null
        val mode = runCatching {
            resolvePersistedThemeMode(AndroidSettingsPreferenceStore(ctx))
        }.getOrDefault(AlphaThemeMode.Default)

        val columns = resolveProjection(projection)
        val row = buildRowValues(columns, mode)
        return MatrixCursor(columns, 1).apply {
            addRow(row)
            val notifyUri = AlphaThemeContract.ACTIVE_THEME_URI
            if (notifyUri != null) {
                setNotificationUri(ctx.contentResolver, notifyUri)
            }
        }
    }

    override fun getType(uri: Uri): String? =
        if (AlphaThemeContract.matchesActiveThemePath(uri.path)) {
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
        fun resolvePersistedThemeMode(prefs: SettingsPreferenceStore): AlphaThemeMode {
            val rawId = prefs.getString(SettingsPreferenceStore.KEY_THEME_MODE, AlphaThemeMode.Default.id)
            return AlphaThemeContract.parseThemeMode(rawId, AlphaThemeMode.Default)
        }

        fun resolveProjection(projection: Array<out String>?): Array<String> =
            if (projection.isNullOrEmpty()) {
                arrayOf(AlphaThemeContract.COLUMN_THEME_MODE)
            } else {
                Array(projection.size) { index -> projection[index] }
            }

        fun buildRowValues(columns: Array<String>, mode: AlphaThemeMode): Array<Any?> =
            Array(columns.size) { index ->
                if (columns[index] == AlphaThemeContract.COLUMN_THEME_MODE) mode.id else null
            }
    }
}

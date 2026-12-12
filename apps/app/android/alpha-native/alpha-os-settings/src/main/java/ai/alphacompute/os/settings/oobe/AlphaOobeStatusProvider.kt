package ai.alphacompute.os.settings.oobe

import ai.alphacompute.os.settings.SettingsProviderReader
import ai.alphacompute.os.settings.byok.AlphaByokKeyStore
import ai.alphacompute.os.settings.settingsReader
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri

class AlphaOobeStatusProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        if (!matchesStatusPath(uri.path)) return null
        val ctx = context ?: return null
        val reader = settingsReader(ctx) ?: return null
        val columns = readableProjection(reader, projection) ?: return null
        val systemAdapter = AndroidOobeSystemAdapter(ctx)
        if (!systemAdapter.isUserUnlocked()) {
            return buildStatusCursor(columns = columns, oobeCompleted = true, configured = true)
        }
        val prefs = AndroidOobePreferences(ctx)
        val oobeCompleted = prefs.isOobeCompleted()
        val configured = AlphaOobeContract.COLUMN_CONFIGURED in columns &&
            (oobeCompleted || prefs.isDeviceConfiguredFlag() || AlphaByokKeyStore.hasConfiguredKeysFile(ctx))
        return buildStatusCursor(columns = columns, oobeCompleted = oobeCompleted, configured = configured)
    }

    override fun getType(uri: Uri): String? =
        if (matchesStatusPath(uri.path)) AlphaOobeContract.MIME_TYPE_STATUS else null

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        throw UnsupportedOperationException("AlphaOobeStatusProvider is read-only")
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        throw UnsupportedOperationException("AlphaOobeStatusProvider is read-only")
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        throw UnsupportedOperationException("AlphaOobeStatusProvider is read-only")
    }

    companion object {
        fun matchesStatusPath(path: String?): Boolean =
            path == AlphaOobeContract.PATH_STATUS || path == "status"

        internal fun readableProjection(
            reader: SettingsProviderReader,
            projection: Array<out String>?,
        ): Array<String>? = when (reader) {
            SettingsProviderReader.THEME_CLIENT, SettingsProviderReader.OVERLAY -> null
            SettingsProviderReader.PROVISION -> {
                val completed = AlphaOobeContract.COLUMN_OOBE_COMPLETED
                if (projection.isNullOrEmpty()) arrayOf(completed)
                else resolveProjection(projection).takeIf { columns -> columns.all { it == completed } }
            }
            SettingsProviderReader.CORE, SettingsProviderReader.SETTINGS, SettingsProviderReader.ASSISTANT ->
                resolveProjection(projection)
        }

        fun resolveProjection(projection: Array<out String>?): Array<String> =
            if (projection.isNullOrEmpty()) {
                arrayOf(
                    AlphaOobeContract.COLUMN_OOBE_COMPLETED,
                    AlphaOobeContract.COLUMN_CONFIGURED,
                )
            } else {
                Array(projection.size) { index -> projection[index] }
            }

        private fun buildStatusCursor(
            columns: Array<String>,
            oobeCompleted: Boolean,
            configured: Boolean,
        ): Cursor =
            MatrixCursor(columns, 1).apply {
                val row = Array<Any?>(columns.size) { index ->
                    when (columns[index]) {
                        AlphaOobeContract.COLUMN_OOBE_COMPLETED -> if (oobeCompleted) 1 else 0
                        AlphaOobeContract.COLUMN_CONFIGURED -> if (configured) 1 else 0
                        else -> null
                    }
                }
                addRow(row)
            }
    }
}

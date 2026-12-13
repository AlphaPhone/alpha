package ai.alphacompute.os.settings

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.ipc.IAlphaAppearanceClaim
import ai.alphacompute.nativeipc.AlphaThemeOverlayController
import ai.alphacompute.nativeipc.applyReviewedAppearance
import ai.alphacompute.nativeipc.canApplyReviewedAppearance
import android.os.Binder
import ai.alphacompute.nativeapp.common.ipc.NotificationDigestPolicy
import ai.alphacompute.nativeipc.AndroidSettingsPreferenceStore
import ai.alphacompute.nativeipc.NotificationPolicyEngine
import ai.alphacompute.nativeipc.SettingsPreferenceStore
import ai.alphacompute.nativeui.theme.AlphaThemeContract
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.UserManager
import androidx.core.net.toUri

/**
 * Read-only queries expose the active [AlphaThemeMode] and shared overlay
 * preferences (such as `see_screen_enabled`) directly from `alpha_os_settings_prefs`
 * so standalone native Alpha APKs and Core overlay services stay synchronized with
 * Alpha OS Settings without duplicating preference storage.
 */
class AlphaThemeProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method == AlphaIpcContract.APPEARANCE_APPLY) return applyReviewedTheme(arg, extras)
        if (method != NotificationDigestPolicy.METHOD || arg != null) return null
        val ctx = context ?: return null
        val reader = settingsReader(ctx) ?: return null
        if (reader != SettingsProviderReader.OVERLAY) return null
        return runCatching {
            if (ctx.getSystemService(UserManager::class.java)?.isUserUnlocked != true) return null
            val packages = extras?.getStringArray(NotificationDigestPolicy.PACKAGES)?.asList() ?: return null
            val decision = digestDecisions(reader, packages, AndroidSettingsPreferenceStore(ctx)) ?: return null
            Bundle().apply {
                putBooleanArray(NotificationDigestPolicy.ALLOWED, decision.allowed)
                putBoolean(NotificationDigestPolicy.SMART_BUNDLES, decision.smartBundles)
            }
        }.getOrNull()
    }

    @Synchronized
    private fun applyReviewedTheme(arg: String?, extras: Bundle?): Bundle? {
        val ctx = context ?: return null
        val reader = settingsReader(ctx) ?: return null
        val mode = requestedMode(reader, arg) ?: return null
        val packages = ctx.packageManager.getPackagesForUid(Binder.getCallingUid()) ?: return null
        if (packages.singleOrNull() != AlphaIpcContract.CORE_PACKAGE || extras?.size() != 1) return null
        return runCatching {
            val claim = IAlphaAppearanceClaim.Stub.asInterface(extras.getBinder(AlphaIpcContract.APPEARANCE_CLAIM))
                ?: return null
            val identity = Binder.clearCallingIdentity()
            try {
                val prefs = AndroidSettingsPreferenceStore(ctx)
                val controller = AlphaThemeOverlayController.createAndroid(ctx, prefs)
                val observed = applyReviewedThemeMode(
                    mode = mode,
                    controller = controller,
                    prefs = prefs,
                    isInteractiveAndUnlocked = { AlphaIpcContract.isInteractiveAndUnlocked(ctx) },
                    claim = { claim.claim(arg) },
                ) ?: return null
                Bundle().apply { putString(AlphaIpcContract.APPEARANCE_CONFIRMED, observed.id) }
            } finally {
                Binder.restoreCallingIdentity(identity)
            }
        }.getOrNull()
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        if (!matchesSupportedPath(uri.path)) return null
        val ctx = context ?: return null
        val reader = settingsReader(ctx) ?: return null
        val columns = readableProjection(reader, projection) ?: return null
        val prefs = runCatching { AndroidSettingsPreferenceStore(ctx) }.getOrNull()
        val mode = if (prefs != null) {
            runCatching { resolvePersistedThemeMode(prefs) }.getOrDefault(AlphaThemeMode.Default)
        } else {
            AlphaThemeMode.Default
        }
        val seeScreenEnabled = COLUMN_SEE_SCREEN_ENABLED in columns && resolvePersistedSeeScreenEnabled(prefs)
        val row = buildRowValues(columns, mode, seeScreenEnabled)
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
        internal fun requestedMode(reader: SettingsProviderReader, value: String?): AlphaThemeMode? {
            if (reader != SettingsProviderReader.CORE) return null
            return when (value) {
                "light" -> AlphaThemeMode.CrispLight
                "dark" -> AlphaThemeMode.InkDark
                "system" -> AlphaThemeMode.MaterialYou
                else -> null
            }
        }

        internal fun applyReviewedThemeMode(
            mode: AlphaThemeMode,
            controller: AlphaThemeOverlayController,
            prefs: SettingsPreferenceStore,
            isInteractiveAndUnlocked: () -> Boolean,
            claim: () -> Boolean,
        ): AlphaThemeMode? {
            if (!isInteractiveAndUnlocked()) return null
            if (!controller.canApplyReviewedAppearance(mode)) return null
            if (!claim() || !isInteractiveAndUnlocked()) return null
            if (!controller.applyReviewedAppearance(mode)) return null
            val observed = resolvePersistedThemeMode(prefs)
            return observed.takeIf { it == mode }
        }

        const val PATH_CURRENT: String = "current"
        const val CURRENT_URI_STRING: String =
            "content://${AlphaThemeContract.AUTHORITY}/$PATH_CURRENT"
        const val COLUMN_SEE_SCREEN_ENABLED: String = "see_screen_enabled"
        const val PREF_KEY_SEE_SCREEN_ENABLED: String = "see_screen_enabled"
        const val DEFAULT_SEE_SCREEN_ENABLED: Boolean = true

        val CURRENT_URI: Uri?
            get() = runCatching { CURRENT_URI_STRING.toUri() }.getOrNull()

        fun matchesSupportedPath(rawPath: String?): Boolean {
            if (AlphaThemeContract.matchesActiveThemePath(rawPath)) return true
            val normalized = rawPath?.trim()?.trim('/') ?: return false
            return normalized == PATH_CURRENT
        }

        fun resolvePersistedThemeMode(prefs: SettingsPreferenceStore): AlphaThemeMode {
            val rawId = prefs.getString(SettingsPreferenceStore.KEY_THEME_MODE, AlphaThemeMode.Default.id)
            return AlphaThemeContract.parseThemeMode(rawId, AlphaThemeMode.Default)
        }

        fun resolvePersistedSeeScreenEnabled(prefs: SettingsPreferenceStore?): Boolean =
            runCatching { prefs?.getBoolean(PREF_KEY_SEE_SCREEN_ENABLED, DEFAULT_SEE_SCREEN_ENABLED) == true }
                .getOrDefault(false)

        fun persistSeeScreenEnabled(
            prefs: SettingsPreferenceStore,
            enabled: Boolean,
            onChanged: () -> Unit = {},
        ): Boolean {
            runCatching { prefs.putBoolean(PREF_KEY_SEE_SCREEN_ENABLED, enabled) }
            val observed = resolvePersistedSeeScreenEnabled(prefs)
            onChanged()
            return observed
        }

        fun seeScreenColumnValue(enabled: Boolean): Int = if (enabled) 1 else 0

        fun notifySettingsChanged(context: Context) {
            val resolver = context.applicationContext?.contentResolver ?: context.contentResolver
            AlphaThemeContract.ACTIVE_THEME_URI?.let { uri ->
                runCatching { resolver.notifyChange(uri, null) }
            }
            CURRENT_URI?.let { uri ->
                runCatching { resolver.notifyChange(uri, null) }
            }
        }

        internal fun digestDecisions(
            reader: SettingsProviderReader,
            packages: List<String>,
            prefs: SettingsPreferenceStore,
        ): NotificationDigestPolicy.Decision? = runCatching {
            if (reader != SettingsProviderReader.OVERLAY || !NotificationDigestPolicy.valid(packages)) return null
            val saved = NotificationPolicyEngine.readDigest(prefs)
            val allowed = BooleanArray(packages.size) { saved.allows(packages[it]) }
            NotificationDigestPolicy.Decision(
                allowed, smartBundles = saved.smartBundles && allowed.any { it },
            )
        }.getOrNull()

        internal fun readableProjection(
            reader: SettingsProviderReader,
            projection: Array<out String>?,
        ): Array<String>? = when (reader) {
            SettingsProviderReader.PROVISION -> null
            SettingsProviderReader.THEME_CLIENT, SettingsProviderReader.ASSISTANT -> {
                val theme = AlphaThemeContract.COLUMN_THEME_MODE
                if (projection.isNullOrEmpty()) arrayOf(theme)
                else resolveProjection(projection).takeIf { columns -> columns.all { it == theme } }
            }
            SettingsProviderReader.CORE, SettingsProviderReader.SETTINGS, SettingsProviderReader.OVERLAY ->
                resolveProjection(projection)
        }

        fun resolveProjection(projection: Array<out String>?): Array<String> =
            if (projection.isNullOrEmpty()) {
                arrayOf(AlphaThemeContract.COLUMN_THEME_MODE, COLUMN_SEE_SCREEN_ENABLED)
            } else {
                Array(projection.size) { index -> projection[index] }
            }

        fun buildRowValues(
            columns: Array<String>,
            mode: AlphaThemeMode,
            seeScreenEnabled: Boolean = DEFAULT_SEE_SCREEN_ENABLED,
        ): Array<Any?> =
            Array(columns.size) { index ->
                when (columns[index]) {
                    AlphaThemeContract.COLUMN_THEME_MODE -> mode.id
                    COLUMN_SEE_SCREEN_ENABLED -> seeScreenColumnValue(seeScreenEnabled)
                    else -> null
                }
            }
    }
}

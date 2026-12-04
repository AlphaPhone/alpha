package ai.alphacompute.nativeipc

import android.content.Context

/**
 * Durable key-value store backing Alpha OS Settings preferences across process kills
 * (`am force-stop`), backed by Android `SharedPreferences("alpha_os_settings_prefs")` in
 * production and an in-memory map in JVM unit tests.
 */
interface SettingsPreferenceStore {
    fun getString(key: String, defaultValue: String): String
    fun putString(key: String, value: String)
    fun getBoolean(key: String, defaultValue: Boolean): Boolean
    fun putBoolean(key: String, value: Boolean)
    fun getStringSet(key: String, defaultValue: Set<String> = emptySet()): Set<String>
    fun putStringSet(key: String, values: Set<String>)

    companion object {
        const val PREFS_NAME = "alpha_os_settings_prefs"

        const val KEY_THEME_MODE = "active_theme_mode"
        const val KEY_NAV_MODE = "active_nav_mode"
        const val KEY_SHADE_SUMMARIES = "notif_shade_summaries_enabled"
        const val KEY_SMART_BUNDLES = "notif_smart_bundles_enabled"
        const val KEY_SUMMARY_MODE = "notif_summary_mode"
        const val KEY_OPTED_OUT_PACKAGES = "notif_opted_out_packages"
        const val KEY_EXECUTION_MODE = "phone_use_execution_mode"
    }
}

/**
 * Production Android `SharedPreferences` store using synchronous [android.content.SharedPreferences.Editor.commit]
 * on small preference mutations so state survives immediate `am force-stop` or reboot cleanly.
 */
class AndroidSettingsPreferenceStore(
    context: Context,
    prefsName: String = SettingsPreferenceStore.PREFS_NAME,
) : SettingsPreferenceStore {
    private val prefs = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    override fun getString(key: String, defaultValue: String): String =
        prefs.getString(key, defaultValue) ?: defaultValue

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).commit()
    }

    override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
        prefs.getBoolean(key, defaultValue)

    override fun putBoolean(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).commit()
    }

    override fun getStringSet(key: String, defaultValue: Set<String>): Set<String> =
        prefs.getStringSet(key, defaultValue)?.toSet() ?: defaultValue

    override fun putStringSet(key: String, values: Set<String>) {
        prefs.edit().putStringSet(key, values.toSet()).commit()
    }
}

/** Deterministic in-memory [SettingsPreferenceStore] for pure JVM unit tests. */
class InMemorySettingsPreferenceStore : SettingsPreferenceStore {
    private val strings = mutableMapOf<String, String>()
    private val booleans = mutableMapOf<String, Boolean>()
    private val stringSets = mutableMapOf<String, Set<String>>()

    override fun getString(key: String, defaultValue: String): String = strings[key] ?: defaultValue

    override fun putString(key: String, value: String) {
        strings[key] = value
    }

    override fun getBoolean(key: String, defaultValue: Boolean): Boolean = booleans[key] ?: defaultValue

    override fun putBoolean(key: String, value: Boolean) {
        booleans[key] = value
    }

    override fun getStringSet(key: String, defaultValue: Set<String>): Set<String> =
        stringSets[key]?.toSet() ?: defaultValue

    override fun putStringSet(key: String, values: Set<String>) {
        stringSets[key] = values.toSet()
    }
}

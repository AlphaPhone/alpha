package ai.alphacompute.nativeipc

import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.AlphaThemeRegistry
import android.content.Context
import android.os.Process
import android.os.UserHandle

/**
 * Pure Kotlin full-OS theme & navigation RRO controller matching `AlphaThemeBridge` and
 * `AlphaThemeCatalog` without any Capacitor dependency.
 */
class AlphaThemeOverlayController(
    private val backend: OverlayBackend,
    private val store: KeyValueStore,
) {
    companion object {
        private const val PREFS_NAME = "alpha_native_theme_prefs"
        const val KEY_THEME_MODE = "active_theme_mode"
        const val KEY_NAV_MODE = "active_nav_mode"

        fun createAndroid(context: Context): AlphaThemeOverlayController {
            val appContext = context.applicationContext
            return AlphaThemeOverlayController(
                backend = AndroidReflectionOverlayBackend(appContext),
                store = SharedPrefsKeyValueStore(appContext),
            )
        }
    }

    interface OverlayBackend {
        fun isSupported(): Boolean
        fun setEnabledExclusiveInCategory(overlayPackage: String): Boolean
    }

    interface KeyValueStore {
        fun getString(key: String, defaultValue: String): String
        fun putString(key: String, value: String)
    }

    /** Read the current [ThemesAndNavState] snapshot. */
    fun currentState(): ThemesAndNavState {
        val savedTheme = AlphaThemeMode.fromId(store.getString(KEY_THEME_MODE, AlphaThemeMode.MaterialYou.id))
            ?: AlphaThemeMode.MaterialYou
        val savedNav = NavPolicyMode.fromId(store.getString(KEY_NAV_MODE, NavPolicyMode.STOCK_RECENTS.id))
        val supported = backend.isSupported()
        return ThemesAndNavState(
            activeThemeMode = savedTheme,
            activeNavMode = savedNav,
            osOverlaysSupported = supported,
            rroTargets = buildRroTargets(savedTheme, supported),
        )
    }

    /**
     * Switch the active theme mode immediately. When AOSP RRO overlays are present and a curated
     * pack is selected, activates all 4 target overlays atomically with rollback on failure.
     */
    fun selectTheme(mode: AlphaThemeMode): ThemesAndNavState {
        val previous = currentState().activeThemeMode
        val supported = backend.isSupported()
        if (supported && mode.isCuratedPack) {
            val targetPalette = AlphaThemeRegistry.paletteFor(mode)
            val prevPalette = AlphaThemeRegistry.paletteFor(previous)
            if (targetPalette != null) {
                val targetOverlays = targetPalette.overlays.allPackages
                val prevOverlays = prevPalette?.overlays?.allPackages
                val applied = mutableListOf<Int>()
                for (index in targetOverlays.indices) {
                    val ok = runCatching {
                        backend.setEnabledExclusiveInCategory(targetOverlays[index])
                    }.getOrDefault(false)
                    if (!ok) {
                        if (prevOverlays != null) {
                            for (rollbackIdx in applied.asReversed()) {
                                runCatching {
                                    backend.setEnabledExclusiveInCategory(prevOverlays[rollbackIdx])
                                }
                            }
                        }
                        return currentState()
                    }
                    applied.add(index)
                }
            }
        }
        store.putString(KEY_THEME_MODE, mode.id)
        return currentState()
    }

    /** Switch between Stock Android gestures and Focused Home & Back via Launcher3 RRO. */
    fun selectNavMode(mode: NavPolicyMode): ThemesAndNavState {
        if (backend.isSupported()) {
            val ok = runCatching {
                backend.setEnabledExclusiveInCategory(mode.overlayPackage)
            }.getOrDefault(false)
            if (!ok) return currentState()
        }
        store.putString(KEY_NAV_MODE, mode.id)
        return currentState()
    }

    private fun buildRroTargets(mode: AlphaThemeMode, osOverlaysSupported: Boolean): List<RroTargetStatus> {
        val palette = AlphaThemeRegistry.paletteFor(mode)
        return if (palette == null) {
            listOf(
                RroTargetStatus("systemui", "SystemUI", "com.android.systemui", "Monet Dynamic Color", true),
                RroTargetStatus("launcher3", "Launcher3", "com.android.launcher3", "Monet Dynamic Color", true),
                RroTargetStatus("settings", "Settings", "com.android.settings", "Monet Dynamic Color", true),
                RroTargetStatus("framework", "framework-res", "android", "Monet Dynamic Color", true),
            )
        } else {
            listOf(
                RroTargetStatus(
                    targetKey = "systemui",
                    displayName = "SystemUI",
                    targetPackage = "com.android.systemui",
                    overlayPackage = palette.overlays.systemUi,
                    activeOnSystem = osOverlaysSupported,
                ),
                RroTargetStatus(
                    targetKey = "launcher3",
                    displayName = "Launcher3",
                    targetPackage = "com.android.launcher3",
                    overlayPackage = palette.overlays.launcher3,
                    activeOnSystem = osOverlaysSupported,
                ),
                RroTargetStatus(
                    targetKey = "settings",
                    displayName = "Settings",
                    targetPackage = "com.android.settings",
                    overlayPackage = palette.overlays.settings,
                    activeOnSystem = osOverlaysSupported,
                ),
                RroTargetStatus(
                    targetKey = "framework",
                    displayName = "framework-res",
                    targetPackage = "android",
                    overlayPackage = palette.overlays.framework,
                    activeOnSystem = osOverlaysSupported,
                ),
            )
        }
    }

    private class SharedPrefsKeyValueStore(context: Context) : KeyValueStore {
        private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        override fun getString(key: String, defaultValue: String): String =
            prefs.getString(key, defaultValue) ?: defaultValue

        override fun putString(key: String, value: String) {
            prefs.edit().putString(key, value).apply()
        }
    }

    private class AndroidReflectionOverlayBackend(private val context: Context) : OverlayBackend {
        override fun isSupported(): Boolean {
            val manager = resolveOverlayManager() ?: return false
            return try {
                val method = manager.javaClass.getMethod(
                    "getOverlayInfo",
                    String::class.java,
                    UserHandle::class.java,
                )
                val info = method.invoke(
                    manager,
                    AlphaThemeRegistry.InkDark.overlays.framework,
                    Process.myUserHandle(),
                )
                info != null
            } catch (_: Throwable) {
                false
            }
        }

        override fun setEnabledExclusiveInCategory(overlayPackage: String): Boolean {
            val manager = resolveOverlayManager() ?: return false
            return try {
                val method = manager.javaClass.getMethod(
                    "setEnabledExclusiveInCategory",
                    String::class.java,
                    UserHandle::class.java,
                )
                method.invoke(manager, overlayPackage, Process.myUserHandle())
                true
            } catch (_: Throwable) {
                false
            }
        }

        private fun resolveOverlayManager(): Any? = try {
            val omClass = Class.forName("android.content.om.OverlayManager")
            context.getSystemService(omClass)
        } catch (_: Throwable) {
            null
        }
    }
}

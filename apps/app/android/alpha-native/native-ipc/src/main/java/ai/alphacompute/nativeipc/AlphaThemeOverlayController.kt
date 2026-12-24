package ai.alphacompute.nativeipc

import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.AlphaThemeSync
import ai.alphacompute.themebridge.AlphaThemeBridge
import ai.alphacompute.themebridge.AlphaThemeCatalog
import android.app.UiModeManager
import android.content.Context
import android.os.Build
import android.os.Process
import android.os.UserHandle

/**
 * Full-OS theme & navigation RRO controller delegating directly to [AlphaThemeBridge]
 * and [AlphaThemeCatalog], persisting user selection durably in `alpha_os_settings_prefs`, and
 * querying real Android `OverlayManager` overlay states on API 36.
 */
class AlphaThemeOverlayController(
    private val backend: OverlayBackend,
    private val prefs: SettingsPreferenceStore = InMemorySettingsPreferenceStore(),
    private val themeBridge: AlphaThemeBridge? = null,
    private val onThemeChanged: (AlphaThemeMode) -> Unit = {},
) {
    companion object {
        const val KEY_THEME_MODE: String = SettingsPreferenceStore.KEY_THEME_MODE
        const val KEY_NAV_MODE: String = SettingsPreferenceStore.KEY_NAV_MODE

        fun createAndroid(
            context: Context,
            prefs: SettingsPreferenceStore = AndroidSettingsPreferenceStore(context),
        ): AlphaThemeOverlayController {
            val appContext = context.applicationContext
            val bridge = AlphaThemeBridge(appContext)
            return AlphaThemeOverlayController(
                backend = AndroidReflectionOverlayBackend(appContext),
                prefs = prefs,
                themeBridge = bridge,
                onThemeChanged = { AlphaThemeSync.notifyThemeChanged(appContext) },
            )
        }
    }

    interface OverlayBackend {
        fun isSupported(): Boolean
        fun isOverlayEnabled(overlayPackage: String): Boolean? = null
        fun setEnabledExclusiveInCategory(overlayPackage: String): Boolean

        /** Drops the light or dark mode a curated pack fixed for this app, so it follows Android again. */
        fun followSystemPolarity() = Unit
    }

    /** Backwards-compatible adapter for unit tests providing a string key/value store. */
    interface KeyValueStore {
        fun getString(key: String, defaultValue: String): String
        fun putString(key: String, value: String)
    }

    constructor(
        backend: OverlayBackend,
        store: KeyValueStore,
    ) : this(
        backend = backend,
        prefs = object : SettingsPreferenceStore {
            override fun getString(key: String, defaultValue: String): String = store.getString(key, defaultValue)
            override fun putString(key: String, value: String) = store.putString(key, value)
            override fun getBoolean(key: String, defaultValue: Boolean): Boolean = defaultValue
            override fun putBoolean(key: String, value: Boolean) {}
            override fun getStringSet(key: String, defaultValue: Set<String>): Set<String> = defaultValue
            override fun putStringSet(key: String, values: Set<String>) {}
        },
        themeBridge = AlphaThemeBridge(
            object : AlphaThemeBridge.OverlayBackend {
                override fun isSupported(): Boolean = backend.isSupported()
                override fun setEnabledExclusiveInCategory(overlayPackage: String): Boolean =
                    backend.setEnabledExclusiveInCategory(overlayPackage)
                override fun applySystemPolarity(dark: Boolean, seedHex: String) {}
            },
            object : AlphaThemeBridge.StateStore {
                override fun getString(key: String, fallback: String): String = store.getString(key, fallback)
                override fun putString(key: String, value: String) = store.putString(key, value)
            },
        ),
    )

    /** Read the current [ThemesAndNavState] snapshot including live `OverlayManager` status. */
    fun currentState(): ThemesAndNavState {
        val savedTheme = AlphaThemeMode.fromId(
            prefs.getString(KEY_THEME_MODE, AlphaThemeMode.MaterialYou.id),
        ) ?: AlphaThemeMode.MaterialYou
        val savedNav = NavPolicyMode.fromId(
            prefs.getString(KEY_NAV_MODE, NavPolicyMode.STOCK_RECENTS.id),
        )
        val supported = backend.isSupported()
        val packages = when {
            !supported -> emptyList()
            savedTheme.isCuratedPack -> AlphaThemeCatalog.findPack(savedTheme.id)?.allOverlayPackages().orEmpty()
            else -> AlphaThemeCatalog.packs().flatMap { it.allOverlayPackages() }
        }
        val enabled = packages.associateWith { runCatching { backend.isOverlayEnabled(it) }.getOrNull() }
        val targets = buildRroTargets(savedTheme, enabled)
        val activeCount = targets.count { it.enabledInOverlayManager }
        return ThemesAndNavState(
            activeThemeMode = savedTheme,
            activeNavMode = savedNav,
            osOverlaysSupported = supported,
            activeSystemOverlayCount = activeCount,
            persistedPrefsName = SettingsPreferenceStore.PREFS_NAME,
            rroTargets = targets,
            overlayReadFailed = supported && (enabled.isEmpty() || enabled.values.any { it == null }),
            customSystemThemeRemains = !savedTheme.isCuratedPack && enabled.values.any { it == true },
        )
    }

    internal fun canConfirmReviewedAppearance(mode: AlphaThemeMode): Boolean {
        val supported = runCatching { backend.isSupported() }.getOrDefault(false)
        if (mode.isCuratedPack) {
            if (!supported) return false
            val targetPackages = AlphaThemeCatalog.findPack(mode.id)?.allOverlayPackages().orEmpty()
            return targetPackages.isNotEmpty() && targetPackages.all { pkg ->
                runCatching { backend.isOverlayEnabled(pkg) }.getOrNull() != null
            }
        }
        if (!supported) return true
        val curatedPackages = AlphaThemeCatalog.packs().flatMap { it.allOverlayPackages() }
        return curatedPackages.isNotEmpty() && curatedPackages.all { pkg ->
            runCatching { backend.isOverlayEnabled(pkg) }.getOrNull() == false
        }
    }

    /**
     * Switch the active theme mode immediately and persist durably.
     *
     * When a curated OKLCH pack is selected and AOSP RRO overlays are present, delegates atomic
     * 4-target activation + rollback directly to [AlphaThemeBridge.applyTheme].
     */
    fun selectTheme(mode: AlphaThemeMode, localOnly: Boolean = false): ThemesAndNavState {
        val current = currentState()
        val supported = current.osOverlaysSupported
        if (localOnly && supported) return current
        fun failed() = currentState().copy(failedTheme = mode)
        val previous = current.activeThemeMode
        if (supported && mode.isCuratedPack) {
            val bridge = themeBridge
            if (bridge != null) {
                val bridgeResult = runCatching { bridge.applyTheme(mode.id) }.getOrNull()
                if (bridgeResult?.optBoolean("ok", false) != true) return failed()
            } else {
                val targetSpec = AlphaThemeCatalog.findPack(mode.id)
                val prevSpec = AlphaThemeCatalog.findPack(previous.id)
                if (targetSpec != null) {
                    val targetOverlays = targetSpec.allOverlayPackages()
                    val prevOverlays = prevSpec?.allOverlayPackages()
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
                            return failed()
                        }
                        applied.add(index)
                    }
                }
            }
        }
        runCatching { prefs.putString(KEY_THEME_MODE, mode.id) }.getOrElse { return failed() }
        val observed = currentState()
        if (observed.activeThemeMode != mode) return observed.copy(failedTheme = mode)
        if (!mode.isCuratedPack) runCatching { backend.followSystemPolarity() }
        onThemeChanged(mode)
        return observed
    }

    /** Switch between Stock Android gestures and Focused Home & Back via [AlphaThemeBridge]. */
    fun selectNavMode(mode: NavPolicyMode): ThemesAndNavState {
        if (backend.isSupported()) {
            val bridge = themeBridge
            if (bridge != null) {
                val result = runCatching { bridge.setNavigationMode(mode.id) }.getOrNull()
                if (result?.optBoolean("ok", false) != true) {
                    return currentState()
                }
            } else {
                val ok = runCatching {
                    backend.setEnabledExclusiveInCategory(mode.overlayPackage)
                }.getOrDefault(false)
                if (!ok) return currentState()
            }
        }
        runCatching { prefs.putString(KEY_NAV_MODE, mode.id) }.getOrElse { return currentState() }
        return currentState()
    }

    // spec/app/settings/index.md, "A row opens only an admitted page that hangs from the page showing, at its top"
    private fun buildRroTargets(mode: AlphaThemeMode, observed: Map<String, Boolean?>): List<RroTargetStatus> {
        if (observed.isEmpty() || !mode.isCuratedPack) return emptyList()
        val pack = AlphaThemeCatalog.findPack(mode.id) ?: return emptyList()
        fun target(key: String, label: String, app: String, overlay: String): RroTargetStatus {
            val enabled = observed[overlay] == true
            return RroTargetStatus(key, label, app, overlay, activeOnSystem = enabled, enabledInOverlayManager = enabled)
        }
        return listOf(
            target("systemui", "SystemUI", "com.android.systemui", pack.systemUiOverlay()),
            target("launcher3", "Launcher3", "com.android.launcher3", pack.launcher3Overlay()),
            target("settings", "Settings", "com.android.settings", pack.settingsOverlay()),
            target("framework", "framework-res", "android", pack.frameworkOverlay()),
        )
    }

    private class AndroidReflectionOverlayBackend(private val context: Context) : OverlayBackend {
        override fun isSupported(): Boolean =
            queryOverlayInfo(AlphaThemeCatalog.findPack(AlphaThemeCatalog.DEFAULT_THEME_ID).frameworkOverlay()) != null

        override fun isOverlayEnabled(overlayPackage: String): Boolean? {
            val info = queryOverlayInfo(overlayPackage) ?: return null
            return runCatching { info.javaClass.getMethod("isEnabled").invoke(info) as? Boolean }.getOrNull()
        }

        override fun setEnabledExclusiveInCategory(overlayPackage: String): Boolean {
            val manager = resolveOverlayManager() ?: return false
            return try {
                val method = manager.javaClass.getMethod(
                    "setEnabledExclusiveInCategory",
                    String::class.java,
                    UserHandle::class.java,
                )
                method.invoke(manager, overlayPackage, Process.myUserHandle()) != false
            } catch (_: Throwable) {
                false
            }
        }

        override fun followSystemPolarity() {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
            context.getSystemService(UiModeManager::class.java)?.setApplicationNightMode(UiModeManager.MODE_NIGHT_AUTO)
        }

        private fun queryOverlayInfo(overlayPackage: String): Any? {
            val manager = resolveOverlayManager() ?: return null
            return try {
                val method = manager.javaClass.getMethod(
                    "getOverlayInfo",
                    String::class.java,
                    UserHandle::class.java,
                )
                method.invoke(manager, overlayPackage, Process.myUserHandle())
            } catch (_: Throwable) {
                null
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

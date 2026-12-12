package ai.alphacompute.themebridge;

import android.app.UiModeManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Process;
import android.os.UserHandle;
import android.provider.Settings;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Atomic full-OS theme pack and navigation policy switcher backed by Android {@code OverlayManager}.
 * Rolls back previously enabled overlays if any RRO activation fails so SystemUI, Launcher3,
 * Settings, and framework-res never end up in a mixed state.
 */
public final class AlphaThemeBridge {
    private static final String PREFS_NAME = "alpha_os_theme_bridge";
    private static final String KEY_THEME_PACK = "active_theme_pack";
    private static final String KEY_NAV_MODE = "active_nav_mode";
    private static final Pattern HEX_SEED = Pattern.compile("^[0-9A-Fa-f]{6}$");

    /** Port wrapping Android {@code OverlayManager} operations for full-OS RRO switching. */
    public interface OverlayBackend {
        /** Returns true when the OS supports runtime RRO overlay activation for Alpha themes. */
        boolean isSupported();

        /** Enables {@code overlayPackage} exclusively in its declared overlay category. */
        boolean setEnabledExclusiveInCategory(String overlayPackage);

        /** Applies OS dark/light polarity and optional Monet seed palette when permitted. */
        void applySystemPolarity(boolean dark, String seedHex);
    }

    /** Persistence port storing active theme pack and navigation mode IDs. */
    public interface StateStore {
        /** Reads a persisted string value or returns {@code fallback}. */
        String getString(String key, String fallback);

        /** Persists a string value atomically. */
        void putString(String key, String value);
    }

    private final OverlayBackend overlays;
    private final StateStore store;
    private final Object switchLock = new Object();

    /** Constructs a live Android theme bridge over {@code OverlayManager} and {@code SharedPreferences}. */
    public AlphaThemeBridge(Context context) {
        Context appContext = Objects.requireNonNull(context, "context").getApplicationContext();
        this.overlays = new AndroidOverlayBackend(appContext);
        this.store = new SharedPrefsStateStore(appContext);
    }

    /** Constructs a theme bridge with explicit ports for deterministic JVM unit tests. */
    public AlphaThemeBridge(OverlayBackend overlays, StateStore store) {
        this.overlays = Objects.requireNonNull(overlays, "overlays");
        this.store = Objects.requireNonNull(store, "store");
    }

    /** Returns all six curated theme packs and both navigation modes as JSON. */
    public JSONObject listThemesJson() throws JSONException {
        JSONArray packs = new JSONArray();
        for (AlphaThemeCatalog.ThemePackSpec spec : AlphaThemeCatalog.packs()) {
            packs.put(new JSONObject()
                .put("id", spec.id())
                .put("name", spec.name())
                .put("scheme", spec.scheme())
                .put("isDefault", spec.isDefault())
                .put("seedHex", "#" + spec.seedHex())
                .put("overlays", new JSONObject()
                    .put("framework", spec.frameworkOverlay())
                    .put("systemui", spec.systemUiOverlay())
                    .put("launcher3", spec.launcher3Overlay())
                    .put("settings", spec.settingsOverlay())));
        }
        JSONArray modes = new JSONArray();
        for (AlphaThemeCatalog.NavModeSpec mode : AlphaThemeCatalog.navModes()) {
            modes.put(new JSONObject()
                .put("id", mode.id())
                .put("name", mode.name())
                .put("overlayPackage", mode.overlayPackage())
                .put("homeBackOnly", mode.homeBackOnly())
                .put("isDefault", mode.isDefault()));
        }
        return new JSONObject()
            .put("defaultThemeId", AlphaThemeCatalog.DEFAULT_THEME_ID)
            .put("defaultNavModeId", AlphaThemeCatalog.DEFAULT_NAV_MODE_ID)
            .put("packs", packs)
            .put("navModes", modes);
    }

    /** Returns the currently active theme pack, navigation mode, and OS overlay availability. */
    public JSONObject statusJson() throws JSONException {
        synchronized (switchLock) {
            return statusJsonLocked();
        }
    }

    private JSONObject statusJsonLocked() throws JSONException {
        AlphaThemeCatalog.ThemePackSpec activePack = activeThemePack();
        AlphaThemeCatalog.NavModeSpec activeNav = activeNavMode();
        return new JSONObject()
            .put("ok", true)
            .put("activeThemeId", activePack.id())
            .put("activeScheme", activePack.scheme())
            .put("activeNavModeId", activeNav.id())
            .put("osOverlaysAvailable", overlays.isSupported());
    }

    /**
     * Atomically applies one curated full-OS theme pack across framework, SystemUI, Launcher3,
     * and Settings RROs. Rolls back all applied overlays if any target fails.
     */
    public JSONObject applyTheme(String packId) throws JSONException {
        synchronized (switchLock) {
            return applyThemeLocked(packId);
        }
    }

    private JSONObject applyThemeLocked(String packId) throws JSONException {
        AlphaThemeCatalog.ThemePackSpec target = AlphaThemeCatalog.findPack(packId);
        if (target == null) {
            return failureJsonLocked("UNKNOWN_THEME_PACK", "Unsupported theme pack: " + packId);
        }
        AlphaThemeCatalog.ThemePackSpec previous = activeThemePack();
        if (overlays.isSupported()) {
            List<String> targetOverlays = target.allOverlayPackages();
            List<String> previousOverlays = previous.allOverlayPackages();
            List<Integer> appliedIndices = new ArrayList<>();
            for (int idx = 0; idx < targetOverlays.size(); idx++) {
                String overlayPkg = targetOverlays.get(idx);
                boolean ok;
                try {
                    ok = overlays.setEnabledExclusiveInCategory(overlayPkg);
                } catch (RuntimeException error) {
                    ok = false;
                }
                if (!ok) {
                    rollbackOverlays(appliedIndices, previousOverlays);
                    return failureJsonLocked(
                        "OVERLAY_APPLY_FAILED",
                        "Failed activating overlay " + overlayPkg + "; rolled back to " + previous.id()
                    );
                }
                appliedIndices.add(idx);
            }
            try {
                overlays.applySystemPolarity(target.isDark(), target.seedHex());
            } catch (RuntimeException ignored) {
            }
        }
        store.putString(KEY_THEME_PACK, target.id());
        return statusJsonLocked();
    }

    /** Toggles between stock Android Recents gestures and focused Home + Back via mutable Launcher3 RRO. */
    public JSONObject setNavigationMode(String modeId) throws JSONException {
        synchronized (switchLock) {
            return setNavigationModeLocked(modeId);
        }
    }

    private JSONObject setNavigationModeLocked(String modeId) throws JSONException {
        AlphaThemeCatalog.NavModeSpec target = AlphaThemeCatalog.findNavMode(modeId);
        if (target == null) {
            return failureJsonLocked("UNKNOWN_NAV_MODE", "Unsupported navigation mode: " + modeId);
        }
        if (overlays.isSupported()) {
            boolean ok;
            try {
                ok = overlays.setEnabledExclusiveInCategory(target.overlayPackage());
            } catch (RuntimeException error) {
                ok = false;
            }
            if (!ok) {
                return failureJsonLocked(
                    "NAV_OVERLAY_APPLY_FAILED",
                    "Failed activating navigation overlay " + target.overlayPackage()
                );
            }
        }
        store.putString(KEY_NAV_MODE, target.id());
        return statusJsonLocked();
    }

    /** Resets both theme pack and navigation policy atomically back to Ink Dark and Stock Android gestures. */
    public JSONObject resetDefaults() throws JSONException {
        synchronized (switchLock) {
            AlphaThemeCatalog.ThemePackSpec previousTheme = activeThemePack();
            JSONObject themeResult = applyThemeLocked(AlphaThemeCatalog.DEFAULT_THEME_ID);
            if (!themeResult.optBoolean("ok", false)) {
                return themeResult;
            }
            JSONObject navResult = setNavigationModeLocked(AlphaThemeCatalog.DEFAULT_NAV_MODE_ID);
            if (!navResult.optBoolean("ok", false)) {
                if (!previousTheme.id().equals(AlphaThemeCatalog.DEFAULT_THEME_ID)) {
                    applyThemeLocked(previousTheme.id());
                }
                return failureJsonLocked(
                    navResult.optString("failureCode", "NAV_OVERLAY_APPLY_FAILED"),
                    navResult.optString("failureMessage", "Failed resetting navigation mode")
                );
            }
            return navResult;
        }
    }

    /** Merges Alpha Monet seed keys into an existing {@code theme_customization_overlay_packages} JSON payload. */
    static String mergeThemeCustomizationPayload(String existingJson, String seedHex) {
        if (seedHex == null || !HEX_SEED.matcher(seedHex.trim()).matches()) {
            return null;
        }
        String normalizedSeed = seedHex.trim().toUpperCase(Locale.ROOT);
        JSONObject root;
        if (existingJson != null && !existingJson.trim().isEmpty()) {
            try {
                root = new JSONObject(existingJson);
            } catch (JSONException invalid) {
                root = new JSONObject();
            }
        } else {
            root = new JSONObject();
        }
        try {
            root.put("android.theme.customization.system_palette", normalizedSeed);
            root.put("android.theme.customization.accent_color", normalizedSeed);
            root.put("android.theme.customization.theme_style", "TONAL_SPOT");
            root.put("android.theme.customization.color_source", "preset");
            return root.toString();
        } catch (JSONException impossible) {
            return null;
        }
    }

    private AlphaThemeCatalog.ThemePackSpec activeThemePack() {
        String saved = store.getString(KEY_THEME_PACK, AlphaThemeCatalog.DEFAULT_THEME_ID);
        AlphaThemeCatalog.ThemePackSpec found = AlphaThemeCatalog.findPack(saved);
        return found != null ? found : AlphaThemeCatalog.findPack(AlphaThemeCatalog.DEFAULT_THEME_ID);
    }

    private AlphaThemeCatalog.NavModeSpec activeNavMode() {
        String saved = store.getString(KEY_NAV_MODE, AlphaThemeCatalog.DEFAULT_NAV_MODE_ID);
        AlphaThemeCatalog.NavModeSpec found = AlphaThemeCatalog.findNavMode(saved);
        return found != null ? found : AlphaThemeCatalog.findNavMode(AlphaThemeCatalog.DEFAULT_NAV_MODE_ID);
    }

    private void rollbackOverlays(List<Integer> appliedIndices, List<String> previousOverlays) {
        for (int i = appliedIndices.size() - 1; i >= 0; i--) {
            int idx = appliedIndices.get(i);
            try {
                overlays.setEnabledExclusiveInCategory(previousOverlays.get(idx));
            } catch (RuntimeException ignored) {
            }
        }
    }

    private JSONObject failureJsonLocked(String code, String message) throws JSONException {
        JSONObject status = statusJsonLocked();
        status.put("ok", false);
        status.put("failureCode", code);
        status.put("failureMessage", message);
        return status;
    }

    private static final class SharedPrefsStateStore implements StateStore {
        private final SharedPreferences prefs;

        SharedPrefsStateStore(Context context) {
            this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        }

        @Override public String getString(String key, String fallback) {
            String value = prefs.getString(key, fallback);
            return value == null ? fallback : value;
        }

        @Override public void putString(String key, String value) {
            prefs.edit().putString(key, value).apply();
        }
    }

    private static final class AndroidOverlayBackend implements OverlayBackend {
        private final Context context;

        AndroidOverlayBackend(Context context) {
            this.context = context;
        }

        @Override public boolean isSupported() {
            Object manager = resolveOverlayManager();
            if (manager == null) {
                return false;
            }
            try {
                Method method = manager.getClass().getMethod("getOverlayInfo", String.class, UserHandle.class);
                Object info = method.invoke(
                    manager,
                    AlphaThemeCatalog.findPack(AlphaThemeCatalog.DEFAULT_THEME_ID).frameworkOverlay(),
                    Process.myUserHandle()
                );
                return info != null;
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                return false;
            }
        }

        @Override public boolean setEnabledExclusiveInCategory(String overlayPackage) {
            Object manager = resolveOverlayManager();
            if (manager == null) {
                return false;
            }
            try {
                Method method = manager.getClass().getMethod(
                    "setEnabledExclusiveInCategory",
                    String.class,
                    UserHandle.class
                );
                Object result = method.invoke(manager, overlayPackage, Process.myUserHandle());
                return !(result instanceof Boolean) || (Boolean) result;
            } catch (ReflectiveOperationException | RuntimeException error) {
                return false;
            }
        }

        @Override public void applySystemPolarity(boolean dark, String seedHex) {
            UiModeManager uiMode = context.getSystemService(UiModeManager.class);
            if (uiMode != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                try {
                    uiMode.setApplicationNightMode(
                        dark ? UiModeManager.MODE_NIGHT_YES : UiModeManager.MODE_NIGHT_NO
                    );
                } catch (RuntimeException ignored) {
                }
            }
            try {
                String existing = Settings.Secure.getString(
                    context.getContentResolver(),
                    "theme_customization_overlay_packages"
                );
                String payload = mergeThemeCustomizationPayload(existing, seedHex);
                if (payload != null) {
                    Settings.Secure.putString(
                        context.getContentResolver(),
                        "theme_customization_overlay_packages",
                        payload
                    );
                }
            } catch (RuntimeException ignored) {
            }
        }

        private Object resolveOverlayManager() {
            try {
                Class<?> omClass = Class.forName("android.content.om.OverlayManager");
                return context.getSystemService(omClass);
            } catch (ClassNotFoundException | RuntimeException unavailable) {
                return null;
            }
        }
    }
}

package ai.alphacompute.themebridge;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONObject;
import org.junit.Test;

/** Pure JVM JUnit tests verifying full-OS RRO switching, atomic rollback, and navigation mode toggling. */
public final class AlphaThemeBridgeTest {
    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static final class FakeOverlayBackend implements AlphaThemeBridge.OverlayBackend {
        boolean supported = true;
        String failOnPackage = "";
        final List<String> enabledCalls = new ArrayList<>();
        final Map<String, String> activeBySuffix = new HashMap<>();
        boolean lastDark = true;
        String lastSeedHex = "8A93FF";

        @Override public boolean isSupported() {
            return supported;
        }

        @Override public boolean setEnabledExclusiveInCategory(String overlayPackage) {
            enabledCalls.add(overlayPackage);
            if (overlayPackage.equals(failOnPackage)) {
                return false;
            }
            String category = overlayPackage.startsWith(AlphaThemeCatalog.NAV_MODE_CATEGORY)
                ? AlphaThemeCatalog.NAV_MODE_CATEGORY
                : overlayPackage.substring(overlayPackage.lastIndexOf('.') + 1);
            activeBySuffix.put(category, overlayPackage);
            return true;
        }

        @Override public void applySystemPolarity(boolean dark, String seedHex) {
            lastDark = dark;
            lastSeedHex = seedHex;
        }
    }

    private static final class MemoryStore implements AlphaThemeBridge.StateStore {
        final Map<String, String> data = new HashMap<>();

        @Override public String getString(String key, String fallback) {
            return data.getOrDefault(key, fallback);
        }

        @Override public void putString(String key, String value) {
            data.put(key, value);
        }
    }

    /** Verifies all six curated packs expose 24 unique RRO packages and switch cleanly with polarity updates. */
    @Test
    public void testCatalogIntegrityAndFullOsThemeSwitch() throws Exception {
        check(AlphaThemeCatalog.packs().size() == 6, "exactly six curated theme packs");
        Set<String> uniqueOverlays = new HashSet<>();
        for (AlphaThemeCatalog.ThemePackSpec spec : AlphaThemeCatalog.packs()) {
            check(spec.allOverlayPackages().size() == 4, "four target RROs per pack");
            uniqueOverlays.addAll(spec.allOverlayPackages());
        }
        check(uniqueOverlays.size() == 24, "24 distinct RRO overlay package names");

        FakeOverlayBackend backend = new FakeOverlayBackend();
        MemoryStore store = new MemoryStore();
        AlphaThemeBridge bridge = new AlphaThemeBridge(backend, store);

        JSONObject initial = bridge.statusJson();
        check("ink-dark".equals(initial.getString("activeThemeId")), "default theme is ink-dark");
        check("stock-recents".equals(initial.getString("activeNavModeId")), "default nav is stock-recents");

        JSONObject switched = bridge.applyTheme("tokyo-night");
        check(switched.getBoolean("ok"), "tokyo-night apply succeeds");
        check("tokyo-night".equals(switched.getString("activeThemeId")), "active theme updated to tokyo-night");
        check(backend.lastDark, "tokyo-night keeps dark polarity");
        check("7AA8FE".equals(backend.lastSeedHex), "tokyo-night seed hex applied");
        check(
            "ai.alphacompute.alpha.theme.tokyonight.systemui".equals(backend.activeBySuffix.get("systemui")),
            "SystemUI overlay enabled"
        );

        JSONObject crispLight = bridge.applyTheme("crisp-light");
        check(crispLight.getBoolean("ok"), "crisp-light apply succeeds");
        check("light".equals(crispLight.getString("activeScheme")), "crisp-light scheme is light");
        check(!backend.lastDark, "crisp-light switches OS polarity to light");
    }

    /** Verifies atomic rollback restores all previously enabled overlays when a mid-switch target fails. */
    @Test
    public void testAtomicRollbackOnPartialOverlayFailure() throws Exception {
        FakeOverlayBackend backend = new FakeOverlayBackend();
        MemoryStore store = new MemoryStore();
        AlphaThemeBridge bridge = new AlphaThemeBridge(backend, store);

        check(bridge.applyTheme("everforest").getBoolean("ok"), "initial everforest apply succeeds");
        backend.failOnPackage = "ai.alphacompute.alpha.theme.gruvbox.launcher3";

        JSONObject failed = bridge.applyTheme("gruvbox");
        check(!failed.getBoolean("ok"), "partial failure returns ok=false");
        check("OVERLAY_APPLY_FAILED".equals(failed.getString("failureCode")), "failure code reported");
        check("everforest".equals(failed.getString("activeThemeId")), "active theme preserved as everforest");
        check(
            "ai.alphacompute.alpha.theme.everforest.framework".equals(backend.activeBySuffix.get("framework")),
            "framework overlay rolled back to everforest"
        );
        check(
            "ai.alphacompute.alpha.theme.everforest.systemui".equals(backend.activeBySuffix.get("systemui")),
            "SystemUI overlay rolled back to everforest"
        );
        check(
            "ai.alphacompute.alpha.theme.everforest.launcher3".equals(backend.activeBySuffix.get("launcher3")),
            "Launcher3 remained on everforest"
        );

        JSONObject unknown = bridge.applyTheme("nonexistent-theme");
        check(!unknown.getBoolean("ok"), "unknown theme rejected");
        check("UNKNOWN_THEME_PACK".equals(unknown.getString("failureCode")), "unknown theme code");
    }

    /** Verifies toggleable navigation mode switches between stock-recents and focused-home-back and resets cleanly. */
    @Test
    public void testNavigationModeToggleAndReset() throws Exception {
        FakeOverlayBackend backend = new FakeOverlayBackend();
        MemoryStore store = new MemoryStore();
        AlphaThemeBridge bridge = new AlphaThemeBridge(backend, store);

        JSONObject focused = bridge.setNavigationMode("focused-home-back");
        check(focused.getBoolean("ok"), "focused-home-back toggle succeeds");
        check("focused-home-back".equals(focused.getString("activeNavModeId")), "nav mode persisted");
        check(
            "ai.alphacompute.alpha.navmode.focusedhomeback".equals(
                backend.activeBySuffix.get(AlphaThemeCatalog.NAV_MODE_CATEGORY)
            ),
            "focused-home-back overlay enabled exclusively"
        );

        JSONObject invalidNav = bridge.setNavigationMode("three-buttons");
        check(!invalidNav.getBoolean("ok"), "unsupported nav mode refused");
        check("UNKNOWN_NAV_MODE".equals(invalidNav.getString("failureCode")), "unknown nav mode code");

        check(bridge.applyTheme("catppuccin").getBoolean("ok"), "catppuccin apply succeeds");
        JSONObject reset = bridge.resetDefaults();
        check(reset.getBoolean("ok"), "reset succeeds");
        check("ink-dark".equals(reset.getString("activeThemeId")), "reset restores ink-dark");
        check("stock-recents".equals(reset.getString("activeNavModeId")), "reset restores stock-recents");
    }

    @Test
    public void testCaseInsensitiveLookupPayloadMergeAndAtomicResetRollback() throws Exception {
        check(
            "tokyo-night".equals(AlphaThemeCatalog.findPack(" TOKYO-NIGHT ").id()),
            "findPack normalizes case and whitespace"
        );
        check(
            "focused-home-back".equals(AlphaThemeCatalog.findNavMode(" FOCUSED-HOME-BACK ").id()),
            "findNavMode normalizes case and whitespace"
        );

        String mergedRaw = AlphaThemeBridge.mergeThemeCustomizationPayload(
            "{\"android.theme.customization.font\":\"roboto\",\"android.theme.customization.icon_pack\":\"rounded\"}",
            "7aa8fe"
        );
        check(mergedRaw != null, "valid seed hex merges cleanly");
        JSONObject merged = new JSONObject(mergedRaw);
        check("roboto".equals(merged.getString("android.theme.customization.font")), "existing font customization preserved");
        check("rounded".equals(merged.getString("android.theme.customization.icon_pack")), "existing icon pack preserved");
        check("7AA8FE".equals(merged.getString("android.theme.customization.system_palette")), "system palette updated uppercase");
        check("7AA8FE".equals(merged.getString("android.theme.customization.accent_color")), "accent color updated uppercase");
        check(AlphaThemeBridge.mergeThemeCustomizationPayload("{}", "not-hex") == null, "invalid seed hex rejected");
        check(AlphaThemeBridge.mergeThemeCustomizationPayload("{invalid", "8A93FF") != null, "corrupt existing JSON falls back cleanly");

        FakeOverlayBackend backend = new FakeOverlayBackend();
        MemoryStore store = new MemoryStore();
        AlphaThemeBridge bridge = new AlphaThemeBridge(backend, store);
        check(bridge.applyTheme("catppuccin").getBoolean("ok"), "catppuccin applied");
        check(bridge.setNavigationMode("focused-home-back").getBoolean("ok"), "focused-home-back applied");

        backend.failOnPackage = "ai.alphacompute.alpha.navmode.stockrecents";
        JSONObject failedReset = bridge.resetDefaults();
        check(!failedReset.getBoolean("ok"), "resetDefaults fails when nav reset fails");
        check("catppuccin".equals(failedReset.getString("activeThemeId")), "theme rolled back to catppuccin on nav reset failure");
        check("focused-home-back".equals(failedReset.getString("activeNavModeId")), "nav mode remains focused-home-back");
        check(
            "ai.alphacompute.alpha.theme.catppuccin.systemui".equals(backend.activeBySuffix.get("systemui")),
            "SystemUI overlay rolled back to catppuccin"
        );
    }

    /** Standalone JVM entry point for fast verification without Gradle overhead. */
    public static void main(String[] args) throws Exception {
        AlphaThemeBridgeTest suite = new AlphaThemeBridgeTest();
        suite.testCatalogIntegrityAndFullOsThemeSwitch();
        suite.testAtomicRollbackOnPartialOverlayFailure();
        suite.testNavigationModeToggleAndReset();
        suite.testCaseInsensitiveLookupPayloadMergeAndAtomicResetRollback();
    }
}

package ai.alphacompute.themebridge;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Canonical registry of the six curated Alpha OKLCH full-OS theme packs and two toggleable
 * navigation policy RROs, aligned with {@code packages/design-system/themes} and
 * {@code apps/app/aosp/themes/theme-packs.manifest.json}.
 */
public final class AlphaThemeCatalog {
    /** Default boot and reset theme pack ID. */
    public static final String DEFAULT_THEME_ID = "ink-dark";

    /** Default navigation policy preserving stock Android Recents gestures. */
    public static final String DEFAULT_NAV_MODE_ID = "stock-recents";

    /** Exclusive OverlayManager category for navigation policy RROs. */
    public static final String NAV_MODE_CATEGORY = "ai.alphacompute.alpha.navmode";

    /** Immutable descriptor for one curated full-OS theme pack and its four RRO packages. */
    public record ThemePackSpec(
        String id,
        String name,
        String scheme,
        boolean isDefault,
        String seedHex,
        String frameworkOverlay,
        String systemUiOverlay,
        String launcher3Overlay,
        String settingsOverlay
    ) {
        /** Returns all four RRO package names in deterministic activation order. */
        public List<String> allOverlayPackages() {
            return List.of(frameworkOverlay, systemUiOverlay, launcher3Overlay, settingsOverlay);
        }

        /** Returns true when this theme pack uses dark UI polarity. */
        public boolean isDark() {
            return "dark".equals(scheme);
        }
    }

    /** Immutable descriptor for one toggleable navigation policy overlay. */
    public record NavModeSpec(
        String id,
        String name,
        String overlayPackage,
        boolean homeBackOnly,
        boolean isDefault
    ) {}

    private static final List<ThemePackSpec> PACKS = List.of(
        pack("ink-dark", "Ink Dark", "dark", true, "8A93FF", "inkdark"),
        pack("crisp-light", "Crisp Light", "light", false, "0000FF", "crisplight"),
        pack("tokyo-night", "Tokyo Night", "dark", false, "7AA8FE", "tokyonight"),
        pack("gruvbox", "Gruvbox", "dark", false, "F1BA44", "gruvbox"),
        pack("catppuccin", "Catppuccin", "dark", false, "CCA6FC", "catppuccin"),
        pack("everforest", "Everforest", "dark", false, "A7C788", "everforest")
    );

    private static final List<NavModeSpec> NAV_MODES = List.of(
        new NavModeSpec(
            "stock-recents",
            "Stock Android gestures",
            "ai.alphacompute.alpha.navmode.stockrecents",
            false,
            true
        ),
        new NavModeSpec(
            "focused-home-back",
            "Focused Home & Back",
            "ai.alphacompute.alpha.navmode.focusedhomeback",
            true,
            false
        )
    );

    private static final Map<String, ThemePackSpec> PACK_BY_ID = buildPackIndex();
    private static final Map<String, NavModeSpec> NAV_BY_ID = buildNavIndex();

    private AlphaThemeCatalog() {}

    /** Returns all six curated full-OS theme packs in presentation order. */
    public static List<ThemePackSpec> packs() {
        return PACKS;
    }

    /** Returns all supported navigation policy modes. */
    public static List<NavModeSpec> navModes() {
        return NAV_MODES;
    }

    /** Looks up a theme pack by ID (trimmed, case-insensitive), or returns {@code null} if unknown. */
    public static ThemePackSpec findPack(String id) {
        if (id == null) {
            return null;
        }
        String normalized = id.trim().toLowerCase(Locale.ROOT);
        return normalized.isEmpty() ? null : PACK_BY_ID.get(normalized);
    }

    /** Looks up a navigation policy mode by ID (trimmed, case-insensitive), or returns {@code null} if unknown. */
    public static NavModeSpec findNavMode(String id) {
        if (id == null) {
            return null;
        }
        String normalized = id.trim().toLowerCase(Locale.ROOT);
        return normalized.isEmpty() ? null : NAV_BY_ID.get(normalized);
    }

    private static ThemePackSpec pack(
        String id,
        String name,
        String scheme,
        boolean isDefault,
        String seedHex,
        String slug
    ) {
        return new ThemePackSpec(
            id,
            name,
            scheme,
            isDefault,
            seedHex,
            "ai.alphacompute.alpha.theme." + slug + ".framework",
            "ai.alphacompute.alpha.theme." + slug + ".systemui",
            "ai.alphacompute.alpha.theme." + slug + ".launcher3",
            "ai.alphacompute.alpha.theme." + slug + ".settings"
        );
    }

    private static Map<String, ThemePackSpec> buildPackIndex() {
        Map<String, ThemePackSpec> map = new LinkedHashMap<>();
        for (ThemePackSpec spec : PACKS) {
            map.put(spec.id(), spec);
        }
        return Map.copyOf(map);
    }

    private static Map<String, NavModeSpec> buildNavIndex() {
        Map<String, NavModeSpec> map = new LinkedHashMap<>();
        for (NavModeSpec spec : NAV_MODES) {
            map.put(spec.id(), spec);
        }
        return Map.copyOf(map);
    }
}

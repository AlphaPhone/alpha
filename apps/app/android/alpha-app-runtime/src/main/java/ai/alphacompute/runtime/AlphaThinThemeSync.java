package ai.alphacompute.runtime;

import ai.alphacompute.ipc.AlphaIpcContract;
import android.app.Activity;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.view.View;
import android.view.Window;
import android.webkit.WebView;
import androidx.core.view.WindowInsetsControllerCompat;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Synchronizes standalone thin-suite Android windows, system bars, and WebView theme tokens with
 * Core-signed {@code AlphaOsSettings} ({@code content://ai.alphacompute.os.settings.theme/active})
 * and falls back cleanly to {@code AlphaPreferencesProvider} and system dark/light polarity.
 */
public final class AlphaThinThemeSync {
    public static final String SETTINGS_PACKAGE = "ai.alphacompute.os.settings";
    public static final String THEME_AUTHORITY = "ai.alphacompute.os.settings.theme";
    public static final String ACTIVE_THEME_URI_STRING = "content://" + THEME_AUTHORITY + "/active";
    public static final String COLUMN_THEME_MODE = "active_theme_mode";
    static final String STYLE_ELEMENT_ID = "alpha-os-theme-pack";

    /** Immutable resolved theme palette matching {@code AlphaThemeTokens} and {@code packs.css}. */
    public record Palette(
        String id,
        boolean isDark,
        int backgroundColor,
        String backgroundHex,
        String foregroundHex,
        String cardHex,
        String popoverHex,
        String secondaryHex,
        String mutedForegroundHex,
        String accentHex,
        String accentForegroundHex,
        String primaryHex,
        String primaryForegroundHex,
        String destructiveHex,
        String destructiveForegroundHex,
        String borderHex,
        String inputHex,
        String okHex,
        String warnHex,
        String statusErrorHex,
        String infoHex
    ) {
        public boolean isCuratedPack() {
            return id != null && !id.isEmpty();
        }
    }

    public static final Palette INK_DARK = new Palette(
        "ink-dark",
        true,
        0xFF000000,
        "#000000",
        "#FFFFFF",
        "#0B0B0B",
        "#0B0B0B",
        "#151515",
        "#8F8F8F",
        "#262626",
        "#FFFFFF",
        "#8A93FF",
        "#000000",
        "#FF6B60",
        "#000000",
        "#262626",
        "#6B6B6B",
        "#05C853",
        "#E8A200",
        "#D93025",
        "#8A93FF"
    );

    public static final Palette CRISP_LIGHT = new Palette(
        "crisp-light",
        false,
        0xFFFFFFFF,
        "#FFFFFF",
        "#000000",
        "#FAFAFA",
        "#FFFFFF",
        "#F3F3F3",
        "#666666",
        "#E6E6E6",
        "#000000",
        "#0000FF",
        "#FFFFFF",
        "#C5221F",
        "#FFFFFF",
        "#E3E3E3",
        "#8C8C8C",
        "#147A38",
        "#8F5A00",
        "#D93025",
        "#0000B8"
    );

    public static final Palette TOKYO_NIGHT = new Palette(
        "tokyo-night",
        true,
        0xFF161925,
        "#161925",
        "#C7D2F3",
        "#1E2333",
        "#1E2333",
        "#292E41",
        "#9CA4BB",
        "#31384F",
        "#D9E1F7",
        "#7AA8FE",
        "#0E111C",
        "#FA7383",
        "#0E111C",
        "#363D55",
        "#666E87",
        "#97CD79",
        "#E8B364",
        "#FA7383",
        "#6DD0F3"
    );

    public static final Palette GRUVBOX = new Palette(
        "gruvbox",
        true,
        0xFF23201C,
        "#23201C",
        "#EADBBE",
        "#2D2925",
        "#2D2925",
        "#3B3631",
        "#BAAE9C",
        "#4A443D",
        "#F0E3CA",
        "#F1BA44",
        "#1B1814",
        "#FF7262",
        "#1B1814",
        "#504942",
        "#7C7368",
        "#B3BE49",
        "#F7913E",
        "#FF7262",
        "#74B6B1"
    );

    public static final Palette CATPPUCCIN = new Palette(
        "catppuccin",
        true,
        0xFF1C1D29,
        "#1C1D29",
        "#CED7F0",
        "#262735",
        "#262735",
        "#313343",
        "#AAAFC2",
        "#3E4153",
        "#DAE1F6",
        "#CCA6FC",
        "#12131D",
        "#F68199",
        "#12131D",
        "#46495B",
        "#737689",
        "#9EDE9D",
        "#FFB97A",
        "#F68199",
        "#89C5F7"
    );

    public static final Palette EVERFOREST = new Palette(
        "everforest",
        true,
        0xFF1B2527,
        "#1B2527",
        "#D9D1BA",
        "#232F31",
        "#232F31",
        "#2E3C3E",
        "#ADB2A2",
        "#3A4A4B",
        "#E6DEC8",
        "#A7C788",
        "#101A1D",
        "#ED878B",
        "#101A1D",
        "#425252",
        "#737E73",
        "#A7C788",
        "#D9BE7C",
        "#ED878B",
        "#8AC1B6"
    );

    public static final Palette DYNAMIC_DARK = new Palette(
        null,
        true,
        0xFF000000,
        "#000000",
        "#FFFFFF",
        "#0B0B0B",
        "#0B0B0B",
        "#151515",
        "#8F8F8F",
        "#262626",
        "#FFFFFF",
        "#8A93FF",
        "#000000",
        "#FF6B60",
        "#000000",
        "#262626",
        "#6B6B6B",
        "#05C853",
        "#E8A200",
        "#D93025",
        "#8A93FF"
    );

    public static final Palette DYNAMIC_LIGHT = new Palette(
        null,
        false,
        0xFFFFFFFF,
        "#FFFFFF",
        "#000000",
        "#FAFAFA",
        "#FFFFFF",
        "#F3F3F3",
        "#666666",
        "#E6E6E6",
        "#000000",
        "#0000FF",
        "#FFFFFF",
        "#C5221F",
        "#FFFFFF",
        "#E3E3E3",
        "#8C8C8C",
        "#147A38",
        "#8F5A00",
        "#D93025",
        "#0000B8"
    );

    private static final Map<String, Palette> CURATED_PACKS = Map.of(
        INK_DARK.id(), INK_DARK,
        CRISP_LIGHT.id(), CRISP_LIGHT,
        TOKYO_NIGHT.id(), TOKYO_NIGHT,
        GRUVBOX.id(), GRUVBOX,
        CATPPUCCIN.id(), CATPPUCCIN,
        EVERFOREST.id(), EVERFOREST
    );

    private AlphaThinThemeSync() {}

    /** Content URI for the active Alpha OS theme mode published by {@code AlphaOsSettings}. */
    public static Uri activeThemeUri() {
        return Uri.parse(ACTIVE_THEME_URI_STRING);
    }

    /** Returns the curated pack for {@code rawThemeModeId}, or {@code null} for dynamic/unknown modes. */
    public static Palette curatedPaletteForMode(String rawThemeModeId) {
        if (rawThemeModeId == null) return null;
        String normalized = rawThemeModeId.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty() || "material-you".equals(normalized)) return null;
        return CURATED_PACKS.get(normalized);
    }

    /** Parses the shared {@code alpha.appearance} JSON document into an explicit dark polarity or {@code null} for system. */
    public static Boolean parseAppearanceDark(String rawAppearance) {
        if (rawAppearance == null || rawAppearance.isBlank()) return null;
        try {
            String theme = new JSONObject(rawAppearance).optString("theme", "System");
            if ("Dark".equals(theme)) return Boolean.TRUE;
            if ("Light".equals(theme)) return Boolean.FALSE;
            return null;
        } catch (JSONException ignored) {
            return null;
        }
    }

    /**
     * Resolves the effective thin-app palette from:
     * 1) Core-signed {@code AlphaThemeProvider} curated pack,
     * 2) shared {@code alpha.appearance} JSON preference,
     * 3) system night-mode configuration.
     */
    public static Palette resolve(String rawThemeModeId, String rawAppearance, boolean systemDark) {
        Palette curated = curatedPaletteForMode(rawThemeModeId);
        if (curated != null) return curated;
        Boolean prefDark = parseAppearanceDark(rawAppearance);
        boolean dark = prefDark != null ? prefDark : systemDark;
        return dark ? DYNAMIC_DARK : DYNAMIC_LIGHT;
    }

    /** Returns the active curated pack's dark polarity when a curated pack is active, else {@code requestedDark}. */
    public static boolean effectiveSystemBarDark(Palette curatedPack, boolean requestedDark) {
        return curatedPack != null && curatedPack.isCuratedPack() ? curatedPack.isDark() : requestedDark;
    }

    /** Queries the active theme mode from {@code AlphaOsSettings} only when signed by the Core certificate. */
    public static String queryActiveThemeMode(Context context) {
        if (context == null) return null;
        return readTrustedThemeMode(
            AlphaIpcContract.hasCoreSignature(context, SETTINGS_PACKAGE),
            () -> queryProviderMode(context)
        );
    }

    static String readTrustedThemeMode(boolean coreSignedSettings, Supplier<String> reader) {
        if (!coreSignedSettings || reader == null) return null;
        try {
            String raw = reader.get();
            if (raw == null) return null;
            String trimmed = raw.trim();
            return trimmed.isEmpty() ? null : trimmed;
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private static String queryProviderMode(Context context) {
        try (Cursor cursor = context.getContentResolver().query(
            activeThemeUri(),
            new String[] { COLUMN_THEME_MODE },
            null,
            null,
            null
        )) {
            if (cursor == null || !cursor.moveToFirst()) return null;
            int col = cursor.getColumnIndex(COLUMN_THEME_MODE);
            return cursor.getString(col >= 0 ? col : 0);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    /** Applies resolved native window, system-bar, and WebView theme styling. */
    public static void applyToWindow(Activity activity, WebView webView, Palette palette, boolean injectWebScript) {
        if (activity == null || palette == null) return;
        Window window = activity.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(palette.backgroundColor()));
            View decor = window.getDecorView();
            if (decor != null) {
                decor.setBackgroundColor(palette.backgroundColor());
                WindowInsetsControllerCompat controller = new WindowInsetsControllerCompat(window, decor);
                controller.setAppearanceLightStatusBars(!palette.isDark());
                controller.setAppearanceLightNavigationBars(!palette.isDark());
            }
            applyLegacyBarColors(window, palette.backgroundColor());
        }
        if (webView != null) {
            boolean browser = activity instanceof AlphaBaseActivity app && "browser".equals(app.alphaAppId());
            webView.setBackgroundColor(browser ? Color.TRANSPARENT : palette.backgroundColor());
            if (injectWebScript) {
                webView.evaluateJavascript(buildWebThemeScript(palette), null);
            }
        }
    }

    @SuppressWarnings("deprecation")
    private static void applyLegacyBarColors(Window window, int color) {
        if (Build.VERSION.SDK_INT < 35) {
            window.setStatusBarColor(color);
            window.setNavigationBarColor(color);
        }
    }

    /** Builds the deterministic CSS rule block for a curated Alpha OS theme pack. */
    static String buildCuratedCss(Palette palette) {
        String id = palette.id();
        String scheme = palette.isDark() ? "dark" : "light";
        return ":root[data-alpha-theme=\"" + id + "\"],"
            + ":root.light[data-alpha-theme=\"" + id + "\"],"
            + ":root.dark[data-alpha-theme=\"" + id + "\"]{"
            + "color-scheme:" + scheme + ";"
            + "--background:" + palette.backgroundHex() + ";"
            + "--foreground:" + palette.foregroundHex() + ";"
            + "--card:" + palette.cardHex() + ";"
            + "--card-foreground:" + palette.foregroundHex() + ";"
            + "--popover:" + palette.popoverHex() + ";"
            + "--popover-foreground:" + palette.foregroundHex() + ";"
            + "--primary:" + palette.primaryHex() + ";"
            + "--primary-foreground:" + palette.primaryForegroundHex() + ";"
            + "--secondary:" + palette.secondaryHex() + ";"
            + "--secondary-foreground:" + palette.foregroundHex() + ";"
            + "--muted:" + palette.secondaryHex() + ";"
            + "--muted-foreground:" + palette.mutedForegroundHex() + ";"
            + "--accent:" + palette.accentHex() + ";"
            + "--accent-foreground:" + palette.accentForegroundHex() + ";"
            + "--destructive:" + palette.destructiveHex() + ";"
            + "--destructive-foreground:" + palette.destructiveForegroundHex() + ";"
            + "--border:" + palette.borderHex() + ";"
            + "--input:" + palette.inputHex() + ";"
            + "--ring:" + palette.primaryHex() + ";"
            + "--ok:" + palette.okHex() + ";"
            + "--warn:" + palette.warnHex() + ";"
            + "--status-ok:" + palette.okHex() + ";"
            + "--status-warn:" + palette.warnHex() + ";"
            + "--status-error:" + palette.statusErrorHex() + ";"
            + "--info:" + palette.infoHex() + ";"
            + "--alpha:" + palette.primaryHex() + ";"
            + "--alpha-foreground:" + palette.primaryForegroundHex() + ";"
            + "}";
    }

    /** Builds the WebView JavaScript snippet syncing curated pack CSS tokens or clearing back to dynamic mode. */
    public static String buildWebThemeScript(Palette palette) {
        if (palette == null || !palette.isCuratedPack()) {
            boolean isDark = palette != null && palette.isDark();
            return "(() => { const root = document.documentElement; if (!root) return;"
                + " const existing = document.getElementById(" + JSONObject.quote(STYLE_ELEMENT_ID) + ");"
                + " const hadPack = Boolean(existing) || root.hasAttribute('data-alpha-theme');"
                + " if (existing) existing.remove();"
                + " root.removeAttribute('data-alpha-theme');"
                + " root.style.removeProperty('color-scheme');"
                + " root.style.removeProperty('background-color');"
                + " if (hadPack) {"
                + " root.classList.toggle('dark', " + isDark + ");"
                + " root.classList.toggle('light', " + (!isDark) + "); }"
                + " window.dispatchEvent(new CustomEvent('alpha-theme-change', { detail: { themeId: null, isDark: "
                + isDark + " } })); })()";
        }
        String css = buildCuratedCss(palette);
        String scheme = palette.isDark() ? "dark" : "light";
        return "(() => { const root = document.documentElement; if (!root) return;"
            + " let style = document.getElementById(" + JSONObject.quote(STYLE_ELEMENT_ID) + ");"
            + " if (!style) { style = document.createElement('style'); style.id = "
            + JSONObject.quote(STYLE_ELEMENT_ID) + "; (document.head || root).appendChild(style); }"
            + " style.textContent = " + JSONObject.quote(css) + ";"
            + " root.dataset.alphaTheme = " + JSONObject.quote(palette.id()) + ";"
            + " root.style.colorScheme = " + JSONObject.quote(scheme) + ";"
            + " if (!root.hasAttribute('data-alpha-surface-overlay')) {"
            + " root.style.backgroundColor = " + JSONObject.quote(palette.backgroundHex()) + "; }"
            + " root.classList.toggle('dark', " + palette.isDark() + ");"
            + " root.classList.toggle('light', " + (!palette.isDark()) + ");"
            + " window.dispatchEvent(new CustomEvent('alpha-theme-change', { detail: { themeId: "
            + JSONObject.quote(palette.id()) + ", isDark: " + palette.isDark() + " } })); })()";
    }
}

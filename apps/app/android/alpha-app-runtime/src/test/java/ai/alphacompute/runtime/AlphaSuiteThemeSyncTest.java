package ai.alphacompute.runtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;

public final class AlphaSuiteThemeSyncTest {
    @Test public void curatedPaletteLookupMatchesAllSixPacksAndIgnoresMaterialYou() {
        assertEquals(AlphaSuiteThemeSync.INK_DARK, AlphaSuiteThemeSync.curatedPaletteForMode("ink-dark"));
        assertEquals(AlphaSuiteThemeSync.CRISP_LIGHT, AlphaSuiteThemeSync.curatedPaletteForMode(" CRISP-LIGHT "));
        assertEquals(AlphaSuiteThemeSync.TOKYO_NIGHT, AlphaSuiteThemeSync.curatedPaletteForMode("tokyo-night"));
        assertEquals(AlphaSuiteThemeSync.GRUVBOX, AlphaSuiteThemeSync.curatedPaletteForMode("gruvbox"));
        assertEquals(AlphaSuiteThemeSync.CATPPUCCIN, AlphaSuiteThemeSync.curatedPaletteForMode("catppuccin"));
        assertEquals(AlphaSuiteThemeSync.EVERFOREST, AlphaSuiteThemeSync.curatedPaletteForMode("everforest"));

        assertNull(AlphaSuiteThemeSync.curatedPaletteForMode("material-you"));
        assertNull(AlphaSuiteThemeSync.curatedPaletteForMode(""));
        assertNull(AlphaSuiteThemeSync.curatedPaletteForMode(null));
        assertNull(AlphaSuiteThemeSync.curatedPaletteForMode("unknown-pack"));

        for (String darkId : List.of("ink-dark", "tokyo-night", "gruvbox", "catppuccin", "everforest")) {
            AlphaSuiteThemeSync.Palette palette = AlphaSuiteThemeSync.curatedPaletteForMode(darkId);
            assertTrue(palette.isDark());
            assertTrue(palette.isCuratedPack());
        }
        assertFalse(AlphaSuiteThemeSync.CRISP_LIGHT.isDark());
        assertTrue(AlphaSuiteThemeSync.CRISP_LIGHT.isCuratedPack());
    }

    @Test public void resolvePrioritizesCuratedPackOverAppearancePreferenceAndSystemMode() {
        AlphaSuiteThemeSync.Palette tokyoOverLight = AlphaSuiteThemeSync.resolve(
            "tokyo-night",
            "{\"theme\":\"Light\"}",
            false
        );
        assertEquals(AlphaSuiteThemeSync.TOKYO_NIGHT, tokyoOverLight);
        assertEquals(0xFF161925, tokyoOverLight.backgroundColor());
        assertTrue(tokyoOverLight.isDark());

        AlphaSuiteThemeSync.Palette crispOverDark = AlphaSuiteThemeSync.resolve(
            "crisp-light",
            "{\"theme\":\"Dark\"}",
            true
        );
        assertEquals(AlphaSuiteThemeSync.CRISP_LIGHT, crispOverDark);
        assertEquals(0xFFFFFFFF, crispOverDark.backgroundColor());
        assertFalse(crispOverDark.isDark());
    }

    @Test public void resolveFallsBackToAppearancePreferenceThenSystemNightModeWhenDynamicOrAbsent() {
        AlphaSuiteThemeSync.Palette prefDark = AlphaSuiteThemeSync.resolve("material-you", "{\"theme\":\"Dark\"}", false);
        assertEquals(AlphaSuiteThemeSync.DYNAMIC_DARK, prefDark);
        assertFalse(prefDark.isCuratedPack());
        assertTrue(prefDark.isDark());

        AlphaSuiteThemeSync.Palette prefLight = AlphaSuiteThemeSync.resolve(null, "{\"theme\":\"Light\"}", true);
        assertEquals(AlphaSuiteThemeSync.DYNAMIC_LIGHT, prefLight);
        assertFalse(prefLight.isCuratedPack());
        assertFalse(prefLight.isDark());

        AlphaSuiteThemeSync.Palette systemDark = AlphaSuiteThemeSync.resolve("material-you", "{\"theme\":\"System\"}", true);
        assertEquals(AlphaSuiteThemeSync.DYNAMIC_DARK, systemDark);
        assertTrue(systemDark.isDark());

        AlphaSuiteThemeSync.Palette malformedFallback = AlphaSuiteThemeSync.resolve(null, "{bad-json", true);
        assertEquals(AlphaSuiteThemeSync.DYNAMIC_DARK, malformedFallback);

        AlphaSuiteThemeSync.Palette systemLight = AlphaSuiteThemeSync.resolve(null, null, false);
        assertEquals(AlphaSuiteThemeSync.DYNAMIC_LIGHT, systemLight);
        assertFalse(systemLight.isDark());
    }

    @Test public void readTrustedThemeModeRefusesUntrustedSettingsPackage() {
        AtomicBoolean called = new AtomicBoolean(false);
        String untrusted = AlphaSuiteThemeSync.readTrustedThemeMode(false, () -> {
            called.set(true);
            return "tokyo-night";
        });
        assertNull(untrusted);
        assertFalse(called.get());

        String trusted = AlphaSuiteThemeSync.readTrustedThemeMode(true, () -> "  tokyo-night  ");
        assertEquals("tokyo-night", trusted);

        String throwing = AlphaSuiteThemeSync.readTrustedThemeMode(true, () -> {
            throw new SecurityException("denied");
        });
        assertNull(throwing);
    }

    @Test public void buildWebThemeScriptInjectsCuratedTokensAndClearsOnDynamicMode() {
        String tokyoScript = AlphaSuiteThemeSync.buildWebThemeScript(AlphaSuiteThemeSync.TOKYO_NIGHT);
        assertTrue(tokyoScript.contains(AlphaSuiteThemeSync.STYLE_ELEMENT_ID));
        assertTrue(tokyoScript.contains("tokyo-night"));
        assertTrue(tokyoScript.contains(":root.light[data-alpha-theme=\\\"tokyo-night\\\"]"));
        assertTrue(tokyoScript.contains("--background:#161925"));
        assertTrue(tokyoScript.contains("--primary:#7AA8FE"));
        assertTrue(tokyoScript.contains("data-alpha-surface-overlay"));
        assertTrue(tokyoScript.contains("root.classList.toggle('dark', true)"));
        assertTrue(tokyoScript.contains("root.classList.toggle('light', false)"));
        assertTrue(tokyoScript.contains("alpha-theme-change"));

        String dynamicDarkScript = AlphaSuiteThemeSync.buildWebThemeScript(AlphaSuiteThemeSync.DYNAMIC_DARK);
        assertTrue(dynamicDarkScript.contains("const hadPack = Boolean(existing) || root.hasAttribute('data-alpha-theme')"));
        assertTrue(dynamicDarkScript.contains("if (existing) existing.remove()"));
        assertTrue(dynamicDarkScript.contains("root.removeAttribute('data-alpha-theme')"));
        assertTrue(dynamicDarkScript.contains("root.style.removeProperty('background-color')"));
        assertTrue(dynamicDarkScript.contains("if (hadPack) { root.classList.toggle('dark', true); root.classList.toggle('light', false); }"));
        assertTrue(dynamicDarkScript.contains("themeId: null, isDark: true"));

        String dynamicLightScript = AlphaSuiteThemeSync.buildWebThemeScript(AlphaSuiteThemeSync.DYNAMIC_LIGHT);
        assertTrue(dynamicLightScript.contains("if (hadPack) { root.classList.toggle('dark', false); root.classList.toggle('light', true); }"));
        assertTrue(dynamicLightScript.contains("themeId: null, isDark: false"));
    }

    @Test public void effectiveSystemBarDarkOverridesWithCuratedPackAndPassesThroughDynamic() {
        assertTrue(AlphaSuiteThemeSync.effectiveSystemBarDark(AlphaSuiteThemeSync.TOKYO_NIGHT, false));
        assertTrue(AlphaSuiteThemeSync.effectiveSystemBarDark(AlphaSuiteThemeSync.INK_DARK, false));
        assertFalse(AlphaSuiteThemeSync.effectiveSystemBarDark(AlphaSuiteThemeSync.CRISP_LIGHT, true));
        assertFalse(AlphaSuiteThemeSync.effectiveSystemBarDark(AlphaSuiteThemeSync.DYNAMIC_DARK, false));
        assertTrue(AlphaSuiteThemeSync.effectiveSystemBarDark(AlphaSuiteThemeSync.DYNAMIC_LIGHT, true));
        assertTrue(AlphaSuiteThemeSync.effectiveSystemBarDark(null, true));
        assertFalse(AlphaSuiteThemeSync.effectiveSystemBarDark(null, false));
    }

    @Test public void curatedPalettesMatchOpaqueBackgroundColorsAndHexFormat() {
        for (String id : List.of("ink-dark", "crisp-light", "tokyo-night", "gruvbox", "catppuccin", "everforest")) {
            AlphaSuiteThemeSync.Palette palette = AlphaSuiteThemeSync.curatedPaletteForMode(id);
            int expectedArgb = (int) (0xFF000000L | Long.parseLong(palette.backgroundHex().substring(1), 16));
            assertEquals(expectedArgb, palette.backgroundColor());
            assertTrue(palette.backgroundHex().matches("^#[0-9A-F]{6}$"));
            assertTrue(palette.primaryHex().matches("^#[0-9A-F]{6}$"));
            assertTrue(AlphaSuiteThemeSync.buildCuratedCss(palette).contains("--background:" + palette.backgroundHex()));
        }
    }
}

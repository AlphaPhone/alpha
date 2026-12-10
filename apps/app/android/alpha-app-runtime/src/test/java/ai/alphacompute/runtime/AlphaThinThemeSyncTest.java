package ai.alphacompute.runtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;

public final class AlphaThinThemeSyncTest {
    @Test public void curatedPaletteLookupMatchesAllSixPacksAndIgnoresMaterialYou() {
        assertEquals(AlphaThinThemeSync.INK_DARK, AlphaThinThemeSync.curatedPaletteForMode("ink-dark"));
        assertEquals(AlphaThinThemeSync.CRISP_LIGHT, AlphaThinThemeSync.curatedPaletteForMode(" CRISP-LIGHT "));
        assertEquals(AlphaThinThemeSync.TOKYO_NIGHT, AlphaThinThemeSync.curatedPaletteForMode("tokyo-night"));
        assertEquals(AlphaThinThemeSync.GRUVBOX, AlphaThinThemeSync.curatedPaletteForMode("gruvbox"));
        assertEquals(AlphaThinThemeSync.CATPPUCCIN, AlphaThinThemeSync.curatedPaletteForMode("catppuccin"));
        assertEquals(AlphaThinThemeSync.EVERFOREST, AlphaThinThemeSync.curatedPaletteForMode("everforest"));

        assertNull(AlphaThinThemeSync.curatedPaletteForMode("material-you"));
        assertNull(AlphaThinThemeSync.curatedPaletteForMode(""));
        assertNull(AlphaThinThemeSync.curatedPaletteForMode(null));
        assertNull(AlphaThinThemeSync.curatedPaletteForMode("unknown-pack"));

        for (String darkId : List.of("ink-dark", "tokyo-night", "gruvbox", "catppuccin", "everforest")) {
            AlphaThinThemeSync.Palette palette = AlphaThinThemeSync.curatedPaletteForMode(darkId);
            assertTrue(palette.isDark());
            assertTrue(palette.isCuratedPack());
        }
        assertFalse(AlphaThinThemeSync.CRISP_LIGHT.isDark());
        assertTrue(AlphaThinThemeSync.CRISP_LIGHT.isCuratedPack());
    }

    @Test public void resolvePrioritizesCuratedPackOverAppearancePreferenceAndSystemMode() {
        AlphaThinThemeSync.Palette tokyoOverLight = AlphaThinThemeSync.resolve(
            "tokyo-night",
            "{\"theme\":\"Light\"}",
            false
        );
        assertEquals(AlphaThinThemeSync.TOKYO_NIGHT, tokyoOverLight);
        assertEquals(0xFF161925, tokyoOverLight.backgroundColor());
        assertTrue(tokyoOverLight.isDark());

        AlphaThinThemeSync.Palette crispOverDark = AlphaThinThemeSync.resolve(
            "crisp-light",
            "{\"theme\":\"Dark\"}",
            true
        );
        assertEquals(AlphaThinThemeSync.CRISP_LIGHT, crispOverDark);
        assertEquals(0xFFFFFFFF, crispOverDark.backgroundColor());
        assertFalse(crispOverDark.isDark());
    }

    @Test public void resolveFallsBackToAppearancePreferenceThenSystemNightModeWhenDynamicOrAbsent() {
        AlphaThinThemeSync.Palette prefDark = AlphaThinThemeSync.resolve("material-you", "{\"theme\":\"Dark\"}", false);
        assertEquals(AlphaThinThemeSync.DYNAMIC_DARK, prefDark);
        assertFalse(prefDark.isCuratedPack());
        assertTrue(prefDark.isDark());

        AlphaThinThemeSync.Palette prefLight = AlphaThinThemeSync.resolve(null, "{\"theme\":\"Light\"}", true);
        assertEquals(AlphaThinThemeSync.DYNAMIC_LIGHT, prefLight);
        assertFalse(prefLight.isCuratedPack());
        assertFalse(prefLight.isDark());

        AlphaThinThemeSync.Palette systemDark = AlphaThinThemeSync.resolve("material-you", "{\"theme\":\"System\"}", true);
        assertEquals(AlphaThinThemeSync.DYNAMIC_DARK, systemDark);
        assertTrue(systemDark.isDark());

        AlphaThinThemeSync.Palette malformedFallback = AlphaThinThemeSync.resolve(null, "{bad-json", true);
        assertEquals(AlphaThinThemeSync.DYNAMIC_DARK, malformedFallback);

        AlphaThinThemeSync.Palette systemLight = AlphaThinThemeSync.resolve(null, null, false);
        assertEquals(AlphaThinThemeSync.DYNAMIC_LIGHT, systemLight);
        assertFalse(systemLight.isDark());
    }

    @Test public void readTrustedThemeModeRefusesUntrustedSettingsPackage() {
        AtomicBoolean called = new AtomicBoolean(false);
        String untrusted = AlphaThinThemeSync.readTrustedThemeMode(false, () -> {
            called.set(true);
            return "tokyo-night";
        });
        assertNull(untrusted);
        assertFalse(called.get());

        String trusted = AlphaThinThemeSync.readTrustedThemeMode(true, () -> "  tokyo-night  ");
        assertEquals("tokyo-night", trusted);

        String throwing = AlphaThinThemeSync.readTrustedThemeMode(true, () -> {
            throw new SecurityException("denied");
        });
        assertNull(throwing);
    }

    @Test public void buildWebThemeScriptInjectsCuratedTokensAndClearsOnDynamicMode() {
        String tokyoScript = AlphaThinThemeSync.buildWebThemeScript(AlphaThinThemeSync.TOKYO_NIGHT);
        assertTrue(tokyoScript.contains(AlphaThinThemeSync.STYLE_ELEMENT_ID));
        assertTrue(tokyoScript.contains("tokyo-night"));
        assertTrue(tokyoScript.contains(":root.light[data-alpha-theme=\\\"tokyo-night\\\"]"));
        assertTrue(tokyoScript.contains("--background:#161925"));
        assertTrue(tokyoScript.contains("--primary:#7AA8FE"));
        assertTrue(tokyoScript.contains("data-alpha-surface-overlay"));
        assertTrue(tokyoScript.contains("root.classList.toggle('dark', true)"));
        assertTrue(tokyoScript.contains("root.classList.toggle('light', false)"));
        assertTrue(tokyoScript.contains("alpha-theme-change"));

        String dynamicDarkScript = AlphaThinThemeSync.buildWebThemeScript(AlphaThinThemeSync.DYNAMIC_DARK);
        assertTrue(dynamicDarkScript.contains("const hadPack = Boolean(existing) || root.hasAttribute('data-alpha-theme')"));
        assertTrue(dynamicDarkScript.contains("if (existing) existing.remove()"));
        assertTrue(dynamicDarkScript.contains("root.removeAttribute('data-alpha-theme')"));
        assertTrue(dynamicDarkScript.contains("root.style.removeProperty('background-color')"));
        assertTrue(dynamicDarkScript.contains("if (hadPack) { root.classList.toggle('dark', true); root.classList.toggle('light', false); }"));
        assertTrue(dynamicDarkScript.contains("themeId: null, isDark: true"));

        String dynamicLightScript = AlphaThinThemeSync.buildWebThemeScript(AlphaThinThemeSync.DYNAMIC_LIGHT);
        assertTrue(dynamicLightScript.contains("if (hadPack) { root.classList.toggle('dark', false); root.classList.toggle('light', true); }"));
        assertTrue(dynamicLightScript.contains("themeId: null, isDark: false"));
    }

    @Test public void effectiveSystemBarDarkOverridesWithCuratedPackAndPassesThroughDynamic() {
        assertTrue(AlphaThinThemeSync.effectiveSystemBarDark(AlphaThinThemeSync.TOKYO_NIGHT, false));
        assertTrue(AlphaThinThemeSync.effectiveSystemBarDark(AlphaThinThemeSync.INK_DARK, false));
        assertFalse(AlphaThinThemeSync.effectiveSystemBarDark(AlphaThinThemeSync.CRISP_LIGHT, true));
        assertFalse(AlphaThinThemeSync.effectiveSystemBarDark(AlphaThinThemeSync.DYNAMIC_DARK, false));
        assertTrue(AlphaThinThemeSync.effectiveSystemBarDark(AlphaThinThemeSync.DYNAMIC_LIGHT, true));
        assertTrue(AlphaThinThemeSync.effectiveSystemBarDark(null, true));
        assertFalse(AlphaThinThemeSync.effectiveSystemBarDark(null, false));
    }

    @Test public void curatedPalettesMatchOpaqueBackgroundColorsAndHexFormat() {
        for (String id : List.of("ink-dark", "crisp-light", "tokyo-night", "gruvbox", "catppuccin", "everforest")) {
            AlphaThinThemeSync.Palette palette = AlphaThinThemeSync.curatedPaletteForMode(id);
            int expectedArgb = (int) (0xFF000000L | Long.parseLong(palette.backgroundHex().substring(1), 16));
            assertEquals(expectedArgb, palette.backgroundColor());
            assertTrue(palette.backgroundHex().matches("^#[0-9A-F]{6}$"));
            assertTrue(palette.primaryHex().matches("^#[0-9A-F]{6}$"));
            assertTrue(AlphaThinThemeSync.buildCuratedCss(palette).contains("--background:" + palette.backgroundHex()));
        }
        assertEquals("#FFFFFF", AlphaThinThemeSync.INK_DARK.primaryHex());
        assertEquals("#FFFFFF", AlphaThinThemeSync.INK_DARK.infoHex());
        assertEquals("#FFFFFF", AlphaThinThemeSync.DYNAMIC_DARK.primaryHex());
        assertEquals("#FFFFFF", AlphaThinThemeSync.DYNAMIC_DARK.infoHex());
        String inkCss = AlphaThinThemeSync.buildCuratedCss(AlphaThinThemeSync.INK_DARK);
        assertTrue(inkCss.contains("--primary:#FFFFFF"));
        assertTrue(inkCss.contains("--alpha:#0000FF"));
        assertTrue(inkCss.contains("--alpha-foreground:#FFFFFF"));
    }
}

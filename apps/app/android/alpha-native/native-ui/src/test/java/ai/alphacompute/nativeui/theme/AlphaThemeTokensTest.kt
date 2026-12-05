package ai.alphacompute.nativeui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlphaThemeTokensTest {
    @Test
    fun materialYouIsStockDefaultAndSixCuratedPacksAreRegistered() {
        assertEquals(AlphaThemeMode.MaterialYou, AlphaThemeMode.Default)
        assertEquals(6, AlphaThemeMode.CuratedPacks.size)
        assertEquals(
            listOf("ink-dark", "crisp-light", "tokyo-night", "gruvbox", "catppuccin", "everforest"),
            AlphaThemeMode.CuratedPacks.map { it.id },
        )
        assertNull(AlphaThemeRegistry.paletteFor(AlphaThemeMode.MaterialYou))
        assertEquals(AlphaThemeMode.TokyoNight, AlphaThemeMode.fromId("TOKYO-NIGHT"))
        assertNull(AlphaThemeMode.fromId("unknown-pack"))
    }

    @Test
    fun curatedPalettesMatchCatalogOklchHexTokensExactly() {
        assertEquals("#000000", AlphaThemeRegistry.InkDark.backgroundHex)
        assertEquals("#8A93FF", AlphaThemeRegistry.InkDark.primaryHex)
        assertEquals("8A93FF", AlphaThemeRegistry.InkDark.seedHex)

        assertEquals("#FFFFFF", AlphaThemeRegistry.CrispLight.backgroundHex)
        assertEquals("#0000FF", AlphaThemeRegistry.CrispLight.primaryHex)
        assertFalse(AlphaThemeRegistry.CrispLight.isDark)

        assertEquals("#161925", AlphaThemeRegistry.TokyoNight.backgroundHex)
        assertEquals("#1E2333", AlphaThemeRegistry.TokyoNight.cardHex)
        assertEquals("#7AA8FE", AlphaThemeRegistry.TokyoNight.primaryHex)

        assertEquals("#23201C", AlphaThemeRegistry.Gruvbox.backgroundHex)
        assertEquals("#F1BA44", AlphaThemeRegistry.Gruvbox.primaryHex)

        assertEquals("#1C1D29", AlphaThemeRegistry.Catppuccin.backgroundHex)
        assertEquals("#CCA6FC", AlphaThemeRegistry.Catppuccin.primaryHex)

        assertEquals("#1B2527", AlphaThemeRegistry.Everforest.backgroundHex)
        assertEquals("#A7C788", AlphaThemeRegistry.Everforest.primaryHex)
    }

    @Test
    fun everyCuratedPackPassesWcagContrastAndExposesAllFourRroTargets() {
        for (palette in AlphaThemeRegistry.allCuratedPalettes) {
            val fgBg = AlphaThemeRegistry.contrastRatio(palette.foregroundHex, palette.backgroundHex)
            assertTrue("${palette.mode.id} fg/bg contrast $fgBg < 7.0", fgBg >= 7.0)

            val fgCard = AlphaThemeRegistry.contrastRatio(palette.foregroundHex, palette.settingsCardSurfaceHex)
            assertTrue("${palette.mode.id} fg/card contrast $fgCard < 7.0", fgCard >= 7.0)

            val mutedBg = AlphaThemeRegistry.contrastRatio(palette.mutedForegroundHex, palette.settingsCardSurfaceHex)
            assertTrue("${palette.mode.id} muted/card contrast $mutedBg < 4.5", mutedBg >= 4.5)

            val primaryOnPrimary = AlphaThemeRegistry.contrastRatio(palette.primaryForegroundHex, palette.primaryHex)
            assertTrue("${palette.mode.id} primaryFg/primary contrast $primaryOnPrimary < 4.5", primaryOnPrimary >= 4.5)

            val primaryBg = AlphaThemeRegistry.contrastRatio(palette.primaryHex, palette.backgroundHex)
            assertTrue("${palette.mode.id} primary/bg contrast $primaryBg < 4.5", primaryBg >= 4.5)

            val overlays = palette.overlays.allPackages
            assertEquals(4, overlays.size)
            assertTrue(overlays[0].endsWith(".framework"))
            assertTrue(overlays[1].endsWith(".systemui"))
            assertTrue(overlays[2].endsWith(".launcher3"))
            assertTrue(overlays[3].endsWith(".settings"))
            assertNotNull(AlphaThemeRegistry.paletteFor(palette.mode))
        }
    }

    @Test
    fun material3ColorSchemeAndDarkPolarityResolveCleanly() {
        assertTrue(resolveIsDarkTheme(AlphaThemeMode.MaterialYou, systemDarkTheme = true))
        assertFalse(resolveIsDarkTheme(AlphaThemeMode.MaterialYou, systemDarkTheme = false))
        assertTrue(resolveIsDarkTheme(AlphaThemeMode.TokyoNight, systemDarkTheme = false))
        assertFalse(resolveIsDarkTheme(AlphaThemeMode.CrispLight, systemDarkTheme = true))

        val tokyoScheme = AlphaThemeRegistry.TokyoNight.toMaterial3ColorScheme()
        assertEquals(hexColor("#161925"), tokyoScheme.background)
        assertEquals(hexColor("#7AA8FE"), tokyoScheme.primary)
        assertEquals(hexColor("#1E2333"), tokyoScheme.surfaceContainer)

        val crispScheme = AlphaThemeRegistry.CrispLight.toMaterial3ColorScheme()
        assertEquals(hexColor("#F3F3F3"), crispScheme.background)
        assertEquals(hexColor("#0000FF"), crispScheme.primary)
        assertEquals(hexColor("#FFFFFF"), crispScheme.surfaceBright)
    }
}

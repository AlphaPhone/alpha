package ai.alphacompute.nativeui.theme

import java.util.Locale
import ai.alphacompute.nativeui.components.readableStatusText
import androidx.compose.ui.graphics.luminance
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
        assertEquals("#FFFFFF", AlphaThemeRegistry.InkDark.primaryHex)
        assertEquals("FFFFFF", AlphaThemeRegistry.InkDark.seedHex)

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
    fun smallStatusLabelsHaveReadableContrastOnEveryCuratedSurface() {
        for (palette in AlphaThemeRegistry.allCuratedPalettes) {
            val scheme = palette.toMaterial3ColorScheme()
            val colors = resolveAlphaSemanticColors(palette.mode, palette.isDark, scheme)
            for ((ink, surface) in listOf(
                scheme.onSurfaceVariant to scheme.surfaceContainerHighest,
                scheme.onPrimaryContainer to scheme.primaryContainer,
                colors.ok to colors.okContainer,
                colors.warn to colors.warnContainer,
                colors.error to colors.errorContainer,
            )) {
                val actual = readableStatusText(ink, surface)
                fun contrast(color: androidx.compose.ui.graphics.Color): Float {
                    val a = color.luminance()
                    val b = surface.luminance()
                    return (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
                }
                assertTrue(palette.mode.id, contrast(actual) >= 4.5f)
                if (contrast(ink) >= 4.5f) assertEquals(ink, actual)
            }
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

    @Test
    fun themeContractRequiresTheSignedSettingsProvider() {
        val trusted = android.content.pm.PackageManager.SIGNATURE_MATCH
        assertTrue(AlphaThemeContract.acceptsProvider(AlphaThemeContract.SETTINGS_PACKAGE, trusted))
        assertFalse(AlphaThemeContract.acceptsProvider(AlphaThemeContract.SETTINGS_PACKAGE, android.content.pm.PackageManager.SIGNATURE_NO_MATCH))
        assertFalse(AlphaThemeContract.acceptsProvider("another.package", trusted))
        assertFalse(AlphaThemeContract.acceptsProvider(null, trusted))
    }

    @Test
    fun themeContractMatchesActivePathAndParsesModesWithSafeFallback() {
        assertEquals(
            "content://ai.alphacompute.os.settings.theme/active",
            AlphaThemeContract.ACTIVE_THEME_URI_STRING,
        )
        assertTrue(AlphaThemeContract.matchesActiveThemePath("/active"))
        assertTrue(AlphaThemeContract.matchesActiveThemePath("active"))
        assertTrue(AlphaThemeContract.matchesActiveThemePath(" /active/ "))
        assertFalse(AlphaThemeContract.matchesActiveThemePath(null))
        assertFalse(AlphaThemeContract.matchesActiveThemePath(""))
        assertFalse(AlphaThemeContract.matchesActiveThemePath("/other"))
        assertFalse(AlphaThemeContract.matchesActiveThemePath("/active/extra"))

        assertEquals(AlphaThemeMode.TokyoNight, AlphaThemeContract.parseThemeMode("tokyo-night"))
        assertEquals(AlphaThemeMode.InkDark, AlphaThemeContract.parseThemeMode(" INK-DARK "))
        assertEquals(AlphaThemeMode.MaterialYou, AlphaThemeContract.parseThemeMode(null))
        assertEquals(AlphaThemeMode.MaterialYou, AlphaThemeContract.parseThemeMode(""))
        assertEquals(AlphaThemeMode.MaterialYou, AlphaThemeContract.parseThemeMode("does-not-exist"))
        assertEquals(
            AlphaThemeMode.CrispLight,
            AlphaThemeContract.parseThemeMode("unknown", fallback = AlphaThemeMode.CrispLight),
        )
    }

    @Test
    fun themeSyncReaderResolvesCuratedPacksAndFallsBackOnErrorOrUnset() {
        for (mode in AlphaThemeMode.entries) {
            val resolved = AlphaThemeSync.readActiveThemeMode(
                reader = AlphaThemeSync.ThemeModeReader { mode.id },
            )
            assertEquals(mode, resolved)
        }

        assertEquals(
            AlphaThemeMode.MaterialYou,
            AlphaThemeSync.readActiveThemeMode(reader = AlphaThemeSync.ThemeModeReader { null }),
        )
        assertEquals(
            AlphaThemeMode.MaterialYou,
            AlphaThemeSync.readActiveThemeMode(
                reader = AlphaThemeSync.ThemeModeReader { throw SecurityException("provider unavailable") },
            ),
        )
    }

    @Test
    fun semanticColorsMatchCuratedPalettesAndMaterialYouFallback() {
        val tokyoScheme = AlphaThemeRegistry.TokyoNight.toMaterial3ColorScheme()
        val tokyoSemantic = resolveAlphaSemanticColors(
            themeMode = AlphaThemeMode.TokyoNight,
            systemDarkTheme = false,
            colorScheme = tokyoScheme,
        )
        assertTrue(tokyoSemantic.isDark)
        assertEquals(hexColor("#161925"), tokyoSemantic.screenSurface)
        assertEquals(hexColor("#1E2333"), tokyoSemantic.cardSurface)
        assertEquals(hexColor("#97CD79"), tokyoSemantic.ok)

        val crispScheme = AlphaThemeRegistry.CrispLight.toMaterial3ColorScheme()
        val crispSemantic = resolveAlphaSemanticColors(
            themeMode = AlphaThemeMode.CrispLight,
            systemDarkTheme = true,
            colorScheme = crispScheme,
        )
        assertFalse(crispSemantic.isDark)
        assertEquals(hexColor("#F3F3F3"), crispSemantic.screenSurface)
        assertEquals(hexColor("#FFFFFF"), crispSemantic.cardSurface)

        val dynamicLightSemantic = resolveAlphaSemanticColors(
            themeMode = AlphaThemeMode.MaterialYou,
            systemDarkTheme = false,
            colorScheme = crispScheme,
        )
        assertFalse(dynamicLightSemantic.isDark)
        assertEquals(crispScheme.surfaceContainer, dynamicLightSemantic.screenSurface)
        assertEquals(crispScheme.surfaceBright, dynamicLightSemantic.cardSurface)
    }

    @Test
    fun localeRootInvarianceAndStrictHexArgbValidation() {
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals(AlphaThemeMode.InkDark, AlphaThemeMode.fromId("INK-DARK"))
            assertEquals(AlphaThemeMode.CrispLight, AlphaThemeMode.fromId("CRISP-LIGHT"))
            assertEquals("FFFFFF", AlphaThemeRegistry.InkDark.seedHex)
            assertEquals("7AA8FE", AlphaThemeRegistry.TokyoNight.seedHex)
        } finally {
            Locale.setDefault(originalLocale)
        }

        assertEquals(0xFF161925L, AlphaThemeRegistry.parseHexArgb("#161925"))
        for (badHex in listOf("-12345", "+12345", "#-12345", "#12345", "#1234567", "#12345G", "")) {
            val rejected = runCatching { AlphaThemeRegistry.parseHexArgb(badHex) }.isFailure
            assertTrue("Expected parseHexArgb to reject '$badHex'", rejected)
        }
    }
}

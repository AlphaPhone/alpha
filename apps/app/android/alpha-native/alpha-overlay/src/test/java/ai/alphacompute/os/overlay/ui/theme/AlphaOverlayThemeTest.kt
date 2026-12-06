package ai.alphacompute.os.overlay.ui.theme

import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.AlphaThemeRegistry
import ai.alphacompute.nativeui.theme.hexColor
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlphaOverlayThemeTest {
    @Test
    fun curatedPacksSyncOverlayColorSchemeAndStatusColors() {
        for (palette in AlphaThemeRegistry.allCuratedPalettes) {
            val resolved = resolveAlphaOverlayTheme(
                themeMode = palette.mode,
                systemDarkTheme = !palette.isDark,
                dynamicColor = true,
            )
            assertEquals(palette.isDark, resolved.isDark)
            assertEquals(hexColor(palette.settingsCanvasHex), resolved.colorScheme.background)
            assertEquals(hexColor(palette.primaryHex), resolved.colorScheme.primary)
            assertEquals(hexColor(palette.okHex), resolved.statusColors.verified)
            assertEquals(hexColor(palette.okHex), resolved.statusColors.liveDot)
            assertEquals(hexColor(palette.warnHex), resolved.statusColors.caution)
        }
    }

    @Test
    fun materialYouFollowsSystemDarkLightAndDynamicSchemeWhenAvailable() {
        val dynamicDark = darkColorScheme(primary = Color(0xFF223344))
        val dynamicLight = lightColorScheme(primary = Color(0xFF556677))

        val darkDynamic = resolveAlphaOverlayTheme(
            themeMode = AlphaThemeMode.MaterialYou,
            systemDarkTheme = true,
            dynamicColor = true,
            dynamicColorSchemeProvider = { dark -> if (dark) dynamicDark else dynamicLight },
        )
        assertTrue(darkDynamic.isDark)
        assertEquals(Color(0xFF223344), darkDynamic.colorScheme.primary)
        assertEquals(Color(0xFF4ADE80), darkDynamic.statusColors.verified)

        val lightDynamic = resolveAlphaOverlayTheme(
            themeMode = AlphaThemeMode.MaterialYou,
            systemDarkTheme = false,
            dynamicColor = true,
            dynamicColorSchemeProvider = { dark -> if (dark) dynamicDark else dynamicLight },
        )
        assertFalse(lightDynamic.isDark)
        assertEquals(Color(0xFF556677), lightDynamic.colorScheme.primary)
        assertEquals(Color(0xFF15803D), lightDynamic.statusColors.verified)

        val darkFallback = resolveAlphaOverlayTheme(
            themeMode = AlphaThemeMode.MaterialYou,
            systemDarkTheme = true,
            dynamicColor = false,
        )
        assertTrue(darkFallback.isDark)
        assertEquals(Color(0xFF8CA4FF), darkFallback.colorScheme.primary)

        val lightFallback = resolveAlphaOverlayTheme(
            themeMode = AlphaThemeMode.MaterialYou,
            systemDarkTheme = false,
            dynamicColor = false,
        )
        assertFalse(lightFallback.isDark)
        assertEquals(Color(0xFF2952CC), lightFallback.colorScheme.primary)
    }
}

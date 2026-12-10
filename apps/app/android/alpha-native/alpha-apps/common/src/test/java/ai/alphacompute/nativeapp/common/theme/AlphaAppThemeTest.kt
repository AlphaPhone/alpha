package ai.alphacompute.nativeapp.common.theme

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

class AlphaAppThemeTest {
    @Test
    fun curatedPacksApplyCanonicalPaletteAndOverrideSystemPolarity() {
        for (palette in AlphaThemeRegistry.allCuratedPalettes) {
            val resolvedOnLight = resolveAlphaAppTheme(
                themeMode = palette.mode,
                systemDarkTheme = false,
                dynamicColor = true,
            )
            assertEquals(palette.isDark, resolvedOnLight.isDark)
            assertEquals(hexColor(palette.settingsCanvasHex), resolvedOnLight.colorScheme.background)
            assertEquals(hexColor(palette.primaryHex), resolvedOnLight.colorScheme.primary)

            val resolvedOnDark = resolveAlphaAppTheme(
                themeMode = palette.mode,
                systemDarkTheme = true,
                dynamicColor = true,
            )
            assertEquals(palette.isDark, resolvedOnDark.isDark)
            assertEquals(resolvedOnLight.colorScheme.primary, resolvedOnDark.colorScheme.primary)
        }
    }

    @Test
    fun materialYouFollowsSystemDarkLightAndDynamicSchemeWhenAvailable() {
        val dynamicDark = darkColorScheme(primary = Color(0xFF112233))
        val dynamicLight = lightColorScheme(primary = Color(0xFF445566))

        val darkDynamic = resolveAlphaAppTheme(
            themeMode = AlphaThemeMode.MaterialYou,
            systemDarkTheme = true,
            dynamicColor = true,
            dynamicColorSchemeProvider = { dark -> if (dark) dynamicDark else dynamicLight },
        )
        assertTrue(darkDynamic.isDark)
        assertEquals(Color(0xFF112233), darkDynamic.colorScheme.primary)

        val lightDynamic = resolveAlphaAppTheme(
            themeMode = AlphaThemeMode.MaterialYou,
            systemDarkTheme = false,
            dynamicColor = true,
            dynamicColorSchemeProvider = { dark -> if (dark) dynamicDark else dynamicLight },
        )
        assertFalse(lightDynamic.isDark)
        assertEquals(Color(0xFF445566), lightDynamic.colorScheme.primary)

        val darkFallback = resolveAlphaAppTheme(
            themeMode = AlphaThemeMode.MaterialYou,
            systemDarkTheme = true,
            dynamicColor = false,
        )
        assertTrue(darkFallback.isDark)
        assertEquals(Color(0xFFFFFFFF), darkFallback.colorScheme.primary)
        assertEquals(Color(0xFF000000), darkFallback.colorScheme.background)
        assertEquals(Color(0xFF0000FF), darkFallback.colorScheme.primaryContainer)

        val lightFallback = resolveAlphaAppTheme(
            themeMode = AlphaThemeMode.MaterialYou,
            systemDarkTheme = false,
            dynamicColor = false,
        )
        assertFalse(lightFallback.isDark)
        assertEquals(Color(0xFF0B57D0), lightFallback.colorScheme.primary)
    }
}

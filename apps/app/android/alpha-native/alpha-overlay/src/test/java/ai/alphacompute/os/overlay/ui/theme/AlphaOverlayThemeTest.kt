package ai.alphacompute.os.overlay.ui.theme

import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.AlphaThemeRegistry
import ai.alphacompute.nativeui.theme.hexColor
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
            assertEquals(Color(0xFF0000FF), resolved.dockTokens.alphaBlue)
            assertEquals(31.dp, resolved.dockTokens.dockRadius)
            assertEquals(30.dp, resolved.dockTokens.dockCompactRadius)
            assertEquals(30.dp, resolved.dockTokens.chatSheetRadius)
            assertEquals(28.dp, resolved.dockTokens.composerRadius)
        }
    }

    @Test
    fun materialYouFollowsSystemDarkLightAndCanonicalInkDarkCrispLightFallbacks() {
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
        assertEquals(Color(0xFFFFFFFF), darkFallback.colorScheme.primary)
        assertEquals(Color(0xFF000000), darkFallback.colorScheme.background)
        assertEquals(Color(0xFF0B0B0B), darkFallback.dockTokens.sheetSurface)
        assertEquals(Color(0xFF111114), darkFallback.dockTokens.dockSurface)
        assertEquals(Color(0xFF262626), darkFallback.dockTokens.border)
        assertEquals(Color(0xFFFFFFFF), darkFallback.dockTokens.ink)
        assertEquals(Color(0xFF8F8F8F), darkFallback.dockTokens.muted)
        assertEquals(Color(0xFF0000FF), darkFallback.dockTokens.alphaBlue)
        assertEquals(Color(0xFF4F4FC1), darkFallback.dockTokens.voicePaused)
        assertEquals(Color(0xFF4747FF), darkFallback.dockTokens.voiceProcessing)
        assertEquals(Color(0xFF0719FF), darkFallback.dockTokens.voiceSpeaking)
        assertNotEquals(Color(0xFF0D0F14), darkFallback.colorScheme.background)

        val lightFallback = resolveAlphaOverlayTheme(
            themeMode = AlphaThemeMode.MaterialYou,
            systemDarkTheme = false,
            dynamicColor = false,
        )
        assertFalse(lightFallback.isDark)
        assertEquals(Color(0xFF0000FF), lightFallback.colorScheme.primary)
        assertEquals(Color(0xFFFFFFFF), lightFallback.dockTokens.dockSurface)
        assertEquals(Color(0xFFF3F3F3), lightFallback.dockTokens.composerSurface)
        assertEquals(Color(0xFFE3E3E3), lightFallback.dockTokens.border)
        assertEquals(Color(0xFF000000), lightFallback.dockTokens.ink)
        assertEquals(Color(0xFF666666), lightFallback.dockTokens.muted)
        assertEquals(Color(0xFF3B3BAE), lightFallback.dockTokens.voicePaused)
        assertEquals(Color(0xFF0000B8), lightFallback.dockTokens.voiceProcessing)
    }
}

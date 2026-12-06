package ai.alphacompute.nativeui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Semantic tokens tailored for Android 16 Material 3 Expressive Settings surfaces and status indicators. */
@Immutable
data class AlphaSemanticColors(
    val isDark: Boolean,
    val screenSurface: Color,
    val cardSurface: Color,
    val elevatedCardSurface: Color,
    val ok: Color,
    val okContainer: Color,
    val warn: Color,
    val warnContainer: Color,
    val error: Color,
    val errorContainer: Color,
    val info: Color,
    val infoContainer: Color,
)

val LocalAlphaColors = staticCompositionLocalOf {
    AlphaSemanticColors(
        isDark = false,
        screenSurface = Color(0xFFF3F3F3),
        cardSurface = Color(0xFFFFFFFF),
        elevatedCardSurface = Color(0xFFEAEAEA),
        ok = Color(0xFF147A38),
        okContainer = Color(0xFFD6F5E0),
        warn = Color(0xFF8F5A00),
        warnContainer = Color(0xFFFFECC9),
        error = Color(0xFFC5221F),
        errorContainer = Color(0xFFFCE3E2),
        info = Color(0xFF0000B8),
        infoContainer = Color(0xFFE3E7FF),
    )
}

val LocalAlphaDarkTheme = staticCompositionLocalOf<Boolean?> { null }

/** Convenient accessor for Alpha semantic colors inside [AlphaNativeTheme]. */
object AlphaTheme {
    val colors: AlphaSemanticColors
        @Composable
        @ReadOnlyComposable
        get() = LocalAlphaColors.current
}

/** Stock Android 16 / Pixel Roboto typography scale for clean native Settings and flagship apps. */
val AlphaNativeTypography: Typography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 36.sp,
        lineHeight = 44.sp,
        letterSpacing = (-0.25).sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 32.sp,
        lineHeight = 40.sp,
        letterSpacing = 0.sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 28.sp,
        lineHeight = 36.sp,
        letterSpacing = 0.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = 0.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        letterSpacing = 0.1.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.25.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.2.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.3.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.3.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.4.sp,
    ),
)

/** Convert a `#RRGGBB` hex string into a Compose [Color]. */
fun hexColor(hex: String): Color = Color(AlphaThemeRegistry.parseHexArgb(hex))

/** Resolve whether [themeMode] renders in dark polarity given system dark theme. */
fun resolveIsDarkTheme(themeMode: AlphaThemeMode, systemDarkTheme: Boolean): Boolean {
    if (themeMode == AlphaThemeMode.MaterialYou) return systemDarkTheme
    return AlphaThemeRegistry.paletteFor(themeMode)?.isDark ?: systemDarkTheme
}

/** Resolve Alpha semantic colors for [themeMode] and [colorScheme]. */
fun resolveAlphaSemanticColors(
    themeMode: AlphaThemeMode,
    systemDarkTheme: Boolean,
    colorScheme: ColorScheme,
): AlphaSemanticColors {
    val isDark = resolveIsDarkTheme(themeMode, systemDarkTheme)
    if (themeMode == AlphaThemeMode.MaterialYou) {
        val screenSurface = if (isDark) {
            colorScheme.surfaceContainerLowest
        } else {
            colorScheme.surfaceContainer
        }
        val cardSurface = if (isDark) {
            colorScheme.surfaceContainer
        } else {
            colorScheme.surfaceBright
        }
        val elevatedCardSurface = if (isDark) {
            colorScheme.surfaceContainerHigh
        } else {
            colorScheme.surfaceContainerLow
        }
        val okColor = if (isDark) Color(0xFF7AD991) else Color(0xFF146C2E)
        val warnColor = if (isDark) Color(0xFFF6C25B) else Color(0xFF8A5300)
        return AlphaSemanticColors(
            isDark = isDark,
            screenSurface = screenSurface,
            cardSurface = cardSurface,
            elevatedCardSurface = elevatedCardSurface,
            ok = okColor,
            okContainer = lerp(cardSurface, okColor, if (isDark) 0.22f else 0.14f),
            warn = warnColor,
            warnContainer = lerp(cardSurface, warnColor, if (isDark) 0.22f else 0.16f),
            error = colorScheme.error,
            errorContainer = colorScheme.errorContainer,
            info = colorScheme.primary,
            infoContainer = colorScheme.primaryContainer,
        )
    }

    val palette = AlphaThemeRegistry.paletteFor(themeMode) ?: AlphaThemeRegistry.InkDark
    val cardSurface = hexColor(palette.settingsCardSurfaceHex)
    val screenSurface = hexColor(palette.settingsCanvasHex)
    val elevatedCardSurface = if (palette.isDark) {
        hexColor(palette.accentHex)
    } else {
        hexColor(palette.cardHex)
    }
    val ok = hexColor(palette.okHex)
    val warn = hexColor(palette.warnHex)
    val error = hexColor(palette.destructiveHex)
    val info = hexColor(palette.infoHex)
    val containerBlend = if (palette.isDark) 0.20f else 0.14f
    return AlphaSemanticColors(
        isDark = palette.isDark,
        screenSurface = screenSurface,
        cardSurface = cardSurface,
        elevatedCardSurface = elevatedCardSurface,
        ok = ok,
        okContainer = lerp(cardSurface, ok, containerBlend),
        warn = warn,
        warnContainer = lerp(cardSurface, warn, containerBlend),
        error = error,
        errorContainer = lerp(cardSurface, error, containerBlend),
        info = info,
        infoContainer = lerp(cardSurface, info, containerBlend),
    )
}

/** Build a complete Material 3 [ColorScheme] from a curated [AlphaThemePalette]. */
fun AlphaThemePalette.toMaterial3ColorScheme(): ColorScheme {
    val bg = hexColor(backgroundHex)
    val fg = hexColor(foregroundHex)
    val card = hexColor(cardHex)
    val secondary = hexColor(secondaryHex)
    val mutedFg = hexColor(mutedForegroundHex)
    val accent = hexColor(accentHex)
    val accentFg = hexColor(accentForegroundHex)
    val primary = hexColor(primaryHex)
    val primaryFg = hexColor(primaryForegroundHex)
    val destructive = hexColor(destructiveHex)
    val destructiveFg = hexColor(destructiveForegroundHex)
    val border = hexColor(borderHex)
    val input = hexColor(inputHex)
    val info = hexColor(infoHex)
    val settingsCanvas = hexColor(settingsCanvasHex)
    val settingsCard = hexColor(settingsCardSurfaceHex)

    return if (isDark) {
        val primaryContainer = lerp(card, primary, 0.24f)
        val onPrimaryContainer = lerp(fg, primary, 0.28f)
        val secondaryContainer = accent
        val onSecondaryContainer = accentFg
        val tertiaryContainer = lerp(card, info, 0.22f)
        val onTertiaryContainer = lerp(fg, info, 0.22f)
        val errorContainer = lerp(card, destructive, 0.24f)
        val onErrorContainer = lerp(fg, destructive, 0.28f)
        darkColorScheme(
            primary = primary,
            onPrimary = primaryFg,
            primaryContainer = primaryContainer,
            onPrimaryContainer = onPrimaryContainer,
            secondary = info,
            onSecondary = primaryFg,
            secondaryContainer = secondaryContainer,
            onSecondaryContainer = onSecondaryContainer,
            tertiary = hexColor(okHex),
            onTertiary = primaryFg,
            tertiaryContainer = tertiaryContainer,
            onTertiaryContainer = onTertiaryContainer,
            background = settingsCanvas,
            onBackground = fg,
            surface = settingsCanvas,
            onSurface = fg,
            surfaceVariant = secondary,
            onSurfaceVariant = mutedFg,
            surfaceContainerLowest = bg,
            surfaceContainerLow = card,
            surfaceContainer = settingsCard,
            surfaceContainerHigh = secondary,
            surfaceContainerHighest = accent,
            surfaceBright = accent,
            surfaceDim = bg,
            outline = input,
            outlineVariant = border,
            error = destructive,
            onError = destructiveFg,
            errorContainer = errorContainer,
            onErrorContainer = onErrorContainer,
            inverseSurface = fg,
            inverseOnSurface = bg,
            inversePrimary = primaryFg,
        )
    } else {
        val primaryContainer = lerp(bg, primary, 0.12f)
        val onPrimaryContainer = lerp(fg, primary, 0.65f)
        val secondaryContainer = accent
        val onSecondaryContainer = accentFg
        val tertiaryContainer = lerp(bg, hexColor(okHex), 0.14f)
        val onTertiaryContainer = lerp(fg, hexColor(okHex), 0.72f)
        val errorContainer = lerp(bg, destructive, 0.12f)
        val onErrorContainer = lerp(fg, destructive, 0.75f)
        lightColorScheme(
            primary = primary,
            onPrimary = primaryFg,
            primaryContainer = primaryContainer,
            onPrimaryContainer = onPrimaryContainer,
            secondary = info,
            onSecondary = primaryFg,
            secondaryContainer = secondaryContainer,
            onSecondaryContainer = onSecondaryContainer,
            tertiary = hexColor(okHex),
            onTertiary = primaryFg,
            tertiaryContainer = tertiaryContainer,
            onTertiaryContainer = onTertiaryContainer,
            background = settingsCanvas,
            onBackground = fg,
            surface = settingsCanvas,
            onSurface = fg,
            surfaceVariant = accent,
            onSurfaceVariant = mutedFg,
            surfaceContainerLowest = bg,
            surfaceContainerLow = card,
            surfaceContainer = settingsCanvas,
            surfaceContainerHigh = accent,
            surfaceContainerHighest = border,
            surfaceBright = bg,
            surfaceDim = secondary,
            outline = input,
            outlineVariant = border,
            error = destructive,
            onError = destructiveFg,
            errorContainer = errorContainer,
            onErrorContainer = onErrorContainer,
            inverseSurface = fg,
            inverseOnSurface = bg,
            inversePrimary = primaryContainer,
        )
    }
}

/**
 * Pure native Android Material 3 Expressive theme for Alpha OS.
 *
 * Uses Android 12+ Material You dynamic color when [themeMode] is [AlphaThemeMode.MaterialYou]
 * (falling back cleanly to Ink Dark / Crisp Light on API 29-30), and switches instantaneously across
 * all six curated OKLCH theme packs.
 */
@Composable
fun AlphaNativeTheme(
    themeMode: AlphaThemeMode = AlphaThemeMode.MaterialYou,
    systemDarkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val isDark = resolveIsDarkTheme(themeMode, systemDarkTheme)

    val colorScheme: ColorScheme = if (themeMode == AlphaThemeMode.MaterialYou) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else {
            if (isDark) {
                AlphaThemeRegistry.InkDark.toMaterial3ColorScheme()
            } else {
                AlphaThemeRegistry.CrispLight.toMaterial3ColorScheme()
            }
        }
    } else {
        val palette = AlphaThemeRegistry.paletteFor(themeMode) ?: AlphaThemeRegistry.InkDark
        palette.toMaterial3ColorScheme()
    }
    val semanticColors = resolveAlphaSemanticColors(themeMode, systemDarkTheme, colorScheme)

    CompositionLocalProvider(
        LocalAlphaColors provides semanticColors,
        LocalAlphaDarkTheme provides isDark,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AlphaNativeTypography,
            content = content,
        )
    }
}

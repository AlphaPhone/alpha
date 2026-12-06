package ai.alphacompute.os.overlay.ui.theme

import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.AlphaThemePalette
import ai.alphacompute.nativeui.theme.AlphaThemeRegistry
import ai.alphacompute.nativeui.theme.LocalAlphaColors
import ai.alphacompute.nativeui.theme.LocalAlphaDarkTheme
import ai.alphacompute.nativeui.theme.hexColor
import ai.alphacompute.nativeui.theme.rememberAlphaThemeMode
import ai.alphacompute.nativeui.theme.resolveAlphaSemanticColors
import ai.alphacompute.nativeui.theme.resolveIsDarkTheme
import ai.alphacompute.nativeui.theme.toMaterial3ColorScheme
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Semantic status accents aligned with Alpha's OKLCH design tokens while letting
 * Material You Dynamic Color drive primary/surface tones on Android 12+ (API 31+).
 */
@Immutable
data class AlphaOverlayStatusColors(
    val verified: Color,
    val verifiedContainer: Color,
    val onVerifiedContainer: Color,
    val caution: Color,
    val cautionContainer: Color,
    val onCautionContainer: Color,
    val liveDot: Color,
    val scrim: Color,
)

private val DarkStatusColors = AlphaOverlayStatusColors(
    verified = Color(0xFF4ADE80),
    verifiedContainer = Color(0xFF132E1E),
    onVerifiedContainer = Color(0xFFA7F3D0),
    caution = Color(0xFFFBBF24),
    cautionContainer = Color(0xFF33260D),
    onCautionContainer = Color(0xFFFDE68A),
    liveDot = Color(0xFF4ADE80),
    scrim = Color(0x5C000000),
)

private val LightStatusColors = AlphaOverlayStatusColors(
    verified = Color(0xFF15803D),
    verifiedContainer = Color(0xFFDCFCE7),
    onVerifiedContainer = Color(0xFF14532D),
    caution = Color(0xFFB45309),
    cautionContainer = Color(0xFFFEF3C7),
    onCautionContainer = Color(0xFF78350F),
    liveDot = Color(0xFF16A34A),
    scrim = Color(0x52000000),
)

val LocalAlphaOverlayStatusColors = staticCompositionLocalOf { DarkStatusColors }

private val AlphaFallbackDarkColorScheme: ColorScheme = darkColorScheme(
    primary = Color(0xFF8CA4FF),
    onPrimary = Color(0xFF001945),
    primaryContainer = Color(0xFF1E3366),
    onPrimaryContainer = Color(0xFFD9E2FF),
    secondary = Color(0xFFBBC5E2),
    onSecondary = Color(0xFF253048),
    secondaryContainer = Color(0xFF3B4660),
    onSecondaryContainer = Color(0xFFD7E2FF),
    tertiary = Color(0xFFE0B8F5),
    onTertiary = Color(0xFF412355),
    tertiaryContainer = Color(0xFF59396E),
    onTertiaryContainer = Color(0xFFF6D9FF),
    background = Color(0xFF0D0F14),
    onBackground = Color(0xFFE4E6ED),
    surface = Color(0xFF111319),
    onSurface = Color(0xFFE4E6ED),
    surfaceVariant = Color(0xFF232733),
    onSurfaceVariant = Color(0xFFBFC4D4),
    surfaceContainerLowest = Color(0xFF0A0C10),
    surfaceContainerLow = Color(0xFF161921),
    surfaceContainer = Color(0xFF1B1F29),
    surfaceContainerHigh = Color(0xFF242936),
    surfaceContainerHighest = Color(0xFF2E3444),
    outline = Color(0xFF898F9F),
    outlineVariant = Color(0xFF383E4F),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
)

private val AlphaFallbackLightColorScheme: ColorScheme = lightColorScheme(
    primary = Color(0xFF2952CC),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCE4FF),
    onPrimaryContainer = Color(0xFF00174B),
    secondary = Color(0xFF535E7A),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD8E2FF),
    onSecondaryContainer = Color(0xFF101B34),
    tertiary = Color(0xFF704C87),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFF5D9FF),
    onTertiaryContainer = Color(0xFF2A0940),
    background = Color(0xFFFBFBFF),
    onBackground = Color(0xFF191B23),
    surface = Color(0xFFFBFBFF),
    onSurface = Color(0xFF191B23),
    surfaceVariant = Color(0xFFE1E4F0),
    onSurfaceVariant = Color(0xFF454A59),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF4F6FC),
    surfaceContainer = Color(0xFFEDF0F8),
    surfaceContainerHigh = Color(0xFFE6EAF3),
    surfaceContainerHighest = Color(0xFFDFE4EE),
    outline = Color(0xFF757A8A),
    outlineVariant = Color(0xFFC5C9D7),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
)

private val AlphaOverlayTypography = Typography(
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        letterSpacing = 0.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
        letterSpacing = 0.15.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.15.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.2.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.25.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.3.sp,
    ),
)

private val AlphaOverlayShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

data class ResolvedAlphaOverlayTheme(
    val isDark: Boolean,
    val colorScheme: ColorScheme,
    val statusColors: AlphaOverlayStatusColors,
)

fun AlphaThemePalette.toOverlayStatusColors(): AlphaOverlayStatusColors {
    val card = hexColor(settingsCardSurfaceHex)
    val fg = hexColor(foregroundHex)
    val ok = hexColor(okHex)
    val warn = hexColor(warnHex)
    val containerBlend = if (isDark) 0.22f else 0.16f
    val contentBlend = if (isDark) 0.45f else 0.72f
    return AlphaOverlayStatusColors(
        verified = ok,
        verifiedContainer = lerp(card, ok, containerBlend),
        onVerifiedContainer = lerp(fg, ok, contentBlend),
        caution = warn,
        cautionContainer = lerp(card, warn, containerBlend),
        onCautionContainer = lerp(fg, warn, contentBlend),
        liveDot = ok,
        scrim = if (isDark) DarkStatusColors.scrim else LightStatusColors.scrim,
    )
}

fun resolveAlphaOverlayTheme(
    themeMode: AlphaThemeMode,
    systemDarkTheme: Boolean,
    dynamicColor: Boolean = true,
    dynamicColorSchemeProvider: (Boolean) -> ColorScheme? = { null },
): ResolvedAlphaOverlayTheme {
    val isDark = resolveIsDarkTheme(themeMode, systemDarkTheme)
    if (themeMode == AlphaThemeMode.MaterialYou) {
        val dynamic = if (dynamicColor) dynamicColorSchemeProvider(isDark) else null
        val colorScheme = dynamic ?: if (isDark) {
            AlphaFallbackDarkColorScheme
        } else {
            AlphaFallbackLightColorScheme
        }
        val statusColors = if (isDark) DarkStatusColors else LightStatusColors
        return ResolvedAlphaOverlayTheme(
            isDark = isDark,
            colorScheme = colorScheme,
            statusColors = statusColors,
        )
    }

    val palette = AlphaThemeRegistry.paletteFor(themeMode) ?: AlphaThemeRegistry.InkDark
    return ResolvedAlphaOverlayTheme(
        isDark = palette.isDark,
        colorScheme = palette.toMaterial3ColorScheme(),
        statusColors = palette.toOverlayStatusColors(),
    )
}

@Composable
fun AlphaOverlayTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    themeMode: AlphaThemeMode = rememberAlphaThemeMode(),
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val resolved = resolveAlphaOverlayTheme(
        themeMode = themeMode,
        systemDarkTheme = darkTheme,
        dynamicColor = dynamicColor,
        dynamicColorSchemeProvider = { dark ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            } else {
                null
            }
        },
    )
    val semanticColors = resolveAlphaSemanticColors(themeMode, darkTheme, resolved.colorScheme)

    CompositionLocalProvider(
        LocalAlphaOverlayStatusColors provides resolved.statusColors,
        LocalAlphaColors provides semanticColors,
        LocalAlphaDarkTheme provides resolved.isDark,
    ) {
        MaterialTheme(
            colorScheme = resolved.colorScheme,
            typography = AlphaOverlayTypography,
            shapes = AlphaOverlayShapes,
            content = content,
        )
    }
}

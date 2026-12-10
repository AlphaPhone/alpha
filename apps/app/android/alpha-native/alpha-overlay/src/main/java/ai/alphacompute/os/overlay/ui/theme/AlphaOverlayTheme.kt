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
import androidx.compose.ui.unit.Dp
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

/**
 * Canonical OG Alpha dock and voice tokens derived from packages/design-system/tokens.json.
 * Guarantees true Ink Dark (#0B0B0B / #111114, #262626 hairline, #FFFFFF ink, #8F8F8F muted,
 * #0000FF Alpha Blue identity fill, #FFFFFF dark-surface accent) and Crisp Light parity.
 */
@Immutable
data class AlphaOverlayDockTokens(
    val dockSurface: Color,
    val sheetSurface: Color,
    val composerSurface: Color,
    val border: Color,
    val ink: Color,
    val muted: Color,
    val alphaBlue: Color,
    val onAlphaBlue: Color,
    val accent: Color,
    val voicePaused: Color,
    val voiceProcessing: Color,
    val voiceSpeaking: Color,
    val voiceListeningRing: Color,
    val dockRadius: Dp = 31.dp,
    val dockCompactRadius: Dp = 30.dp,
    val chatSheetRadius: Dp = 30.dp,
    val composerRadius: Dp = 28.dp,
)

val AlphaBlue = Color(0xFF0000FF)
val AlphaDarkAccent = Color(0xFFFFFFFF)

private val DarkDockTokens = AlphaOverlayDockTokens(
    dockSurface = Color(0xFF111114),
    sheetSurface = Color(0xFF0B0B0B),
    composerSurface = Color(0xFF151515),
    border = Color(0xFF262626),
    ink = Color(0xFFFFFFFF),
    muted = Color(0xFF8F8F8F),
    alphaBlue = AlphaBlue,
    onAlphaBlue = Color(0xFFFFFFFF),
    accent = AlphaDarkAccent,
    voicePaused = Color(0xFF4F4FC1),
    voiceProcessing = Color(0xFF4747FF),
    voiceSpeaking = Color(0xFF0719FF),
    voiceListeningRing = AlphaBlue,
)

private val LightDockTokens = AlphaOverlayDockTokens(
    dockSurface = Color(0xFFFFFFFF),
    sheetSurface = Color(0xFFFFFFFF),
    composerSurface = Color(0xFFF3F3F3),
    border = Color(0xFFE3E3E3),
    ink = Color(0xFF000000),
    muted = Color(0xFF666666),
    alphaBlue = AlphaBlue,
    onAlphaBlue = Color(0xFFFFFFFF),
    accent = AlphaBlue,
    voicePaused = Color(0xFF3B3BAE),
    voiceProcessing = Color(0xFF0000B8),
    voiceSpeaking = Color(0xFF0719FF),
    voiceListeningRing = AlphaBlue,
)

private val DarkStatusColors = AlphaOverlayStatusColors(
    verified = Color(0xFF4ADE80),
    verifiedContainer = Color(0xFF132E1E),
    onVerifiedContainer = Color(0xFFA7F3D0),
    caution = Color(0xFFFBBF24),
    cautionContainer = Color(0xFF33260D),
    onCautionContainer = Color(0xFFFDE68A),
    liveDot = Color(0xFF4ADE80),
    scrim = Color(0x80000000),
)

private val LightStatusColors = AlphaOverlayStatusColors(
    verified = Color(0xFF15803D),
    verifiedContainer = Color(0xFFDCFCE7),
    onVerifiedContainer = Color(0xFF14532D),
    caution = Color(0xFFB45309),
    cautionContainer = Color(0xFFFEF3C7),
    onCautionContainer = Color(0xFF78350F),
    liveDot = Color(0xFF16A34A),
    scrim = Color(0x26000000),
)

val LocalAlphaOverlayStatusColors = staticCompositionLocalOf { DarkStatusColors }
val LocalAlphaOverlayDockTokens = staticCompositionLocalOf { DarkDockTokens }

private val AlphaFallbackDarkColorScheme: ColorScheme = darkColorScheme(
    primary = AlphaDarkAccent,
    onPrimary = Color(0xFF000000),
    primaryContainer = Color(0xFF171929),
    onPrimaryContainer = Color(0xFFE3E6FF),
    secondary = Color(0xFFCCCCCC),
    onSecondary = Color(0xFF000000),
    secondaryContainer = Color(0xFF1A1A1D),
    onSecondaryContainer = Color(0xFFFFFFFF),
    tertiary = Color(0xFF4747FF),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFF161630),
    onTertiaryContainer = Color(0xFFDBE0FF),
    background = Color(0xFF000000),
    onBackground = Color(0xFFFFFFFF),
    surface = Color(0xFF0B0B0B),
    onSurface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFF151515),
    onSurfaceVariant = Color(0xFF8F8F8F),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF0B0B0B),
    surfaceContainer = Color(0xFF111114),
    surfaceContainerHigh = Color(0xFF151515),
    surfaceContainerHighest = Color(0xFF1F1F22),
    outline = Color(0xFF6B6B6B),
    outlineVariant = Color(0xFF262626),
    error = Color(0xFFFF6B60),
    onError = Color(0xFF000000),
    errorContainer = Color(0xFF2B1414),
    onErrorContainer = Color(0xFFFFDAD6),
)

private val AlphaFallbackLightColorScheme: ColorScheme = lightColorScheme(
    primary = AlphaBlue,
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFEEF0FF),
    onPrimaryContainer = Color(0xFF000066),
    secondary = Color(0xFF444444),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFF3F3F3),
    onSecondaryContainer = Color(0xFF000000),
    tertiary = Color(0xFF0000B8),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFE6E8FF),
    onTertiaryContainer = Color(0xFF000066),
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF000000),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF000000),
    surfaceVariant = Color(0xFFF3F3F3),
    onSurfaceVariant = Color(0xFF666666),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFFAFAFA),
    surfaceContainerHigh = Color(0xFFF3F3F3),
    surfaceContainerHighest = Color(0xFFEAEAEA),
    outline = Color(0xFF8C8C8C),
    outlineVariant = Color(0xFFE3E3E3),
    error = Color(0xFFC5221F),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFEF2F2),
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
        letterSpacing = 0.1.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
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
        letterSpacing = 0.2.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.25.sp,
    ),
)

private val AlphaOverlayShapes = Shapes(
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(24.dp),
    large = RoundedCornerShape(30.dp),
    extraLarge = RoundedCornerShape(31.dp),
)

data class ResolvedAlphaOverlayTheme(
    val isDark: Boolean,
    val colorScheme: ColorScheme,
    val statusColors: AlphaOverlayStatusColors,
    val dockTokens: AlphaOverlayDockTokens,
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

fun AlphaThemePalette.toOverlayDockTokens(): AlphaOverlayDockTokens {
    if (mode == AlphaThemeMode.InkDark) return DarkDockTokens
    if (mode == AlphaThemeMode.CrispLight) return LightDockTokens
    val sheet = hexColor(cardHex)
    val composer = hexColor(secondaryHex)
    val dock = if (isDark) lerp(sheet, composer, 0.35f) else hexColor(backgroundHex)
    return AlphaOverlayDockTokens(
        dockSurface = dock,
        sheetSurface = sheet,
        composerSurface = composer,
        border = hexColor(borderHex),
        ink = hexColor(foregroundHex),
        muted = hexColor(mutedForegroundHex),
        alphaBlue = AlphaBlue,
        onAlphaBlue = Color.White,
        accent = hexColor(primaryHex),
        voicePaused = if (isDark) DarkDockTokens.voicePaused else LightDockTokens.voicePaused,
        voiceProcessing = if (isDark) DarkDockTokens.voiceProcessing else LightDockTokens.voiceProcessing,
        voiceSpeaking = Color(0xFF0719FF),
        voiceListeningRing = AlphaBlue,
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
        val dockTokens = if (isDark) DarkDockTokens else LightDockTokens
        return ResolvedAlphaOverlayTheme(
            isDark = isDark,
            colorScheme = colorScheme,
            statusColors = statusColors,
            dockTokens = dockTokens,
        )
    }

    val palette = AlphaThemeRegistry.paletteFor(themeMode) ?: AlphaThemeRegistry.InkDark
    return ResolvedAlphaOverlayTheme(
        isDark = palette.isDark,
        colorScheme = palette.toMaterial3ColorScheme(),
        statusColors = palette.toOverlayStatusColors(),
        dockTokens = palette.toOverlayDockTokens(),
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
        LocalAlphaOverlayDockTokens provides resolved.dockTokens,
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

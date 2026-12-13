package ai.alphacompute.nativeapp.common.theme

import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.AlphaThemeRegistry
import ai.alphacompute.nativeui.theme.LocalAlphaColors
import ai.alphacompute.nativeui.theme.LocalAlphaDarkTheme
import ai.alphacompute.nativeui.theme.rememberAlphaThemeMode
import ai.alphacompute.nativeui.theme.resolveAlphaSemanticColors
import ai.alphacompute.nativeui.theme.resolveIsDarkTheme
import ai.alphacompute.nativeui.theme.toMaterial3ColorScheme
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Fallback Pixel/AOSP Material 3 light color scheme for API 29-30 or when dynamic color is off.
 * Uses restrained neutral tonal surfaces and stock Android blue-slate accents.
 */
private val StockLightColorScheme: ColorScheme = lightColorScheme(
    primary = Color(0xFF0B57D0),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD3E3FD),
    onPrimaryContainer = Color(0xFF041E49),
    secondary = Color(0xFF535E71),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD7E3F7),
    onSecondaryContainer = Color(0xFF101C2B),
    tertiary = Color(0xFF6B5778),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFF2DAFF),
    onTertiaryContainer = Color(0xFF251431),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
    background = Color(0xFFFAF9FD),
    onBackground = Color(0xFF1A1C1E),
    surface = Color(0xFFFAF9FD),
    onSurface = Color(0xFF1A1C1E),
    surfaceVariant = Color(0xFFE0E2EC),
    onSurfaceVariant = Color(0xFF44474E),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF4F3F7),
    surfaceContainer = Color(0xFFEEEDF2),
    surfaceContainerHigh = Color(0xFFE8E7EC),
    surfaceContainerHighest = Color(0xFFE2E2E6),
    outline = Color(0xFF74777F),
    outlineVariant = Color(0xFFC4C6D0),
)

/**
 * Fallback Pixel/AOSP Material 3 dark color scheme for API 29-30 or when dynamic color is off.
 */
private val StockDarkColorScheme: ColorScheme = darkColorScheme(
    primary = Color(0xFFFFFFFF),
    onPrimary = Color(0xFF000000),
    primaryContainer = Color(0xFF0000FF),
    onPrimaryContainer = Color(0xFFFFFFFF),
    secondary = Color(0xFFD0D0D0),
    onSecondary = Color(0xFF000000),
    secondaryContainer = Color(0xFF1F1F1F),
    onSecondaryContainer = Color(0xFFFFFFFF),
    tertiary = Color(0xFFB8B8B8),
    onTertiary = Color(0xFF000000),
    tertiaryContainer = Color(0xFF262626),
    onTertiaryContainer = Color(0xFFFFFFFF),
    error = Color(0xFFFF6B60),
    onError = Color(0xFF000000),
    errorContainer = Color(0xFF5C1510),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF000000),
    onBackground = Color(0xFFFFFFFF),
    surface = Color(0xFF000000),
    onSurface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFF262626),
    onSurfaceVariant = Color(0xFF9A9A9A),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF0B0B0B),
    surfaceContainer = Color(0xFF121212),
    surfaceContainerHigh = Color(0xFF1C1C1C),
    surfaceContainerHighest = Color(0xFF262626),
    outline = Color(0xFF6B6B6B),
    outlineVariant = Color(0xFF262626),
)

private val AlphaTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 36.sp,
        lineHeight = 44.sp,
        letterSpacing = 0.sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 28.sp,
        lineHeight = 36.sp,
        letterSpacing = 0.sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = 0.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = 0.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        letterSpacing = 0.1.sp,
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
        fontSize = 16.sp,
        lineHeight = 23.sp,
        letterSpacing = 0.15.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.2.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.25.sp,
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
        letterSpacing = 0.3.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.4.sp,
    ),
)

private val AlphaShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/**
 * Enables edge-to-edge rendering with transparent system bars adapting automatically to light/dark theme.
 */
fun ComponentActivity.enableAlphaEdgeToEdge() {
    enableEdgeToEdge(
        statusBarStyle = SystemBarStyle.auto(
            lightScrim = android.graphics.Color.TRANSPARENT,
            darkScrim = android.graphics.Color.TRANSPARENT,
        ),
        navigationBarStyle = SystemBarStyle.auto(
            lightScrim = android.graphics.Color.TRANSPARENT,
            darkScrim = android.graphics.Color.TRANSPARENT,
        ),
    )
}

data class ResolvedAlphaAppTheme(
    val isDark: Boolean,
    val colorScheme: ColorScheme,
)

fun resolveAlphaAppTheme(
    themeMode: AlphaThemeMode,
    systemDarkTheme: Boolean,
    dynamicColor: Boolean = true,
    dynamicColorSchemeProvider: (Boolean) -> ColorScheme? = { null },
): ResolvedAlphaAppTheme {
    val isDark = resolveIsDarkTheme(themeMode, systemDarkTheme)
    val colorScheme = if (themeMode == AlphaThemeMode.MaterialYou) {
        val dynamic = if (dynamicColor) dynamicColorSchemeProvider(isDark) else null
        dynamic ?: if (isDark) StockDarkColorScheme else StockLightColorScheme
    } else {
        val palette = AlphaThemeRegistry.paletteFor(themeMode) ?: AlphaThemeRegistry.InkDark
        palette.toMaterial3ColorScheme()
    }
    return ResolvedAlphaAppTheme(isDark = isDark, colorScheme = colorScheme)
}

private tailrec fun Context.findComponentActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext?.findComponentActivity()
    else -> null
}

/**
 * Pure Material 3 theme shared by all native Alpha flagship apps.
 * Synchronizes with the active [AlphaThemeMode] selected in Alpha OS Settings and falls back
 * cleanly to system dark/light Material You dynamic color (or stock schemes on API 29-30).
 */
@Composable
fun AlphaAppTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    themeMode: AlphaThemeMode = rememberAlphaThemeMode(),
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val resolved = resolveAlphaAppTheme(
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

    DisposableEffect(context, themeMode, resolved.isDark) {
        val activity = context.findComponentActivity()
        if (activity != null) {
            val barStyle = when {
                themeMode == AlphaThemeMode.MaterialYou -> SystemBarStyle.auto(
                    lightScrim = android.graphics.Color.TRANSPARENT,
                    darkScrim = android.graphics.Color.TRANSPARENT,
                )
                resolved.isDark -> SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                else -> SystemBarStyle.light(
                    scrim = android.graphics.Color.TRANSPARENT,
                    darkScrim = android.graphics.Color.TRANSPARENT,
                )
            }
            runCatching {
                activity.enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle,
                )
            }
        }
        onDispose {}
    }

    CompositionLocalProvider(
        androidx.compose.ui.platform.LocalDensity provides rememberAlphaTextDensity(),
        LocalAlphaTextScaleApplied provides true,
        LocalAlphaColors provides semanticColors,
        LocalAlphaDarkTheme provides resolved.isDark,
    ) {
        MaterialTheme(
            colorScheme = resolved.colorScheme,
            typography = AlphaTypography,
            shapes = AlphaShapes,
            content = content,
        )
    }
}

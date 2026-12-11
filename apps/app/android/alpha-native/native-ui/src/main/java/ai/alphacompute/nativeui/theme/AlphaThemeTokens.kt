package ai.alphacompute.nativeui.theme

import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Canonical Alpha OS theme modes supported across the pure native Android UI.
 *
 * [MaterialYou] is the stock Android 12+ dynamic wallpaper default; the six curated OKLCH packs
 * match `packages/design-system/themes/catalog.ts` and `AlphaThemeCatalog` byte-for-byte.
 */
enum class AlphaThemeMode(
    val id: String,
    val displayName: String,
    val description: String,
    val isCuratedPack: Boolean,
) {
    MaterialYou(
        id = "material-you",
        displayName = "Material You",
        description = "Dynamic wallpaper colors from Android",
        isCuratedPack = false,
    ),
    InkDark(
        id = "ink-dark",
        displayName = "Ink Dark",
        description = "True OLED black with crisp white type and Alpha cobalt accents.",
        isCuratedPack = true,
    ),
    CrispLight(
        id = "crisp-light",
        displayName = "Crisp Light",
        description = "High-contrast paper white with pure ink black and electric cobalt.",
        isCuratedPack = true,
    ),
    TokyoNight(
        id = "tokyo-night",
        displayName = "Tokyo Night",
        description = "Deep midnight indigo surfaces with luminous moonlight blue accents.",
        isCuratedPack = true,
    ),
    Gruvbox(
        id = "gruvbox",
        displayName = "Gruvbox",
        description = "Warm charcoal and cream parchment paired with retro amber gold.",
        isCuratedPack = true,
    ),
    Catppuccin(
        id = "catppuccin",
        displayName = "Catppuccin",
        description = "Velvety Mocha slate with soft lavender type and pastel mauve accents.",
        isCuratedPack = true,
    ),
    Everforest(
        id = "everforest",
        displayName = "Everforest",
        description = "Calm pine slate and warm ivory text with soft sage-moss highlights.",
        isCuratedPack = true,
    ),
    ;

    companion object {
        /** Stock Android default mode using Dynamic Color on API 31+. */
        val Default: AlphaThemeMode = MaterialYou

        /** All six curated OKLCH full-OS theme packs in presentation order. */
        val CuratedPacks: List<AlphaThemeMode> = entries.filter { it.isCuratedPack }

        /** Resolve a mode by canonical wire ID (case-insensitive), or null if unknown. */
        fun fromId(rawId: String?): AlphaThemeMode? {
            if (rawId.isNullOrBlank()) return null
            val normalized = rawId.trim().lowercase(Locale.ROOT)
            return entries.firstOrNull { it.id == normalized }
        }
    }
}

/** AOSP RRO target packages updated atomically by a curated full-OS theme pack. */
data class AlphaRroBundle(
    val framework: String,
    val systemUi: String,
    val launcher3: String,
    val settings: String,
) {
    val allPackages: List<String>
        get() = listOf(framework, systemUi, launcher3, settings)

    companion object {
        fun forSlug(slug: String): AlphaRroBundle = AlphaRroBundle(
            framework = "ai.alphacompute.alpha.theme.$slug.framework",
            systemUi = "ai.alphacompute.alpha.theme.$slug.systemui",
            launcher3 = "ai.alphacompute.alpha.theme.$slug.launcher3",
            settings = "ai.alphacompute.alpha.theme.$slug.settings",
        )
    }
}

/**
 * Deterministic sRGB hex palette resolved from `packages/design-system/themes/catalog.ts` OKLCH
 * values, keeping pure native Material 3 tokens 100% synchronized with AOSP RRO overlays.
 */
data class AlphaThemePalette(
    val mode: AlphaThemeMode,
    val slug: String,
    val isDark: Boolean,
    val backgroundHex: String,
    val foregroundHex: String,
    val cardHex: String,
    val secondaryHex: String,
    val mutedForegroundHex: String,
    val accentHex: String,
    val accentForegroundHex: String,
    val primaryHex: String,
    val primaryForegroundHex: String,
    val destructiveHex: String,
    val destructiveForegroundHex: String,
    val borderHex: String,
    val inputHex: String,
    val okHex: String,
    val warnHex: String,
    val statusErrorHex: String,
    val infoHex: String,
    val overlays: AlphaRroBundle,
) {
    /** 6-digit uppercase hex seed without leading `#` (matches `AlphaThemeCatalog.seedHex`). */
    val seedHex: String
        get() = primaryHex.removePrefix("#").uppercase(Locale.ROOT)

    /** Screen canvas hex used beneath grouped Android 16 preference cards. */
    val settingsCanvasHex: String
        get() = if (mode == AlphaThemeMode.CrispLight) secondaryHex else backgroundHex

    /** Grouped preference card surface hex ensuring clear tonal separation from canvas. */
    val settingsCardSurfaceHex: String
        get() = when (mode) {
            AlphaThemeMode.CrispLight -> backgroundHex
            AlphaThemeMode.InkDark -> secondaryHex
            else -> cardHex
        }

    /** Swatch preview colors (canvas, card surface, primary accent, foreground text). */
    val previewSwatchesHex: List<String>
        get() = listOf(settingsCanvasHex, settingsCardSurfaceHex, primaryHex, okHex)
}

/** Single-source-of-truth native registry for all six curated Alpha full-OS OKLCH theme packs. */
object AlphaThemeRegistry {
    val InkDark = AlphaThemePalette(
        mode = AlphaThemeMode.InkDark,
        slug = "inkdark",
        isDark = true,
        backgroundHex = "#000000",
        foregroundHex = "#FFFFFF",
        cardHex = "#0B0B0B",
        secondaryHex = "#151515",
        mutedForegroundHex = "#8F8F8F",
        accentHex = "#262626",
        accentForegroundHex = "#FFFFFF",
        primaryHex = "#FFFFFF",
        primaryForegroundHex = "#000000",
        destructiveHex = "#FF6B60",
        destructiveForegroundHex = "#000000",
        borderHex = "#262626",
        inputHex = "#6B6B6B",
        okHex = "#05C853",
        warnHex = "#E8A200",
        statusErrorHex = "#D93025",
        infoHex = "#FFFFFF",
        overlays = AlphaRroBundle.forSlug("inkdark"),
    )

    val CrispLight = AlphaThemePalette(
        mode = AlphaThemeMode.CrispLight,
        slug = "crisplight",
        isDark = false,
        backgroundHex = "#FFFFFF",
        foregroundHex = "#000000",
        cardHex = "#FAFAFA",
        secondaryHex = "#F3F3F3",
        mutedForegroundHex = "#666666",
        accentHex = "#E6E6E6",
        accentForegroundHex = "#000000",
        primaryHex = "#0000FF",
        primaryForegroundHex = "#FFFFFF",
        destructiveHex = "#C5221F",
        destructiveForegroundHex = "#FFFFFF",
        borderHex = "#E3E3E3",
        inputHex = "#8C8C8C",
        okHex = "#147A38",
        warnHex = "#8F5A00",
        statusErrorHex = "#D93025",
        infoHex = "#0000B8",
        overlays = AlphaRroBundle.forSlug("crisplight"),
    )

    val TokyoNight = AlphaThemePalette(
        mode = AlphaThemeMode.TokyoNight,
        slug = "tokyonight",
        isDark = true,
        backgroundHex = "#161925",
        foregroundHex = "#C7D2F3",
        cardHex = "#1E2333",
        secondaryHex = "#292E41",
        mutedForegroundHex = "#9CA4BB",
        accentHex = "#31384F",
        accentForegroundHex = "#D9E1F7",
        primaryHex = "#7AA8FE",
        primaryForegroundHex = "#0E111C",
        destructiveHex = "#FA7383",
        destructiveForegroundHex = "#0E111C",
        borderHex = "#363D55",
        inputHex = "#666E87",
        okHex = "#97CD79",
        warnHex = "#E8B364",
        statusErrorHex = "#FA7383",
        infoHex = "#6DD0F3",
        overlays = AlphaRroBundle.forSlug("tokyonight"),
    )

    val Gruvbox = AlphaThemePalette(
        mode = AlphaThemeMode.Gruvbox,
        slug = "gruvbox",
        isDark = true,
        backgroundHex = "#23201C",
        foregroundHex = "#EADBBE",
        cardHex = "#2D2925",
        secondaryHex = "#3B3631",
        mutedForegroundHex = "#BAAE9C",
        accentHex = "#4A443D",
        accentForegroundHex = "#F0E3CA",
        primaryHex = "#F1BA44",
        primaryForegroundHex = "#1B1814",
        destructiveHex = "#FF7262",
        destructiveForegroundHex = "#1B1814",
        borderHex = "#504942",
        inputHex = "#7C7368",
        okHex = "#B3BE49",
        warnHex = "#F7913E",
        statusErrorHex = "#FF7262",
        infoHex = "#74B6B1",
        overlays = AlphaRroBundle.forSlug("gruvbox"),
    )

    val Catppuccin = AlphaThemePalette(
        mode = AlphaThemeMode.Catppuccin,
        slug = "catppuccin",
        isDark = true,
        backgroundHex = "#1C1D29",
        foregroundHex = "#CED7F0",
        cardHex = "#262735",
        secondaryHex = "#313343",
        mutedForegroundHex = "#AAAFC2",
        accentHex = "#3E4153",
        accentForegroundHex = "#DAE1F6",
        primaryHex = "#CCA6FC",
        primaryForegroundHex = "#12131D",
        destructiveHex = "#F68199",
        destructiveForegroundHex = "#12131D",
        borderHex = "#46495B",
        inputHex = "#737689",
        okHex = "#9EDE9D",
        warnHex = "#FFB97A",
        statusErrorHex = "#F68199",
        infoHex = "#89C5F7",
        overlays = AlphaRroBundle.forSlug("catppuccin"),
    )

    val Everforest = AlphaThemePalette(
        mode = AlphaThemeMode.Everforest,
        slug = "everforest",
        isDark = true,
        backgroundHex = "#1B2527",
        foregroundHex = "#D9D1BA",
        cardHex = "#232F31",
        secondaryHex = "#2E3C3E",
        mutedForegroundHex = "#ADB2A2",
        accentHex = "#3A4A4B",
        accentForegroundHex = "#E6DEC8",
        primaryHex = "#A7C788",
        primaryForegroundHex = "#101A1D",
        destructiveHex = "#ED878B",
        destructiveForegroundHex = "#101A1D",
        borderHex = "#425252",
        inputHex = "#737E73",
        okHex = "#A7C788",
        warnHex = "#D9BE7C",
        statusErrorHex = "#ED878B",
        infoHex = "#8AC1B6",
        overlays = AlphaRroBundle.forSlug("everforest"),
    )

    val allCuratedPalettes: List<AlphaThemePalette> = listOf(
        InkDark,
        CrispLight,
        TokyoNight,
        Gruvbox,
        Catppuccin,
        Everforest,
    )

    private val byMode: Map<AlphaThemeMode, AlphaThemePalette> = allCuratedPalettes.associateBy { it.mode }

    /** Look up the curated palette for [mode], returning null for [AlphaThemeMode.MaterialYou]. */
    fun paletteFor(mode: AlphaThemeMode): AlphaThemePalette? = byMode[mode]

    /** Parse `#RRGGBB` into an opaque 32-bit ARGB integer (`0xFFRRGGBB`). */
    fun parseHexArgb(hex: String): Long {
        val cleaned = hex.trim().removePrefix("#")
        require(cleaned.length == 6 && cleaned.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            "Expected #RRGGBB hex color, got '$hex'"
        }
        return 0xFF000000L or cleaned.toLong(16)
    }

    /** Compute WCAG 2.1 relative luminance for a `#RRGGBB` sRGB color. */
    fun relativeLuminance(hex: String): Double {
        val argb = parseHexArgb(hex)
        val r = linearize(((argb shr 16) and 0xFF) / 255.0)
        val g = linearize(((argb shr 8) and 0xFF) / 255.0)
        val b = linearize((argb and 0xFF) / 255.0)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    /** Compute WCAG 2.1 contrast ratio between two `#RRGGBB` colors (1.0 .. 21.0). */
    fun contrastRatio(foregroundHex: String, backgroundHex: String): Double {
        val l1 = relativeLuminance(foregroundHex)
        val l2 = relativeLuminance(backgroundHex)
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun linearize(channel: Double): Double =
        if (channel <= 0.04045) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)
}

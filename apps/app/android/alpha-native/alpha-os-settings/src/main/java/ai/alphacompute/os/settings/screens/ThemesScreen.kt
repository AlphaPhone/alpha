package ai.alphacompute.os.settings.screens

import ai.alphacompute.ipc.NativeThemeScreen
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeipc.NavPolicyMode
import ai.alphacompute.nativeipc.ThemesAndNavState
import ai.alphacompute.nativeui.components.AndroidSettingsScaffold
import ai.alphacompute.nativeui.components.SettingsCardGroup
import ai.alphacompute.nativeui.components.SettingsInfoBanner
import ai.alphacompute.nativeui.components.SettingsRadioRow
import ai.alphacompute.nativeui.components.SettingsSectionHeader
import ai.alphacompute.nativeui.components.StatusPill
import ai.alphacompute.nativeui.components.StatusTone
import ai.alphacompute.nativeui.theme.AlphaTheme
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.AlphaThemePalette
import ai.alphacompute.nativeui.theme.AlphaThemeRegistry
import ai.alphacompute.nativeui.theme.hexColor
import ai.alphacompute.os.settings.DrawnThemeChoice
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first

private const val MATERIAL_ROW = "dynamic_group"
private const val CURATED_ROWS = "curated_grid"
private const val NAVIGATION_ROWS = "nav_group"

/**
 * Screen 5: Themes & Navigation - Android Wallpaper & Style inspired selector offering
 * Material You Dynamic Color + all 6 curated full-OS OKLCH theme packs (switching live!),
 * RRO overlay target chips (`SystemUI`, `Launcher3`, `Settings`, `framework-res`), and
 * Stock Android Gestures vs Focused Home & Back selector.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ThemesScreen(
    state: ThemesAndNavState,
    onBack: () -> Unit,
    onSelectTheme: (AlphaThemeMode, Boolean) -> Boolean,
    onSelectNavMode: (NavPolicyMode) -> Unit,
    choices: VisibleThemeChoices,
) {
    val paletteRows = AlphaThemeRegistry.allCuratedPalettes.chunked(2)

    @Composable
    fun trackTheme(itemKey: String, mode: AlphaThemeMode): Modifier {
        val select = { onSelectTheme(mode, true) }
        return choices.track(itemKey, mode.displayName, state.activeThemeMode == mode, select.takeUnless { state.osOverlaysSupported })
    }

    AndroidSettingsScaffold(
        title = NativeThemeScreen.TITLE,
        onNavigateBack = onBack,
        listState = choices.listState,
    ) {
        item(key = "dynamic_header") {
            SettingsSectionHeader(title = "System dynamic color")
        }

        item(key = MATERIAL_ROW) {
            SettingsCardGroup {
                item {
                    SettingsRadioRow(
                        title = AlphaThemeMode.MaterialYou.displayName,
                        summary = AlphaThemeMode.MaterialYou.description,
                        selected = state.activeThemeMode == AlphaThemeMode.MaterialYou,
                        onClick = { onSelectTheme(AlphaThemeMode.MaterialYou, false) },
                        titleModifier = trackTheme(MATERIAL_ROW, AlphaThemeMode.MaterialYou),
                        trailingContent = {
                            QuadrantSwatch(
                                topLeft = MaterialTheme.colorScheme.primary,
                                topRight = MaterialTheme.colorScheme.primaryContainer,
                                bottomLeft = MaterialTheme.colorScheme.secondary,
                                bottomRight = MaterialTheme.colorScheme.tertiary,
                            )
                        },
                    )
                }
            }
        }

        item(key = "curated_header") {
            SettingsSectionHeader(title = "Curated full-OS OKLCH packs")
        }

        item(key = CURATED_ROWS) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                paletteRows.forEach { rowPalettes ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        rowPalettes.forEach { palette ->
                            ThemePackCard(
                                palette = palette,
                                selected = state.activeThemeMode == palette.mode,
                                onClick = { onSelectTheme(palette.mode, false) },
                                modifier = Modifier.weight(1f),
                                titleModifier = trackTheme(CURATED_ROWS, palette.mode),
                            )
                        }
                        if (rowPalettes.size == 1) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        item(key = "rro_header") {
            SettingsSectionHeader(title = "RRO overlay targets")
        }

        item(key = "rro_group") {
            SettingsCardGroup {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Atomic system overlay bundle",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            StatusPill(
                                label = if (state.osOverlaysSupported) {
                                    "RRO ${state.activeSystemOverlayCount}/4"
                                } else {
                                    "Saved locally"
                                },
                                tone = if (state.osOverlaysSupported) StatusTone.Ok else StatusTone.Active,
                            )
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            state.rroTargets.forEach { target ->
                                StatusPill(
                                    label = target.displayName,
                                    tone = if (target.activeOnSystem) StatusTone.Active else StatusTone.Neutral,
                                )
                            }
                        }
                        val activeOverlaySample = state.rroTargets.firstOrNull()?.overlayPackage.orEmpty()
                        Text(
                            text = if (state.activeThemeMode == AlphaThemeMode.MaterialYou) {
                                "Using Android 12+ Monet wallpaper palette across SystemUI, Launcher3, Settings, and framework-res."
                            } else {
                                "Overlay family: ${activeOverlaySample.substringBeforeLast('.')}.*"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        item(key = "nav_header") {
            SettingsSectionHeader(title = "System navigation")
        }

        item(key = NAVIGATION_ROWS) {
            SettingsCardGroup {
                NavPolicyMode.entries.forEach { navMode ->
                    item {
                        SettingsRadioRow(
                            title = navMode.title,
                            summary = navMode.summary,
                            selected = state.activeNavMode == navMode,
                            onClick = { onSelectNavMode(navMode) },
                            titleModifier = choices.track(NAVIGATION_ROWS, navMode.title, state.activeNavMode == navMode),
                        )
                    }
                }
            }
        }

        item(key = "themes_footer") {
            SettingsInfoBanner(
                icon = Icons.Rounded.Info,
                text = "Full-OS RRO overlays apply atomically across SystemUI, Launcher3, Settings, and framework-res with automatic rollback on error.",
            )
        }

        item(key = "themes_bottom") {
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

internal class VisibleThemeChoices(val listState: LazyListState) {
    private inner class Placed(val itemKey: String, val label: String) {
        var coordinates by mutableStateOf<LayoutCoordinates?>(null)
        var selected by mutableStateOf(false)
        var localSelect: (() -> Boolean)? = null

        val button = ScreenControl.Button(label) {
            if (bounds() == null || localSelect?.invoke() != true) false
            else snapshotFlow { selected.takeIf { bounds() != null } }.first { it != false }
        }

        fun bounds(): Rect? {
            val coordinates = coordinates ?: return null
            if (!coordinates.isAttached || listState.layoutInfo.visibleItemsInfo.none { it.key == itemKey }) return null
            val bounds = coordinates.boundsInWindow()
            val size = coordinates.size
            return bounds.takeIf { !it.isEmpty && it.width + 1 >= size.width && it.height + 1 >= size.height }
        }
    }

    private val placed = mutableMapOf<String, Placed>()

    @Composable
    fun track(itemKey: String, label: String, selected: Boolean, localSelect: (() -> Boolean)? = null): Modifier {
        val row = remember(itemKey, label) { Placed(itemKey, label) }
        DisposableEffect(row) {
            placed[label] = row
            onDispose {
                row.coordinates = null
                placed.remove(label, row)
            }
        }
        SideEffect {
            row.selected = selected
            row.localSelect = localSelect
        }
        return Modifier.onGloballyPositioned { row.coordinates = it }
    }

    fun read(): List<DrawnThemeChoice> = placed.values
        .mapNotNull { row -> row.bounds()?.let { bounds -> bounds to row } }
        .sortedWith(compareBy({ it.first.top }, { it.first.left }))
        .map { (_, row) -> DrawnThemeChoice(NativeThemeScreen.Choice(row.label, row.selected), row.button.takeIf { row.localSelect != null }) }
}

@Composable
private fun ThemePackCard(
    palette: AlphaThemePalette,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    titleModifier: Modifier = Modifier,
) {
    val cardColor = AlphaTheme.colors.cardSurface
    val border = if (selected) {
        BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
    } else {
        null
    }

    Surface(
        modifier = modifier.clickable(role = Role.RadioButton, onClick = onClick),
        shape = RoundedCornerShape(22.dp),
        color = cardColor,
        border = border,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                QuadrantSwatch(
                    topLeft = hexColor(palette.settingsCanvasHex),
                    topRight = hexColor(palette.settingsCardSurfaceHex),
                    bottomLeft = hexColor(palette.primaryHex),
                    bottomRight = hexColor(palette.okHex),
                )
                if (selected) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "Selected",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = palette.mode.displayName,
                    modifier = titleModifier,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (palette.isDark) "Dark · OKLCH" else "Light · OKLCH",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Stock Android Wallpaper & Style circular 4-quadrant palette swatch. */
@Composable
private fun QuadrantSwatch(
    topLeft: Color,
    topRight: Color,
    bottomLeft: Color,
    bottomRight: Color,
    modifier: Modifier = Modifier,
) {
    val ringColor = MaterialTheme.colorScheme.outlineVariant
    Box(modifier = modifier.size(40.dp)) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val d = size.minDimension
            val arcSize = Size(d, d)
            drawArc(
                color = topLeft,
                startAngle = 180f,
                sweepAngle = 90f,
                useCenter = true,
                topLeft = Offset.Zero,
                size = arcSize,
            )
            drawArc(
                color = topRight,
                startAngle = 270f,
                sweepAngle = 90f,
                useCenter = true,
                topLeft = Offset.Zero,
                size = arcSize,
            )
            drawArc(
                color = bottomRight,
                startAngle = 0f,
                sweepAngle = 90f,
                useCenter = true,
                topLeft = Offset.Zero,
                size = arcSize,
            )
            drawArc(
                color = bottomLeft,
                startAngle = 90f,
                sweepAngle = 90f,
                useCenter = true,
                topLeft = Offset.Zero,
                size = arcSize,
            )
            drawCircle(
                color = ringColor,
                radius = d / 2f,
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.dp.toPx()),
            )
        }
    }
}

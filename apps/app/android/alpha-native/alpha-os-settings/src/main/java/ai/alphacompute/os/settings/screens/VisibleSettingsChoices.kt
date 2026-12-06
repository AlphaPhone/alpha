package ai.alphacompute.os.settings.screens

import ai.alphacompute.ipc.NativeSettingsScreen
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.os.settings.DrawnSettingChoice
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import kotlinx.coroutines.flow.first

internal class VisibleSettingsChoices(val listState: LazyListState) {
    sealed interface Change {
        data class Select(val selected: Boolean, val apply: () -> Boolean) : Change
        data class Open(val apply: suspend () -> Boolean?) : Change
    }

    private inner class Placed(val itemKey: String, val label: String) {
        var coordinates by mutableStateOf<LayoutCoordinates?>(null)
        var selected by mutableStateOf(false)
        var change: Change? = null

        val button = ScreenControl.Button(label) {
            if (bounds() == null) false else when (val requested = change) {
                is Change.Select -> if (!requested.apply()) false else snapshotFlow { selected.takeIf { bounds() != null } }
                    .first { it == null || it == requested.selected }?.let { true }
                is Change.Open -> requested.apply()
                null -> false
            }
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
    fun track(itemKey: String, label: String, selected: Boolean, change: Change? = null, visit: Long? = null): Modifier {
        val row = remember(itemKey, label, visit) { Placed(itemKey, label) }
        DisposableEffect(row) {
            placed[label] = row
            onDispose {
                row.coordinates = null
                placed.remove(label, row)
            }
        }
        SideEffect {
            row.selected = selected
            row.change = change
        }
        return Modifier.onGloballyPositioned { row.coordinates = it }
    }

    fun read(): List<DrawnSettingChoice> = placed.values
        .mapNotNull { row -> row.bounds()?.let { bounds -> bounds to row } }
        .sortedWith(compareBy({ it.first.top }, { it.first.left }))
        .map { (_, row) -> DrawnSettingChoice(NativeSettingsScreen.Choice(row.label, row.selected), row.button.takeIf { row.change != null }) }
}

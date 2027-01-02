package ai.alphacompute.nativeapp.common.screen

import ai.alphacompute.ipc.AlphaIpcContract
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import java.util.UUID

// spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front"
sealed class ScreenControl(val label: String, val role: String) {
    class Heading(label: String) : ScreenControl(label, "heading")
    class ReadOnlyOption(label: String, disabled: Boolean) : ScreenControl(label, if (disabled) "option-disabled" else "option")
    class SelectedOption(label: String) : ScreenControl(label, "selected")
    class Button(label: String, val press: suspend () -> Boolean?) : ScreenControl(label, "button")
    class ReviewedRow(label: String, val press: suspend () -> Boolean?) : ScreenControl(label, AlphaIpcContract.REVIEWED_ROW_ROLE)
    class Toggle(label: String, checked: Boolean, val press: suspend () -> Boolean?) :
        ScreenControl(label, if (checked) "toggle-on" else "toggle-off")
    class Field(label: String, val multiline: Boolean = false, val fill: suspend (String) -> Boolean?) : ScreenControl(label, "field")
}

val screenRowPositions = 1..999_999_999
const val SCREEN_CONTROL_LIMIT = AlphaIpcContract.MAX_SCREEN_CONTROLS

fun Rect.containsScreenRow(row: Rect, rowBottom: Float): Boolean =
    !row.isEmpty && row.left >= left && row.top >= top &&
        row.right <= right && row.bottom <= minOf(bottom, rowBottom)

data class ScreenSurface(val view: String, val layer: String, val controls: List<ScreenControl>)

sealed interface ScreenInput {
    data object Press : ScreenInput
    data class Fill(val value: String) : ScreenInput
}

class ScreenActions<Caller : Any, State : Any>(private val describe: (State) -> ScreenSurface?) {
    data class Target(val id: String, val label: String, val role: String)

    data class Offer(
        val view: String,
        val layer: String,
        val revision: Long,
        val targets: List<Target>,
    )

    private data class LiveOffer<Caller, State>(
        val caller: Caller,
        val state: State,
        val controlsById: Map<String, ScreenControl>,
        val offer: Offer,
    )

    private var revision = 0L
    private var live: LiveOffer<Caller, State>? = null

    fun offer(caller: Caller, state: State?): Offer? {
        val current = live
        if (state != null && current != null && current.caller === caller && current.state === state) {
            return current.offer
        }
        invalidate()
        if (state == null) return null
        val surface = describe(state) ?: return null
        if (surface.controls.size != 1 && surface.controls.any { it is ScreenControl.Heading }) return null
        val controls = surface.controls.associateBy { UUID.randomUUID().toString() }
        val offer = Offer(surface.view, surface.layer, ++revision, controls.map { (id, control) ->
            Target(id, control.label, control.role)
        })
        live = LiveOffer(caller, state, controls, offer)
        return offer
    }

    suspend fun perform(caller: Caller, state: State?, actionId: String, input: ScreenInput): Boolean? {
        val current = live ?: return false
        if (current.caller !== caller || current.state !== state) return false
        val run: (suspend () -> Boolean?) = when (val control = current.controlsById[actionId]) {
            is ScreenControl.Button -> control.press.takeIf { input == ScreenInput.Press }
            is ScreenControl.ReviewedRow -> control.press.takeIf { input == ScreenInput.Press }
            is ScreenControl.Toggle -> control.press.takeIf { input == ScreenInput.Press }
            is ScreenControl.Field -> {
                val value = (input as? ScreenInput.Fill)?.value ?: return false
                if (value.length > 4000 || value.any {
                    it == '\u2028' || it == '\u2029' ||
                        (it.isISOControl() && !(control.multiline && (it == '\t' || it == '\n')))
                }) return false
                val fill: suspend () -> Boolean? = { control.fill(value) }
                fill
            }
            is ScreenControl.Heading, is ScreenControl.ReadOnlyOption, is ScreenControl.SelectedOption, null -> null
        } ?: return false
        invalidate()
        return run()
    }

    fun invalidate(): Caller? {
        val caller = live?.caller
        live = null
        return caller
    }
}

fun LazyListState.showsGroup(key: Any, index: Int? = null): Boolean =
    !isScrollInProgress && layoutInfo.visibleItemsInfo.any { it.key == key && (index == null || it.index == index) }

fun LazyListState.showsItem(key: Any, index: Int? = null): Boolean {
    val layout = layoutInfo
    return !isScrollInProgress && layout.visibleItemsInfo.any {
        it.key == key && (index == null || it.index == index) &&
            it.offset >= layout.viewportStartOffset && it.offset + it.size <= layout.viewportEndOffset
    }
}

fun LazyGridState.showsItem(key: Any, index: Int): Boolean {
    val layout = layoutInfo
    return !isScrollInProgress && layout.visibleItemsInfo.any {
        it.key == key && it.index == index &&
            it.offset.y >= layout.viewportStartOffset && it.offset.y + it.size.height <= layout.viewportEndOffset
    }
}

fun LazyStaggeredGridState.showsItem(key: Any, index: Int): Boolean {
    val layout = layoutInfo
    return !isScrollInProgress && layout.visibleItemsInfo.any {
        it.key == key && it.index == index &&
            it.offset.y >= layout.viewportStartOffset && it.offset.y + it.size.height <= layout.viewportEndOffset
    }
}

class ScreenPlacements<Group : Any>(private val main: Group, private val changed: () -> Unit) {
    private class Placement<Group>(
        val group: Group,
        val label: String,
        val coordinates: LayoutCoordinates,
        val current: () -> Boolean,
    )
    private val mounted = mutableMapOf<Any, Placement<Group>>()

    internal fun report(mount: Any, group: Group, label: String, coordinates: LayoutCoordinates?, current: () -> Boolean = { true }) {
        if (coordinates == null) mounted.remove(mount)
        else mounted[mount] = Placement(group, label, coordinates, current)
        changed()
    }

    fun visible(group: Group, include: (String, Rect) -> Boolean = { _, _ -> true }): Set<String> {
        val targets = mutableSetOf<String>()
        for (item in mounted.values) {
            if (!item.coordinates.isAttached || !item.current()) continue
            if (item.group != group) {
                if (item.group != main) return emptySet()
                continue
            }
            val bounds = item.coordinates.boundsInWindow()
            if (bounds.isEmpty || bounds.width + 1 < item.coordinates.size.width ||
                bounds.height + 1 < item.coordinates.size.height || !include(item.label, bounds)
            ) continue
            if (!targets.add(item.label)) return emptySet()
        }
        return targets
    }
}

@Composable
fun <Group : Any> Modifier.screenPlacement(
    placements: ScreenPlacements<Group>,
    group: Group,
    label: String,
    current: () -> Boolean = { true },
): Modifier {
    val mount = remember(placements, group, label) { Any() }
    val check = rememberUpdatedState(current)
    DisposableEffect(mount) {
        onDispose { placements.report(mount, group, label, null) }
    }
    return onGloballyPositioned { placements.report(mount, group, label, it) { check.value() } }
}

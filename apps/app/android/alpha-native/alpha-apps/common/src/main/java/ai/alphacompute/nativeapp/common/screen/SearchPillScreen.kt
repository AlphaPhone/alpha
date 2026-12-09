package ai.alphacompute.nativeapp.common.screen

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

const val CLEAR_SEARCH_LABEL = "Clear search"

enum class SearchPillDrawing { EMPTY, CLEARABLE }

class MountedSearchPill(internal val read: () -> SearchPillDrawing?, internal val clear: () -> Unit)

class DrawnSearchPill<State : Any> internal constructor(
    internal val state: State,
    internal val mount: MountedSearchPill,
    internal val drawing: SearchPillDrawing,
    private val frames: SearchPillFrames<State>,
) {
    fun clearButton(states: StateFlow<State>, expected: State): ScreenControl.Button? =
        if (drawing != SearchPillDrawing.CLEARABLE) null else ScreenControl.Button(CLEAR_SEARCH_LABEL) {
            frames.clear(this, states, expected)
        }
}

class SearchPillFrames<State : Any> {
    private var mounted: MountedSearchPill? = null
    private val drawn = MutableStateFlow<DrawnSearchPill<State>?>(null)

    fun placed(pill: MountedSearchPill, visible: Boolean) {
        if (visible) mounted = pill else if (mounted === pill) mounted = null
    }

    fun capture(state: State?): DrawnSearchPill<State>? {
        val mount = mounted
        val drawing = mount?.read()
        val next = if (state == null || mount == null || drawing == null) null else {
            drawn.value?.takeIf { it.state === state && it.mount === mount && it.drawing == drawing }
                ?: DrawnSearchPill(state, mount, drawing, this)
        }
        drawn.value = next
        return next
    }

    internal suspend fun clear(before: DrawnSearchPill<State>, states: StateFlow<State>, expected: State): Boolean? {
        if (states.value !== before.state || drawn.value !== before || mounted !== before.mount ||
            before.mount.read() != SearchPillDrawing.CLEARABLE) return false
        before.mount.clear()
        val after = states.value
        if (after === before.state || after != expected) return null
        val (state, frame) = combine(states, drawn) { live, rendered -> live to rendered }.first { (live, rendered) ->
            live !== after || (rendered?.state === after &&
                (rendered.mount !== before.mount || rendered.drawing == SearchPillDrawing.EMPTY))
        }
        return if (state === after && states.value === after && frame?.state === after && drawn.value === frame &&
            frame.mount === before.mount && mounted === before.mount && frame.drawing == SearchPillDrawing.EMPTY &&
            before.mount.read() == SearchPillDrawing.EMPTY) true else null
    }
}

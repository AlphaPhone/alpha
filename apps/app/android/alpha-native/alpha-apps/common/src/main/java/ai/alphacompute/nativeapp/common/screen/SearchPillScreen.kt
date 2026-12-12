package ai.alphacompute.nativeapp.common.screen

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

const val CLEAR_SEARCH_LABEL = "Clear search"

data class SearchPillDrawing(
    val text: String,
    val clearVisible: Boolean = false,
    val emptyHintVisible: Boolean = false,
) {
    internal val showsField: Boolean get() = text.isNotEmpty() || emptyHintVisible
}

class MountedSearchPill(internal val read: () -> SearchPillDrawing?)

internal class SearchForegroundVisit

class DrawnSearchPill<State : Any> internal constructor(
    internal val state: State,
    internal val mount: MountedSearchPill,
    internal val drawing: SearchPillDrawing,
    internal val foreground: SearchForegroundVisit,
    private val frames: SearchPillFrames<State>,
) {
    val clearVisible: Boolean get() = drawing.clearVisible

    fun sameFieldAs(other: DrawnSearchPill<State>): Boolean =
        mount === other.mount && foreground === other.foreground

    fun fillField(label: String, states: StateFlow<State>, replace: (State, String) -> State?): ScreenControl.Field =
        ScreenControl.Field(label) { value -> frames.replace(this, states, replace, value) }

    fun clearButton(states: StateFlow<State>, replace: (State, String) -> State?): ScreenControl.Button? =
        if (!drawing.clearVisible) null else ScreenControl.Button(CLEAR_SEARCH_LABEL) {
            frames.replace(this, states, replace, "")
        }
}

class SearchPillFrames<State : Any>(private val queryOf: (State) -> String) {
    private data class Frame<State : Any>(
        val foreground: SearchForegroundVisit? = null,
        val mount: MountedSearchPill? = null,
        val drawn: DrawnSearchPill<State>? = null,
    )

    private val current = MutableStateFlow(Frame<State>())

    fun foregroundChanged(visible: Boolean) {
        current.update { frame ->
            if (visible == (frame.foreground != null)) frame
            else frame.copy(foreground = if (visible) SearchForegroundVisit() else null, drawn = null)
        }
    }

    fun placed(pill: MountedSearchPill, visible: Boolean) {
        current.update { frame ->
            val mount = if (visible) pill else frame.mount.takeUnless { it === pill }
            if (frame.mount === mount) frame else frame.copy(mount = mount, drawn = null)
        }
    }

    fun capture(state: State?): DrawnSearchPill<State>? {
        current.update { frame ->
            val mount = frame.mount
            val visit = frame.foreground
            val drawing = mount?.read()
            val next = if (state == null || mount == null || visit == null || drawing == null ||
                !drawing.showsField || drawing.text != queryOf(state)
            ) null else {
                frame.drawn?.takeIf { it.state === state && it.drawing == drawing }
                    ?: DrawnSearchPill(state, mount, drawing, visit, this)
            }
            frame.copy(drawn = next)
        }
        return current.value.drawn
    }

    internal suspend fun replace(
        before: DrawnSearchPill<State>,
        states: StateFlow<State>,
        replace: (State, String) -> State?,
        value: String,
    ): Boolean? {
        if (states.value !== before.state || current.value.drawn !== before || before.mount.read() != before.drawing) return false
        val after = replace(before.state, value) ?: return false
        if (queryOf(after) != value) return null
        fun confirms(state: State, frame: Frame<State>): Boolean? {
            if (state !== after || frame.mount !== before.mount || frame.foreground !== before.foreground) return false
            return true.takeIf { frame.drawn?.state === after && before.mount.read()?.let { it.showsField && it.text == value } == true }
        }
        val settled = combine(states, current, ::confirms).first { it != null }
        return true.takeIf { settled == true && confirms(states.value, current.value) == true }
    }
}

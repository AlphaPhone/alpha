package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

internal enum class AssistantPanel(val layer: String) {
    CHAT("assistant-chat"),
    THREADS("assistant-threads"),
    RUNTIME("assistant-runtime"),
}

internal enum class AssistantNavigationControl(val label: String, val from: AssistantPanel, val to: AssistantPanel) {
    OPEN_THREADS("Threads", AssistantPanel.CHAT, AssistantPanel.THREADS),
    CLOSE_THREADS("Close threads", AssistantPanel.THREADS, AssistantPanel.CHAT),
    OPEN_RUNTIME("Runtime status", AssistantPanel.CHAT, AssistantPanel.RUNTIME),
    CLOSE_RUNTIME("Close runtime status", AssistantPanel.RUNTIME, AssistantPanel.CHAT),
}

class AssistantNavigationFrame internal constructor(
    internal val state: AssistantUiState,
    internal val panel: AssistantPanel,
    internal val controls: Set<AssistantNavigationControl>,
)

internal class AssistantScreenNavigation(
    private val currentState: () -> AssistantUiState,
    private val onRendered: (AssistantNavigationFrame?) -> Unit,
) {
    private val placements = mutableMapOf<AssistantNavigationControl, () -> Boolean>()
    private val rendered = MutableStateFlow<AssistantNavigationFrame?>(null)
    private var drawnState: AssistantUiState? = null
    private var shownPanel: () -> AssistantPanel? = { null }
    private var press: suspend (AssistantNavigationControl) -> Unit = {}
    var drawerWidth = 0
        private set

    fun drawerMeasured(width: Int) {
        drawerWidth = width
        current()
    }

    fun committed(
        state: AssistantUiState,
        panel: () -> AssistantPanel?,
        onPress: suspend (AssistantNavigationControl) -> Unit,
    ) {
        drawnState = state
        shownPanel = panel
        press = onPress
        current()
    }

    fun placed(control: AssistantNavigationControl, drawn: () -> Boolean) {
        placements[control] = drawn
        current()
    }

    fun removed(control: AssistantNavigationControl) {
        placements.remove(control)
        current()
    }

    fun current(): AssistantNavigationFrame? {
        val state = drawnState?.takeIf { it === currentState() && !it.isVoiceSheetOpen }
        val panel = if (state == null) null else shownPanel()?.takeUnless {
            it != AssistantPanel.RUNTIME && placements.containsKey(AssistantNavigationControl.CLOSE_RUNTIME)
        }
        val controls = placements.filter { (control, drawn) -> control.from == panel && drawn() }.keys
        val before = rendered.value
        val frame = when {
            state == null || panel == null || controls.isEmpty() -> null
            before != null && before.state === state && before.panel == panel && before.controls == controls -> before
            else -> AssistantNavigationFrame(state, panel, controls)
        }
        onRendered(frame)
        rendered.value = frame
        return frame
    }

    fun describe(frame: AssistantNavigationFrame): ScreenSurface =
        ScreenSurface("assistant", frame.panel.layer, frame.controls.map { control ->
            ScreenControl.Button(control.label) {
                if (current() !== frame) return@Button false
                press(control)
                rendered.first { destination -> destination.matches(frame, control.to) }
                if (current().matches(frame, control.to)) true else null
            }
        })

    private fun AssistantNavigationFrame?.matches(source: AssistantNavigationFrame, target: AssistantPanel): Boolean =
        this != null && panel == target && state.activeThreadId == source.state.activeThreadId &&
            state.composerText == source.state.composerText && state.attachedScreenshots == source.state.attachedScreenshots
}

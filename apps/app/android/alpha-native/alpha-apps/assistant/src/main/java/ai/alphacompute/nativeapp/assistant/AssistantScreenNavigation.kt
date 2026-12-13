package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

internal enum class AssistantPanel(val layer: String) {
    CHAT("assistant-chat"),
    ATTACH("assistant-attach"),
    SEARCH("assistant-search"),
    THREADS("assistant-threads"),
    RUNTIME("assistant-runtime"),
    VOICE_FALLBACK("assistant-voice-fallback"),
}

internal sealed interface AssistantScreenControl {
    val label: String
    val from: AssistantPanel
}

internal class AssistantSearch(val query: String)

internal data object AssistantSearchControl : AssistantScreenControl {
    override val label = "Search messages"
    override val from = AssistantPanel.SEARCH
}

internal data object AssistantComposerControl : AssistantScreenControl {
    override val label = "Message Alpha"
    override val from = AssistantPanel.CHAT
}

internal data object AssistantVoicePromptControl : AssistantScreenControl {
    override val label = "Voice prompt"
    override val from = AssistantPanel.VOICE_FALLBACK
}

internal data object AssistantNewThreadControl : AssistantScreenControl {
    override val label = "New"
    override val from = AssistantPanel.THREADS
}

internal enum class AssistantNavigationControl(
    override val label: String,
    override val from: AssistantPanel,
    val to: AssistantPanel,
) : AssistantScreenControl {
    OPEN_ATTACH("Attach", AssistantPanel.CHAT, AssistantPanel.ATTACH),
    OPEN_SEARCH("Search chat", AssistantPanel.ATTACH, AssistantPanel.SEARCH),
    CLOSE_SEARCH("Close search", AssistantPanel.SEARCH, AssistantPanel.CHAT),
    OPEN_THREADS("Threads", AssistantPanel.CHAT, AssistantPanel.THREADS),
    CLOSE_THREADS("Close threads", AssistantPanel.THREADS, AssistantPanel.CHAT),
    OPEN_RUNTIME("Runtime status", AssistantPanel.CHAT, AssistantPanel.RUNTIME),
    CLOSE_RUNTIME("Close runtime status", AssistantPanel.RUNTIME, AssistantPanel.CHAT),
    CLOSE_VOICE_INPUT("Close voice input", AssistantPanel.VOICE_FALLBACK, AssistantPanel.CHAT),
}

class AssistantNavigationFrame internal constructor(
    internal val visit: Any,
    internal val state: AssistantUiState,
    internal val panel: AssistantPanel,
    internal val controls: Set<AssistantScreenControl>,
    internal val search: AssistantSearch?,
)

internal class AssistantScreenNavigation(
    private val currentState: () -> AssistantUiState?,
    private val changeComposer: (String) -> Unit,
    private val changeVoicePrompt: (AssistantUiState, String) -> Boolean,
    private val canStartThread: () -> Boolean,
    private val startNewThread: (AssistantUiState) -> AssistantThread?,
    private val onRendered: (AssistantNavigationFrame?) -> Unit,
) {
    private val placements = mutableMapOf<AssistantScreenControl, () -> Boolean>()
    private data class Presentation(val visit: Any, val frame: AssistantNavigationFrame?)
    private val rendered = MutableStateFlow(Presentation(Any(), null))
    private var drawnState: AssistantUiState? = null
    private var drawnSearch: AssistantSearch? = null
    private var changeSearch: (AssistantSearch) -> Unit = {}
    private var shownPanel: () -> AssistantPanel? = { null }
    private var press: suspend (AssistantNavigationControl) -> Boolean = { false }
    var drawerWidth = 0
        private set

    fun drawerMeasured(width: Int) {
        drawerWidth = width
        current()
    }

    fun committed(
        state: AssistantUiState,
        panel: () -> AssistantPanel?,
        search: AssistantSearch? = null,
        onSearchChange: (AssistantSearch) -> Unit = {},
        onPress: suspend (AssistantNavigationControl) -> Boolean,
    ) {
        drawnState = state
        drawnSearch = search
        changeSearch = onSearchChange
        shownPanel = panel
        press = onPress
        current()
    }

    fun placed(control: AssistantScreenControl, drawn: () -> Boolean) {
        placements[control] = drawn
        current()
    }

    fun removed(control: AssistantScreenControl) {
        placements.remove(control)
        current()
    }

    fun retire() {
        rendered.value = Presentation(Any(), null)
        onRendered(null)
    }

    fun current(): AssistantNavigationFrame? {
        val state = drawnState?.takeIf { it === currentState() }
        val panel = if (state == null) null else shownPanel()?.takeUnless {
            (state.isAttachSheetOpen != (it == AssistantPanel.ATTACH)) ||
                (it != AssistantPanel.ATTACH && placements.containsKey(AssistantNavigationControl.OPEN_SEARCH)) ||
                (it == AssistantPanel.SEARCH && drawnSearch == null) ||
                (it == AssistantPanel.CHAT && (drawnSearch != null || placements.containsKey(AssistantSearchControl))) ||
                (state.isVoiceSheetOpen != (it == AssistantPanel.VOICE_FALLBACK)) ||
                (it == AssistantPanel.VOICE_FALLBACK && !state.canFillVoicePrompt) ||
                (it != AssistantPanel.VOICE_FALLBACK && placements.keys.any { control -> control.from == AssistantPanel.VOICE_FALLBACK }) ||
                (it != AssistantPanel.RUNTIME && placements.containsKey(AssistantNavigationControl.CLOSE_RUNTIME))
        }
        val controls = placements.filter { (control, drawn) ->
            control.from == panel && when (control) {
                AssistantNavigationControl.OPEN_ATTACH -> state?.canOpenAttachments == true
                AssistantNavigationControl.CLOSE_VOICE_INPUT -> state?.canCloseEmptyVoiceInput == true
                AssistantNewThreadControl -> state?.canStartEmptyThread == true && canStartThread()
                else -> true
            } && drawn()
        }.keys
        val (visit, before) = rendered.value
        val frame = when {
            state == null || panel == null || controls.isEmpty() -> null
            before != null && before.state === state && before.panel == panel && before.controls == controls && before.search === drawnSearch -> before
            else -> AssistantNavigationFrame(visit, state, panel, controls, drawnSearch)
        }
        onRendered(frame)
        if (before !== frame) rendered.value = Presentation(visit, frame)
        return frame
    }

    fun describe(frame: AssistantNavigationFrame): ScreenSurface =
        ScreenSurface("assistant", frame.panel.layer, frame.controls.map { control ->
            when (control) {
                is AssistantNavigationControl -> ScreenControl.Button(control.label) {
                    if (current() !== frame) return@Button false
                    if (!press(control)) return@Button false
                    val target = if (control.to == AssistantPanel.CHAT && frame.search != null &&
                        control != AssistantNavigationControl.CLOSE_SEARCH
                    ) AssistantPanel.SEARCH else control.to
                    confirm(frame) { it.matches(frame, target) }
                }
                AssistantNewThreadControl -> ScreenControl.Button(control.label) {
                    if (current() !== frame) return@Button false
                    val created = runCatching { startNewThread(frame.state) }.getOrElse { return@Button null }
                        ?: return@Button false
                    if (!press(AssistantNavigationControl.CLOSE_THREADS)) return@Button null
                    current()
                    val destination = awaitFrame(frame) { destination ->
                        destination != null && (!destination.state.showsNewThread(frame.state, created) ||
                            destination.panel == AssistantPanel.CHAT && AssistantComposerControl in destination.controls)
                    }
                    if (destination?.panel == AssistantPanel.CHAT && AssistantComposerControl in destination.controls &&
                        destination.state.showsNewThread(frame.state, created)
                    ) true else null
                }
                AssistantSearchControl -> ScreenControl.Field(control.label) { value ->
                    if (current() !== frame || value.isBlank()) return@Field false
                    val written = AssistantSearch(value)
                    changeSearch(written)
                    confirm(frame) {
                        it != null && it.search === written && AssistantSearchControl in it.controls &&
                            it.matches(frame, AssistantPanel.SEARCH)
                    }
                }
                AssistantComposerControl -> ScreenControl.Field(control.label, multiline = true) { value ->
                    if (current() !== frame || value.isBlank()) return@Field false
                    changeComposer(value)
                    confirm(frame) { it.showsDraft(frame, value) }
                }
                AssistantVoicePromptControl -> ScreenControl.Field(control.label, multiline = true) { value ->
                    if (current() !== frame || value.isBlank() || !changeVoicePrompt(frame.state, value)) return@Field false
                    val written = currentState()?.voiceInput?.takeIf { it.transcript == value } ?: return@Field null
                    confirm(frame) { it.showsVoicePrompt(frame, written) }
                }
            }
        })

    private suspend fun awaitFrame(
        source: AssistantNavigationFrame,
        ready: (AssistantNavigationFrame?) -> Boolean,
    ): AssistantNavigationFrame? {
        if (rendered.first { it.visit !== source.visit || ready(it.frame) }.visit !== source.visit) return null
        return current()?.takeIf { it.visit === source.visit }
    }

    private suspend fun confirm(
        source: AssistantNavigationFrame,
        matches: (AssistantNavigationFrame?) -> Boolean,
    ): Boolean? = if (matches(awaitFrame(source, matches))) true else null

    private fun AssistantUiState.showsNewThread(before: AssistantUiState, created: AssistantThread): Boolean =
        canStartEmptyThread && voiceVisit == before.voiceVisit && activeThreadId == created.id &&
            threads.firstOrNull() === created && threads.drop(1) == before.threads

    private fun AssistantNavigationFrame?.showsDraft(source: AssistantNavigationFrame, value: String): Boolean =
        this != null && AssistantComposerControl in controls && matches(source, AssistantPanel.CHAT, value)

    private fun AssistantNavigationFrame?.showsVoicePrompt(source: AssistantNavigationFrame, written: AssistantVoiceInput): Boolean =
        this != null && state.voiceInput === written && AssistantVoicePromptControl in controls && matches(source, AssistantPanel.VOICE_FALLBACK)

    private fun AssistantNavigationFrame?.matches(
        source: AssistantNavigationFrame,
        target: AssistantPanel,
        draft: String = source.state.composerText,
    ): Boolean = this != null && panel == target && state.activeThreadId == source.state.activeThreadId &&
        state.noticePage == source.state.noticePage && state.editorVisit == source.state.editorVisit &&
        state.composerText == draft && state.attachedScreenshots == source.state.attachedScreenshots &&
        (source.panel != AssistantPanel.VOICE_FALLBACK || state.voiceVisit == source.state.voiceVisit)
}

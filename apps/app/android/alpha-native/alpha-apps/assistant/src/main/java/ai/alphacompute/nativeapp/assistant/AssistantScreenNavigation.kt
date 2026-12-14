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

internal class AssistantSearch(val query: String, private val cursor: Int = 0) {
    fun indexIn(matches: List<Int>): Int = cursor.takeIf { it in matches.indices } ?: 0

    fun move(step: AssistantSearchStep, matches: List<Int>): AssistantSearch? =
        if (matches.isEmpty()) null else AssistantSearch(query, (indexIn(matches) + step.delta).mod(matches.size))
}

internal fun assistantSearchMatches(turns: List<AssistantTurn>, query: String): List<Int> {
    val needle = query.trim()
    if (needle.isEmpty()) return emptyList()
    return turns.mapIndexedNotNull { index, turn -> index.takeIf { turn.text.contains(needle, ignoreCase = true) } }
}

internal enum class AssistantSearchStep(override val label: String, val delta: Int) : AssistantScreenControl {
    PREVIOUS("Previous match", -1),
    NEXT("Next match", 1);

    override val from = AssistantPanel.SEARCH
}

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

private const val RUNTIME_STATUS = "Runtime status"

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
    OPEN_RUNTIME(RUNTIME_STATUS, AssistantPanel.CHAT, AssistantPanel.RUNTIME),
    OPEN_RUNTIME_FROM_THREADS(RUNTIME_STATUS, AssistantPanel.THREADS, AssistantPanel.RUNTIME),
    CLOSE_RUNTIME("Close runtime status", AssistantPanel.RUNTIME, AssistantPanel.CHAT),
    CLOSE_VOICE_INPUT("Close voice input", AssistantPanel.VOICE_FALLBACK, AssistantPanel.CHAT),
}

class AssistantNavigationFrame internal constructor(
    internal val visit: Any,
    internal val state: AssistantUiState,
    internal val panel: AssistantPanel,
    internal val controls: Set<AssistantScreenControl>,
    internal val search: AssistantSearch?,
    internal val highlighted: Boolean,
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
    private var searchMatches: List<Int> = emptyList()
    private var highlighted: AssistantSearch? = null
    private var changeSearch: (AssistantSearch) -> Unit = {}
    private var shownPanel: () -> AssistantPanel? = { null }
    private var press: suspend (AssistantNavigationControl) -> Boolean = { false }
    var drawerWidth = 0
        private set

    fun drawerMeasured(width: Int) {
        drawerWidth = width
        current()
    }

    suspend fun openRuntimeFromThreads(
        state: AssistantUiState,
        closeDrawer: suspend () -> Boolean,
        openRuntime: () -> Unit,
    ): Boolean {
        val visit = rendered.value.visit
        if (currentState() !== state || !closeDrawer()) return false
        if (rendered.value.visit !== visit || currentState() !== state) return false
        openRuntime()
        return true
    }

    fun committed(
        state: AssistantUiState,
        panel: () -> AssistantPanel?,
        search: AssistantSearch? = null,
        onSearchChange: (AssistantSearch) -> Unit = {},
        matches: List<Int> = emptyList(),
        onPress: suspend (AssistantNavigationControl) -> Boolean,
    ) {
        if (drawnSearch !== search || drawnState !== state) highlighted = null
        drawnState = state
        drawnSearch = search
        searchMatches = matches
        changeSearch = onSearchChange
        shownPanel = panel
        press = onPress
        current()
    }

    fun matchDrawn(search: AssistantSearch, turn: Int) {
        if (drawnSearch !== search || highlighted === search || searchMatches.getOrNull(search.indexIn(searchMatches)) != turn) return
        highlighted = search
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
        highlighted = null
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
                (state.isRuntimeSheetOpen != (it == AssistantPanel.RUNTIME)) ||
                (it != AssistantPanel.RUNTIME && placements.containsKey(AssistantNavigationControl.CLOSE_RUNTIME))
        }
        val visible = placements.filter { (control, drawn) ->
            control.from == panel && when (control) {
                AssistantNavigationControl.OPEN_ATTACH -> state?.canOpenAttachments == true
                AssistantNavigationControl.CLOSE_VOICE_INPUT -> state?.canCloseEmptyVoiceInput == true
                AssistantNewThreadControl -> state?.canStartEmptyThread == true && canStartThread()
                else -> true
            } && drawn()
        }.keys
        val canStep = searchMatches.isNotEmpty() && AssistantSearchControl in visible &&
            AssistantNavigationControl.CLOSE_SEARCH in visible && visible.containsAll(AssistantSearchStep.entries)
        val controls = if (panel == AssistantPanel.SEARCH && !canStep) visible - AssistantSearchStep.entries else visible
        val matchDrawn = highlighted != null && highlighted === drawnSearch
        val (visit, before) = rendered.value
        val frame = when {
            state == null || panel == null || controls.isEmpty() -> null
            before != null && before.state === state && before.panel == panel && before.controls == controls &&
                before.search === drawnSearch && before.highlighted == matchDrawn -> before
            else -> AssistantNavigationFrame(visit, state, panel, controls, drawnSearch, matchDrawn)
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
                is AssistantSearchStep -> ScreenControl.Button(control.label) {
                    if (current() !== frame) return@Button false
                    val moved = frame.search?.move(control, searchMatches) ?: return@Button false
                    changeSearch(moved)
                    val result = awaitFrame(frame) { next ->
                        next != null && (next.state !== frame.state || next.panel != AssistantPanel.SEARCH ||
                            next.search !== frame.search && (next.search !== moved || next.highlighted))
                    }
                    true.takeIf {
                        result != null && result.state === frame.state && result.search === moved && result.highlighted &&
                            control in result.controls && result.matches(frame, AssistantPanel.SEARCH)
                    }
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

package ai.alphacompute.nativeapp.workflows

import ai.alphacompute.nativeapp.common.screen.DrawnSearchPill
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import ai.alphacompute.nativeapp.common.screen.SearchPillFrames
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

internal const val WORKFLOWS_SEARCH_LABEL = "Search routines"

internal enum class WorkflowLayer(val id: String) {
    LIST("workflows-list"),
    ADD("workflows-add"),
    FILTERS("workflows-filters"),
    DETAIL("workflows-detail"),
    EDITOR("workflows-editor"),
}

internal fun WorkflowsUiState.layer(): WorkflowLayer? = when {
    panel == WorkflowsPanel.ROUTINE_MENU -> null
    editorDraft != null -> if (editorDraft.editingTriggerId == null) WorkflowLayer.EDITOR else null
    selectedRoutine != null -> WorkflowLayer.DETAIL
    panel == WorkflowsPanel.FILTERS -> WorkflowLayer.FILTERS
    panel == WorkflowsPanel.ADD || panel == WorkflowsPanel.MORE -> WorkflowLayer.ADD
    else -> WorkflowLayer.LIST
}

class WorkflowsScreenFrame internal constructor(
    internal val state: WorkflowsUiState,
    internal val layer: WorkflowLayer,
    internal val visible: Set<String>,
    internal val search: DrawnSearchPill<WorkflowsUiState>?,
)

internal class WorkflowsScreenFrames {
    val pills = SearchPillFrames<WorkflowsUiState> { it.searchQuery }
    private var visit = Any()
    private val drawn = MutableStateFlow<WorkflowsScreenFrame?>(null)

    fun leave() {
        visit = Any()
        drawn.value = null
        pills.foregroundChanged(false)
    }

    fun capture(state: WorkflowsUiState?, visible: Set<String>): WorkflowsScreenFrame? {
        val layer = state?.layer()
        val search = pills.capture(state?.takeIf { layer == WorkflowLayer.FILTERS })
        val current = drawn.value
        if (state == null || layer == null || (visible.isEmpty() && search == null)) {
            drawn.value = null
        } else if (current == null || current.state !== state || current.visible != visible || current.search !== search) {
            drawn.value = WorkflowsScreenFrame(state, layer, visible, search)
        }
        return drawn.value
    }

    suspend fun confirm(frame: WorkflowsScreenFrame, store: WorkflowsStore, field: String?, change: () -> Unit): Boolean? {
        if (drawn.value !== frame || store.uiState.value !== frame.state) return false
        val origin = visit
        change()
        val expected = store.uiState.value
        if (expected === frame.state) return false
        val next = drawn.first { it != null && it !== frame }
        return true.takeIf {
            origin === visit && next != null && drawn.value === next && next.state === expected &&
                store.uiState.value === expected && (field == null || field in next.visible)
        }
    }
}

// spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review"
internal fun WorkflowsStore.workflowsScreenSurface(frame: WorkflowsScreenFrame, frames: WorkflowsScreenFrames): ScreenSurface? {
    val state = frame.state
    val controls = mutableListOf<ScreenControl>()
    fun button(label: String, press: () -> Unit) {
        if (label in frame.visible) controls.add(ScreenControl.Button(label) {
            frames.confirm(frame, this, null, press)
        })
    }
    fun field(label: String, multiline: Boolean, update: (ScheduledWorkflowDraft, String) -> ScheduledWorkflowDraft) {
        if (label in frame.visible) controls.add(ScreenControl.Field(label, multiline) { value ->
            frames.confirm(frame, this, label) { updateEditorDraft { update(it, value) } }
        })
    }

    when (frame.layer) {
        WorkflowLayer.LIST -> {
            button("Filter workflows") { showPanel(WorkflowsPanel.FILTERS) }
            button("Add to Workflows") { showPanel(WorkflowsPanel.ADD) }
        }
        WorkflowLayer.ADD -> {
            button("Back") { showPanel(WorkflowsPanel.LIST) }
            button("Automation") { openNewTriggerEditor() }
            button("Scheduled digest", ::openDigestEditor)
            if (state.panel == WorkflowsPanel.MORE) {
                button("Fewer options") { showPanel(WorkflowsPanel.ADD) }
            } else {
                button("More options") { showPanel(WorkflowsPanel.MORE) }
            }
        }
        WorkflowLayer.DETAIL -> button("Back", ::closeRoutineDetail)
        WorkflowLayer.FILTERS -> {
            button("Close filters") { showPanel(WorkflowsPanel.LIST) }
            frame.search?.let { search ->
                fun replace(before: WorkflowsUiState, text: String): WorkflowsUiState? {
                    if (uiState.value !== before) return null
                    updateSearch(text)
                    return uiState.value
                }
                controls.add(search.fillField(WORKFLOWS_SEARCH_LABEL, uiState, ::replace))
                search.clearButton(uiState, ::replace)?.let(controls::add)
            }
        }
        WorkflowLayer.EDITOR -> {
            button("Close editor", ::closeEditor)
            field("Name", false) { draft, value -> draft.copy(displayName = value) }
            field("Instructions", true) { draft, value -> draft.copy(instructions = value) }
        }
    }
    return ScreenSurface("workflows", frame.layer.id, controls).takeIf { controls.isNotEmpty() }
}

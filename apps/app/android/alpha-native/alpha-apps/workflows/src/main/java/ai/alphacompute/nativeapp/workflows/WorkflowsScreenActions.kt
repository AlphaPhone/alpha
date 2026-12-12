package ai.alphacompute.nativeapp.workflows

import ai.alphacompute.nativeapp.common.screen.DrawnSearchPill
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import ai.alphacompute.nativeapp.common.screen.SearchPillFrames
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

internal const val WORKFLOWS_SEARCH_LABEL = "Search routines"
internal const val WORKFLOWS_REFRESH_LABEL = "Refresh workflows"

internal enum class WorkflowLayer(val id: String) {
    LIST("workflows-list"),
    ADD("workflows-add"),
    FILTERS("workflows-filters"),
    DETAIL("workflows-detail"),
    EDITOR("workflows-editor"),
}

internal fun WorkflowsUiState.layer(): WorkflowLayer? = when {
    review != null || routineReview != null || savingEditor || panel == WorkflowsPanel.ROUTINE_MENU -> null
    editorDraft != null -> if (editorDraft.editingTriggerId == null) WorkflowLayer.EDITOR else null
    selectedRoutine != null -> WorkflowLayer.DETAIL
    showsFilters -> WorkflowLayer.FILTERS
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
    private val visit = MutableStateFlow(Any())
    private val drawn = MutableStateFlow<WorkflowsScreenFrame?>(null)

    fun leave() {
        visit.value = Any()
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

    suspend fun confirm(
        frame: WorkflowsScreenFrame,
        store: WorkflowsStore,
        destination: String?,
        change: suspend () -> WorkflowsUiState?,
    ): Boolean? {
        if (drawn.value !== frame || store.uiState.value !== frame.state) return false
        val origin = visit.value
        val expected = change() ?: return false.takeIf { store.uiState.value === frame.state }
        if (visit.value !== origin || store.uiState.value !== expected) return null
        if (expected === frame.state) return false
        fun confirmed(next: WorkflowsScreenFrame?) =
            next != null && next.state === expected && (destination == null || destination in next.visible)
        val observed = combine(visit, store.uiState, drawn) { active, live, next ->
            if (active !== origin || live !== expected) false else true.takeIf { confirmed(next) }
        }.first { it != null }
        return true.takeIf {
            observed == true && visit.value === origin && store.uiState.value === expected && confirmed(drawn.value)
        }
    }
}

// spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front"
internal fun WorkflowsStore.workflowsScreenSurface(frame: WorkflowsScreenFrame, frames: WorkflowsScreenFrames): ScreenSurface? {
    val state = frame.state
    val controls = mutableListOf<ScreenControl>()
    fun button(label: String, press: () -> Unit) {
        if (label in frame.visible) controls.add(ScreenControl.Button(label) {
            frames.confirm(frame, this, null) {
                press()
                uiState.value
            }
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
            val picks = state.pickedFilters
            if (WORKFLOWS_REFRESH_LABEL in frame.visible && state.agentLive && !state.isLoading) {
                controls.add(ScreenControl.Button(WORKFLOWS_REFRESH_LABEL) {
                    frames.confirm(frame, this, WORKFLOWS_REFRESH_LABEL) {
                        if (!refreshAll(state)) null else uiState.value.takeIf {
                            it.layer() == WorkflowLayer.FILTERS && it.agentLive && !it.isLoading && !it.incomplete
                        }
                    }
                })
            }
            if (picks == state.filters) button("Close filters") { showPanel(WorkflowsPanel.LIST) }
            for (choice in picks.types + picks.statuses) {
                val label = choice.label
                if (label !in frame.visible) continue
                if (choice.filters == picks) {
                    controls.add(ScreenControl.SelectedOption(label))
                } else {
                    controls.add(ScreenControl.Button(label) {
                        frames.confirm(frame, this, label) { pickFilters(state, choice.filters) }
                    })
                }
            }
            if ("Done" in frame.visible) {
                controls.add(ScreenControl.Button("Done") {
                    frames.confirm(frame, this, "Filter workflows") { applyFilters(state) }
                })
            }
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
            if ("Review workflow" in frame.visible && state.agentLive && !state.isLoading &&
                !state.isLoadingDetail && state.busyItemIds.isEmpty()
            ) {
                controls.add(ScreenControl.Button("Review workflow") {
                    reviewRoutine(state, RoutineAction.SAVE)
                })
            }
            val draft = state.editorDraft?.takeIf { it.editingTriggerId == null } ?: return null
            for (field in WorkflowEditorField.entries) {
                if (field.label !in frame.visible || !field.available(draft)) continue
                controls.add(ScreenControl.Field(field.label, field.multiline) { value ->
                    val edited = field.edit(draft, value)
                    if (field == WorkflowEditorField.DATE && !edited.validDate) return@Field false
                    if (field == WorkflowEditorField.TIME && (edited.time == null || value != value.trim())) return@Field false
                    frames.confirm(frame, this, field.label) {
                        updateEditorDraft { if (it === draft) edited else it }
                        uiState.value.takeIf { it.editorDraft === edited && field.text(edited) == value }
                    }
                })
            }
        }
    }
    return ScreenSurface("workflows", frame.layer.id, controls).takeIf { controls.isNotEmpty() }
}

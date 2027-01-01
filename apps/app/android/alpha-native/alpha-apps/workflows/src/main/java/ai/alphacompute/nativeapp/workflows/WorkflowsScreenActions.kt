package ai.alphacompute.nativeapp.workflows

import ai.alphacompute.nativeapp.common.screen.DrawnSearchPill
import ai.alphacompute.nativeapp.common.screen.SCREEN_CONTROL_LIMIT
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import ai.alphacompute.nativeapp.common.screen.SearchPillFrames
import ai.alphacompute.nativeapp.common.screen.screenRowPositions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

internal const val WORKFLOWS_SEARCH_LABEL = "Search routines"
internal const val WORKFLOWS_REFRESH_LABEL = "Refresh workflows"
internal const val WORKFLOWS_BACK_LABEL = "Back"
internal const val WORKFLOWS_FILTER_LABEL = "Filter workflows"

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

internal fun WorkflowsUiState.offersRoutineRows(): Boolean =
    layer() == WorkflowLayer.LIST && activeTab == WorkflowsTab.ROUTINES && agentLive &&
        !isLoading && !isLoadingDetail && busyItemIds.isEmpty()

internal data class MountedRoutineRow(val position: Int, val routine: RoutineItem, val mount: Any) {
    val label: String get() = "Open routine in position $position"
}

class WorkflowsScreenFrame internal constructor(
    internal val state: WorkflowsUiState,
    internal val layer: WorkflowLayer,
    internal val visible: Set<String>,
    internal val search: DrawnSearchPill<WorkflowsUiState>?,
    internal val rows: List<MountedRoutineRow>,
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

    fun capture(state: WorkflowsUiState?, visible: Set<String>, rows: List<MountedRoutineRow> = emptyList()): WorkflowsScreenFrame? {
        val layer = state?.layer()
        val search = pills.capture(state?.takeIf { layer == WorkflowLayer.FILTERS })
        val current = drawn.value
        if (state == null || layer == null || (visible.isEmpty() && search == null && rows.isEmpty())) {
            drawn.value = null
        } else if (current == null || current.state !== state || current.visible != visible || current.search !== search ||
            current.rows != rows
        ) {
            drawn.value = WorkflowsScreenFrame(state, layer, visible, search, rows)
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
        return await(origin, store, destination) { it === expected }
    }

    suspend fun openRoutine(
        frame: WorkflowsScreenFrame,
        store: WorkflowsStore,
        scope: CoroutineScope,
        routine: RoutineItem,
    ): Boolean? {
        if (drawn.value !== frame || store.uiState.value !== frame.state) return false
        val origin = visit.value
        val request = store.openMountedRoutine(scope, frame.state, routine) ?: return false
        return await(origin, store, WORKFLOWS_BACK_LABEL) {
            store.detailNavigation == request && it.layer() == WorkflowLayer.DETAIL && it.selectedRoutine === routine
        }
    }

    private suspend fun await(
        origin: Any,
        store: WorkflowsStore,
        destination: String?,
        current: (WorkflowsUiState) -> Boolean,
    ): Boolean? {
        fun confirmed(next: WorkflowsScreenFrame?, live: WorkflowsUiState) =
            next != null && next.state === live && (destination == null || destination in next.visible)
        val observed = combine(visit, store.uiState, drawn) { active, live, next ->
            if (active !== origin || !current(live)) false else true.takeIf { confirmed(next, live) }
        }.first { it != null }
        val live = store.uiState.value
        return true.takeIf { observed == true && visit.value === origin && current(live) && confirmed(drawn.value, live) }
    }
}

// spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front"
internal fun WorkflowsStore.workflowsScreenSurface(
    frame: WorkflowsScreenFrame,
    frames: WorkflowsScreenFrames,
    sessionScope: CoroutineScope,
): ScreenSurface? {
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
            button(WORKFLOWS_FILTER_LABEL) { showPanel(WorkflowsPanel.FILTERS) }
            button("Add to Workflows") { showPanel(WorkflowsPanel.ADD) }
            if (state.offersRoutineRows()) {
                val positions = frame.rows.groupingBy { it.position }.eachCount()
                val routines = state.routines.groupBy { it.id }
                val limit = SCREEN_CONTROL_LIMIT - controls.size
                frame.rows.asSequence().filter { it.position in screenRowPositions && positions[it.position] == 1 }
                    .mapNotNull { row ->
                        val routine = routines[row.routine.id]?.singleOrNull()
                        if (routine == null || routine != row.routine || routine.removed || routine.kind in state.unavailableKinds) null
                        else row to routine
                    }.take(limit).forEach { (row, routine) ->
                        controls.add(ScreenControl.Button(row.label) { frames.openRoutine(frame, this, sessionScope, routine) })
                    }
            }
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
        WorkflowLayer.DETAIL -> {
            if (WORKFLOWS_BACK_LABEL in frame.visible) {
                controls.add(ScreenControl.Button(WORKFLOWS_BACK_LABEL) {
                    frames.confirm(frame, this, WORKFLOWS_FILTER_LABEL) {
                        closeRoutineDetail()
                        uiState.value.takeIf {
                            it.layer() == WorkflowLayer.LIST && it.selectedRoutine == null && it.activeTab == state.activeTab &&
                                it.filters == state.filters && it.searchQuery == state.searchQuery
                        }
                    }
                })
            }
        }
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
                    frames.confirm(frame, this, WORKFLOWS_FILTER_LABEL) { applyFilters(state) }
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
            val draft = state.editorDraft?.takeIf { it.editingTriggerId == null } ?: return null
            suspend fun edit(label: String, edited: ScheduledWorkflowDraft) =
                frames.confirm(frame, this, label) {
                    updateEditorDraft { if (it === draft) edited else it }
                    uiState.value.takeIf { it.editorDraft === edited }
                }

            button("Close editor", ::closeEditor)
            button("Cancel", ::closeEditor)
            if ("Review workflow" in frame.visible && state.agentLive && !state.isLoading &&
                !state.isLoadingDetail && state.busyItemIds.isEmpty()
            ) {
                controls.add(ScreenControl.Button("Review workflow") {
                    reviewRoutine(state, RoutineAction.SAVE)
                })
            }
            for (preset in SchedulePreset.entries) {
                if (preset.label !in frame.visible) continue
                if (preset == draft.preset) {
                    controls.add(ScreenControl.SelectedOption(preset.label))
                } else {
                    controls.add(ScreenControl.Button(preset.label) { edit(preset.label, preset.select(draft)) })
                }
            }
            for (field in WorkflowEditorField.entries) {
                if (field.label !in frame.visible || !field.available(draft)) continue
                controls.add(ScreenControl.Field(field.label, field.multiline) { value ->
                    val edited = field.edit(draft, value)
                    if (field == WorkflowEditorField.DATE && !edited.validDate) return@Field false
                    if (field == WorkflowEditorField.TIME && (edited.time == null || value != value.trim())) return@Field false
                    if (field.text(edited) != value) return@Field false
                    edit(field.label, edited)
                })
            }
        }
    }
    return ScreenSurface("workflows", frame.layer.id, controls).takeIf { controls.isNotEmpty() }
}

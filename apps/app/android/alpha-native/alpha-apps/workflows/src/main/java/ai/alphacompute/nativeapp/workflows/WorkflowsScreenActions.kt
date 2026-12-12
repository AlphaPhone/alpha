package ai.alphacompute.nativeapp.workflows

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface

internal const val WORKFLOWS_SEARCH_LABEL = "Search routines"

class WorkflowsScreenFrame internal constructor(
    internal val state: WorkflowsUiState,
)

internal class WorkflowsScreenFrames {
    private var current: WorkflowsScreenFrame? = null

    fun capture(state: WorkflowsUiState?): WorkflowsScreenFrame? {
        if (state == null) {
            current = null
        } else if (current?.state !== state) {
            current = WorkflowsScreenFrame(state)
        }
        return current
    }
}

internal fun WorkflowsStore.workflowsScreenSurface(frame: WorkflowsScreenFrame): ScreenSurface {
    val state = frame.state
    if (state.review != null || state.routineReview != null) {
        return ScreenSurface("workflows", "workflows-review", emptyList())
    }
    val draft = state.editorDraft
    if (draft != null) {
        val controls = listOf(
            ScreenControl.Button("Cancel workflow editor") {
                closeEditor()
                uiState.value.editorDraft == null
            },
            ScreenControl.Field("Workflow name") { value ->
                updateEditorDraft { it.copy(displayName = value) }
                uiState.value.editorDraft?.displayName == value
            },
            ScreenControl.Field("Instructions", multiline = true) { value ->
                updateEditorDraft { it.copy(instructions = value) }
                uiState.value.editorDraft?.instructions == value
            },
            ScreenControl.Button("Review workflow") {
                reviewRoutine(state, RoutineAction.SAVE)
            },
        )
        return ScreenSurface("workflows", "workflows-editor", controls)
    }

    val selected = state.selectedRoutine
    if (selected != null) {
        val controls = buildList {
            add(
                ScreenControl.Button("Back to workflows") {
                    closeRoutineDetail()
                    uiState.value.selectedRoutineId == null
                },
            )
            if (selected.kind !in state.unavailableKinds && !state.isLoading && !state.isLoadingDetail) {
                if (selected.kind != AutomationKind.SCHEDULED_TASK) {
                    add(ScreenControl.Button(if (selected.enabled) "Review pause" else "Review activation") {
                        reviewRoutine(state, RoutineAction.POWER)
                    })
                }
                if (selected.kind != AutomationKind.SCHEDULED_TASK || selected.status == "scheduled") {
                    add(ScreenControl.Button("Review run") { reviewRoutine(state, RoutineAction.RUN) })
                }
            }
            if (selected.kind == AutomationKind.TRIGGER) {
                add(
                    ScreenControl.Button("Edit schedule") {
                        openEditTriggerEditor(selected.id)
                    },
                )
            }
        }
        return ScreenSurface("workflows", "workflows-detail", controls)
    }

    val controls = buildList {
        add(
            ScreenControl.Field(WORKFLOWS_SEARCH_LABEL) { value ->
                updateSearch(value)
                uiState.value.searchQuery == value
            },
        )
        add(
            ScreenControl.Button("New scheduled workflow") {
                openNewTriggerEditor()
                uiState.value.editorDraft != null
            },
        )
        add(
            ScreenControl.Button("Refresh workflows") {
                refreshAll()
            },
        )
        for (tab in WorkflowsTab.entries) {
            add(
                ScreenControl.Button("Tab ${tab.label}") {
                    selectTab(tab)
                    uiState.value.activeTab == tab
                },
            )
        }
    }
    return ScreenSurface("workflows", "workflows-list", controls)
}

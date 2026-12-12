package ai.alphacompute.nativeapp.browser

import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Publishes a checked page only during a resumed visit with a live owner and current sharing choice. */
internal class BrowserPageSharing(
    private val scope: CoroutineScope,
    private val sessions: StateFlow<ResidentSession?>,
    private val pages: StateFlow<BrowserUiState>,
    private val readChoice: suspend () -> Boolean,
    private val publish: (ForegroundContextSnapshot) -> Unit,
    private val clear: () -> Unit,
) {
    private var watching: Job? = null
    private var sharing: Job? = null
    private var ownerScope: String? = null
    private var previousTabs = emptyMap<String, Long>()

    fun resume() {
        if (watching != null) return
        watching = scope.launch { sessions.collect(::refresh) }
    }

    fun choiceChanged() {
        if (watching != null) refresh(sessions.value)
    }

    fun pause() {
        watching?.cancel()
        watching = null
        refresh(null)
    }

    private fun refresh(owner: ResidentSession?) {
        sharing?.cancel()
        sharing = null
        clear()
        if (owner == null || sessions.value !== owner) return
        if (ownerScope != null && ownerScope != owner.ownerScope) {
            previousTabs = pages.value.tabs.associate { it.id to it.pageTextRevision }
        }
        ownerScope = owner.ownerScope
        sharing = scope.launch {
            if (!readChoice() || !isActive || sessions.value !== owner) return@launch
            pages.collect { state ->
                if (isActive && sessions.value === owner) {
                    val active = state.activeTab
                    val checked = active != null && previousTabs[active.id] != active.pageTextRevision
                    publish(BrowserContextBuilder.fromState(state, browserPageShared = checked))
                }
            }
        }
    }
}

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
    private val revokeReview: () -> Unit = {},
) {
    private var watching: Job? = null
    private var sharing: Job? = null
    private var ownerScope: String? = null
    private var approved: ResidentSession? = null
    private var held: BrowserUiState? = null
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

    fun permits(page: BrowserTab): Boolean {
        val owner = approved ?: return false
        return owner === sessions.value && pages.value.activeTab === page && page.canAskAlpha &&
            previousTabs[page.id] != page.pageTextRevision
    }

    fun withholdForDraft() {
        held = pages.value
        clear()
    }

    fun releaseDraft() {
        if (held == null) return
        held = null
        publishCurrent(pages.value)
    }

    private fun publishCurrent(state: BrowserUiState) {
        if (state === held || approved == null || approved !== sessions.value) return
        held = null
        val checked = state.activeTab?.let(::permits) == true
        publish(BrowserContextBuilder.fromState(state, browserPageShared = checked))
    }

    private fun refresh(owner: ResidentSession?) {
        approved = null
        held = null
        revokeReview()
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
            approved = owner
            pages.collect { state -> if (isActive && sessions.value === owner) publishCurrent(state) }
        }
    }
}

package ai.alphacompute.nativeapp.browser

import ai.alphacompute.nativeapp.common.ipc.AlphaContextContract
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Bounds both the main-thread queue and the WebView response, including late synchronous replies. */
internal class BrowserReadDeadline(private val now: () -> Long = { System.nanoTime() / 1_000_000L }) {
    private val started = now()

    fun remaining(): Long {
        val elapsed = now() - started
        return if (elapsed in 0L until 1_500L) 1_500L - elapsed else 0L
    }

    suspend fun <T> read(action: suspend () -> T?): T? =
        withTimeoutOrNull(remaining()) { action() }?.takeIf { remaining() > 0L }
}

/** Android can resume multiple panes. A dialog or overlay changing window focus alone does not change the top activity. */
internal class BrowserTopVisit(private val open: () -> Unit, private val close: () -> Unit) {
    private var resumed = false
    private var top = false
    var active = false
        private set

    fun foreground(topResumed: Boolean) {
        top = topResumed
        update()
    }

    fun resume() {
        resumed = true
        update()
    }

    fun pause() {
        resumed = false
        top = false
        update()
    }

    private fun update() {
        val next = top && resumed
        if (next == active) return
        active = next
        if (next) open() else close()
    }
}

/** Publishes a checked page only during a resumed visit with a live owner and current sharing choice. */
internal class BrowserPageSharing(
    private val scope: CoroutineScope,
    private val sessions: StateFlow<ResidentSession?>,
    private val pages: StateFlow<BrowserUiState>,
    private val readChoice: suspend () -> Boolean,
    private val publish: (ForegroundContextSnapshot) -> Unit,
    private val clear: () -> Unit,
    private val revokeReview: () -> Unit = {},
    private val leaseRenewalMs: Long = 0L,
    private val renew: (ForegroundContextSnapshot) -> Unit = publish,
) {
    private var watching: Job? = null
    private var sharing: Job? = null
    private var ownerScope: String? = null
    private var approved: ResidentSession? = null
    private var visibleGrant: Any? = Any()
    private var reading: Any? = null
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

    fun isApprovedFor(owner: ResidentSession?): Boolean =
        visibleGrant != null && owner != null && approved === owner && owner === sessions.value

    fun permits(page: BrowserTab): Boolean = !page.isPrivate && permitsReview(page)

    fun permitsReview(page: BrowserTab): Boolean = pages.value.activeTab === page && approvedPage(page)

    fun permitsSelection(page: BrowserTab): Boolean =
        !page.isPrivate && pages.value.tabs.any { it === page } && approvedPage(page)

    fun permitsTabTarget(page: BrowserTab): Boolean =
        !page.isPrivate && !page.pageTextSensitive && !page.hasUnfinishedSearch &&
            pages.value.tabs.any { it === page } && approvedNavigation(page) &&
            (page.isBlank || BrowserUrlEngine.isEligibleForPageTextExtraction(page.url))

    // spec/app/browser/address.md, "Story: Go where I typed"
    fun permitsScreen(page: BrowserTab): Boolean = permits(page) ||
        (pages.value !== held && pages.value.activeTab === page && page.canEditFailedAddress && approvedNavigation(page))

    private fun approvedPage(page: BrowserTab): Boolean = page.canReviewForChat && approvedNavigation(page)

    // spec/app/browser/reading.md, "Story: Ask Alpha about the page"
    private fun approvedNavigation(page: BrowserTab): Boolean {
        val owner = approved ?: return false
        if (!page.isPrivate && page.ownerScope != null && page.ownerScope != owner.ownerScope) return false
        val previous = previousTabs[page.id]
        val sameOwnerRestored = previous == null && !page.isPrivate &&
            page.ownerScope != null && page.ownerScope == owner.ownerScope
        return owner === sessions.value &&
            (page.requestGeneration > (previous ?: 0L) || sameOwnerRestored) &&
            (previous == null || !page.isPrivate)
    }

    suspend fun freshPage(
        ownerScope: String,
        epoch: Long,
        tab: String,
        revision: String,
        address: String,
        deadline: BrowserReadDeadline = BrowserReadDeadline(),
        read: suspend (BrowserTab) -> ExtractedPagePayload?,
    ): String? {
        val state = pages.value
        val page = state.activeTab ?: return null
        val owner = approved ?: return null
        val approval = visibleGrant ?: return null
        if (reading != null || owner.ownerScope != ownerScope || owner.epoch != epoch ||
            page.id != tab || page.pageTextRevision.toString() != revision ||
            AlphaContextContract.publishableHttpUrl(page.url) != address ||
            state.activeSheet != BrowserSheet.NONE || state.clearing || state.isEditingOmnibox || state.findState.active
        ) return null
        fun current() = visibleGrant === approval && pages.value === state && held == null && permits(page)
        if (!current()) return null
        reading = approval
        return try {
            val result = deadline.read { read(page) } ?: return null
            if (!current() || result.sensitiveWithheld) return null
            val checked = BrowserPageTextSanitizer.sanitize(result.text, result.truncated)
            if (checked.sensitiveWithheld) return null
            val fresh = page.copy(pageText = checked.text, pageTextTruncated = checked.truncated)
            val snapshot = BrowserContextBuilder.fromState(state.copy(tabs = listOf(fresh)), browserPageShared = true)
            snapshot.takeUnless { it.sensitive || it.browserPage == null }?.toBoundedSnapshotJson()
                ?.takeIf { current() && deadline.remaining() > 0L }
        } finally {
            if (reading === approval) reading = null
        }
    }

    private fun retireRead(covered: Boolean = visibleGrant == null) {
        visibleGrant = if (covered) null else Any()
        reading = null
    }

    // spec/app/browser/reading.md, "Story: Ask Alpha about the page"
    fun coverageChanged(covered: Boolean) {
        retireRead(covered)
        if (covered) clear() else publishCurrent(pages.value)
    }

    fun withholdForDraft() {
        retireRead()
        held = pages.value
        clear()
    }

    fun releaseDraft() {
        if (held == null) return
        held = null
        publishCurrent(pages.value)
    }

    private fun publishCurrent(state: BrowserUiState, isRenewal: Boolean = false) {
        if (visibleGrant == null || state === held || approved == null || approved !== sessions.value) return
        held = null
        val checked = state.activeTab?.let(::permits) == true
        val snapshot = BrowserContextBuilder.fromState(state, browserPageShared = checked)
        if (isRenewal) renew(snapshot) else publish(snapshot)
    }

    private fun refresh(owner: ResidentSession?) {
        approved = null
        retireRead()
        held = null
        revokeReview()
        sharing?.cancel()
        sharing = null
        clear()
        if (owner == null || sessions.value !== owner) return
        if (ownerScope != null && ownerScope != owner.ownerScope) {
            previousTabs = pages.value.tabs.associate { it.id to it.navigationGeneration }
        }
        ownerScope = owner.ownerScope
        sharing = scope.launch {
            if (!readChoice() || !isActive || sessions.value !== owner) return@launch
            approved = owner
            if (leaseRenewalMs > 0L) {
                launch {
                    while (isActive && sessions.value === owner && approved === owner) {
                        delay(leaseRenewalMs)
                        if (isActive && sessions.value === owner && approved === owner) {
                            publishCurrent(pages.value, isRenewal = true)
                        }
                    }
                }
            }
            pages.collect { state -> if (isActive && sessions.value === owner) publishCurrent(state) }
        }
    }
}

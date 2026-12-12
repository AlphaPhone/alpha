package ai.alphacompute.nativeapp.wallet

import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

internal const val WALLET_RECEIVE = "Receive"
internal const val CLOSE_RECEIVE = "Close receive"
internal const val CLOSE_TRANSFER = "Close transfer draft"
internal const val WALLET_ADD_PASS = "Add pass"
internal const val WALLET_ADD_PASS_EMPTY = "Add pass on empty deck"

class WalletScreenFrame internal constructor(
    internal val state: WalletUiState,
    internal val visible: Set<String>,
)

internal fun WalletUiState.isForeground(
    resumed: Boolean, owner: ResidentSession?, current: ResidentSession?, live: WalletUiState,
): Boolean = resumed && owner != null && owner === current && this === live

internal val WalletUiState.requiresSecureWindow: Boolean
    get() = activeSheet == WalletSheet.REVIEW_TRANSFER || activeReview != null || isReviewLoading || isDeciding ||
        isMutatingCustody || isImportingPass || isOpeningBankLink || isSavingPass ||
        activeSheet == WalletSheet.SEND && (sendDraft.isSubmitting || sendDraft.recipient.isNotEmpty() || sendDraft.amount.isNotEmpty())

internal class WalletScreenFrames {
    private val covers = mutableSetOf<Any>()
    private val drawn = MutableStateFlow<WalletScreenFrame?>(null)
    private val visit = MutableStateFlow(Any())

    fun leave() {
        visit.value = Any()
        drawn.value = null
    }

    fun coverChanged(token: Any, mounted: Boolean) {
        if (mounted) covers.add(token) else covers.remove(token)
        drawn.value = null
    }

    fun capture(state: WalletUiState?, visible: Set<String>): WalletScreenFrame? {
        val sheetVisible = when (state?.activeSheet) {
            WalletSheet.ADD_PASS, WalletSheet.PASS_DETAIL -> state.activeTab == WalletSectionTab.PASSES
            WalletSheet.RECEIVE -> state.activeTab == WalletSectionTab.CRYPTO && state.canReceive && CLOSE_RECEIVE in visible
            WalletSheet.SEND -> state.activeTab == WalletSectionTab.CRYPTO && !state.isCryptoBusy && CLOSE_TRANSFER in visible
            WalletSheet.NONE -> state.selectedPassId == null && WalletSectionTab.entries.all { it.label in visible }
            WalletSheet.REVIEW_TRANSFER, null -> false
        }
        if (state == null || !sheetVisible || visible.isEmpty() || covers.isNotEmpty() ||
            state.requiresSecureWindow
        ) {
            drawn.value = null
            return null
        }
        val current = drawn.value
        if (current == null || current.state !== state || current.visible != visible) {
            drawn.value = WalletScreenFrame(state, visible)
        }
        return drawn.value
    }

    // spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"
    fun surface(store: WalletStore, frame: WalletScreenFrame): ScreenSurface? {
        val other = WalletSectionTab.entries.single { it != frame.state.activeTab }
        fun current() = drawn.value === frame && store.uiState.value === frame.state
        suspend fun confirm(origin: Any, expected: WalletUiState): Boolean? {
            val result = combine(visit, store.uiState, drawn) { active, live, screen ->
                if (active !== origin || live !== expected) false else true.takeIf { screen?.state === expected }
            }.first { it != null }
            return true.takeIf {
                result == true && visit.value === origin && store.uiState.value === expected && drawn.value?.state === expected
            }
        }
        if (!current()) return null
        if (frame.state.activeSheet == WalletSheet.RECEIVE || frame.state.activeSheet == WalletSheet.SEND) {
            val receiving = frame.state.activeSheet == WalletSheet.RECEIVE
            val close = ScreenControl.Button(if (receiving) CLOSE_RECEIVE else CLOSE_TRANSFER) {
                if (!current()) return@Button false
                val origin = visit.value
                store.closeSheet()
                val expected = store.uiState.value
                if (expected.activeTab != WalletSectionTab.CRYPTO || expected.activeSheet != WalletSheet.NONE) return@Button false
                confirm(origin, expected)
            }
            return ScreenSurface("wallet", if (receiving) "wallet-receive" else "wallet-transfer-draft", listOf(close))
        }
        if (frame.state.activeSheet != WalletSheet.NONE) {
            val pass = store.passSurface(frame.state) ?: return null
            val controls = pass.controls.filter { it.label in frame.visible }
            return pass.copy(controls = controls).takeIf { controls.isNotEmpty() }
        }
        val controls = buildList {
            add(ScreenControl.Button(other.label) {
                if (!current()) return@Button false
                val origin = visit.value
                store.selectTab(other)
                val expected = store.uiState.value
                if (expected.activeTab != other || expected.activeSheet != WalletSheet.NONE) return@Button false
                confirm(origin, expected)
            })
            if (frame.state.activeTab == WalletSectionTab.PASSES &&
                (WALLET_ADD_PASS in frame.visible || WALLET_ADD_PASS_EMPTY in frame.visible)
            ) {
                add(ScreenControl.Button(WALLET_ADD_PASS) {
                    if (!current()) return@Button false
                    val origin = visit.value
                    store.openAddPassSheet()
                    val expected = store.uiState.value
                    if (expected.activeSheet != WalletSheet.ADD_PASS) return@Button false
                    confirm(origin, expected)
                })
            }
            if (frame.state.activeTab == WalletSectionTab.CRYPTO && frame.state.canReceive && WALLET_RECEIVE in frame.visible) {
                add(ScreenControl.Button(WALLET_RECEIVE) {
                    if (!current()) return@Button false
                    val origin = visit.value
                    store.openReceiveSheet()
                    val expected = store.uiState.value
                    if (expected.activeSheet != WalletSheet.RECEIVE) return@Button false
                    confirm(origin, expected)
                })
            }
        }
        return ScreenSurface("wallet", "wallet-sections", controls)
    }
}

private fun WalletStore.passSurface(state: WalletUiState): ScreenSurface? {
    if (state.activeTab != WalletSectionTab.PASSES || state.isSavingPass || state.isImportingPass ||
        state.isDeciding || state !== uiState.value
    ) return null

    fun close(label: String) = ScreenControl.Button(label) {
        if (state !== uiState.value) return@Button false
        closeSheet()
        uiState.value.activeSheet == WalletSheet.NONE && uiState.value.activeTab == WalletSectionTab.PASSES
    }
    if (state.activeSheet == WalletSheet.PASS_DETAIL) {
        if (state.selectedPass == null) return null
        return ScreenSurface("wallet", "wallet-pass-detail", listOf(close("Close pass")))
    }

    val editor = state.passEditor
    val draft = editor.manual
    val blank = ManualPassDraft(kind = draft.kind)
    if (state.addPassMode != AddPassMode.MANUAL || editor.bankName.isNotEmpty() || editor.bankUrl.isNotEmpty() ||
        draft.copy(title = "", organization = "", subtitle = "") != blank
    ) return null

    fun applyDraft(next: ManualPassDraft): Boolean {
        if (state !== uiState.value) return false
        updatePassEditor { it.copy(manual = next) }
        return uiState.value.activeSheet == WalletSheet.ADD_PASS && uiState.value.passEditor.manual == next
    }

    fun field(label: String, limit: Int, edit: (String) -> ManualPassDraft) = ScreenControl.Field(label) { input ->
        if (input.isBlank() || input.length > limit ||
            WalletPassSecurity.containsPaymentCardData(listOf(input))
        ) return@Field false
        applyDraft(edit(input))
    }

    val controls = buildList<ScreenControl> {
        if (draft == ManualPassDraft()) add(close("Close add pass"))
        if (draft == blank) {
            for (kind in PassKind.manualKinds) {
                if (kind != draft.kind) add(ScreenControl.Button(kind.label) { applyDraft(draft.copy(kind = kind)) })
            }
        }
        if (draft.title.isEmpty()) add(field("Pass title", WalletPassSecurity.MAX_TITLE_LENGTH) { draft.copy(title = it) })
        if (draft.organization.isEmpty()) add(field("Issuer", WalletPassSecurity.MAX_ORG_LENGTH) { draft.copy(organization = it) })
        if (draft.subtitle.isEmpty()) add(field("Subtitle", WalletPassSecurity.MAX_SUBTITLE_LENGTH) { draft.copy(subtitle = it) })
    }
    return if (controls.isEmpty()) null else ScreenSurface("wallet", "wallet-add-pass", controls)
}

package ai.alphacompute.nativeapp.wallet

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

internal const val WALLET_RECEIVE = "Receive"

class WalletScreenFrame internal constructor(
    internal val state: WalletUiState,
    internal val receive: Boolean,
)

internal class WalletScreenFrames {
    private val covers = mutableSetOf<Any>()
    private val drawn = MutableStateFlow<WalletScreenFrame?>(null)
    private val visit = MutableStateFlow(Any())
    private val receiveSheet = MutableStateFlow<WalletUiState?>(null)

    fun leave() {
        visit.value = Any()
        receiveSheet.value = null
        drawn.value = null
    }

    fun receiveRendered(state: WalletUiState?) {
        receiveSheet.value = state
    }

    fun coverChanged(token: Any, mounted: Boolean) {
        if (mounted) covers.add(token) else covers.remove(token)
        drawn.value = null
    }

    fun capture(state: WalletUiState?, visible: Set<String>): WalletScreenFrame? {
        if (state == null || WalletSectionTab.entries.any { it.label !in visible } ||
            state.activeReview != null || state.isReviewLoading || state.isDeciding || state.isMutatingCustody ||
            state.isImportingPass || state.isOpeningBankLink || state.selectedPassId != null ||
            state.activeSheet != WalletSheet.NONE || covers.isNotEmpty()
        ) {
            drawn.value = null
            return null
        }
        val receive = state.activeTab == WalletSectionTab.CRYPTO && state.canReceive && WALLET_RECEIVE in visible
        val current = drawn.value
        if (current == null || current.state !== state || current.receive != receive) {
            drawn.value = WalletScreenFrame(state, receive)
        }
        return drawn.value
    }

    // spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"
    fun surface(store: WalletStore, frame: WalletScreenFrame): ScreenSurface {
        val other = WalletSectionTab.entries.single { it != frame.state.activeTab }
        fun current() = drawn.value === frame && store.uiState.value === frame.state
        suspend fun confirm(origin: Any, expected: WalletUiState): Boolean? {
            fun mounted(screen: WalletScreenFrame?, sheet: WalletUiState?) =
                if (expected.activeSheet == WalletSheet.RECEIVE) sheet === expected else screen?.state === expected
            val result = combine(visit, store.uiState, drawn, receiveSheet) { active, live, screen, sheet ->
                if (active !== origin || live !== expected) false else true.takeIf { mounted(screen, sheet) }
            }.first { it != null }
            return true.takeIf {
                result == true && visit.value === origin && store.uiState.value === expected && mounted(drawn.value, receiveSheet.value)
            }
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
            if (frame.receive) {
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

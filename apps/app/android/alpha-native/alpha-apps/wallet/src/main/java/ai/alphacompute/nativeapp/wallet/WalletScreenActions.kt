package ai.alphacompute.nativeapp.wallet

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

internal enum class WalletSectionTab(val label: String) {
    CRYPTO("Crypto"),
    PASSES("Passes & Cards"),
}

internal const val WALLET_RECEIVE = "Receive"

class WalletScreenFrame internal constructor(
    internal val state: WalletUiState,
    internal val tab: WalletSectionTab,
    internal val receive: Boolean,
)

internal class WalletScreenFrames {
    private val selection = MutableStateFlow(WalletSectionTab.CRYPTO)
    val selected = selection.asStateFlow()
    private val covers = mutableSetOf<Any>()
    private val drawn = MutableStateFlow<WalletScreenFrame?>(null)
    private var visit = Any()
    private val receiveSheet = MutableStateFlow<WalletUiState?>(null)

    fun leave() {
        visit = Any()
        receiveSheet.value = null
        drawn.value = null
    }

    fun receiveRendered(state: WalletUiState?) {
        receiveSheet.value = state
    }

    fun select(tab: WalletSectionTab) {
        if (selection.value != tab) {
            drawn.value = null
            selection.value = tab
        }
    }

    fun coverChanged(token: Any, mounted: Boolean) {
        if (mounted) covers.add(token) else covers.remove(token)
        drawn.value = null
    }

    fun capture(state: WalletUiState?, tab: WalletSectionTab, visible: Set<String>): WalletScreenFrame? {
        if (state == null || tab != selection.value || WalletSectionTab.entries.any { it.label !in visible } ||
            state.activeReview != null || state.isReviewLoading || state.isDeciding || state.isMutatingCustody ||
            state.activeSheet != WalletSheet.NONE || covers.isNotEmpty()
        ) {
            drawn.value = null
            return null
        }
        val receive = tab == WalletSectionTab.CRYPTO && state.canReceive && WALLET_RECEIVE in visible
        val current = drawn.value
        if (current == null || current.state !== state || current.tab != tab || current.receive != receive) {
            drawn.value = WalletScreenFrame(state, tab, receive)
        }
        return drawn.value
    }

    // spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"
    fun surface(store: WalletStore, frame: WalletScreenFrame): ScreenSurface {
        val other = WalletSectionTab.entries.single { it != frame.tab }
        fun current() = drawn.value === frame && store.uiState.value === frame.state
        val controls = buildList {
            add(ScreenControl.Button(other.label) {
                if (!current()) return@Button false
                val origin = visit
                select(other)
                val result = drawn.filterNotNull().first()
                true.takeIf { result.tab == other && drawn.value === result && result.state === store.uiState.value && visit === origin }
            })
            if (frame.receive) {
                add(ScreenControl.Button(WALLET_RECEIVE) {
                    if (!current()) return@Button false
                    val origin = visit
                    store.openReceiveSheet()
                    val expected = store.uiState.value
                    if (expected.activeSheet != WalletSheet.RECEIVE) return@Button false
                    val result = receiveSheet.filterNotNull().first()
                    true.takeIf { result === expected && store.uiState.value === expected && visit === origin }
                })
            }
        }
        return ScreenSurface("wallet", "wallet-sections", controls)
    }
}

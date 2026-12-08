package ai.alphacompute.nativeapp.wallet

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface

class WalletScreenFrame internal constructor(
    internal val state: WalletUiState,
)

internal class WalletScreenFrames {
    private var current: WalletScreenFrame? = null
    private val covers = mutableSetOf<Any>()

    fun coverChanged(token: Any, mounted: Boolean) {
        if (mounted) covers.add(token) else covers.remove(token)
        current = null
    }

    fun capture(state: WalletUiState?): WalletScreenFrame? {
        if (state == null || covers.isNotEmpty()) {
            current = null
        } else if (current?.state !== state) {
            current = WalletScreenFrame(state)
        }
        return current
    }
}

internal fun WalletStore.walletScreenSurface(frame: WalletScreenFrame): ScreenSurface? {
    val state = frame.state
    if (state.activeSheet == WalletSheet.REVIEW_TRANSFER || state.activeReview != null) {
        return null
    }
    if (state.activeSheet != WalletSheet.NONE) {
        return ScreenSurface(
            view = "wallet",
            layer = "wallet-${state.activeSheet.name.lowercase()}",
            controls = listOf(
                ScreenControl.Button("Close") {
                    closeSheet()
                    uiState.value.activeSheet == WalletSheet.NONE
                },
            ),
        )
    }

    val controls = buildList {
        add(
            ScreenControl.Button("Refresh wallet") {
                refresh()
                true
            },
        )
        if (state.canReceive) {
            add(
                ScreenControl.Button("Receive") {
                    openReceiveSheet()
                    uiState.value.activeSheet == WalletSheet.RECEIVE
                },
            )
        }
        if (state.canSend) {
            add(
                ScreenControl.Button("Send") {
                    openSendSheet()
                    uiState.value.activeSheet == WalletSheet.SEND
                },
            )
        }
    }
    return ScreenSurface(
        view = "wallet",
        layer = "wallet-overview",
        controls = controls,
    )
}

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
    if (state.activeSheet == WalletSheet.ADD_PASS || state.activeSheet == WalletSheet.PASS_DETAIL) {
        return passSurface(state)
    }
    if (state.activeSheet != WalletSheet.NONE || state.isDeciding) return null

    val controls = buildList {
        if (state.activeTab == WalletSectionTab.PASSES) {
            add(
                ScreenControl.Button("Add pass") {
                    openAddPassSheet(AddPassMode.MANUAL)
                    uiState.value.activeSheet == WalletSheet.ADD_PASS
                },
            )
            add(
                ScreenControl.Button("Crypto") {
                    selectTab(WalletSectionTab.CRYPTO)
                    uiState.value.activeTab == WalletSectionTab.CRYPTO
                },
            )
        } else {
            if (!state.isCryptoBusy) {
                add(
                    ScreenControl.Button("Refresh wallet") {
                        if (state !== uiState.value) return@Button false
                        refresh()
                        true
                    },
                )
            }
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
            add(
                ScreenControl.Button("Passes & Cards") {
                    selectTab(WalletSectionTab.PASSES)
                    uiState.value.activeTab == WalletSectionTab.PASSES
                },
            )
        }
    }
    return ScreenSurface(
        view = "wallet",
        layer = if (state.activeTab == WalletSectionTab.PASSES) "wallet-passes" else "wallet-overview",
        controls = controls,
    )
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

package ai.alphacompute.nativeapp.signal

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface

internal const val SIGNAL_SEARCH_LABEL = "Search Signal"
internal const val SIGNAL_BACK_LABEL = "Back to chats"
internal const val SIGNAL_MESSAGE_FIELD_LABEL = "Signal message"
internal const val SIGNAL_AI_DRAFT_LABEL = "AI Draft Reply"
internal const val SIGNAL_REFRESH_LABEL = "Refresh"

class SignalScreenFrame internal constructor(
    internal val state: SignalUiState,
)

internal class SignalScreenFrameCache {
    private var presented: SignalScreenFrame? = null

    fun frame(state: SignalUiState?): SignalScreenFrame? =
        state?.let { visible ->
            presented?.takeIf { it.state === visible } ?: SignalScreenFrame(visible)
        }.also { presented = it }
}

internal fun SignalStore.signalScreenSurface(frame: SignalScreenFrame): ScreenSurface? {
    val state = frame.state
    if (!state.isLinked || state.unlinkConfirmOpen) return null
    val active = state.activeChat
    if (active != null) {
        if (SignalStore.isSensitiveThread(active.id, state.messages)) return null
        return ScreenSurface(
            view = "signal",
            layer = "signal-conversation",
            controls = listOf(
                ScreenControl.Button(SIGNAL_BACK_LABEL) {
                    closeChat()
                    uiState.value.activeChatId == null
                },
                ScreenControl.Field(SIGNAL_MESSAGE_FIELD_LABEL, multiline = true) { value ->
                    updateComposer(value)
                    val updated = uiState.value
                    updated.activeChatId == active.id && updated.composerText == value
                },
                ScreenControl.Button(SIGNAL_AI_DRAFT_LABEL) {
                    generateAiDraftReply()
                },
            ),
        )
    }
    return ScreenSurface(
        view = "signal",
        layer = "signal-chats",
        controls = listOf(
            ScreenControl.Field(SIGNAL_SEARCH_LABEL) { value ->
                updateSearchQuery(value)
                runSearch()
                uiState.value.searchQuery == value
            },
            ScreenControl.Button(SIGNAL_REFRESH_LABEL) {
                refreshChats()
                true
            },
        ),
    )
}

package ai.alphacompute.nativeapp.signal

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface

internal const val SIGNAL_SEARCH_LABEL = "Search Signal"
internal const val SIGNAL_BACK_LABEL = "Back to chats"
internal const val SIGNAL_MESSAGE_FIELD_LABEL = "Signal message"
internal const val SIGNAL_CAPTION_FIELD_LABEL = "Add a caption (optional)"
internal const val SIGNAL_CHAT_SEARCH_BUTTON = "Search in chat"
internal const val SIGNAL_CHAT_SEARCH_FIELD = "Search messages in chat"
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
    if (!state.isLinked || state.notOffered || state.linkingBusy || state.unlinkConfirmOpen || state.pendingProposal != null) return null
    val active = state.activeChat
    if (active != null) {
        if (state.loadingMessages || state.loadedHistoryChatId != active.id ||
            SignalStore.isSensitiveThread(active.id, state.messages)
        ) return null
        val composerLabel = if (state.pendingAttachments.isEmpty()) SIGNAL_MESSAGE_FIELD_LABEL else SIGNAL_CAPTION_FIELD_LABEL
        return ScreenSurface(
            view = "signal",
            layer = "signal-conversation",
            controls = buildList {
                add(ScreenControl.Button(SIGNAL_BACK_LABEL) {
                    closeChat()
                    uiState.value.activeChatId == null
                })
                add(ScreenControl.Button(SIGNAL_CHAT_SEARCH_BUTTON) {
                    setInChatSearchOpen(!state.inChatSearchOpen)
                    val updated = uiState.value
                    updated.activeChatId == active.id && updated.inChatSearchOpen != state.inChatSearchOpen
                })
                if (state.inChatSearchOpen) {
                    add(ScreenControl.Field(SIGNAL_CHAT_SEARCH_FIELD) { value ->
                        updateInChatSearchQuery(value)
                        runInChatSearch()
                        val updated = uiState.value
                        updated.activeChatId == active.id && updated.inChatSearchOpen && updated.inChatSearchQuery == value
                    })
                }
                if (!state.sendingMessage && !state.draftingReply) {
                    add(ScreenControl.Field(composerLabel, multiline = true) { value ->
                        updateComposer(value)
                        val updated = uiState.value
                        updated.activeChatId == active.id && updated.composerText == value
                    })
                }
            },
        )
    }
    return ScreenSurface(
        view = "signal",
        layer = "signal-chats",
        controls = listOf(
            ScreenControl.Field(SIGNAL_SEARCH_LABEL) { value ->
                updateSearchQuery(value)
                runSearch()
                val updated = uiState.value
                updated.isLinked && updated.activeChatId == null && updated.searchQuery == value
            },
        ) + if (state.loadingStatus || state.loadingChats) emptyList() else listOf(
            ScreenControl.Button(SIGNAL_REFRESH_LABEL) {
                refreshStatusAndData()
                val updated = uiState.value
                updated.isLinked && !updated.loadingStatus && !updated.loadingChats && updated.errorBanner == null
            },
        ),
    )
}

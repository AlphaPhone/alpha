package ai.alphacompute.nativeapp.signal

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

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
    internal val visit: Any,
)

internal class SignalScreenFrameCache {
    private val presented = MutableStateFlow<SignalScreenFrame?>(null)

    fun rendered(state: SignalUiState?): SignalScreenFrame? {
        val previous = presented.value
        if (previous?.state !== state) {
            presented.value = state?.takeIf { it.canOfferScreen() }?.let { SignalScreenFrame(it, previous?.visit ?: Any()) }
        }
        return presented.value
    }

    fun current(state: SignalUiState) = presented.value?.takeIf { it.state === state }

    suspend fun confirm(origin: SignalScreenFrame, expected: SignalUiState): Boolean? {
        val drawn = presented.first { it == null || it.visit !== origin.visit || it.state === expected }
        return true.takeIf { drawn != null && drawn.visit === origin.visit && drawn.state === expected }
    }
}

internal fun SignalUiState.canOfferScreen(): Boolean =
    isLinked && !notOffered && !unreachable && !linkingBusy && !unlinkConfirmOpen && pendingProposal == null &&
        overlay == null && !settingsOpen && !safetyBusy && safetyNumberSheet == null &&
        !photoViewerOpen && actionTarget == null && pendingDeleteMessage == null && mutatingMessageId == null &&
        editingMessage == null && replyingToMessage == null &&
        (activeChatId == null || (!loadingMessages && loadedHistoryChatId == activeChatId &&
            activeChat?.let { !it.blocked && !it.isSafetyChanged && !it.isPendingRequest } == true &&
            !SignalStore.isSensitiveThread(activeChatId, messages)))

internal fun SignalStore.signalScreenSurface(frame: SignalScreenFrame, frames: SignalScreenFrameCache): ScreenSurface? {
    val state = frame.state
    if (!state.canOfferScreen()) return null
    suspend fun drawn(matches: (SignalUiState) -> Boolean): Boolean? {
        val expected = uiState.value
        if (!expected.canOfferScreen() || expected.status?.aci != state.status?.aci || !matches(expected)) return null
        if (frames.confirm(frame, expected) != true) return null
        return true.takeIf { frames.current(uiState.value)?.state === expected }
    }
    val active = state.activeChat
    if (active != null) {
        suspend fun inChat(matches: (SignalUiState) -> Boolean) = drawn {
            it.activeChatId == active.id && it.chatVisit === state.chatVisit && matches(it)
        }
        val composerLabel = if (state.pendingAttachments.isEmpty()) SIGNAL_MESSAGE_FIELD_LABEL else SIGNAL_CAPTION_FIELD_LABEL
        return ScreenSurface(
            view = "signal",
            layer = "signal-conversation",
            controls = buildList {
                add(ScreenControl.Button(SIGNAL_BACK_LABEL) {
                    closeChat()
                    drawn { it.activeChatId == null }
                })
                add(ScreenControl.Button(SIGNAL_CHAT_SEARCH_BUTTON) {
                    setInChatSearchOpen(!state.inChatSearchOpen)
                    inChat { it.inChatSearchOpen != state.inChatSearchOpen }
                })
                if (state.inChatSearchOpen) {
                    add(ScreenControl.Field(SIGNAL_CHAT_SEARCH_FIELD) { value ->
                        updateInChatSearchQuery(value)
                        runInChatSearch()
                        inChat { it.inChatSearchOpen && it.inChatSearchQuery == value }
                    })
                }
                if (!state.sendingMessage && !state.draftingReply) {
                    add(ScreenControl.Field(composerLabel, multiline = true) { value ->
                        updateComposer(value)
                        inChat { !it.sendingMessage && !it.draftingReply && it.composerText == value && it.pendingAttachments == state.pendingAttachments }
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
                drawn { it.activeChatId == null && it.searchQuery == value }
            },
        ) + if (state.loadingStatus || state.loadingChats) emptyList() else listOf(
            ScreenControl.Button(SIGNAL_REFRESH_LABEL) {
                refreshStatusAndData()
                drawn { it.activeChatId == null && !it.loadingStatus && !it.loadingChats && it.errorBanner == null }
            },
        ),
    )
}

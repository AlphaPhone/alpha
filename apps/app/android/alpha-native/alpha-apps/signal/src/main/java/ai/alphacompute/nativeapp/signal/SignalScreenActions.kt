package ai.alphacompute.nativeapp.signal

import ai.alphacompute.nativeapp.common.screen.CLEAR_SEARCH_LABEL
import ai.alphacompute.nativeapp.common.screen.DrawnSearchPill
import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import ai.alphacompute.nativeapp.common.screen.SearchPillFrames
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

internal const val SIGNAL_SEARCH_LABEL = "Search Signal"
internal const val SIGNAL_BACK_LABEL = "Back to chats"
internal const val SIGNAL_MESSAGE_FIELD_LABEL = "Signal message"
internal const val SIGNAL_CAPTION_FIELD_LABEL = "Add a caption to send"
internal const val SIGNAL_CHAT_SEARCH_BUTTON = "Search in chat"
internal const val SIGNAL_CHAT_SEARCH_FIELD = "Search messages in chat"
internal const val SIGNAL_AI_DRAFT_LABEL = "AI Draft Reply"
internal const val SIGNAL_SYNC_LABEL = "Sync from phone"
internal const val SIGNAL_MARK_LISTED_LABEL = "Mark listed chats read"
internal const val SIGNAL_LISTED_DONE = "Marked listed chats through their previews."
internal const val SIGNAL_LISTED_FAILED = "Couldn't mark some listed chats as read."

internal class SignalScreenMounts(private val changed: () -> Unit) {
    val buttons = ScreenPlacements(Unit, changed)
    private val list = SearchPillFrames<SignalUiState> { it.searchQuery }
    private val chat = SearchPillFrames<SignalUiState> { it.inChatSearchQuery }

    fun listPlaced(pill: MountedSearchPill, visible: Boolean) {
        list.placed(pill, visible)
        changed()
    }

    fun chatPlaced(pill: MountedSearchPill, visible: Boolean) {
        chat.placed(pill, visible)
        changed()
    }

    fun search(state: SignalUiState?): DrawnSearchPill<SignalUiState>? {
        list.foregroundChanged(state != null && state.activeChatId == null)
        chat.foregroundChanged(state?.inChatSearchOpen == true && state.activeChatId != null)
        return if (state?.activeChatId == null) list.capture(state) else chat.capture(state)
    }
}

class SignalScreenFrame internal constructor(
    internal val state: SignalUiState,
    internal val visit: Any,
    internal val visible: Set<String>,
    internal val search: DrawnSearchPill<SignalUiState>?,
)

internal class SignalScreenFrameCache(private val mounts: SignalScreenMounts) {
    private val presented = MutableStateFlow<SignalScreenFrame?>(null)

    fun showsSameSearch(origin: DrawnSearchPill<SignalUiState>): Boolean =
        presented.value?.search?.sameFieldAs(origin) == true

    fun rendered(state: SignalUiState?, visible: Set<String> = mounts.buttons.visible(Unit)): SignalScreenFrame? {
        val offered = state?.takeIf { it.canOfferScreen() }
        val search = mounts.search(offered)
        val previous = presented.value
        if (previous?.state !== offered || previous?.visible != visible || previous?.search !== search) {
            presented.value = offered?.let { SignalScreenFrame(it, previous?.visit ?: Any(), visible, search) }
        }
        return presented.value
    }

    suspend fun confirm(origin: SignalScreenFrame, expected: SignalUiState, mounted: (SignalScreenFrame) -> Boolean): Boolean? {
        fun confirms(frame: SignalScreenFrame?) =
            frame != null && frame.visit === origin.visit && frame.state === expected && mounted(frame)
        presented.first { it == null || it.visit !== origin.visit || confirms(it) }
        return true.takeIf { confirms(presented.value) }
    }
}

internal fun SignalUiState.canOfferScreen(): Boolean =
    isLinked && !checkingIdentity && !containsCredentials && !notOffered && !unreachable && !syncingFromPhone && markingListed == null && !linkingBusy && !unlinkConfirmOpen && pendingProposal == null &&
        overlay == null && !settingsOpen && !safetyBusy && safetyNumberSheet == null &&
        !photoViewerOpen && actionTarget == null && pendingDeleteMessage == null && mutatingMessageId == null &&
        editingMessage == null && replyingToMessage == null &&
        (activeChatId == null || (!loadingMessages && loadedHistoryChatId == activeChatId &&
            activeChat?.let { !it.blocked && !it.isSafetyChanged && !it.isPendingRequest } == true))

// spec/app/signal/index.md, "The signed Signal activity offers the labels of its current ordinary view and keeps message changes behind review"
internal fun SignalStore.signalScreenSurface(frame: SignalScreenFrame, frames: SignalScreenFrameCache): ScreenSurface? {
    val state = frame.state
    if (uiState.value !== state || !state.canOfferScreen()) return null
    suspend fun drawn(
        mounted: (SignalScreenFrame) -> Boolean = { true },
        matches: (SignalUiState) -> Boolean,
    ): Boolean? {
        val expected = uiState.value
        if (!expected.canOfferScreen() || expected.status?.aci != state.status?.aci || !matches(expected)) return null
        if (frames.confirm(frame, expected, mounted) != true) return null
        return true.takeIf { uiState.value === expected }
    }

    val active = state.activeChat
    suspend fun search(value: String): Boolean? {
        val origin = frame.search ?: return false
        if (uiState.value !== state) return false
        if (active == null) {
            updateSearchQuery(value)
            if (!runSearch()) return null
        } else {
            updateInChatSearchQuery(value)
            if (!runInChatSearch()) return null
        }
        return drawn({ it.search != null && (value.isNotEmpty() || !it.search.clearVisible) }) {
            if (active == null) it.activeChatId == null && it.filterVisit === state.filterVisit && it.searchQuery == value
            else it.activeChatId == active.id && it.chatVisit === state.chatVisit && it.inChatSearchOpen && it.inChatSearchQuery == value
        }?.takeIf { frames.showsSameSearch(origin) }
    }

    val controls = buildList<ScreenControl> {
        if (frame.search != null) {
            add(ScreenControl.Field(if (active == null) SIGNAL_SEARCH_LABEL else SIGNAL_CHAT_SEARCH_FIELD) { search(it) })
            if (frame.search.clearVisible) add(ScreenControl.Button(CLEAR_SEARCH_LABEL) { search("") })
        }
        if (active != null) {
            if (SIGNAL_BACK_LABEL in frame.visible && canReplaceConversation(allowUntouchedPrefill = true)) {
                add(ScreenControl.Button(SIGNAL_BACK_LABEL) {
                    if (uiState.value !== state || !canReplaceConversation(allowUntouchedPrefill = true)) return@Button false
                    closeChat()
                    drawn({ it.search != null || SignalChatFilter.ALL.label in it.visible }) { it.activeChatId == null }
                })
            }
            if (SIGNAL_CHAT_SEARCH_BUTTON in frame.visible) {
                add(ScreenControl.Button(SIGNAL_CHAT_SEARCH_BUTTON) {
                    if (uiState.value !== state) return@Button false
                    setInChatSearchOpen(!state.inChatSearchOpen)
                    drawn({ (it.search != null) == !state.inChatSearchOpen }) {
                        it.activeChatId == active.id && it.chatVisit === state.chatVisit && it.inChatSearchOpen != state.inChatSearchOpen
                    }
                })
            }
            val composer = if (state.pendingAttachments.isEmpty()) SIGNAL_MESSAGE_FIELD_LABEL else SIGNAL_CAPTION_FIELD_LABEL
            if (active.canWrite && composer in frame.visible && !state.sendingMessage && !state.draftingReply) {
                add(ScreenControl.Field(composer, multiline = true) { value ->
                    if (uiState.value !== state) return@Field false
                    updateComposer(value)
                    drawn({ composer in it.visible }) {
                        it.activeChatId == active.id && it.chatVisit === state.chatVisit && !it.sendingMessage &&
                            !it.draftingReply && it.composerText == value && it.pendingAttachments == state.pendingAttachments
                    }
                })
            }
        } else {
            for (filter in SignalChatFilter.railFilters(state.requestCount)) {
                if (filter.label !in frame.visible) continue
                if (filter == state.filter) add(ScreenControl.SelectedOption(filter.label))
                else if (!state.loadingStatus && !state.loadingChats) add(ScreenControl.Button(filter.label) {
                    if (uiState.value !== state) return@Button false
                    if (!setFilter(filter)) null else drawn({ filter.label in it.visible }) {
                        it.activeChatId == null && it.filter == filter && it.searchEdit === state.searchEdit &&
                            !it.loadingChats && it.errorBanner == null
                    }
                })
            }
        }
    }
    if (controls.isEmpty()) return null
    return ScreenSurface("signal", if (active == null) "signal-chats" else "signal-conversation", controls)
}

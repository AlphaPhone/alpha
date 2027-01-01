package ai.alphacompute.nativeapp.telegram

import ai.alphacompute.nativeapp.chatkit.OtpRedactionGuard
import ai.alphacompute.nativeapp.common.screen.CLEAR_SEARCH_LABEL
import ai.alphacompute.nativeapp.common.screen.DrawnSearchPill
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import ai.alphacompute.nativeapp.common.screen.SearchPillFrames

internal const val TELEGRAM_SAVED_LABEL = "Saved Messages"
internal const val TELEGRAM_SEARCH_LABEL = "Search Telegram"
internal const val TELEGRAM_NEW_CHAT_LABEL = "New chat"
internal const val TELEGRAM_BACK_LABEL = "Back to chats"
internal const val TELEGRAM_MESSAGE_FIELD_LABEL = "Message"
internal const val TELEGRAM_AI_DRAFT_LABEL = "AI Draft Reply"
internal const val TELEGRAM_REFRESH_LABEL = "Refresh"
internal const val TELEGRAM_MENU_LABEL = "More Telegram options"
internal const val TELEGRAM_CHAT_SEARCH_LABEL = "Search in chat"
internal const val TELEGRAM_CHAT_QUERY_LABEL = "Search messages in chat"
internal const val TELEGRAM_USERNAME_LABEL = "Username (e.g. @alex)"
internal const val TELEGRAM_NEW_CHAT_CANCEL_LABEL = "Cancel"

internal sealed interface TelegramNewChatMount {
    data object Chats : TelegramNewChatMount
    data class Sheet(val edit: Any) : TelegramNewChatMount
}

internal class TelegramMounts(changed: () -> Unit) {
    val frames = TelegramScreenFrameCache()
    val filterTabs = ScreenPlacements(TelegramChatFilter.ALL, changed)
    val savedRows = ScreenPlacements("", changed)
    val messageFields = ScreenPlacements(0L, changed)
    val newChat = ScreenPlacements<TelegramNewChatMount>(TelegramNewChatMount.Chats, changed)

    fun frame(state: TelegramUiState?, chatVisit: Long?, bottom: Float): TelegramScreenFrame? {
        if (state == null) return frames.frame(null)
        fun <G : Any> ScreenPlacements<G>.aboveDock(group: G) = visible(group) { _, bounds -> bounds.bottom <= bottom }
        val message = chatVisit?.takeIf {
            state.activeChatId != null && TELEGRAM_MESSAGE_FIELD_LABEL in messageFields.aboveDock(it)
        }
        if (state.activeChatId != null || state.chatsMenuOpen) return frames.frame(state, messageVisit = message)
        if (state.newChatDialogOpen) {
            return frames.frame(state, visibleNewChat = newChat.aboveDock(TelegramNewChatMount.Sheet(state.newChatEdit)))
        }
        val saved = state.status?.user?.id?.let { "user:$it" }?.takeIf { TELEGRAM_SAVED_LABEL in savedRows.aboveDock(it) }
        return frames.frame(
            state,
            mountedSavedPeer = saved,
            visibleFilters = filterTabs.aboveDock(state.filter),
            visibleNewChat = newChat.aboveDock(TelegramNewChatMount.Chats),
        )
    }
}

class TelegramScreenFrame internal constructor(
    internal val state: TelegramUiState,
    internal val visit: Any = Any(),
    internal val savedPeer: String? = null,
    internal val search: DrawnSearchPill<TelegramUiState>? = null,
    internal val messageVisit: Long? = null,
    internal val visibleFilters: Set<String> = emptySet(),
    internal val visibleNewChat: Set<String> = emptySet(),
)

internal class TelegramScreenFrameCache {
    val list = SearchPillFrames<TelegramUiState> { it.searchQuery }
    val chat = SearchPillFrames<TelegramUiState> { it.inChatSearchQuery }
    private var presented: TelegramScreenFrame? = null

    fun frame(
        state: TelegramUiState?,
        mountedSavedPeer: String? = null,
        messageVisit: Long? = null,
        visibleFilters: Set<String> = emptySet(),
        visibleNewChat: Set<String> = emptySet(),
    ): TelegramScreenFrame? {
        val safe = state?.takeIf { it.canOfferScreen() }
        val open = safe?.takeUnless { it.newChatDialogOpen || it.chatsMenuOpen }
        val onList = open != null && open.activeChatId == null
        val filters = if (onList) visibleFilters else emptySet()
        list.foregroundChanged(onList)
        chat.foregroundChanged(open?.activeChatId != null && open.inChatSearchOpen)
        val search = if (open?.activeChatId == null) list.capture(open) else chat.capture(open)
        val saved = open?.takeIf { mountedSavedPeer != null && it.activeChatId == null && !it.loadingChats }
            ?.let { list -> list.displayedChats.singleOrNull { it.chat == mountedSavedPeer && list.isSavedMessages(it) }?.chat }
        val message = messageVisit?.takeIf { open?.activeChat?.canPost == true && !open.sendingMessage && !open.draftingReply }
        val previous = presented
        if (previous?.state !== safe || previous?.search !== search || previous?.savedPeer != saved ||
            previous?.messageVisit != message || previous?.visibleFilters != filters || previous?.visibleNewChat != visibleNewChat
        ) {
            presented = safe?.let { TelegramScreenFrame(it, previous?.visit ?: Any(), saved, search, message, filters, visibleNewChat) }
        }
        return presented
    }
}

internal fun TelegramUiState.needsSecureWindow(): Boolean =
    !isSignedIn || checkingIdentity || authBusy || signOutConfirmOpen || pendingDeleteMessage != null ||
        pendingProposal != null || editProfileOpen || forwardingMessage != null || savingProfile ||
        (newChatDialogOpen && OtpRedactionGuard.containsCredential(newChatUsername)) ||
        if (activeChatId == null) OtpRedactionGuard.containsCredential(searchQuery)
        else loadingMessages || loadedChatId != activeChatId || activeChat?.let { hasSensitiveConversation(it) } != false ||
            OtpRedactionGuard.containsCredential(composerText) ||
            (inChatSearchOpen && OtpRedactionGuard.containsCredential(inChatSearchQuery))

internal fun TelegramUiState.canOfferScreen(): Boolean =
    !needsSecureWindow() && !notOffered && !unreachable && !photoViewerOpen && actionTarget == null &&
        mutatingMessageId == null && profileTargetChat == null && !pinningMessage && forwardingToChatId == null &&
        editingMessage == null && replyingToMessage == null && pendingMedia == null && !sendingMedia

internal fun TelegramUiState.acceptsDraft(text: String): Boolean =
    activeChat?.canPost == true && !sendingMessage && canOfferScreen() && !OtpRedactionGuard.containsCredential(text)

internal fun TelegramStore.telegramScreenSurface(
    frame: TelegramScreenFrame,
    confirmFrame: suspend ((TelegramScreenFrame) -> Boolean) -> Boolean?,
): ScreenSurface? {
    val state = frame.state
    if (state !== uiState.value || !state.canOfferScreen()) return null
    suspend fun confirm(matches: (TelegramUiState) -> Boolean) = confirmFrame { matches(it.state) }
    suspend fun confirmNewChat(label: String, matches: (TelegramUiState) -> Boolean): Boolean? {
        val edit = uiState.value.newChatEdit
        return confirmFrame {
            it.state.newChatEdit === edit && label in it.visibleNewChat && matches(it.state)
        }?.takeIf { it }
    }
    if (state.newChatDialogOpen) {
        val controls = listOf(
            ScreenControl.Field(TELEGRAM_USERNAME_LABEL) { value ->
                if (uiState.value !== state || OtpRedactionGuard.containsCredential(value)) return@Field false
                updateNewChatUsername(value)
                confirmNewChat(TELEGRAM_USERNAME_LABEL) { it.newChatDialogOpen && it.newChatUsername == value }
            },
            ScreenControl.Button(TELEGRAM_NEW_CHAT_CANCEL_LABEL) {
                if (uiState.value !== state) return@Button false
                setNewChatDialogOpen(false)
                confirmNewChat(TELEGRAM_NEW_CHAT_LABEL) { !it.newChatDialogOpen && it.activeChatId == null }
            },
        ).filter { it.label in frame.visibleNewChat }
        return if (controls.isEmpty()) null else ScreenSurface("telegram", "telegram-new-chat", controls)
    }
    val active = state.activeChat
    suspend fun search(pill: DrawnSearchPill<TelegramUiState>, value: String): Boolean? {
        if (state !== uiState.value) return false
        val visit = chatVisit
        if (active == null) {
            updateSearchQuery(value)
            if (!runSearch()) return null
        } else {
            updateInChatSearchQuery(value)
            if (!runInChatSearch()) return null
        }
        val expected = uiState.value
        if (visit != chatVisit || expected.activeChatId != state.activeChatId || !expected.canOfferScreen()) return null
        if (active == null) {
            if (expected.filter != state.filter || expected.searchQuery != value || expected.loadingChats) return null
        } else if (!expected.inChatSearchOpen || expected.inChatSearchQuery != value) return null
        return confirmFrame {
            it.state === expected && it.search != null && pill.sameFieldAs(it.search) && (value.isNotEmpty() || !it.search.clearVisible)
        }?.takeIf { it }
    }
    fun MutableList<ScreenControl>.searchControls(label: String) {
        val pill = frame.search ?: return
        add(ScreenControl.Field(label) { search(pill, it) })
        if (pill.clearVisible) add(ScreenControl.Button(CLEAR_SEARCH_LABEL) { search(pill, "") })
    }
    if (active != null) {
        return ScreenSurface(
            view = "telegram",
            layer = "telegram-conversation",
            controls = buildList {
                add(
                    ScreenControl.Button(TELEGRAM_BACK_LABEL) {
                        closeChat()
                        confirm { it.activeChatId == null && it.isSignedIn }
                    },
                )
                add(ScreenControl.Button(TELEGRAM_CHAT_SEARCH_LABEL) {
                    setInChatSearchOpen(!state.inChatSearchOpen)
                    confirmFrame {
                        it.state.activeChatId == active.chat && it.state.inChatSearchOpen != state.inChatSearchOpen &&
                            (!it.state.inChatSearchOpen || it.search != null)
                    }?.takeIf { it }
                })
                if (state.inChatSearchOpen) searchControls(TELEGRAM_CHAT_QUERY_LABEL)
                if (frame.messageVisit == chatVisit) {
                    add(
                        ScreenControl.Field(TELEGRAM_MESSAGE_FIELD_LABEL, multiline = true) { value ->
                            if (uiState.value !== state || frame.messageVisit != chatVisit || !state.acceptsDraft(value)) return@Field false
                            updateComposer(value)
                            confirmFrame { drawn ->
                                drawn.messageVisit == frame.messageVisit && chatVisit == frame.messageVisit &&
                                    drawn.state.openedFromChat === state.openedFromChat &&
                                    drawn.state.activeChatId == active.chat && drawn.state.composerText == value
                            }
                        },
                    )
                }
            },
        )
    }
    if (state.chatsMenuOpen) {
        return ScreenSurface("telegram", "telegram-menu", listOf(ScreenControl.Button(TELEGRAM_REFRESH_LABEL) {
            setChatsMenuOpen(false)
            refreshStatusAndData()
            confirm { it.activeChatId == null && it.isSignedIn && !it.chatsMenuOpen && !it.loadingStatus && it.errorBanner == null }
        }))
    }
    return ScreenSurface(
        view = "telegram",
        layer = "telegram-chats",
        controls = buildList {
            searchControls(TELEGRAM_SEARCH_LABEL)
            frame.savedPeer?.let { peer ->
                add(ScreenControl.Button(TELEGRAM_SAVED_LABEL) {
                    if (uiState.value !== state || !openForAgent(peer)) return@Button null
                    val visit = chatVisit
                    confirm { it.activeChatId == peer && it.loadedChatId == peer &&
                        it.activeChat?.let(it::isSavedMessages) == true && chatVisit == visit && it.canOfferScreen() }
                })
            }
            if (TELEGRAM_NEW_CHAT_LABEL in frame.visibleNewChat) {
                add(ScreenControl.Button(TELEGRAM_NEW_CHAT_LABEL) {
                    if (uiState.value !== state) return@Button false
                    setNewChatDialogOpen(true)
                    confirmNewChat(TELEGRAM_USERNAME_LABEL) { it.activeChatId == null && it.newChatDialogOpen }
                })
            }
            add(ScreenControl.Button(TELEGRAM_MENU_LABEL) {
                setChatsMenuOpen(true)
                confirm { it.activeChatId == null && it.chatsMenuOpen }
            })
            for (filter in TelegramChatFilter.entries) {
                if (filter.label !in frame.visibleFilters) continue
                add(if (filter == state.filter) ScreenControl.SelectedOption(filter.label) else ScreenControl.Button(filter.label) {
                    if (uiState.value !== state) return@Button false
                    if (!setFilter(filter)) return@Button null
                    val expected = uiState.value
                    if (expected.filter != filter || expected.loadingChats) return@Button null
                    confirmFrame { it.state === expected && filter.label in it.visibleFilters }?.takeIf { it }
                })
            }
        },
    )
}

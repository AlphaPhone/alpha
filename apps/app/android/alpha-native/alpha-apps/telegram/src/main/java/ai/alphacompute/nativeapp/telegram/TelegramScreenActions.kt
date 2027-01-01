package ai.alphacompute.nativeapp.telegram

import ai.alphacompute.nativeapp.chatkit.OtpRedactionGuard
import ai.alphacompute.nativeapp.common.screen.CLEAR_SEARCH_LABEL
import ai.alphacompute.nativeapp.common.screen.DrawnSearchPill
import ai.alphacompute.nativeapp.common.screen.ScreenControl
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

class TelegramScreenFrame internal constructor(
    internal val state: TelegramUiState,
    internal val visit: Any = Any(),
    internal val savedPeer: String? = null,
    internal val search: DrawnSearchPill<TelegramUiState>? = null,
    internal val messageVisit: Long? = null,
    internal val visibleFilters: Set<String> = emptySet(),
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
            previous?.messageVisit != message || previous?.visibleFilters != filters
        ) {
            presented = safe?.let { TelegramScreenFrame(it, previous?.visit ?: Any(), saved, search, message, filters) }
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
    if (state.newChatDialogOpen) {
        return ScreenSurface("telegram", "telegram-new-chat", listOf(
            ScreenControl.Field(TELEGRAM_USERNAME_LABEL) { value ->
                updateNewChatUsername(value)
                confirm { it.newChatDialogOpen && it.newChatUsername == value }
            },
            ScreenControl.Button("Cancel") {
                setNewChatDialogOpen(false)
                confirm { !it.newChatDialogOpen && it.activeChatId == state.activeChatId }
            },
        ))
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
            add(ScreenControl.Button(TELEGRAM_NEW_CHAT_LABEL) {
                setNewChatDialogOpen(true)
                confirm { it.activeChatId == null && it.newChatDialogOpen }
            })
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

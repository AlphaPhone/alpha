package ai.alphacompute.nativeapp.telegram

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface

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
)

internal class TelegramScreenFrameCache {
    private var presented: TelegramScreenFrame? = null

    fun frame(state: TelegramUiState?): TelegramScreenFrame? =
        state?.let { visible ->
            presented?.takeIf { it.state === visible } ?: TelegramScreenFrame(visible)
        }.also { presented = it }
}

internal fun TelegramUiState.canOfferScreen(): Boolean =
    isSignedIn && !checkingIdentity && !notOffered && !unreachable && !authBusy && !signOutConfirmOpen && pendingProposal == null &&
        !photoViewerOpen && actionTarget == null && pendingDeleteMessage == null && mutatingMessageId == null &&
        profileTargetChat == null && !editProfileOpen && !savingProfile && !pinningMessage &&
        forwardingMessage == null && forwardingToChatId == null &&
        editingMessage == null && replyingToMessage == null && pendingMedia == null && !sendingMedia &&
        (activeChatId == null || activeChat?.let {
            !loadingMessages && loadedChatId == it.chat && !TelegramStore.isChatSensitive(it, messages)
        } == true)

internal fun TelegramStore.telegramScreenSurface(
    frame: TelegramScreenFrame,
    confirm: suspend ((TelegramUiState) -> Boolean) -> Boolean?,
): ScreenSurface? {
    val state = frame.state
    if (!state.canOfferScreen()) return null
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
                    confirm { it.activeChatId == active.chat && it.inChatSearchOpen != state.inChatSearchOpen }
                })
                if (state.inChatSearchOpen) {
                    add(ScreenControl.Field(TELEGRAM_CHAT_QUERY_LABEL) { value ->
                        updateInChatSearchQuery(value)
                        runInChatSearch()
                        confirm { it.activeChatId == active.chat && it.inChatSearchOpen && it.inChatSearchQuery == value }
                    })
                }
                if (active.canPost && !state.sendingMessage && !state.draftingReply) {
                    add(
                        ScreenControl.Field(TELEGRAM_MESSAGE_FIELD_LABEL, multiline = true) { value ->
                            updateComposer(value)
                            confirm {
                                it.canOfferScreen() && !it.newChatDialogOpen && it.openedFromChat === state.openedFromChat &&
                                    it.activeChat?.canPost == true && !it.sendingMessage && !it.draftingReply &&
                                    it.activeChatId == active.chat && it.composerText == value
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
            add(ScreenControl.Field(TELEGRAM_SEARCH_LABEL) { value ->
                updateSearchQuery(value)
                runSearch()
                confirm { it.activeChatId == null && it.isSignedIn && it.searchQuery == value }
            })
            add(ScreenControl.Button(TELEGRAM_NEW_CHAT_LABEL) {
                setNewChatDialogOpen(true)
                confirm { it.activeChatId == null && it.newChatDialogOpen }
            })
            add(ScreenControl.Button(TELEGRAM_MENU_LABEL) {
                setChatsMenuOpen(true)
                confirm { it.activeChatId == null && it.chatsMenuOpen }
            })
            for (filter in TelegramChatFilter.entries.filterNot { it == state.filter }) {
                add(ScreenControl.Button(filter.label) {
                    setFilter(filter)
                    confirm { it.activeChatId == null && it.isSignedIn && it.filter == filter && !it.loadingChats }
                })
            }
        },
    )
}

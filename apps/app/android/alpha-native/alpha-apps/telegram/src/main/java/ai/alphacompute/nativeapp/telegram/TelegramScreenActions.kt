package ai.alphacompute.nativeapp.telegram

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface

internal const val TELEGRAM_SEARCH_LABEL = "Search Telegram"
internal const val TELEGRAM_NEW_CHAT_LABEL = "New chat"
internal const val TELEGRAM_BACK_LABEL = "Back to chats"
internal const val TELEGRAM_MESSAGE_FIELD_LABEL = "Message"
internal const val TELEGRAM_AI_DRAFT_LABEL = "AI Draft Reply"
internal const val TELEGRAM_REFRESH_LABEL = "Refresh"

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

internal fun TelegramStore.telegramScreenSurface(frame: TelegramScreenFrame): ScreenSurface? {
    val state = frame.state
    if (!state.isSignedIn || state.signOutConfirmOpen) return null
    val active = state.activeChat
    if (active != null) {
        if (TelegramStore.isChatSensitive(active, state.messages)) return null
        return ScreenSurface(
            view = "telegram",
            layer = "telegram-conversation",
            controls = buildList {
                add(
                    ScreenControl.Button(TELEGRAM_BACK_LABEL) {
                        closeChat()
                        uiState.value.activeChatId == null
                    },
                )
                if (active.canPost) {
                    add(
                        ScreenControl.Field(TELEGRAM_MESSAGE_FIELD_LABEL, multiline = true) { value ->
                            updateComposer(value)
                            val updated = uiState.value
                            updated.activeChatId == active.chat && updated.composerText == value
                        },
                    )
                    add(
                        ScreenControl.Button(TELEGRAM_AI_DRAFT_LABEL) {
                            generateAiDraftReply()
                        },
                    )
                }
            },
        )
    }
    return ScreenSurface(
        view = "telegram",
        layer = "telegram-chats",
        controls = listOf(
            ScreenControl.Field(TELEGRAM_SEARCH_LABEL) { value ->
                updateSearchQuery(value)
                uiState.value.searchQuery == value
            },
            ScreenControl.Button(TELEGRAM_NEW_CHAT_LABEL) {
                setNewChatDialogOpen(true)
                uiState.value.newChatDialogOpen
            },
            ScreenControl.Button(TELEGRAM_REFRESH_LABEL) {
                refreshChats()
                true
            },
        ),
    )
}

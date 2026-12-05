package ai.alphacompute.nativeapp.messages

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
internal const val MESSAGES_SEARCH_LABEL = "Search messages"
internal const val MESSAGES_START_CHAT_LABEL = "Start chat"
internal const val MESSAGES_RECIPIENT_LABEL = "Recipient"
internal const val MESSAGES_PHONE_NUMBER_LABEL = "Phone number"
internal const val MESSAGES_CANCEL_NEW_CHAT_LABEL = "Cancel"
internal const val MESSAGES_BACK_LABEL = "Back"

internal fun MessagesStore.messagesScreenSurface(state: MessagesUiState): ScreenSurface? {
    if (state.showAttachSheet) return null
    if (state.activeThreadId != null) {
        val thread = state.activeThread ?: return null
        if (state.newChatDraft != null || MessagesOrganizer.looksLikeSensitiveOtp(thread)) return null
        return ScreenSurface("messages", "messages-thread", listOf(
            ScreenControl.Button(MESSAGES_BACK_LABEL) {
                closeThread()
                uiState.value.activeThreadId == null
            },
            ScreenControl.Field(thread.transport.composerLabel) { value ->
                updateComposer(value)
                val written = uiState.value
                written.activeThreadId == thread.id && written.composerText == value
            },
        ))
    }
    if (state.newChatDraft != null) return ScreenSurface("messages", "messages-new-conversation", listOf(
        ScreenControl.Field(MESSAGES_RECIPIENT_LABEL) { value ->
            updateNewChatDraft(NewChatField.RECIPIENT, value)
            uiState.value.newChatDraft?.recipient == value
        },
        ScreenControl.Field(MESSAGES_PHONE_NUMBER_LABEL) { value ->
            updateNewChatDraft(NewChatField.PHONE_NUMBER, value)
            uiState.value.newChatDraft?.phoneNumber == value
        },
        ScreenControl.Button(MESSAGES_CANCEL_NEW_CHAT_LABEL) {
            setNewChatDialogOpen(false)
            uiState.value.newChatDraft == null
        },
    ))
    return ScreenSurface("messages", "messages-list", listOf(
        ScreenControl.Field(MESSAGES_SEARCH_LABEL) { value ->
            updateSearch(value)
            uiState.value.searchQuery == value
        },
        ScreenControl.Button(MESSAGES_START_CHAT_LABEL) {
            setNewChatDialogOpen(true)
            uiState.value.newChatDraft != null
        },
    ))
}

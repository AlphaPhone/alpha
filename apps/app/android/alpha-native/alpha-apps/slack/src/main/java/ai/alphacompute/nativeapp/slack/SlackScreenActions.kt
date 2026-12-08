package ai.alphacompute.nativeapp.slack

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface

internal const val SLACK_SEARCH_LABEL = "Search Slack"
internal const val SLACK_NEW_DM_LABEL = "New message"
internal const val SLACK_BACK_LABEL = "Back to channels"
internal const val SLACK_BACK_CHANNEL_LABEL = "Back to channel"
internal const val SLACK_MESSAGE_FIELD_LABEL = "Message"
internal const val SLACK_AI_DRAFT_LABEL = "AI Draft Reply"
internal const val SLACK_REFRESH_LABEL = "Refresh"

class SlackScreenFrame internal constructor(
    internal val state: SlackUiState,
)

internal class SlackScreenFrameCache {
    private var presented: SlackScreenFrame? = null

    fun frame(state: SlackUiState?): SlackScreenFrame? =
        state?.let { visible ->
            presented?.takeIf { it.state === visible } ?: SlackScreenFrame(visible)
        }.also { presented = it }
}

internal fun SlackStore.slackScreenSurface(frame: SlackScreenFrame): ScreenSurface? {
    val state = frame.state
    if (!state.isConnected || state.isOAuthInProgress || state.signOutConfirmOpen) return null
    val conv = state.activeConversation
    if (conv != null) {
        val activeMsgs = if (state.activeThreadTs != null) state.threadReplies else state.messages
        if (SlackStore.isSensitiveThread(conv.id, activeMsgs)) return null
        val isThread = state.activeThreadTs != null
        return ScreenSurface(
            view = "slack",
            layer = if (isThread) "slack-thread" else "slack-conversation",
            controls = listOf(
                ScreenControl.Button(if (isThread) SLACK_BACK_CHANNEL_LABEL else SLACK_BACK_LABEL) {
                    if (isThread) {
                        closeThread()
                        uiState.value.activeThreadTs == null
                    } else {
                        closeConversation()
                        uiState.value.activeChannelId == null
                    }
                },
                ScreenControl.Field(SLACK_MESSAGE_FIELD_LABEL, multiline = true) { value ->
                    updateComposer(value)
                    uiState.value.composerText == value
                },
                ScreenControl.Button(SLACK_AI_DRAFT_LABEL) {
                    generateAiDraftReply()
                },
            ),
        )
    }
    return ScreenSurface(
        view = "slack",
        layer = "slack-channels",
        controls = listOf(
            ScreenControl.Field(SLACK_SEARCH_LABEL) { value ->
                updateSearchQuery(value)
                uiState.value.searchQuery == value
            },
            ScreenControl.Button(SLACK_NEW_DM_LABEL) {
                setNewDmDialogOpen(true)
                uiState.value.newDmDialogOpen
            },
            ScreenControl.Button(SLACK_REFRESH_LABEL) {
                refreshConversations()
                true
            },
        ),
    )
}

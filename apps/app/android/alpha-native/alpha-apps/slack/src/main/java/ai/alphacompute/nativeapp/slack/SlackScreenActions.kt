package ai.alphacompute.nativeapp.slack

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface

internal const val SLACK_SEARCH_LABEL = "Search Slack"
internal const val SLACK_NEW_DM_LABEL = "New message"
internal const val SLACK_BACK_LABEL = "Back to channels"
internal const val SLACK_BACK_CHANNEL_LABEL = "Back to channel"
internal const val SLACK_MESSAGE_FIELD_LABEL = "Message"
internal const val SLACK_MENU_LABEL = "More Slack options"
internal const val SLACK_PERSON_LABEL = "Find a person"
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

internal fun SlackUiState.canOfferScreen(): Boolean {
    if (isOAuthInProgress || signOutConfirmOpen || signingOut || unreachable || draftBusy) return false
    if (messageActionTarget != null || editingMessage != null || pendingDeleteMessage != null ||
        mutatingMessageTs != null || uploadingFile || pendingUpload != null || sendingMessage || draftingReply
    ) return false
    val channel = activeConversation ?: return activeChannelId == null && openDrafts.isEmpty()
    return historyLoaded && !loadingMessages && !SlackStore.isSensitiveThread(channel.id, messages) &&
        (activeThreadTs == null || (repliesLoaded && !SlackStore.isSensitiveThread(channel.id, threadReplies)))
}

internal fun SlackStore.slackScreenSurface(
    frame: SlackScreenFrame,
    confirm: suspend ((SlackUiState) -> Boolean) -> Boolean?,
): ScreenSurface? {
    val state = frame.state
    val account = state.activeAccount?.accountId ?: return null
    if (!state.canOfferScreen()) return null

    suspend fun drawn(matches: (SlackUiState) -> Boolean) = confirm {
        it.activeAccount?.accountId == account && it.canOfferScreen() && matches(it)
    }

    if (state.newDmDialogOpen) {
        return ScreenSurface("slack", "slack-new-dm", listOf(
            ScreenControl.Field(SLACK_PERSON_LABEL) { value ->
                searchPeopleForDm(value)
                drawn { it.newDmDialogOpen && it.newDmQuery == value }
            },
            ScreenControl.Button("Close") {
                setNewDmDialogOpen(false)
                drawn { !it.newDmDialogOpen && it.activeChannelId == null }
            },
        ))
    }
    val conversation = state.activeConversation
    if (conversation != null) {
        val thread = state.activeThreadTs
        val controls = buildList {
            if (state.composerText.isEmpty()) {
                add(ScreenControl.Button(if (thread != null) SLACK_BACK_CHANNEL_LABEL else SLACK_BACK_LABEL) {
                    if (thread != null) {
                        closeThread()
                        drawn { it.activeChannelId == conversation.id && it.activeThreadTs == null && it.historyLoaded }
                    } else {
                        closeConversation()
                        drawn { it.activeChannelId == null && it.section == state.section && it.searchQuery == state.searchQuery }
                    }
                })
            }
            add(ScreenControl.Field(SLACK_MESSAGE_FIELD_LABEL, multiline = true) { value ->
                updateComposer(value)
                drawn { it.activeChannelId == conversation.id && it.activeThreadTs == thread && it.composerText == value }
            })
        }
        return ScreenSurface("slack", if (thread != null) "slack-thread" else "slack-conversation", controls)
    }
    if (state.menuOpen) {
        return ScreenSurface("slack", "slack-menu", listOf(ScreenControl.Button(SLACK_REFRESH_LABEL) {
            setMenuOpen(false)
            refreshAll()
            drawn { !it.menuOpen && !it.loadingAccounts && it.activeChannelId == null && it.errorBanner == null }
        }))
    }
    return ScreenSurface("slack", "slack-channels", buildList {
        add(ScreenControl.Field(SLACK_SEARCH_LABEL) { value ->
            updateSearchQuery(value)
            runSearch()
            drawn { it.activeChannelId == null && it.searchQuery == value }
        })
        if (state.searchQuery.isNotEmpty()) {
            add(ScreenControl.Button("Clear search") {
                updateSearchQuery("")
                runSearch()
                drawn { it.activeChannelId == null && it.searchQuery.isEmpty() && !it.loadingConversations }
            })
        }
        add(ScreenControl.Button(SLACK_NEW_DM_LABEL) {
            setNewDmDialogOpen(true)
            drawn { it.newDmDialogOpen }
        })
        add(ScreenControl.Button(SLACK_MENU_LABEL) {
            setMenuOpen(true)
            drawn { it.menuOpen && it.activeChannelId == null }
        })
        for (section in SlackSection.entries.filterNot { it == state.section }) {
            add(ScreenControl.Button(section.label) {
                setSection(section)
                drawn { it.activeChannelId == null && it.section == section && !it.loadingConversations }
            })
        }
    })
}

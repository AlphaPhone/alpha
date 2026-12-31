package ai.alphacompute.nativeapp.slack

import ai.alphacompute.nativeapp.common.screen.CLEAR_SEARCH_LABEL
import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import ai.alphacompute.nativeapp.common.screen.SearchPillFrames
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

internal const val SLACK_SEARCH_LABEL = "Search Slack"
internal const val SLACK_NEW_DM_LABEL = "New message"
internal const val SLACK_BACK_LABEL = "Back to channels"
internal const val SLACK_BACK_CHANNEL_LABEL = "Back to channel"
internal const val SLACK_OPEN_THREAD_LABEL = "Open thread"
internal const val SLACK_MESSAGE_FIELD_LABEL = "Message"
internal const val SLACK_MENU_LABEL = "More Slack options"
internal const val SLACK_PERSON_LABEL = "Find a person"
internal const val SLACK_REFRESH_LABEL = "Refresh"

internal sealed interface SlackPanel {
    data object CHANNELS : SlackPanel
    data object MENU : SlackPanel
    data object DM : SlackPanel
    data class Conversation(val visit: Any) : SlackPanel
}

private const val THREAD_ANCHOR = "thread:"

internal val SlackMessage.threadAnchor: String get() = THREAD_ANCHOR + ts

private fun SlackScreenFrame.visibleThreadParent(): SlackMessage? {
    val anchor = visible.singleOrNull { it.startsWith(THREAD_ANCHOR) } ?: return null
    return state.messages.singleOrNull { it.threadAnchor == anchor }?.takeIf {
        it.ts.isNotBlank() && it.replyCount > 0 && (it.threadTs.isNullOrBlank() || it.threadTs == it.ts)
    }
}

internal class SlackMounts(private val changed: () -> Unit) {
    val controls = ScreenPlacements<SlackPanel>(SlackPanel.CHANNELS, changed)
    val frames = SlackScreenFrameCache()

    fun placeSearch(pill: MountedSearchPill, visible: Boolean) {
        frames.placeSearch(pill, visible)
        changed()
    }

    fun frame(state: SlackUiState?): SlackScreenFrame? {
        val panel = when {
            state?.newDmDialogOpen == true -> SlackPanel.DM
            state?.menuOpen == true -> SlackPanel.MENU
            state?.activeChannelId != null -> SlackPanel.Conversation(state.panelVisit)
            else -> SlackPanel.CHANNELS
        }
        return frames.frame(state, controls.visible(panel))
    }
}

class SlackScreenFrame internal constructor(
    internal val state: SlackUiState,
    internal val visible: Set<String>,
    internal val foreground: Any,
    internal val search: MountedSearchPill?,
)

internal class SlackScreenFrameCache {
    private val presented = MutableStateFlow<SlackScreenFrame?>(null)
    private val search = SearchPillFrames(SlackUiState::searchQuery)
    private var mount: MountedSearchPill? = null
    private var foreground: Any? = null

    fun foregroundChanged(active: Boolean) {
        if (active == (foreground != null)) return
        foreground = if (active) Any() else null
        search.foregroundChanged(active)
        presented.value = null
    }

    fun placeSearch(pill: MountedSearchPill, visible: Boolean) {
        search.placed(pill, visible)
        if (visible) mount = pill else if (mount === pill) mount = null
    }

    fun frame(state: SlackUiState?, controls: Set<String>): SlackScreenFrame? {
        val visit = foreground
        val channels = state != null && state.activeChannelId == null && !state.menuOpen && !state.newDmDialogOpen
        val pill = search.capture(state.takeIf { channels && controls.isNotEmpty() })
        val visible = if (pill == null) controls else buildSet {
            addAll(controls)
            add(SLACK_SEARCH_LABEL)
            if (pill.clearVisible) add(CLEAR_SEARCH_LABEL)
        }
        val mounted = if (pill == null) null else mount
        val next = if (state == null || visit == null || !state.canOfferScreen()) null else {
            presented.value?.takeIf {
                it.state === state && it.visible == visible && it.search === mounted
            } ?: SlackScreenFrame(state, visible, visit, mounted)
        }
        presented.value = next
        return next
    }

    suspend fun confirm(store: SlackStore, origin: SlackScreenFrame, expected: SlackUiState, label: String?): Boolean? {
        fun confirmed(state: SlackUiState, drawn: SlackScreenFrame?): Boolean? {
            if (state !== expected || foreground !== origin.foreground) return false
            if (label == SLACK_SEARCH_LABEL && mount !== origin.search) return false
            return true.takeIf { drawn != null && drawn.state === expected && (label == null || label in drawn.visible) }
        }
        val settled = combine(store.uiState, presented, ::confirmed).first { it != null }
        return true.takeIf { settled == true && confirmed(store.uiState.value, presented.value) == true }
    }
}

internal fun SlackUiState.canOfferScreen(): Boolean {
    if (!isConnected || checkingIdentity || workspaceSwitcherOpen || memberProfile != null) return false
    if (isOAuthInProgress || signOutConfirmOpen || signingOut || unreachable || draftBusy) return false
    if (messageActionTarget != null || editingMessage != null || pendingDeleteMessage != null ||
        mutatingMessageTs != null || uploadingFile || pendingUpload != null || sendingMessage || draftingReply
    ) return false
    if (hasSensitiveConversation()) return false
    if (activeConversation == null) return activeChannelId == null && openDrafts.isEmpty()
    return historyLoaded && !loadingMessages && (activeThreadTs == null || repliesLoaded)
}

internal fun SlackStore.slackScreenSurface(
    frame: SlackScreenFrame,
    frames: SlackScreenFrameCache,
): ScreenSurface? {
    val state = frame.state
    val account = state.activeAccount?.accountId ?: return null
    if (!state.canOfferScreen()) return null

    suspend fun drawn(
        label: String? = null,
        visit: Any = state.panelVisit,
        matches: (SlackUiState) -> Boolean,
    ): Boolean? {
        val expected = uiState.value
        if (expected.panelVisit !== visit || expected.activeAccount?.accountId != account ||
            !expected.canOfferScreen() || !matches(expected)
        ) return null
        return frames.confirm(this, frame, expected, label)
    }

    fun mounted(layer: String, controls: List<ScreenControl>): ScreenSurface? {
        val visible = controls.filter { it.label in frame.visible }
        return if (visible.isEmpty()) null else ScreenSurface("slack", layer, visible)
    }

    if (state.newDmDialogOpen) {
        return mounted("slack-new-dm", listOf(
            ScreenControl.Field(SLACK_PERSON_LABEL) { value ->
                searchPeopleForDm(value)
                drawn(SLACK_PERSON_LABEL) { it.newDmDialogOpen && it.newDmQuery == value }
            },
            ScreenControl.Button("Close") {
                setNewDmDialogOpen(false)
                drawn(SLACK_NEW_DM_LABEL, uiState.value.panelVisit) { !it.newDmDialogOpen && it.activeChannelId == null }
            },
        ))
    }
    val conversation = state.activeConversation
    if (conversation != null) {
        val thread = state.activeThreadTs
        val back = if (thread != null) SLACK_BACK_CHANNEL_LABEL else SLACK_BACK_LABEL
        val controls = buildList {
            if (state.composerText.isEmpty() && back in frame.visible) {
                add(ScreenControl.Button(back) {
                    if (thread != null) {
                        closeThread()
                        drawn(SLACK_BACK_LABEL) { it.activeChannelId == conversation.id && it.activeThreadTs == null && it.historyLoaded }
                    } else {
                        val visit = Any()
                        closeConversation(visit)
                        drawn(SLACK_MENU_LABEL, visit) { it.activeChannelId == null && it.section == state.section && it.searchQuery == state.searchQuery }
                    }
                })
            }
            if (thread == null && state.composerText.isEmpty() && SLACK_BACK_LABEL in frame.visible) {
                frame.visibleThreadParent()?.let { parent ->
                    add(ScreenControl.Button(SLACK_OPEN_THREAD_LABEL) {
                        val visit = Any()
                        openThread(parent.ts, visit, state)
                        drawn(SLACK_BACK_CHANNEL_LABEL, visit) {
                            it.activeChannelId == conversation.id && it.activeThreadTs == parent.ts &&
                                it.repliesLoaded && it.threadReplies.any { reply -> reply.ts != parent.ts } &&
                                it.composerText.isEmpty()
                        }
                    })
                }
            }
            if (SLACK_MESSAGE_FIELD_LABEL in frame.visible) {
                add(ScreenControl.Field(SLACK_MESSAGE_FIELD_LABEL, multiline = true) { value ->
                    updateComposer(value)
                    drawn(SLACK_MESSAGE_FIELD_LABEL) {
                        it.activeChannelId == conversation.id && it.activeThreadTs == thread && it.composerText == value
                    }
                })
            }
        }
        if (controls.isEmpty()) return null
        return ScreenSurface("slack", if (thread != null) "slack-thread" else "slack-conversation", controls)
    }
    if (state.menuOpen) {
        return mounted("slack-menu", listOf(ScreenControl.Button(SLACK_REFRESH_LABEL) {
            setMenuOpen(false)
            val visit = uiState.value.panelVisit
            refreshAll()
            drawn(SLACK_MENU_LABEL, visit) { !it.menuOpen && !it.loadingAccounts && it.activeChannelId == null && it.errorBanner == null }
        }))
    }
    suspend fun search(value: String): Boolean? {
        updateSearchQuery(value)
        val visit = uiState.value.panelVisit
        if (!runSearch()) return null
        return drawn(SLACK_SEARCH_LABEL, visit) {
            it.activeChannelId == null && !it.newDmDialogOpen && !it.menuOpen && it.searchQuery == value &&
                (value.isNotEmpty() || !it.loadingConversations)
        }
    }
    return mounted("slack-channels", buildList {
        add(ScreenControl.Field(SLACK_SEARCH_LABEL) { search(it) })
        if (state.searchQuery.isNotEmpty()) add(ScreenControl.Button(CLEAR_SEARCH_LABEL) { search("") })
        add(ScreenControl.Button(SLACK_NEW_DM_LABEL) {
            setNewDmDialogOpen(true)
            drawn(SLACK_PERSON_LABEL, uiState.value.panelVisit) { it.newDmDialogOpen }
        })
        add(ScreenControl.Button(SLACK_MENU_LABEL) {
            setMenuOpen(true)
            drawn(SLACK_REFRESH_LABEL, uiState.value.panelVisit) { it.menuOpen && it.activeChannelId == null }
        })
        // spec/app/slack/index.md, "Story: Search my Slack workspace"
        for (section in SlackSection.entries) {
            if (section == state.section) add(ScreenControl.SelectedOption(section.label))
            else add(ScreenControl.Button(section.label) {
                val visit = Any()
                setSection(section, visit)
                drawn(section.label, visit) { it.activeChannelId == null && it.section == section && !it.loadingConversations }
            })
        }
    })
}

package ai.alphacompute.nativeapp.slack

import ai.alphacompute.nativeapp.chatkit.OtpRedactionGuard
import ai.alphacompute.nativeapp.chatkit.ReplyDraftResult
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class SlackUiState(
    val accounts: List<SlackAccount> = emptyList(),
    val signInState: String = "unknown",
    val activeAccountId: String? = null,
    val unreachable: Boolean = false,
    val loadingAccounts: Boolean = false,
    val oauthPendingState: String? = null,
    val oauthAuthorizeUrlToOpen: String? = null,
    val section: SlackSection = SlackSection.ALL,
    val searchQuery: String = "",
    val conversations: List<SlackConversation> = emptyList(),
    val loadingConversations: Boolean = false,
    val searchMatches: List<SlackSearchMatch> = emptyList(),
    val activeChannelId: String? = null,
    val activeThreadTs: String? = null,
    val messages: List<SlackMessage> = emptyList(),
    val threadReplies: List<SlackMessage> = emptyList(),
    val loadingMessages: Boolean = false,
    val historyLoaded: Boolean = false,
    val repliesLoaded: Boolean = false,
    val menuOpen: Boolean = false,
    val composerText: String = "",
    val sendingMessage: Boolean = false,
    val draftingReply: Boolean = false,
    val directory: Map<String, SlackUser> = emptyMap(),
    val drafts: List<SlackDraft> = emptyList(),
    val draftBusy: Boolean = false,
    val newDmDialogOpen: Boolean = false,
    val newDmQuery: String = "",
    val newDmUsers: List<SlackUser> = emptyList(),
    val signOutConfirmOpen: Boolean = false,
    val channelsCollapsed: Boolean = false,
    val directMessagesCollapsed: Boolean = false,
    val workspaceSwitcherOpen: Boolean = false,
    val statusMessage: String? = null,
    val errorBanner: String? = null,
) {
    val activeAccount: SlackAccount?
        get() = activeAccountId?.let { id -> accounts.firstOrNull { it.accountId == id } }
            ?: accounts.firstOrNull()

    val isConnected: Boolean
        get() = activeAccount != null

    val isOAuthInProgress: Boolean
        get() = oauthPendingState != null

    val activeConversation: SlackConversation?
        get() = activeChannelId?.let { id -> conversations.firstOrNull { it.id == id } }

    val openDrafts: List<SlackDraft>
        get() = drafts.filter { it.isOpen }
}

class SlackStore(
    private val api: SlackApiClient,
) {
    private val _uiState = MutableStateFlow(SlackUiState())
    val uiState: StateFlow<SlackUiState> = _uiState.asStateFlow()

    suspend fun refreshAll() {
        _uiState.update { it.copy(loadingAccounts = true) }
        when (val res = api.listAccounts()) {
            is SlackApiResult.Ok -> {
                val accounts = res.value.accounts
                val nextAccountId = _uiState.value.activeAccountId
                    ?.takeIf { id -> accounts.any { it.accountId == id } }
                    ?: accounts.firstOrNull()?.accountId
                _uiState.update {
                    val workspace = if (nextAccountId == it.activeAccountId) it else SlackUiState()
                    workspace.copy(
                        accounts = accounts,
                        signInState = res.value.signInState,
                        activeAccountId = nextAccountId,
                        unreachable = false,
                        loadingAccounts = false,
                        errorBanner = null,
                    )
                }
                if (nextAccountId != null) {
                    refreshConversations()
                    refreshDrafts()
                    refreshDirectory(nextAccountId)
                    val ch = _uiState.value.activeChannelId
                    if (ch != null) {
                        loadChannelMessages(nextAccountId, ch, markRead = false)
                        val threadTs = _uiState.value.activeThreadTs
                        if (threadTs != null) {
                            loadThreadReplies(nextAccountId, ch, threadTs)
                        }
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            conversations = emptyList(),
                            activeChannelId = null,
                            activeThreadTs = null,
                            messages = emptyList(),
                            historyLoaded = false,
                            loadingMessages = false,
                            threadReplies = emptyList(),
                            repliesLoaded = false,
                            drafts = emptyList(),
                        )
                    }
                }
            }
            is SlackApiResult.Error -> _uiState.update {
                it.copy(loadingAccounts = false, errorBanner = res.message)
            }
            is SlackApiResult.Unreachable -> _uiState.update {
                it.copy(loadingAccounts = false, unreachable = true, errorBanner = res.message)
            }
        }
    }

    suspend fun startWorkspaceConnect(): String? {
        if (_uiState.value.isOAuthInProgress) return null
        _uiState.update { it.copy(errorBanner = null, statusMessage = null) }
        return when (val res = api.startOAuth("standalone")) {
            is SlackApiResult.Ok -> {
                val started = res.value
                if (!SlackOAuthValidator.isValidAuthorizeUrl(started.authorizeUrl)) {
                    _uiState.update { it.copy(errorBanner = "Invalid Slack OAuth authorization URL returned by agent.") }
                    return null
                }
                _uiState.update {
                    it.copy(
                        oauthPendingState = started.state,
                        oauthAuthorizeUrlToOpen = started.authorizeUrl,
                    )
                }
                started.authorizeUrl
            }
            is SlackApiResult.Error -> {
                _uiState.update { it.copy(errorBanner = res.message) }
                null
            }
            is SlackApiResult.Unreachable -> {
                _uiState.update { it.copy(unreachable = true, errorBanner = res.message) }
                null
            }
        }
    }

    fun consumeAuthorizeUrlEvent() {
        _uiState.update { it.copy(oauthAuthorizeUrlToOpen = null) }
    }

    fun cancelWorkspaceConnect() {
        _uiState.update {
            it.copy(
                oauthPendingState = null,
                oauthAuthorizeUrlToOpen = null,
                statusMessage = null,
            )
        }
    }

    suspend fun handleOAuthCallback(callback: ParsedSlackIntent.OAuthCallback): Boolean {
        val pendingState = _uiState.value.oauthPendingState
        if (pendingState == null || callback.state != pendingState) {
            return false
        }
        _uiState.update { it.copy(oauthPendingState = null, oauthAuthorizeUrlToOpen = null) }
        if (!callback.error.isNullOrBlank() || callback.code.isNullOrBlank()) {
            _uiState.update {
                it.copy(errorBanner = "Slack authorization was canceled or denied.")
            }
            return false
        }
        return when (val res = api.completeOAuth(callback.code, pendingState)) {
            is SlackApiResult.Ok -> {
                val connected = res.value
                _uiState.update {
                    it.copy(
                        activeAccountId = connected.accountId,
                        statusMessage = "Connected ${connected.teamName}.",
                        errorBanner = null,
                    )
                }
                refreshAll()
                true
            }
            is SlackApiResult.Error -> {
                _uiState.update { it.copy(errorBanner = res.message) }
                false
            }
            is SlackApiResult.Unreachable -> {
                _uiState.update { it.copy(unreachable = true, errorBanner = res.message) }
                false
            }
        }
    }

    suspend fun selectWorkspace(accountId: String) {
        if (_uiState.value.activeAccountId == accountId) {
            _uiState.update { it.copy(workspaceSwitcherOpen = false) }
            return
        }
        _uiState.update {
            it.copy(
                activeAccountId = accountId,
                activeChannelId = null,
                activeThreadTs = null,
                conversations = emptyList(),
                messages = emptyList(),
                historyLoaded = false,
                loadingMessages = false,
                threadReplies = emptyList(),
                repliesLoaded = false,
                searchMatches = emptyList(),
                composerText = "",
                workspaceSwitcherOpen = false,
                errorBanner = null,
            )
        }
        refreshConversations()
        refreshDirectory(accountId)
    }

    fun setMenuOpen(open: Boolean) {
        _uiState.update { it.copy(menuOpen = open) }
    }

    fun setWorkspaceSwitcherOpen(open: Boolean) {
        _uiState.update { it.copy(workspaceSwitcherOpen = open) }
    }

    fun toggleChannelsCollapsed() {
        _uiState.update { it.copy(channelsCollapsed = !it.channelsCollapsed) }
    }

    fun toggleDirectMessagesCollapsed() {
        _uiState.update { it.copy(directMessagesCollapsed = !it.directMessagesCollapsed) }
    }

    suspend fun setSection(section: SlackSection) {
        _uiState.update { it.copy(section = section, searchMatches = emptyList()) }
        refreshConversations()
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { state ->
            state.copy(
                searchQuery = query,
                searchMatches = if (query == state.searchQuery) state.searchMatches else emptyList(),
            )
        }
    }

    suspend fun runSearch() {
        val accountId = _uiState.value.activeAccount?.accountId ?: return
        val query = _uiState.value.searchQuery.trim()
        if (query.isEmpty()) {
            _uiState.update { it.copy(searchMatches = emptyList()) }
            refreshConversations()
            return
        }
        val section = _uiState.value.section
        val res = api.search(accountId, query)
        val current = _uiState.value
        if (current.activeAccount?.accountId != accountId || current.section != section || current.searchQuery.trim() != query) return
        when (res) {
            is SlackApiResult.Ok -> _uiState.update { it.copy(searchMatches = res.value, errorBanner = null) }
            is SlackApiResult.Error -> _uiState.update { it.copy(errorBanner = res.message) }
            is SlackApiResult.Unreachable -> _uiState.update { it.copy(unreachable = true, errorBanner = res.message) }
        }
    }

    suspend fun refreshConversations() {
        val state = _uiState.value
        val accountId = state.activeAccount?.accountId ?: return
        _uiState.update { it.copy(loadingConversations = true) }
        val res = api.listConversations(accountId, state.section, state.searchQuery)
        val current = _uiState.value
        if (current.activeAccount?.accountId != accountId || current.section != state.section) return
        if (state.searchQuery != current.searchQuery) {
            _uiState.update { it.copy(loadingConversations = false) }
            return
        }
        when (res) {
            is SlackApiResult.Ok -> {
                val sorted = sortConversations(res.value)
                _uiState.update {
                    it.copy(
                        conversations = sorted,
                        loadingConversations = false,
                        unreachable = false,
                        errorBanner = null,
                    )
                }
            }
            is SlackApiResult.Error -> _uiState.update { it.copy(loadingConversations = false, errorBanner = res.message) }
            is SlackApiResult.Unreachable -> _uiState.update { it.copy(loadingConversations = false, unreachable = true, errorBanner = res.message) }
        }
    }

    suspend fun openConversation(channelId: String, prefillDraft: String? = null) {
        val accountId = _uiState.value.activeAccount?.accountId ?: return
        _uiState.update {
            it.copy(
                activeChannelId = channelId,
                activeThreadTs = null,
                messages = emptyList(),
                historyLoaded = false,
                loadingMessages = false,
                threadReplies = emptyList(),
                repliesLoaded = false,
                composerText = prefillDraft?.trim() ?: "",
                statusMessage = null,
                errorBanner = null,
            )
        }
        api.setFront(accountId, channelId)
        loadChannelMessages(accountId, channelId, markRead = true)
    }

    suspend fun closeConversation() {
        _uiState.update {
            it.copy(
                activeChannelId = null,
                activeThreadTs = null,
                messages = emptyList(),
                historyLoaded = false,
                loadingMessages = false,
                threadReplies = emptyList(),
                repliesLoaded = false,
                composerText = "",
                statusMessage = null,
            )
        }
        api.setFront(null, null)
    }

    suspend fun openThread(threadTs: String) {
        val accountId = _uiState.value.activeAccount?.accountId ?: return
        val channelId = _uiState.value.activeChannelId ?: return
        _uiState.update {
            it.copy(
                activeThreadTs = threadTs,
                threadReplies = emptyList(),
                repliesLoaded = false,
                composerText = "",
                statusMessage = null,
            )
        }
        loadThreadReplies(accountId, channelId, threadTs)
    }

    fun closeThread() {
        _uiState.update {
            it.copy(
                activeThreadTs = null,
                threadReplies = emptyList(),
                repliesLoaded = false,
                composerText = "",
                statusMessage = null,
            )
        }
    }

    fun updateComposer(text: String) {
        _uiState.update { it.copy(composerText = text, errorBanner = null) }
    }

    suspend fun sendMessage(userInitiatedTap: Boolean = true): Boolean {
        if (!userInitiatedTap) return false
        val state = _uiState.value
        val accountId = state.activeAccount?.accountId ?: return false
        val channelId = state.activeChannelId ?: return false
        val text = state.composerText.trim()
        if (text.isEmpty() || state.sendingMessage) return false
        val threadTs = state.activeThreadTs
        _uiState.update { it.copy(sendingMessage = true, errorBanner = null) }
        return when (val res = api.sendMessage(accountId, channelId, text, threadTs)) {
            is SlackApiResult.Ok -> {
                _uiState.update { it.copy(composerText = "", sendingMessage = false, errorBanner = null) }
                if (threadTs != null) {
                    loadThreadReplies(accountId, channelId, threadTs)
                }
                loadChannelMessages(accountId, channelId, markRead = false)
                true
            }
            is SlackApiResult.Error -> {
                _uiState.update { it.copy(sendingMessage = false, errorBanner = res.message) }
                false
            }
            is SlackApiResult.Unreachable -> {
                _uiState.update { it.copy(sendingMessage = false, unreachable = true, errorBanner = res.message) }
                false
            }
        }
    }

    suspend fun generateAiDraftReply(): Boolean {
        val state = _uiState.value
        val conv = state.activeConversation ?: return false
        if (state.draftingReply) return false
        val activeMessages = if (state.activeThreadTs != null) state.threadReplies else state.messages
        if (isSensitiveThread(conv.id, activeMessages)) {
            _uiState.update { it.copy(statusMessage = "AI reply draft is withheld on verification threads.") }
            return false
        }
        _uiState.update { it.copy(draftingReply = true, errorBanner = null, statusMessage = null) }
        return when (val res = api.requestReplyDraft(conv, activeMessages, state.directory)) {
            is ReplyDraftResult.Drafted -> {
                _uiState.update { current ->
                    if (current.activeChannelId == conv.id) {
                        current.copy(
                            composerText = res.draft,
                            draftingReply = false,
                            statusMessage = "AI draft ready. Review before sending.",
                        )
                    } else {
                        current.copy(draftingReply = false)
                    }
                }
                true
            }
            ReplyDraftResult.Empty -> {
                _uiState.update { it.copy(draftingReply = false, statusMessage = "No reply suggestion available.") }
                false
            }
            is ReplyDraftResult.Failed -> {
                _uiState.update { it.copy(draftingReply = false, errorBanner = res.reason) }
                false
            }
        }
    }

    suspend fun toggleMuteActiveConversation() {
        val accountId = _uiState.value.activeAccount?.accountId ?: return
        val conv = _uiState.value.activeConversation ?: return
        val nextMuted = !conv.muted
        when (val res = api.setMuted(accountId, conv.id, nextMuted)) {
            is SlackApiResult.Ok -> {
                _uiState.update { state ->
                    state.copy(
                        conversations = state.conversations.map {
                            if (it.id == conv.id) it.copy(muted = nextMuted) else it
                        },
                    )
                }
            }
            is SlackApiResult.Error -> _uiState.update { it.copy(errorBanner = res.message) }
            is SlackApiResult.Unreachable -> _uiState.update { it.copy(unreachable = true, errorBanner = res.message) }
        }
    }

    suspend fun toggleReaction(ts: String, reactionName: String, currentlyMine: Boolean) {
        val accountId = _uiState.value.activeAccount?.accountId ?: return
        val channelId = _uiState.value.activeChannelId ?: return
        when (val res = api.toggleReaction(accountId, channelId, ts, reactionName, add = !currentlyMine)) {
            is SlackApiResult.Ok -> {
                loadChannelMessages(accountId, channelId, markRead = false)
                val threadTs = _uiState.value.activeThreadTs
                if (threadTs != null) {
                    loadThreadReplies(accountId, channelId, threadTs)
                }
            }
            is SlackApiResult.Error -> _uiState.update { it.copy(errorBanner = res.message) }
            is SlackApiResult.Unreachable -> _uiState.update { it.copy(unreachable = true, errorBanner = res.message) }
        }
    }

    fun setNewDmDialogOpen(open: Boolean) {
        _uiState.update {
            it.copy(
                newDmDialogOpen = open,
                newDmQuery = if (open) it.newDmQuery else "",
                newDmUsers = if (open) it.newDmUsers else emptyList(),
            )
        }
    }

    suspend fun searchPeopleForDm(query: String) {
        _uiState.update { it.copy(newDmQuery = query, newDmUsers = emptyList()) }
        val accountId = _uiState.value.activeAccount?.accountId ?: return
        when (val res = api.findUsers(accountId, query)) {
            is SlackApiResult.Ok -> _uiState.update {
                if (it.newDmDialogOpen && it.newDmQuery == query && it.activeAccount?.accountId == accountId) {
                    it.copy(newDmUsers = res.value)
                } else it
            }
            else -> {}
        }
    }

    suspend fun openDirectWithUser(userId: String) {
        val accountId = _uiState.value.activeAccount?.accountId ?: return
        when (val res = api.openDirect(accountId, userId)) {
            is SlackApiResult.Ok -> {
                _uiState.update { it.copy(newDmDialogOpen = false, newDmQuery = "", newDmUsers = emptyList()) }
                refreshConversations()
                openConversation(res.value)
            }
            is SlackApiResult.Error -> _uiState.update { it.copy(errorBanner = res.message) }
            is SlackApiResult.Unreachable -> _uiState.update { it.copy(unreachable = true, errorBanner = res.message) }
        }
    }

    suspend fun approveDraft(draft: SlackDraft): Boolean {
        _uiState.update { it.copy(draftBusy = true) }
        return when (val res = api.approveDraft(draft.id, draft.revision)) {
            is SlackApiResult.Ok -> {
                _uiState.update { it.copy(draftBusy = false) }
                refreshDrafts()
                refreshConversations()
                true
            }
            is SlackApiResult.Error -> {
                _uiState.update { it.copy(draftBusy = false, errorBanner = res.message) }
                false
            }
            is SlackApiResult.Unreachable -> {
                _uiState.update { it.copy(draftBusy = false, unreachable = true, errorBanner = res.message) }
                false
            }
        }
    }

    suspend fun declineDraft(draft: SlackDraft): Boolean {
        _uiState.update { it.copy(draftBusy = true) }
        return when (val res = api.declineDraft(draft.id)) {
            is SlackApiResult.Ok -> {
                _uiState.update { it.copy(draftBusy = false) }
                refreshDrafts()
                true
            }
            is SlackApiResult.Error -> {
                _uiState.update { it.copy(draftBusy = false, errorBanner = res.message) }
                false
            }
            is SlackApiResult.Unreachable -> {
                _uiState.update { it.copy(draftBusy = false, unreachable = true, errorBanner = res.message) }
                false
            }
        }
    }

    fun setSignOutConfirmOpen(open: Boolean) {
        _uiState.update { it.copy(signOutConfirmOpen = open) }
    }

    suspend fun signOutActiveWorkspace(): Boolean {
        val accountId = _uiState.value.activeAccount?.accountId ?: return false
        _uiState.update { it.copy(signOutConfirmOpen = false) }
        return when (val res = api.signOut(accountId)) {
            is SlackApiResult.Ok -> {
                refreshAll()
                true
            }
            is SlackApiResult.Error -> {
                _uiState.update { it.copy(errorBanner = res.message) }
                false
            }
            is SlackApiResult.Unreachable -> {
                _uiState.update { it.copy(unreachable = true, errorBanner = res.message) }
                false
            }
        }
    }

    suspend fun handleDeepLink(link: ParsedSlackIntent.DeepLink) {
        if (!link.teamId.isNullOrBlank()) {
            val matching = _uiState.value.accounts.firstOrNull {
                it.teamId == link.teamId || it.accountId == link.teamId
            }
            if (matching != null) selectWorkspace(matching.accountId)
        }
        when {
            !link.channelId.isNullOrBlank() -> openConversation(link.channelId)
            !link.userId.isNullOrBlank() -> openDirectWithUser(link.userId)
        }
    }

    fun dismissBanner() {
        _uiState.update { it.copy(errorBanner = null, statusMessage = null) }
    }

    private suspend fun refreshDrafts() {
        when (val res = api.listDrafts()) {
            is SlackApiResult.Ok -> _uiState.update { it.copy(drafts = res.value) }
            else -> {}
        }
    }

    private suspend fun refreshDirectory(accountId: String) {
        when (val res = api.findUsers(accountId, "")) {
            is SlackApiResult.Ok -> {
                _uiState.update { state ->
                    state.copy(directory = state.directory + res.value.associateBy { it.id })
                }
            }
            else -> {}
        }
    }

    private suspend fun loadChannelMessages(accountId: String, channelId: String, markRead: Boolean) {
        fun current() = _uiState.value.let { it.activeAccount?.accountId == accountId && it.activeChannelId == channelId }
        if (!current()) return
        _uiState.update { it.copy(loadingMessages = true) }
        val res = api.getHistory(accountId, channelId)
        if (!current()) return
        when (res) {
            is SlackApiResult.Ok -> {
                val msgs = res.value
                _uiState.update { it.copy(messages = msgs, loadingMessages = false, historyLoaded = true, errorBanner = null) }
                val newestTs = msgs.lastOrNull()?.ts
                if (markRead && !newestTs.isNullOrBlank()) {
                    api.markRead(accountId, channelId, newestTs)
                    _uiState.update { state ->
                        state.copy(
                            conversations = state.conversations.map {
                                if (it.id == channelId) it.copy(unread = 0, mentions = 0) else it
                            },
                        )
                    }
                }
            }
            is SlackApiResult.Error -> _uiState.update { it.copy(loadingMessages = false, errorBanner = res.message) }
            is SlackApiResult.Unreachable -> _uiState.update { it.copy(loadingMessages = false, unreachable = true, errorBanner = res.message) }
        }
    }

    private suspend fun loadThreadReplies(accountId: String, channelId: String, threadTs: String) {
        val res = api.getReplies(accountId, channelId, threadTs)
        val current = _uiState.value
        if (current.activeAccount?.accountId != accountId || current.activeChannelId != channelId || current.activeThreadTs != threadTs) return
        when (res) {
            is SlackApiResult.Ok -> _uiState.update { it.copy(threadReplies = res.value, repliesLoaded = true) }
            is SlackApiResult.Error -> _uiState.update { it.copy(errorBanner = res.message) }
            is SlackApiResult.Unreachable -> _uiState.update { it.copy(unreachable = true, errorBanner = res.message) }
        }
    }

    companion object {
        fun sortConversations(conversations: List<SlackConversation>): List<SlackConversation> =
            conversations.sortedWith(
                compareByDescending<SlackConversation> { it.mentions > 0 }
                    .thenByDescending { it.unread > 0 }
                    .thenByDescending { it.latestTs.toDoubleOrNull() ?: 0.0 }
                    .thenBy { it.displayTitle.lowercase(Locale.ROOT) },
            )

        fun isSensitiveThread(channelId: String, messages: List<SlackMessage>): Boolean =
            OtpRedactionGuard.looksLikeSensitiveThread(
                chatId = channelId,
                recentBodies = messages.filterNot { it.own }.map { it.text },
            )
    }
}

object SlackContextBuilder {
    fun fromState(state: SlackUiState): ForegroundContextSnapshot {
        val account = state.activeAccount
        if (account == null || state.isOAuthInProgress) {
            return ForegroundContextSnapshot(
                view = "slack",
                route = "/slack/auth",
                screen = "auth",
                summary = "Slack workspace sign-in",
                sensitive = true,
            )
        }
        val conv = state.activeConversation
        if (conv != null) {
            val activeMsgs = if (state.activeThreadTs != null) state.threadReplies else state.messages
            val sensitive = SlackStore.isSensitiveThread(conv.id, activeMsgs)
            return ForegroundContextSnapshot(
                view = "slack",
                route = if (sensitive) "/slack/channel/redacted" else "/slack/channel/${conv.id}",
                screen = if (state.activeThreadTs != null) "thread" else "conversation",
                focusedEntityId = if (sensitive) null else conv.id,
                summary = if (sensitive) "Slack verification thread (redacted)" else "${account.teamName} ${conv.displayTitle}",
                sensitive = sensitive,
                metadata = mapOf(
                    "workspace" to account.teamName,
                    "kind" to conv.kind,
                    "messageCount" to activeMsgs.size.toString(),
                    "redacted" to sensitive.toString(),
                ),
            )
        }
        val unread = state.conversations.sumOf { it.unread }
        return ForegroundContextSnapshot(
            view = "slack",
            route = "/slack",
            screen = "channels",
            summary = "${account.teamName}: ${state.conversations.size} conversations, $unread unread",
            sensitive = false,
            metadata = mapOf(
                "workspace" to account.teamName,
                "conversationCount" to state.conversations.size.toString(),
                "unreadCount" to unread.toString(),
            ),
        )
    }
}

object SlackAgentOpenHandler {
    suspend fun apply(store: SlackStore, verified: VerifiedAgentOpen): Boolean {
        val target = verified.parseTarget()
        if (target == null || !AlphaAgentOpenRouter.hostMatchesView(target.host, "slack")) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        val firstLower = target.firstSegment()?.lowercase(Locale.ROOT)
        val channelId = when {
            firstLower == "channel" || firstLower == "conversations" -> target.secondSegment()
            else -> target.queryOrPayload("channel", "channelId", "id")
        }
        val draft = target.queryOrPayload("draft", "text", "body")
        if (!channelId.isNullOrBlank()) {
            if (!store.uiState.value.isConnected) {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                return false
            }
            store.openConversation(channelId, prefillDraft = draft)
            val threadTs = target.queryOrPayload("thread", "threadTs")
            if (!threadTs.isNullOrBlank()) {
                store.openThread(threadTs)
            }
            verified.reply(true, """{"view":"slack","channel":"${BinderJsonCodec.escape(channelId)}"}""", null)
            return true
        }
        val search = target.queryOrPayload("search", "q", "query")
        if (!search.isNullOrBlank()) {
            if (!store.uiState.value.isConnected) {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                return false
            }
            store.closeConversation()
            store.updateSearchQuery(search)
            store.runSearch()
        } else if (store.uiState.value.isConnected && (firstLower == "list" || firstLower == "inbox")) {
            store.closeConversation()
        }
        verified.reply(true, """{"view":"slack"}""", null)
        return true
    }
}

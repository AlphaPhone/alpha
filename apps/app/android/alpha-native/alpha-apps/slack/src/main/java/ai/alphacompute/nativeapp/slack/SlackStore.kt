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

data class SlackPendingOAuthSession(
    val state: String,
    val expiresAtMs: Long,
)

interface SlackOAuthStateStore {
    fun load(): SlackPendingOAuthSession?
    fun save(session: SlackPendingOAuthSession)
    fun clear()
}

class InMemorySlackOAuthStateStore(
    private var session: SlackPendingOAuthSession? = null,
) : SlackOAuthStateStore {
    override fun load(): SlackPendingOAuthSession? = session
    override fun save(session: SlackPendingOAuthSession) {
        this.session = session
    }
    override fun clear() {
        this.session = null
    }
}

data class SlackUiState(
    val accounts: List<SlackAccount> = emptyList(),
    val signInState: String = "unknown",
    val activeAccountId: String? = null,
    val unreachable: Boolean = false,
    val loadingAccounts: Boolean = false,
    val startingOAuth: Boolean = false,
    val completingOAuth: Boolean = false,
    val oauthPendingState: String? = null,
    val oauthExpiresAtMs: Long = 0L,
    val oauthAuthorizeUrlToOpen: String? = null,
    val section: SlackSection = SlackSection.ALL,
    val searchQuery: String = "",
    val conversations: List<SlackConversation> = emptyList(),
    val loadingConversations: Boolean = false,
    val searchMatches: List<SlackSearchMatch> = emptyList(),
    val activeChannelId: String? = null,
    val openedFromConversation: SlackConversation? = null,
    val activeThreadTs: String? = null,
    val messages: List<SlackMessage> = emptyList(),
    val threadReplies: List<SlackMessage> = emptyList(),
    val loadingMessages: Boolean = false,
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
        get() = if (activeAccountId == null) accounts.firstOrNull() else accounts.firstOrNull { it.accountId == activeAccountId }

    val isConnected: Boolean
        get() = activeAccount != null

    val isOAuthInProgress: Boolean
        get() = startingOAuth || completingOAuth || oauthPendingState != null

    val activeConversation: SlackConversation?
        get() = activeChannelId?.let { id ->
            conversations.firstOrNull { it.id == id }
                ?: openedFromConversation?.takeIf { it.id == id }
        }

    val openDrafts: List<SlackDraft>
        get() = drafts.filter { it.isOpen }
}

class SlackStore(
    private val api: SlackApiClient,
    private val oauthStateStore: SlackOAuthStateStore = InMemorySlackOAuthStateStore(),
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private val _uiState = MutableStateFlow(initialStateFromPersistedOAuth())
    val uiState: StateFlow<SlackUiState> = _uiState.asStateFlow()
    private var accountRevision = 0L
    private var statusRequest = 0L
    private var listRequest = 0L
    private var historyRequest = 0L
    private var composerRevision = 0L
    private var replyRequest = 0L
    private var chatVisit = 0L

    private fun initialStateFromPersistedOAuth(): SlackUiState {
        val persisted = oauthStateStore.load() ?: return SlackUiState()
        if (persisted.expiresAtMs > 0L && nowMs() >= persisted.expiresAtMs) {
            oauthStateStore.clear()
            return SlackUiState()
        }
        return SlackUiState(
            oauthPendingState = persisted.state,
            oauthExpiresAtMs = persisted.expiresAtMs,
        )
    }

    private fun switchWorkspace(accountId: String?) {
        if (_uiState.value.activeAccountId == accountId) return
        accountRevision++
        chatVisit++
        _uiState.update {
            it.copy(
                activeAccountId = accountId,
                activeChannelId = null,
                openedFromConversation = null,
                activeThreadTs = null,
                conversations = emptyList(),
                messages = emptyList(),
                threadReplies = emptyList(),
                searchQuery = "",
                searchMatches = emptyList(),
                directory = emptyMap(),
                drafts = emptyList(),
                draftBusy = false,
                newDmDialogOpen = false,
                newDmQuery = "",
                newDmUsers = emptyList(),
                signOutConfirmOpen = false,
                composerText = "",
                loadingMessages = false,
                loadingConversations = false,
                sendingMessage = false,
                draftingReply = false,
                workspaceSwitcherOpen = false,
                statusMessage = null,
                errorBanner = null,
            )
        }
    }

    suspend fun refreshAll(isBackgroundPoll: Boolean = false) {
        val expiredOAuthMessage = expirePendingOAuthIfNeeded()
        if (!isBackgroundPoll) {
            _uiState.update { it.copy(loadingAccounts = true) }
        }
        val request = ++statusRequest
        val res = api.listAccounts()
        if (request != statusRequest) return
        when (res) {
            is SlackApiResult.Ok -> {
                val accounts = res.value.accounts
                val nextAccountId = _uiState.value.activeAccountId
                    ?.takeIf { id -> accounts.any { it.accountId == id } }
                    ?: accounts.firstOrNull()?.accountId
                switchWorkspace(nextAccountId)
                _uiState.update { current ->
                    val nextError = when {
                        expiredOAuthMessage != null -> expiredOAuthMessage
                        isBackgroundPoll && !current.unreachable -> current.errorBanner
                        else -> null
                    }
                    current.copy(
                        accounts = accounts,
                        signInState = res.value.signInState,
                        unreachable = false,
                        loadingAccounts = false,
                        errorBanner = nextError,
                    )
                }
                if (nextAccountId != null) {
                    val account = accountRevision
                    refreshConversations(isBackgroundPoll = isBackgroundPoll)
                    if (account != accountRevision) return
                    refreshDrafts()
                    refreshDirectory(nextAccountId)
                    if (account != accountRevision) return
                    val ch = _uiState.value.activeChannelId
                    if (ch != null) {
                        loadChannelMessages(nextAccountId, ch, markRead = false, isBackgroundPoll = isBackgroundPoll)
                        val threadTs = _uiState.value.activeThreadTs
                        if (threadTs != null) {
                            loadThreadReplies(nextAccountId, ch, threadTs)
                        }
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
        expirePendingOAuthIfNeeded()
        if (_uiState.value.isOAuthInProgress) return null
        _uiState.update { it.copy(startingOAuth = true, errorBanner = null, statusMessage = null) }
        return when (val res = api.startOAuth("standalone")) {
            is SlackApiResult.Ok -> {
                val started = res.value
                if (!SlackOAuthValidator.isValidAuthorizeUrl(started.authorizeUrl)) {
                    _uiState.update {
                        it.copy(
                            startingOAuth = false,
                            errorBanner = "Invalid Slack OAuth authorization URL returned by agent.",
                        )
                    }
                    return null
                }
                val deadlineMs = resolveOAuthDeadlineMs(started.expiresAt, nowMs())
                oauthStateStore.save(SlackPendingOAuthSession(started.state, deadlineMs))
                _uiState.update {
                    it.copy(
                        startingOAuth = false,
                        oauthPendingState = started.state,
                        oauthExpiresAtMs = deadlineMs,
                        oauthAuthorizeUrlToOpen = started.authorizeUrl,
                    )
                }
                started.authorizeUrl
            }
            is SlackApiResult.Error -> {
                _uiState.update { it.copy(startingOAuth = false, errorBanner = res.message) }
                null
            }
            is SlackApiResult.Unreachable -> {
                _uiState.update { it.copy(startingOAuth = false, unreachable = true, errorBanner = res.message) }
                null
            }
        }
    }

    fun consumeAuthorizeUrlEvent() {
        _uiState.update { it.copy(oauthAuthorizeUrlToOpen = null) }
    }

    fun cancelWorkspaceConnect() {
        oauthStateStore.clear()
        _uiState.update {
            it.copy(
                startingOAuth = false,
                completingOAuth = false,
                oauthPendingState = null,
                oauthExpiresAtMs = 0L,
                oauthAuthorizeUrlToOpen = null,
                statusMessage = null,
            )
        }
    }

    fun failWorkspaceConnect(message: String) {
        oauthStateStore.clear()
        _uiState.update {
            it.copy(
                startingOAuth = false,
                completingOAuth = false,
                oauthPendingState = null,
                oauthExpiresAtMs = 0L,
                oauthAuthorizeUrlToOpen = null,
                statusMessage = null,
                errorBanner = message,
            )
        }
    }

    suspend fun handleOAuthCallback(callback: ParsedSlackIntent.OAuthCallback): Boolean {
        val persisted = oauthStateStore.load()
        val pendingState = _uiState.value.oauthPendingState ?: persisted?.state
        val expiresAtMs = _uiState.value.oauthExpiresAtMs.takeIf { it > 0L } ?: persisted?.expiresAtMs ?: 0L
        if (pendingState == null || callback.state != pendingState) {
            return false
        }
        oauthStateStore.clear()
        if (expiresAtMs > 0L && nowMs() >= expiresAtMs) {
            _uiState.update {
                it.copy(
                    startingOAuth = false,
                    completingOAuth = false,
                    oauthPendingState = null,
                    oauthExpiresAtMs = 0L,
                    oauthAuthorizeUrlToOpen = null,
                    errorBanner = OAUTH_EXPIRED_MESSAGE,
                )
            }
            return false
        }
        _uiState.update {
            it.copy(
                startingOAuth = false,
                oauthPendingState = null,
                oauthExpiresAtMs = 0L,
                oauthAuthorizeUrlToOpen = null,
            )
        }
        if (!callback.error.isNullOrBlank() || callback.code.isNullOrBlank()) {
            _uiState.update {
                it.copy(
                    completingOAuth = false,
                    errorBanner = "Slack authorization was canceled or denied.",
                )
            }
            return false
        }
        _uiState.update { it.copy(completingOAuth = true, errorBanner = null, statusMessage = null) }
        return when (val res = api.completeOAuth(callback.code, pendingState)) {
            is SlackApiResult.Ok -> {
                val connected = res.value
                switchWorkspace(connected.accountId)
                _uiState.update {
                    it.copy(
                        completingOAuth = false,
                        statusMessage = "Connected ${connected.teamName}.",
                        errorBanner = null,
                    )
                }
                refreshAll()
                true
            }
            is SlackApiResult.Error -> {
                _uiState.update { it.copy(completingOAuth = false, errorBanner = res.message) }
                false
            }
            is SlackApiResult.Unreachable -> {
                _uiState.update { it.copy(completingOAuth = false, unreachable = true, errorBanner = res.message) }
                false
            }
        }
    }

    private fun expirePendingOAuthIfNeeded(): String? {
        val state = _uiState.value
        val pending = state.oauthPendingState ?: return null
        val expiresAt = state.oauthExpiresAtMs
        if (pending.isNotBlank() && expiresAt > 0L && nowMs() >= expiresAt) {
            oauthStateStore.clear()
            _uiState.update {
                it.copy(
                    startingOAuth = false,
                    oauthPendingState = null,
                    oauthExpiresAtMs = 0L,
                    oauthAuthorizeUrlToOpen = null,
                    errorBanner = OAUTH_EXPIRED_MESSAGE,
                )
            }
            return OAUTH_EXPIRED_MESSAGE
        }
        return null
    }

    suspend fun selectWorkspace(accountId: String) {
        if (_uiState.value.activeAccountId == accountId) {
            _uiState.update { it.copy(workspaceSwitcherOpen = false) }
            return
        }
        if (_uiState.value.accounts.none { it.accountId == accountId }) return
        switchWorkspace(accountId)
        refreshDrafts()
        refreshConversations()
        refreshDirectory(accountId)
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
                searchMatches = if (query.isBlank()) emptyList() else state.searchMatches,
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
        val account = accountRevision
        val res = api.search(accountId, query)
        if (accountRevision != account) return
        when (res) {
            is SlackApiResult.Ok -> {
                if (_uiState.value.searchQuery.trim() != query) return
                _uiState.update { it.copy(searchMatches = res.value, errorBanner = null) }
            }
            is SlackApiResult.Error -> {
                if (_uiState.value.searchQuery.trim() == query) {
                    _uiState.update { it.copy(errorBanner = res.message) }
                }
            }
            is SlackApiResult.Unreachable -> {
                if (_uiState.value.searchQuery.trim() == query) {
                    _uiState.update { it.copy(unreachable = true, errorBanner = res.message) }
                }
            }
        }
    }

    suspend fun refreshConversations(isBackgroundPoll: Boolean = false) {
        val state = _uiState.value
        val accountId = state.activeAccount?.accountId ?: return
        if (!isBackgroundPoll) {
            _uiState.update { it.copy(loadingConversations = true) }
        }
        val request = ++listRequest
        val account = accountRevision
        val res = api.listConversations(accountId, state.section, state.searchQuery)
        if (request != listRequest || account != accountRevision) return
        when (res) {
            is SlackApiResult.Ok -> {
                val sorted = sortConversations(res.value)
                _uiState.update { current ->
                    current.copy(
                        conversations = sorted,
                        loadingConversations = false,
                        unreachable = false,
                        errorBanner = if (isBackgroundPoll && !current.unreachable) current.errorBanner else null,
                    )
                }
            }
            is SlackApiResult.Error -> _uiState.update { it.copy(loadingConversations = false, errorBanner = res.message) }
            is SlackApiResult.Unreachable -> _uiState.update { it.copy(loadingConversations = false, unreachable = true, errorBanner = res.message) }
        }
    }

    suspend fun openConversation(channelId: String, prefillDraft: String? = null) {
        val state = _uiState.value
        val accountId = state.activeAccount?.accountId ?: return
        val existing = state.conversations.firstOrNull { it.id == channelId }
            ?: state.searchMatches.firstOrNull { it.channel == channelId }?.let { match ->
                SlackConversation(
                    id = match.channel,
                    kind = if (match.channel.startsWith("D")) "direct" else "channel",
                    name = match.channelName,
                    title = match.channelName,
                )
            }
            ?: state.openedFromConversation?.takeIf { it.id == channelId }
            ?: SlackConversation(
                id = channelId,
                kind = if (channelId.startsWith("D")) "direct" else "channel",
                name = channelId,
                title = channelId,
            )
        val visit = ++chatVisit
        _uiState.update {
            it.copy(
                draftingReply = false,
                sendingMessage = false,
                loadingMessages = false,
                activeChannelId = channelId,
                openedFromConversation = existing,
                activeThreadTs = null,
                messages = emptyList(),
                threadReplies = emptyList(),
                composerText = prefillDraft?.trim() ?: "",
                statusMessage = null,
                errorBanner = null,
            )
        }
        api.setFront(accountId, channelId)
        if (chatVisit != visit) return
        loadChannelMessages(accountId, channelId, markRead = true)
    }

    suspend fun closeConversation() {
        chatVisit++
        _uiState.update {
            it.copy(
                draftingReply = false,
                sendingMessage = false,
                loadingMessages = false,
                activeChannelId = null,
                openedFromConversation = null,
                activeThreadTs = null,
                messages = emptyList(),
                threadReplies = emptyList(),
                composerText = "",
                statusMessage = null,
            )
        }
        api.setFront(null, null)
    }

    suspend fun openThread(threadTs: String) {
        val accountId = _uiState.value.activeAccount?.accountId ?: return
        val channelId = _uiState.value.activeChannelId ?: return
        chatVisit++
        _uiState.update {
            it.copy(
                draftingReply = false,
                sendingMessage = false,
                loadingMessages = false,
                activeThreadTs = threadTs,
                threadReplies = emptyList(),
                composerText = "",
                statusMessage = null,
            )
        }
        loadThreadReplies(accountId, channelId, threadTs)
    }

    fun closeThread() {
        chatVisit++
        _uiState.update {
            it.copy(
                draftingReply = false,
                sendingMessage = false,
                loadingMessages = false,
                activeThreadTs = null,
                threadReplies = emptyList(),
                composerText = "",
                statusMessage = null,
            )
        }
    }

    fun updateComposer(text: String) {
        composerRevision++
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
        val visit = chatVisit
        val revision = ++composerRevision
        _uiState.update { it.copy(sendingMessage = true, errorBanner = null) }
        val res = api.sendMessage(accountId, channelId, text, threadTs)
        if (chatVisit != visit) return res is SlackApiResult.Ok
        return when (res) {
            is SlackApiResult.Ok -> {
                _uiState.update {
                    it.copy(
                        composerText = if (revision == composerRevision) "" else it.composerText,
                        sendingMessage = false,
                        errorBanner = null,
                    )
                }
                if (threadTs != null) {
                    loadThreadReplies(accountId, channelId, threadTs)
                }
                if (chatVisit != visit) return true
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
        if (state.draftingReply || state.sendingMessage) return false
        val activeMessages = if (state.activeThreadTs != null) state.threadReplies else state.messages
        if (isSensitiveThread(conv.id, activeMessages)) {
            _uiState.update { it.copy(statusMessage = "AI reply draft is withheld on verification threads.") }
            return false
        }
        _uiState.update { it.copy(draftingReply = true, errorBanner = null, statusMessage = null) }
        val visit = chatVisit
        val revision = composerRevision
        val res = api.requestReplyDraft(conv, activeMessages, state.directory)
        if (visit != chatVisit) return false
        if (revision != composerRevision) {
            _uiState.update { it.copy(draftingReply = false) }
            return false
        }
        return when (res) {
            is ReplyDraftResult.Drafted -> {
                composerRevision++
                _uiState.update {
                    it.copy(
                        composerText = res.draft,
                        draftingReply = false,
                        statusMessage = "AI draft ready. Review before sending.",
                    )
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
                        openedFromConversation = state.openedFromConversation?.let {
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
        _uiState.update { it.copy(newDmQuery = query) }
        val accountId = _uiState.value.activeAccount?.accountId ?: return
        val account = accountRevision
        val res = api.findUsers(accountId, query)
        if (account != accountRevision || query != _uiState.value.newDmQuery) return
        when (res) {
            is SlackApiResult.Ok -> _uiState.update { it.copy(newDmUsers = res.value) }
            else -> {}
        }
    }

    suspend fun openDirectWithUser(userId: String) {
        val state = _uiState.value
        val accountId = state.activeAccount?.accountId ?: return
        val person = state.newDmUsers.firstOrNull { it.id == userId } ?: state.directory[userId]
        val visit = chatVisit
        val res = api.openDirect(accountId, userId)
        if (visit != chatVisit) return
        when (res) {
            is SlackApiResult.Ok -> {
                val channelId = res.value
                val fallbackDm = SlackConversation(
                    id = channelId,
                    kind = "direct",
                    name = person?.name?.ifBlank { channelId } ?: channelId,
                    title = person?.displayName?.ifBlank { channelId } ?: channelId,
                )
                _uiState.update {
                    it.copy(
                        newDmDialogOpen = false,
                        newDmQuery = "",
                        newDmUsers = emptyList(),
                        openedFromConversation = fallbackDm,
                    )
                }
                refreshConversations()
                if (visit == chatVisit) openConversation(channelId)
            }
            is SlackApiResult.Error -> _uiState.update { it.copy(errorBanner = res.message) }
            is SlackApiResult.Unreachable -> _uiState.update { it.copy(unreachable = true, errorBanner = res.message) }
        }
    }

    suspend fun approveDraft(draft: SlackDraft): Boolean {
        val state = _uiState.value
        if (state.draftBusy || draft !in state.openDrafts || draft.accountId != state.activeAccountId) return false
        val account = accountRevision
        _uiState.update { it.copy(draftBusy = true) }
        val res = api.approveDraft(draft.id, draft.revision)
        if (account != accountRevision) return res is SlackApiResult.Ok
        return when (res) {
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
        val state = _uiState.value
        if (state.draftBusy || draft !in state.openDrafts || draft.accountId != state.activeAccountId) return false
        val account = accountRevision
        _uiState.update { it.copy(draftBusy = true) }
        val res = api.declineDraft(draft.id)
        if (account != accountRevision) return res is SlackApiResult.Ok
        return when (res) {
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
                if (_uiState.value.activeAccountId == accountId) switchWorkspace(null)
                _uiState.update { it.copy(accounts = it.accounts.filterNot { row -> row.accountId == accountId }) }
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
        val account = accountRevision
        val res = api.listDrafts()
        if (account != accountRevision) return
        when (res) {
            is SlackApiResult.Ok -> _uiState.update { state ->
                state.copy(drafts = res.value.filter { it.accountId == state.activeAccountId })
            }
            else -> {}
        }
    }

    private suspend fun refreshDirectory(accountId: String) {
        if (_uiState.value.activeAccountId != accountId) return
        val account = accountRevision
        val res = api.findUsers(accountId, "")
        if (account != accountRevision) return
        when (res) {
            is SlackApiResult.Ok -> {
                _uiState.update { state ->
                    state.copy(directory = state.directory + res.value.associateBy { it.id })
                }
            }
            else -> {}
        }
    }

    private suspend fun loadChannelMessages(
        accountId: String,
        channelId: String,
        markRead: Boolean,
        isBackgroundPoll: Boolean = false,
    ) {
        if (accountId != _uiState.value.activeAccountId || channelId != _uiState.value.activeChannelId) return
        val visit = chatVisit
        val request = ++historyRequest
        if (!isBackgroundPoll) {
            _uiState.update { it.copy(loadingMessages = true) }
        }
        val res = api.getHistory(accountId, channelId)
        if (visit != chatVisit || request != historyRequest) return
        when (res) {
            is SlackApiResult.Ok -> {
                val msgs = res.value
                _uiState.update { current ->
                    current.copy(
                        messages = msgs,
                        loadingMessages = false,
                        errorBanner = if (isBackgroundPoll && !current.unreachable) current.errorBanner else null,
                    )
                }
                val newestTs = msgs.lastOrNull()?.ts
                if (markRead && !newestTs.isNullOrBlank()) {
                    api.markRead(accountId, channelId, newestTs)
                    if (visit != chatVisit || request != historyRequest) return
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
        if (_uiState.value.activeAccountId != accountId || _uiState.value.activeChannelId != channelId ||
            _uiState.value.activeThreadTs != threadTs
        ) return
        val visit = chatVisit
        val request = ++replyRequest
        val res = api.getReplies(accountId, channelId, threadTs)
        if (visit != chatVisit || request != replyRequest) return
        when (res) {
            is SlackApiResult.Ok -> _uiState.update { it.copy(threadReplies = res.value) }
            is SlackApiResult.Error -> _uiState.update { it.copy(errorBanner = res.message) }
            is SlackApiResult.Unreachable -> _uiState.update { it.copy(unreachable = true, errorBanner = res.message) }
        }
    }

    companion object {
        const val DEFAULT_OAUTH_TTL_MS = 10 * 60_000L
        const val OAUTH_EXPIRED_MESSAGE = "Slack sign-in expired. Tap Connect workspace to try again."

        internal fun resolveOAuthDeadlineMs(serverExpiresAt: Long, startedAtMs: Long): Long = when {
            serverExpiresAt >= 1_000_000_000_000L -> serverExpiresAt
            serverExpiresAt in 1_000_000_000L..9_999_999_999L -> serverExpiresAt * 1_000L
            else -> startedAtMs + DEFAULT_OAUTH_TTL_MS
        }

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

package ai.alphacompute.nativeapp.slack

import ai.alphacompute.nativeapp.chatkit.OtpRedactionGuard
import ai.alphacompute.nativeapp.chatkit.ReplyDraftResult
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.util.Locale
import kotlinx.coroutines.CancellationException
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
    val historyLoaded: Boolean = false,
    val repliesLoaded: Boolean = false,
    val panelVisit: Any = Any(),
    val menuOpen: Boolean = false,
    val composerText: String = "",
    val messageActionTarget: SlackMessage? = null,
    val editingMessage: SlackMessage? = null,
    val pendingDeleteMessage: SlackMessage? = null,
    val mutatingMessageTs: String? = null,
    val pendingUpload: SlackPendingUpload? = null,
    val uploadingFile: Boolean = false,
    val sendingMessage: Boolean = false,
    val draftingReply: Boolean = false,
    val directory: Map<String, SlackUser> = emptyMap(),
    val drafts: List<SlackDraft> = emptyList(),
    val draftBusy: Boolean = false,
    val newDmDialogOpen: Boolean = false,
    val newDmQuery: String = "",
    val newDmUsers: List<SlackUser> = emptyList(),
    val signOutConfirmOpen: Boolean = false,
    val signingOut: Boolean = false,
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
        get() = startingOAuth || completingOAuth || oauthPendingState != null

    val activeConversation: SlackConversation?
        get() = activeChannelId?.let { id ->
            conversations.firstOrNull { it.id == id }
                ?: openedFromConversation?.takeIf { it.id == id }
        }

    val openDrafts: List<SlackDraft>
        get() = drafts.filter { it.isOpen }

    val canSendMessage: Boolean
        get() = when {
            editingMessage != null -> composerText.isNotBlank() && !sendingMessage && mutatingMessageTs == null
            else -> (composerText.isNotBlank() || pendingUpload != null) && !sendingMessage && !uploadingFile
        }
}

class SlackStore(
    private val api: SlackApiClient,
    private val oauthStateStore: SlackOAuthStateStore = InMemorySlackOAuthStateStore(),
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private val _uiState = MutableStateFlow(initialStateFromPersistedOAuth())
    val uiState: StateFlow<SlackUiState> = _uiState.asStateFlow()
    private val attemptedPeerLookupsByAccount = mutableMapOf<String, MutableSet<String>>()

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

    private var accountRevision = 0L

    suspend fun refreshAll(isBackgroundPoll: Boolean = false) {
        val revision = accountRevision
        val expiredOAuthMessage = expirePendingOAuthIfNeeded()
        if (!isBackgroundPoll) {
            _uiState.update { it.copy(loadingAccounts = true) }
        }
        val res = api.listAccounts()
        if (revision != accountRevision) return
        when (res) {
            is SlackApiResult.Ok -> {
                val accounts = res.value.accounts
                val nextAccountId = _uiState.value.activeAccountId
                    ?.takeIf { id -> accounts.any { it.accountId == id } }
                    ?: accounts.firstOrNull()?.accountId
                _uiState.update { current ->
                    val workspace = if (nextAccountId == current.activeAccountId) current else SlackUiState()
                    val nextError = when {
                        expiredOAuthMessage != null -> expiredOAuthMessage
                        isBackgroundPoll && !workspace.unreachable -> workspace.errorBanner
                        else -> null
                    }
                    workspace.copy(
                        signingOut = current.signingOut,
                        accounts = accounts,
                        signInState = res.value.signInState,
                        activeAccountId = nextAccountId,
                        unreachable = false,
                        loadingAccounts = false,
                        errorBanner = nextError,
                    )
                }
                if (nextAccountId != null) {
                    refreshDirectory(nextAccountId)
                    refreshConversations(isBackgroundPoll = isBackgroundPoll)
                    refreshDrafts()
                    val ch = _uiState.value.activeChannelId
                    if (ch != null) {
                        loadChannelMessages(nextAccountId, ch, markRead = false, isBackgroundPoll = isBackgroundPoll)
                        val threadTs = _uiState.value.activeThreadTs
                        if (threadTs != null) {
                            loadThreadReplies(nextAccountId, ch, threadTs)
                        }
                    }
                } else {
                    attemptedPeerLookupsByAccount.clear()
                    _uiState.update {
                        it.copy(
                            conversations = emptyList(),
                            directory = emptyMap(),
                            activeChannelId = null,
                            openedFromConversation = null,
                            activeThreadTs = null,
                            messages = emptyList(),
                            historyLoaded = false,
                            loadingMessages = false,
                            threadReplies = emptyList(),
                            repliesLoaded = false,
                            drafts = emptyList(),
                            editingMessage = null,
                            messageActionTarget = null,
                            pendingDeleteMessage = null,
                            pendingUpload = null,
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
                accountRevision++
                _uiState.update {
                    SlackUiState(
                        accounts = it.accounts.filterNot { previous -> previous.accountId == connected.accountId } + connected,
                        activeAccountId = connected.accountId,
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
        _uiState.update {
            it.copy(
                activeAccountId = accountId,
                panelVisit = Any(),
                newDmDialogOpen = false,
                newDmQuery = "",
                newDmUsers = emptyList(),
                searchQuery = "",
                activeChannelId = null,
                openedFromConversation = null,
                activeThreadTs = null,
                conversations = emptyList(),
                directory = emptyMap(),
                messages = emptyList(),
                historyLoaded = false,
                loadingMessages = false,
                threadReplies = emptyList(),
                repliesLoaded = false,
                searchMatches = emptyList(),
                composerText = "",
                editingMessage = null,
                messageActionTarget = null,
                pendingDeleteMessage = null,
                pendingUpload = null,
                workspaceSwitcherOpen = false,
                errorBanner = null,
            )
        }
        refreshDirectory(accountId)
        refreshConversations()
    }

    fun setMenuOpen(open: Boolean) {
        _uiState.update { it.copy(panelVisit = Any(), menuOpen = open) }
    }

    fun setWorkspaceSwitcherOpen(open: Boolean) {
        _uiState.update { it.copy(panelVisit = Any(), workspaceSwitcherOpen = open) }
    }

    fun toggleChannelsCollapsed() {
        _uiState.update { it.copy(channelsCollapsed = !it.channelsCollapsed) }
    }

    fun toggleDirectMessagesCollapsed() {
        _uiState.update { it.copy(directMessagesCollapsed = !it.directMessagesCollapsed) }
    }

    suspend fun setSection(section: SlackSection, visit: Any = Any()) {
        _uiState.update { it.copy(panelVisit = visit, section = section, searchMatches = emptyList()) }
        refreshConversations()
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { state ->
            state.copy(
                panelVisit = if (query == state.searchQuery) state.panelVisit else Any(),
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

    suspend fun refreshConversations(isBackgroundPoll: Boolean = false) {
        val state = _uiState.value
        val accountId = state.activeAccount?.accountId ?: return
        if (!isBackgroundPoll) {
            _uiState.update { it.copy(loadingConversations = true) }
        }
        val res = api.listConversations(accountId, state.section, state.searchQuery)
        val current = _uiState.value
        if (current.activeAccount?.accountId != accountId || current.section != state.section) return
        if (state.searchQuery != current.searchQuery) {
            _uiState.update { it.copy(loadingConversations = false) }
            return
        }
        when (res) {
            is SlackApiResult.Ok -> {
                _uiState.update { current ->
                    if (current.activeAccount?.accountId != accountId) return@update current
                    val account = current.activeAccount
                    val enriched = res.value.map { enrichConversation(it, current.directory, account) }
                    val sorted = sortConversations(enriched, current.directory, account)
                    current.copy(
                        conversations = sorted,
                        loadingConversations = false,
                        unreachable = false,
                        errorBanner = if (isBackgroundPoll && !current.unreachable) current.errorBanner else null,
                    )
                }
                resolveUnresolvedDirectPeers(accountId)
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
        _uiState.update {
            it.copy(
                panelVisit = Any(),
                activeChannelId = channelId,
                openedFromConversation = existing.copy(),
                activeThreadTs = null,
                messages = emptyList(),
                historyLoaded = false,
                loadingMessages = false,
                threadReplies = emptyList(),
                repliesLoaded = false,
                composerText = prefillDraft?.trim() ?: "",
                editingMessage = null,
                messageActionTarget = null,
                pendingDeleteMessage = null,
                pendingUpload = null,
                statusMessage = null,
                errorBanner = null,
            )
        }
        api.setFront(accountId, channelId)
        loadChannelMessages(accountId, channelId, markRead = true)
    }

    suspend fun closeConversation(visit: Any = Any()) {
        _uiState.update {
            it.copy(
                panelVisit = visit,
                activeChannelId = null,
                openedFromConversation = null,
                activeThreadTs = null,
                messages = emptyList(),
                historyLoaded = false,
                loadingMessages = false,
                threadReplies = emptyList(),
                repliesLoaded = false,
                composerText = "",
                editingMessage = null,
                messageActionTarget = null,
                pendingDeleteMessage = null,
                pendingUpload = null,
                statusMessage = null,
            )
        }
        api.setFront(null, null)
    }

    suspend fun openThread(threadTs: String, visit: Any = Any(), origin: SlackUiState = _uiState.value) {
        val accountId = origin.activeAccount?.accountId ?: return
        val channelId = origin.activeChannelId ?: return
        _uiState.update {
            if (it !== origin) return
            it.copy(
                panelVisit = visit,
                activeThreadTs = threadTs,
                threadReplies = emptyList(),
                repliesLoaded = false,
                composerText = "",
                editingMessage = null,
                messageActionTarget = null,
                pendingDeleteMessage = null,
                pendingUpload = null,
                statusMessage = null,
            )
        }
        loadThreadReplies(accountId, channelId, threadTs, visit)
    }

    fun closeThread() {
        _uiState.update {
            it.copy(
                activeThreadTs = null,
                threadReplies = emptyList(),
                repliesLoaded = false,
                composerText = "",
                editingMessage = null,
                messageActionTarget = null,
                pendingDeleteMessage = null,
                pendingUpload = null,
                statusMessage = null,
            )
        }
    }

    fun updateComposer(text: String) {
        _uiState.update { it.copy(composerText = text, errorBanner = null) }
    }

    fun setMessageActionTarget(message: SlackMessage?) {
        _uiState.update { it.copy(messageActionTarget = message) }
    }

    fun beginEditMessage(message: SlackMessage) {
        if (!message.own) return
        _uiState.update {
            it.copy(
                editingMessage = message,
                pendingUpload = null,
                composerText = message.text,
                errorBanner = null,
                statusMessage = null,
            )
        }
    }

    fun cancelEditMessage() {
        _uiState.update {
            it.copy(
                editingMessage = null,
                composerText = "",
                errorBanner = null,
            )
        }
    }

    fun requestDeleteMessage(message: SlackMessage) {
        if (!message.own) return
        _uiState.update { it.copy(pendingDeleteMessage = message, errorBanner = null) }
    }

    fun dismissDeleteMessage() {
        _uiState.update { it.copy(pendingDeleteMessage = null) }
    }

    fun stageUpload(upload: SlackPendingUpload): Boolean {
        if (upload.bytes.isEmpty()) {
            _uiState.update { it.copy(errorBanner = "That file is empty.") }
            return false
        }
        if (upload.bytes.size > SlackUploadPolicy.MAX_UPLOAD_BYTES) {
            _uiState.update { it.copy(errorBanner = "Attachments must be 4 MB or smaller.") }
            return false
        }
        _uiState.update {
            it.copy(
                pendingUpload = upload,
                editingMessage = null,
                errorBanner = null,
                statusMessage = null,
            )
        }
        return true
    }

    fun clearPendingUpload() {
        _uiState.update { it.copy(pendingUpload = null, errorBanner = null) }
    }

    fun reportError(message: String) {
        _uiState.update { it.copy(errorBanner = message) }
    }

    suspend fun sendMessage(userInitiatedTap: Boolean = true): Boolean {
        if (!userInitiatedTap) return false
        val state = _uiState.value
        if (state.editingMessage != null) {
            return saveEditedMessage()
        }
        if (state.pendingUpload != null) {
            return uploadPendingFile(userInitiatedTap = true)
        }
        val accountId = state.activeAccount?.accountId ?: return false
        val channelId = state.activeChannelId ?: return false
        val text = state.composerText.trim()
        if (text.isEmpty() || state.sendingMessage) return false
        val threadTs = state.activeThreadTs
        _uiState.update { it.copy(sendingMessage = true, errorBanner = null) }
        return try {
            when (val res = api.sendMessage(accountId, channelId, text, threadTs)) {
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
        } catch (cancelled: CancellationException) {
            _uiState.update { it.copy(sendingMessage = false) }
            throw cancelled
        }
    }

    suspend fun saveEditedMessage(): Boolean {
        val state = _uiState.value
        val target = state.editingMessage ?: return false
        val accountId = state.activeAccount?.accountId ?: return false
        val channelId = state.activeChannelId ?: return false
        val newText = state.composerText.trim()
        if (newText.isEmpty() || state.sendingMessage || state.mutatingMessageTs != null) return false
        _uiState.update { it.copy(sendingMessage = true, mutatingMessageTs = target.ts, errorBanner = null) }
        return try {
            when (val res = api.editMessage(accountId, channelId, target.ts, newText)) {
                is SlackApiResult.Ok -> {
                    _uiState.update { current ->
                        current.copy(
                            messages = current.messages.map { msg ->
                                if (msg.ts == target.ts) msg.copy(text = newText, edited = true) else msg
                            },
                            threadReplies = current.threadReplies.map { msg ->
                                if (msg.ts == target.ts) msg.copy(text = newText, edited = true) else msg
                            },
                            editingMessage = null,
                            composerText = "",
                            sendingMessage = false,
                            mutatingMessageTs = null,
                            statusMessage = "Message updated.",
                            errorBanner = null,
                        )
                    }
                    val threadTs = _uiState.value.activeThreadTs
                    if (threadTs != null) {
                        loadThreadReplies(accountId, channelId, threadTs)
                    }
                    loadChannelMessages(accountId, channelId, markRead = false)
                    true
                }
                is SlackApiResult.Error -> {
                    _uiState.update { it.copy(sendingMessage = false, mutatingMessageTs = null, errorBanner = res.message) }
                    false
                }
                is SlackApiResult.Unreachable -> {
                    _uiState.update {
                        it.copy(
                            sendingMessage = false,
                            mutatingMessageTs = null,
                            unreachable = true,
                            errorBanner = res.message,
                        )
                    }
                    false
                }
            }
        } catch (cancelled: CancellationException) {
            _uiState.update { it.copy(sendingMessage = false, mutatingMessageTs = null) }
            throw cancelled
        }
    }

    suspend fun confirmDeleteMessage(): Boolean {
        val state = _uiState.value
        val target = state.pendingDeleteMessage ?: return false
        val accountId = state.activeAccount?.accountId ?: return false
        val channelId = state.activeChannelId ?: return false
        if (state.mutatingMessageTs != null) return false
        _uiState.update { it.copy(pendingDeleteMessage = null, mutatingMessageTs = target.ts, errorBanner = null) }
        return try {
            when (val res = api.deleteMessage(accountId, channelId, target.ts)) {
                is SlackApiResult.Ok -> {
                    _uiState.update { current ->
                        val wasEditing = current.editingMessage?.ts == target.ts
                        current.copy(
                            messages = current.messages.filterNot { it.ts == target.ts },
                            threadReplies = current.threadReplies.filterNot { it.ts == target.ts },
                            editingMessage = if (wasEditing) null else current.editingMessage,
                            composerText = if (wasEditing) "" else current.composerText,
                            mutatingMessageTs = null,
                            statusMessage = "Message deleted.",
                            errorBanner = null,
                        )
                    }
                    val threadTs = _uiState.value.activeThreadTs
                    if (threadTs != null) {
                        loadThreadReplies(accountId, channelId, threadTs)
                    }
                    loadChannelMessages(accountId, channelId, markRead = false)
                    true
                }
                is SlackApiResult.Error -> {
                    _uiState.update { it.copy(mutatingMessageTs = null, errorBanner = res.message) }
                    false
                }
                is SlackApiResult.Unreachable -> {
                    _uiState.update { it.copy(mutatingMessageTs = null, unreachable = true, errorBanner = res.message) }
                    false
                }
            }
        } catch (cancelled: CancellationException) {
            _uiState.update { it.copy(mutatingMessageTs = null) }
            throw cancelled
        }
    }

    suspend fun uploadPendingFile(userInitiatedTap: Boolean = true): Boolean {
        if (!userInitiatedTap) return false
        val state = _uiState.value
        val upload = state.pendingUpload ?: return false
        val accountId = state.activeAccount?.accountId ?: return false
        val channelId = state.activeChannelId ?: return false
        if (state.uploadingFile || state.sendingMessage) return false
        val comment = state.composerText.trim().takeIf { it.isNotEmpty() }
        val threadTs = state.activeThreadTs
        _uiState.update { it.copy(uploadingFile = true, errorBanner = null, statusMessage = null) }
        return try {
            when (val res = api.uploadFile(accountId, channelId, upload, comment = comment, threadTs = threadTs)) {
                is SlackApiResult.Ok -> {
                    _uiState.update {
                        it.copy(
                            pendingUpload = null,
                            composerText = "",
                            uploadingFile = false,
                            statusMessage = "Uploaded ${res.value.fileName}.",
                            errorBanner = null,
                        )
                    }
                    if (threadTs != null) {
                        loadThreadReplies(accountId, channelId, threadTs)
                    }
                    loadChannelMessages(accountId, channelId, markRead = false)
                    true
                }
                is SlackApiResult.Error -> {
                    _uiState.update { it.copy(uploadingFile = false, errorBanner = res.message) }
                    false
                }
                is SlackApiResult.Unreachable -> {
                    _uiState.update { it.copy(uploadingFile = false, unreachable = true, errorBanner = res.message) }
                    false
                }
            }
        } catch (cancelled: CancellationException) {
            _uiState.update { it.copy(uploadingFile = false) }
            throw cancelled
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
                panelVisit = Any(),
                newDmDialogOpen = open,
                newDmQuery = if (open) it.newDmQuery else "",
                newDmUsers = if (open) it.newDmUsers else emptyList(),
            )
        }
    }

    suspend fun searchPeopleForDm(query: String) {
        _uiState.update { it.copy(newDmQuery = query, newDmUsers = emptyList()) }
        val state = _uiState.value
        val accountId = state.activeAccount?.accountId ?: return
        when (val res = api.findUsers(accountId, query)) {
            is SlackApiResult.Ok -> _uiState.update {
                if (it.panelVisit === state.panelVisit && it.newDmDialogOpen && it.newDmQuery == query && it.activeAccount?.accountId == accountId) {
                    it.copy(newDmUsers = res.value)
                } else it
            }
            else -> {}
        }
    }

    suspend fun openDirectWithUser(userId: String) {
        val state = _uiState.value
        val accountId = state.activeAccount?.accountId ?: return
        val person = state.newDmUsers.firstOrNull { it.id == userId } ?: state.directory[userId]
        when (val res = api.openDirect(accountId, userId)) {
            is SlackApiResult.Ok -> {
                val channelId = res.value
                val fallbackDm = SlackConversation(
                    id = channelId,
                    kind = "direct",
                    name = person?.name?.ifBlank { channelId } ?: channelId,
                    title = person?.displayName?.ifBlank { channelId } ?: channelId,
                    peer = person?.id,
                    peerImage = person?.image,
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
                openConversation(channelId)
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
        _uiState.update { it.copy(panelVisit = Any(), signOutConfirmOpen = open) }
    }

    suspend fun signOutActiveWorkspace(): Boolean {
        val state = _uiState.value
        val accountId = state.activeAccount?.accountId ?: return false
        if (state.signingOut) return false
        _uiState.update { it.copy(signOutConfirmOpen = false, signingOut = true) }
        try {
            return when (val res = api.signOut(accountId)) {
                is SlackApiResult.Ok -> {
                    attemptedPeerLookupsByAccount.remove(accountId)
                    accountRevision++
                    _uiState.update { current ->
                        val remaining = current.accounts.filterNot { it.accountId == accountId }
                        if (current.activeAccount?.accountId == accountId) {
                            SlackUiState(accounts = remaining, activeAccountId = remaining.firstOrNull()?.accountId, signingOut = true)
                        } else current.copy(accounts = remaining)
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
        } finally {
            _uiState.update { it.copy(signingOut = false) }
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
                    if (state.activeAccount?.accountId != accountId) return@update state
                    val nextDir = state.directory + res.value.associateBy { it.id }
                    val account = state.activeAccount
                    val enriched = state.conversations.map { enrichConversation(it, nextDir, account) }
                    state.copy(
                        directory = nextDir,
                        conversations = sortConversations(enriched, nextDir, account),
                        openedFromConversation = state.openedFromConversation?.let { enrichConversation(it, nextDir, account) },
                    )
                }
            }
            else -> {}
        }
    }

    private suspend fun resolveUnresolvedDirectPeers(accountId: String) {
        val snapshot = _uiState.value
        if (snapshot.activeAccount?.accountId != accountId) return
        val attempted = attemptedPeerLookupsByAccount.getOrPut(accountId) { mutableSetOf() }
        val unresolvedPeers = snapshot.conversations
            .asSequence()
            .mapNotNull { SlackTextFormatter.unresolvedPeerId(it) }
            .distinct()
            .filter { peerId -> peerId !in snapshot.directory && peerId !in attempted }
            .take(MAX_PEER_LOOKUPS_PER_REFRESH)
            .toList()
        if (unresolvedPeers.isEmpty()) return

        val resolved = linkedMapOf<String, SlackUser>()
        for (peerId in unresolvedPeers) {
            if (_uiState.value.activeAccount?.accountId != accountId) return
            when (val res = api.findUsers(accountId, peerId)) {
                is SlackApiResult.Ok -> {
                    if (attempted.size < MAX_ATTEMPTED_PEER_CACHE) {
                        attempted.add(peerId)
                    }
                    val exact = res.value.firstOrNull { it.id == peerId }
                    if (exact != null) {
                        resolved[peerId] = exact
                    }
                }
                is SlackApiResult.Error -> {
                    if (attempted.size < MAX_ATTEMPTED_PEER_CACHE) {
                        attempted.add(peerId)
                    }
                }
                is SlackApiResult.Unreachable -> return
            }
        }
        if (resolved.isEmpty()) return
        _uiState.update { state ->
            if (state.activeAccount?.accountId != accountId) return@update state
            val nextDir = state.directory + resolved
            val account = state.activeAccount
            val enriched = state.conversations.map { enrichConversation(it, nextDir, account) }
            state.copy(
                directory = nextDir,
                conversations = sortConversations(enriched, nextDir, account),
                openedFromConversation = state.openedFromConversation?.let { enrichConversation(it, nextDir, account) },
            )
        }
    }

    private fun enrichConversation(
        conversation: SlackConversation,
        directory: Map<String, SlackUser>,
        activeAccount: SlackAccount?,
    ): SlackConversation {
        if (conversation.kind != "direct") return conversation
        val peerId = SlackTextFormatter.unresolvedPeerId(conversation)
            ?: conversation.peer?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedTitle = SlackTextFormatter.resolvedDirectTitleOrNull(conversation, directory, activeAccount)
        val peerImage = conversation.peerImage?.takeIf { it.isNotBlank() }
            ?: peerId?.let { directory[it]?.image?.takeIf(String::isNotBlank) }
        val nextTitle = resolvedTitle ?: conversation.title
        val nextPeer = conversation.peer ?: peerId
        if (nextTitle == conversation.title && peerImage == conversation.peerImage && nextPeer == conversation.peer) {
            return conversation
        }
        return conversation.copy(
            title = nextTitle,
            peer = nextPeer,
            peerImage = peerImage,
        )
    }

    private suspend fun loadChannelMessages(
        accountId: String,
        channelId: String,
        markRead: Boolean,
        isBackgroundPoll: Boolean = false,
    ) {
        val opened = _uiState.value.openedFromConversation
        fun current() = _uiState.value.let {
            it.activeAccount?.accountId == accountId && it.activeChannelId == channelId && it.openedFromConversation === opened
        }
        if (!current()) return
        if (!isBackgroundPoll) _uiState.update { it.copy(loadingMessages = true) }
        val res = api.getHistory(accountId, channelId)
        if (!current()) return
        when (res) {
            is SlackApiResult.Ok -> {
                val msgs = res.value
                _uiState.update { current ->
                    current.copy(
                        messages = msgs,
                        historyLoaded = true,
                        loadingMessages = false,
                        errorBanner = if (isBackgroundPoll && !current.unreachable) current.errorBanner else null,
                    )
                }
                val newestTs = msgs.lastOrNull()?.ts
                if (markRead && !newestTs.isNullOrBlank()) {
                    api.markRead(accountId, channelId, newestTs)
                    if (!current()) return
                    _uiState.update { state ->
                        state.copy(
                            conversations = state.conversations.map {
                                if (it.id == channelId) it.copy(unread = 0, mentions = 0) else it
                            },
                        )
                    }
                }
            }
            is SlackApiResult.Error -> _uiState.update { it.copy(loadingMessages = false, historyLoaded = false, errorBanner = res.message) }
            is SlackApiResult.Unreachable -> _uiState.update { it.copy(loadingMessages = false, historyLoaded = false, unreachable = true, errorBanner = res.message) }
        }
    }

    private suspend fun loadThreadReplies(
        accountId: String,
        channelId: String,
        threadTs: String,
        visit: Any = _uiState.value.panelVisit,
    ) {
        val res = api.getReplies(accountId, channelId, threadTs)
        _uiState.update { current ->
            if (current.panelVisit !== visit || current.activeAccount?.accountId != accountId ||
                current.activeChannelId != channelId || current.activeThreadTs != threadTs
            ) return@update current
            when (res) {
                is SlackApiResult.Ok -> current.copy(threadReplies = res.value, repliesLoaded = true)
                is SlackApiResult.Error -> current.copy(repliesLoaded = false, errorBanner = res.message)
                is SlackApiResult.Unreachable -> current.copy(repliesLoaded = false, unreachable = true, errorBanner = res.message)
            }
        }
    }

    companion object {
        const val DEFAULT_OAUTH_TTL_MS = 10 * 60_000L
        const val OAUTH_EXPIRED_MESSAGE = "Slack sign-in expired. Tap Connect workspace to try again."
        private const val MAX_PEER_LOOKUPS_PER_REFRESH = 12
        private const val MAX_ATTEMPTED_PEER_CACHE = 512

        internal fun resolveOAuthDeadlineMs(serverExpiresAt: Long, startedAtMs: Long): Long = when {
            serverExpiresAt >= 1_000_000_000_000L -> serverExpiresAt
            serverExpiresAt in 1_000_000_000L..9_999_999_999L -> serverExpiresAt * 1_000L
            else -> startedAtMs + DEFAULT_OAUTH_TTL_MS
        }

        fun sortConversations(
            conversations: List<SlackConversation>,
            directory: Map<String, SlackUser> = emptyMap(),
            activeAccount: SlackAccount? = null,
        ): List<SlackConversation> =
            conversations.sortedWith(
                compareByDescending<SlackConversation> { it.mentions > 0 }
                    .thenByDescending { it.unread > 0 }
                    .thenByDescending { it.latestTs.toDoubleOrNull() ?: 0.0 }
                    .thenBy { SlackTextFormatter.formatTitle(it, directory, activeAccount).lowercase(Locale.ROOT) },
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
        if (!state.canOfferScreen()) {
            return ForegroundContextSnapshot(view = "slack", route = "/slack", screen = "private", sensitive = true)
        }
        if (conv != null) {
            val activeMsgs = if (state.activeThreadTs != null) state.threadReplies else state.messages
            return ForegroundContextSnapshot(
                view = "slack",
                route = "/slack/channel/${conv.id}",
                screen = if (state.activeThreadTs != null) "thread" else "conversation",
                focusedEntityId = conv.id,
                summary = "${account.teamName} ${SlackTextFormatter.formatTitle(conv, state.directory, account)}",
                sensitive = false,
                metadata = mapOf(
                    "workspace" to account.teamName,
                    "kind" to conv.kind,
                    "messageCount" to activeMsgs.size.toString(),
                    "redacted" to "false",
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

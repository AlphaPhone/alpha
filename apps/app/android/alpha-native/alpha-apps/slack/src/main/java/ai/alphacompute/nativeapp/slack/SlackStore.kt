package ai.alphacompute.nativeapp.slack

import ai.alphacompute.nativeapp.chatkit.ConversationPresence
import ai.alphacompute.nativeapp.chatkit.OtpRedactionGuard
import ai.alphacompute.nativeapp.chatkit.ReplyDraftResult
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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
    val checkingIdentity: Boolean = false,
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
    val unknownMembers: Set<String> = emptySet(),
    val memberProfile: SlackUser? = null,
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

    internal val ownerSheetOpen: Boolean
        get() = isOAuthInProgress || signOutConfirmOpen || pendingDeleteMessage != null ||
            newDmDialogOpen || workspaceSwitcherOpen || memberProfile != null

    internal fun visibleMentionIds(): Sequence<String> {
        val texts = when {
            activeChannelId == null -> searchMatches.asSequence().filter { searchQuery.isNotBlank() }.map { it.text }
            activeThreadTs == null -> messages.asSequence().map { it.text }
            else -> {
                val thread = SlackChannelGrouping.buildThreadPresentation(activeThreadTs, messages, threadReplies)
                sequenceOf(thread.parent?.text).filterNotNull() + thread.replies.asSequence().map { it.text }
            }
        }
        return texts.flatMap { SlackTextFormatter.memberTokens(it) }.map { it.groupValues[1] }.distinct()
    }

    internal fun canMessageProfile(person: SlackUser): Boolean =
        memberProfile === person && directory[person.id] == person && !checkingIdentity && !signingOut &&
            !unreachable && !sendingMessage && !uploadingFile && !draftingReply && mutatingMessageTs == null &&
            composerText.isEmpty() && editingMessage == null && pendingUpload == null &&
            activeConversation?.let { conversation ->
                val peer = conversation.peer ?: openedFromConversation?.takeIf { it.id == conversation.id }?.peer
                    ?: SlackTextFormatter.unresolvedPeerId(conversation)
                conversation.kind == "direct" && peer == person.id
            } != true

    internal fun hasSensitiveConversation(): Boolean {
        if (OtpRedactionGuard.containsCredential(activeAccount?.teamName)) return true
        val channel = activeConversation ?: return false
        return OtpRedactionGuard.containsCredential(SlackTextFormatter.formatTitle(channel, directory, activeAccount)) ||
            OtpRedactionGuard.containsCredential(composerText) ||
            SlackStore.isSensitiveThread(channel.id, messages) ||
            (activeThreadTs != null && SlackStore.isSensitiveThread(channel.id, threadReplies))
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
    initiallyResumed: Boolean = true,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private val presence = ConversationPresence<Pair<String, String>>(initiallyResumed) { front ->
        api.setFront(front?.first, front?.second)
    }
    private val _uiState = MutableStateFlow(initialStateFromPersistedOAuth())
    val uiState: StateFlow<SlackUiState> = _uiState.asStateFlow()
    internal var accountRevision = 0L
        private set
    private var connectingRequest = 0L
    private var signingOut: Long? = null
    private var draftRequest = 0L
    private var statusRequest = 0L
    private var listRequest = 0L
    private var searchRequest = 0L
    private val attemptedPeerLookups = mutableSetOf<String>()
    private var historyRequest = 0L
    private var visitToMarkRead: Long? = null
    private var composerRevision = 0L
    private var replyDraftRequest = 0L
    private var replyRequest = 0L
    internal var chatVisit = 0L
        private set

    private var foreground = initiallyResumed

    suspend fun setResumed(resumed: Boolean) {
        foreground = resumed
        if (!resumed) {
            statusRequest++
            searchRequest++
            replyRequest++
            historyRequest++
            replyDraftRequest++
            _uiState.update { it.copy(loadingMessages = false, draftingReply = false, checkingIdentity = it.isConnected, memberProfile = null) }
            presence.setResumed(false)
        }
    }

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

    private fun switchWorkspace(accountId: String?, replacement: SlackAccount? = null, visit: Any = Any()) {
        if (_uiState.value.activeAccountId == accountId) {
            val current = _uiState.value.activeAccount
            if (current == null || replacement == null ||
                (current.userId == replacement.userId && current.teamId == replacement.teamId)
            ) return
        }
        accountRevision++
        attemptedPeerLookups.clear()
        chatVisit++
        _uiState.update {
            it.copy(
                activeAccountId = accountId,
                panelVisit = visit,
                menuOpen = false,
                historyLoaded = false,
                repliesLoaded = false,
                messageActionTarget = null,
                signingOut = false,
                activeChannelId = null,
                openedFromConversation = null,
                activeThreadTs = null,
                conversations = emptyList(),
                messages = emptyList(),
                threadReplies = emptyList(),
                searchQuery = "",
                searchMatches = emptyList(),
                directory = emptyMap(),
                memberProfile = null,
                unknownMembers = emptySet(),
                drafts = emptyList(),
                draftBusy = false,
                newDmDialogOpen = false,
                newDmQuery = "",
                newDmUsers = emptyList(),
                signOutConfirmOpen = false,
                composerText = "",
                editingMessage = null,
                pendingDeleteMessage = null,
                pendingUpload = null,
                loadingMessages = false,
                loadingConversations = false,
                sendingMessage = false,
                mutatingMessageTs = null,
                uploadingFile = false,
                draftingReply = false,
                workspaceSwitcherOpen = false,
                statusMessage = null,
                errorBanner = null,
            )
        }
    }

    suspend fun refreshAll(isBackgroundPoll: Boolean = false) {
        val revision = accountRevision
        val expiredOAuthMessage = expirePendingOAuthIfNeeded()
        if (!isBackgroundPoll) {
            _uiState.update { it.copy(loadingAccounts = true) }
        }
        val request = ++statusRequest
        val res = api.listAccounts()
        if (request != statusRequest || revision != accountRevision) return
        when (res) {
            is SlackApiResult.Ok -> {
                val accounts = res.value.accounts
                val nextAccountId = _uiState.value.activeAccountId
                    ?.takeIf { id -> accounts.any { it.accountId == id } }
                    ?: accounts.firstOrNull()?.accountId
                val previousAccount = accountRevision
                switchWorkspace(nextAccountId, accounts.firstOrNull { it.accountId == nextAccountId })
                _uiState.update { current ->
                    val nextError = when {
                        expiredOAuthMessage != null -> expiredOAuthMessage
                        isBackgroundPoll && !current.unreachable -> current.errorBanner
                        else -> null
                    }
                    current.copy(
                        accounts = accounts,
                        checkingIdentity = !foreground && nextAccountId != null,
                        signInState = res.value.signInState,
                        unreachable = false,
                        loadingAccounts = false,
                        errorBanner = nextError,
                    )
                }
                val account = accountRevision
                if (account != previousAccount) presence.clear()
                if (account != accountRevision || request != statusRequest) return
                if (foreground) presence.setResumed(true)
                if (account != accountRevision || request != statusRequest) return
                if (nextAccountId != null) {
                    refreshDirectory(nextAccountId)
                    if (account != accountRevision || request != statusRequest) return
                    refreshConversations(isBackgroundPoll = isBackgroundPoll)
                    if (account != accountRevision) return
                    refreshDrafts()
                    if (account != accountRevision || request != statusRequest) return
                    val ch = _uiState.value.activeChannelId
                    if (ch != null && presence.isResumed) {
                        val visit = chatVisit
                        loadChannelMessages(nextAccountId, ch, markRead = !isBackgroundPoll, isBackgroundPoll = isBackgroundPoll)
                        if (visit != chatVisit || !presence.isResumed) return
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
        val request = ++connectingRequest
        val res = api.startOAuth("standalone")
        if (request != connectingRequest) return null
        return when (res) {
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
        connectingRequest++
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
        connectingRequest++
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
        val request = ++connectingRequest
        val res = try {
            api.completeOAuth(callback.code, pendingState)
        } catch (cancelled: CancellationException) {
            if (request == connectingRequest) _uiState.update { it.copy(completingOAuth = false) }
            throw cancelled
        }
        if (request != connectingRequest) return false
        return when (res) {
            is SlackApiResult.Ok -> {
                val connected = res.value
                val previousAccount = accountRevision
                switchWorkspace(connected.accountId, connected)
                _uiState.update {
                    it.copy(
                        completingOAuth = false,
                        accounts = it.accounts.filterNot { previous -> previous.accountId == connected.accountId } + connected,
                        statusMessage = "Connected ${connected.teamName}.",
                        errorBanner = null,
                    )
                }
                if (previousAccount != accountRevision) presence.clear()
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

    suspend fun selectWorkspace(accountId: String, visit: Any = Any()) {
        if (_uiState.value.activeAccountId == accountId) {
            _uiState.update { it.copy(workspaceSwitcherOpen = false) }
            return
        }
        if (_uiState.value.accounts.none { it.accountId == accountId }) return
        switchWorkspace(accountId, visit = visit)
        val account = accountRevision
        presence.clear()
        if (account != accountRevision) return
        refreshDrafts()
        if (account != accountRevision) return
        refreshDirectory(accountId)
        if (account == accountRevision) refreshConversations()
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
                loadingConversations = state.loadingConversations || query != state.searchQuery,
            )
        }
    }

    // spec/app/slack/index.md, "Story: Search my Slack workspace"
    suspend fun runSearch(): Boolean {
        val state = _uiState.value
        val accountId = state.activeAccount?.accountId ?: return false
        val request = ++searchRequest
        val query = state.searchQuery.trim()
        fun current(): Boolean {
            val now = _uiState.value
            return request == searchRequest && foreground && !now.checkingIdentity &&
                now.panelVisit === state.panelVisit && now.activeAccount?.accountId == accountId
        }
        if (!current()) return false
        if (query.isEmpty()) {
            _uiState.update { it.copy(searchMatches = emptyList()) }
            refreshConversations()
            return current() && !_uiState.value.loadingConversations && _uiState.value.errorBanner == null
        }
        delay(SEARCH_TYPING_PAUSE_MS)
        if (!current()) return false
        _uiState.update { it.copy(errorBanner = null) }
        return coroutineScope {
            val listing = launch(start = CoroutineStart.UNDISPATCHED) { refreshConversations() }
            val res = api.search(accountId, query)
            if (res is SlackApiResult.Ok && current()) _uiState.update { it.copy(searchMatches = res.value) }
            listing.join()
            if (!current()) return@coroutineScope false
            when (res) {
                is SlackApiResult.Ok -> {}
                is SlackApiResult.Error -> _uiState.update { it.copy(errorBanner = res.message) }
                is SlackApiResult.Unreachable -> _uiState.update { it.copy(unreachable = true, errorBanner = res.message) }
            }
            _uiState.value.errorBanner == null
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
        val page = api.listConversations(accountId, state.section)
        val res = if (page is SlackApiResult.Ok && state.searchQuery.isNotBlank()) {
            when (val found = api.listConversations(accountId, state.section, state.searchQuery)) {
                is SlackApiResult.Ok -> SlackApiResult.Ok((found.value + page.value).distinctBy { it.id })
                else -> found
            }
        } else {
            page
        }
        if (request != listRequest || account != accountRevision) return
        val current = _uiState.value
        if (current.activeAccount?.accountId != accountId || current.section != state.section || current.searchQuery != state.searchQuery) return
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
                resolveUnresolvedDirectPeers(accountId, account, request)
            }
            is SlackApiResult.Error -> _uiState.update { it.copy(loadingConversations = false, errorBanner = res.message) }
            is SlackApiResult.Unreachable -> _uiState.update { it.copy(loadingConversations = false, unreachable = true, errorBanner = res.message) }
        }
    }

    suspend fun openConversation(channelId: String, prefillDraft: String? = null, panelVisit: Any = Any()) {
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
                mutatingMessageTs = null,
                uploadingFile = false,
                memberProfile = null,
                panelVisit = panelVisit,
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
        presence.select(accountId to channelId)
        if (chatVisit != visit) return
        loadChannelMessages(accountId, channelId, markRead = true)
    }

    suspend fun closeConversation(visit: Any = Any()) {
        chatVisit++
        _uiState.update {
            it.copy(
                draftingReply = false,
                sendingMessage = false,
                mutatingMessageTs = null,
                uploadingFile = false,
                memberProfile = null,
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
        presence.clear()
    }

    suspend fun openThread(threadTs: String, visit: Any = Any(), origin: SlackUiState = _uiState.value) {
        val accountId = origin.activeAccount?.accountId ?: return
        val channelId = origin.activeChannelId ?: return
        _uiState.update {
            if (it !== origin) return
            it.copy(
                draftingReply = false,
                sendingMessage = false,
                mutatingMessageTs = null,
                uploadingFile = false,
                loadingMessages = false,
                memberProfile = null,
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
        chatVisit++
        loadThreadReplies(accountId, channelId, threadTs, visit)
    }

    fun closeThread() {
        chatVisit++
        _uiState.update {
            it.copy(
                draftingReply = false,
                sendingMessage = false,
                mutatingMessageTs = null,
                uploadingFile = false,
                memberProfile = null,
                loadingMessages = false,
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
        composerRevision++
        _uiState.update { it.copy(composerText = text, errorBanner = null) }
    }

    private fun currentMessage(ts: String): SlackMessage? {
        val state = _uiState.value
        if (state.checkingIdentity || state.activeChannelId == null) return null
        if (state.activeThreadTs != null) {
            val shown = state.threadReplies.singleOrNull { it.ts == ts }
            if (shown != null || ts != state.activeThreadTs) return shown
        }
        return state.messages.singleOrNull { it.ts == ts }
    }

    fun setMessageActionTarget(message: SlackMessage?) {
        _uiState.update { it.copy(messageActionTarget = message) }
    }

    fun beginEditMessage(message: SlackMessage) {
        if (!message.own || currentMessage(message.ts) != message) return
        val state = _uiState.value
        if (state.pendingUpload != null || state.composerText.isNotBlank()) {
            reportError("Finish or clear your draft before editing another message.")
            return
        }
        composerRevision++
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
        composerRevision++
        _uiState.update {
            it.copy(
                editingMessage = null,
                composerText = "",
                errorBanner = null,
            )
        }
    }

    fun requestDeleteMessage(message: SlackMessage) {
        if (!message.own || currentMessage(message.ts) != message) return
        _uiState.update { it.copy(pendingDeleteMessage = message, errorBanner = null) }
    }

    fun dismissDeleteMessage() {
        _uiState.update { it.copy(pendingDeleteMessage = null) }
    }

    fun stageUpload(upload: SlackPendingUpload): Boolean {
        composerRevision++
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
        composerRevision++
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
        val visit = chatVisit
        val revision = ++composerRevision
        return try {
            val res = api.sendMessage(accountId, channelId, text, threadTs)
            if (chatVisit != visit) return res is SlackApiResult.Ok
            when (res) {
                is SlackApiResult.Ok -> {
                    _uiState.update { it.copy(composerText = if (revision == composerRevision) "" else it.composerText, sendingMessage = false, errorBanner = null) }
                    if (threadTs != null) {
                        loadThreadReplies(accountId, channelId, threadTs)
                    }
                    if (chatVisit == visit) loadChannelMessages(accountId, channelId, markRead = false)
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
            if (chatVisit == visit) _uiState.update { it.copy(sendingMessage = false) }
            throw cancelled
        }
    }

    suspend fun saveEditedMessage(): Boolean {
        val state = _uiState.value
        val target = state.editingMessage ?: return false
        if (currentMessage(target.ts)?.takeIf { it.own && it.user == target.user }?.text != target.text) {
            reportError("Message changed. Cancel this edit and review it again.")
            return false
        }
        val accountId = state.activeAccount?.accountId ?: return false
        val channelId = state.activeChannelId ?: return false
        val newText = state.composerText.trim()
        if (newText.isEmpty() || state.sendingMessage || state.mutatingMessageTs != null) return false
        _uiState.update { it.copy(sendingMessage = true, mutatingMessageTs = target.ts, errorBanner = null) }
        val visit = chatVisit
        val revision = ++composerRevision
        return try {
            val res = api.editMessage(accountId, channelId, target.ts, newText)
            if (chatVisit != visit) return res is SlackApiResult.Ok
            when (res) {
                is SlackApiResult.Ok -> {
                    _uiState.update { current ->
                        current.copy(
                            messages = current.messages.map { msg ->
                                if (msg.ts == target.ts) msg.copy(text = newText, edited = true) else msg
                            },
                            threadReplies = current.threadReplies.map { msg ->
                                if (msg.ts == target.ts) msg.copy(text = newText, edited = true) else msg
                            },
                            editingMessage = current.editingMessage.takeUnless { revision == composerRevision && it === target },
                            composerText = if (revision == composerRevision) "" else current.composerText,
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
                    if (chatVisit == visit) loadChannelMessages(accountId, channelId, markRead = false)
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
            if (chatVisit == visit) _uiState.update { it.copy(sendingMessage = false, mutatingMessageTs = null) }
            throw cancelled
        }
    }

    suspend fun confirmDeleteMessage(): Boolean {
        val state = _uiState.value
        val target = state.pendingDeleteMessage ?: return false
        if (currentMessage(target.ts)?.takeIf { it.own && it.user == target.user }?.text != target.text) {
            _uiState.update { it.copy(pendingDeleteMessage = null, errorBanner = "Message changed. Review it again.") }
            return false
        }
        val accountId = state.activeAccount?.accountId ?: return false
        val channelId = state.activeChannelId ?: return false
        if (state.mutatingMessageTs != null) return false
        _uiState.update { it.copy(pendingDeleteMessage = null, mutatingMessageTs = target.ts, errorBanner = null) }
        val visit = chatVisit
        return try {
            val res = api.deleteMessage(accountId, channelId, target.ts)
            if (chatVisit != visit) return res is SlackApiResult.Ok
            when (res) {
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
                    if (chatVisit == visit) loadChannelMessages(accountId, channelId, markRead = false)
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
            if (chatVisit == visit) _uiState.update { it.copy(mutatingMessageTs = null) }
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
        val visit = chatVisit
        val revision = ++composerRevision
        return try {
            val res = api.uploadFile(accountId, channelId, upload, comment = comment, threadTs = threadTs)
            if (chatVisit != visit) return res is SlackApiResult.Ok
            when (res) {
                is SlackApiResult.Ok -> {
                    _uiState.update {
                        it.copy(
                            pendingUpload = it.pendingUpload.takeUnless { pending -> pending === upload },
                            composerText = if (revision == composerRevision) "" else it.composerText,
                            uploadingFile = false,
                            statusMessage = "Uploaded ${res.value.fileName}.",
                            errorBanner = null,
                        )
                    }
                    if (threadTs != null) {
                        loadThreadReplies(accountId, channelId, threadTs)
                    }
                    if (chatVisit == visit) loadChannelMessages(accountId, channelId, markRead = false)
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
            if (chatVisit == visit) _uiState.update { it.copy(uploadingFile = false) }
            throw cancelled
        }
    }

    private fun canDraft(state: SlackUiState): Boolean {
        if (state.activeConversation == null) return false
        return foreground && presence.isResumed && state.isConnected && !state.checkingIdentity &&
            !state.ownerSheetOpen && !state.signingOut && !state.unreachable && !state.loadingMessages &&
            !state.sendingMessage && !state.uploadingFile && state.messageActionTarget == null &&
            state.editingMessage == null && state.mutatingMessageTs == null &&
            state.historyLoaded && (state.activeThreadTs == null || state.repliesLoaded) &&
            !state.hasSensitiveConversation()
    }

    suspend fun generateAiDraftReply(): Boolean {
        val state = _uiState.value
        val conv = state.activeConversation ?: return false
        if (state.draftingReply) return false
        if (!canDraft(state)) {
            if (state.hasSensitiveConversation()) {
                _uiState.update { it.copy(statusMessage = "AI reply draft is withheld on verification threads.") }
            }
            return false
        }
        val activeMessages = if (state.activeThreadTs != null) state.threadReplies else state.messages
        _uiState.update { it.copy(draftingReply = true, errorBanner = null, statusMessage = null) }
        val visit = chatVisit
        val revision = composerRevision
        val request = ++replyDraftRequest
        val res = try {
            api.requestReplyDraft(conv, activeMessages, state.directory)
        } catch (cancelled: CancellationException) {
            if (visit == chatVisit && request == replyDraftRequest) _uiState.update { it.copy(draftingReply = false) }
            throw cancelled
        }
        if (visit != chatVisit || request != replyDraftRequest) return false
        val live = _uiState.value
        if (!live.draftingReply || revision != composerRevision ||
            live.panelVisit !== state.panelVisit || live.activeConversation?.title != conv.title ||
            live.messages != state.messages || live.threadReplies != state.threadReplies || !canDraft(live)
        ) {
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
        val visit = chatVisit
        val res = api.setMuted(accountId, conv.id, nextMuted)
        if (visit != chatVisit) return
        when (res) {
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
        if (currentMessage(ts) == null) return
        val accountId = _uiState.value.activeAccount?.accountId ?: return
        val channelId = _uiState.value.activeChannelId ?: return
        val visit = chatVisit
        val res = api.toggleReaction(accountId, channelId, ts, reactionName, add = !currentlyMine)
        if (visit != chatVisit) return
        when (res) {
            is SlackApiResult.Ok -> {
                loadChannelMessages(accountId, channelId, markRead = false)
                if (visit != chatVisit) return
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
        val panel = _uiState.value.panelVisit
        val accountId = _uiState.value.activeAccount?.accountId ?: return
        val account = accountRevision
        val res = api.findUsers(accountId, query)
        val latest = _uiState.value
        if (account != accountRevision || query != latest.newDmQuery || panel !== latest.panelVisit || !latest.newDmDialogOpen) return
        when (res) {
            is SlackApiResult.Ok -> _uiState.update { state ->
                state.copy(newDmUsers = res.value.filter { SlackTextFormatter.memberLabel(it.id, it.displayName) != null })
            }
            else -> {}
        }
    }

    internal suspend fun resolveVisibleMentions() {
        val origin = _uiState.value
        val account = origin.activeAccount ?: return
        val visit = chatVisit
        fun current(state: SlackUiState) = foreground && presence.isResumed && !state.checkingIdentity &&
            !state.signingOut && !state.ownerSheetOpen && !state.unreachable &&
            state.panelVisit === origin.panelVisit && visit == chatVisit && state.activeAccount == account
        for (id in origin.visibleMentionIds()) {
            val state = _uiState.value
            if (!current(state)) return
            if (id in state.unknownMembers || SlackTextFormatter.namedMember(id, state.directory) != null) continue
            val result = api.findUsers(account.accountId, id)
            if (result is SlackApiResult.Unreachable) return
            if (result !is SlackApiResult.Ok) continue
            val exact = result.value.singleOrNull { it.id == id && SlackTextFormatter.memberLabel(id, it.displayName) != null }
            _uiState.update { latest ->
                when {
                    !current(latest) || SlackTextFormatter.namedMember(id, latest.directory) != null -> latest
                    exact == null -> latest.copy(unknownMembers = latest.unknownMembers + id)
                    else -> latest.copy(directory = latest.directory + (id to exact))
                }
            }
        }
    }

    internal fun showMemberProfile(origin: SlackUiState, person: SlackUser?) {
        _uiState.update { state ->
            when {
                person == null && state.memberProfile === origin.memberProfile -> state.copy(memberProfile = null)
                state !== origin || person == null || !foreground || !presence.isResumed || state.checkingIdentity ||
                    state.signingOut || state.ownerSheetOpen || state.messageActionTarget != null -> state
                SlackTextFormatter.namedMember(person.id, state.directory) != person || person.id !in state.visibleMentionIds() -> state
                else -> state.copy(memberProfile = person.copy())
            }
        }
    }

    suspend fun openDirectWithUser(userId: String, profile: SlackUser? = null) {
        val state = _uiState.value
        val accountId = state.activeAccount?.accountId ?: return
        val person = profile ?: state.newDmUsers.firstOrNull { it.id == userId } ?: state.directory[userId]
        val visit = chatVisit
        fun current() = visit == chatVisit && (profile == null || (
            profile.id == userId && foreground && presence.isResumed && _uiState.value.canMessageProfile(profile)
        ))
        if (!current()) return
        val res = api.openDirect(accountId, userId)
        if (!current()) return
        when (res) {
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
                refreshConversations()
                if (!current()) return
                val known = _uiState.value.conversations.firstOrNull { it.id == channelId }
                if (profile != null && known != null && (known.kind != "direct" || (known.peer != null && known.peer != userId))) {
                    reportError("Slack returned a different conversation.")
                    return
                }
                _uiState.update {
                    it.copy(
                        memberProfile = null,
                        newDmDialogOpen = false,
                        newDmQuery = "",
                        newDmUsers = emptyList(),
                        openedFromConversation = fallbackDm,
                    )
                }
                openConversation(channelId)
            }
            is SlackApiResult.Error -> _uiState.update { it.copy(errorBanner = res.message) }
            is SlackApiResult.Unreachable -> _uiState.update { it.copy(unreachable = true, errorBanner = res.message) }
        }
    }

    suspend fun approveDraft(draft: SlackDraft): Boolean = decideDraft(draft, approve = true)

    suspend fun declineDraft(draft: SlackDraft): Boolean = decideDraft(draft, approve = false)

    private suspend fun decideDraft(draft: SlackDraft, approve: Boolean): Boolean {
        val state = _uiState.value
        if (state.draftBusy || state.openDrafts.none { it === draft } || draft.accountId != state.activeAccountId) return false
        val account = accountRevision
        val request = ++draftRequest
        _uiState.update { it.copy(draftBusy = true) }
        try {
            val result = api.decideDraft(draft, approve)
            if (account != accountRevision || request != draftRequest) return false
            _uiState.update { stateNow ->
                stateNow.copy(draftBusy = false, drafts = stateNow.drafts.filterNot { it.id == draft.id })
            }
            return when (result) {
                is SlackApiResult.Ok -> {
                    refreshDrafts()
                    if (approve && account == accountRevision) refreshConversations()
                    true
                }
                is SlackApiResult.Error -> {
                    _uiState.update { it.copy(errorBanner = result.message) }
                    false
                }
                is SlackApiResult.Unreachable -> {
                    _uiState.update { it.copy(unreachable = true, errorBanner = result.message) }
                    false
                }
            }
        } finally {
            if (account == accountRevision && request == draftRequest && _uiState.value.draftBusy) {
                _uiState.update { it.copy(draftBusy = false) }
            }
        }
    }

    fun setSignOutConfirmOpen(open: Boolean) {
        _uiState.update { it.copy(panelVisit = Any(), signOutConfirmOpen = open) }
    }

    suspend fun signOutActiveWorkspace(expectedRevision: Long = accountRevision): Boolean {
        if (expectedRevision != accountRevision || signingOut == expectedRevision) return false
        val accountId = _uiState.value.activeAccount?.accountId ?: return false
        signingOut = expectedRevision
        _uiState.update { it.copy(signOutConfirmOpen = false, signingOut = true, panelVisit = Any()) }
        try {
            val res = api.signOut(accountId)
            if (accountRevision != expectedRevision) return false
            return when (res) {
                is SlackApiResult.Ok -> {
                    val remaining = _uiState.value.accounts.filterNot { it.accountId == accountId }
                    switchWorkspace(remaining.firstOrNull()?.accountId)
                    _uiState.update { it.copy(accounts = remaining) }
                    presence.clear()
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
            if (signingOut == expectedRevision) {
                signingOut = null
                if (accountRevision == expectedRevision) _uiState.update { it.copy(signingOut = false) }
            }
        }
    }

    private fun canFollowNotice(): Boolean {
        val state = _uiState.value
        return foreground && presence.isResumed && !state.checkingIdentity && !state.loadingAccounts &&
            !state.ownerSheetOpen && !state.signingOut && !state.draftBusy && !state.sendingMessage &&
            !state.uploadingFile && !state.draftingReply && state.mutatingMessageTs == null &&
            state.composerText.isEmpty() && state.editingMessage == null && state.pendingUpload == null
    }

    internal suspend fun openNotice(accountId: String?, channel: String?, thread: String?): Boolean {
        if (!canFollowNotice()) return false
        val workspace = _uiState.value.accounts.singleOrNull { it.accountId == accountId }
        if (workspace == null || channel == null) {
            val list = Any()
            closeConversation(list)
            return canFollowNotice() && _uiState.value.panelVisit === list
        }
        if (_uiState.value.activeAccountId != workspace.accountId) {
            val selection = Any()
            selectWorkspace(workspace.accountId, selection)
            if (_uiState.value.panelVisit !== selection || !canFollowNotice()) return false
        }
        if (_uiState.value.activeAccount != workspace) return false
        val chat = Any()
        openConversation(channel, panelVisit = chat)
        val opened = _uiState.value
        if (opened.panelVisit !== chat || opened.activeAccount != workspace || opened.activeChannelId != channel ||
            !canFollowNotice()
        ) return false
        if (!opened.historyLoaded) {
            closeConversation()
            return false
        }
        if (thread == null) return true
        val replies = Any()
        openThread(thread, replies, opened)
        val current = _uiState.value
        return current.panelVisit === replies && current.activeAccount == workspace && current.activeChannelId == channel &&
            current.activeThreadTs == thread && current.repliesLoaded && canFollowNotice()
    }

    suspend fun handleDeepLink(link: ParsedSlackIntent.DeepLink) {
        if (!link.teamId.isNullOrBlank()) {
            val matching = _uiState.value.accounts.firstOrNull {
                it.teamId == link.teamId || it.accountId == link.teamId
            }
            if (matching == null) return
            selectWorkspace(matching.accountId)
            if (_uiState.value.activeAccountId != matching.accountId) return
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
        if (_uiState.value.draftBusy) return
        val account = accountRevision
        val request = ++draftRequest
        val res = api.listDrafts()
        if (account != accountRevision || request != draftRequest) return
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

    private suspend fun resolveUnresolvedDirectPeers(accountId: String, revision: Long, request: Long) {
        val snapshot = _uiState.value
        if (snapshot.activeAccount?.accountId != accountId) return
        val attempted = attemptedPeerLookups
        val unresolvedPeers = snapshot.conversations
            .asSequence()
            .mapNotNull { conversation ->
                SlackTextFormatter.unresolvedPeerId(conversation) ?: conversation.peer?.takeIf { peer ->
                    conversation.kind == "direct" && SlackTextFormatter.isLookupableSlackMemberId(peer) &&
                        SlackAvatarResolver.safeAvatarUrl(conversation.peerImage) == null &&
                        SlackTextFormatter.knownSystemUserName(peer) == null && peer != snapshot.activeAccount?.userId
                }
            }
            .distinct()
            .filter { peerId -> peerId !in snapshot.directory && peerId !in attempted }
            .take(MAX_PEER_LOOKUPS_PER_REFRESH)
            .toList()
        if (unresolvedPeers.isEmpty()) return

        val resolved = linkedMapOf<String, SlackUser>()
        for (peerId in unresolvedPeers) {
            val result = api.findUsers(accountId, peerId)
            if (accountRevision != revision || request != listRequest) return
            when (result) {
                is SlackApiResult.Ok -> {
                    if (attempted.size < MAX_ATTEMPTED_PEER_CACHE) {
                        attempted.add(peerId)
                    }
                    val exact = result.value.firstOrNull { it.id == peerId }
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
        if (!presence.isResumed || accountId != _uiState.value.activeAccountId || channelId != _uiState.value.activeChannelId) return
        val visit = chatVisit
        val request = ++historyRequest
        if (markRead) visitToMarkRead = visit
        if (!isBackgroundPoll) {
            _uiState.update { it.copy(loadingMessages = true) }
        }
        val res = api.getHistory(accountId, channelId)
        if (res is SlackApiResult.Ok && (visit != chatVisit || !presence.isResumed)) presence.renew(force = true)
        if (visit != chatVisit || request != historyRequest) return
        when (res) {
            is SlackApiResult.Ok -> {
                val msgs = res.value
                _uiState.update { current ->
                    current.copy(
                        messages = msgs,
                        draftingReply = current.draftingReply && current.messages == msgs,
                        historyLoaded = true,
                        loadingMessages = false,
                        errorBanner = if (isBackgroundPoll && !current.unreachable) current.errorBanner else null,
                    )
                }
                val newestTs = msgs.lastOrNull()?.ts
                if (visitToMarkRead == visit && presence.isResumed && !newestTs.isNullOrBlank()) {
                    visitToMarkRead = null
                    val list = listRequest
                    val marked = api.markRead(accountId, channelId, newestTs)
                    if (marked !is SlackApiResult.Ok || visit != chatVisit || request != historyRequest || list != listRequest) return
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
        val snapshot = _uiState.value
        if (!presence.isResumed || snapshot.panelVisit !== visit || snapshot.activeAccount?.accountId != accountId ||
            snapshot.activeChannelId != channelId || snapshot.activeThreadTs != threadTs
        ) return
        val chat = chatVisit
        val request = ++replyRequest
        val res = api.getReplies(accountId, channelId, threadTs)
        if (res is SlackApiResult.Ok && (chat != chatVisit || !presence.isResumed)) presence.renew(force = true)
        if (chat != chatVisit || request != replyRequest || !presence.isResumed) return
        _uiState.update { current ->
            if (current.panelVisit !== visit || current.activeAccount?.accountId != accountId ||
                current.activeChannelId != channelId || current.activeThreadTs != threadTs
            ) return@update current
            when (res) {
                is SlackApiResult.Ok -> current.copy(
                    threadReplies = res.value,
                    draftingReply = current.draftingReply && current.threadReplies == res.value,
                    repliesLoaded = true,
                )
                is SlackApiResult.Error -> current.copy(repliesLoaded = false, errorBanner = res.message)
                is SlackApiResult.Unreachable -> current.copy(repliesLoaded = false, unreachable = true, errorBanner = res.message)
            }
        }
    }

    companion object {
        const val DEFAULT_OAUTH_TTL_MS = 10 * 60_000L
        const val OAUTH_EXPIRED_MESSAGE = "Slack sign-in expired. Tap Connect workspace to try again."
        private const val SEARCH_TYPING_PAUSE_MS = 300L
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
            messages.any { message ->
                OtpRedactionGuard.containsCredential(message.userName) ||
                    message.files.any { OtpRedactionGuard.containsCredential(it.displayName) }
            } || OtpRedactionGuard.looksLikeSensitiveThread(channelId, messages.map { it.text })
    }
}

object SlackContextBuilder {
    fun fromState(state: SlackUiState): ForegroundContextSnapshot {
        if (state.ownerSheetOpen) {
            return ForegroundContextSnapshot(
                view = "slack",
                route = "/slack/private",
                screen = "private",
                summary = "Slack",
                sensitive = true,
            )
        }
        if (state.activeAccount == null || state.isOAuthInProgress) {
            return ForegroundContextSnapshot(
                view = "slack",
                route = "/slack/auth",
                screen = "auth",
                summary = "Slack workspace sign-in",
                sensitive = true,
            )
        }
        if (!state.canOfferScreen()) {
            return ForegroundContextSnapshot(view = "slack", route = "/slack", screen = "private", sensitive = true)
        }
        if (state.activeChannelId == null) {
            return ForegroundContextSnapshot(view = "slack", route = "/slack", screen = "channels", summary = "Slack conversations")
        }
        val thread = state.activeThreadTs != null
        return ForegroundContextSnapshot(
            view = "slack",
            route = "/slack/channel",
            screen = if (thread) "thread" else "conversation",
            summary = if (thread) "Slack thread" else "Slack conversation",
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
        val path = target.pathSegments
        val listNotice = verified.uri == "alpha://slack/list"
        if (listNotice || (firstLower == "conversations" && path.size >= 3)) {
            if (verified.payload != null || path.size > 4 || verified.uri != "alpha://slack/${path.joinToString("/")}") {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                return false
            }
            val opened = store.openNotice(path.getOrNull(1), path.getOrNull(2), path.getOrNull(3))
            if (opened) verified.reply(true, """{"view":"slack"}""", null)
            else verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
            return opened
        }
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
            if (!store.runSearch()) {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                return false
            }
        } else if (store.uiState.value.isConnected && (firstLower == "list" || firstLower == "inbox")) {
            store.closeConversation()
        }
        verified.reply(true, """{"view":"slack"}""", null)
        return true
    }
}

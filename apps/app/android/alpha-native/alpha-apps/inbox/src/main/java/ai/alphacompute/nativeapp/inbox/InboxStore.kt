package ai.alphacompute.nativeapp.inbox

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.AlphaContextContract
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class InboxStore(
    private val cloudClient: InboxCloudClient,
    private val cache: InboxCachePersistence,
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
) {
    private val _uiState: MutableStateFlow<InboxUiState>
    private var accessRead = 0L
    private var mailbox = 0L
    private var listRead = 0L
    private var threadRead = 0L
    private var sendAttempt = 0L

    init {
        val cachedAccounts = cache.loadAccounts().filter { it.canRead }
        val firstAccountId = cachedAccounts.firstOrNull()?.connectionId
        val cachedMessages = if (firstAccountId != null) {
            cache.loadFolderMessages(firstAccountId, MailFolder.INBOX)
        } else {
            emptyList()
        }
        val initialStatus = when {
            cachedAccounts.isNotEmpty() -> InboxConnectionStatus.OFFLINE_CACHE
            else -> InboxConnectionStatus.LOADING
        }
        _uiState = MutableStateFlow(
            InboxUiState(
                connectionStatus = initialStatus,
                accounts = cachedAccounts,
                activeAccountId = firstAccountId,
                messages = cachedMessages,
            ),
        )
    }

    val uiState: StateFlow<InboxUiState> = _uiState.asStateFlow()

    fun readSettingsImages(allowed: Boolean) {
        _uiState.update { it.copy(loadRemoteImages = allowed) }
    }

    fun showImages(messageId: String) {
        _uiState.update { state ->
            val fromGmail = state.threadMessages.any { it.summary.id == messageId && it.bodyHtml != null }
            if (fromGmail) state.copy(shownImageMessageIds = state.shownImageMessageIds + messageId) else state
        }
    }

    fun clearStatusNotice() {
        _uiState.update { it.copy(statusNotice = null) }
    }

    fun consumePendingAuthUrl() {
        _uiState.update { it.copy(pendingAuthUrl = null) }
    }

    fun updateSearchQuery(query: String) {
        if (query == _uiState.value.searchQuery) return
        listRead++
        _uiState.update { it.copy(searchQuery = query, isLoadingList = false, nextPageToken = null) }
    }

    fun toggleUnreadOnly() {
        listRead++
        _uiState.update { it.copy(unreadOnly = !it.unreadOnly, isLoadingList = false, nextPageToken = null) }
    }

    private fun switchMailbox(
        accounts: List<GoogleMailAccount>,
        chosen: GoogleMailAccount?,
        status: InboxConnectionStatus,
    ) {
        mailbox++
        listRead++
        threadRead++
        sendAttempt++
        val previous = _uiState.value
        _uiState.value = InboxUiState(
            accounts = accounts,
            activeAccountId = chosen?.connectionId,
            connectionStatus = status,
            folder = previous.folder,
            messages = chosen?.let { cache.loadFolderMessages(it.connectionId, previous.folder) }.orEmpty(),
            loadRemoteImages = previous.loadRemoteImages,
            composeDraft = previous.composeDraft.takeIf { previous.activeAccountId == null && chosen != null },
        )
    }

    private fun revokeAccess(): Boolean {
        accessRead++
        cache.clearAll()
        switchMailbox(emptyList(), null, InboxConnectionStatus.REAUTH_REQUIRED)
        _uiState.update { it.copy(statusNotice = "Reconnect your Google account to sync mail") }
        return false
    }

    suspend fun refreshAll(): Boolean {
        val request = ++accessRead
        _uiState.update { it.copy(isLoadingList = true) }
        val result = cloudClient.fetchAccounts()
        if (request != accessRead) return false
        return when (result) {
            is CloudCallResult.Ok -> {
                val accounts = result.value.filter { it.canRead }
                val previous = _uiState.value
                val chosen = accounts.firstOrNull { it.connectionId == previous.activeAccountId } ?: accounts.firstOrNull()
                if (previous.accounts.any { it !in accounts }) cache.clearAll()
                cache.saveAccounts(accounts)
                if (chosen == null) {
                    switchMailbox(emptyList(), null, InboxConnectionStatus.UNLINKED)
                    true
                } else {
                    if (chosen != previous.activeAccount) {
                        switchMailbox(accounts, chosen, InboxConnectionStatus.CONNECTED)
                    } else {
                        _uiState.update { it.copy(accounts = accounts, connectionStatus = InboxConnectionStatus.CONNECTED) }
                    }
                    refreshFolderList()
                }
            }
            is CloudCallResult.ReauthRequired -> revokeAccess()
            is CloudCallResult.Offline, is CloudCallResult.Failed -> {
                _uiState.update { state ->
                    state.copy(
                        connectionStatus = if (state.activeAccount == null) {
                            InboxConnectionStatus.UNLINKED
                        } else {
                            InboxConnectionStatus.OFFLINE_CACHE
                        },
                        isLoadingList = false,
                        statusNotice = (result as? CloudCallResult.Failed)?.reason,
                    )
                }
                false
            }
        }
    }

    suspend fun selectAccount(connectionId: String) {
        val state = _uiState.value
        if (state.activeAccountId == connectionId) return
        val chosen = state.accounts.firstOrNull { it.connectionId == connectionId && it.canRead } ?: return
        switchMailbox(state.accounts, chosen, state.connectionStatus)
        refreshFolderList()
    }

    suspend fun selectFolder(folder: MailFolder) {
        threadRead++
        val accountId = _uiState.value.activeAccountId
        val cached = if (accountId != null) cache.loadFolderMessages(accountId, folder) else emptyList()
        _uiState.update {
            it.copy(
                folder = folder,
                unreadOnly = if (folder == MailFolder.INBOX) it.unreadOnly else false,
                selectedMessageId = null,
                threadMessages = emptyList(),
                shownImageMessageIds = emptySet(),
                isLoadingThread = false,
                messages = cached,
                nextPageToken = null,
            )
        }
        if (accountId != null) {
            refreshFolderList()
        }
    }

    suspend fun submitSearch() {
        if (_uiState.value.activeAccountId != null) {
            refreshFolderList()
        }
    }

    suspend fun refreshFolderList(loadMore: Boolean = false): Boolean {
        val state = _uiState.value
        val account = state.activeAccount ?: return false
        val pageToken = if (loadMore) state.nextPageToken else null
        if (loadMore && pageToken.isNullOrBlank()) return false

        _uiState.update { it.copy(isLoadingList = true) }
        val query = MailTextUtils.buildSearchQuery(state.folder, state.searchQuery, state.unreadOnly)
        val request = ++listRead
        val res = cloudClient.searchMail(account.connectionId, query, maxResults = 25, pageToken = pageToken)
        if (request != listRead) return false
        return when (res) {
            is CloudCallResult.Ok -> {
                val combined = if (loadMore) {
                    val existingIds = state.messages.map { it.id }.toSet()
                    state.messages + res.value.messages.filterNot { it.id in existingIds }
                } else {
                    res.value.messages
                }
                if (state.searchQuery.isBlank() && !state.unreadOnly) {
                    cache.saveFolderMessages(account.connectionId, state.folder, combined)
                }
                _uiState.update {
                    it.copy(
                        connectionStatus = InboxConnectionStatus.CONNECTED,
                        messages = combined,
                        nextPageToken = res.value.nextPageToken,
                        isLoadingList = false,
                        lastSyncedAtMs = nowProvider(),
                    )
                }
                true
            }
            is CloudCallResult.ReauthRequired -> revokeAccess()
            is CloudCallResult.Offline -> {
                val cached = cache.loadFolderMessages(account.connectionId, state.folder)
                _uiState.update {
                    it.copy(
                        connectionStatus = InboxConnectionStatus.OFFLINE_CACHE,
                        messages = if (it.messages.isEmpty()) cached else it.messages,
                        isLoadingList = false,
                    )
                }
                false
            }
            is CloudCallResult.Failed -> {
                _uiState.update {
                    it.copy(
                        isLoadingList = false,
                        statusNotice = res.reason,
                    )
                }
                false
            }
        }
    }

    suspend fun openMessage(messageId: String): Boolean {
        val state = _uiState.value
        val account = state.activeAccount ?: return false
        val summary = state.messages.firstOrNull { it.id == messageId } ?: return false

        val cachedBody = cache.loadMessageBody(account.connectionId, messageId)
        val initialMessages = if (cachedBody != null) {
            listOf(
                MailFullMessage(
                    summary = summary,
                    bodyText = cachedBody.first,
                    attachments = cachedBody.second,
                ),
            )
        } else {
            emptyList()
        }

        _uiState.update {
            it.copy(
                selectedMessageId = messageId,
                threadMessages = initialMessages,
                shownImageMessageIds = emptySet(),
                isLoadingThread = true,
            )
        }

        val request = ++threadRead
        val res = cloudClient.readThreadOrMessage(account.connectionId, summary.id, summary.threadId)
        if (request != threadRead || _uiState.value.selectedMessageId != messageId) return false
        when (res) {
            is CloudCallResult.Ok -> {
                res.value.forEach { full ->
                    cache.saveMessageBody(
                        accountId = account.connectionId,
                        messageId = full.summary.id,
                        bodyText = full.bodyText,
                        attachments = full.attachments,
                    )
                }
                _uiState.update {
                    it.copy(
                        threadMessages = res.value,
                        isLoadingThread = false,
                    )
                }
                if (summary.isUnread && account.canModify) {
                    markReadState(messageId, unread = false, silent = true)
                }
                return true
            }
            is CloudCallResult.ReauthRequired -> return revokeAccess()
            is CloudCallResult.Offline -> {
                val fallback = if (initialMessages.isNotEmpty()) {
                    initialMessages
                } else {
                    listOf(MailFullMessage(summary = summary, bodyText = summary.snippet))
                }
                _uiState.update {
                    it.copy(
                        connectionStatus = InboxConnectionStatus.OFFLINE_CACHE,
                        threadMessages = fallback,
                        isLoadingThread = false,
                    )
                }
                return false
            }
            is CloudCallResult.Failed -> {
                _uiState.update {
                    it.copy(
                        isLoadingThread = false,
                        statusNotice = res.reason,
                    )
                }
                return false
            }
        }
    }

    fun closeMessage() {
        threadRead++
        _uiState.update {
            it.copy(
                selectedMessageId = null,
                threadMessages = emptyList(),
                shownImageMessageIds = emptySet(),
                isLoadingThread = false,
            )
        }
    }

    private enum class LabelChange(val wire: String, val notice: String? = null) {
        STAR("star"), UNSTAR("unstar"), ARCHIVE("archive", "Archived conversation"), TRASH("trash", "Moved to Trash"),
        READ("mark-read", "Marked read"), UNREAD("mark-unread", "Marked unread"),
    }

    suspend fun toggleStar(messageId: String): Boolean {
        val target = message(messageId) ?: return false
        return relabel(target, if (target.isStarred) LabelChange.UNSTAR else LabelChange.STAR)
    }

    suspend fun archiveMessage(messageId: String): Boolean =
        message(messageId)?.let { relabel(it, LabelChange.ARCHIVE) } ?: false

    suspend fun trashMessage(messageId: String): Boolean =
        message(messageId)?.let { relabel(it, LabelChange.TRASH) } ?: false

    suspend fun markReadState(messageId: String, unread: Boolean, silent: Boolean = false): Boolean =
        message(messageId)?.let { relabel(it, if (unread) LabelChange.UNREAD else LabelChange.READ, silent) } ?: false

    private fun message(id: String): MailSummary? {
        val state = _uiState.value
        return state.messages.firstOrNull { it.id == id }
            ?: state.threadMessages.firstOrNull { it.summary.id == id }?.summary
    }

    private suspend fun relabel(target: MailSummary, kind: LabelChange, silent: Boolean = false): Boolean {
        val state = _uiState.value
        val account = state.activeAccount ?: return false
        if (!account.canModify || state.isOperating || state.connectionStatus != InboxConnectionStatus.CONNECTED) {
            if (!silent) _uiState.update { it.copy(statusNotice = "Mailbox changes are unavailable") }
            return false
        }
        val visit = mailbox
        _uiState.update { it.copy(isOperating = true) }
        val res = cloudClient.relabelMessage(account.connectionId, kind.wire, target.id, target.historyId.orEmpty()) {
            mailbox == visit && message(target.id) == target
        }
        if (mailbox != visit) return false
        _uiState.update { it.copy(isOperating = false) }
        if (res !is CloudCallResult.Ok) {
            if (!silent || res is CloudCallResult.ReauthRequired) handleOperationFailure(res)
            return false
        }
        if (state.folder != _uiState.value.folder || message(target.id) != target) return true
        val remove = kind == LabelChange.TRASH || (kind == LabelChange.ARCHIVE && state.folder == MailFolder.INBOX)
        if (remove) {
            _uiState.update { it.copy(messages = it.messages.filterNot { row -> row.id == target.id }) }
        } else {
            updateMessageInState(target.id) { msg ->
                when (kind) {
                    LabelChange.READ -> msg.copy(isUnread = false, labels = msg.labels - "UNREAD")
                    LabelChange.UNREAD -> msg.copy(isUnread = true, labels = (msg.labels + "UNREAD").distinct())
                    LabelChange.STAR -> msg.copy(isStarred = true, labels = (msg.labels + "STARRED").distinct())
                    LabelChange.UNSTAR -> msg.copy(isStarred = false, labels = msg.labels - "STARRED")
                    LabelChange.ARCHIVE -> msg.copy(labels = msg.labels - "INBOX")
                    LabelChange.TRASH -> msg
                }
            }
        }
        if (kind == LabelChange.TRASH || kind == LabelChange.ARCHIVE) {
            if (_uiState.value.selectedMessageId == target.id) closeMessage()
        }
        if (!silent && kind.notice != null) _uiState.update { it.copy(statusNotice = kind.notice) }
        persistCurrentFolderCache()
        return true
    }

    fun openCompose(initial: ComposeDraft = ComposeDraft()) {
        sendAttempt++
        _uiState.update { it.copy(composeDraft = initial, isSending = false) }
    }

    fun openReply(message: MailSummary, replyAll: Boolean = false) {
        if (this.message(message.id) != message) return
        sendAttempt++
        val myEmail = _uiState.value.activeAccount?.email?.lowercase().orEmpty()
        val senderEmail = MailTextUtils.extractEmailAddress(message.from) ?: message.from
        val replySubject = if (message.subject.startsWith("Re:", ignoreCase = true)) {
            message.subject
        } else {
            "Re: ${message.subject}"
        }
        val ccList = if (replyAll) {
            (message.to + message.cc)
                .mapNotNull { MailTextUtils.extractEmailAddress(it) }
                .filter { !it.equals(myEmail, ignoreCase = true) && !it.equals(senderEmail, ignoreCase = true) }
                .distinct()
        } else {
            emptyList()
        }
        _uiState.update {
            it.copy(
                isSending = false,
                composeDraft = ComposeDraft(
                    mode = if (replyAll) ComposeMode.REPLY_ALL else ComposeMode.REPLY,
                    toText = senderEmail,
                    ccText = ccList.joinToString(", "),
                    subject = replySubject,
                    bodyText = "",
                    replyMessageId = message.id,
                    replySenderDisplay = MailTextUtils.senderDisplayName(message.from),
                ),
            )
        }
    }

    fun updateComposeDraft(transform: (ComposeDraft) -> ComposeDraft) {
        _uiState.update { state ->
            val current = state.composeDraft ?: return@update state
            state.copy(composeDraft = transform(current))
        }
    }

    fun closeCompose() {
        sendAttempt++
        _uiState.update { it.copy(composeDraft = null, isSending = false) }
    }

    suspend fun sendCurrentDraft(): Boolean {
        val state = _uiState.value
        val draft = state.composeDraft ?: return false
        if (state.isSending) return false
        val account = state.activeAccount
        if (account?.canSend != true || state.connectionStatus != InboxConnectionStatus.CONNECTED) {
            _uiState.update { it.copy(statusNotice = "Connect a Google account to send mail") }
            return false
        }
        val toList = MailTextUtils.parseAddressList(draft.toText)
        val ccList = MailTextUtils.parseAddressList(draft.ccText)
        val bccList = MailTextUtils.parseAddressList(draft.bccText)
        if (toList.isEmpty()) {
            _uiState.update { it.copy(statusNotice = "Enter at least one valid recipient email") }
            return false
        }
        val attempt = ++sendAttempt
        _uiState.update { it.copy(isSending = true) }
        val res = cloudClient.sendMessage(
            grantId = account.connectionId,
            mode = draft.mode,
            to = toList,
            cc = ccList,
            bcc = bccList,
            subject = draft.subject.trim(),
            bodyText = draft.bodyText,
            replyMessageId = draft.replyMessageId,
        ) { attempt == sendAttempt && _uiState.value.composeDraft === draft }
        if (attempt != sendAttempt) return false
        if (res is CloudCallResult.ReauthRequired) return revokeAccess()
        if (_uiState.value.composeDraft !== draft) {
            _uiState.update { it.copy(isSending = false) }
            return res is CloudCallResult.Ok
        }
        return when (res) {
            is CloudCallResult.Ok -> {
                _uiState.update {
                    it.copy(
                        composeDraft = null,
                        isSending = false,
                        statusNotice = "Message sent",
                    )
                }
                true
            }
            else -> {
                _uiState.update { it.copy(isSending = false) }
                handleOperationFailure(res)
                false
            }
        }
    }

    suspend fun startGoogleConnect(): String? {
        return when (val res = cloudClient.initiateGoogleConnect()) {
            is CloudCallResult.Ok -> {
                _uiState.update { it.copy(pendingAuthUrl = res.value) }
                res.value
            }
            else -> {
                handleOperationFailure(res)
                null
            }
        }
    }

    private fun updateMessageInState(messageId: String, transform: (MailSummary) -> MailSummary) {
        _uiState.update { state ->
            state.copy(
                messages = state.messages.map { if (it.id == messageId) transform(it) else it },
                threadMessages = state.threadMessages.map { full ->
                    if (full.summary.id == messageId) full.copy(summary = transform(full.summary)) else full
                },
            )
        }
    }

    private fun persistCurrentFolderCache() {
        val state = _uiState.value
        val accountId = state.activeAccountId ?: return
        if (state.searchQuery.isBlank() && !state.unreadOnly) {
            cache.saveFolderMessages(accountId, state.folder, state.messages)
        }
    }

    private fun handleOperationFailure(result: CloudCallResult<*>) {
        val message = when (result) {
            is CloudCallResult.ReauthRequired -> {
                revokeAccess()
                return
            }
            is CloudCallResult.Offline -> "Offline: connect to network to complete"
            is CloudCallResult.Failed -> result.reason
            is CloudCallResult.Ok -> return
        }
        _uiState.update { it.copy(statusNotice = message) }
    }
}

object InboxContextBuilder {
    fun fromState(state: InboxUiState): ForegroundContextSnapshot {
        val draft = state.composeDraft
        if (draft != null) {
            return ForegroundContextSnapshot(
                view = "inbox",
                route = "/inbox/compose",
                screen = "inbox-compose",
                summary = AlphaContextContract.sanitizeSummary(
                    "${draft.mode.title}: ${draft.subject.ifBlank { "New email" }}",
                ),
                metadata = buildMap {
                    put("mode", draft.mode.wire)
                    state.activeAccount?.email?.let { put("account", it) }
                },
            )
        }
        val selectedId = state.selectedMessageId
        if (selectedId != null) {
            val summary = state.threadMessages.lastOrNull()?.summary
                ?: state.messages.firstOrNull { it.id == selectedId }
            val sender = summary?.let { MailTextUtils.senderDisplayName(it.from) }.orEmpty()
            val subject = summary?.subject.orEmpty()
            return ForegroundContextSnapshot(
                view = "inbox",
                route = "/inbox/message/$selectedId",
                screen = "inbox-message",
                focusedEntityId = selectedId,
                summary = AlphaContextContract.sanitizeSummary("Reading email from $sender: $subject"),
                metadata = buildMap {
                    put("folder", state.folder.name.lowercase())
                    put("threadCount", state.threadMessages.size.toString())
                    state.activeAccount?.email?.let { put("account", it) }
                },
            )
        }
        return ForegroundContextSnapshot(
            view = "inbox",
            route = "/inbox/${state.folder.name.lowercase()}",
            screen = "inbox-list",
            summary = AlphaContextContract.sanitizeSummary(
                "Inbox (${state.folder.label}): ${state.visibleMessages.size} shown, ${state.unreadCount} unread",
            ),
            metadata = buildMap {
                put("folder", state.folder.name.lowercase())
                put("unreadCount", state.unreadCount.toString())
                put("connectionStatus", state.connectionStatus.name.lowercase())
                state.activeAccount?.email?.let { put("account", it) }
            },
        )
    }
}

object InboxAgentOpenHandler {
    fun apply(store: InboxStore, verified: VerifiedAgentOpen, onOpenMessage: (String) -> Unit): Boolean {
        val target = verified.parseTarget()
        if (target == null || !AlphaAgentOpenRouter.hostMatchesView(target.host, "inbox")) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        when (target.firstSegment()?.lowercase()) {
            "compose", "new" -> {
                val draft = ComposeDraft(
                    mode = ComposeMode.COMPOSE,
                    toText = target.queryOrPayload("to").orEmpty(),
                    ccText = target.queryOrPayload("cc").orEmpty(),
                    subject = target.queryOrPayload("subject").orEmpty(),
                    bodyText = target.queryOrPayload("body").orEmpty(),
                )
                store.openCompose(draft)
                verified.reply(true, """{"screen":"inbox-compose"}""")
                return true
            }
            "search" -> {
                val q = target.queryOrPayload("q", "query").orEmpty()
                store.closeCompose()
                store.closeMessage()
                store.updateSearchQuery(q)
                verified.reply(true, """{"query":"${BinderJsonCodec.escape(q)}"}""")
                return true
            }
            "message" -> {
                val msgId = target.secondSegment()
                if (msgId.isNullOrBlank()) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                    return false
                }
                onOpenMessage(msgId)
                verified.reply(true, """{"messageId":"${BinderJsonCodec.escape(msgId)}"}""")
                return true
            }
            else -> {
                store.closeCompose()
                store.closeMessage()
                verified.reply(true, """{"screen":"inbox-list"}""")
                return true
            }
        }
    }
}

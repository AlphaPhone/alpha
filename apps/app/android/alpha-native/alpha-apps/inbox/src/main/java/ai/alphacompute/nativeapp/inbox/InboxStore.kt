package ai.alphacompute.nativeapp.inbox

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.AlphaContextContract
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class InboxStore(
    private val cloudClient: InboxCloudClient,
    private val cache: InboxCachePersistence,
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val attachmentSink: InboxAttachmentSink? = null,
) {
    private val _uiState: MutableStateFlow<InboxUiState>
    private var undoSeq: Long = 0L

    init {
        val cachedAccounts = cache.loadAccounts()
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

    private class ListRead
    private var currentRead: ListRead? = null

    private fun beginListRead(): ListRead {
        val read = ListRead()
        currentRead = read
        _uiState.update { it.copy(isLoadingList = true) }
        return read
    }

    internal fun invalidateListRead() {
        if (_uiState.value.activeAccountId == null) return
        currentRead = null
        _uiState.update { if (it.isLoadingList) it.copy(isLoadingList = false) else it }
    }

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

    fun clearPendingUndo(actionId: Long? = null) {
        _uiState.update { state ->
            val current = state.pendingUndo ?: return@update state
            if (actionId == null || current.id == actionId) {
                state.copy(pendingUndo = null)
            } else {
                state
            }
        }
    }

    fun consumePendingAuthUrl() {
        _uiState.update { it.copy(pendingAuthUrl = null) }
    }

    fun setSearchOpen(open: Boolean) {
        if (!open) updateSearchQuery("")
        _uiState.update { it.copy(searchOpen = open) }
    }

    fun setMenuOpen(open: Boolean) {
        _uiState.update { it.copy(menuOpen = open) }
    }

    fun updateSearchQuery(query: String) {
        if (_uiState.value.searchQuery == query) return
        invalidateListRead()
        _uiState.update { it.copy(searchQuery = query, nextPageToken = null) }
    }

    fun toggleUnreadOnly() {
        invalidateListRead()
        _uiState.update { it.copy(unreadOnly = !it.unreadOnly, nextPageToken = null) }
    }

    suspend fun refreshAll(): Boolean {
        val read = beginListRead()
        val accResult = cloudClient.fetchAccounts()
        if (read !== currentRead) return false
        return when (accResult) {
            is CloudCallResult.Ok -> {
                val connected = accResult.value.filter { it.connected }
                cache.saveAccounts(connected)
                if (connected.isEmpty()) {
                    _uiState.update {
                        it.copy(
                            connectionStatus = InboxConnectionStatus.UNLINKED,
                            accounts = emptyList(),
                            activeAccountId = null,
                            pendingUndo = null,
                            messages = emptyList(),
                            nextPageToken = null,
                            isLoadingThread = false,
                            shownImageMessageIds = emptySet(),
                            selectedMessageId = null,
                            threadMessages = emptyList(),
                            isLoadingList = false,
                        )
                    }
                    true
                } else {
                    val chosenId = _uiState.value.activeAccountId
                        ?.takeIf { id -> connected.any { it.connectionId == id } }
                        ?: connected.first().connectionId
                    val previous = _uiState.value
                    val initialSender = if (previous.composeDraft != null && previous.activeAccountId == null) {
                        connected.singleOrNull()?.connectionId
                    } else null
                    val connectedState = previous.copy(
                        connectionStatus = InboxConnectionStatus.CONNECTED,
                        accounts = connected,
                        composeAccountId = previous.composeAccountId ?: initialSender,
                    )
                    _uiState.value = if (chosenId == previous.activeAccountId) connectedState else connectedState.forAccount(chosenId)
                    refreshFolderList()
                }
            }
            is CloudCallResult.ReauthRequired -> {
                _uiState.update {
                    it.copy(
                        connectionStatus = InboxConnectionStatus.REAUTH_REQUIRED,
                        isLoadingList = false,
                        statusNotice = "Reconnect your Google account to sync mail",
                    )
                }
                false
            }
            is CloudCallResult.Offline -> {
                val cachedAccounts = cache.loadAccounts()
                val previous = _uiState.value
                val chosenId = previous.activeAccountId ?: cachedAccounts.firstOrNull()?.connectionId
                val initialSender = if (previous.composeDraft != null && previous.activeAccountId == null) {
                    cachedAccounts.singleOrNull()?.connectionId
                } else null
                val cachedList = if (chosenId != null) {
                    cache.loadFolderMessages(chosenId, previous.folder)
                } else {
                    emptyList()
                }
                _uiState.update {
                    it.copy(
                        connectionStatus = if (cachedAccounts.isNotEmpty()) {
                            InboxConnectionStatus.OFFLINE_CACHE
                        } else {
                            InboxConnectionStatus.UNLINKED
                        },
                        accounts = cachedAccounts,
                        activeAccountId = chosenId,
                        composeAccountId = it.composeAccountId ?: initialSender,
                        messages = if (it.messages.isEmpty()) cachedList else it.messages,
                        isLoadingList = false,
                    )
                }
                false
            }
            is CloudCallResult.Failed -> {
                _uiState.update {
                    it.copy(
                        connectionStatus = if (it.accounts.isNotEmpty()) {
                            InboxConnectionStatus.OFFLINE_CACHE
                        } else {
                            InboxConnectionStatus.UNLINKED
                        },
                        isLoadingList = false,
                        statusNotice = accResult.reason,
                    )
                }
                false
            }
        }
    }

    private fun InboxUiState.forAccount(connectionId: String) = copy(
        activeAccountId = connectionId,
        selectedMessageId = null,
        threadMessages = emptyList(),
        isLoadingThread = false,
        shownImageMessageIds = emptySet(),
        pendingUndo = null,
        messages = cache.loadFolderMessages(connectionId, folder),
        nextPageToken = null,
    )

    suspend fun selectAccount(connectionId: String) {
        val state = _uiState.value
        val bindUnassignedCompose = state.composeDraft != null && state.composeAccountId == null && !state.isSending
        if ((state.activeAccountId == connectionId && !bindUnassignedCompose) || state.accounts.none { it.connectionId == connectionId }) return
        val next = if (state.activeAccountId == connectionId) state else state.forAccount(connectionId)
        _uiState.value = if (bindUnassignedCompose) next.copy(composeAccountId = connectionId, statusNotice = null) else next
        if (state.activeAccountId != connectionId) refreshFolderList()
    }

    suspend fun selectFolder(folder: MailFolder): Boolean {
        val accountId = _uiState.value.activeAccountId
        val cached = if (accountId != null) cache.loadFolderMessages(accountId, folder) else emptyList()
        _uiState.update {
            it.copy(
                folder = folder,
                unreadOnly = if (folder == MailFolder.INBOX) it.unreadOnly else false,
                selectedMessageId = null,
                threadMessages = emptyList(),
                isLoadingThread = false,
                messages = cached,
                nextPageToken = null,
            )
        }
        return refreshFolderList()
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

        val read = beginListRead()
        val res = if (state.folder == MailFolder.DRAFTS && state.searchQuery.isBlank() && !state.unreadOnly) {
            cloudClient.fetchDrafts(account.connectionId, pageToken = pageToken)
        } else {
            val query = MailTextUtils.buildSearchQuery(state.folder, state.searchQuery, state.unreadOnly)
            cloudClient.searchMail(account.connectionId, query, maxResults = 25, pageToken = pageToken)
        }
        if (read !== currentRead) return false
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
            is CloudCallResult.ReauthRequired -> {
                _uiState.update {
                    it.copy(
                        connectionStatus = InboxConnectionStatus.REAUTH_REQUIRED,
                        isLoadingList = false,
                        statusNotice = "Google authorization expired",
                    )
                }
                false
            }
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

        invalidateListRead()
        val draftId = summary.draftId
        if (!draftId.isNullOrBlank()) {
            return openDraftSummary(account, draftId)
        }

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
                menuOpen = false,
                threadMessages = initialMessages,
                shownImageMessageIds = emptySet(),
                isLoadingThread = true,
            )
        }

        val res = cloudClient.readThreadOrMessage(account.connectionId, summary.id, summary.threadId)
        val live = _uiState.value
        if (live.activeAccountId != account.connectionId || live.selectedMessageId != messageId) return false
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
            is CloudCallResult.ReauthRequired -> {
                _uiState.update {
                    it.copy(
                        connectionStatus = InboxConnectionStatus.REAUTH_REQUIRED,
                        isLoadingThread = false,
                        statusNotice = "Google authorization expired",
                    )
                }
                return false
            }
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

    private suspend fun openDraftSummary(
        account: GoogleMailAccount,
        draftId: String,
    ): Boolean {
        if (_uiState.value.isOperating || _uiState.value.composeDraft != null) return false
        _uiState.update { it.copy(isOperating = true) }
        val origin = _uiState.value
        return try {
            val res = cloudClient.fetchDraft(account.connectionId, draftId)
            if (_uiState.value !== origin) {
                _uiState.update { it.copy(isOperating = false) }
                return false
            }
            when (res) {
                is CloudCallResult.Ok -> {
                    val detail = res.value
                    if (detail.threaded || detail.providerDigest == null) {
                        _uiState.update {
                            it.copy(isOperating = false, statusNotice = "This draft can only be edited in Gmail")
                        }
                        return false
                    }
                    _uiState.update {
                        it.copy(
                            isOperating = false,
                            composeAccountId = account.connectionId,
                            composeDraft = ComposeDraft(
                                mode = detail.mode,
                                toText = detail.to.joinToString(", "),
                                ccText = detail.cc.joinToString(", "),
                                bccText = detail.bcc.joinToString(", "),
                                subject = detail.subject,
                                bodyText = detail.bodyText,
                                replyMessageId = detail.replyMessageId,
                                draftId = detail.draftId,
                                expectedDigest = detail.providerDigest,
                            ),
                        )
                    }
                    true
                }
                is CloudCallResult.Offline -> {
                    _uiState.update {
                        it.copy(
                            connectionStatus = InboxConnectionStatus.OFFLINE_CACHE,
                            isOperating = false,
                            statusNotice = "Drafts can be edited once you're back online",
                        )
                    }
                    false
                }
                else -> {
                    _uiState.update { it.copy(isOperating = false) }
                    handleOperationFailure(res)
                    false
                }
            }
        } catch (ce: CancellationException) {
            _uiState.update { it.copy(isOperating = false) }
            throw ce
        }
    }

    fun closeMessage() {
        _uiState.update {
            it.copy(
                selectedMessageId = null,
                threadMessages = emptyList(),
                shownImageMessageIds = emptySet(),
                isLoadingThread = false,
            )
        }
    }

    suspend fun toggleStar(messageId: String): Boolean {
        val state = _uiState.value
        val account = state.activeAccount ?: return false
        val target = state.messages.firstOrNull { it.id == messageId }
            ?: state.threadMessages.firstOrNull { it.summary.id == messageId }?.summary
            ?: return false
        val nextStarred = !target.isStarred
        val kind = if (nextStarred) "star" else "unstar"
        updateMessageInState(messageId) { msg ->
            val labels = if (nextStarred) (msg.labels + "STARRED").distinct() else msg.labels.filterNot { it == "STARRED" }
            msg.copy(isStarred = nextStarred, labels = labels)
        }
        val res = cloudClient.relabelMessage(account.connectionId, kind, messageId, target.historyId.orEmpty())
        if (res is CloudCallResult.Ok) {
            persistCurrentFolderCache()
            return true
        }
        updateMessageInState(messageId) { target }
        handleOperationFailure(res)
        return false
    }

    suspend fun archiveMessage(messageId: String): Boolean =
        relabelWithUndo(
            messageId = messageId,
            kind = "archive",
            undoKind = "unarchive",
            notice = "Archived conversation",
            removeFromFolders = setOf(MailFolder.INBOX),
        )

    suspend fun trashMessage(messageId: String): Boolean =
        relabelWithUndo(
            messageId = messageId,
            kind = "trash",
            undoKind = "untrash",
            notice = "Moved to Trash",
            removeFromFolders = MailFolder.entries.toSet(),
        )

    private suspend fun relabelWithUndo(
        messageId: String,
        kind: String,
        undoKind: String,
        notice: String,
        removeFromFolders: Set<MailFolder>,
    ): Boolean {
        val state = _uiState.value
        val account = state.activeAccount ?: return false
        val target = state.messages.firstOrNull { it.id == messageId }
            ?: state.threadMessages.firstOrNull { it.summary.id == messageId }?.summary
            ?: return false
        val sourceFolder = state.folder
        val originalIndex = state.messages.indexOfFirst { it.id == messageId }.coerceAtLeast(0)
        val wasSelected = state.selectedMessageId == messageId
        val previousThread = if (wasSelected) state.threadMessages else emptyList()

        _uiState.update { cur ->
            val nextList = if (cur.folder in removeFromFolders) {
                cur.messages.filterNot { it.id == messageId }
            } else {
                cur.messages.map {
                    if (it.id == messageId && kind == "archive") {
                        it.copy(labels = it.labels.filterNot { label -> label == "INBOX" })
                    } else {
                        it
                    }
                }
            }
            cur.copy(
                messages = nextList,
                selectedMessageId = if (cur.selectedMessageId == messageId) null else cur.selectedMessageId,
                threadMessages = if (cur.selectedMessageId == messageId) emptyList() else cur.threadMessages,
                isOperating = true,
            )
        }

        val res = try {
            cloudClient.relabelMessage(account.connectionId, kind, messageId, target.historyId.orEmpty())
        } catch (ce: CancellationException) {
            rollbackOptimisticRemoval(target, sourceFolder, originalIndex, wasSelected, previousThread)
            throw ce
        }

        return when (res) {
            is CloudCallResult.Ok -> {
                val pending = PendingUndoAction(
                    id = ++undoSeq,
                    accountId = account.connectionId,
                    message = target,
                    sourceFolder = sourceFolder,
                    originalIndex = originalIndex,
                    undoKind = undoKind,
                    notice = notice,
                )
                _uiState.update { cur ->
                    cur.copy(
                        isOperating = false,
                        pendingUndo = pending,
                        statusNotice = notice,
                    )
                }
                persistCurrentFolderCache()
                true
            }
            else -> {
                rollbackOptimisticRemoval(target, sourceFolder, originalIndex, wasSelected, previousThread)
                handleOperationFailure(res)
                false
            }
        }
    }

    private fun rollbackOptimisticRemoval(
        target: MailSummary,
        sourceFolder: MailFolder,
        originalIndex: Int,
        wasSelected: Boolean,
        previousThread: List<MailFullMessage>,
    ) {
        _uiState.update { cur ->
            val restoredMessages = if (cur.folder == sourceFolder) {
                restoreAt(cur.messages, target, originalIndex)
            } else {
                cur.messages
            }
            val restoreSelection = wasSelected && cur.selectedMessageId == null && cur.folder == sourceFolder
            cur.copy(
                messages = restoredMessages,
                selectedMessageId = if (restoreSelection) target.id else cur.selectedMessageId,
                threadMessages = if (restoreSelection) previousThread else cur.threadMessages,
                isOperating = false,
            )
        }
    }

    suspend fun undoLastAction(active: () -> Boolean = { true }): Boolean {
        val state = _uiState.value
        val pending = state.pendingUndo ?: return false
        val account = state.activeAccount?.takeIf { it.connectionId == pending.accountId } ?: return false
        _uiState.update { it.copy(pendingUndo = null, statusNotice = null, isOperating = true) }
        val origin = _uiState.value
        fun stillCurrent() = active() && _uiState.value === origin
        val res = try {
            when (val current = cloudClient.readThreadOrMessage(account.connectionId, pending.message.id, pending.message.threadId)) {
                is CloudCallResult.Ok -> {
                    val historyId = current.value.firstOrNull { it.summary.id == pending.message.id }?.summary?.historyId
                    if (historyId.isNullOrBlank() || !stillCurrent()) {
                        _uiState.update { it.copy(isOperating = false) }
                        return false
                    }
                    cloudClient.relabelMessage(
                        grantId = account.connectionId,
                        kind = pending.undoKind,
                        messageId = pending.message.id,
                        expectedHistoryId = historyId,
                        stillCurrent = ::stillCurrent,
                    )
                }
                else -> current
            }
        } catch (ce: CancellationException) {
            _uiState.update { it.copy(isOperating = false) }
            throw ce
        }
        if (!stillCurrent()) {
            _uiState.update { it.copy(isOperating = false) }
            return false
        }
        return when (res) {
            is CloudCallResult.Ok -> {
                _uiState.update { cur ->
                    val restoredMessages = if (cur.folder == pending.sourceFolder) {
                        restoreAt(cur.messages, pending.message, pending.originalIndex)
                    } else {
                        cur.messages
                    }
                    cur.copy(
                        messages = restoredMessages,
                        isOperating = false,
                        statusNotice = "Restored to Inbox",
                    )
                }
                persistCurrentFolderCache()
                true
            }
            else -> {
                _uiState.update { it.copy(isOperating = false) }
                handleOperationFailure(res)
                false
            }
        }
    }

    suspend fun restoreMessage(messageId: String, active: () -> Boolean = { true }): Boolean {
        val state = _uiState.value
        val account = state.activeAccount ?: return false
        val target = state.threadMessages.firstOrNull { it.summary.id == messageId }?.summary
            ?: state.messages.firstOrNull { it.id == messageId }
            ?: return false
        val kind = if (state.folder == MailFolder.TRASH || target.labels.contains("TRASH")) {
            "untrash"
        } else {
            "unarchive"
        }
        _uiState.update { it.copy(isOperating = true) }
        val origin = _uiState.value
        fun stillCurrent() = active() && _uiState.value === origin
        val res = try {
            cloudClient.relabelMessage(account.connectionId, kind, messageId, target.historyId.orEmpty(), ::stillCurrent)
        } catch (ce: CancellationException) {
            _uiState.update { it.copy(isOperating = false) }
            throw ce
        }
        if (!stillCurrent()) {
            _uiState.update { it.copy(isOperating = false) }
            return false
        }
        return when (res) {
            is CloudCallResult.Ok -> {
                _uiState.update { cur ->
                    val removeFromList = cur.folder == MailFolder.TRASH || cur.folder == MailFolder.ARCHIVE
                    val nextList = if (removeFromList) {
                        cur.messages.filterNot { it.id == messageId }
                    } else {
                        cur.messages.map {
                            if (it.id == messageId) {
                                it.copy(labels = (it.labels.filterNot { l -> l == "TRASH" } + "INBOX").distinct())
                            } else {
                                it
                            }
                        }
                    }
                    cur.copy(
                        messages = nextList,
                        selectedMessageId = if (cur.selectedMessageId == messageId) null else cur.selectedMessageId,
                        threadMessages = if (cur.selectedMessageId == messageId) emptyList() else cur.threadMessages,
                        isOperating = false,
                        statusNotice = "Restored to Inbox",
                    )
                }
                persistCurrentFolderCache()
                true
            }
            else -> {
                _uiState.update { it.copy(isOperating = false) }
                handleOperationFailure(res)
                false
            }
        }
    }

    suspend fun downloadAttachment(messageId: String, attachment: MailAttachment): Boolean {
        val state = _uiState.value
        val account = state.activeAccount ?: return false
        val sink = attachmentSink
        if (sink == null) {
            _uiState.update { it.copy(statusNotice = "Downloads storage unavailable") }
            return false
        }
        if (attachment.sizeBytes > MAX_ATTACHMENT_BYTES) {
            _uiState.update { it.copy(statusNotice = "Attachment exceeds 5 MB limit") }
            return false
        }
        val key = "$messageId:${attachment.partId}"
        if (state.downloadingAttachmentKey == key) return false

        val historyId = state.threadMessages.firstOrNull { it.summary.id == messageId }?.summary?.historyId
            ?: state.messages.firstOrNull { it.id == messageId }?.historyId
        _uiState.update { it.copy(downloadingAttachmentKey = key) }
        return try {
            when (val res = cloudClient.fetchAttachment(account.connectionId, messageId, attachment.partId, historyId)) {
                is CloudCallResult.Ok -> {
                    val downloaded = res.value
                    if (downloaded.sizeBytes > MAX_ATTACHMENT_BYTES) {
                        _uiState.update { it.copy(statusNotice = "Attachment exceeds 5 MB limit") }
                        return false
                    }
                    val bytes = InboxAttachmentUtils.decodeAttachmentBytes(downloaded.dataBase64)
                    if (bytes == null) {
                        _uiState.update { it.copy(statusNotice = "Attachment could not be decoded or exceeds 5 MB") }
                        return false
                    }
                    val rawName = downloaded.name.ifBlank { attachment.name }
                    val rawMime = downloaded.mimeType.ifBlank { attachment.mimeType }
                    val safeName = InboxAttachmentUtils.sanitizeAttachmentFileName(rawName, rawMime)
                    val safeMime = InboxAttachmentUtils.sanitizeMimeType(rawMime)
                    when (val saved = sink.saveToDownloads(safeName, safeMime, bytes)) {
                        is AttachmentSaveResult.Saved -> {
                            _uiState.update {
                                it.copy(statusNotice = "Saved ${saved.displayName} to Files / Downloads")
                            }
                            true
                        }
                        is AttachmentSaveResult.Failed -> {
                            _uiState.update { it.copy(statusNotice = saved.reason) }
                            false
                        }
                    }
                }
                else -> {
                    handleOperationFailure(res)
                    false
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            _uiState.update { cur ->
                if (cur.downloadingAttachmentKey == key) cur.copy(downloadingAttachmentKey = null) else cur
            }
        }
    }

    suspend fun markReadState(messageId: String, unread: Boolean, silent: Boolean = false): Boolean {
        val state = _uiState.value
        val account = state.activeAccount ?: return false
        val target = state.messages.firstOrNull { it.id == messageId }
            ?: state.threadMessages.firstOrNull { it.summary.id == messageId }?.summary
            ?: return false
        val kind = if (unread) "mark-unread" else "mark-read"
        updateMessageInState(messageId) { msg ->
            val labels = if (unread) (msg.labels + "UNREAD").distinct() else msg.labels.filterNot { it == "UNREAD" }
            msg.copy(isUnread = unread, labels = labels)
        }
        val res = cloudClient.relabelMessage(account.connectionId, kind, messageId, target.historyId.orEmpty())
        if (res is CloudCallResult.Ok) {
            persistCurrentFolderCache()
            if (!silent) {
                _uiState.update { it.copy(statusNotice = if (unread) "Marked unread" else "Marked read") }
            }
            return true
        }
        updateMessageInState(messageId) { target }
        if (!silent) handleOperationFailure(res)
        return false
    }

    fun openCompose(initial: ComposeDraft = ComposeDraft(), forceReplace: Boolean = false): Boolean =
        tryOpenCompose(initial, forceReplace) == ComposeOpen.OPENED

    internal enum class ComposeOpen { OPENED, PRESERVED, BLOCKED }

    internal fun tryOpenCompose(initial: ComposeDraft, forceReplace: Boolean = false): ComposeOpen {
        invalidateListRead()
        var outcome = ComposeOpen.BLOCKED
        _uiState.update { state ->
            val current = state.composeDraft
            if (state.isSending) {
                outcome = ComposeOpen.BLOCKED
                state.copy(statusNotice = "Wait for this email to finish sending.")
            } else if (forceReplace || current == null || !current.hasUnsavedContent) {
                outcome = ComposeOpen.OPENED
                state.copy(
                    composeDraft = initial,
                    composeAccountId = state.activeAccountId,
                    pendingComposeDraft = null,
                    menuOpen = false,
                )
            } else if (state.composeAccountId != state.activeAccountId) {
                outcome = ComposeOpen.BLOCKED
                state.copy(statusNotice = "Finish the draft on its original account first.")
            } else if (current == initial) {
                outcome = ComposeOpen.OPENED
                state.copy(pendingComposeDraft = null, menuOpen = false)
            } else if (!initial.hasUnsavedContent) {
                outcome = ComposeOpen.PRESERVED
                state.copy(
                    pendingComposeDraft = null,
                    menuOpen = false,
                    statusNotice = "Kept your unsaved draft",
                )
            } else {
                outcome = ComposeOpen.PRESERVED
                state.copy(
                    pendingComposeDraft = initial,
                    menuOpen = false,
                    statusNotice = "Finish or discard your current draft first",
                )
            }
        }
        return outcome
    }

    fun confirmReplaceComposeDraft(): Boolean {
        var replaced = false
        _uiState.update { state ->
            if (state.isSending || state.composeAccountId != state.activeAccountId) return@update state
            val pending = state.pendingComposeDraft ?: return@update state
            replaced = true
            state.copy(
                composeDraft = pending,
                pendingComposeDraft = null,
                statusNotice = null,
            )
        }
        return replaced
    }

    fun dismissPendingComposeDraft() {
        _uiState.update { it.copy(pendingComposeDraft = null) }
    }

    fun openReply(message: MailSummary, replyAll: Boolean = false) {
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
            if (it.isSending) return@update it
            it.copy(
                composeAccountId = it.activeAccountId,
                pendingComposeDraft = null,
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

    fun openForward(message: MailSummary, bodyText: String? = null) {
        val original = _uiState.value.threadMessages.firstOrNull { it.summary.id == message.id }
        val resolvedBody = bodyText?.takeIf { it.isNotBlank() }
            ?: original?.bodyText
            ?: message.snippet
        val historyId = message.historyId ?: original?.summary?.historyId
        val attachments = original?.attachments.orEmpty()
        val carried = if (historyId != null && attachments.isNotEmpty()) {
            ForwardAttachments(messageId = message.id, historyId = historyId, attachments = attachments)
        } else {
            null
        }
        val forwardSubject = if (message.subject.startsWith("Fwd:", ignoreCase = true)) {
            message.subject
        } else {
            "Fwd: ${message.subject}"
        }
        _uiState.update {
            if (it.isSending) return@update it
            it.copy(
                composeAccountId = it.activeAccountId,
                pendingComposeDraft = null,
                composeDraft = ComposeDraft(
                    mode = ComposeMode.FORWARD,
                    toText = "",
                    ccText = "",
                    subject = forwardSubject,
                    bodyText = MailTextUtils.formatForwardedBody(message, resolvedBody),
                    replyMessageId = null,
                    replySenderDisplay = MailTextUtils.senderDisplayName(message.from),
                    forwardAttachments = carried,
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
        _uiState.update { if (it.isSending) it else it.copy(composeDraft = null, composeAccountId = null, pendingComposeDraft = null) }
    }

    /** Rejects navigation away from compose when unsaved content or a send is active. */
    internal fun leaveEmptyComposer(): Boolean {
        while (true) {
            val state = _uiState.value
            val blocked = state.isSending || state.composeDraft?.hasUnsavedContent == true ||
                state.pendingComposeDraft != null
            val next = when {
                state.isSending -> state.copy(statusNotice = "Wait for this email to finish sending.")
                blocked -> state.copy(statusNotice = "Finish or discard your current draft first")
                else -> state.copy(composeDraft = null, composeAccountId = null)
            }
            if (_uiState.compareAndSet(state, next)) return !blocked
        }
    }

    suspend fun sendCurrentDraft(): Boolean {
        val state = _uiState.value
        if (state.isSending || state.pendingComposeDraft != null) return false
        val draft = state.composeDraft ?: return false
        val account = state.composeAccount
        if (account == null) {
            _uiState.update { it.copy(statusNotice = "Reconnect the original account to send this draft") }
            return false
        }
        val toList = MailTextUtils.parseAddressList(draft.toText)
        val ccList = MailTextUtils.parseAddressList(draft.ccText)
        val bccList = MailTextUtils.parseAddressList(draft.bccText)
        if (toList.isEmpty()) {
            _uiState.update { it.copy(statusNotice = "Enter at least one valid recipient email") }
            return false
        }
        if (!_uiState.compareAndSet(state, state.copy(isSending = true))) return false
        val res = try {
            cloudClient.sendMessage(
                grantId = account.connectionId,
                mode = draft.mode,
                to = toList,
                cc = ccList,
                bcc = bccList,
                subject = draft.subject.trim(),
                bodyText = draft.bodyText,
                replyMessageId = draft.replyMessageId,
                draftId = draft.draftId,
                expectedDigest = draft.expectedDigest,
                forwardAttachments = draft.forwardAttachments,
            )
        } catch (e: Throwable) {
            _uiState.update { it.copy(isSending = false) }
            throw e
        }
        return when (res) {
            is CloudCallResult.Ok -> {
                _uiState.update { cur ->
                    val sameAccount = cur.activeAccountId == account.connectionId
                    val sentDraft = cur.composeAccountId == account.connectionId && cur.composeDraft == draft
                    val updatedMessages = if (sameAccount && !draft.draftId.isNullOrBlank() && cur.folder == MailFolder.DRAFTS) {
                        cur.messages.filterNot { it.draftId == draft.draftId }
                    } else {
                        cur.messages
                    }
                    cur.copy(
                        messages = updatedMessages,
                        composeDraft = if (sentDraft) null else cur.composeDraft,
                        composeAccountId = if (sentDraft) null else cur.composeAccountId,
                        isSending = false,
                        statusNotice = if (sameAccount) "Message sent" else cur.statusNotice,
                    )
                }
                val current = _uiState.value
                if (!draft.draftId.isNullOrBlank() && current.activeAccountId == account.connectionId &&
                    current.folder == MailFolder.DRAFTS && current.searchQuery.isBlank() && !current.unreadOnly
                ) {
                    cache.saveFolderMessages(account.connectionId, current.folder, current.messages)
                }
                true
            }
            else -> {
                _uiState.update { it.copy(isSending = false) }
                if (_uiState.value.activeAccountId == account.connectionId) handleOperationFailure(res)
                false
            }
        }
    }

    suspend fun startGoogleConnect(): String? {
        _uiState.update { it.copy(pendingConnects = it.pendingConnects + 1) }
        try {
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
        } finally {
            _uiState.update { it.copy(pendingConnects = it.pendingConnects - 1) }
        }
    }

    private fun restoreAt(
        list: List<MailSummary>,
        message: MailSummary,
        index: Int,
    ): List<MailSummary> {
        val existingIdx = list.indexOfFirst { it.id == message.id }
        if (existingIdx >= 0) {
            return list.mapIndexed { idx, item -> if (idx == existingIdx) message else item }
        }
        val insertAt = index.coerceIn(0, list.size)
        return buildList(list.size + 1) {
            addAll(list.subList(0, insertAt))
            add(message)
            addAll(list.subList(insertAt, list.size))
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
                _uiState.update { it.copy(connectionStatus = InboxConnectionStatus.REAUTH_REQUIRED) }
                "Google authorization required"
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
                    state.composeAccount?.email?.let { put("account", it) }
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
        val route = target.firstSegment()?.lowercase()
        if (route != "compose" && route != "new" && route != "message" && !store.leaveEmptyComposer()) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
            return false
        }
        when (route) {
            "compose", "new" -> {
                val draft = ComposeDraft(
                    mode = ComposeMode.COMPOSE,
                    toText = target.queryOrPayload("to").orEmpty(),
                    ccText = target.queryOrPayload("cc").orEmpty(),
                    subject = target.queryOrPayload("subject").orEmpty(),
                    bodyText = target.queryOrPayload("body").orEmpty(),
                )
                val result = store.tryOpenCompose(draft)
                if (result == InboxStore.ComposeOpen.BLOCKED) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                    return false
                }
                val replyBody = if (result == InboxStore.ComposeOpen.OPENED) {
                    """{"screen":"inbox-compose"}"""
                } else {
                    """{"screen":"inbox-compose","preservedDraft":true}"""
                }
                verified.reply(true, replyBody)
                return true
            }
            "search" -> {
                val q = target.queryOrPayload("q", "query").orEmpty()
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
                if (!store.leaveEmptyComposer()) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                    return false
                }
                onOpenMessage(msgId)
                verified.reply(true, """{"messageId":"${BinderJsonCodec.escape(msgId)}"}""")
                return true
            }
            else -> {
                store.closeMessage()
                verified.reply(true, """{"screen":"inbox-list"}""")
                return true
            }
        }
    }
}

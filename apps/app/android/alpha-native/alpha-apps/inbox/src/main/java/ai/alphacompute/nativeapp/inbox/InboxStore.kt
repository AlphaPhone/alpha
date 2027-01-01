package ai.alphacompute.nativeapp.inbox

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.AlphaContextContract
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.MailRevocation
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive

internal const val UNCONFIRMED_SEND_NOTICE = "Gmail couldn’t confirm this send. Check Sent before sending again."
internal const val SAVED_DRAFT_NOTICE = "Send the original draft in Gmail. Changes here are not saved to Gmail."
private const val UNCONFIRMED_MARK_NOTICE = "Gmail didn't confirm this change. Refresh Inbox before trying again."

class InboxStore(
    private val cloudClient: InboxCloudClient,
    private val cache: InboxCachePersistence,
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val attachmentSink: InboxAttachmentSink? = null,
) {
    private val _uiState: MutableStateFlow<InboxUiState>
    private var accessRead = 0L
    private var mailbox = 0L
    private var listRead = 0L
    private var threadRead = 0L
    private var sendAttempt = 0L
    private var undoSeq = 0L

    // spec/app/inbox/marking.md, "Story: Mark mail read or unread"
    private data class Mark(val grantId: String, val messageId: String)
    private val opened = mutableSetOf<Mark>()
    private val doubtfulAtListRead = mutableMapOf<Mark, Long>()
    private var marking = false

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

    internal fun invalidateListRead() {
        val state = _uiState.value
        if (state.activeAccountId == null || !state.isLoadingList) return
        listRead++
        _uiState.update { it.copy(isLoadingList = false) }
    }

    fun readSettingsImages(allowed: Boolean) {
        _uiState.update { state ->
            state.copy(
                loadRemoteImages = allowed,
                shownImageMessageIds = if (allowed) emptySet() else state.shownImageMessageIds,
            )
        }
    }

    fun showImages(messageId: String) {
        _uiState.update { state ->
            val fromGmail = !state.loadRemoteImages && !state.isLoadingThread &&
                state.threadMessages.any { it.summary.id == messageId && it.bodyHtml != null }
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
        refreshing: Boolean = false,
        bindSender: Boolean = false,
    ) {
        mailbox++
        listRead++
        threadRead++
        sendAttempt++
        val previous = _uiState.value
        val draft = previous.composeDraft
        val unassigned = draft != null && previous.composeSender == null
        val next = InboxUiState(
            accounts = accounts,
            activeAccountId = chosen?.connectionId,
            connectionStatus = status,
            folder = previous.folder,
            messages = chosen?.let { cache.loadFolderMessages(it.connectionId, previous.folder) }.orEmpty(),
            loadRemoteImages = previous.loadRemoteImages,
            composeSender = previous.composeSender,
        )
        val missingSender = chosen != null && previous.composeSender?.email?.contains('@') == true &&
            previous.composeAccountId != chosen.connectionId
        val retain = draft != null && !previous.isSending && status != InboxConnectionStatus.REAUTH_REQUIRED &&
            (refreshing && next.composeAccount != null ||
                draft.mode == ComposeMode.COMPOSE && draft.draftId == null && draft.replyMessageId == null &&
                draft.forwardAttachments == null && (unassigned || refreshing && missingSender))
        _uiState.value = next.copy(
            composeDraft = draft.takeIf { retain },
            unconfirmedSend = previous.unconfirmedSend.takeIf { retain },
            pendingComposeDraft = previous.pendingComposeDraft.takeIf { retain },
            composeSender = when {
                !retain -> null
                bindSender -> chosen
                unassigned && previous.activeAccountId == null -> accounts.singleOrNull()
                else -> previous.composeSender
            },
        )
    }

    // spec/app/inbox/index.md, "Story: See my last list when offline"
    internal fun forget(request: MailRevocation) {
        val before = _uiState.value
        val kept = before.accounts.filterNot { request.matches(it.connectionId, it.linkedAt, it.email) }
        accessRead++
        if (kept.size == before.accounts.size) {
            if (before.isLoadingList) _uiState.update { it.copy(isLoadingList = false) }
            return
        }
        val gone = before.accounts.filterNot { it in kept }.mapTo(mutableSetOf()) { it.connectionId }
        opened.removeAll { it.grantId in gone }
        doubtfulAtListRead.keys.removeAll { it.grantId in gone }
        val active = before.activeAccount?.takeIf { it in kept }
        val senderGone = before.composeSender?.let { request.matches(it.connectionId, it.linkedAt, it.email) } == true
        if (active == null || senderGone) {
            switchMailbox(kept, active ?: kept.singleOrNull(),
                if (kept.isEmpty()) InboxConnectionStatus.UNLINKED else InboxConnectionStatus.OFFLINE_CACHE)
        } else {
            _uiState.update { it.copy(accounts = kept, isLoadingList = false) }
        }
    }

    private fun revokeAccess(notify: Boolean = true, denial: CloudCallResult.AccessDenied = CloudCallResult.ReauthRequired): Boolean {
        val before = _uiState.value
        val signedOut = denial == CloudCallResult.SignInRequired && before.accounts.isEmpty() &&
            (before.connectionStatus == InboxConnectionStatus.LOADING || before.connectionStatus == InboxConnectionStatus.UNLINKED) &&
            before.composeDraft == null && !before.hasPrivatePrompt
        accessRead++
        cache.clearAll()
        switchMailbox(emptyList(), null, if (signedOut) InboxConnectionStatus.UNLINKED else InboxConnectionStatus.REAUTH_REQUIRED)
        if (notify && !signedOut) _uiState.update { it.copy(statusNotice = "Reconnect your Google account to sync mail") }
        return false
    }

    suspend fun refreshAll(): Boolean {
        val request = ++accessRead
        val list = ++listRead
        _uiState.update { it.copy(isLoadingList = true) }
        val result = cloudClient.fetchAccounts(_uiState.value.accounts)
        if (request != accessRead) return false
        return when (result) {
            is CloudCallResult.Ok -> {
                val accounts = result.value.filter { it.canRead }
                val previous = _uiState.value
                val sender = previous.composeSender?.let {
                    previous.copy(accounts = accounts, activeAccountId = it.connectionId).composeAccount
                }
                val chosen = sender ?: accounts.firstOrNull { it.connectionId == previous.activeAccountId } ?: accounts.firstOrNull()
                cache.saveAccounts(accounts)
                if (chosen == null) {
                    switchMailbox(emptyList(), null, InboxConnectionStatus.UNLINKED)
                    true
                } else {
                    if (chosen != previous.activeAccount) {
                        switchMailbox(accounts, chosen, InboxConnectionStatus.CONNECTED, refreshing = true)
                    } else {
                        _uiState.update { it.copy(accounts = accounts, connectionStatus = InboxConnectionStatus.CONNECTED) }
                        if (list != listRead) return false
                    }
                    refreshFolderList()
                }
            }
            is CloudCallResult.AccessDenied -> revokeAccess(denial = result)
            is CloudCallResult.Offline, is CloudCallResult.Failed -> {
                if (result is CloudCallResult.Offline && _uiState.value.activeAccount == null) {
                    val cached = cache.loadAccounts().filter { it.canRead }
                    if (cached.isNotEmpty()) switchMailbox(cached, cached.first(), InboxConnectionStatus.OFFLINE_CACHE)
                }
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
        if (state.discarding) return
        val chosen = state.accounts.singleOrNull { it.connectionId == connectionId && it.canRead } ?: return
        val bind = state.composeDraft != null && state.composeSender == null && !state.isSending
        if (state.activeAccountId == connectionId) {
            if (bind) _uiState.value = state.copy(composeSender = chosen, statusNotice = null)
            return
        }
        switchMailbox(state.accounts, chosen, state.connectionStatus, bindSender = bind)
        refreshFolderList()
    }

    suspend fun selectFolder(folder: MailFolder): Boolean {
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
                loadedListRead = null,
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
        val liveList = !loadMore || state.loadedListRead == listRead

        _uiState.update { it.copy(isLoadingList = true) }
        val request = ++listRead
        val res = if (state.folder == MailFolder.DRAFTS && state.searchQuery.isBlank() && !state.unreadOnly) {
            cloudClient.fetchDrafts(account.connectionId, pageToken = pageToken)
        } else {
            val query = MailTextUtils.buildSearchQuery(state.folder, state.searchQuery, state.unreadOnly)
            cloudClient.searchMail(account.connectionId, query, maxResults = 25, pageToken = pageToken)
        }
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
                if (!loadMore && state.folder != MailFolder.DRAFTS) {
                    doubtfulAtListRead.entries.removeAll { (mark, after) ->
                        mark.grantId == account.connectionId && request > after
                    }
                }
                _uiState.update {
                    it.copy(
                        connectionStatus = InboxConnectionStatus.CONNECTED,
                        messages = combined,
                        loadedListRead = request.takeIf { liveList },
                        nextPageToken = res.value.nextPageToken,
                        isLoadingList = false,
                        lastSyncedAtMs = nowProvider(),
                    )
                }
                true
            }
            is CloudCallResult.AccessDenied -> revokeAccess()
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

    internal suspend fun noticeUnavailable() {
        val state = _uiState.value
        if (state.connectionStatus == InboxConnectionStatus.REAUTH_REQUIRED) return
        if (!cloudClient.isConnected || (state.connectionStatus == InboxConnectionStatus.LOADING && !state.isLoadingList)) {
            val request = accessRead + 1
            refreshAll()
            if (request != accessRead) return
        }
        _uiState.update { it.copy(statusNotice = "Couldn’t verify this notification. Check the message in Inbox.") }
    }

    // spec/app/inbox/notices.md, "Story: Open my message from a notice"
    internal val noticeVisit: Long get() = threadRead

    internal suspend fun openNotice(
        notice: InboxNotice,
        reader: Long = noticeVisit,
        current: () -> Boolean,
    ): MailSummary? {
        val before = _uiState.value
        if (reader != threadRead || !current() || !acceptsExternalNavigation() || before.isOperating || before.isLoadingThread) return null
        val request = ++threadRead
        val access = accessRead
        fun stillCurrent(): Boolean = current() && access == accessRead && request == threadRead && !_uiState.value.isOperating &&
            _uiState.value.composeDraft == before.composeDraft && acceptsExternalNavigation()
        val listed = cloudClient.fetchAccounts(before.accounts)
        if (!stillCurrent()) return null
        if (listed is CloudCallResult.AccessDenied) revokeAccess()
        val accounts = (listed as? CloudCallResult.Ok)?.value?.filter { it.canRead } ?: return null
        val target = accounts.singleOrNull { it.connectionId == notice.accountId } ?: return null
        val read = cloudClient.readThreadOrMessage(target.connectionId, notice.messageId, notice.threadId, ::stillCurrent)
        if (!stillCurrent()) return null
        if (read is CloudCallResult.AccessDenied) revokeAccess()
        val message = (read as? CloudCallResult.Ok)?.value?.singleOrNull { it.summary.id == notice.messageId } ?: return null
        if (message.previewOnly || !notice.matches(message.summary)) return null
        accessRead++
        cache.saveAccounts(accounts)
        if (before.activeAccount != target) switchMailbox(accounts, target, InboxConnectionStatus.CONNECTED)
        _uiState.update {
            it.copy(
                connectionStatus = InboxConnectionStatus.CONNECTED,
                accounts = accounts,
                selectedMessageId = notice.messageId,
                threadMessages = listOf(message),
                composeDraft = null,
                composeSender = null,
                isLoadingThread = false,
                isLoadingList = false,
                shownImageMessageIds = emptySet(),
                statusNotice = null,
            )
        }
        return message.summary
    }

    private val MailSummary.isEmail: Boolean
        get() = id.isNotBlank() && threadId.isNotBlank() && draftId == null && "DRAFT" !in labels

    // spec/app/inbox/message.md, "Opening a row reads the exact message chosen while its account may be read"
    internal fun reviewableRow(state: InboxUiState, position: Int): MailSummary? {
        if (state !== _uiState.value || state.loadedListRead != listRead || !cloudClient.isConnected ||
            state.connectionStatus != InboxConnectionStatus.CONNECTED || state.activeAccount == null ||
            state.folder == MailFolder.DRAFTS || state.showsSearch && state.searchQuery.isBlank() ||
            state.isLoadingList || state.isLoadingThread || state.isOperating || state.isSending || state.menuOpen ||
            state.composeDraft != null || state.hasPrivatePrompt || state.selectedMessageId != null
        ) return null
        val row = state.visibleMessages.getOrNull(position - 1) ?: return null
        return row.takeIf { row.isEmail && state.messages.singleOrNull { it.id == row.id } === row }
    }

    internal suspend fun openReviewedRow(state: InboxUiState, position: Int, current: () -> Boolean): Boolean? {
        val action = currentCoroutineContext()
        if (!action.isActive || !current()) return false
        val row = reviewableRow(state, position) ?: return false
        val access = accessRead
        val opened = openMessage(row.id) {
            val live = _uiState.value
            action.isActive && current() && access == accessRead && live.activeAccount == state.activeAccount &&
                state.loadedListRead == listRead && live.folder == state.folder && live.showsSearch == state.showsSearch &&
                live.loadRemoteImages == state.loadRemoteImages && live.composeDraft == null && !live.hasPrivatePrompt &&
                !live.menuOpen && live.connectionStatus == InboxConnectionStatus.CONNECTED && cloudClient.isConnected
        }
        return opened.takeIf { it }
    }

    suspend fun openMessage(messageId: String): Boolean = openMessage(messageId, null)

    private suspend fun openMessage(messageId: String, review: (() -> Boolean)?): Boolean {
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
                    previewOnly = true,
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

        val request = ++threadRead
        fun sameReader(): Boolean {
            val live = _uiState.value
            return request == threadRead && live.activeAccount == account && live.selectedMessageId == messageId
        }
        val res = try {
            cloudClient.readThreadOrMessage(account.connectionId, summary.id, summary.threadId) {
                sameReader() && (review == null || review())
            }
        } catch (ce: CancellationException) {
            if (review != null && request == threadRead) closeMessage()
            throw ce
        }
        if (!sameReader()) return false
        if (review != null && !review() && res !is CloudCallResult.AccessDenied) {
            closeMessage()
            return false
        }
        when (res) {
            is CloudCallResult.Ok -> {
                val opened = res.value.singleOrNull { it.summary.id == messageId }
                if (review != null && (opened == null || opened.previewOnly || !opened.summary.isEmail ||
                        opened.summary.threadId != summary.threadId || opened.summary.historyId != summary.historyId)
                ) {
                    closeMessage()
                    return false
                }
                res.value.forEach { full ->
                    if (full.previewOnly) return@forEach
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
                fun mayMark() = message(messageId) == summary && (review == null || request == threadRead && review())
                if (summary.isUnread && account.canModify && opened?.previewOnly == false && opened.summary.isUnread && mayMark()) {
                    relabel(summary, LabelChange.READ, silent = true, current = ::mayMark)
                }
                val body = _uiState.value.threadMessages.singleOrNull { it.summary.id == messageId }
                return sameReader() && body?.previewOnly == false && (review == null || review())
            }
            is CloudCallResult.AccessDenied -> return revokeAccess()
            is CloudCallResult.Offline -> {
                val fallback = if (initialMessages.isNotEmpty()) {
                    initialMessages
                } else {
                    listOf(MailFullMessage(summary = summary, bodyText = summary.snippet, previewOnly = true))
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
        val visit = mailbox
        val request = ++threadRead
        val compose = sendAttempt
        _uiState.update { it.copy(isOperating = true) }
        val origin = _uiState.value
        return try {
            val res = cloudClient.fetchDraft(account.connectionId, draftId)
            if (mailbox != visit || threadRead != request || sendAttempt != compose || _uiState.value !== origin) return false
            when (res) {
                is CloudCallResult.Ok -> {
                    val detail = res.value
                    if (detail.draftId != draftId || detail.threaded || detail.providerDigest.isNullOrBlank()) {
                        _uiState.update {
                            it.copy(isOperating = false, statusNotice = "This draft can only be edited in Gmail")
                        }
                        return false
                    }
                    _uiState.update {
                        it.copy(
                            connectionStatus = InboxConnectionStatus.CONNECTED,
                            isOperating = false,
                            composeSender = account,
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
        } finally {
            if (mailbox == visit) _uiState.update { it.copy(isOperating = false) }
        }
    }

    internal fun reviewMessage(summary: MailSummary): InboxEmailReview? =
        InboxEmailReview.from(uiState.value, summary).also { review ->
            if (review == null) _uiState.update {
                it.copy(statusNotice = "Open a current email with plain text that fits in one Alpha message.")
            }
        }

    internal suspend fun recheckMessage(review: InboxEmailReview): Boolean {
        if (!review.matches(uiState.value)) return false
        val visit = mailbox
        val read = threadRead
        fun stillCurrent() = mailbox == visit && threadRead == read && review.matches(uiState.value)
        val result = cloudClient.readThreadOrMessage(review.accountId, review.messageId, review.threadId, ::stillCurrent)
        if (!stillCurrent()) return false
        if (result is CloudCallResult.AccessDenied) return revokeAccess()
        return result is CloudCallResult.Ok && review.matches(result.value)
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
        STAR("star"), UNSTAR("unstar"),
        READ("mark-read", "Marked read"), UNREAD("mark-unread", "Marked unread"),
    }

    suspend fun toggleStar(messageId: String): Boolean {
        val target = message(messageId) ?: return false
        return relabel(target, if (target.isStarred) LabelChange.UNSTAR else LabelChange.STAR)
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
        if (!account.canModify || state.isOperating || state.connectionStatus != InboxConnectionStatus.CONNECTED) return false
        val visit = mailbox
        val target = message(messageId) ?: return false
        val sourceFolder = state.folder
        val list = ++listRead
        val thread = ++threadRead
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
                isLoadingList = false,
                isLoadingThread = false,
                pendingUndo = null,
                shownImageMessageIds = if (wasSelected) emptySet() else cur.shownImageMessageIds,
                selectedMessageId = if (cur.selectedMessageId == messageId) null else cur.selectedMessageId,
                threadMessages = if (cur.selectedMessageId == messageId) emptyList() else cur.threadMessages,
                isOperating = true,
            )
        }

        val res = try {
            cloudClient.relabelMessage(account.connectionId, kind, messageId, target.historyId.orEmpty()) {
                mailbox == visit && listRead == list
            }
        } catch (ce: CancellationException) {
            if (mailbox == visit) {
                rollbackOptimisticRemoval(target, sourceFolder, originalIndex, wasSelected && thread == threadRead, previousThread, list)
            }
            throw ce
        }

        if (mailbox != visit) return false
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
                rollbackOptimisticRemoval(target, sourceFolder, originalIndex, wasSelected && thread == threadRead, previousThread, list)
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
        list: Long,
    ) {
        _uiState.update { cur ->
            val restoredMessages = if (cur.folder == sourceFolder && listRead == list) {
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
        if (!account.canModify || state.isOperating || state.connectionStatus != InboxConnectionStatus.CONNECTED) return false
        val visit = mailbox
        if (!active()) return false
        _uiState.update { it.copy(pendingUndo = null, statusNotice = null, isOperating = true) }
        val origin = _uiState.value
        fun stillCurrent() = mailbox == visit && active() && _uiState.value === origin
        val res = try {
            val current = cloudClient.readThreadOrMessage(
                account.connectionId, pending.message.id, pending.message.threadId, ::stillCurrent,
            )
            when (current) {
                is CloudCallResult.Ok -> {
                    if (!stillCurrent()) {
                        if (mailbox == visit) _uiState.update { it.copy(isOperating = false) }
                        return false
                    }
                    val latest = current.value.firstOrNull { it.summary.id == pending.message.id }?.summary
                    val historyId = latest?.historyId
                    if (historyId.isNullOrBlank()) CloudCallResult.Failed("Message changed. Refresh your mailbox.")
                    else cloudClient.relabelMessage(account.connectionId, pending.undoKind, pending.message.id, historyId, ::stillCurrent)
                }
                else -> current
            }
        } catch (failure: Throwable) {
            if (mailbox == visit) _uiState.update { it.copy(isOperating = false) }
            throw failure
        }
        if (!stillCurrent()) {
            if (mailbox == visit) _uiState.update { it.copy(isOperating = false) }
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
        if (!account.canModify || state.isOperating || state.connectionStatus != InboxConnectionStatus.CONNECTED) return false
        val visit = mailbox
        val target = message(messageId) ?: return false
        if (!active() || target.historyId.isNullOrBlank()) return false
        val kind = if (state.folder == MailFolder.TRASH || target.labels.contains("TRASH")) {
            "untrash"
        } else {
            "unarchive"
        }
        _uiState.update { it.copy(isOperating = true) }
        val origin = _uiState.value
        fun stillCurrent() = mailbox == visit && active() && _uiState.value === origin && message(messageId) == target
        val res = try {
            cloudClient.relabelMessage(account.connectionId, kind, messageId, target.historyId.orEmpty(), ::stillCurrent)
        } catch (failure: Throwable) {
            if (mailbox == visit) _uiState.update { it.copy(isOperating = false) }
            throw failure
        }
        if (!stillCurrent()) {
            if (mailbox == visit) _uiState.update { it.copy(isOperating = false) }
            return false
        }
        return when (res) {
            is CloudCallResult.Ok -> {
                _uiState.update { cur ->
                    if (cur.folder != state.folder || message(messageId) != target) return@update cur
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
        if (state.downloadingAttachmentKey != null) return false
        val visit = mailbox

        val historyId = state.threadMessages.firstOrNull { it.summary.id == messageId }?.summary?.historyId
            ?: state.messages.firstOrNull { it.id == messageId }?.historyId
        _uiState.update { it.copy(downloadingAttachmentKey = key) }
        return try {
            val res = cloudClient.fetchAttachment(account.connectionId, messageId, attachment.partId, historyId)
            if (mailbox != visit) return false
            when (res) {
                is CloudCallResult.Ok -> {
                    val downloaded = res.value
                    if (downloaded.partId != attachment.partId) {
                        _uiState.update { it.copy(statusNotice = "Attachment changed. Reopen the message.") }
                        return false
                    }
                    if (downloaded.sizeBytes > MAX_ATTACHMENT_BYTES) {
                        _uiState.update { it.copy(statusNotice = "Attachment exceeds 5 MB limit") }
                        return false
                    }
                    val bytes = InboxAttachmentUtils.decodeAttachmentBytes(downloaded.dataBase64)
                    if (bytes == null) {
                        _uiState.update { it.copy(statusNotice = "Attachment could not be decoded or exceeds 5 MB") }
                        return false
                    }
                    if (downloaded.sizeBytes != bytes.size.toLong() ||
                        (attachment.sizeBytes > 0 && attachment.sizeBytes != downloaded.sizeBytes)
                    ) {
                        _uiState.update { it.copy(statusNotice = "Attachment changed. Reopen the message.") }
                        return false
                    }
                    val rawName = downloaded.name.ifBlank { attachment.name }
                    val rawMime = downloaded.mimeType.ifBlank { attachment.mimeType }
                    val safeName = InboxAttachmentUtils.sanitizeAttachmentFileName(rawName, rawMime)
                    val safeMime = InboxAttachmentUtils.sanitizeMimeType(rawMime)
                    val saved = sink.saveToDownloads(safeName, safeMime, bytes)
                    if (mailbox != visit) return false
                    when (saved) {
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
                if (mailbox == visit && cur.downloadingAttachmentKey == key) cur.copy(downloadingAttachmentKey = null) else cur
            }
        }
    }

    // spec/app/inbox/marking.md, "Story: Mark mail read or unread"
    internal suspend fun toggleRead(shown: InboxUiState): Boolean {
        if (shown !== _uiState.value || shown.isOperating) return false
        val target = shown.readTarget ?: return false
        val reader = threadRead
        val listed = message(target.id)
        return relabel(target, if (target.isUnread) LabelChange.READ else LabelChange.UNREAD) {
            reader == threadRead && _uiState.value.readTarget == target && message(target.id) == listed
        }
    }

    suspend fun markReadState(messageId: String, unread: Boolean, silent: Boolean = false): Boolean =
        message(messageId)?.let { relabel(it, if (unread) LabelChange.UNREAD else LabelChange.READ, silent) } ?: false

    private fun message(id: String): MailSummary? {
        val state = _uiState.value
        return state.messages.firstOrNull { it.id == id }
            ?: state.threadMessages.firstOrNull { it.summary.id == id }?.summary
    }

    private suspend fun relabel(
        target: MailSummary,
        kind: LabelChange,
        silent: Boolean = false,
        current: () -> Boolean = { message(target.id) == target },
    ): Boolean {
        val state = _uiState.value
        val account = state.activeAccount ?: return false
        val mark = when (kind) {
            LabelChange.READ, LabelChange.UNREAD -> Mark(account.connectionId, target.id)
            LabelChange.STAR, LabelChange.UNSTAR -> null
        }
        val blocked = when {
            !account.canModify || state.connectionStatus != InboxConnectionStatus.CONNECTED || !cloudClient.isConnected ->
                "Mailbox changes are unavailable"
            state.isOperating || mark != null && marking -> "A mailbox change is still in progress"
            mark != null && mark in doubtfulAtListRead -> UNCONFIRMED_MARK_NOTICE
            else -> null
        }
        if (blocked != null) {
            if (!silent) _uiState.update { it.copy(statusNotice = blocked) }
            return false
        }
        if (mark != null) {
            if (silent && !opened.add(mark)) return false
            marking = true
        }
        val visit = mailbox
        _uiState.update { it.copy(isOperating = true) }
        var confirmedOutcome = false
        val res = try {
            cloudClient.relabelMessage(account.connectionId, kind.wire, target.id, target.historyId.orEmpty()) {
                mailbox == visit && current()
            }.also {
                confirmedOutcome = it !is CloudCallResult.Failed || !it.unconfirmed
                if (mark != null && kind == LabelChange.UNREAD && it is CloudCallResult.Ok) opened.add(mark)
            }
        } finally {
            if (mark != null) {
                marking = false
                if (!confirmedOutcome) doubtfulAtListRead[mark] = listRead
            }
            if (mailbox == visit) _uiState.update { it.copy(isOperating = false) }
        }
        if (mailbox != visit) return false
        if (res is CloudCallResult.AccessDenied) return revokeAccess(notify = !silent)
        if (!current()) return res is CloudCallResult.Ok
        if (res !is CloudCallResult.Ok) {
            if (mark != null && !confirmedOutcome && !silent) {
                _uiState.update { it.copy(statusNotice = UNCONFIRMED_MARK_NOTICE) }
            } else if (!silent) handleOperationFailure(res)
            return false
        }
        if (state.folder != _uiState.value.folder) return true
        updateMessageInState(target.id) { msg ->
            when (kind) {
                LabelChange.READ -> msg.copy(isUnread = false, labels = msg.labels - "UNREAD")
                LabelChange.UNREAD -> msg.copy(isUnread = true, labels = (msg.labels + "UNREAD").distinct())
                LabelChange.STAR -> msg.copy(isStarred = true, labels = (msg.labels + "STARRED").distinct())
                LabelChange.UNSTAR -> msg.copy(isStarred = false, labels = msg.labels - "STARRED")
            }
        }
        if (!silent && kind.notice != null) _uiState.update { it.copy(statusNotice = kind.notice) }
        persistCurrentFolderCache()
        return true
    }

    internal fun acceptsExternalNavigation(): Boolean {
        val state = _uiState.value
        if (state.discarding) return false
        if (!state.isSending && state.unconfirmedSend == null &&
            (state.composeDraft == null || state.composeDraft == ComposeDraft())
        ) return true
        _uiState.update { it.copy(statusNotice = "Finish or discard your current email before opening a link.") }
        return false
    }

    fun openCompose(initial: ComposeDraft = ComposeDraft()): Boolean {
        val before = _uiState.value
        if (before.isSending || before.discarding || before.pendingComposeDraft != null || before.composeSender != null && before.composeAccount == null) return false
        invalidateListRead()
        var opened = false
        _uiState.update { state ->
            val current = state.composeDraft
            if (state.isSending || state.discarding || state.pendingComposeDraft != null) return@update state
            if (current == null || !current.hasUnsavedContent && state.unconfirmedSend == null) {
                opened = true
                state.copy(composeDraft = initial, composeSender = state.activeAccount, pendingComposeDraft = null, menuOpen = false)
            } else if (current == initial) {
                opened = true
                state.copy(pendingComposeDraft = null, menuOpen = false)
            } else if (!initial.hasUnsavedContent) {
                opened = false
                state.copy(
                    pendingComposeDraft = null,
                    menuOpen = false,
                    statusNotice = "Kept your unsaved draft",
                )
            } else {
                opened = false
                state.copy(
                    pendingComposeDraft = initial,
                    menuOpen = false,
                    statusNotice = "Finish or discard your current draft first",
                )
            }
        }
        if (opened) sendAttempt++
        return opened
    }

    fun confirmReplaceComposeDraft(expected: ComposeDraft? = _uiState.value.pendingComposeDraft): Boolean {
        val state = _uiState.value
        if (expected == null || state.pendingComposeDraft !== expected || state.composeDraft == null || state.isSending) return false
        if (state.composeSender != null && state.composeAccount == null) return false
        val replaced = _uiState.compareAndSet(state, state.copy(
            composeDraft = expected,
            unconfirmedSend = null,
            pendingComposeDraft = null,
            statusNotice = null,
        ))
        if (replaced) sendAttempt++
        return replaced
    }

    fun dismissPendingComposeDraft() {
        _uiState.update { if (it.pendingComposeDraft == null) it else it.copy(pendingComposeDraft = null, statusNotice = null) }
    }

    private fun reading(message: MailSummary): Boolean {
        val state = _uiState.value
        return !state.isSending && state.composeDraft == null && state.activeAccount != null &&
            state.selectedMessageId != null && state.activeSummary === message && !state.isLoadingThread
    }

    fun openReply(message: MailSummary, replyAll: Boolean = false) {
        if (!reading(message)) return
        val senderEmail = message.replyAddress ?: run {
            _uiState.update { it.copy(statusNotice = "This message has no verified reply address") }
            return
        }
        sendAttempt++
        val myEmail = _uiState.value.activeAccount?.email?.lowercase().orEmpty()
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
                composeSender = it.activeAccount,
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

    fun openForward(message: MailSummary) {
        if (!reading(message)) return
        sendAttempt++
        val original = _uiState.value.threadMessages.singleOrNull { it.summary === message }
        val resolvedBody = original?.bodyText ?: message.snippet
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
            it.copy(
                composeSender = it.activeAccount,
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
            if (state.pendingComposeDraft != null || state.discarding || state.isSending) return@update state
            state.copy(composeDraft = transform(current))
        }
    }

    // spec/app/inbox/drafts.md, "Discarding asks the owner first, and then forgets the draft on the phone"
    fun closeCompose(shown: InboxUiState = _uiState.value) {
        val draft = shown.composeDraft ?: return
        if (shown !== _uiState.value || shown.isSending || shown.discarding || shown.pendingComposeDraft != null) return
        if (draft == ComposeDraft() && shown.unconfirmedSend == null) {
            finishCompose(shown)
        } else {
            _uiState.compareAndSet(shown, shown.copy(discarding = true))
        }
    }

    internal fun answerDiscard(shown: InboxUiState, discard: Boolean): Boolean {
        if (shown !== _uiState.value || !shown.discarding || shown.composeDraft == null ||
            shown.isSending || shown.pendingComposeDraft != null) return false
        return if (discard) finishCompose(shown)
        else _uiState.compareAndSet(shown, shown.copy(discarding = false))
    }

    private fun finishCompose(shown: InboxUiState): Boolean {
        val closed = _uiState.compareAndSet(shown, shown.copy(
            composeDraft = null, composeSender = null, discarding = false, unconfirmedSend = null,
        ))
        if (closed) sendAttempt++
        return closed
    }

    // spec/app/inbox/sending.md, "Story: Send a draft I reviewed"
    suspend fun sendCurrentDraft(reviewed: InboxUiState = _uiState.value, againAfter: String? = null): Boolean {
        val state = _uiState.value
        if (reviewed !== state || againAfter != state.unconfirmedSend) return false
        val draft = state.composeDraft ?: return false
        if (state.isSending || state.discarding || state.pendingComposeDraft != null) return false
        val account = state.composeAccount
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
        if (!_uiState.compareAndSet(state, state.copy(isSending = true))) return false
        val attempt = ++sendAttempt
        var dispatched: String? = null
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
                onDispatch = { dispatched = it },
            ) { attempt == sendAttempt && _uiState.value.composeDraft === draft && _uiState.value.composeAccount == account }
        } catch (error: Throwable) {
            if (attempt == sendAttempt) _uiState.update {
                it.copy(
                    isSending = false,
                    unconfirmedSend = dispatched ?: it.unconfirmedSend,
                    statusNotice = if (dispatched != null) UNCONFIRMED_SEND_NOTICE else it.statusNotice,
                )
            }
            if (dispatched != null && error is Exception && error !is CancellationException) return false
            throw error
        }
        if (attempt != sendAttempt) return res is CloudCallResult.Ok
        if (res is CloudCallResult.AccessDenied) return revokeAccess()
        if (_uiState.value.composeDraft !== draft) {
            _uiState.update { it.copy(isSending = false) }
            return res is CloudCallResult.Ok
        }
        return when (res) {
            is CloudCallResult.Ok -> {
                _uiState.update {
                    it.copy(
                        composeDraft = null,
                        composeSender = null,
                        isSending = false,
                        unconfirmedSend = null,
                        statusNotice = "Message sent",
                    )
                }
                true
            }
            else -> {
                _uiState.update {
                    it.copy(
                        isSending = false,
                        unconfirmedSend = if (res is CloudCallResult.Failed && res.unconfirmed) dispatched else it.unconfirmedSend,
                    )
                }
                handleOperationFailure(res)
                false
            }
        }
    }

    suspend fun startGoogleConnect(): String? {
        val visit = mailbox
        _uiState.update { it.copy(pendingConnects = it.pendingConnects + 1) }
        try {
            val res = cloudClient.initiateGoogleConnect()
            if (mailbox != visit) return null
            return when (res) {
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
            if (mailbox == visit) _uiState.update { it.copy(pendingConnects = it.pendingConnects - 1) }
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
            is CloudCallResult.AccessDenied -> {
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
    fun fromState(state: InboxUiState, covered: Boolean = false): ForegroundContextSnapshot {
        if (covered || state.hasPrivatePrompt) {
            return ForegroundContextSnapshot(view = "inbox", route = "/inbox", screen = "private", sensitive = true)
        }
        val draft = state.composeDraft
        if (draft != null) {
            return ForegroundContextSnapshot(
                view = "inbox",
                route = "/inbox/compose",
                screen = "inbox-compose",
                summary = "Editing an email",
                metadata = mapOf("mode" to draft.mode.wire),
            )
        }
        if (state.selectedMessageId != null) {
            return ForegroundContextSnapshot(
                view = "inbox",
                route = "/inbox/message",
                screen = "inbox-message",
                summary = "Reading an email",
                metadata = mapOf("folder" to state.folder.name.lowercase()),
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
            },
        )
    }
}

object InboxAgentOpenHandler {
    fun apply(store: InboxStore, verified: VerifiedAgentOpen, onOpenMessage: (String) -> Unit): Boolean {
        val target = verified.parseTarget()
        val compose = target?.firstSegment()?.lowercase() in setOf("compose", "new")
        val current = store.uiState.value
        if (target == null || !AlphaAgentOpenRouter.hostMatchesView(target.host, "inbox")) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        if (current.isSending || current.pendingComposeDraft != null ||
            (!compose && !store.acceptsExternalNavigation())
        ) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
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
                if (current.composeDraft?.hasUnsavedContent == true && MailTextUtils.parseAddressList(draft.toText).isEmpty()) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                    return false
                }
                val opened = store.openCompose(draft)
                if (!opened && store.uiState.value.pendingComposeDraft !== draft) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                    return false
                }
                val replyBody = if (opened) {
                    """{"screen":"inbox-compose"}"""
                } else {
                    """{"screen":"inbox-compose","preservedDraft":true}"""
                }
                verified.reply(true, replyBody)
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
                store.closeCompose()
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

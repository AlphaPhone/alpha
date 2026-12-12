package ai.alphacompute.nativeapp.signal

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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class SignalUiState(
    val status: SignalStatus? = null,
    val notOffered: Boolean = false,
    val unreachable: Boolean = false,
    val loadingStatus: Boolean = false,
    val checkingIdentity: Boolean = false,
    val deviceNameInput: String = SignalApiClient.DEFAULT_DEVICE_NAME,
    val linkingBusy: Boolean = false,
    val activeLink: SignalLinkStart? = null,
    val linkDismissed: Boolean = false,
    val filter: SignalChatFilter = SignalChatFilter.ALL,
    val searchQuery: String = "",
    val chats: List<SignalChat> = emptyList(),
    val loadingChats: Boolean = false,
    val searchResults: List<SignalSearchResult> = emptyList(),
    val activeChatId: String? = null,
    val openedFromChat: SignalChat? = null,
    val messages: List<SignalMessage> = emptyList(),
    val loadingMessages: Boolean = false,
    val inChatSearchOpen: Boolean = false,
    val inChatSearchQuery: String = "",
    val inChatSearchResults: List<SignalSearchResult> = emptyList(),
    val composerText: String = "",
    val replyingToMessage: SignalMessage? = null,
    val editingMessage: SignalMessage? = null,
    val pendingDeleteMessage: SignalMessage? = null,
    val mutatingMessageId: String? = null,
    val pendingAttachments: List<PendingSignalAttachment> = emptyList(),
    val attachmentPayloads: Map<String, SignalAttachmentPayload> = emptyMap(),
    val loadingAttachmentIds: Set<String> = emptySet(),
    val attachmentErrors: Map<String, String> = emptyMap(),
    val sendingMessage: Boolean = false,
    val draftingReply: Boolean = false,
    val pendingProposal: SignalSendProposal? = null,
    val proposalBusy: Boolean = false,
    val unlinkConfirmOpen: Boolean = false,
    val statusMessage: String? = null,
    val errorBanner: String? = null,
) {
    val isLinked: Boolean
        get() = status?.isLinked == true

    val activeProvisioningUri: String?
        get() = activeLink?.provisioningUri ?: status?.provisioningUri

    val isLinkingFlow: Boolean
        get() = !isLinked && (status?.isLinking == true || activeProvisioningUri != null)

    val isQrExpired: Boolean
        get() {
            val s = status
            if (s?.troubleCode == "QrExpired") return true
            val expiresAt = (activeLink?.expiresAt ?: 0L).takeIf { it > 0L } ?: (s?.qrExpiresAt ?: 0L)
            val nowMs = s?.serverNowMs ?: 0L
            return expiresAt > 0L && nowMs > 0L && nowMs >= expiresAt
        }

    val needsLinkNamingConfirmation: Boolean
        get() = !isLinked && status?.authStage == "LinkSecondaryNaming" && activeProvisioningUri.isNullOrBlank()

    val activeChat: SignalChat?
        get() = activeChatId?.let { id ->
            chats.firstOrNull { it.id == id }
                ?: openedFromChat?.takeIf { it.id == id }
        }

    fun containsAttachment(attachment: SignalAttachment, bytes: ByteArray): Boolean =
        isLinked && activeChatId != null && attachmentPayloads[attachment.id]?.bytes === bytes && messages.any {
            it.chatId == activeChatId && !it.deletedForEveryone && attachment in it.attachments
        }

    val reviewingAction: Boolean
        get() = unlinkConfirmOpen || pendingDeleteMessage != null ||
            (pendingProposal != null && (activeChatId == null || pendingProposal.chatId == activeChatId))

    val canSendMessage: Boolean
        get() = composerText.isNotBlank() && !sendingMessage && (editingMessage == null || mutatingMessageId == null)
}

private fun SignalStatus.holdsLinkSession(): Boolean =
    !isLinked && (isLinking || !provisioningUri.isNullOrBlank() || authStage == "LinkSecondaryNaming")

private fun SignalStatus.withoutLinkSession(): SignalStatus =
    copy(
        state = SignalConnectionState.DISCONNECTED,
        linking = false,
        provisioningUri = null,
        authStage = null,
        error = null,
        troubleCode = null,
    )

class SignalStore(
    private val api: SignalApiClient,
    initiallyResumed: Boolean = true,
) {
    private val presence = ConversationPresence<String>(initiallyResumed) { api.setFrontChat(it.orEmpty()) }
    private val _uiState = MutableStateFlow(SignalUiState())
    val uiState: StateFlow<SignalUiState> = _uiState.asStateFlow()
    private var accountRevision = 0L
    private var statusRequest = 0L
    private var proposalRequest = 0L
    private var listRequest = 0L
    private var historyRequest = 0L
    private var composerRevision = 0L
    private var initialComposerRevision = 0L
    @Volatile
    internal var chatVisit = 0L
        private set

    private var foreground = initiallyResumed

    suspend fun setResumed(resumed: Boolean) {
        foreground = resumed
        if (!resumed) {
            statusRequest++
            historyRequest++
            _uiState.update { it.copy(loadingMessages = false, checkingIdentity = it.isLinked) }
            presence.setResumed(false)
        }
    }

    private suspend fun clearAccount(): Boolean {
        accountRevision++
        val revision = ++statusRequest
        chatVisit++
        _uiState.value = SignalUiState()
        presence.clear()
        return revision == statusRequest
    }

    suspend fun refreshStatusAndData(isBackgroundPoll: Boolean = false) {
        if (!isBackgroundPoll) {
            _uiState.update { it.copy(loadingStatus = true) }
        }
        val request = ++statusRequest
        val res = api.getStatus()
        if (request != statusRequest) return
        when (res) {
            is SignalApiResult.Ok -> {
                val previous = _uiState.value.status
                val next = res.value
                if (previous?.isLinked == true) {
                    val identityChanged = (previous.aci ?: previous.number) != (next.aci ?: next.number)
                    if ((!next.isLinked || identityChanged) && !clearAccount()) return
                }
                _uiState.update { current ->
                    val stillDismissed = current.linkDismissed && res.value.holdsLinkSession()
                    val status = if (stillDismissed) res.value.withoutLinkSession() else res.value
                    val shouldClearLink = status.isLinked ||
                        status.authStage == "LinkSecondaryNaming" ||
                        (!status.isLinking && status.provisioningUri.isNullOrBlank())
                    val nextLink = if (shouldClearLink) null else current.activeLink
                    val nextError = when {
                        status.error != null -> status.error
                        isBackgroundPoll && status.isLinked && !current.unreachable -> current.errorBanner
                        else -> null
                    }
                    current.copy(
                        status = status,
                        checkingIdentity = !foreground && status.isLinked,
                        activeLink = nextLink,
                        linkDismissed = stillDismissed,
                        notOffered = false,
                        unreachable = false,
                        loadingStatus = false,
                        errorBanner = nextError,
                    )
                }
                val status = _uiState.value.status ?: res.value
                val verified = accountRevision
                if (foreground) presence.setResumed(true)
                if (verified != accountRevision) return
                if (status.isLinked) {
                    refreshChats(isBackgroundPoll = isBackgroundPoll)
                    refreshProposal()
                    val openChat = _uiState.value.activeChatId
                    if (openChat != null) {
                        presence.renew()
                        loadHistory(openChat, isBackgroundPoll = isBackgroundPoll)
                    }
                }
            }
            is SignalApiResult.NotOffered -> {
                if (!clearAccount()) return
                _uiState.update { it.copy(notOffered = true) }
            }
            is SignalApiResult.Unreachable -> {
                _uiState.update {
                    it.copy(
                        unreachable = true,
                        loadingStatus = false,
                        errorBanner = res.message,
                    )
                }
            }
            is SignalApiResult.Error -> {
                _uiState.update {
                    it.copy(
                        loadingStatus = false,
                        errorBanner = res.message,
                    )
                }
            }
        }
    }

    fun updateDeviceName(name: String) {
        _uiState.update { it.copy(deviceNameInput = name.take(48)) }
    }

    suspend fun startDeviceLinking(): Boolean {
        if (_uiState.value.linkingBusy) return false
        if (_uiState.value.status?.configured == false) {
            _uiState.update { it.copy(errorBanner = "Signal is not set up on this phone.") }
            return false
        }
        _uiState.update { it.copy(linkingBusy = true, linkDismissed = false, errorBanner = null, statusMessage = null) }
        val deviceName = _uiState.value.deviceNameInput.trim().ifEmpty { SignalApiClient.DEFAULT_DEVICE_NAME }
        return when (val res = api.startQrLink(deviceName)) {
            is SignalApiResult.Ok -> {
                val started = res.value
                _uiState.update { current ->
                    val nextStatus = (current.status ?: SignalStatus(
                        state = SignalConnectionState.LINKING,
                        connected = false,
                        linking = true,
                    )).copy(
                        state = SignalConnectionState.LINKING,
                        connected = false,
                        linking = true,
                        deviceName = started.deviceName,
                        provisioningUri = started.provisioningUri,
                        error = null,
                    )
                    current.copy(
                        status = nextStatus,
                        activeLink = started,
                        linkingBusy = false,
                        unreachable = false,
                        errorBanner = null,
                    )
                }
                true
            }
            is SignalApiResult.NotOffered -> {
                _uiState.update { it.copy(linkingBusy = false, notOffered = true) }
                false
            }
            is SignalApiResult.Error -> {
                _uiState.update { it.copy(linkingBusy = false, errorBanner = res.message) }
                false
            }
            is SignalApiResult.Unreachable -> {
                _uiState.update { it.copy(linkingBusy = false, unreachable = true, errorBanner = res.message) }
                false
            }
        }
    }

    suspend fun pollLinkStatus(): Boolean {
        refreshStatusAndData()
        return _uiState.value.isLinked
    }

    fun cancelDeviceLinking() {
        _uiState.update { current ->
            val resetStatus = current.status?.takeIf { !it.isLinked }?.withoutLinkSession()
            current.copy(
                status = resetStatus ?: current.status,
                activeLink = null,
                linkDismissed = resetStatus != null,
                linkingBusy = false,
                errorBanner = null,
                statusMessage = null,
            )
        }
    }

    suspend fun confirmDeviceLinking(): Boolean {
        if (_uiState.value.linkingBusy) return false
        val deviceName = _uiState.value.deviceNameInput.trim().ifEmpty { SignalApiClient.DEFAULT_DEVICE_NAME }
        _uiState.update { it.copy(linkingBusy = true, errorBanner = null, statusMessage = null) }
        return when (val res = api.confirmLink(deviceName)) {
            is SignalApiResult.Ok -> {
                val nextStatus = res.value
                _uiState.update { current ->
                    current.copy(
                        status = nextStatus,
                        activeLink = if (nextStatus.isLinked) null else current.activeLink,
                        linkingBusy = false,
                        unreachable = false,
                        errorBanner = nextStatus.error,
                    )
                }
                if (nextStatus.isLinked) {
                    refreshChats()
                    refreshProposal()
                }
                nextStatus.isLinked
            }
            is SignalApiResult.NotOffered -> {
                _uiState.update { it.copy(linkingBusy = false, notOffered = true) }
                false
            }
            is SignalApiResult.Error -> {
                _uiState.update { it.copy(linkingBusy = false, errorBanner = res.message) }
                false
            }
            is SignalApiResult.Unreachable -> {
                _uiState.update { it.copy(linkingBusy = false, unreachable = true, errorBanner = res.message) }
                false
            }
        }
    }

    fun setUnlinkConfirmOpen(open: Boolean) {
        _uiState.update { it.copy(unlinkConfirmOpen = open) }
    }

    suspend fun unlinkDevice(wipe: Boolean = true): Boolean {
        statusRequest++
        _uiState.update { it.copy(unlinkConfirmOpen = false, linkingBusy = true) }
        return when (val res = api.signOut(wipe)) {
            is SignalApiResult.Ok -> {
                if (!clearAccount()) return true
                _uiState.update {
                    it.copy(
                        status = SignalStatus(
                            state = SignalConnectionState.DISCONNECTED,
                            connected = false,
                            linking = false,
                        ),
                        statusMessage = if (res.value) "Signal device unlinked and local keys wiped." else "Signal device unlinked.",
                        errorBanner = null,
                    )
                }
                true
            }
            is SignalApiResult.Error -> {
                _uiState.update { it.copy(linkingBusy = false, errorBanner = res.message) }
                false
            }
            is SignalApiResult.Unreachable -> {
                _uiState.update { it.copy(linkingBusy = false, unreachable = true, errorBanner = res.message) }
                false
            }
            SignalApiResult.NotOffered -> {
                _uiState.update { it.copy(linkingBusy = false, notOffered = true) }
                false
            }
        }
    }

    suspend fun setFilter(filter: SignalChatFilter) {
        _uiState.update { it.copy(filter = filter) }
        refreshChats()
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { state ->
            state.copy(
                searchQuery = query,
                searchResults = if (query.isBlank()) emptyList() else state.searchResults,
            )
        }
    }

    suspend fun runSearch() {
        val query = _uiState.value.searchQuery.trim()
        if (query.isEmpty()) {
            _uiState.update { it.copy(searchResults = emptyList()) }
            refreshChats()
            return
        }
        val account = accountRevision
        val res = api.searchMessages(query)
        if (accountRevision != account) return
        when (res) {
            is SignalApiResult.Ok -> {
                if (_uiState.value.searchQuery.trim() != query) return
                _uiState.update { it.copy(searchResults = res.value, errorBanner = null) }
            }
            is SignalApiResult.Error -> {
                if (_uiState.value.searchQuery.trim() == query) {
                    _uiState.update { it.copy(errorBanner = res.message) }
                }
            }
            is SignalApiResult.Unreachable -> {
                if (_uiState.value.searchQuery.trim() == query) {
                    _uiState.update { it.copy(unreachable = true, errorBanner = res.message) }
                }
            }
            SignalApiResult.NotOffered -> _uiState.update { it.copy(notOffered = true) }
        }
    }

    suspend fun refreshChats(isBackgroundPoll: Boolean = false) {
        val state = _uiState.value
        if (!state.isLinked) return
        if (!isBackgroundPoll) {
            _uiState.update { it.copy(loadingChats = true) }
        }
        val request = ++listRequest
        val account = accountRevision
        val res = api.listChats(query = state.searchQuery, unreadOnly = state.filter.unreadOnly)
        if (request != listRequest || account != accountRevision) return
        when (res) {
            is SignalApiResult.Ok -> {
                val sorted = sortChats(res.value.chats)
                _uiState.update { current ->
                    current.copy(
                        chats = sorted,
                        loadingChats = false,
                        unreachable = false,
                        errorBanner = if (isBackgroundPoll && !current.unreachable) current.errorBanner else null,
                    )
                }
            }
            is SignalApiResult.Error -> _uiState.update { it.copy(loadingChats = false, errorBanner = res.message) }
            is SignalApiResult.Unreachable -> _uiState.update { it.copy(loadingChats = false, unreachable = true, errorBanner = res.message) }
            SignalApiResult.NotOffered -> _uiState.update { it.copy(loadingChats = false, notOffered = true) }
        }
    }

    suspend fun openChat(chatId: String, prefillDraft: String? = null) {
        val state = _uiState.value
        val existing = state.chats.firstOrNull { it.id == chatId }
            ?: state.searchResults.firstOrNull { it.chatId == chatId }?.let { hit ->
                SignalChat(
                    id = hit.chatId,
                    type = if (hit.chatId.startsWith("grp:") || hit.chatId.startsWith("group:")) "group" else "direct",
                    title = hit.chatTitle,
                )
            }
            ?: state.openedFromChat?.takeIf { it.id == chatId }
            ?: SignalChat(
                id = chatId,
                type = if (chatId.startsWith("grp:") || chatId.startsWith("group:")) "group" else "direct",
                title = chatId,
            )
        val visit = ++chatVisit
        initialComposerRevision = composerRevision
        _uiState.update {
            it.copy(
                draftingReply = false,
                sendingMessage = false,
                mutatingMessageId = null,
                loadingMessages = false,
                activeChatId = chatId,
                openedFromChat = existing,
                messages = emptyList(),
                inChatSearchOpen = false,
                inChatSearchQuery = "",
                inChatSearchResults = emptyList(),
                composerText = prefillDraft?.trim() ?: "",
                replyingToMessage = null,
                editingMessage = null,
                pendingDeleteMessage = null,
                pendingAttachments = emptyList(),
                attachmentPayloads = emptyMap(),
                loadingAttachmentIds = emptySet(),
                attachmentErrors = emptyMap(),
                statusMessage = null,
                errorBanner = null,
            )
        }
        presence.select(chatId)
        if (chatVisit != visit) return
        loadHistory(chatId, markAsRead = true)
    }

    suspend fun closeChat() {
        chatVisit++
        _uiState.update {
            it.copy(
                draftingReply = false,
                sendingMessage = false,
                mutatingMessageId = null,
                loadingMessages = false,
                activeChatId = null,
                openedFromChat = null,
                messages = emptyList(),
                inChatSearchOpen = false,
                inChatSearchQuery = "",
                inChatSearchResults = emptyList(),
                composerText = "",
                replyingToMessage = null,
                editingMessage = null,
                pendingDeleteMessage = null,
                pendingAttachments = emptyList(),
                attachmentPayloads = emptyMap(),
                loadingAttachmentIds = emptySet(),
                attachmentErrors = emptyMap(),
                statusMessage = null,
            )
        }
        presence.clear()
    }

    fun updateComposer(text: String) {
        composerRevision++
        _uiState.update { it.copy(composerText = text, errorBanner = null) }
    }

    private fun currentMessage(message: SignalMessage): SignalMessage? {
        val state = _uiState.value
        if (state.activeChatId != message.chatId || message.deletedForEveryone) return null
        return state.messages.singleOrNull {
            it.id == message.id && it.chatId == message.chatId && !it.deletedForEveryone &&
                it.isOutbound == message.isOutbound && it.senderId == message.senderId
        }
    }

    fun startReply(message: SignalMessage) {
        if (currentMessage(message) == null) return
        if (_uiState.value.pendingAttachments.isNotEmpty()) {
            reportError("Remove the selected attachments before replying.")
            return
        }
        composerRevision++
        _uiState.update {
            it.copy(
                replyingToMessage = message,
                editingMessage = null,
                pendingAttachments = emptyList(),
                errorBanner = null,
            )
        }
    }

    fun cancelReply() {
        composerRevision++
        _uiState.update { it.copy(replyingToMessage = null) }
    }

    fun startEdit(message: SignalMessage) {
        if (!message.isOutbound || currentMessage(message)?.text != message.text) return
        val state = _uiState.value
        if (state.pendingAttachments.isNotEmpty() || state.composerText.isNotBlank() || state.replyingToMessage != null) {
            reportError("Finish or clear your current draft before editing a message.")
            return
        }
        composerRevision++
        _uiState.update {
            it.copy(
                editingMessage = message,
                replyingToMessage = null,
                pendingAttachments = emptyList(),
                composerText = message.text,
                errorBanner = null,
                statusMessage = null,
            )
        }
    }

    fun cancelEdit() {
        composerRevision++
        _uiState.update {
            it.copy(
                editingMessage = null,
                composerText = "",
                errorBanner = null,
            )
        }
    }

    fun requestDeleteMessage(message: SignalMessage) {
        val current = currentMessage(message) ?: return
        _uiState.update { it.copy(pendingDeleteMessage = current, errorBanner = null) }
    }

    fun dismissDeleteMessage() {
        _uiState.update { it.copy(pendingDeleteMessage = null) }
    }

    fun addPendingAttachment(attachment: PendingSignalAttachment): Boolean {
        composerRevision++
        if (_uiState.value.replyingToMessage != null || _uiState.value.editingMessage != null) {
            _uiState.update { it.copy(errorBanner = "Attachments cannot be added to a reply or edit.") }
            return false
        }
        val current = _uiState.value.pendingAttachments
        if (current.size >= MAX_PENDING_ATTACHMENTS) {
            _uiState.update { it.copy(errorBanner = "Up to $MAX_PENDING_ATTACHMENTS attachments can be sent at once.") }
            return false
        }
        if (attachment.bytes.isEmpty()) {
            _uiState.update { it.copy(errorBanner = "Selected file is empty.") }
            return false
        }
        val currentBytes = current.sumOf { it.sizeBytes.toLong() }
        if (currentBytes + attachment.sizeBytes > MAX_MESSAGE_ATTACHMENT_BYTES) {
            _uiState.update { it.copy(errorBanner = "Attachments in one message cannot exceed 4 MiB in total.") }
            return false
        }
        _uiState.update { state ->
            state.copy(
                pendingAttachments = state.pendingAttachments + attachment,
                errorBanner = null,
            )
        }
        return true
    }

    fun removePendingAttachment(localId: String) {
        composerRevision++
        _uiState.update { state ->
            state.copy(
                pendingAttachments = state.pendingAttachments.filterNot { it.localId == localId },
                errorBanner = null,
            )
        }
    }

    fun reportStatusMessage(message: String) {
        _uiState.update { it.copy(statusMessage = message, errorBanner = null) }
    }

    fun reportError(message: String) {
        _uiState.update { it.copy(errorBanner = message) }
    }

    suspend fun loadAttachment(attachmentId: String): Boolean {
        val safeId = attachmentId.trim()
        if (safeId.isEmpty()) return false
        val snapshot = _uiState.value
        if (snapshot.attachmentPayloads.containsKey(safeId)) return true
        if (snapshot.loadingAttachmentIds.contains(safeId)) return false
        val chatId = snapshot.activeChatId
        _uiState.update { state ->
            state.copy(
                loadingAttachmentIds = state.loadingAttachmentIds + safeId,
                attachmentErrors = state.attachmentErrors - safeId,
            )
        }
        val visit = chatVisit
        val res = api.getAttachment(safeId)
        if (visit != chatVisit) return false
        return when (res) {
            is SignalApiResult.Ok -> {
                _uiState.update { state ->
                    if (state.activeChatId != chatId) {
                        state
                    } else {
                        state.copy(
                            attachmentPayloads = withCachedPayload(state.attachmentPayloads, safeId, res.value),
                            loadingAttachmentIds = state.loadingAttachmentIds - safeId,
                            attachmentErrors = state.attachmentErrors - safeId,
                        )
                    }
                }
                true
            }
            is SignalApiResult.Error -> {
                _uiState.update { state ->
                    state.copy(
                        loadingAttachmentIds = state.loadingAttachmentIds - safeId,
                        attachmentErrors = state.attachmentErrors + (safeId to res.message),
                    )
                }
                false
            }
            is SignalApiResult.Unreachable -> {
                _uiState.update { state ->
                    state.copy(
                        loadingAttachmentIds = state.loadingAttachmentIds - safeId,
                        attachmentErrors = state.attachmentErrors + (safeId to res.message),
                        unreachable = true,
                    )
                }
                false
            }
            SignalApiResult.NotOffered -> {
                _uiState.update { state ->
                    state.copy(
                        loadingAttachmentIds = state.loadingAttachmentIds - safeId,
                        notOffered = true,
                    )
                }
                false
            }
        }
    }

    suspend fun sendMessage(userInitiatedTap: Boolean = true): Boolean {
        if (!userInitiatedTap) return false
        val state = _uiState.value
        if (state.editingMessage != null) {
            return saveEditedMessage()
        }
        val chatId = state.activeChatId ?: return false
        val text = state.composerText.trim()
        val attachments = state.pendingAttachments
        if (text.isEmpty() || state.sendingMessage) return false
        val replyTarget = state.replyingToMessage
        val replyId = replyTarget?.numericId
        if (replyTarget != null && replyId == null) {
            _uiState.update { it.copy(errorBanner = "Cannot reply to this message on the current Signal bridge.") }
            return false
        }
        _uiState.update { it.copy(sendingMessage = true, errorBanner = null) }
        val visit = chatVisit
        val revision = ++composerRevision
        return try {
            val res = when {
                attachments.isNotEmpty() -> api.sendMediaMessage(chatId, text, attachments)
                replyId != null -> api.replyMessage(chatId, replyId, text)
                else -> api.sendMessage(chatId, text)
            }
            if (chatVisit != visit) return res is SignalApiResult.Ok
            when (res) {
                is SignalApiResult.Ok -> {
                    val sent = res.value
                    if (sent.chatId != chatId) {
                        _uiState.update {
                            it.copy(
                                sendingMessage = false,
                                errorBanner = "Could not verify the destination. Check the conversation before retrying.",
                            )
                        }
                        return false
                    }
                    historyRequest++
                    _uiState.update { current ->
                        val merged = (current.messages.filterNot { it.id == sent.id } + sent)
                            .sortedWith(compareBy<SignalMessage> { it.timestamp }.thenBy { it.id })
                        val updatedChats = current.chats.map { row ->
                            if (row.id == chatId) {
                                row.copy(lastMessage = sent.previewLabel, lastMessageAt = sent.timestamp, unreadCount = 0)
                            } else {
                                row
                            }
                        }
                        val nextPayloads = if (attachments.size == sent.attachments.size) {
                            sent.attachments.indices.fold(current.attachmentPayloads) { cached, i ->
                                val remoteAtt = sent.attachments[i]
                                withCachedPayload(cached, remoteAtt.id, SignalAttachmentPayload(remoteAtt, attachments[i].bytes))
                            }
                        } else {
                            current.attachmentPayloads
                        }
                        current.copy(
                            messages = merged,
                            loadingMessages = false,
                            chats = sortChats(updatedChats),
                            composerText = if (revision == composerRevision) "" else current.composerText,
                            replyingToMessage = current.replyingToMessage.takeUnless { it === state.replyingToMessage },
                            pendingAttachments = current.pendingAttachments.filterNot { pending -> attachments.any { it === pending } },
                            attachmentPayloads = nextPayloads,
                            sendingMessage = false,
                            errorBanner = null,
                        )
                    }
                    true
                }
                is SignalApiResult.Error -> {
                    _uiState.update { it.copy(sendingMessage = false, errorBanner = res.message) }
                    false
                }
                is SignalApiResult.Unreachable -> {
                    _uiState.update { it.copy(sendingMessage = false, unreachable = true, errorBanner = res.message) }
                    false
                }
                SignalApiResult.NotOffered -> {
                    _uiState.update { it.copy(sendingMessage = false, notOffered = true) }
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
        val chatId = state.activeChatId ?: return false
        val target = state.editingMessage ?: return false
        if (currentMessage(target)?.text != target.text) {
            reportError("Message changed. Cancel this edit and review it again.")
            return false
        }
        val numericId = target.numericId ?: run {
            _uiState.update { it.copy(errorBanner = "Cannot edit this message on the current Signal bridge.") }
            return false
        }
        val newText = state.composerText.trim()
        if (newText.isEmpty() || state.sendingMessage || state.mutatingMessageId != null) return false
        _uiState.update { it.copy(sendingMessage = true, mutatingMessageId = target.id, errorBanner = null) }
        val visit = chatVisit
        val revision = ++composerRevision
        return try {
            val res = api.editMessage(chatId, numericId, newText)
            if (chatVisit != visit) return res is SignalApiResult.Ok
            when (res) {
                is SignalApiResult.Ok -> {
                    val serverMsg = res.value
                    _uiState.update { current ->
                        current.copy(
                            messages = current.messages.map { msg ->
                                if (msg.id == target.id) {
                                    serverMsg ?: msg.copy(text = newText, edited = true)
                                } else {
                                    msg
                                }
                            },
                            editingMessage = current.editingMessage.takeUnless { revision == composerRevision && it === target },
                            composerText = if (revision == composerRevision) "" else current.composerText,
                            sendingMessage = false,
                            mutatingMessageId = null,
                            statusMessage = "Message updated.",
                            errorBanner = null,
                        )
                    }
                    true
                }
                is SignalApiResult.Error -> {
                    _uiState.update { it.copy(sendingMessage = false, mutatingMessageId = null, errorBanner = res.message) }
                    false
                }
                is SignalApiResult.Unreachable -> {
                    _uiState.update {
                        it.copy(
                            sendingMessage = false,
                            mutatingMessageId = null,
                            unreachable = true,
                            errorBanner = res.message,
                        )
                    }
                    false
                }
                SignalApiResult.NotOffered -> {
                    _uiState.update { it.copy(sendingMessage = false, mutatingMessageId = null, notOffered = true) }
                    false
                }
            }
        } catch (cancelled: CancellationException) {
            if (chatVisit == visit) _uiState.update { it.copy(sendingMessage = false, mutatingMessageId = null) }
            throw cancelled
        }
    }

    suspend fun reactToMessage(messageId: String, emoji: String): Boolean {
        val state = _uiState.value
        val chatId = state.activeChatId ?: return false
        if (state.messages.singleOrNull { it.id == messageId && it.chatId == chatId && !it.deletedForEveryone } == null) {
            return false
        }
        val numericId = messageId.trim().toLongOrNull()?.takeIf { it > 0L } ?: run {
            _uiState.update { it.copy(errorBanner = "Cannot react to this message on the current Signal bridge.") }
            return false
        }
        val cleanEmoji = emoji.trim()
        if (cleanEmoji.isEmpty()) return false
        val visit = chatVisit
        val res = api.reactToMessage(chatId, numericId, cleanEmoji)
        if (chatVisit != visit) return res is SignalApiResult.Ok
        return when (res) {
            is SignalApiResult.Ok -> {
                val updatedMsg = res.value
                if (updatedMsg != null) {
                    _uiState.update { current ->
                        current.copy(
                            messages = current.messages.map { if (it.id == updatedMsg.id) updatedMsg else it },
                            errorBanner = null,
                        )
                    }
                } else {
                    loadHistory(chatId)
                }
                true
            }
            is SignalApiResult.Error -> {
                _uiState.update { it.copy(errorBanner = res.message) }
                false
            }
            is SignalApiResult.Unreachable -> {
                _uiState.update { it.copy(unreachable = true, errorBanner = res.message) }
                false
            }
            SignalApiResult.NotOffered -> {
                _uiState.update { it.copy(notOffered = true) }
                false
            }
        }
    }

    suspend fun confirmDeleteMessage(forEveryone: Boolean): Boolean {
        val state = _uiState.value
        val chatId = state.activeChatId ?: return false
        val target = state.pendingDeleteMessage ?: return false
        if (currentMessage(target)?.text != target.text) {
            _uiState.update { it.copy(pendingDeleteMessage = null, errorBanner = "Message changed. Review it again.") }
            return false
        }
        val numericId = target.numericId ?: run {
            _uiState.update {
                it.copy(
                    pendingDeleteMessage = null,
                    errorBanner = "Cannot delete this message on the current Signal bridge.",
                )
            }
            return false
        }
        if (state.mutatingMessageId != null) return false
        val effectiveForEveryone = forEveryone && target.isOutbound
        _uiState.update { it.copy(pendingDeleteMessage = null, mutatingMessageId = target.id, errorBanner = null) }
        val visit = chatVisit
        return try {
            val res = api.deleteMessage(chatId, numericId, effectiveForEveryone)
            if (chatVisit != visit) return res is SignalApiResult.Ok
            when (res) {
                is SignalApiResult.Ok -> {
                    val serverMsg = res.value
                    _uiState.update { current ->
                        val wasEditing = current.editingMessage?.id == target.id
                        val nextMessages = if (effectiveForEveryone && serverMsg?.deletedForEveryone == true) {
                            current.messages.map { if (it.id == target.id) serverMsg else it }
                        } else {
                            current.messages.filterNot { it.id == target.id }
                        }
                        current.copy(
                            messages = nextMessages,
                            replyingToMessage = if (current.replyingToMessage?.id == target.id) null else current.replyingToMessage,
                            editingMessage = if (wasEditing) null else current.editingMessage,
                            composerText = if (wasEditing) "" else current.composerText,
                            mutatingMessageId = null,
                            statusMessage = if (effectiveForEveryone) "Deleted for everyone." else "Message deleted.",
                            errorBanner = null,
                        )
                    }
                    refreshChats(isBackgroundPoll = true)
                    true
                }
                is SignalApiResult.Error -> {
                    _uiState.update { it.copy(mutatingMessageId = null, errorBanner = res.message) }
                    false
                }
                is SignalApiResult.Unreachable -> {
                    _uiState.update { it.copy(mutatingMessageId = null, unreachable = true, errorBanner = res.message) }
                    false
                }
                SignalApiResult.NotOffered -> {
                    _uiState.update { it.copy(mutatingMessageId = null, notOffered = true) }
                    false
                }
            }
        } catch (cancelled: CancellationException) {
            if (chatVisit == visit) _uiState.update { it.copy(mutatingMessageId = null) }
            throw cancelled
        }
    }

    suspend fun generateAiDraftReply(): Boolean {
        val state = _uiState.value
        val chat = state.activeChat ?: return false
        if (state.draftingReply || state.sendingMessage) return false
        if (isSensitiveThread(chat.id, state.messages)) {
            _uiState.update { it.copy(statusMessage = "AI reply draft is withheld on verification threads.") }
            return false
        }
        _uiState.update { it.copy(draftingReply = true, errorBanner = null, statusMessage = null) }
        val visit = chatVisit
        val revision = composerRevision
        val res = api.requestReplyDraft(chat, state.messages)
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

    fun setInChatSearchOpen(open: Boolean) {
        _uiState.update {
            it.copy(
                inChatSearchOpen = open,
                inChatSearchQuery = if (open) it.inChatSearchQuery else "",
                inChatSearchResults = if (open) it.inChatSearchResults else emptyList(),
            )
        }
    }

    fun updateInChatSearchQuery(query: String) {
        _uiState.update { it.copy(inChatSearchQuery = query) }
    }

    suspend fun runInChatSearch() {
        val chatId = _uiState.value.activeChatId ?: return
        val query = _uiState.value.inChatSearchQuery.trim()
        if (query.isEmpty()) {
            _uiState.update { it.copy(inChatSearchResults = emptyList()) }
            return
        }
        val visit = chatVisit
        val res = api.searchMessages(query, chatId = chatId)
        if (chatVisit != visit || _uiState.value.inChatSearchQuery.trim() != query) return
        when (res) {
            is SignalApiResult.Ok -> {
                val now = _uiState.value
                if (now.activeChatId == chatId && now.inChatSearchQuery.trim() == query) {
                    _uiState.update { it.copy(inChatSearchResults = res.value) }
                }
            }
            is SignalApiResult.Error -> _uiState.update { it.copy(errorBanner = res.message) }
            is SignalApiResult.Unreachable -> _uiState.update { it.copy(unreachable = true, errorBanner = res.message) }
            SignalApiResult.NotOffered -> _uiState.update { it.copy(notOffered = true) }
        }
    }

    suspend fun refreshProposal() {
        val state = _uiState.value
        if (!state.isLinked || state.proposalBusy) return
        val account = accountRevision
        val request = ++proposalRequest
        val res = api.getPendingProposal()
        if (account != accountRevision || request != proposalRequest) return
        if (res is SignalApiResult.Ok) _uiState.update { it.copy(pendingProposal = res.value) }
    }

    suspend fun decideProposal(expected: SignalSendProposal?, approve: Boolean): Boolean {
        val state = _uiState.value
        val proposal = state.pendingProposal ?: return false
        if (!state.isLinked || state.proposalBusy || proposal !== expected) return false
        val account = accountRevision
        val visit = chatVisit
        if (!_uiState.compareAndSet(state, state.copy(proposalBusy = true))) return false
        ++proposalRequest
        val res = try {
            api.decideProposal(proposal.id, proposal.revision, approve)
        } finally {
            if (account == accountRevision) {
                _uiState.update { it.copy(proposalBusy = false, pendingProposal = null) }
            }
        }
        if (account != accountRevision) return false
        return when (res) {
            is SignalApiResult.Ok -> {
                if (approve) {
                    refreshChats()
                    if (visit == chatVisit && _uiState.value.activeChatId == proposal.chatId) {
                        loadHistory(proposal.chatId)
                    }
                }
                true
            }
            is SignalApiResult.Error -> {
                _uiState.update { it.copy(errorBanner = res.message) }
                false
            }
            is SignalApiResult.Unreachable -> {
                _uiState.update { it.copy(unreachable = true, errorBanner = res.message) }
                false
            }
            SignalApiResult.NotOffered -> {
                _uiState.update { it.copy(notOffered = true) }
                false
            }
        }
    }

    internal fun canReplaceConversation(allowUntouchedPrefill: Boolean): Boolean {
        val state = _uiState.value
        return !state.reviewingAction && !state.sendingMessage && !state.draftingReply &&
            state.mutatingMessageId == null && state.editingMessage == null && state.replyingToMessage == null &&
            state.pendingAttachments.isEmpty() && (state.composerText.isBlank() ||
                (allowUntouchedPrefill && composerRevision == initialComposerRevision))
    }

    suspend fun handleDeepLink(parsed: ParsedSignalIntent) {
        val state = _uiState.value
        if (!state.isLinked) return
        val needle = parsed.chatQuery?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val phone = needle.takeIf { input -> input.all { it.isDigit() || it in "+- ()." } }
            ?.filter(Char::isDigit)?.takeIf { it.length >= 7 }
        val byId = state.chats.filter { it.id == needle || it.aci?.equals(needle, ignoreCase = true) == true }
        val matched = when {
            byId.isNotEmpty() -> byId.singleOrNull()
            phone != null -> state.chats.singleOrNull { it.number?.filter(Char::isDigit) == phone }
            else -> state.chats.singleOrNull { it.title.equals(needle, ignoreCase = true) }
        }
        if (matched == null) {
            reportError("Could not identify a unique Signal conversation. Choose the contact in Signal.")
            return
        }
        if (!canReplaceConversation(allowUntouchedPrefill = false)) {
            reportError("Finish or discard your current Signal draft before opening this link.")
            return
        }
        openChat(matched.id, prefillDraft = parsed.draftText)
    }

    fun dismissBanner() {
        _uiState.update { it.copy(errorBanner = null, statusMessage = null) }
    }

    private suspend fun loadHistory(chatId: String, markAsRead: Boolean = false, isBackgroundPoll: Boolean = false) {
        if (!presence.isResumed || chatId != _uiState.value.activeChatId) return
        val visit = chatVisit
        val request = ++historyRequest
        if (!isBackgroundPoll) {
            _uiState.update { it.copy(loadingMessages = true) }
        }
        val res = api.getHistory(chatId)
        if (visit != chatVisit || request != historyRequest) return
        when (res) {
            is SignalApiResult.Ok -> {
                val messages = res.value
                _uiState.update { current ->
                    current.copy(
                        messages = messages,
                        loadingMessages = false,
                        errorBanner = if (isBackgroundPoll && !current.unreachable) current.errorBanner else null,
                    )
                }
                if (presence.isResumed && (markAsRead || (_uiState.value.activeChat?.unreadCount ?: 0) > 0)) {
                    val newestNumericId = messages.mapNotNull { it.numericId }.maxOrNull()
                    if (newestNumericId != null) {
                        when (val readRes = api.markRead(chatId, newestNumericId)) {
                            is SignalApiResult.Ok -> {
                                if (!presence.isResumed || chatVisit != visit || request != historyRequest) return
                                val nextUnread = readRes.value
                                _uiState.update { state ->
                                    state.copy(
                                        chats = state.chats.map { row ->
                                            if (row.id == chatId) row.copy(unreadCount = nextUnread) else row
                                        },
                                        openedFromChat = state.openedFromChat?.let { row ->
                                            if (row.id == chatId) row.copy(unreadCount = nextUnread) else row
                                        },
                                    )
                                }
                            }
                            else -> {}
                        }
                    }
                }
            }
            is SignalApiResult.Error -> _uiState.update { it.copy(loadingMessages = false, errorBanner = res.message) }
            is SignalApiResult.Unreachable -> _uiState.update { it.copy(loadingMessages = false, unreachable = true, errorBanner = res.message) }
            SignalApiResult.NotOffered -> _uiState.update { it.copy(loadingMessages = false, notOffered = true) }
        }
    }

    companion object {
        const val MAX_PENDING_ATTACHMENTS = 4
        const val MAX_MESSAGE_ATTACHMENT_BYTES = 4 * 1024 * 1024
        const val MAX_CACHED_ATTACHMENT_BYTES = 16L * 1024 * 1024
        const val AUTO_LOAD_IMAGE_MAX_BYTES = 1024 * 1024

        fun withCachedPayload(
            payloads: Map<String, SignalAttachmentPayload>,
            attachmentId: String,
            payload: SignalAttachmentPayload,
        ): Map<String, SignalAttachmentPayload> {
            val kept = LinkedHashMap(payloads - attachmentId)
            kept[attachmentId] = payload
            var total = kept.values.sumOf { it.bytes.size.toLong() }
            val oldest = kept.keys.iterator()
            while (total > MAX_CACHED_ATTACHMENT_BYTES && oldest.hasNext()) {
                val id = oldest.next()
                if (id == attachmentId) continue
                total -= kept.getValue(id).bytes.size
                oldest.remove()
            }
            return kept
        }

        fun sortChats(chats: List<SignalChat>): List<SignalChat> =
            chats.sortedWith(
                compareByDescending<SignalChat> { it.lastMessageAt ?: 0L }
                    .thenByDescending { it.unreadCount > 0 }
                    .thenBy { it.title.lowercase(Locale.ROOT) },
            )

        fun isSensitiveThread(chatId: String, messages: List<SignalMessage>): Boolean =
            OtpRedactionGuard.looksLikeSensitiveThread(
                chatId = chatId,
                recentBodies = messages.filterNot { it.isOutbound }.flatMap { msg ->
                    buildList {
                        if (msg.text.isNotBlank()) add(msg.text)
                        for (att in msg.attachments) {
                            att.caption?.takeIf { it.isNotBlank() }?.let(::add)
                            att.fileName?.takeIf { it.isNotBlank() }?.let(::add)
                        }
                    }
                },
            )
    }
}

object SignalContextBuilder {
    fun fromState(state: SignalUiState): ForegroundContextSnapshot {
        if (state.reviewingAction) {
            return ForegroundContextSnapshot(
                view = "signal",
                route = "/signal/review",
                screen = "review",
                summary = "Signal review",
                sensitive = true,
            )
        }
        if (!state.isLinked) {
            return ForegroundContextSnapshot(
                view = "signal",
                route = "/signal/link",
                screen = "link",
                summary = if (state.isLinkingFlow) "Signal QR device linking (sensitive)" else "Signal device setup",
                sensitive = true,
            )
        }
        val active = state.activeChat
        if (active != null) {
            val sensitive = SignalStore.isSensitiveThread(active.id, state.messages)
            return ForegroundContextSnapshot(
                view = "signal",
                route = if (sensitive) "/signal/chat/redacted" else "/signal/chat/${active.id}",
                screen = "conversation",
                focusedEntityId = if (sensitive) null else active.id,
                summary = if (sensitive) "Signal verification thread (redacted)" else active.title,
                sensitive = sensitive,
                metadata = mapOf(
                    "type" to active.type,
                    "e2ee" to "true",
                    "messageCount" to state.messages.size.toString(),
                    "redacted" to sensitive.toString(),
                ),
            )
        }
        val unread = state.chats.sumOf { it.unreadCount }
        return ForegroundContextSnapshot(
            view = "signal",
            route = "/signal",
            screen = "chats",
            summary = "${state.chats.size} encrypted chats, $unread unread",
            sensitive = false,
            metadata = mapOf(
                "chatCount" to state.chats.size.toString(),
                "unreadCount" to unread.toString(),
                "e2ee" to "true",
            ),
        )
    }
}

object SignalAgentOpenHandler {
    suspend fun apply(store: SignalStore, verified: VerifiedAgentOpen): Boolean {
        val target = verified.parseTarget()
        if (target == null || !AlphaAgentOpenRouter.hostMatchesView(target.host, "signal")) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        val firstLower = target.firstSegment()?.lowercase(Locale.ROOT)
        val chatId = when {
            firstLower == "chat" || firstLower == "chats" -> target.secondSegment()
            else -> target.queryOrPayload("chat", "chatId", "id")
        }
        val draft = target.queryOrPayload("draft", "text", "body")
        val search = target.queryOrPayload("search", "q", "query")
        val toList = firstLower == "list" || firstLower == "inbox"
        if ((!chatId.isNullOrBlank() || !search.isNullOrBlank() || toList) &&
            !store.canReplaceConversation(allowUntouchedPrefill = true)
        ) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
            return false
        }
        if (!chatId.isNullOrBlank()) {
            if (!store.uiState.value.isLinked) {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                return false
            }
            store.openChat(chatId, prefillDraft = draft)
            verified.reply(true, """{"view":"signal","chat":"${BinderJsonCodec.escape(chatId)}"}""", null)
            return true
        }
        if (!search.isNullOrBlank()) {
            if (!store.uiState.value.isLinked) {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                return false
            }
            store.closeChat()
            store.updateSearchQuery(search)
            store.runSearch()
        } else if (store.uiState.value.isLinked && toList) {
            store.closeChat()
        }
        verified.reply(true, """{"view":"signal"}""", null)
        return true
    }
}

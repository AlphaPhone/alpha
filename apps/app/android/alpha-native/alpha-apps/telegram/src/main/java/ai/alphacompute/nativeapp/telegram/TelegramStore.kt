package ai.alphacompute.nativeapp.telegram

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

data class TelegramUiState(
    val status: TelegramAccountStatus? = null,
    val notOffered: Boolean = false,
    val unreachable: Boolean = false,
    val loadingStatus: Boolean = false,
    val authBusy: Boolean = false,
    val selectedCountry: TelegramCountry = TelegramPhoneNormalizer.defaultCountry,
    val phoneInput: String = "",
    val codeInput: String = "",
    val passwordInput: String = "",
    val filter: TelegramChatFilter = TelegramChatFilter.ALL,
    val searchQuery: String = "",
    val chats: List<TelegramChat> = emptyList(),
    val loadingChats: Boolean = false,
    val searchResults: TelegramSearchResults? = null,
    val contactMatches: List<TelegramChat> = emptyList(),
    val activeChatId: String? = null,
    val openedFromChat: TelegramChat? = null,
    val messages: List<TelegramMessage> = emptyList(),
    val loadingMessages: Boolean = false,
    val loadedChatId: String? = null,
    val inChatSearchOpen: Boolean = false,
    val inChatSearchQuery: String = "",
    val inChatSearchHits: List<TelegramMessage> = emptyList(),
    val composerText: String = "",
    val actionTarget: TelegramMessage? = null,
    val photoViewerOpen: Boolean = false,
    val replyingToMessage: TelegramMessage? = null,
    val editingMessage: TelegramMessage? = null,
    val pendingDeleteMessage: TelegramMessage? = null,
    val mutatingMessageId: Long? = null,
    val pendingMedia: TelegramPendingMedia? = null,
    val sendingMedia: Boolean = false,
    val sendingMessage: Boolean = false,
    val draftingReply: Boolean = false,
    val profileTargetChat: String? = null,
    val loadedProfile: TelegramPeerProfile? = null,
    val profileLoading: Boolean = false,
    val profileError: String? = null,
    val editProfileOpen: Boolean = false,
    val meAbout: String? = null,
    val stagedProfilePhoto: TelegramProfilePhotoUpload? = null,
    val clearProfilePhoto: Boolean = false,
    val savingProfile: Boolean = false,
    val editProfileError: String? = null,
    val forwardingMessage: TelegramMessage? = null,
    val forwardingToChatId: String? = null,
    val forwardError: String? = null,
    val pinnedMessageByChat: Map<String, Long> = emptyMap(),
    val pinningMessage: Boolean = false,
    val pendingProposal: TelegramProposal? = null,
    val proposalBusy: Boolean = false,
    val chatsMenuOpen: Boolean = false,
    val newChatDialogOpen: Boolean = false,
    val newChatUsername: String = "",
    val signOutConfirmOpen: Boolean = false,
    val statusMessage: String? = null,
    val errorBanner: String? = null,
) {
    val isSignedIn: Boolean
        get() = status?.isSignedIn == true

    val displayedChats: List<TelegramChat>
        get() {
            val needle = searchQuery.trim()
            if (needle.isEmpty()) return chats
            val local = chats.filter { chat ->
                chat.title.contains(needle, ignoreCase = true) ||
                    chat.username?.contains(needle, ignoreCase = true) == true ||
                    chat.lastMessage?.text?.contains(needle, ignoreCase = true) == true ||
                    (isSavedMessages(chat) && "Saved Messages".contains(needle, ignoreCase = true))
            }
            return (local + contactMatches + searchResults?.chats.orEmpty()).distinctBy { it.chat }
        }

    val activeChat: TelegramChat?
        get() = activeChatId?.let { id ->
            chats.firstOrNull { it.chat == id }
                ?: contactMatches.firstOrNull { it.chat == id }
                ?: searchResults?.chats?.firstOrNull { it.chat == id }
                ?: openedFromChat?.takeIf { it.chat == id }
        }

    val canSendMessage: Boolean
        get() = when {
            editingMessage != null -> composerText.isNotBlank() && !sendingMessage && mutatingMessageId == null
            else -> (composerText.isNotBlank() || pendingMedia != null) && !sendingMessage && !sendingMedia
        }

    val activePinnedMessageId: Long?
        get() = activeChatId?.let { pinnedMessageByChat[it] }

    val activePinnedMessage: TelegramMessage?
        get() = activePinnedMessageId?.let { pinnedId -> messages.firstOrNull { it.id == pinnedId } }

    fun isSavedMessages(chat: TelegramChat): Boolean {
        val ownerId = status?.user?.id
        return (ownerId != null && ownerId > 0L && chat.chat == "user:$ownerId") ||
            chat.title.equals("Saved Messages", ignoreCase = true)
    }
}

class TelegramStore(
    private val api: TelegramApiClient,
) {
    private val _uiState = MutableStateFlow(TelegramUiState())
    val uiState: StateFlow<TelegramUiState> = _uiState.asStateFlow()

    suspend fun refreshStatusAndData(isBackgroundPoll: Boolean = false) {
        if (!isBackgroundPoll) {
            _uiState.update { it.copy(loadingStatus = true) }
        }
        when (val result = api.getStatus()) {
            is TelegramApiResult.Ok -> {
                applyStatus(result.value, preserveLocalError = isBackgroundPoll)
                if (result.value.isSignedIn) {
                    refreshChats(isBackgroundPoll = isBackgroundPoll)
                    refreshProposal()
                    val openChat = _uiState.value.activeChatId
                    if (openChat != null) {
                        loadHistory(openChat, markAsRead = false, isBackgroundPoll = isBackgroundPoll)
                    }
                }
            }
            is TelegramApiResult.NotOffered -> {
                _uiState.update {
                    it.copy(
                        status = null,
                        notOffered = true,
                        unreachable = false,
                        loadingStatus = false,
                        chats = emptyList(),
                        contactMatches = emptyList(),
                        searchResults = null,
                        activeChatId = null,
                        openedFromChat = null,
                        messages = emptyList(),
                        loadedChatId = null,
                        loadingMessages = false,
                        replyingToMessage = null,
                        editingMessage = null,
                        actionTarget = null,
                        pendingDeleteMessage = null,
                        pendingMedia = null,
                        profileTargetChat = null,
                        loadedProfile = null,
                        editProfileOpen = false,
                        forwardingMessage = null,
                        pinnedMessageByChat = emptyMap(),
                        pendingProposal = null,
                    )
                }
            }
            is TelegramApiResult.Unreachable -> {
                _uiState.update {
                    it.copy(
                        unreachable = true,
                        loadingStatus = false,
                        errorBanner = result.message,
                    )
                }
            }
            is TelegramApiResult.Error -> {
                _uiState.update {
                    it.copy(
                        loadingStatus = false,
                        errorBanner = result.message,
                    )
                }
            }
        }
    }

    fun selectCountry(country: TelegramCountry) {
        _uiState.update { state ->
            val strippedPhone = TelegramPhoneNormalizer.stripCountryPrefix(state.phoneInput, state.selectedCountry.dial)
            state.copy(
                selectedCountry = country,
                phoneInput = strippedPhone,
                errorBanner = null,
            )
        }
    }

    fun updatePhoneInput(raw: String) {
        val matched = TelegramPhoneNormalizer.matchCountry(raw)
        _uiState.update { state ->
            state.copy(
                phoneInput = raw,
                selectedCountry = matched ?: state.selectedCountry,
                errorBanner = null,
            )
        }
    }

    fun updateCodeInput(raw: String) {
        val digitsOnly = raw.filter { it.isDigit() || it == '-' || it == ' ' }.take(12)
        _uiState.update { it.copy(codeInput = digitsOnly, errorBanner = null) }
    }

    fun updatePasswordInput(raw: String) {
        _uiState.update { it.copy(passwordInput = raw, errorBanner = null) }
    }

    suspend fun submitPhone(): Boolean {
        val state = _uiState.value
        if (state.status?.configured == false) {
            _uiState.update { it.copy(errorBanner = "Telegram sign-in is not set up on this phone.") }
            return false
        }
        val normalized = TelegramPhoneNormalizer.normalize(state.selectedCountry.dial, state.phoneInput)
            ?: run {
                _uiState.update { it.copy(errorBanner = "Enter a valid phone number.") }
                return false
            }
        return runAuthStep { api.submitPhone(normalized) }
    }

    suspend fun submitCode(): Boolean {
        val code = _uiState.value.codeInput.filter(Char::isDigit)
        if (code.length < 4) {
            _uiState.update { it.copy(errorBanner = "Enter the verification code sent by Telegram.") }
            return false
        }
        val ok = runAuthStep { api.submitCode(code) }
        if (ok && _uiState.value.isSignedIn) {
            _uiState.update { it.copy(codeInput = "", passwordInput = "") }
            refreshChats()
            refreshProposal()
        }
        return ok
    }

    suspend fun resendCode(): Boolean = runAuthStep { api.resendCode() }

    suspend fun submitPassword(): Boolean {
        val password = _uiState.value.passwordInput
        if (password.isBlank()) {
            _uiState.update { it.copy(errorBanner = "Enter your two-step verification password.") }
            return false
        }
        val ok = runAuthStep { api.submitPassword(password) }
        if (ok && _uiState.value.isSignedIn) {
            _uiState.update { it.copy(codeInput = "", passwordInput = "") }
            refreshChats()
            refreshProposal()
        }
        return ok
    }

    suspend fun startQrSignIn(): Boolean {
        if (_uiState.value.status?.configured == false) {
            _uiState.update { it.copy(errorBanner = "Telegram sign-in is not set up on this phone.") }
            return false
        }
        return runAuthStep { api.startQrSignIn() }
    }

    suspend fun backToPhoneEntry(): Boolean {
        _uiState.update { it.copy(codeInput = "", passwordInput = "") }
        return runAuthStep { api.backToPhone() }
    }

    fun setSignOutConfirmOpen(open: Boolean) {
        _uiState.update { it.copy(signOutConfirmOpen = open) }
    }

    suspend fun signOut(): Boolean {
        _uiState.update { it.copy(signOutConfirmOpen = false) }
        val ok = runAuthStep { api.signOut() }
        if (ok) {
            _uiState.update {
                it.copy(
                    chats = emptyList(),
                    contactMatches = emptyList(),
                    searchResults = null,
                    activeChatId = null,
                    openedFromChat = null,
                    messages = emptyList(),
                    loadedChatId = null,
                    loadingMessages = false,
                    composerText = "",
                    replyingToMessage = null,
                    editingMessage = null,
                    actionTarget = null,
                    pendingDeleteMessage = null,
                    pendingMedia = null,
                    profileTargetChat = null,
                    loadedProfile = null,
                    editProfileOpen = false,
                    meAbout = null,
                    stagedProfilePhoto = null,
                    clearProfilePhoto = false,
                    forwardingMessage = null,
                    pinnedMessageByChat = emptyMap(),
                    pendingProposal = null,
                    codeInput = "",
                    passwordInput = "",
                )
            }
        }
        return ok
    }

    suspend fun setFilter(filter: TelegramChatFilter) {
        _uiState.update { it.copy(filter = filter, chats = emptyList(), contactMatches = emptyList()) }
        refreshChats()
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { state ->
            if (state.searchQuery == query) state
            else state.copy(searchQuery = query, searchResults = null, contactMatches = emptyList(), loadingChats = false)
        }
    }

    suspend fun runSearch() {
        val state = _uiState.value
        val entered = state.searchQuery
        val query = entered.trim()
        if (query.isEmpty()) {
            _uiState.update { it.copy(searchResults = null) }
            refreshChats()
            return
        }
        val result = api.search(query)
        _uiState.update { current ->
            if (!current.isSignedIn || current.searchQuery != entered || current.status?.user?.id != state.status?.user?.id) return@update current
            when (result) {
                is TelegramApiResult.Ok -> current.copy(searchResults = result.value, errorBanner = null)
                is TelegramApiResult.Error -> current.copy(errorBanner = result.message)
                is TelegramApiResult.Unreachable -> current.copy(unreachable = true, errorBanner = result.message)
                TelegramApiResult.NotOffered -> current.copy(notOffered = true)
            }
        }
    }

    suspend fun refreshChats(isBackgroundPoll: Boolean = false) {
        val state = _uiState.value
        if (!state.isSignedIn) return
        if (!isBackgroundPoll) {
            _uiState.update { it.copy(loadingChats = true) }
        }
        val query = if (!isBackgroundPoll && state.chats.isEmpty()) "" else state.searchQuery.trim()
        val result = api.listChats(filter = state.filter, query = query)
        _uiState.update { current ->
            if (!current.isSignedIn || current.status?.user?.id != state.status?.user?.id ||
                current.filter != state.filter || (query.isNotEmpty() && current.searchQuery.trim() != query)
            ) return@update current
            when (result) {
                is TelegramApiResult.Ok -> {
                    val sorted = sortChats(result.value.chats)
                    current.copy(
                        chats = if (query.isEmpty()) sorted else current.chats,
                        contactMatches = if (query.isEmpty()) current.contactMatches else sorted,
                        loadingChats = false,
                        unreachable = false,
                        errorBanner = if (isBackgroundPoll && !current.unreachable) current.errorBanner else null,
                    )
                }
                is TelegramApiResult.Error -> current.copy(loadingChats = false, errorBanner = result.message)
                is TelegramApiResult.Unreachable -> current.copy(loadingChats = false, unreachable = true, errorBanner = result.message)
                TelegramApiResult.NotOffered -> current.copy(loadingChats = false, notOffered = true)
            }
        }
    }

    suspend fun openChat(chatId: String, prefillDraft: String? = null) {
        val existing = _uiState.value.chats.firstOrNull { it.chat == chatId }
            ?: _uiState.value.contactMatches.firstOrNull { it.chat == chatId }
            ?: _uiState.value.searchResults?.chats?.firstOrNull { it.chat == chatId }
        _uiState.update { state ->
            state.copy(
                activeChatId = chatId,
                openedFromChat = (existing ?: state.openedFromChat?.takeIf { it.chat == chatId })?.copy()
                    ?: TelegramChat(chat = chatId, title = chatId),
                messages = emptyList(),
                loadingMessages = false,
                loadedChatId = null,
                chatsMenuOpen = false,
                inChatSearchOpen = false,
                inChatSearchQuery = "",
                inChatSearchHits = emptyList(),
                composerText = prefillDraft?.trim() ?: "",
                replyingToMessage = null,
                editingMessage = null,
                actionTarget = null,
                pendingDeleteMessage = null,
                pendingMedia = null,
                profileTargetChat = null,
                forwardingMessage = null,
                errorBanner = null,
                statusMessage = null,
            )
        }
        api.setFrontChat(chatId)
        loadHistory(chatId, markAsRead = true)
    }

    suspend fun closeChat() {
        _uiState.update {
            it.copy(
                activeChatId = null,
                openedFromChat = null,
                messages = emptyList(),
                loadingMessages = false,
                loadedChatId = null,
                inChatSearchOpen = false,
                inChatSearchQuery = "",
                inChatSearchHits = emptyList(),
                composerText = "",
                replyingToMessage = null,
                editingMessage = null,
                actionTarget = null,
                pendingDeleteMessage = null,
                pendingMedia = null,
                profileTargetChat = null,
                forwardingMessage = null,
                statusMessage = null,
            )
        }
        api.setFrontChat("")
    }

    fun updateComposer(text: String) {
        _uiState.update { it.copy(composerText = text, errorBanner = null) }
    }

    fun setPhotoViewerOpen(open: Boolean) {
        _uiState.update { it.copy(photoViewerOpen = open) }
    }

    fun setActionTarget(message: TelegramMessage?) {
        _uiState.update { it.copy(actionTarget = message) }
    }

    fun startReply(message: TelegramMessage) {
        _uiState.update {
            it.copy(
                replyingToMessage = message,
                editingMessage = null,
                errorBanner = null,
            )
        }
    }

    fun cancelReply() {
        _uiState.update { it.copy(replyingToMessage = null) }
    }

    fun startEdit(message: TelegramMessage) {
        if (!message.out) return
        _uiState.update {
            it.copy(
                editingMessage = message,
                replyingToMessage = null,
                pendingMedia = null,
                composerText = message.text,
                errorBanner = null,
                statusMessage = null,
            )
        }
    }

    fun cancelEdit() {
        _uiState.update {
            it.copy(
                editingMessage = null,
                composerText = "",
                errorBanner = null,
            )
        }
    }

    fun requestDeleteMessage(message: TelegramMessage) {
        _uiState.update { it.copy(pendingDeleteMessage = message, errorBanner = null) }
    }

    fun dismissDeleteMessage() {
        _uiState.update { it.copy(pendingDeleteMessage = null) }
    }

    fun stageMedia(media: TelegramPendingMedia): Boolean {
        if (media.bytes.isEmpty()) {
            _uiState.update { it.copy(errorBanner = "That file is empty.") }
            return false
        }
        if (media.bytes.size > TelegramMediaPolicy.MAX_MEDIA_BYTES) {
            _uiState.update { it.copy(errorBanner = "Attachments must be 4 MB or smaller.") }
            return false
        }
        _uiState.update {
            it.copy(
                pendingMedia = media,
                editingMessage = null,
                errorBanner = null,
                statusMessage = null,
            )
        }
        return true
    }

    fun clearPendingMedia() {
        _uiState.update { it.copy(pendingMedia = null, errorBanner = null) }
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
        if (state.pendingMedia != null) {
            return sendPendingMedia(userInitiatedTap = true)
        }
        val chat = state.activeChat ?: return false
        if (!chat.canPost) {
            _uiState.update { it.copy(errorBanner = "This channel is read-only.") }
            return false
        }
        val text = state.composerText.trim()
        if (text.isEmpty() || state.sendingMessage) return false
        val replyToId = state.replyingToMessage?.id
        _uiState.update { it.copy(sendingMessage = true, errorBanner = null) }
        return try {
            when (val res = api.sendMessage(chat.chat, text, replyTo = replyToId)) {
                is TelegramApiResult.Ok -> {
                    val sent = res.value
                    _uiState.update { current ->
                        val merged = (current.messages.filterNot { it.id == sent.id } + sent)
                            .sortedWith(compareBy<TelegramMessage> { it.dateSec }.thenBy { it.id })
                        val updatedChats = current.chats.map { row ->
                            if (row.chat == chat.chat) row.copy(lastMessage = sent, unread = 0) else row
                        }
                        current.copy(
                            messages = merged,
                            chats = sortChats(updatedChats),
                            composerText = "",
                            replyingToMessage = null,
                            sendingMessage = false,
                            errorBanner = null,
                        )
                    }
                    true
                }
                is TelegramApiResult.Error -> {
                    _uiState.update { it.copy(sendingMessage = false, errorBanner = res.message) }
                    false
                }
                is TelegramApiResult.Unreachable -> {
                    _uiState.update { it.copy(sendingMessage = false, unreachable = true, errorBanner = res.message) }
                    false
                }
                TelegramApiResult.NotOffered -> {
                    _uiState.update { it.copy(sendingMessage = false, notOffered = true) }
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
        val chat = state.activeChat ?: return false
        val target = state.editingMessage ?: return false
        if (!chat.canPost) {
            _uiState.update { it.copy(errorBanner = "This channel is read-only.") }
            return false
        }
        val newText = state.composerText.trim()
        if (newText.isEmpty() || state.sendingMessage || state.mutatingMessageId != null) return false
        _uiState.update { it.copy(sendingMessage = true, mutatingMessageId = target.id, errorBanner = null) }
        return try {
            when (val res = api.editMessage(chat.chat, target.id, newText)) {
                is TelegramApiResult.Ok -> {
                    val serverMsg = res.value
                    val fallbackEditSec = System.currentTimeMillis() / 1_000L
                    _uiState.update { current ->
                        val updated = current.messages.map { msg ->
                            if (msg.id == target.id) {
                                serverMsg ?: msg.copy(text = newText, editDateSec = fallbackEditSec)
                            } else {
                                msg
                            }
                        }
                        current.copy(
                            messages = updated,
                            editingMessage = null,
                            composerText = "",
                            sendingMessage = false,
                            mutatingMessageId = null,
                            statusMessage = "Message updated.",
                            errorBanner = null,
                        )
                    }
                    true
                }
                is TelegramApiResult.Error -> {
                    _uiState.update { it.copy(sendingMessage = false, mutatingMessageId = null, errorBanner = res.message) }
                    false
                }
                is TelegramApiResult.Unreachable -> {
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
                TelegramApiResult.NotOffered -> {
                    _uiState.update { it.copy(sendingMessage = false, mutatingMessageId = null, notOffered = true) }
                    false
                }
            }
        } catch (cancelled: CancellationException) {
            _uiState.update { it.copy(sendingMessage = false, mutatingMessageId = null) }
            throw cancelled
        }
    }

    suspend fun confirmDeleteMessage(): Boolean {
        val state = _uiState.value
        val chat = state.activeChat ?: return false
        val target = state.pendingDeleteMessage ?: return false
        if (state.mutatingMessageId != null) return false
        _uiState.update { it.copy(pendingDeleteMessage = null, mutatingMessageId = target.id, errorBanner = null) }
        return try {
            when (val res = api.deleteMessages(chat.chat, listOf(target.id))) {
                is TelegramApiResult.Ok -> {
                    _uiState.update { current ->
                        val wasEditing = current.editingMessage?.id == target.id
                        current.copy(
                            messages = current.messages.filterNot { it.id == target.id },
                            replyingToMessage = if (current.replyingToMessage?.id == target.id) null else current.replyingToMessage,
                            editingMessage = if (wasEditing) null else current.editingMessage,
                            composerText = if (wasEditing) "" else current.composerText,
                            mutatingMessageId = null,
                            statusMessage = "Message deleted.",
                            errorBanner = null,
                        )
                    }
                    refreshChats(isBackgroundPoll = true)
                    true
                }
                is TelegramApiResult.Error -> {
                    _uiState.update { it.copy(mutatingMessageId = null, errorBanner = res.message) }
                    false
                }
                is TelegramApiResult.Unreachable -> {
                    _uiState.update { it.copy(mutatingMessageId = null, unreachable = true, errorBanner = res.message) }
                    false
                }
                TelegramApiResult.NotOffered -> {
                    _uiState.update { it.copy(mutatingMessageId = null, notOffered = true) }
                    false
                }
            }
        } catch (cancelled: CancellationException) {
            _uiState.update { it.copy(mutatingMessageId = null) }
            throw cancelled
        }
    }

    suspend fun reactToMessage(messageId: Long, emoji: String): Boolean {
        val state = _uiState.value
        val chat = state.activeChat ?: return false
        val cleanEmoji = emoji.trim()
        if (cleanEmoji.isEmpty()) return false
        return try {
            when (val res = api.reactToMessage(chat.chat, messageId, cleanEmoji)) {
                is TelegramApiResult.Ok -> {
                    val updatedMsg = res.value
                    if (updatedMsg != null) {
                        _uiState.update { current ->
                            current.copy(
                                messages = current.messages.map { if (it.id == updatedMsg.id) updatedMsg else it },
                                errorBanner = null,
                            )
                        }
                    } else {
                        loadHistory(chat.chat, markAsRead = false)
                    }
                    true
                }
                is TelegramApiResult.Error -> {
                    _uiState.update { it.copy(errorBanner = res.message) }
                    false
                }
                is TelegramApiResult.Unreachable -> {
                    _uiState.update { it.copy(unreachable = true, errorBanner = res.message) }
                    false
                }
                TelegramApiResult.NotOffered -> {
                    _uiState.update { it.copy(notOffered = true) }
                    false
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        }
    }

    suspend fun sendPendingMedia(userInitiatedTap: Boolean = true): Boolean {
        if (!userInitiatedTap) return false
        val state = _uiState.value
        val chat = state.activeChat ?: return false
        if (!chat.canPost) {
            _uiState.update { it.copy(errorBanner = "This channel is read-only.") }
            return false
        }
        val media = state.pendingMedia ?: return false
        if (state.sendingMedia || state.sendingMessage) return false
        val caption = state.composerText.trim().takeIf { it.isNotEmpty() }
        val replyToId = state.replyingToMessage?.id
        _uiState.update { it.copy(sendingMedia = true, errorBanner = null, statusMessage = null) }
        return try {
            when (val res = api.sendMedia(chat.chat, media, caption = caption, replyTo = replyToId)) {
                is TelegramApiResult.Ok -> {
                    val sent = res.value
                    _uiState.update { current ->
                        val merged = (current.messages.filterNot { it.id == sent.id } + sent)
                            .sortedWith(compareBy<TelegramMessage> { it.dateSec }.thenBy { it.id })
                        val updatedChats = current.chats.map { row ->
                            if (row.chat == chat.chat) row.copy(lastMessage = sent, unread = 0) else row
                        }
                        current.copy(
                            messages = merged,
                            chats = sortChats(updatedChats),
                            pendingMedia = null,
                            replyingToMessage = null,
                            composerText = "",
                            sendingMedia = false,
                            statusMessage = "Sent ${media.fileName}.",
                            errorBanner = null,
                        )
                    }
                    true
                }
                is TelegramApiResult.Error -> {
                    _uiState.update { it.copy(sendingMedia = false, errorBanner = res.message) }
                    false
                }
                is TelegramApiResult.Unreachable -> {
                    _uiState.update { it.copy(sendingMedia = false, unreachable = true, errorBanner = res.message) }
                    false
                }
                TelegramApiResult.NotOffered -> {
                    _uiState.update { it.copy(sendingMedia = false, notOffered = true) }
                    false
                }
            }
        } catch (cancelled: CancellationException) {
            _uiState.update { it.copy(sendingMedia = false) }
            throw cancelled
        }
    }

    suspend fun generateAiDraftReply(): Boolean {
        val state = _uiState.value
        val chat = state.activeChat ?: return false
        if (state.draftingReply) return false
        if (isChatSensitive(chat, state.messages)) {
            _uiState.update { it.copy(statusMessage = "AI reply draft is withheld on verification threads.") }
            return false
        }
        _uiState.update { it.copy(draftingReply = true, errorBanner = null, statusMessage = null) }
        return when (val result = api.requestReplyDraft(chat, state.messages)) {
            is ReplyDraftResult.Drafted -> {
                _uiState.update { current ->
                    if (current.activeChatId == chat.chat) {
                        current.copy(
                            composerText = result.draft,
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
                _uiState.update {
                    it.copy(
                        draftingReply = false,
                        statusMessage = "No reply suggestion available for this thread.",
                    )
                }
                false
            }
            is ReplyDraftResult.Failed -> {
                _uiState.update {
                    it.copy(
                        draftingReply = false,
                        errorBanner = result.reason,
                    )
                }
                false
            }
        }
    }

    fun openForwardSheet(message: TelegramMessage) {
        _uiState.update {
            it.copy(
                forwardingMessage = message,
                forwardingToChatId = null,
                forwardError = null,
            )
        }
    }

    fun closeForwardSheet() {
        _uiState.update {
            it.copy(
                forwardingMessage = null,
                forwardingToChatId = null,
                forwardError = null,
            )
        }
    }

    suspend fun forwardMessageTo(targetChatId: String, dropAuthor: Boolean = false): Boolean {
        val state = _uiState.value
        val sourceChatId = state.activeChatId ?: return false
        val targetMsg = state.forwardingMessage ?: return false
        if (state.forwardingToChatId != null) return false
        _uiState.update { it.copy(forwardingToChatId = targetChatId, forwardError = null) }
        return try {
            when (val res = api.forwardMessages(sourceChatId, targetChatId, listOf(targetMsg.id), dropAuthor = dropAuthor)) {
                is TelegramApiResult.Ok -> {
                    val destinationTitle = _uiState.value.chats.firstOrNull { it.chat == targetChatId }?.title ?: targetChatId
                    _uiState.update {
                        it.copy(
                            forwardingMessage = null,
                            forwardingToChatId = null,
                            forwardError = null,
                            statusMessage = "Forwarded to $destinationTitle.",
                        )
                    }
                    refreshChats(isBackgroundPoll = true)
                    if (_uiState.value.activeChatId == targetChatId) {
                        loadHistory(targetChatId, markAsRead = false)
                    }
                    true
                }
                is TelegramApiResult.Error -> {
                    _uiState.update { it.copy(forwardingToChatId = null, forwardError = res.message) }
                    false
                }
                is TelegramApiResult.Unreachable -> {
                    _uiState.update { it.copy(forwardingToChatId = null, unreachable = true, forwardError = res.message) }
                    false
                }
                TelegramApiResult.NotOffered -> {
                    _uiState.update { it.copy(forwardingToChatId = null, notOffered = true) }
                    false
                }
            }
        } catch (cancelled: CancellationException) {
            _uiState.update { it.copy(forwardingToChatId = null) }
            throw cancelled
        }
    }

    suspend fun pinMessage(messageId: Long, unpin: Boolean = false): Boolean {
        val state = _uiState.value
        val chat = state.activeChat ?: return false
        if (state.pinningMessage) return false
        _uiState.update { it.copy(pinningMessage = true, errorBanner = null) }
        return try {
            when (val res = api.pinMessage(chat.chat, messageId, unpin = unpin)) {
                is TelegramApiResult.Ok -> {
                    val result = res.value
                    _uiState.update { current ->
                        val nextPinned = if (result.pinned) {
                            current.pinnedMessageByChat + (result.chat to result.messageId)
                        } else {
                            current.pinnedMessageByChat - result.chat
                        }
                        current.copy(
                            pinnedMessageByChat = nextPinned,
                            pinningMessage = false,
                            statusMessage = if (result.pinned) "Message pinned." else "Message unpinned.",
                            errorBanner = null,
                        )
                    }
                    true
                }
                is TelegramApiResult.Error -> {
                    _uiState.update { it.copy(pinningMessage = false, errorBanner = res.message) }
                    false
                }
                is TelegramApiResult.Unreachable -> {
                    _uiState.update { it.copy(pinningMessage = false, unreachable = true, errorBanner = res.message) }
                    false
                }
                TelegramApiResult.NotOffered -> {
                    _uiState.update { it.copy(pinningMessage = false, notOffered = true) }
                    false
                }
            }
        } catch (cancelled: CancellationException) {
            _uiState.update { it.copy(pinningMessage = false) }
            throw cancelled
        }
    }

    suspend fun openProfile(chatId: String, append: Boolean = false, offset: Int = 0): Boolean {
        val cleanChat = chatId.trim()
        if (cleanChat.isEmpty()) return false
        _uiState.update { current ->
            current.copy(
                profileTargetChat = cleanChat,
                loadedProfile = current.loadedProfile?.takeIf { it.chat == cleanChat },
                profileLoading = true,
                profileError = null,
            )
        }
        return try {
            when (val res = api.getProfile(cleanChat, offset = offset)) {
                is TelegramApiResult.Ok -> {
                    val loaded = res.value
                    val ownerPeer = _uiState.value.status?.user?.peerKey
                    _uiState.update { current ->
                        if (current.profileTargetChat != cleanChat) {
                            current.copy(profileLoading = false)
                        } else {
                            val merged = mergeProfileMembers(current.loadedProfile, loaded, cleanChat, append)
                            current.copy(
                                loadedProfile = merged,
                                profileLoading = false,
                                profileError = null,
                                meAbout = if (ownerPeer != null && ownerPeer == cleanChat) {
                                    loaded.about ?: current.meAbout ?: ""
                                } else {
                                    current.meAbout
                                },
                            )
                        }
                    }
                    true
                }
                is TelegramApiResult.Error -> {
                    _uiState.update { current ->
                        if (current.profileTargetChat == cleanChat) {
                            current.copy(profileLoading = false, profileError = res.message)
                        } else {
                            current.copy(profileLoading = false)
                        }
                    }
                    false
                }
                is TelegramApiResult.Unreachable -> {
                    _uiState.update { current ->
                        current.copy(
                            profileLoading = false,
                            unreachable = true,
                            profileError = if (current.profileTargetChat == cleanChat) res.message else current.profileError,
                        )
                    }
                    false
                }
                TelegramApiResult.NotOffered -> {
                    _uiState.update { it.copy(profileLoading = false, notOffered = true) }
                    false
                }
            }
        } catch (cancelled: CancellationException) {
            _uiState.update { it.copy(profileLoading = false) }
            throw cancelled
        }
    }

    suspend fun loadMoreProfileMembers(): Boolean {
        val current = _uiState.value
        val target = current.profileTargetChat ?: return false
        val nextOffset = current.loadedProfile?.takeIf { it.chat == target }?.nextMembersOffset ?: return false
        if (current.profileLoading) return false
        return openProfile(target, append = true, offset = nextOffset)
    }

    fun closeProfile() {
        _uiState.update {
            it.copy(
                profileTargetChat = null,
                profileLoading = false,
                profileError = null,
            )
        }
    }

    suspend fun openEditProfile() {
        _uiState.update {
            it.copy(
                editProfileOpen = true,
                stagedProfilePhoto = null,
                clearProfilePhoto = false,
                editProfileError = null,
            )
        }
        val ownerPeer = _uiState.value.status?.user?.peerKey ?: return
        if (_uiState.value.meAbout == null) {
            try {
                when (val res = api.getProfile(ownerPeer)) {
                    is TelegramApiResult.Ok -> {
                        _uiState.update { it.copy(meAbout = res.value.about ?: "") }
                    }
                    else -> Unit
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            }
        }
    }

    fun closeEditProfile() {
        _uiState.update {
            it.copy(
                editProfileOpen = false,
                stagedProfilePhoto = null,
                clearProfilePhoto = false,
                savingProfile = false,
                editProfileError = null,
            )
        }
    }

    fun stageProfilePhoto(upload: TelegramProfilePhotoUpload) {
        _uiState.update {
            it.copy(
                stagedProfilePhoto = upload,
                clearProfilePhoto = false,
                editProfileError = null,
            )
        }
    }

    fun markClearProfilePhoto() {
        _uiState.update {
            it.copy(
                stagedProfilePhoto = null,
                clearProfilePhoto = true,
                editProfileError = null,
            )
        }
    }

    fun reportEditProfileError(message: String) {
        _uiState.update { it.copy(editProfileError = message) }
    }

    suspend fun saveMeProfile(firstName: String, lastName: String, about: String): Boolean {
        val state = _uiState.value
        if (state.savingProfile) return false
        val owner = state.status?.user
        val cleanFirst = firstName.trim()
        val cleanLast = lastName.trim()
        val cleanAbout = about.trim().take(140)
        if (cleanFirst.isEmpty()) {
            _uiState.update { it.copy(editProfileError = "First name is required.") }
            return false
        }
        val firstParam = cleanFirst.takeIf { it != owner?.firstName.orEmpty() }
        val lastParam = cleanLast.takeIf { it != owner?.lastName.orEmpty() }
        val aboutParam = cleanAbout.takeIf { it != (state.meAbout ?: "") }
        val photoParam = state.stagedProfilePhoto
        val clearParam = state.clearProfilePhoto && photoParam == null
        if (firstParam == null && lastParam == null && aboutParam == null && photoParam == null && !clearParam) {
            closeEditProfile()
            return true
        }
        _uiState.update { it.copy(savingProfile = true, editProfileError = null) }
        return try {
            when (
                val res = api.updateMeProfile(
                    firstName = firstParam,
                    lastName = lastParam,
                    about = aboutParam,
                    photo = photoParam,
                    clearPhoto = clearParam,
                )
            ) {
                is TelegramApiResult.Ok -> {
                    val updated = res.value
                    _uiState.update { current ->
                        current.copy(
                            status = current.status?.copy(user = updated.user),
                            meAbout = updated.about ?: cleanAbout,
                            editProfileOpen = false,
                            stagedProfilePhoto = null,
                            clearProfilePhoto = false,
                            savingProfile = false,
                            editProfileError = null,
                            statusMessage = "Telegram profile updated.",
                        )
                    }
                    refreshStatusAndData(isBackgroundPoll = true)
                    true
                }
                is TelegramApiResult.Error -> {
                    _uiState.update { it.copy(savingProfile = false, editProfileError = res.message) }
                    false
                }
                is TelegramApiResult.Unreachable -> {
                    _uiState.update { it.copy(savingProfile = false, unreachable = true, editProfileError = res.message) }
                    false
                }
                TelegramApiResult.NotOffered -> {
                    _uiState.update { it.copy(savingProfile = false, notOffered = true) }
                    false
                }
            }
        } catch (cancelled: CancellationException) {
            _uiState.update { it.copy(savingProfile = false) }
            throw cancelled
        }
    }

    private fun mergeProfileMembers(
        previous: TelegramPeerProfile?,
        loaded: TelegramPeerProfile,
        chatId: String,
        append: Boolean,
    ): TelegramPeerProfile {
        if (!append || previous == null || previous.chat != chatId || previous.members.isEmpty()) {
            return loaded
        }
        val seen = previous.members.mapTo(HashSet()) { it.id }
        val combined = previous.members + loaded.members.filter { seen.add(it.id) }
        return loaded.copy(members = combined)
    }

    suspend fun toggleMuteActiveChat() {
        val chat = _uiState.value.activeChat ?: return
        val nextMuted = !chat.isMuted
        when (val res = api.setMuted(chat.chat, nextMuted)) {
            is TelegramApiResult.Ok -> {
                _uiState.update { state ->
                    state.copy(
                        chats = state.chats.map { if (it.chat == chat.chat) it.copy(muteUntil = res.value) else it },
                        openedFromChat = state.openedFromChat?.let {
                            if (it.chat == chat.chat) it.copy(muteUntil = res.value) else it
                        },
                    )
                }
            }
            is TelegramApiResult.Error -> _uiState.update { it.copy(errorBanner = res.message) }
            is TelegramApiResult.Unreachable -> _uiState.update { it.copy(unreachable = true, errorBanner = res.message) }
            TelegramApiResult.NotOffered -> _uiState.update { it.copy(notOffered = true) }
        }
    }

    fun setInChatSearchOpen(open: Boolean) {
        _uiState.update {
            it.copy(
                inChatSearchOpen = open,
                inChatSearchQuery = if (open) it.inChatSearchQuery else "",
                inChatSearchHits = if (open) it.inChatSearchHits else emptyList(),
            )
        }
    }

    fun updateInChatSearchQuery(query: String) {
        _uiState.update { it.copy(inChatSearchQuery = query) }
    }

    suspend fun runInChatSearch() {
        val state = _uiState.value
        val chatId = state.activeChatId ?: return
        if (!state.inChatSearchOpen) return
        val query = state.inChatSearchQuery.trim()
        if (query.isEmpty()) {
            _uiState.update { it.copy(inChatSearchHits = emptyList()) }
            return
        }
        val result = api.search(query, chat = chatId)
        _uiState.update { current ->
            if (!current.isSignedIn || current.activeChatId != chatId || !current.inChatSearchOpen ||
                current.inChatSearchQuery != state.inChatSearchQuery
            ) return@update current
            when (result) {
                is TelegramApiResult.Ok -> current.copy(inChatSearchHits = result.value.messages)
                is TelegramApiResult.Error -> current.copy(errorBanner = result.message)
                is TelegramApiResult.Unreachable -> current.copy(unreachable = true, errorBanner = result.message)
                TelegramApiResult.NotOffered -> current.copy(notOffered = true)
            }
        }
    }

    fun setChatsMenuOpen(open: Boolean) {
        _uiState.update { it.copy(chatsMenuOpen = open) }
    }

    fun setNewChatDialogOpen(open: Boolean) {
        _uiState.update {
            it.copy(
                newChatDialogOpen = open,
                chatsMenuOpen = false,
                newChatUsername = if (open) it.newChatUsername else "",
            )
        }
    }

    fun updateNewChatUsername(raw: String) {
        _uiState.update { it.copy(newChatUsername = raw) }
    }

    suspend fun resolveAndOpenUsername(rawName: String, prefillDraft: String? = null): Boolean {
        val cleaned = rawName.trim().removePrefix("@")
        if (cleaned.isEmpty()) return false
        return when (val res = api.resolveUsername(cleaned)) {
            is TelegramApiResult.Ok -> {
                val user = res.value
                val chatId = "user:${user.id}"
                val resolvedChat = TelegramChat(
                    chat = chatId,
                    title = user.displayName,
                    kind = "DirectMessage",
                    username = user.username,
                )
                _uiState.update {
                    it.copy(
                        newChatDialogOpen = false,
                        newChatUsername = "",
                        openedFromChat = resolvedChat,
                    )
                }
                openChat(chatId, prefillDraft = prefillDraft)
                true
            }
            is TelegramApiResult.Error -> {
                _uiState.update { it.copy(errorBanner = res.message) }
                false
            }
            is TelegramApiResult.Unreachable -> {
                _uiState.update { it.copy(unreachable = true, errorBanner = res.message) }
                false
            }
            TelegramApiResult.NotOffered -> {
                _uiState.update { it.copy(notOffered = true) }
                false
            }
        }
    }

    suspend fun handleDeepLink(parsed: ParsedTelegramIntent) {
        if (!_uiState.value.isSignedIn) return
        when {
            parsed.chatId != null -> openChat(parsed.chatId, prefillDraft = parsed.draftText)
            parsed.username != null -> resolveAndOpenUsername(parsed.username, prefillDraft = parsed.draftText)
            parsed.phone != null -> resolveAndOpenUsername(parsed.phone, prefillDraft = parsed.draftText)
        }
    }

    suspend fun refreshProposal() {
        if (!_uiState.value.isSignedIn) return
        when (val res = api.getPendingProposal()) {
            is TelegramApiResult.Ok -> _uiState.update { it.copy(pendingProposal = res.value) }
            else -> {}
        }
    }

    suspend fun approvePendingProposal(): Boolean {
        val proposal = _uiState.value.pendingProposal ?: return false
        _uiState.update { it.copy(proposalBusy = true) }
        return when (val res = api.approveProposal(proposal.id, proposal.revision)) {
            is TelegramApiResult.Ok -> {
                _uiState.update { it.copy(pendingProposal = null, proposalBusy = false) }
                refreshChats()
                if (_uiState.value.activeChatId == proposal.chat) {
                    loadHistory(proposal.chat, markAsRead = false)
                }
                true
            }
            is TelegramApiResult.Error -> {
                _uiState.update { it.copy(proposalBusy = false, errorBanner = res.message) }
                false
            }
            is TelegramApiResult.Unreachable -> {
                _uiState.update { it.copy(proposalBusy = false, unreachable = true, errorBanner = res.message) }
                false
            }
            TelegramApiResult.NotOffered -> {
                _uiState.update { it.copy(proposalBusy = false, notOffered = true) }
                false
            }
        }
    }

    suspend fun declinePendingProposal(): Boolean {
        val proposal = _uiState.value.pendingProposal ?: return false
        _uiState.update { it.copy(proposalBusy = true) }
        return when (val res = api.declineProposal(proposal.id)) {
            is TelegramApiResult.Ok -> {
                _uiState.update { it.copy(pendingProposal = null, proposalBusy = false) }
                true
            }
            is TelegramApiResult.Error -> {
                _uiState.update { it.copy(proposalBusy = false, errorBanner = res.message) }
                false
            }
            is TelegramApiResult.Unreachable -> {
                _uiState.update { it.copy(proposalBusy = false, unreachable = true, errorBanner = res.message) }
                false
            }
            TelegramApiResult.NotOffered -> {
                _uiState.update { it.copy(proposalBusy = false, notOffered = true) }
                false
            }
        }
    }

    fun dismissBanner() {
        _uiState.update { it.copy(errorBanner = null, statusMessage = null) }
    }

    private suspend fun loadHistory(chatId: String, markAsRead: Boolean, isBackgroundPoll: Boolean = false) {
        val opened = _uiState.value.openedFromChat
        if (_uiState.value.activeChatId != chatId) return
        if (!isBackgroundPoll) _uiState.update { it.copy(loadingMessages = true) }
        val res = api.getHistory(chatId)
        val current = _uiState.value
        if (!current.isSignedIn || current.activeChatId != chatId || current.openedFromChat !== opened) return
        when (res) {
            is TelegramApiResult.Ok -> {
                val messages = res.value
                _uiState.update { current ->
                    current.copy(
                        messages = messages,
                        loadingMessages = false,
                        loadedChatId = chatId,
                        errorBanner = if (isBackgroundPoll && !current.unreachable) current.errorBanner else null,
                    )
                }
                val newestId = messages.maxOfOrNull { it.id } ?: 0L
                if (markAsRead && newestId > 0L) {
                    api.markRead(chatId, newestId)
                    _uiState.update { state ->
                        if (state.openedFromChat !== opened || !state.isSignedIn) return@update state
                        state.copy(
                            chats = state.chats.map { row ->
                                if (row.chat == chatId) row.copy(unread = 0, mentions = 0) else row
                            },
                        )
                    }
                }
            }
            is TelegramApiResult.Error -> _uiState.update {
                if (it.activeChatId == chatId) it.copy(loadingMessages = false, loadedChatId = null, errorBanner = res.message) else it
            }
            is TelegramApiResult.Unreachable -> _uiState.update {
                if (it.activeChatId == chatId) it.copy(loadingMessages = false, loadedChatId = null, unreachable = true, errorBanner = res.message) else it
            }
            TelegramApiResult.NotOffered -> _uiState.update {
                if (it.activeChatId == chatId) it.copy(loadingMessages = false, loadedChatId = null, notOffered = true) else it
            }
        }
    }

    private suspend fun runAuthStep(block: suspend () -> TelegramApiResult<TelegramAccountStatus>): Boolean {
        _uiState.update { it.copy(authBusy = true, errorBanner = null) }
        return when (val res = block()) {
            is TelegramApiResult.Ok -> {
                applyStatus(res.value)
                _uiState.update { it.copy(authBusy = false) }
                true
            }
            is TelegramApiResult.Error -> {
                _uiState.update { it.copy(authBusy = false, errorBanner = res.message) }
                false
            }
            is TelegramApiResult.Unreachable -> {
                _uiState.update { it.copy(authBusy = false, unreachable = true, errorBanner = res.message) }
                false
            }
            TelegramApiResult.NotOffered -> {
                _uiState.update { it.copy(authBusy = false, notOffered = true) }
                false
            }
        }
    }

    private fun applyStatus(status: TelegramAccountStatus, preserveLocalError: Boolean = false) {
        _uiState.update { current ->
            val session = if (current.isSignedIn && (!status.isSignedIn || current.status?.user?.id != status.user?.id)) {
                TelegramUiState(selectedCountry = current.selectedCountry)
            } else current
            val serverTrouble = status.troubleMessage()
            val nextError = when {
                serverTrouble != null -> serverTrouble
                preserveLocalError && !session.unreachable -> session.errorBanner
                else -> null
            }
            session.copy(
                status = status,
                notOffered = false,
                unreachable = false,
                loadingStatus = false,
                errorBanner = nextError,
            )
        }
    }

    companion object {
        fun sortChats(chats: List<TelegramChat>): List<TelegramChat> =
            chats.sortedWith(
                compareByDescending<TelegramChat> { it.pinned }
                    .thenByDescending { it.lastMessage?.dateSec ?: 0L }
                    .thenByDescending { it.unread > 0 }
                    .thenBy { it.title.lowercase(Locale.ROOT) },
            )

        fun isChatSensitive(chat: TelegramChat, messages: List<TelegramMessage>): Boolean =
            OtpRedactionGuard.looksLikeSensitiveThread(
                chatId = chat.chat,
                recentBodies = messages.filterNot { it.out }.map { it.text },
            )
    }
}

object TelegramContextBuilder {
    fun fromState(state: TelegramUiState): ForegroundContextSnapshot {
        if (!state.isSignedIn || state.authBusy || state.signOutConfirmOpen) {
            return ForegroundContextSnapshot(
                view = "telegram",
                route = "/telegram/auth",
                screen = "auth",
                summary = "Telegram sign-in",
                sensitive = true,
                metadata = mapOf("stage" to (state.status?.stage?.wireName ?: "Unknown")),
            )
        }
        val active = state.activeChat
        if (!state.canOfferScreen()) {
            return ForegroundContextSnapshot(view = "telegram", route = "/telegram", screen = "private", sensitive = true)
        }
        if (active != null) {
            return ForegroundContextSnapshot(
                view = "telegram",
                route = "/telegram/chat/${active.chat}",
                screen = "conversation",
                focusedEntityId = active.chat,
                summary = active.title,
                sensitive = false,
                metadata = mapOf(
                    "kind" to active.kind,
                    "messageCount" to state.messages.size.toString(),
                    "redacted" to "false",
                ),
            )
        }
        val totalUnread = state.chats.sumOf { it.unread }
        return ForegroundContextSnapshot(
            view = "telegram",
            route = "/telegram",
            screen = "chats",
            summary = "${state.chats.size} chats, $totalUnread unread",
            sensitive = false,
            metadata = mapOf(
                "chatCount" to state.chats.size.toString(),
                "unreadCount" to totalUnread.toString(),
            ),
        )
    }
}

object TelegramAgentOpenHandler {
    suspend fun apply(store: TelegramStore, verified: VerifiedAgentOpen): Boolean {
        val target = verified.parseTarget()
        if (target == null || !AlphaAgentOpenRouter.hostMatchesView(target.host, "telegram")) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        val firstLower = target.firstSegment()?.lowercase(Locale.ROOT)
        val chatId = when {
            firstLower == "chat" || firstLower == "chats" -> target.secondSegment()
            else -> target.queryOrPayload("chat", "chatId")
        }
        val draft = target.queryOrPayload("draft", "text", "body")
        if (!chatId.isNullOrBlank()) {
            if (!store.uiState.value.isSignedIn) {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                return false
            }
            store.openChat(chatId, prefillDraft = draft)
            verified.reply(true, """{"view":"telegram","chat":"${BinderJsonCodec.escape(chatId)}"}""", null)
            return true
        }
        val username = target.queryOrPayload("username", "user")
        if (!username.isNullOrBlank()) {
            if (!store.uiState.value.isSignedIn) {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                return false
            }
            val opened = store.resolveAndOpenUsername(username, prefillDraft = draft)
            if (!opened) {
                verified.reply(false, null, "NotFound")
                return false
            }
            verified.reply(true, """{"view":"telegram","username":"${BinderJsonCodec.escape(username)}"}""", null)
            return true
        }
        val search = target.queryOrPayload("search", "q", "query")
        if (!search.isNullOrBlank()) {
            if (!store.uiState.value.isSignedIn) {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                return false
            }
            store.closeChat()
            store.updateSearchQuery(search)
            store.runSearch()
        } else if (store.uiState.value.isSignedIn && (firstLower == "list" || firstLower == "inbox")) {
            store.closeChat()
        }
        verified.reply(true, """{"view":"telegram"}""", null)
        return true
    }
}

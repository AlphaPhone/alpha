package ai.alphacompute.nativeapp.telegram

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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class TelegramUiState(
    val status: TelegramAccountStatus? = null,
    val notOffered: Boolean = false,
    val unreachable: Boolean = false,
    val loadingStatus: Boolean = false,
    val checkingIdentity: Boolean = false,
    val authBusy: Boolean = false,
    val selectedCountry: TelegramCountry = TelegramPhoneNormalizer.defaultCountry,
    val phoneInput: String = "",
    val codeInput: String = "",
    val passwordInput: String = "",
    val filter: TelegramChatFilter = TelegramChatFilter.ALL,
    val searchQuery: String = "",
    internal val searchEdit: Any = Any(),
    val contactMatches: List<TelegramChat> = emptyList(),
    val chats: List<TelegramChat> = emptyList(),
    val loadingChats: Boolean = false,
    val searchResults: TelegramSearchResults? = null,
    val activeChatId: String? = null,
    val openedFromChat: TelegramChat? = null,
    val messages: List<TelegramMessage> = emptyList(),
    val loadingMessages: Boolean = false,
    val loadedChatId: String? = null,
    val inChatSearchOpen: Boolean = false,
    val inChatSearchQuery: String = "",
    internal val inChatSearchEdit: Any = Any(),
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
    val profileEdits: TelegramProfileEdits = TelegramProfileEdits(),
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
    internal val newChatEdit: Any = Any(),
    val signOutConfirmOpen: Boolean = false,
    val statusMessage: String? = null,
    val errorBanner: String? = null,
) {
    val isSignedIn: Boolean
        get() = status?.isSignedIn == true

    internal val ownerSheetOpen: Boolean
        get() = signOutConfirmOpen || profileTargetChat != null || editProfileOpen ||
            forwardingMessage != null || pendingDeleteMessage != null || newChatDialogOpen

    val displayedChats: List<TelegramChat>
        get() {
            val needle = searchQuery.trim()
            if (needle.isEmpty()) return chats
            val local = chats.filter { chat ->
                chat.title.contains(needle, ignoreCase = true) ||
                    chat.username?.contains(needle, ignoreCase = true) == true ||
                    chat.lastMessage?.previewText?.contains(needle, ignoreCase = true) == true ||
                    (isSavedMessages(chat) && "Saved Messages".contains(needle, ignoreCase = true))
            }
            return (local + contactMatches + searchResults?.chats.orEmpty()).distinctBy { it.chat }
        }

    internal val visibleSearchHits: List<TelegramMessage>?
        get() = inChatSearchHits.takeIf { inChatSearchOpen && inChatSearchQuery.isNotBlank() }

    internal fun shownMessage(id: Long): TelegramMessage? =
        (messages + visibleSearchHits.orEmpty()).firstOrNull { it.chat == activeChatId && it.id == id }

    internal fun hasSensitiveConversation(chat: TelegramChat): Boolean =
        TelegramStore.isChatSensitive(chat, messages) ||
            visibleSearchHits?.let { TelegramStore.isChatSensitive(chat, it) } == true

    internal fun listedChat(id: String): TelegramChat? =
        chats.firstOrNull { it.chat == id }
            ?: contactMatches.firstOrNull { it.chat == id }
            ?: searchResults?.chats?.firstOrNull { it.chat == id }

    val activeChat: TelegramChat?
        get() = activeChatId?.let { id -> listedChat(id) ?: openedFromChat?.takeIf { it.chat == id } }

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
        return isSignedIn && ownerId != null && ownerId > 0L && chat.chat == "user:$ownerId"
    }
}

class TelegramStore(
    internal val api: TelegramApiClient,
    initiallyResumed: Boolean = true,
) {
    private val presence = ConversationPresence<String>(initiallyResumed) { api.setFrontChat(it.orEmpty()) }
    private val _uiState = MutableStateFlow(TelegramUiState())
    val uiState: StateFlow<TelegramUiState> = _uiState.asStateFlow()
    internal var accountRevision = 0L
        private set
    internal var profileEditVisit = 0L
        private set
    private var proposalRequest = 0L
    private var profileRequest = 0L
    private var forwardVisit = 0L
    private var statusRequest = 0L
    private var listRequest = 0L
    private var historyRequest = 0L
    private var markReadOnRefresh = false
    private var composerRevision = 0L
    private var replyDraftRequest = 0L
    internal var chatVisit = 0L
        private set

    private var foregroundVisit: Any? = if (initiallyResumed) Any() else null
    private val foreground get() = foregroundVisit != null

    private data class ComposerVisit(val account: Long, val chat: Long, val foreground: Any?, val revision: Long)

    private fun composerVisit(chat: Long = chatVisit) =
        ComposerVisit(accountRevision, chat, foregroundVisit, composerRevision)

    suspend fun setResumed(resumed: Boolean) {
        foregroundVisit = if (resumed) foregroundVisit ?: Any() else null
        if (!resumed) {
            if (!_uiState.value.authBusy) statusRequest++
            historyRequest++
            replyDraftRequest++
            _uiState.update { it.copy(loadingMessages = false, draftingReply = false, checkingIdentity = it.isSignedIn) }
            presence.setResumed(false)
        }
    }

    private fun clearAccount() {
        accountRevision++
        profileRequest++
        forwardVisit++
        profileEditVisit++
        statusRequest++
        chatVisit++
        _uiState.value = TelegramUiState()
    }

    suspend fun refreshStatusAndData(isBackgroundPoll: Boolean = false, refreshOpenChat: Boolean = true) {
        refreshData(isBackgroundPoll, refreshOpenChat)
    }

    private suspend fun refreshData(isBackgroundPoll: Boolean, refreshOpenChat: Boolean): Boolean {
        if (isBackgroundPoll && _uiState.value.authBusy) return false
        if (!isBackgroundPoll) {
            _uiState.update { it.copy(loadingStatus = true) }
        }
        val request = ++statusRequest
        val result = api.getStatus()
        if (request != statusRequest) return false
        when (result) {
            is TelegramApiResult.Ok -> {
                val sameUser = _uiState.value.status?.user?.id == result.value.user?.id
                applyStatus(result.value, preserveLocalError = isBackgroundPoll)
                if (result.value.isSignedIn) {
                    val account = accountRevision
                    val listed = refreshChats(isBackgroundPoll = isBackgroundPoll && sameUser, listOnly = !refreshOpenChat)
                    if (account != accountRevision) return false
                    refreshProposal()
                    if (account != accountRevision) return false
                    val openChat = _uiState.value.activeChatId
                    if (refreshOpenChat && openChat != null && presence.isResumed) {
                        presence.renew()
                        if (account != accountRevision || !presence.isResumed) return false
                        loadHistory(openChat, markAsRead = markReadOnRefresh && !isBackgroundPoll, isBackgroundPoll = isBackgroundPoll)
                    }
                    return listed && request == statusRequest
                }
                return true
            }
            is TelegramApiResult.NotOffered -> {
                clearAccount()
                _uiState.update { it.copy(notOffered = true) }
                presence.clear()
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
                if (result.code == TelegramApiClient.MALFORMED_STATUS) {
                    clearAccount()
                    presence.clear()
                }
                _uiState.update {
                    it.copy(
                        loadingStatus = false,
                        errorBanner = result.message,
                    )
                }
            }
        }
        return false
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
        if (state.status?.configured != true) {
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
        if (_uiState.value.status?.configured != true) {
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

    suspend fun signOut(expectedRevision: Long = accountRevision): Boolean {
        if (expectedRevision != accountRevision || !_uiState.value.isSignedIn) return false
        _uiState.update { it.copy(signOutConfirmOpen = false) }
        return runAuthStep { api.signOut() }
    }

    suspend fun setFilter(filter: TelegramChatFilter) {
        _uiState.update { it.copy(filter = filter, searchEdit = Any(), chats = emptyList(), contactMatches = emptyList()) }
        refreshChats()
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { state ->
            if (state.searchQuery == query) state
            else state.copy(searchQuery = query, searchEdit = Any(), searchResults = null, contactMatches = emptyList(), loadingChats = false)
        }
    }

    suspend fun runSearch(): Boolean {
        val state = _uiState.value
        val query = state.searchQuery.trim()
        if (query.isEmpty()) return refreshChats()
        val account = accountRevision
        delay(SEARCH_TYPING_PAUSE_MS)
        if (_uiState.value.searchEdit !== state.searchEdit) return false
        val result = api.search(query)
        _uiState.update { current ->
            if (accountRevision != account || !current.isSignedIn || current.searchEdit !== state.searchEdit || current.status?.user?.id != state.status?.user?.id) return@update current
            when (result) {
                is TelegramApiResult.Ok -> current.copy(searchResults = result.value, errorBanner = null)
                is TelegramApiResult.Error -> current.copy(errorBanner = result.message)
                is TelegramApiResult.Unreachable -> current.copy(unreachable = true, errorBanner = result.message)
                TelegramApiResult.NotOffered -> current.copy(notOffered = true)
            }
        }
        return result is TelegramApiResult.Ok && account == accountRevision && uiState.value.searchEdit === state.searchEdit
    }

    suspend fun refreshChats(isBackgroundPoll: Boolean = false, listOnly: Boolean = false): Boolean {
        val state = _uiState.value
        if (!state.isSignedIn) return false
        if (!isBackgroundPoll) {
            _uiState.update { it.copy(loadingChats = true) }
        }
        val query = if (listOnly || (!isBackgroundPoll && state.chats.isEmpty())) "" else state.searchQuery.trim()
        val request = ++listRequest
        val account = accountRevision
        val result = api.listChats(filter = state.filter, query = query)
        _uiState.update { current ->
            if (request != listRequest || account != accountRevision || !current.isSignedIn || current.status?.user?.id != state.status?.user?.id ||
                current.filter != state.filter || current.searchEdit !== state.searchEdit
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
        return result is TelegramApiResult.Ok && request == listRequest && account == accountRevision &&
            uiState.value.searchEdit === state.searchEdit
    }

    private fun canFollowNotice(): Boolean {
        val state = uiState.value
        return foreground && presence.isResumed && !state.checkingIdentity && !state.authBusy &&
            !state.ownerSheetOpen && !state.proposalBusy && !state.photoViewerOpen && state.actionTarget == null &&
            !state.sendingMessage && !state.draftingReply && !state.sendingMedia && state.mutatingMessageId == null &&
            state.composerText.isEmpty() && state.pendingMedia == null && state.editingMessage == null && state.replyingToMessage == null
    }

    internal suspend fun openNotice(chat: String?, current: () -> Boolean): Boolean {
        if (!current() || !canFollowNotice()) return false
        val before = composerVisit()
        val search = uiState.value.searchEdit
        val listed = refreshData(isBackgroundPoll = false, refreshOpenChat = false)
        val state = uiState.value
        if (!current() || composerVisit() != before || state.searchEdit !== search || !canFollowNotice()) return false
        val target = composerVisit(chatVisit + 1)
        fun stillOpen() = current() && target == composerVisit() && canFollowNotice()
        if (!listed || !state.isSignedIn || chat == null || state.chats.singleOrNull { it.chat == chat } == null) {
            closeChat()
            return listed && stillOpen()
        }
        openChat(chat, markAsRead = false)
        if (!stillOpen()) return false
        if (uiState.value.loadedChatId != chat) {
            closeChat()
            return false
        }
        markReadOnRefresh = true
        markLoadedChatRead(chat)
        return stillOpen() && uiState.value.loadedChatId == chat
    }

    suspend fun openChat(chatId: String, prefillDraft: String? = null, markAsRead: Boolean = true) {
        val visit = ++chatVisit
        markReadOnRefresh = markAsRead
        _uiState.update { state ->
            state.copy(
                draftingReply = false,
                sendingMessage = false,
                mutatingMessageId = null,
                sendingMedia = false,
                photoViewerOpen = false,
                activeChatId = chatId,
                openedFromChat = (state.listedChat(chatId)
                    ?: state.openedFromChat?.takeIf { it.chat == chatId && !state.isSavedMessages(it) })?.copy()
                    ?: TelegramChat(chat = chatId, title = chatId, canPost = false),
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
                profileLoading = false,
                profileError = null,
                forwardingMessage = null,
                forwardingToChatId = null,
                forwardError = null,
                pinningMessage = false,
                errorBanner = null,
                statusMessage = null,
            )
        }
        presence.select(chatId)
        if (chatVisit != visit) return
        loadHistory(chatId, markAsRead = markAsRead)
    }

    suspend fun openMember(member: TelegramProfileMember) {
        val direct = TelegramChat(chat = member.id, title = member.name, username = member.username, photoVersion = member.photoVersion)
        _uiState.update { it.copy(openedFromChat = direct) }
        openChat(member.id)
    }

    private fun canNavigateForAgent() = uiState.value.run {
        foreground && isSignedIn && !checkingIdentity && !ownerSheetOpen && !authBusy &&
            !chatsMenuOpen && !photoViewerOpen && actionTarget == null && composerText.isEmpty() &&
            editingMessage == null && replyingToMessage == null && pendingMedia == null &&
            !sendingMessage && !sendingMedia && !draftingReply && pendingProposal == null
    }

    internal suspend fun openListForAgent(search: String?, current: () -> Boolean): Boolean {
        if (!current() || !canNavigateForAgent()) return false
        val target = composerVisit(chatVisit + 1)
        val edit = uiState.value.searchEdit
        closeChat()
        if (!current() || target != composerVisit() || uiState.value.searchEdit !== edit || !canNavigateForAgent()) return false
        updateSearchQuery(search.orEmpty())
        if (!search.isNullOrBlank() && !runSearch()) return false
        return current() && target == composerVisit() && canNavigateForAgent() &&
            uiState.value.activeChatId == null && uiState.value.searchQuery == search.orEmpty()
    }

    internal suspend fun openSavedMessagesForAgent(current: () -> Boolean): Boolean {
        val owner = uiState.value.status?.user?.id?.takeIf { it > 0L } ?: return false
        val chatId = "user:$owner"
        val listed = uiState.value.listedChat(chatId)
        if (!openForAgent(chatId, current = current)) return false
        val loaded = uiState.value
        if (!current() || loaded.status?.user?.id != owner || loaded.activeChatId != chatId || loaded.loadedChatId != chatId) return false
        if (listed != null || loaded.listedChat(chatId) != null) return true
        val saved = TelegramChat(chat = chatId, title = TELEGRAM_SAVED_LABEL, kind = "DirectMessage", canPost = true)
        return _uiState.compareAndSet(loaded, loaded.copy(openedFromChat = saved))
    }

    internal suspend fun openForAgent(chatId: String, draft: String? = null, current: () -> Boolean = { true }): Boolean {
        if (!current() || !canNavigateForAgent()) return false
        val owner = uiState.value.status?.user?.id ?: return false
        if (!identifyPerson(chatId, owner, current)) return false
        val target = composerVisit(chatVisit + 1)
        openChat(chatId, markAsRead = false)
        val after = uiState.value
        if (!current() || target != composerVisit() || !canNavigateForAgent() ||
            after.status?.user?.id != owner || after.activeChatId != chatId || after.loadedChatId != chatId
        ) return false
        val text = draft?.trim().orEmpty()
        if (text.isEmpty()) return after.canOfferScreen()
        if (!after.acceptsDraft(text)) return false
        updateComposer(text)
        return true
    }

    /** Names a person outside the chat list so their chat opens writable. False when the visit changed meanwhile. */
    private suspend fun identifyPerson(chatId: String, owner: Long, current: () -> Boolean): Boolean {
        val state = uiState.value
        if (!chatId.startsWith("user:") || chatId == "user:$owner" ||
            state.listedChat(chatId) != null || state.openedFromChat?.takeIf { it.canPost }?.chat == chatId
        ) return true
        val target = composerVisit()
        val found = api.getProfile(chatId)
        if (!current() || target != composerVisit() || !canNavigateForAgent()) return false
        if (found is TelegramApiResult.Ok) {
            val person = found.value
            val direct = TelegramChat(chat = chatId, title = person.title, username = person.username, photoVersion = person.photoVersion)
            _uiState.update { it.copy(openedFromChat = direct) }
        }
        return true
    }

    suspend fun closeChat() {
        chatVisit++
        _uiState.update {
            it.copy(
                draftingReply = false,
                sendingMessage = false,
                mutatingMessageId = null,
                sendingMedia = false,
                photoViewerOpen = false,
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
                profileLoading = false,
                profileError = null,
                forwardingMessage = null,
                forwardingToChatId = null,
                forwardError = null,
                pinningMessage = false,
                statusMessage = null,
            )
        }
        presence.clear()
    }

    fun updateComposer(text: String) {
        composerRevision++
        _uiState.update { it.copy(composerText = text, errorBanner = null) }
    }

    private fun currentMessage(message: TelegramMessage): TelegramMessage? {
        val state = _uiState.value
        if (state.checkingIdentity || message.chat != state.activeChatId) return null
        return state.shownMessage(message.id)?.takeIf { it.out == message.out }
    }

    private fun olderThanLoaded(message: TelegramMessage): Boolean {
        val state = _uiState.value
        return !state.checkingIdentity && message.chat == state.activeChatId && state.messages.none { it.id <= message.id }
    }

    fun setPhotoViewerOpen(open: Boolean) {
        _uiState.update { it.copy(photoViewerOpen = open) }
    }

    fun setActionTarget(message: TelegramMessage?) {
        _uiState.update { it.copy(actionTarget = message) }
    }

    fun startReply(message: TelegramMessage) {
        if (currentMessage(message)?.text != message.text) return
        composerRevision++
        _uiState.update {
            it.copy(
                replyingToMessage = message,
                editingMessage = null,
                errorBanner = null,
            )
        }
    }

    fun cancelReply() {
        composerRevision++
        _uiState.update { it.copy(replyingToMessage = null) }
    }

    fun startEdit(message: TelegramMessage) {
        if (!message.out || currentMessage(message)?.text != message.text) return
        val state = _uiState.value
        if (state.pendingMedia != null || state.composerText.isNotBlank() || state.replyingToMessage != null) {
            reportError("Finish or clear your draft before editing another message.")
            return
        }
        composerRevision++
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
        composerRevision++
        _uiState.update {
            it.copy(
                editingMessage = null,
                composerText = "",
                errorBanner = null,
            )
        }
    }

    fun requestDeleteMessage(message: TelegramMessage) {
        val current = currentMessage(message) ?: return
        _uiState.update { it.copy(pendingDeleteMessage = current, errorBanner = null) }
    }

    fun dismissDeleteMessage() {
        _uiState.update { it.copy(pendingDeleteMessage = null) }
    }

    fun stageMedia(media: TelegramPendingMedia): Boolean {
        composerRevision++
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
        composerRevision++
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
        val visit = chatVisit
        val revision = ++composerRevision
        return try {
            val res = api.sendMessage(chat.chat, text, replyTo = replyToId)
            if (chatVisit != visit) return res is TelegramApiResult.Ok
            when (res) {
                is TelegramApiResult.Ok -> {
                    val sent = res.value
                    if (sent.chat != chat.chat) {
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
                            .sortedWith(compareBy<TelegramMessage> { it.dateSec }.thenBy { it.id })
                        val updatedChats = current.chats.map { row ->
                            if (row.chat == chat.chat) row.copy(lastMessage = sent, unread = 0) else row
                        }
                        current.copy(
                            messages = merged,
                            loadingMessages = false,
                            chats = sortChats(updatedChats),
                            composerText = if (revision == composerRevision) "" else current.composerText,
                            replyingToMessage = current.replyingToMessage.takeUnless { it === state.replyingToMessage },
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
            if (chatVisit == visit) _uiState.update { it.copy(sendingMessage = false) }
            throw cancelled
        }
    }

    suspend fun saveEditedMessage(): Boolean {
        val state = _uiState.value
        val chat = state.activeChat ?: return false
        val target = state.editingMessage ?: return false
        val live = currentMessage(target)
        if (live?.text != target.text && (live != null || !olderThanLoaded(target))) {
            reportError("Message changed. Cancel this edit and review it again.")
            return false
        }
        if (!chat.canPost) {
            _uiState.update { it.copy(errorBanner = "This channel is read-only.") }
            return false
        }
        val newText = state.composerText.trim()
        if (newText.isEmpty() || state.sendingMessage || state.mutatingMessageId != null) return false
        _uiState.update { it.copy(sendingMessage = true, mutatingMessageId = target.id, errorBanner = null) }
        val visit = chatVisit
        val revision = ++composerRevision
        return try {
            val res = api.editMessage(chat.chat, target.id, newText)
            if (chatVisit != visit) return res is TelegramApiResult.Ok
            when (res) {
                is TelegramApiResult.Ok -> {
                    _uiState.update { current ->
                        current.copy(
                            messages = current.messages.map { if (it.id == target.id) res.value else it },
                            inChatSearchHits = current.inChatSearchHits.map { if (it.id == target.id) res.value else it },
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
            if (chatVisit == visit) _uiState.update { it.copy(sendingMessage = false, mutatingMessageId = null) }
            throw cancelled
        }
    }

    suspend fun confirmDeleteMessage(): Boolean {
        val state = _uiState.value
        val chat = state.activeChat ?: return false
        val target = state.pendingDeleteMessage ?: return false
        if (currentMessage(target)?.text != target.text) {
            _uiState.update { it.copy(pendingDeleteMessage = null, errorBanner = "Message changed. Review it again.") }
            return false
        }
        if (state.mutatingMessageId != null) return false
        _uiState.update { it.copy(pendingDeleteMessage = null, mutatingMessageId = target.id, errorBanner = null) }
        val visit = chatVisit
        return try {
            val res = api.deleteMessages(chat.chat, listOf(target.id))
            if (chatVisit != visit) return res is TelegramApiResult.Ok
            when (res) {
                is TelegramApiResult.Ok -> {
                    _uiState.update { current ->
                        val wasEditing = current.editingMessage?.id == target.id
                        current.copy(
                            messages = current.messages.filterNot { it.id == target.id },
                            inChatSearchHits = current.inChatSearchHits.filterNot { it.id == target.id },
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
            if (chatVisit == visit) _uiState.update { it.copy(mutatingMessageId = null) }
            throw cancelled
        }
    }

    suspend fun reactToMessage(messageId: Long, emoji: String): Boolean {
        val state = _uiState.value
        val chat = state.activeChat ?: return false
        if (state.checkingIdentity) return false
        val message = state.shownMessage(messageId) ?: return false
        val cleanEmoji = emoji.trim()
        if (cleanEmoji.isEmpty()) return false
        val chosen = message.reactions.any { it.emoji == cleanEmoji && it.chosen }
        val visit = chatVisit
        return try {
            val res = api.reactToMessage(chat.chat, messageId, if (chosen) "" else cleanEmoji)
            if (chatVisit != visit) return res is TelegramApiResult.Ok
            when (res) {
                is TelegramApiResult.Ok -> {
                    _uiState.update { current ->
                        current.copy(
                            messages = current.messages.map { if (it.id == messageId) res.value else it },
                            inChatSearchHits = current.inChatSearchHits.map { if (it.id == messageId) res.value else it },
                            errorBanner = null,
                        )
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
        val visit = chatVisit
        val revision = ++composerRevision
        return try {
            val res = api.sendMedia(chat.chat, media, caption = caption, replyTo = replyToId)
            if (chatVisit != visit) return res is TelegramApiResult.Ok
            when (res) {
                is TelegramApiResult.Ok -> {
                    val sent = res.value
                    if (sent.chat != chat.chat) {
                        _uiState.update {
                            it.copy(
                                sendingMedia = false,
                                errorBanner = "Could not verify the destination. Check the conversation before retrying.",
                            )
                        }
                        return false
                    }
                    historyRequest++
                    _uiState.update { current ->
                        val merged = (current.messages.filterNot { it.id == sent.id } + sent)
                            .sortedWith(compareBy<TelegramMessage> { it.dateSec }.thenBy { it.id })
                        val updatedChats = current.chats.map { row ->
                            if (row.chat == chat.chat) row.copy(lastMessage = sent, unread = 0) else row
                        }
                        current.copy(
                            messages = merged,
                            loadingMessages = false,
                            chats = sortChats(updatedChats),
                            pendingMedia = current.pendingMedia.takeUnless { it === media },
                            replyingToMessage = current.replyingToMessage.takeUnless { it === state.replyingToMessage },
                            composerText = if (revision == composerRevision) "" else current.composerText,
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
            if (chatVisit == visit) _uiState.update { it.copy(sendingMedia = false) }
            throw cancelled
        }
    }

    private fun canDraft(state: TelegramUiState): Boolean =
        foreground && presence.isResumed && state.activeChat?.canPost == true &&
            !state.ownerSheetOpen && !state.photoViewerOpen && state.actionTarget == null &&
            !state.notOffered && !state.unreachable && !state.sendingMedia && !state.sendingMessage &&
            state.editingMessage == null && state.mutatingMessageId == null && !state.needsSecureWindow()

    suspend fun generateAiDraftReply(): Boolean {
        val state = _uiState.value
        val chat = state.activeChat ?: return false
        if (state.draftingReply) return false
        if (!canDraft(state)) {
            if (state.hasSensitiveConversation(chat)) {
                _uiState.update { it.copy(statusMessage = "AI reply draft is withheld on verification threads.") }
            }
            return false
        }
        if (!state.canOfferScreen()) return false
        _uiState.update { it.copy(draftingReply = true, errorBanner = null, statusMessage = null) }
        val target = composerVisit()
        val request = ++replyDraftRequest
        val result = try {
            api.requestReplyDraft(chat, state.messages)
        } catch (cancelled: CancellationException) {
            if (target.chat == chatVisit && target.account == accountRevision && request == replyDraftRequest) {
                _uiState.update { it.copy(draftingReply = false) }
            }
            throw cancelled
        }
        if (target.chat != chatVisit || target.account != accountRevision || request != replyDraftRequest) return false
        val live = _uiState.value
        val text = if (result is ReplyDraftResult.Drafted) result.draft else ""
        if (!live.draftingReply || target != composerVisit() ||
            live.inChatSearchEdit !== state.inChatSearchEdit || live.activeChat?.title != chat.title ||
            live.messages != state.messages || !canDraft(live) || !live.acceptsDraft(text)
        ) {
            _uiState.update { it.copy(draftingReply = false) }
            return false
        }
        return when (result) {
            is ReplyDraftResult.Drafted -> {
                composerRevision++
                _uiState.update {
                    it.copy(
                        composerText = result.draft,
                        draftingReply = false,
                        statusMessage = "AI draft ready. Review before sending.",
                    )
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
        if (currentMessage(message)?.text != message.text) return
        forwardVisit++
        _uiState.update {
            it.copy(
                forwardingMessage = message,
                forwardingToChatId = null,
                forwardError = null,
            )
        }
    }

    fun closeForwardSheet() {
        forwardVisit++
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
        if (state.forwardingToChatId != null || currentMessage(targetMsg)?.text != targetMsg.text ||
            state.chats.none { it.chat == targetChatId && it.canPost }
        ) return false
        val visit = chatVisit
        val sheet = forwardVisit
        fun current() = visit == chatVisit && sheet == forwardVisit
        _uiState.update { it.copy(forwardingToChatId = targetChatId, forwardError = null) }
        return try {
            val res = api.forwardMessages(sourceChatId, targetChatId, listOf(targetMsg.id), dropAuthor = dropAuthor)
            if (!current()) return false
            when (res) {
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
                    if (current() && _uiState.value.activeChatId == targetChatId) {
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
            if (current()) _uiState.update { it.copy(forwardingToChatId = null) }
            throw cancelled
        }
    }

    suspend fun pinMessage(messageId: Long, unpin: Boolean = false): Boolean {
        val state = _uiState.value
        val chat = state.activeChat ?: return false
        if (state.pinningMessage || state.shownMessage(messageId) == null) return false
        val visit = chatVisit
        _uiState.update { it.copy(pinningMessage = true, errorBanner = null) }
        return try {
            val res = api.pinMessage(chat.chat, messageId, unpin = unpin)
            if (visit != chatVisit) return false
            when (res) {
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
            if (visit == chatVisit) _uiState.update { it.copy(pinningMessage = false) }
            throw cancelled
        }
    }

    suspend fun openProfile(chatId: String, append: Boolean = false, offset: Int = 0): Boolean {
        val cleanChat = chatId.trim()
        if (cleanChat.isEmpty() || !_uiState.value.isSignedIn) return false
        val request = ++profileRequest
        fun current() = request == profileRequest && _uiState.value.profileTargetChat == cleanChat
        _uiState.update { current ->
            current.copy(
                profileTargetChat = cleanChat,
                loadedProfile = current.loadedProfile?.takeIf { it.chat == cleanChat },
                profileLoading = true,
                profileError = null,
            )
        }
        return try {
            val res = api.getProfile(cleanChat, offset = offset)
            if (!current()) return false
            when (res) {
                is TelegramApiResult.Ok -> {
                    val loaded = res.value
                    _uiState.update { state ->
                        state.copy(
                            loadedProfile = mergeProfileMembers(state.loadedProfile, loaded, cleanChat, append),
                            profileLoading = false,
                            profileError = null,
                            meAbout = if (state.status?.user?.peerKey == cleanChat) {
                                loaded.about ?: state.meAbout ?: ""
                            } else state.meAbout,
                        )
                    }
                    true
                }
                is TelegramApiResult.Error -> {
                    _uiState.update { it.copy(profileLoading = false, profileError = res.message) }
                    false
                }
                is TelegramApiResult.Unreachable -> {
                    _uiState.update { it.copy(profileLoading = false, unreachable = true, profileError = res.message) }
                    false
                }
                TelegramApiResult.NotOffered -> {
                    _uiState.update { it.copy(profileLoading = false, notOffered = true) }
                    false
                }
            }
        } catch (cancelled: CancellationException) {
            if (current()) _uiState.update { it.copy(profileLoading = false) }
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
        profileRequest++
        _uiState.update {
            it.copy(
                profileTargetChat = null,
                profileLoading = false,
                profileError = null,
            )
        }
    }

    suspend fun openEditProfile() {
        val ownerPeer = _uiState.value.status?.user?.peerKey ?: return
        if (!_uiState.value.isSignedIn || _uiState.value.editProfileOpen) return
        val visit = ++profileEditVisit
        _uiState.update {
            it.copy(
                editProfileOpen = true,
                profileEdits = TelegramProfileEdits(),
                stagedProfilePhoto = null,
                clearProfilePhoto = false,
                editProfileError = null,
            )
        }
        if (_uiState.value.meAbout == null) {
            try {
                when (val res = api.getProfile(ownerPeer)) {
                    is TelegramApiResult.Ok -> {
                        if (profileEditVisit == visit && _uiState.value.editProfileOpen && !_uiState.value.savingProfile) {
                            _uiState.update { it.copy(meAbout = res.value.about ?: "") }
                        }
                    }
                    else -> Unit
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            }
        }
    }

    fun closeEditProfile() {
        profileEditVisit++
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

    fun updateProfileEdits(edits: TelegramProfileEdits) {
        _uiState.update { it.copy(profileEdits = edits) }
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
        if (!state.isSignedIn || !state.editProfileOpen || state.savingProfile) return false
        val visit = profileEditVisit
        val owner = state.status?.user ?: return false
        val cleanFirst = firstName.trim()
        val cleanLast = lastName.trim()
        val cleanAbout = about.trim().take(140)
        if (cleanFirst.isEmpty()) {
            _uiState.update { it.copy(editProfileError = "First name is required.") }
            return false
        }
        val firstParam = cleanFirst.takeIf { it != owner.firstName.orEmpty() }
        val lastParam = cleanLast.takeIf { it != owner.lastName.orEmpty() }
        val aboutParam = cleanAbout.takeIf { it != (state.meAbout ?: "") }
        val photoParam = state.stagedProfilePhoto
        val clearParam = state.clearProfilePhoto && photoParam == null
        if (firstParam == null && lastParam == null && aboutParam == null && photoParam == null && !clearParam) {
            closeEditProfile()
            return true
        }
        _uiState.update { it.copy(savingProfile = true, editProfileError = null) }
        return try {
            val res = api.updateMeProfile(
                firstName = firstParam,
                lastName = lastParam,
                about = aboutParam,
                photo = photoParam,
                clearPhoto = clearParam,
            )
            if (profileEditVisit != visit) return false
            when (res) {
                is TelegramApiResult.Ok -> {
                    val updated = res.value
                    if (updated.user.id != owner.id) {
                        _uiState.update { it.copy(savingProfile = false, editProfileError = "Telegram did not confirm this profile.") }
                        return false
                    }
                    profileEditVisit++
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
            if (profileEditVisit == visit) _uiState.update { it.copy(savingProfile = false) }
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
        val visit = chatVisit
        val res = api.setMuted(chat.chat, nextMuted)
        if (visit != chatVisit) return
        when (res) {
            is TelegramApiResult.Ok -> {
                fun confirmed(row: TelegramChat) = if (row.chat == chat.chat) row.copy(muteUntil = res.value) else row
                _uiState.update { state ->
                    state.copy(
                        chats = state.chats.map(::confirmed),
                        contactMatches = state.contactMatches.map(::confirmed),
                        searchResults = state.searchResults?.let { it.copy(chats = it.chats.map(::confirmed)) },
                        openedFromChat = state.openedFromChat?.let(::confirmed),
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
                inChatSearchEdit = Any(),
                inChatSearchQuery = if (open) it.inChatSearchQuery else "",
                inChatSearchHits = if (open) it.inChatSearchHits else emptyList(),
            )
        }
    }

    fun updateInChatSearchQuery(query: String) {
        _uiState.update {
            if (!it.inChatSearchOpen || it.inChatSearchQuery == query) it
            else it.copy(inChatSearchQuery = query, inChatSearchEdit = Any(), inChatSearchHits = emptyList())
        }
    }

    suspend fun runInChatSearch(): Boolean {
        val state = _uiState.value
        val chatId = state.activeChatId ?: return false
        if (!state.inChatSearchOpen) return false
        val query = state.inChatSearchQuery.trim()
        if (query.isEmpty()) return state.inChatSearchHits.isEmpty()
        val visit = chatVisit
        delay(SEARCH_TYPING_PAUSE_MS)
        if (visit != chatVisit || _uiState.value.inChatSearchEdit !== state.inChatSearchEdit) return false
        val result = api.search(query, chat = chatId)
        if (visit != chatVisit) return false
        _uiState.update { current ->
            if (!current.isSignedIn || current.activeChatId != chatId || !current.inChatSearchOpen ||
                current.inChatSearchEdit !== state.inChatSearchEdit
            ) return@update current
            when (result) {
                is TelegramApiResult.Ok -> current.copy(
                    inChatSearchHits = result.value.messages,
                    draftingReply = current.draftingReply && current.inChatSearchHits == result.value.messages,
                )
                is TelegramApiResult.Error -> current.copy(errorBanner = result.message)
                is TelegramApiResult.Unreachable -> current.copy(unreachable = true, errorBanner = result.message)
                TelegramApiResult.NotOffered -> current.copy(notOffered = true)
            }
        }
        return result is TelegramApiResult.Ok && uiState.value.inChatSearchEdit === state.inChatSearchEdit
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
                newChatEdit = Any(),
            )
        }
    }

    fun updateNewChatUsername(raw: String) {
        _uiState.update {
            if (!it.newChatDialogOpen || it.newChatUsername == raw) it
            else it.copy(newChatUsername = raw, newChatEdit = Any())
        }
    }

    internal suspend fun resolveNewChat(displayed: TelegramUiState, current: () -> Boolean): Boolean {
        return resolveUsername(displayed.newChatUsername, null, null, displayed, current)
    }

    suspend fun resolveAndOpenUsername(
        rawName: String,
        prefillDraft: String? = null,
        agentVisit: (() -> Boolean)? = null,
    ): Boolean = resolveUsername(rawName, prefillDraft, agentVisit,
        uiState.value.takeIf { agentVisit == null && it.newChatDialogOpen }) { true }

    private suspend fun resolveUsername(
        rawName: String,
        prefillDraft: String?,
        agentVisit: (() -> Boolean)?,
        displayed: TelegramUiState?,
        current: () -> Boolean,
    ): Boolean {
        val cleaned = rawName.trim().removePrefix("@")
        val target = composerVisit()
        fun eligible(): Boolean {
            if (target != composerVisit() || !current()) return false
            if (agentVisit != null) return agentVisit() && canNavigateForAgent()
            val live = uiState.value
            return displayed == null || (foreground && live.isSignedIn && !live.checkingIdentity &&
                live.newChatDialogOpen && live.newChatEdit === displayed.newChatEdit && live.newChatUsername == rawName)
        }
        if (cleaned.isEmpty() || !eligible()) return false
        val res = api.resolveUsername(cleaned)
        if (!eligible()) return false
        return when (res) {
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
                        newChatEdit = Any(),
                        openedFromChat = resolvedChat,
                    )
                }
                if (agentVisit != null) return openForAgent(chatId, prefillDraft, agentVisit)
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

    /** Public links share the draft-only handoff checks. Only an owner tap can acknowledge a chat. */
    internal suspend fun handleDeepLink(parsed: ParsedTelegramIntent, current: () -> Boolean): Boolean {
        val start = uiState.value
        fun eligible(): Boolean {
            val state = uiState.value
            return current() && canFollowNotice() && !state.inChatSearchOpen &&
                state.searchEdit === start.searchEdit && state.inChatSearchEdit === start.inChatSearchEdit
        }
        val peer = parsed.username ?: parsed.phone
        return when {
            parsed.chatId != null -> openForAgent(parsed.chatId, parsed.draftText, ::eligible)
            peer != null -> resolveAndOpenUsername(peer, parsed.draftText, agentVisit = ::eligible)
            else -> false
        }
    }

    suspend fun refreshProposal() {
        if (!_uiState.value.isSignedIn || _uiState.value.proposalBusy) return
        val account = accountRevision
        val request = ++proposalRequest
        val res = api.getPendingProposal()
        if (account != accountRevision || request != proposalRequest) return
        if (res is TelegramApiResult.Ok) _uiState.update { it.copy(pendingProposal = res.value) }
    }

    suspend fun approvePendingProposal(expected: TelegramProposal?): Boolean = decideProposal(expected, approve = true)

    suspend fun declinePendingProposal(expected: TelegramProposal?): Boolean = decideProposal(expected, approve = false)

    private suspend fun decideProposal(expected: TelegramProposal?, approve: Boolean): Boolean {
        val state = _uiState.value
        if (expected == null || expected !== state.pendingProposal || state.proposalBusy || !state.isSignedIn) return false
        val account = accountRevision
        val request = ++proposalRequest
        _uiState.update { it.copy(proposalBusy = true) }
        try {
            val result = if (approve) api.approveProposal(expected.id, expected.revision) else api.declineProposal(expected.id)
            if (account != accountRevision || request != proposalRequest) return false
            _uiState.update { it.copy(pendingProposal = null, proposalBusy = false) }
            return when (result) {
                is TelegramApiResult.Ok -> {
                    if (approve) {
                        refreshChats()
                        if (account == accountRevision && _uiState.value.activeChatId == expected.chat) {
                            loadHistory(expected.chat, markAsRead = false)
                        }
                    }
                    true
                }
                is TelegramApiResult.Error -> {
                    _uiState.update { it.copy(errorBanner = result.message) }
                    false
                }
                is TelegramApiResult.Unreachable -> {
                    _uiState.update { it.copy(unreachable = true, errorBanner = result.message) }
                    false
                }
                TelegramApiResult.NotOffered -> {
                    _uiState.update { it.copy(notOffered = true) }
                    false
                }
            }
        } finally {
            if (request == proposalRequest && account == accountRevision && _uiState.value.proposalBusy) {
                _uiState.update { it.copy(proposalBusy = false) }
            }
        }
    }

    fun dismissBanner() {
        _uiState.update { it.copy(errorBanner = null, statusMessage = null) }
    }

    private suspend fun loadHistory(chatId: String, markAsRead: Boolean, isBackgroundPoll: Boolean = false) {
        if (!presence.isResumed || chatId != _uiState.value.activeChatId) return
        val visit = chatVisit
        val opened = _uiState.value.openedFromChat
        val request = ++historyRequest
        if (!isBackgroundPoll) {
            _uiState.update { it.copy(loadingMessages = true) }
        }
        val res = api.getHistory(chatId)
        if (visit != chatVisit || request != historyRequest) return
        val latest = _uiState.value
        if (!latest.isSignedIn || latest.activeChatId != chatId || latest.openedFromChat !== opened) return
        when (res) {
            is TelegramApiResult.Ok -> {
                val messages = res.value
                _uiState.update { current ->
                    current.copy(
                        messages = messages,
                        draftingReply = current.draftingReply && current.messages == messages,
                        loadingMessages = false,
                        loadedChatId = chatId,
                        errorBanner = if (isBackgroundPoll && !current.unreachable) current.errorBanner else null,
                    )
                }
                if (markAsRead) markLoadedChatRead(chatId)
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

    private suspend fun markLoadedChatRead(chatId: String) {
        val state = uiState.value
        if (!presence.isResumed || state.loadedChatId != chatId || state.activeChatId != chatId) return
        val newestId = state.messages.maxOfOrNull { it.id } ?: return
        val visit = chatVisit
        val request = historyRequest
        val list = listRequest
        val marked = api.markRead(chatId, newestId)
        if (marked !is TelegramApiResult.Ok || visit != chatVisit || request != historyRequest || list != listRequest) return
        _uiState.update { latest ->
            if (latest.openedFromChat !== state.openedFromChat || !latest.isSignedIn) return@update latest
            latest.copy(chats = latest.chats.map { row ->
                if (row.chat == chatId) row.copy(unread = marked.value, mentions = minOf(marked.value, row.mentions)) else row
            })
        }
    }

    private suspend fun runAuthStep(block: suspend () -> TelegramApiResult<TelegramAccountStatus>): Boolean {
        if (_uiState.value.authBusy) return false
        val request = ++statusRequest
        val account = accountRevision
        _uiState.update { it.copy(authBusy = true, loadingStatus = false, errorBanner = null) }
        try {
            val res = block()
            if (account != accountRevision || request != statusRequest) return false
            return when (res) {
                is TelegramApiResult.Ok -> {
                    applyStatus(res.value)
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
                    clearAccount()
                    _uiState.update { it.copy(notOffered = true) }
                    presence.clear()
                    false
                }
            }
        } finally {
            if (account == accountRevision) _uiState.update { it.copy(authBusy = false) }
        }
    }

    private suspend fun applyStatus(status: TelegramAccountStatus, preserveLocalError: Boolean = false) {
        val account = accountRevision
        val previous = _uiState.value.status
        if (previous?.isSignedIn == true && (!status.isSignedIn || previous.user?.id != status.user?.id)) {
            clearAccount()
        }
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
                checkingIdentity = !foreground && status.isSignedIn,
                codeInput = if (status.stage == TelegramAuthStage.CODE_PENDING) current.codeInput else "",
                passwordInput = if (status.stage == TelegramAuthStage.TWO_FACTOR_REQUIRED) current.passwordInput else "",
                phoneInput = if (status.isSignedIn) "" else current.phoneInput,
                notOffered = false,
                unreachable = false,
                loadingStatus = false,
                errorBanner = nextError,
            )
        }
        if (account != accountRevision) presence.clear()
        if (foreground) presence.setResumed(true)
    }

    companion object {
        private const val SEARCH_TYPING_PAUSE_MS = 300L

        fun sortChats(chats: List<TelegramChat>): List<TelegramChat> =
            chats.sortedWith(
                compareByDescending<TelegramChat> { it.pinned }
                    .thenByDescending { it.lastMessage?.dateSec ?: 0L }
                    .thenByDescending { it.unread > 0 }
                    .thenBy { it.title.lowercase(Locale.ROOT) },
            )

        fun isChatSensitive(chat: TelegramChat, messages: List<TelegramMessage>): Boolean =
            OtpRedactionGuard.containsCredential(chat.title) || OtpRedactionGuard.containsCredential(chat.lastMessage?.previewText) ||
                messages.any {
                    it.chat != chat.chat || OtpRedactionGuard.containsCredential(it.fromName) ||
                        OtpRedactionGuard.containsCredential(it.media?.displayLabel)
                } ||
                OtpRedactionGuard.looksLikeSensitiveThread(chat.chat, messages.map { it.previewText })
    }
}

object TelegramContextBuilder {
    fun fromState(state: TelegramUiState): ForegroundContextSnapshot {
        if (state.ownerSheetOpen || state.checkingIdentity || state.authBusy) {
            return ForegroundContextSnapshot(
                view = "telegram",
                route = "/telegram/private",
                screen = "private",
                summary = "Telegram",
                sensitive = true,
            )
        }
        if (!state.isSignedIn) {
            return ForegroundContextSnapshot(
                view = "telegram",
                route = "/telegram/auth",
                screen = "auth",
                summary = "Telegram sign-in",
                sensitive = true,
                metadata = mapOf("stage" to (state.status?.stage?.wireName ?: "Unknown")),
            )
        }
        if (!state.canOfferScreen()) {
            return ForegroundContextSnapshot(view = "telegram", route = "/telegram", screen = "private", sensitive = true)
        }
        val conversation = state.activeChatId != null
        return ForegroundContextSnapshot(
            view = "telegram",
            route = if (conversation) "/telegram/chat" else "/telegram",
            screen = if (conversation) "conversation" else "chats",
            summary = if (conversation) "Telegram conversation" else "Telegram chats",
        )
    }
}

object TelegramAgentOpenHandler {
    suspend fun apply(store: TelegramStore, verified: VerifiedAgentOpen, current: () -> Boolean = { true }): Boolean {
        fun unavailable(): Boolean {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
            return false
        }
        if (!current()) return unavailable()
        val target = verified.parseTarget()
        if (target == null || !AlphaAgentOpenRouter.hostMatchesView(target.host, "telegram")) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        val firstLower = target.firstSegment()?.lowercase(Locale.ROOT)
        if (firstLower == "notice") {
            val chat = target.secondSegment()
            if (verified.payload != null || verified.uri != "alpha://telegram/notice" + (chat?.let { "/$it" } ?: "")) {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                return false
            }
            val opened = store.openNotice(chat, current)
            if (opened) verified.reply(true, """{"view":"telegram"}""", null)
            else verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
            return opened
        }
        val draft = target.queryOrPayload("draft", "text", "body")
        if (firstLower == "saved" || firstLower == "saved-messages" || firstLower == "saved_messages") {
            if (verified.uri != "alpha://telegram/$firstLower" || draft != null ||
                target.queryOrPayload("chat", "chatId", "username", "user", "query", "search", "q") != null
            ) {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                return false
            }
            if (!store.openSavedMessagesForAgent(current)) return unavailable()
            verified.reply(true, """{"view":"telegram","target":"saved-messages"}""", null)
            return true
        }
        val chatId = when {
            firstLower == "chat" || firstLower == "chats" -> target.secondSegment()
            else -> target.queryOrPayload("chat", "chatId")
        }
        if (!chatId.isNullOrBlank()) {
            if (!store.openForAgent(chatId, draft, current)) return unavailable()
            verified.reply(true, """{"view":"telegram","chat":"${BinderJsonCodec.escape(chatId)}"}""", null)
            return true
        }
        val username = target.queryOrPayload("username", "user")
        if (!username.isNullOrBlank()) {
            val opened = store.resolveAndOpenUsername(username, prefillDraft = draft, agentVisit = current)
            if (!opened || !current()) return unavailable()
            verified.reply(true, """{"view":"telegram","username":"${BinderJsonCodec.escape(username)}"}""", null)
            return true
        }
        val search = target.queryOrPayload("search", "q", "query")
        if ((!search.isNullOrBlank() || firstLower == "list" || firstLower == "inbox") &&
            !store.openListForAgent(search, current)
        ) return unavailable()
        verified.reply(true, """{"view":"telegram"}""", null)
        return true
    }
}

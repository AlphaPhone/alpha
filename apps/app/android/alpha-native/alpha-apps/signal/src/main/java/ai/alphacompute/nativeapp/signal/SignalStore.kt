package ai.alphacompute.nativeapp.signal

import ai.alphacompute.nativeapp.chatkit.OtpRedactionGuard
import ai.alphacompute.nativeapp.chatkit.ReplyDraftResult
import ai.alphacompute.nativeapp.common.canonicalPhoneDigits
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class SignalOverlay { NEW_CHAT, LIST_OPTIONS, CHAT_OPTIONS, DISAPPEARING }

class SignalSearchEdit internal constructor() {
    private val submitted = AtomicBoolean()
    internal fun claim() = submitted.compareAndSet(false, true)
}

data class SignalUiState(
    val status: SignalStatus? = null,
    val notOffered: Boolean = false,
    val unreachable: Boolean = false,
    val loadingStatus: Boolean = false,
    val onboardingChoice: SignalOnboardingChoice = SignalOnboardingChoice.HUB,
    val deviceNameInput: String = SignalApiClient.DEFAULT_DEVICE_NAME,
    val registerPhoneInput: String = "",
    val registerCaptchaInput: String = "",
    val registerCodeInput: String = "",
    val registerDisplayNameInput: String = "",
    val registerPinInput: String = "",
    val registerRegLock: Boolean = false,
    val migrateMethod: String = "Svr2PinRecovery",
    val migratePhoneInput: String = "",
    val migratePinInput: String = "",
    val migratePassphraseInput: String = "",
    val migrateBackupPayloadInput: String = "",
    val linkingBusy: Boolean = false,
    val activeLink: SignalLinkStart? = null,
    val linkDismissed: Boolean = false,
    val filter: SignalChatFilter = SignalChatFilter.ALL,
    val searchQuery: String = "",
    val searchEdit: SignalSearchEdit? = null,
    val filterVisit: Any? = null,
    val chats: List<SignalChat> = emptyList(),
    val chatsById: Map<String, SignalChat> = emptyMap(),
    val requestCount: Int = 0,
    val loadingChats: Boolean = false,
    val syncingFromPhone: Boolean = false,
    val searchResults: List<SignalSearchResult> = emptyList(),
    val activeChatId: String? = null,
    val activeChatSnapshot: SignalChat? = null,
    val chatVisit: Any? = null,
    val messages: List<SignalMessage> = emptyList(),
    val loadingMessages: Boolean = false,
    val loadedHistoryChatId: String? = null,
    val inChatSearchOpen: Boolean = false,
    val inChatSearchQuery: String = "",
    val inChatSearchEdit: SignalSearchEdit? = null,
    val inChatSearchResults: List<SignalSearchResult> = emptyList(),
    val composerText: String = "",
    val overlay: SignalOverlay? = null,
    val actionTarget: SignalMessage? = null,
    val photoViewerOpen: Boolean = false,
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
    val safetyNumberSheet: SignalSafetyNumber? = null,
    val safetyBusy: Boolean = false,
    val settingsOpen: Boolean = false,
    val linkedDevices: List<SignalLinkedDevice> = emptyList(),
    val agentPolicy: SignalAgentPolicy = SignalAgentPolicy(),
    val unlinkConfirmOpen: Boolean = false,
    val statusMessage: String? = null,
    val errorBanner: String? = null,
) {
    val isLinked: Boolean
        get() = status?.isLinked == true

    val activeProvisioningUri: String?
        get() = activeLink?.provisioningUri ?: status?.provisioningUri

    val hasLinkError: Boolean
        get() = !isLinked && (
            status?.state == SignalConnectionState.ERROR ||
                !status?.error.isNullOrBlank()
            )

    val isLinkingFlow: Boolean
        get() = !isLinked && !hasLinkError && !isQrExpired &&
            (status?.isLinking == true || activeProvisioningUri != null)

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
                ?: chatsById[id]
                ?: activeChatSnapshot?.takeIf { it.id == id }
        }

    val canSendMessage: Boolean
        get() = when {
            editingMessage != null -> composerText.isNotBlank() && !sendingMessage && mutatingMessageId == null
            else -> (composerText.isNotBlank() || pendingAttachments.isNotEmpty()) && !sendingMessage
        }
}

data class PendingSignalExport(
    val attachment: SignalAttachment,
    val bytes: ByteArray,
)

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
        qrExpiresAt = 0L,
    )

class SignalStore(
    private val api: SignalApiClient,
) {
    private val _uiState = MutableStateFlow(SignalUiState())
    val uiState: StateFlow<SignalUiState> = _uiState.asStateFlow()

    @Volatile
    private var pendingExport: PendingSignalExport? = null

    private fun SignalUiState.clearChatOperations() = copy(
        sendingMessage = false,
        draftingReply = false,
        loadingMessages = false,
        mutatingMessageId = null,
    )

    private inline fun updateChat(origin: SignalUiState, change: (SignalUiState) -> SignalUiState) {
        _uiState.update { current ->
            if (current.chatVisit === origin.chatVisit && current.activeChatId == origin.activeChatId &&
                current.status?.aci == origin.status?.aci) {
                change(current)
            } else current
        }
    }

    fun stagePendingExport(attachment: SignalAttachment, bytes: ByteArray) {
        pendingExport = PendingSignalExport(attachment, bytes)
    }

    fun consumePendingExport(): PendingSignalExport? {
        val current = pendingExport
        pendingExport = null
        return current
    }

    suspend fun refreshStatusAndData(isBackgroundPoll: Boolean = false) {
        if (!isBackgroundPoll) {
            _uiState.update { it.copy(loadingStatus = true) }
        }
        when (val res = api.getStatus()) {
            is SignalApiResult.Ok -> {
                _uiState.update { current ->
                    val stillDismissed = current.linkDismissed && res.value.holdsLinkSession()
                    val status = if (stillDismissed) res.value.withoutLinkSession() else res.value
                    val shouldClearLink = status.isLinked ||
                        status.state == SignalConnectionState.ERROR ||
                        !status.error.isNullOrBlank() ||
                        status.authStage == "LinkSecondaryNaming" ||
                        (!status.isLinking && status.provisioningUri.isNullOrBlank())
                    val nextLink = if (shouldClearLink) null else current.activeLink
                    val session = if (current.isLinked && (!status.isLinked || current.status?.aci != status.aci)) {
                        SignalUiState(deviceNameInput = current.deviceNameInput)
                    } else current
                    val nextChoice = inferOnboardingChoice(status, session.onboardingChoice)
                    val nextError = when {
                        status.error != null -> status.error
                        status.state == SignalConnectionState.ERROR -> session.errorBanner ?: "Signal linking failed. Try again."
                        isBackgroundPoll && status.isLinked && !session.unreachable -> session.errorBanner
                        else -> null
                    }
                    session.copy(
                        status = status,
                        activeLink = nextLink,
                        onboardingChoice = nextChoice,
                        linkDismissed = stillDismissed,
                        notOffered = false,
                        unreachable = false,
                        loadingStatus = false,
                        errorBanner = nextError,
                    )
                }
                val status = _uiState.value.status ?: res.value
                if (status.isLinked) {
                    refreshChats(isBackgroundPoll = isBackgroundPoll)
                    refreshProposal()
                    val openChat = _uiState.value.activeChatId
                    if (openChat != null) {
                        loadHistory(openChat, isBackgroundPoll = isBackgroundPoll)
                    }
                } else if (status.state == SignalConnectionState.DISCONNECTED) {
                    _uiState.update {
                        it.clearChatOperations().copy(
                            chats = emptyList(),
                            chatsById = emptyMap(),
                            activeChatId = null,
                            chatVisit = null,
                            overlay = null,
                            activeChatSnapshot = null,
                            messages = emptyList(),
                            loadingMessages = false,
                            loadedHistoryChatId = null,
                            replyingToMessage = null,
                            editingMessage = null,
                            actionTarget = null,
                            pendingDeleteMessage = null,
                            pendingProposal = null,
                        )
                    }
                }
            }
            is SignalApiResult.NotOffered -> {
                _uiState.update {
                    it.clearChatOperations().copy(
                        status = null,
                        notOffered = true,
                        unreachable = false,
                        loadingStatus = false,
                        chats = emptyList(),
                        chatsById = emptyMap(),
                        activeChatId = null,
                        chatVisit = null,
                        overlay = null,
                        activeChatSnapshot = null,
                        messages = emptyList(),
                        loadingMessages = false,
                        loadedHistoryChatId = null,
                        replyingToMessage = null,
                        editingMessage = null,
                        actionTarget = null,
                        pendingDeleteMessage = null,
                    )
                }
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

    // ---- Onboarding inputs & actions ----

    fun selectOnboardingChoice(choice: SignalOnboardingChoice) {
        _uiState.update { it.copy(onboardingChoice = choice, errorBanner = null, statusMessage = null) }
    }

    fun updateDeviceName(name: String) {
        _uiState.update { it.copy(deviceNameInput = name.take(48)) }
    }

    fun updateRegisterPhone(phone: String) {
        _uiState.update { it.copy(registerPhoneInput = phone.take(24), errorBanner = null) }
    }

    fun updateRegisterCaptcha(token: String) {
        _uiState.update { it.copy(registerCaptchaInput = token.take(2048), errorBanner = null) }
    }

    fun updateRegisterCode(code: String) {
        _uiState.update { it.copy(registerCodeInput = code.filter(Char::isDigit).take(6), errorBanner = null) }
    }

    fun updateRegisterDisplayName(name: String) {
        _uiState.update { it.copy(registerDisplayNameInput = name.take(64), errorBanner = null) }
    }

    fun updateRegisterPin(pin: String) {
        _uiState.update { it.copy(registerPinInput = pin.take(32), errorBanner = null) }
    }

    fun updateRegisterRegLock(enabled: Boolean) {
        _uiState.update { it.copy(registerRegLock = enabled) }
    }

    fun updateMigrateMethod(method: String) {
        _uiState.update { it.copy(migrateMethod = method, errorBanner = null) }
    }

    fun updateMigratePhone(phone: String) {
        _uiState.update { it.copy(migratePhoneInput = phone.take(24), errorBanner = null) }
    }

    fun updateMigratePin(pin: String) {
        _uiState.update { it.copy(migratePinInput = pin.take(32), errorBanner = null) }
    }

    fun updateMigratePassphrase(passphrase: String) {
        _uiState.update { it.copy(migratePassphraseInput = passphrase.take(128), errorBanner = null) }
    }

    fun updateMigrateBackupPayload(payload: String) {
        _uiState.update { it.copy(migrateBackupPayloadInput = payload, errorBanner = null) }
    }

    suspend fun startRegistration(transport: String = "Sms"): Boolean {
        val phone = _uiState.value.registerPhoneInput.trim()
        if (phone.isEmpty()) {
            _uiState.update { it.copy(errorBanner = "Enter your phone number with country code.") }
            return false
        }
        return runOnboardingStatusOp { api.registerStart(phone, transport) }
    }

    suspend fun submitRegistrationCaptcha(): Boolean {
        val token = _uiState.value.registerCaptchaInput.trim()
        if (token.isEmpty()) {
            _uiState.update { it.copy(errorBanner = "Paste the verification token to continue.") }
            return false
        }
        return runOnboardingStatusOp { api.registerCaptcha(token) }
    }

    suspend fun verifyRegistrationCode(): Boolean {
        val code = _uiState.value.registerCodeInput.trim()
        if (code.length < 6) {
            _uiState.update { it.copy(errorBanner = "Enter the 6-digit verification code.") }
            return false
        }
        return runOnboardingStatusOp { api.registerVerify(code) }
    }

    suspend fun saveRegistrationProfilePin(): Boolean {
        val state = _uiState.value
        val name = state.registerDisplayNameInput.trim()
        val pin = state.registerPinInput.trim()
        if (name.isEmpty()) {
            _uiState.update { it.copy(errorBanner = "Enter your display name.") }
            return false
        }
        if (pin.length < 4) {
            _uiState.update { it.copy(errorBanner = "Create a PIN of at least 4 characters.") }
            return false
        }
        return runOnboardingStatusOp { api.registerProfilePin(name, pin, state.registerRegLock) }
    }

    suspend fun startMigration(method: String = _uiState.value.migrateMethod): Boolean {
        val phone = _uiState.value.migratePhoneInput.trim().takeIf { it.isNotEmpty() }
        _uiState.update { it.copy(migrateMethod = method) }
        return runOnboardingStatusOp { api.migrateStart(method, phone) }
    }

    suspend fun verifyMigrationPin(): Boolean {
        val pin = _uiState.value.migratePinInput.trim()
        if (pin.length < 4) {
            _uiState.update { it.copy(errorBanner = "Enter your Signal PIN.") }
            return false
        }
        return runOnboardingStatusOp { api.migrateVerifyPin(pin) }
    }

    suspend fun confirmTransferSas(matched: Boolean): Boolean =
        runOnboardingStatusOp { api.migrateConfirmSas(matched) }

    suspend fun importEncryptedBackup(): Boolean {
        val state = _uiState.value
        val passphrase = state.migratePassphraseInput.trim()
        val payload = state.migrateBackupPayloadInput.trim()
        if (passphrase.isEmpty() || payload.isEmpty()) {
            _uiState.update { it.copy(errorBanner = "Enter your backup passphrase and backup data.") }
            return false
        }
        return runOnboardingStatusOp { api.migrateImportBackup(passphrase, payload) }
    }

    private suspend fun runOnboardingStatusOp(op: suspend () -> SignalApiResult<SignalStatus>): Boolean {
        if (_uiState.value.linkingBusy) return false
        _uiState.update { it.copy(linkingBusy = true, errorBanner = null, statusMessage = null) }
        return when (val res = op()) {
            is SignalApiResult.Ok -> {
                val next = res.value
                _uiState.update { current ->
                    current.copy(
                        status = next,
                        onboardingChoice = inferOnboardingChoice(next, current.onboardingChoice),
                        linkingBusy = false,
                        unreachable = false,
                        errorBanner = next.error,
                    )
                }
                if (next.isLinked) {
                    refreshChats()
                    refreshProposal()
                }
                next.error == null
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

    suspend fun startDeviceLinking(): Boolean {
        if (_uiState.value.linkingBusy) return false
        if (_uiState.value.status?.configured == false) {
            _uiState.update { it.copy(errorBanner = "Signal is not set up on this phone.") }
            return false
        }
        _uiState.update {
            it.copy(
                onboardingChoice = SignalOnboardingChoice.LINK,
                linkingBusy = true,
                linkDismissed = false,
                errorBanner = null,
                statusMessage = null,
            )
        }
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
                        authStage = SignalAuthStage.LINK_SECONDARY_QR.wireValue,
                        error = null,
                        troubleCode = null,
                        qrExpiresAt = started.expiresAt,
                        serverNowMs = current.status?.serverNowMs
                            ?.takeIf { started.expiresAt <= 0L || it < started.expiresAt }
                            ?: 0L,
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

    suspend fun confirmDeviceLink(): Boolean {
        val deviceName = _uiState.value.deviceNameInput.trim().ifEmpty { SignalApiClient.DEFAULT_DEVICE_NAME }
        return runOnboardingStatusOp { api.confirmLink(deviceName) }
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

    suspend fun unlinkDevice(): Boolean {
        _uiState.update { it.copy(unlinkConfirmOpen = false, settingsOpen = false, linkingBusy = true) }
        return when (val res = api.signOut()) {
            is SignalApiResult.Ok -> {
                pendingExport = null
                _uiState.update {
                    it.clearChatOperations().copy(
                        status = res.value ?: SignalStatus(
                            state = SignalConnectionState.DISCONNECTED,
                            connected = false,
                            linking = false,
                        ),
                        onboardingChoice = SignalOnboardingChoice.HUB,
                        activeLink = null,
                        linkingBusy = false,
                        chats = emptyList(),
                        chatsById = emptyMap(),
                        searchResults = emptyList(),
                        activeChatId = null,
                        chatVisit = null,
                        overlay = null,
                        activeChatSnapshot = null,
                        messages = emptyList(),
                        loadingMessages = false,
                        loadedHistoryChatId = null,
                        composerText = "",
                        replyingToMessage = null,
                        editingMessage = null,
                        actionTarget = null,
                        pendingDeleteMessage = null,
                        pendingAttachments = emptyList(),
                        attachmentPayloads = emptyMap(),
                        loadingAttachmentIds = emptySet(),
                        attachmentErrors = emptyMap(),
                        pendingProposal = null,
                        safetyNumberSheet = null,
                        linkedDevices = emptyList(),
                        statusMessage = "Device unlinked.",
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

    // ---- Chats & Search ----

    suspend fun setFilter(filter: SignalChatFilter): Boolean {
        _uiState.update { it.copy(filter = filter, filterVisit = Any()) }
        return refreshChats()
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { state ->
            state.copy(
                searchQuery = query,
                searchEdit = SignalSearchEdit(),
                loadingChats = false,
                searchResults = if (query.isBlank()) emptyList() else state.searchResults,
            )
        }
    }

    suspend fun runSearch(edit: SignalSearchEdit? = uiState.value.searchEdit): Boolean {
        val state = _uiState.value
        if (edit == null || edit !== state.searchEdit || !edit.claim()) return false
        val query = state.searchQuery.trim()
        if (query.isEmpty()) {
            _uiState.update { it.copy(searchResults = emptyList()) }
            return refreshChats()
        }
        val response = api.searchMessages(query)
        _uiState.update { current ->
            if (current.searchEdit !== edit || !current.isLinked || current.status?.aci != state.status?.aci) return@update current
            when (response) {
                is SignalApiResult.Ok -> current.copy(searchResults = response.value, errorBanner = null)
                is SignalApiResult.Error -> current.copy(errorBanner = response.message)
                is SignalApiResult.Unreachable -> current.copy(unreachable = true, errorBanner = response.message)
                SignalApiResult.NotOffered -> current.copy(notOffered = true)
            }
        }
        return response is SignalApiResult.Ok && uiState.value.searchEdit === edit
    }

    suspend fun syncFromPhone(): Boolean {
        if (!_uiState.value.isLinked) return false
        _uiState.update { it.copy(syncingFromPhone = true, errorBanner = null) }
        return try {
            when (val res = api.requestSync()) {
                is SignalApiResult.Ok -> {
                    _uiState.update { it.copy(statusMessage = "Sync requested from your phone.") }
                    refreshStatusAndData()
                    true
                }
                SignalApiResult.NotOffered -> {
                    refreshStatusAndData()
                    true
                }
                is SignalApiResult.Error -> {
                    refreshStatusAndData()
                    _uiState.update { it.copy(errorBanner = res.message) }
                    false
                }
                is SignalApiResult.Unreachable -> {
                    _uiState.update { it.copy(unreachable = true, errorBanner = res.message) }
                    false
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            _uiState.update { it.copy(syncingFromPhone = false) }
        }
    }

    suspend fun refreshChats(isBackgroundPoll: Boolean = false): Boolean {
        val state = _uiState.value
        if (!state.isLinked) return false
        if (!isBackgroundPoll) {
            _uiState.update { it.copy(loadingChats = true) }
        }
        val res = api.listChats(query = state.searchQuery, filter = state.filter)
        val latest = _uiState.value
        if (!latest.isLinked || latest.status?.aci != state.status?.aci ||
            latest.filterVisit !== state.filterVisit || latest.searchEdit !== state.searchEdit
        ) return false
        when (res) {
            is SignalApiResult.Ok -> {
                val sorted = sortChats(res.value.chats)
                _uiState.update { current ->
                    val mergedById = LinkedHashMap(current.chatsById)
                    for (chat in sorted) {
                        mergedById[chat.id] = chat
                    }
                    val refreshedSnapshot = current.activeChatId?.let { mergedById[it] } ?: current.activeChatSnapshot
                    current.copy(
                        chats = sorted,
                        chatsById = mergedById,
                        activeChatSnapshot = refreshedSnapshot,
                        requestCount = res.value.requestCount,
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
        return res is SignalApiResult.Ok
    }

    suspend fun createNewChat(recipient: String, title: String? = null): Boolean {
        val cleanRecipient = recipient.trim()
        if (cleanRecipient.isEmpty()) {
            _uiState.update { it.copy(errorBanner = "Enter a phone number or username.") }
            return false
        }
        return when (val res = api.createChat(cleanRecipient, title)) {
            is SignalApiResult.Ok -> {
                val created = res.value
                _uiState.update { current ->
                    current.copy(
                        chatsById = current.chatsById + (created.id to created),
                        chats = sortChats((current.chats.filterNot { it.id == created.id }) + created),
                        errorBanner = null,
                    )
                }
                openChat(created.id, fallbackTitle = created.title)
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

    suspend fun createGroup(title: String, members: List<String>): Boolean {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) {
            _uiState.update { it.copy(errorBanner = "Enter a group name.") }
            return false
        }
        return when (val res = api.createGroup(cleanTitle, members)) {
            is SignalApiResult.Ok -> {
                val created = res.value
                _uiState.update { current ->
                    current.copy(
                        chatsById = current.chatsById + (created.id to created),
                        chats = sortChats((current.chats.filterNot { it.id == created.id }) + created),
                        errorBanner = null,
                    )
                }
                openChat(created.id, fallbackTitle = created.title)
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

    suspend fun togglePinChat(chat: SignalChat): Boolean =
        runChatMutation { api.pinChat(chat.id, !chat.pinned) }

    suspend fun toggleMuteChat(chat: SignalChat): Boolean =
        runChatMutation { api.muteChat(chat.id, !chat.muted) }

    suspend fun toggleArchiveChat(chat: SignalChat): Boolean =
        runChatMutation { api.archiveChat(chat.id, !chat.archived) }

    suspend fun respondToRequest(chatId: String, decision: String): Boolean {
        val ok = runChatMutation { api.respondRequest(chatId, decision) }
        if (ok && (decision == "delete" || decision == "block") && _uiState.value.activeChatId == chatId) {
            closeChat()
        }
        return ok
    }

    suspend fun setDisappearingTimer(chatId: String, seconds: Int): Boolean =
        runChatMutation { api.setDisappearing(chatId, seconds) }

    suspend fun leaveGroup(groupId: String): Boolean {
        val ok = runChatMutation { api.leaveGroup(groupId) }
        if (ok && _uiState.value.activeChatId == groupId) {
            closeChat()
        }
        return ok
    }

    private suspend fun runChatMutation(op: suspend () -> SignalApiResult<Unit>): Boolean =
        when (val res = op()) {
            is SignalApiResult.Ok -> {
                refreshChats()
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

    // ---- Conversation ----

    suspend fun openChat(
        chatId: String,
        prefillDraft: String? = null,
        fallbackTitle: String? = null,
    ) {
        val state = _uiState.value
        val existing = state.chats.firstOrNull { it.id == chatId }
            ?: state.chatsById[chatId]
            ?: state.searchResults.firstOrNull { it.chatId == chatId }?.let { hit ->
                SignalChat(
                    id = hit.chatId,
                    type = if (hit.chatId.startsWith("grp:") || hit.chatId.startsWith("group:")) "group" else "direct",
                    title = hit.chatTitle,
                )
            }
            ?: state.activeChatSnapshot?.takeIf { it.id == chatId }
            ?: SignalChat(
                id = chatId,
                type = if (chatId.startsWith("group:") || chatId.startsWith("grp:")) "group" else "direct",
                title = fallbackTitle?.takeIf { it.isNotBlank() } ?: chatId,
            )
        _uiState.update {
            it.clearChatOperations().copy(
                activeChatId = chatId,
                chatVisit = Any(),
                overlay = null,
                activeChatSnapshot = existing,
                safetyNumberSheet = null,
                chatsById = it.chatsById + (chatId to existing),
                messages = emptyList(),
                loadingMessages = false,
                loadedHistoryChatId = null,
                inChatSearchOpen = false,
                inChatSearchQuery = "",
                inChatSearchEdit = null,
                inChatSearchResults = emptyList(),
                composerText = prefillDraft?.trim() ?: "",
                replyingToMessage = null,
                editingMessage = null,
                actionTarget = null,
                pendingDeleteMessage = null,
                pendingAttachments = emptyList(),
                attachmentPayloads = emptyMap(),
                loadingAttachmentIds = emptySet(),
                attachmentErrors = emptyMap(),
                statusMessage = null,
                errorBanner = null,
            )
        }
        api.setFrontChat(chatId)
        loadHistory(chatId, markAsRead = true)
    }

    suspend fun closeChat() {
        _uiState.update {
            it.clearChatOperations().copy(
                activeChatId = null,
                chatVisit = null,
                overlay = null,
                activeChatSnapshot = null,
                messages = emptyList(),
                loadingMessages = false,
                loadedHistoryChatId = null,
                inChatSearchOpen = false,
                inChatSearchQuery = "",
                inChatSearchEdit = null,
                inChatSearchResults = emptyList(),
                composerText = "",
                replyingToMessage = null,
                editingMessage = null,
                actionTarget = null,
                pendingDeleteMessage = null,
                pendingAttachments = emptyList(),
                attachmentPayloads = emptyMap(),
                loadingAttachmentIds = emptySet(),
                attachmentErrors = emptyMap(),
                safetyNumberSheet = null,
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

    fun setOverlay(overlay: SignalOverlay?) {
        _uiState.update { it.copy(overlay = overlay) }
    }

    fun setActionTarget(message: SignalMessage?) {
        _uiState.update { it.copy(actionTarget = message) }
    }

    fun startReply(message: SignalMessage) {
        if (message.deletedForEveryone) return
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
        _uiState.update { it.copy(replyingToMessage = null) }
    }

    fun startEdit(message: SignalMessage) {
        if (!message.isOutbound || message.isDeleted) return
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
        _uiState.update {
            it.copy(
                editingMessage = null,
                composerText = "",
                errorBanner = null,
            )
        }
    }

    fun requestDeleteMessage(message: SignalMessage) {
        if (message.deletedForEveryone) return
        _uiState.update { it.copy(pendingDeleteMessage = message, errorBanner = null) }
    }

    fun dismissDeleteMessage() {
        _uiState.update { it.copy(pendingDeleteMessage = null) }
    }
    fun addPendingAttachment(attachment: PendingSignalAttachment): Boolean {
        if (_uiState.value.replyingToMessage != null) {
            _uiState.update { it.copy(errorBanner = "Attachments cannot be sent with a Signal reply.") }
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
        return when (val res = api.getAttachment(safeId)) {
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
                    if (state.activeChatId != chatId) {
                        state.copy(loadingAttachmentIds = state.loadingAttachmentIds - safeId)
                    } else {
                        state.copy(
                            loadingAttachmentIds = state.loadingAttachmentIds - safeId,
                            attachmentErrors = state.attachmentErrors + (safeId to res.message),
                        )
                    }
                }
                false
            }
            is SignalApiResult.Unreachable -> {
                _uiState.update { state ->
                    if (state.activeChatId != chatId) {
                        state.copy(loadingAttachmentIds = state.loadingAttachmentIds - safeId, unreachable = true)
                    } else {
                        state.copy(
                            loadingAttachmentIds = state.loadingAttachmentIds - safeId,
                            attachmentErrors = state.attachmentErrors + (safeId to res.message),
                            unreachable = true,
                        )
                    }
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
        if ((text.isEmpty() && attachments.isEmpty()) || state.sendingMessage) return false
        val replyTarget = state.replyingToMessage
        val replyId = replyTarget?.numericId
        if (replyTarget != null && replyId == null) {
            updateChat(state) { it.copy(errorBanner = "Cannot reply to this message on the current Signal bridge.") }
            return false
        }
        updateChat(state) { it.copy(sendingMessage = true, errorBanner = null) }
        return try {
            val res = when {
                attachments.isNotEmpty() -> api.sendMediaMessage(chatId, text, attachments)
                replyId != null -> api.replyMessage(chatId, replyId, text)
                else -> api.sendMessage(chatId, text)
            }
            when (res) {
                is SignalApiResult.Ok -> {
                    val sent = res.value
                    updateChat(state) { current ->
                        val merged = (current.messages.filterNot { it.id == sent.id } + sent)
                            .sortedWith(compareBy<SignalMessage> { it.timestamp }.thenBy { it.id })
                        val updatedChats = current.chats.map { row ->
                            if (row.id == chatId) {
                                row.copy(lastMessage = sent.previewLabel, lastMessageAt = sent.timestamp, unreadCount = 0)
                            } else {
                                row
                            }
                        }
                        val updatedChatEntry = current.chatsById[chatId]?.copy(
                            lastMessage = sent.previewLabel,
                            lastMessageAt = sent.timestamp,
                            unreadCount = 0,
                        )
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
                            chats = sortChats(updatedChats),
                            chatsById = if (updatedChatEntry != null) current.chatsById + (chatId to updatedChatEntry) else current.chatsById,
                            activeChatSnapshot = updatedChatEntry ?: current.activeChatSnapshot,
                            composerText = if (current.composerText == state.composerText) "" else current.composerText,
                            replyingToMessage = current.replyingToMessage?.takeUnless { it == replyTarget },
                            pendingAttachments = current.pendingAttachments - attachments.toSet(),
                            attachmentPayloads = nextPayloads,
                            sendingMessage = false,
                            errorBanner = null,
                        )
                    }
                    true
                }
                is SignalApiResult.Error -> {
                    updateChat(state) { it.copy(sendingMessage = false, errorBanner = res.message) }
                    false
                }
                is SignalApiResult.Unreachable -> {
                    updateChat(state) { it.copy(sendingMessage = false, unreachable = true, errorBanner = res.message) }
                    false
                }
                SignalApiResult.NotOffered -> {
                    updateChat(state) { it.copy(sendingMessage = false, notOffered = true) }
                    false
                }
            }
        } catch (cancelled: CancellationException) {
            updateChat(state) { it.copy(sendingMessage = false) }
            throw cancelled
        }
    }

    suspend fun saveEditedMessage(): Boolean {
        val state = _uiState.value
        val chatId = state.activeChatId ?: return false
        val target = state.editingMessage ?: return false
        val numericId = target.numericId ?: run {
            updateChat(state) { it.copy(errorBanner = "Cannot edit this message on the current Signal bridge.") }
            return false
        }
        val newText = state.composerText.trim()
        if (newText.isEmpty() || state.sendingMessage || state.mutatingMessageId != null) return false
        updateChat(state) { it.copy(sendingMessage = true, mutatingMessageId = target.id, errorBanner = null) }
        return try {
            when (val res = api.editMessage(chatId, numericId, newText)) {
                is SignalApiResult.Ok -> {
                    val serverMsg = res.value
                    updateChat(state) { current ->
                        val messages = current.messages.map { msg ->
                            if (msg.id == target.id) {
                                serverMsg ?: msg.copy(text = newText, edited = true, editCount = msg.editCount + 1)
                            } else {
                                msg
                            }
                        }
                        val sameTarget = current.editingMessage == target
                        val finished = sameTarget && current.composerText == state.composerText
                        current.copy(
                            messages = messages,
                            editingMessage = when {
                                !sameTarget -> current.editingMessage
                                finished -> null
                                else -> messages.firstOrNull { it.id == target.id } ?: target
                            },
                            composerText = if (finished) "" else current.composerText,
                            sendingMessage = false,
                            mutatingMessageId = null,
                            statusMessage = "Message updated.",
                            errorBanner = null,
                        )
                    }
                    true
                }
                is SignalApiResult.Error -> {
                    updateChat(state) { it.copy(sendingMessage = false, mutatingMessageId = null, errorBanner = res.message) }
                    false
                }
                is SignalApiResult.Unreachable -> {
                    updateChat(state) {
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
                    updateChat(state) { it.copy(sendingMessage = false, mutatingMessageId = null, notOffered = true) }
                    false
                }
            }
        } catch (cancelled: CancellationException) {
            updateChat(state) { it.copy(sendingMessage = false, mutatingMessageId = null) }
            throw cancelled
        }
    }

    suspend fun reactToMessage(messageId: String, emoji: String): Boolean {
        val state = _uiState.value
        val chatId = state.activeChatId ?: return false
        val numericId = messageId.trim().toLongOrNull()?.takeIf { it > 0L } ?: run {
            updateChat(state) { it.copy(errorBanner = "Cannot react to this message on the current Signal bridge.") }
            return false
        }
        val cleanEmoji = emoji.trim()
        if (cleanEmoji.isEmpty()) return false
        return when (val res = api.reactToMessage(chatId, numericId, cleanEmoji)) {
            is SignalApiResult.Ok -> {
                val updatedMsg = res.value
                if (updatedMsg != null) {
                    updateChat(state) { current ->
                        current.copy(
                            messages = current.messages.map { if (it.id == updatedMsg.id) updatedMsg else it },
                            errorBanner = null,
                        )
                    }
                } else if (_uiState.value.chatVisit === state.chatVisit) {
                    loadHistory(chatId)
                }
                true
            }
            is SignalApiResult.Error -> {
                updateChat(state) { it.copy(errorBanner = res.message) }
                false
            }
            is SignalApiResult.Unreachable -> {
                updateChat(state) { it.copy(unreachable = true, errorBanner = res.message) }
                false
            }
            SignalApiResult.NotOffered -> {
                updateChat(state) { it.copy(notOffered = true) }
                false
            }
        }
    }

    suspend fun confirmDeleteMessage(forEveryone: Boolean): Boolean {
        val state = _uiState.value
        val chatId = state.activeChatId ?: return false
        val target = state.pendingDeleteMessage ?: return false
        val numericId = target.numericId ?: run {
            updateChat(state) {
                it.copy(
                    pendingDeleteMessage = null,
                    errorBanner = "Cannot delete this message on the current Signal bridge.",
                )
            }
            return false
        }
        if (state.mutatingMessageId != null) return false
        val effectiveForEveryone = forEveryone && target.isOutbound
        updateChat(state) { it.copy(pendingDeleteMessage = null, mutatingMessageId = target.id, errorBanner = null) }
        return try {
            when (val res = api.deleteMessage(chatId, numericId, effectiveForEveryone)) {
                is SignalApiResult.Ok -> {
                    val serverMsg = res.value
                    updateChat(state) { current ->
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
                    updateChat(state) { it.copy(mutatingMessageId = null, errorBanner = res.message) }
                    false
                }
                is SignalApiResult.Unreachable -> {
                    updateChat(state) { it.copy(mutatingMessageId = null, unreachable = true, errorBanner = res.message) }
                    false
                }
                SignalApiResult.NotOffered -> {
                    updateChat(state) { it.copy(mutatingMessageId = null, notOffered = true) }
                    false
                }
            }
        } catch (cancelled: CancellationException) {
            updateChat(state) { it.copy(mutatingMessageId = null) }
            throw cancelled
        }
    }

    suspend fun generateAiDraftReply(): Boolean {
        val state = _uiState.value
        val chat = state.activeChat ?: return false
        if (state.draftingReply) return false
        if (isSensitiveThread(chat.id, state.messages)) {
            _uiState.update { it.copy(statusMessage = "Unavailable for verification codes.") }
            return false
        }
        updateChat(state) { it.copy(draftingReply = true, errorBanner = null, statusMessage = null) }
        val result = try {
            api.requestReplyDraft(chat, state.messages)
        } catch (cancelled: CancellationException) {
            updateChat(state) { it.copy(draftingReply = false) }
            throw cancelled
        }
        var applied = false
        updateChat(state) { current ->
            val ready = current.copy(draftingReply = false)
            val unchanged = current.composerText == state.composerText &&
                current.replyingToMessage == state.replyingToMessage && current.editingMessage == state.editingMessage
            applied = unchanged && result is ReplyDraftResult.Drafted
            if (!unchanged) ready else when (result) {
                is ReplyDraftResult.Drafted -> ready.copy(composerText = result.draft)
                ReplyDraftResult.Empty -> ready.copy(statusMessage = "No suggestion available.")
                is ReplyDraftResult.Failed -> ready.copy(errorBanner = result.reason)
            }
        }
        return applied
    }

    // ---- Safety Number, Settings, Devices & Policy ----

    suspend fun openSafetyNumber(chatId: String): Boolean {
        _uiState.update { it.copy(safetyBusy = true, errorBanner = null) }
        return when (val res = api.getSafetyNumber(chatId)) {
            is SignalApiResult.Ok -> {
                _uiState.update { it.copy(safetyNumberSheet = res.value, safetyBusy = false) }
                true
            }
            is SignalApiResult.Error -> {
                _uiState.update { it.copy(safetyBusy = false, errorBanner = res.message) }
                false
            }
            is SignalApiResult.Unreachable -> {
                _uiState.update { it.copy(safetyBusy = false, unreachable = true, errorBanner = res.message) }
                false
            }
            SignalApiResult.NotOffered -> {
                _uiState.update { it.copy(safetyBusy = false, notOffered = true) }
                false
            }
        }
    }

    suspend fun verifySafetyNumber(chatId: String): Boolean {
        _uiState.update { it.copy(safetyBusy = true, errorBanner = null) }
        return when (val res = api.verifySafetyNumber(chatId)) {
            is SignalApiResult.Ok -> {
                _uiState.update { it.copy(safetyNumberSheet = res.value, safetyBusy = false) }
                refreshChats()
                true
            }
            is SignalApiResult.Error -> {
                _uiState.update { it.copy(safetyBusy = false, errorBanner = res.message) }
                false
            }
            is SignalApiResult.Unreachable -> {
                _uiState.update { it.copy(safetyBusy = false, unreachable = true, errorBanner = res.message) }
                false
            }
            SignalApiResult.NotOffered -> {
                _uiState.update { it.copy(safetyBusy = false, notOffered = true) }
                false
            }
        }
    }

    fun closeSafetyNumber() {
        _uiState.update { it.copy(safetyNumberSheet = null) }
    }

    suspend fun setSettingsOpen(open: Boolean) {
        _uiState.update { it.copy(settingsOpen = open) }
        if (open && _uiState.value.isLinked) {
            loadDevices()
            loadPolicy()
        }
    }

    suspend fun loadDevices() {
        when (val res = api.listDevices()) {
            is SignalApiResult.Ok -> _uiState.update { it.copy(linkedDevices = res.value) }
            else -> {}
        }
    }

    suspend fun unlinkCompanionDevice(deviceId: Int): Boolean =
        when (val res = api.unlinkDevice(deviceId)) {
            is SignalApiResult.Ok -> {
                loadDevices()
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

    suspend fun loadPolicy() {
        when (val res = api.getPolicy()) {
            is SignalApiResult.Ok -> _uiState.update { it.copy(agentPolicy = res.value) }
            else -> {}
        }
    }

    suspend fun updatePolicy(policy: SignalAgentPolicy): Boolean =
        when (val res = api.updatePolicy(policy)) {
            is SignalApiResult.Ok -> {
                _uiState.update { it.copy(agentPolicy = res.value, errorBanner = null) }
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

    // ---- In-chat search & Proposals ----

    fun setInChatSearchOpen(open: Boolean) {
        _uiState.update {
            it.copy(
                inChatSearchOpen = open,
                inChatSearchEdit = if (open) it.inChatSearchEdit else null,
                inChatSearchQuery = if (open) it.inChatSearchQuery else "",
                inChatSearchResults = if (open) it.inChatSearchResults else emptyList(),
            )
        }
    }

    fun updateInChatSearchQuery(query: String) {
        _uiState.update { it.copy(inChatSearchQuery = query, inChatSearchEdit = SignalSearchEdit()) }
    }

    suspend fun runInChatSearch(edit: SignalSearchEdit? = uiState.value.inChatSearchEdit): Boolean {
        val state = _uiState.value
        val chatId = state.activeChatId ?: return false
        if (!state.inChatSearchOpen || edit == null || state.inChatSearchEdit !== edit || !edit.claim()) return false
        val query = state.inChatSearchQuery.trim()
        if (query.isEmpty()) {
            _uiState.update { it.copy(inChatSearchResults = emptyList()) }
            return true
        }
        val response = api.searchMessages(query, chatId = chatId)
        _uiState.update { current ->
            if (!current.isLinked || current.chatVisit !== state.chatVisit || current.activeChatId != chatId ||
                !current.inChatSearchOpen || current.inChatSearchEdit !== edit || current.status?.aci != state.status?.aci
            ) {
                return@update current
            }
            when (response) {
                is SignalApiResult.Ok -> current.copy(inChatSearchResults = response.value)
                is SignalApiResult.Error -> current.copy(errorBanner = response.message)
                is SignalApiResult.Unreachable -> current.copy(unreachable = true, errorBanner = response.message)
                SignalApiResult.NotOffered -> current.copy(notOffered = true)
            }
        }
        return response is SignalApiResult.Ok && uiState.value.inChatSearchEdit === edit
    }

    suspend fun refreshProposal() {
        if (!_uiState.value.isLinked) return
        when (val res = api.getPendingProposal()) {
            is SignalApiResult.Ok -> _uiState.update { it.copy(pendingProposal = res.value) }
            else -> {}
        }
    }

    suspend fun approvePendingProposal(): Boolean {
        val proposal = _uiState.value.pendingProposal ?: return false
        _uiState.update { it.copy(proposalBusy = true) }
        return when (val res = api.approveProposal(proposal.id, proposal.revision)) {
            is SignalApiResult.Ok -> {
                _uiState.update { it.copy(pendingProposal = null, proposalBusy = false) }
                refreshChats()
                if (_uiState.value.activeChatId == proposal.chatId) {
                    loadHistory(proposal.chatId)
                }
                true
            }
            is SignalApiResult.Error -> {
                _uiState.update { it.copy(proposalBusy = false, errorBanner = res.message) }
                false
            }
            is SignalApiResult.Unreachable -> {
                _uiState.update { it.copy(proposalBusy = false, unreachable = true, errorBanner = res.message) }
                false
            }
            SignalApiResult.NotOffered -> {
                _uiState.update { it.copy(proposalBusy = false, notOffered = true) }
                false
            }
        }
    }

    suspend fun declinePendingProposal(): Boolean {
        val proposal = _uiState.value.pendingProposal ?: return false
        _uiState.update { it.copy(proposalBusy = true) }
        return when (val res = api.declineProposal(proposal.id)) {
            is SignalApiResult.Ok -> {
                _uiState.update { it.copy(pendingProposal = null, proposalBusy = false) }
                true
            }
            is SignalApiResult.Error -> {
                _uiState.update { it.copy(proposalBusy = false, errorBanner = res.message) }
                false
            }
            is SignalApiResult.Unreachable -> {
                _uiState.update { it.copy(proposalBusy = false, unreachable = true, errorBanner = res.message) }
                false
            }
            SignalApiResult.NotOffered -> {
                _uiState.update { it.copy(proposalBusy = false, notOffered = true) }
                false
            }
        }
    }

    suspend fun handleDeepLink(parsed: ParsedSignalIntent) {
        if (!_uiState.value.isLinked) return
        val needle = parsed.chatQuery?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val number = canonicalPhoneDigits(needle)
        val state = _uiState.value
        val candidates = state.chatsById.values.ifEmpty { state.chats }
        val matched = candidates.singleOrNull {
            it.id.equals(needle, ignoreCase = true) || it.aci?.equals(needle, ignoreCase = true) == true
        } ?: when {
            number.isNotEmpty() && needle.none(Char::isLetter) -> candidates.singleOrNull {
                number.length >= 7 && it.number?.let(::canonicalPhoneDigits) == number
            }
            else -> candidates.singleOrNull { it.title.equals(needle, ignoreCase = true) }
                ?: candidates.singleOrNull { it.title.contains(needle, ignoreCase = true) }
        }
        if (matched != null) {
            openChat(matched.id, prefillDraft = parsed.draftText, fallbackTitle = matched.title)
        }
    }

    fun dismissBanner() {
        _uiState.update { it.copy(errorBanner = null, statusMessage = null) }
    }

    private suspend fun loadHistory(
        chatId: String,
        markAsRead: Boolean = false,
        isBackgroundPoll: Boolean = false,
    ) {
        val opened = _uiState.value.chatVisit
        if (_uiState.value.activeChatId != chatId) return
        if (!isBackgroundPoll) _uiState.update { it.copy(loadingMessages = true) }
        val response = api.getHistory(chatId)
        _uiState.update { current ->
            if (!current.isLinked || current.activeChatId != chatId || current.chatVisit !== opened) return@update current
            val settled = current.copy(loadingMessages = false)
            when (response) {
                is SignalApiResult.Ok -> settled.copy(
                    messages = response.value.messages,
                    loadedHistoryChatId = chatId,
                    errorBanner = if (isBackgroundPoll && !current.unreachable) current.errorBanner else null,
                )
                is SignalApiResult.Error -> settled.copy(loadedHistoryChatId = null, errorBanner = response.message)
                is SignalApiResult.Unreachable -> settled.copy(loadedHistoryChatId = null, unreachable = true, errorBanner = response.message)
                SignalApiResult.NotOffered -> settled.copy(loadedHistoryChatId = null, notOffered = true)
            }
        }
        if (!markAsRead || response !is SignalApiResult.Ok || _uiState.value.chatVisit !== opened) return
        val newestId = response.value.messages.mapNotNull { it.numericId }.maxOrNull()
            ?: response.value.messages.maxOfOrNull { it.timestamp }?.takeIf { it > 0L } ?: return
        val read = api.markRead(chatId, newestId)
        if (read is SignalApiResult.Ok) {
            _uiState.update { state ->
                if (!state.isLinked || state.chatVisit !== opened) return@update state
                state.copy(
                    chats = state.chats.map { row ->
                        if (row.id == chatId) row.copy(unreadCount = read.value) else row
                    },
                    chatsById = state.chatsById[chatId]?.let {
                        state.chatsById + (chatId to it.copy(unreadCount = read.value))
                    } ?: state.chatsById,
                    activeChatSnapshot = state.activeChatSnapshot?.copy(unreadCount = read.value),
                )
            }
        }
    }

    companion object {
        const val MAX_PENDING_ATTACHMENTS = 4
        const val MAX_MESSAGE_ATTACHMENT_BYTES = 4 * 1024 * 1024
        const val MAX_CACHED_ATTACHMENT_BYTES = 16L * 1024 * 1024
        const val AUTO_LOAD_IMAGE_MAX_BYTES = 1024 * 1024

        private fun inferOnboardingChoice(
            status: SignalStatus,
            current: SignalOnboardingChoice,
        ): SignalOnboardingChoice = when (status.parsedStage) {
            SignalAuthStage.REGISTER_PHONE,
            SignalAuthStage.REGISTER_CAPTCHA,
            SignalAuthStage.REGISTER_VERIFY,
            SignalAuthStage.REGISTER_PROFILE_PIN -> SignalOnboardingChoice.REGISTER
            SignalAuthStage.LINK_SECONDARY_QR,
            SignalAuthStage.LINK_SECONDARY_NAMING -> SignalOnboardingChoice.LINK
            SignalAuthStage.MIGRATE_CHOOSE,
            SignalAuthStage.MIGRATE_SVR_PIN,
            SignalAuthStage.MIGRATE_DEVICE_TRANSFER,
            SignalAuthStage.MIGRATE_BACKUP_IMPORT -> SignalOnboardingChoice.MIGRATE
            SignalAuthStage.AUTHENTICATED -> SignalOnboardingChoice.HUB
            else -> if (!status.provisioningUri.isNullOrBlank()) SignalOnboardingChoice.LINK else current
        }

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
                compareByDescending<SignalChat> { it.pinned }
                    .thenByDescending { it.lastMessageAt ?: 0L }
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
        if (!state.isLinked) {
            return ForegroundContextSnapshot(
                view = "signal",
                route = "/signal/setup",
                screen = "setup",
                summary = if (state.isLinkingFlow) "Signal device linking" else "Signal setup",
                sensitive = true,
            )
        }
        if (state.safetyNumberSheet != null) {
            return ForegroundContextSnapshot(
                view = "signal",
                route = "/signal/safety-number",
                screen = "safety-number",
                summary = "Signal safety number",
                sensitive = true,
            )
        }
        if (!state.canOfferScreen()) {
            return ForegroundContextSnapshot(view = "signal", route = "/signal", screen = "private", sensitive = true)
        }
        val active = state.activeChat
        if (active != null) {
            return ForegroundContextSnapshot(
                view = "signal",
                route = "/signal/chat/${active.id}",
                screen = "conversation",
                focusedEntityId = active.id,
                summary = active.title,
                sensitive = false,
                metadata = mapOf(
                    "type" to active.type,
                    "messageCount" to state.messages.size.toString(),
                    "redacted" to "false",
                ),
            )
        }
        val unread = state.chats.sumOf { it.unreadCount }
        return ForegroundContextSnapshot(
            view = "signal",
            route = "/signal",
            screen = "chats",
            summary = "${state.chats.size} chats, $unread unread",
            sensitive = false,
            metadata = mapOf(
                "chatCount" to state.chats.size.toString(),
                "unreadCount" to unread.toString(),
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
        if (!chatId.isNullOrBlank()) {
            if (!store.uiState.value.isLinked) {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                return false
            }
            store.openChat(chatId, prefillDraft = draft)
            verified.reply(true, """{"view":"signal","chat":"${BinderJsonCodec.escape(chatId)}"}""", null)
            return true
        }
        val search = target.queryOrPayload("search", "q", "query")
        if (!search.isNullOrBlank()) {
            if (!store.uiState.value.isLinked) {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                return false
            }
            store.closeChat()
            store.updateSearchQuery(search)
            store.runSearch()
        } else if (store.uiState.value.isLinked && (firstLower == "list" || firstLower == "inbox")) {
            store.closeChat()
        }
        verified.reply(true, """{"view":"signal"}""", null)
        return true
    }
}

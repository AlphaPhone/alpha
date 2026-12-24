package ai.alphacompute.nativeapp.signal

import ai.alphacompute.nativeapp.chatkit.ConversationPresence
import ai.alphacompute.nativeapp.chatkit.OtpRedactionGuard
import ai.alphacompute.nativeapp.chatkit.ReplyDraftResult
import ai.alphacompute.nativeapp.common.canonicalPhoneKey
import ai.alphacompute.nativeapp.common.dialablePhoneNumber
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

private const val RECENT_SYNC = "Sync already requested."
private const val SYNC_REQUESTED = "Sync requested from your phone."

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
    val checkingIdentity: Boolean = false,
    val onboardingChoice: SignalOnboardingChoice = SignalOnboardingChoice.HUB,
    val linkedDeviceOnly: Boolean = false,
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
    val listCurrent: Boolean = false,
    val markingListed: Any? = null,
    val syncingFromPhone: Boolean = false,
    val syncCoolingDown: Boolean = false,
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
    val policyReady: Boolean = false,
    val settingsBusy: Boolean = false,
    val linkedDevices: List<SignalLinkedDevice> = emptyList(),
    val agentPolicy: SignalAgentPolicy = SignalAgentPolicy(),
    val unlinkConfirmOpen: Boolean = false,
    val statusMessage: String? = null,
    val errorBanner: String? = null,
) {
    val canRequestSync: Boolean get() = !syncingFromPhone && !syncCoolingDown && markingListed == null

    val listedChats: List<SignalChat>
        get() {
            if (searchQuery.isBlank()) return chats
            val needle = searchQuery.trim().lowercase()
            return chats.filter {
                it.title.lowercase().contains(needle) || it.number?.lowercase()?.contains(needle) == true ||
                    it.lastMessage?.lowercase()?.contains(needle) == true
            }
        }

    val canMarkListed: Boolean
        get() = overlay == SignalOverlay.LIST_OPTIONS && markingListed == null && listCurrent && isLinked &&
            status?.configured == true && !(status.aci ?: status.number).isNullOrBlank() &&
            (status.authStage == null || status.parsedStage == SignalAuthStage.AUTHENTICATED) &&
            !notOffered && !unreachable && !loadingStatus && !checkingIdentity && !linkingBusy && !loadingChats &&
            !syncingFromPhone && !reviewingAction && activeChatId == null && filter != SignalChatFilter.REQUESTS &&
            listedChats.any { it.accepted && it.unreadCount > 0 }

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

    val pollIntervalMs: Long?
        get() = when {
            isLinkingFlow -> 2_000L
            isLinked || notOffered || unreachable || status?.configured == false -> 5_000L
            else -> null
        }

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

    fun containsAttachment(attachment: SignalAttachment, bytes: ByteArray): Boolean =
        isLinked && activeChatId != null && attachmentPayloads[attachment.id]?.bytes === bytes && messages.any {
            it.chatId == activeChatId && !it.isDeleted && attachment in it.attachments
        }

    val reviewingAction: Boolean
        get() = unlinkConfirmOpen || pendingDeleteMessage != null || safetyNumberSheet != null || settingsOpen ||
            (pendingProposal != null && (activeChatId == null || pendingProposal.chatId == activeChatId))

    val containsCredentials: Boolean
        get() {
            val chat = activeChat
            if (chat == null) {
                return searchQuery.isCredential() || chats.any { it.containsCredentials } ||
                    searchResults.any { it.containsCredentials }
            }
            return chat.containsCredentials || composerText.isCredential() ||
                SignalStore.isSensitiveThread(chat.id, messages) ||
                pendingAttachments.any { it.fileName.isCredential() } ||
                replyingToMessage?.containsCredentials == true || editingMessage?.containsCredentials == true ||
                (inChatSearchOpen && (inChatSearchQuery.isCredential() || inChatSearchResults.any { it.containsCredentials }))
        }

    val canRequestAiDraft: Boolean
        get() = isLinked && !checkingIdentity && !reviewingAction && !loadingMessages &&
            activeChat?.canWrite == true && !sendingMessage && !draftingReply &&
            editingMessage == null && pendingAttachments.isEmpty() && composerText.isBlank() && !containsCredentials

    val canSendMessage: Boolean
        get() = activeChat?.canWrite == true && composerText.isNotBlank() && !sendingMessage &&
            (editingMessage == null || mutatingMessageId == null)
}

private fun String?.isCredential() = OtpRedactionGuard.containsCredential(this)

internal val SignalChat.containsCredentials: Boolean
    get() = title.isCredential() || lastMessage.isCredential()

private val SignalSearchResult.containsCredentials: Boolean
    get() = text.isCredential() || chatTitle.isCredential() || senderName.isCredential()

private val SignalMessage.containsCredentials: Boolean
    get() = text.isCredential() || senderName.isCredential() || quoteText.isCredential() || quoteAuthor.isCredential() ||
        attachments.any { it.caption.isCredential() || it.fileName.isCredential() }

data class PendingSignalExport(
    val attachment: SignalAttachment,
    val bytes: ByteArray,
    val visit: Long,
)

private fun SignalStatus.holdsLinkSession(): Boolean =
    !isLinked && (isLinking || !provisioningUri.isNullOrBlank() || authStage == "LinkSecondaryNaming")

private fun SignalStatus.withoutLinkSession(): SignalStatus =
    copy(
        state = SignalConnectionState.DISCONNECTED,
        linking = false,
        provisioningUri = null,
        authStage = null,
        transferSasCode = null,
        transferTicket = null,
        transferUri = null,
        error = null,
        troubleCode = null,
        qrExpiresAt = 0L,
    )

class SignalStore(
    private val api: SignalApiClient,
    initiallyResumed: Boolean = true,
    linkedDeviceOnly: Boolean = false,
) {
    private val presence = ConversationPresence<String>(initiallyResumed) { api.setFrontChat(it.orEmpty()) }
    private val emptyState = SignalUiState(linkedDeviceOnly = linkedDeviceOnly)
    private val _uiState = MutableStateFlow(emptyState)
    val uiState: StateFlow<SignalUiState> = _uiState.asStateFlow()
    private var accountRevision = 0L
    private var statusRequest = 0L
    private var onboardingRequest = 0L
    private var safetyRequest = 0L
    private var settingsRequest = 0L
    private var creatingChat = false
    private var proposalRequest = 0L
    private var syncRequest = 0L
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
            syncRequest++
            listRequest++
            statusRequest++
            historyRequest++
            safetyRequest++
            settingsRequest++
            _uiState.update {
                it.copy(
                    loadingMessages = false,
                    checkingIdentity = it.isLinked,
                    loadingChats = false,
                    listCurrent = false,
                    markingListed = null,
                    syncingFromPhone = false,
                    syncCoolingDown = false,
                    statusMessage = it.statusMessage.takeUnless { message -> message == RECENT_SYNC },
                    overlay = it.overlay.takeUnless { overlay -> overlay == SignalOverlay.LIST_OPTIONS },
                    safetyNumberSheet = null,
                    safetyBusy = false,
                    settingsOpen = false,
                    settingsBusy = false,
                    policyReady = false,
                )
            }
            presence.setResumed(false)
        }
    }

    private suspend fun clearAccount(): Boolean {
        accountRevision++
        onboardingRequest++
        safetyRequest++
        settingsRequest++
        creatingChat = false
        val revision = ++statusRequest
        chatVisit++
        pendingExport = null
        _uiState.value = emptyState
        presence.clear()
        return revision == statusRequest
    }

    @Volatile
    private var pendingExport: PendingSignalExport? = null

    internal val hasPendingExport: Boolean get() = pendingExport != null

    fun stagePendingExport(attachment: SignalAttachment, bytes: ByteArray) {
        pendingExport = PendingSignalExport(attachment, bytes, chatVisit)
    }

    fun consumePendingExport(): PendingSignalExport? {
        val current = pendingExport
        pendingExport = null
        return current?.takeIf { it.visit == chatVisit }
    }

    suspend fun refreshStatusAndData(isBackgroundPoll: Boolean = false) {
        if (_uiState.value.linkingBusy) return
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
                    val identityChanged = (previous.aci ?: previous.number) != (next.aci ?: next.number) ||
                        previous.deviceId != next.deviceId || previous.credentialRevision != next.credentialRevision
                    if ((!next.isLinked || identityChanged) && !clearAccount()) return
                }
                _uiState.update { current ->
                    val stillDismissed = current.linkDismissed && res.value.holdsLinkSession()
                    val status = if (stillDismissed) res.value.withoutLinkSession() else res.value
                    val shouldClearLink = status.isLinked ||
                        status.state == SignalConnectionState.ERROR ||
                        !status.error.isNullOrBlank() ||
                        status.authStage == "LinkSecondaryNaming" ||
                        (!status.isLinking && status.provisioningUri.isNullOrBlank())
                    val nextLink = if (shouldClearLink) null else current.activeLink
                    val linksOnly = current.linkedDeviceOnly || status.backend == "android-loopback"
                    val nextChoice = inferOnboardingChoice(status, current.onboardingChoice)
                    val nextError = when {
                        status.error != null -> status.error
                        status.state == SignalConnectionState.ERROR -> current.errorBanner ?: "Signal linking failed. Try again."
                        isBackgroundPoll && status.isLinked && !current.unreachable -> current.errorBanner
                        else -> null
                    }
                    val retained = if (status.isLinked && !current.isLinked) emptyState else current
                    retained.copy(
                        status = status,
                        checkingIdentity = !foreground && status.isLinked,
                        activeLink = nextLink,
                        linkedDeviceOnly = linksOnly,
                        onboardingChoice = nextChoice.supportedChoice(linksOnly),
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
                    if (verified != accountRevision) return
                    refreshProposal()
                    if (verified != accountRevision || !foreground) return
                    val active = _uiState.value
                    val openChat = active.activeChatId ?: return
                    val visit = chatVisit
                    presence.renew()
                    if (visit != chatVisit || !foreground) return
                    val newest = active.messages.lastOrNull()?.timestamp ?: 0L
                    val row = active.chats.firstOrNull { it.id == openChat }
                    val behind = row == null || active.loadedHistoryChatId != openChat ||
                        (row.lastMessageAt ?: 0L) > newest || (row.accepted && row.unreadCount > 0)
                    if (!isBackgroundPoll || (!active.loadingMessages && behind)) {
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
                        listCurrent = false,
                        errorBanner = res.message,
                    )
                }
            }
            is SignalApiResult.Error -> {
                _uiState.update {
                    it.copy(
                        loadingStatus = false,
                        listCurrent = false,
                        errorBanner = res.message,
                    )
                }
            }
        }
    }

    // ---- Onboarding inputs & actions ----

    private fun SignalOnboardingChoice.supportedChoice(linksOnly: Boolean) =
        if (linksOnly && (this == SignalOnboardingChoice.REGISTER || this == SignalOnboardingChoice.MIGRATE)) {
            SignalOnboardingChoice.HUB
        } else this

    fun selectOnboardingChoice(choice: SignalOnboardingChoice) {
        val current = _uiState.value
        if (current.isLinked || current.linkingBusy || current.status?.configured == false) return
        _uiState.update {
            it.copy(onboardingChoice = choice.supportedChoice(it.linkedDeviceOnly), errorBanner = null, statusMessage = null)
        }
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
        if (_uiState.value.status?.parsedStage == SignalAuthStage.REGISTER_VERIFY) {
            return runOnboardingStatusOp { api.resendCode(transport) }
        }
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

    suspend fun confirmTransferSas(
        matched: Boolean,
        displayed: String? = _uiState.value.status?.transferSasCode,
        ticket: Long? = _uiState.value.status?.transferTicket,
    ): Boolean {
        val current = _uiState.value.status
        if (current?.parsedStage != SignalAuthStage.MIGRATE_DEVICE_TRANSFER) return false
        if (matched && (displayed.isNullOrBlank() || displayed != current.transferSasCode || ticket != current.transferTicket)) {
            reportError("Check the current transfer code before continuing.")
            return false
        }
        return runOnboardingStatusOp {
            if (matched) {
                val request = onboardingRequest
                val fresh = (api.getStatus() as? SignalApiResult.Ok)?.value
                if (request != onboardingRequest || !foreground ||
                    fresh?.parsedStage != SignalAuthStage.MIGRATE_DEVICE_TRANSFER ||
                    fresh.transferSasCode != displayed || fresh.transferTicket != ticket
                ) {
                    return@runOnboardingStatusOp SignalApiResult.Error("Refresh and check the transfer code again.")
                }
            }
            api.migrateConfirmSas(matched)
        }
    }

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

    private suspend fun runOnboardingStatusOp(
        requiresPrimary: Boolean = true,
        op: suspend () -> SignalApiResult<SignalStatus>,
    ): Boolean {
        if (_uiState.value.status?.configured == false) return false
        if (requiresPrimary && _uiState.value.linkedDeviceOnly) {
            reportError("Use Link existing account to connect this phone to Signal.")
            return false
        }
        if (_uiState.value.linkingBusy || _uiState.value.isLinked || !foreground) return false
        val request = ++onboardingRequest
        statusRequest++
        _uiState.update { it.copy(linkingBusy = true, loadingStatus = false, errorBanner = null, statusMessage = null) }
        val res = op()
        if (request != onboardingRequest) return false
        if (requiresPrimary && res is SignalApiResult.Error && res.code == "BRIDGE_UNSUPPORTED") {
            _uiState.value = emptyState.copy(
                status = _uiState.value.status?.withoutLinkSession() ?: SignalStatus(
                    SignalConnectionState.DISCONNECTED, connected = false, linking = false,
                ),
                errorBanner = "This setup method is unavailable. Use Link existing account instead.",
                linkedDeviceOnly = true,
            )
            return false
        }
        return when (res) {
            is SignalApiResult.Ok -> {
                val next = res.value
                _uiState.update { current ->
                    val retained = if (next.isLinked) emptyState else current
                    retained.copy(
                        status = next,
                        activeLink = if (next.isLinked) null else current.activeLink,
                        registerCaptchaInput = "",
                        registerCodeInput = "",
                        registerPinInput = "",
                        migratePinInput = "",
                        migratePassphraseInput = "",
                        migrateBackupPayloadInput = "",
                        checkingIdentity = !foreground && next.isLinked,
                        linkedDeviceOnly = current.linkedDeviceOnly,
                        onboardingChoice = inferOnboardingChoice(next, current.onboardingChoice)
                            .supportedChoice(current.linkedDeviceOnly),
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
        if (_uiState.value.linkingBusy || _uiState.value.isLinked || !foreground) return false
        if (_uiState.value.status?.configured == false) {
            _uiState.update { it.copy(errorBanner = "Signal is not set up on this phone.") }
            return false
        }
        val request = ++onboardingRequest
        statusRequest++
        _uiState.update {
            it.copy(
                loadingStatus = false,
                onboardingChoice = SignalOnboardingChoice.LINK,
                linkingBusy = true,
                linkDismissed = false,
                errorBanner = null,
                statusMessage = null,
            )
        }
        val deviceName = _uiState.value.deviceNameInput.trim().ifEmpty { SignalApiClient.DEFAULT_DEVICE_NAME }
        val res = api.startQrLink(deviceName)
        if (request != onboardingRequest) return false
        return when (res) {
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
        return runOnboardingStatusOp(requiresPrimary = false) { api.confirmLink(deviceName) }
    }

    suspend fun pollLinkStatus(): Boolean {
        refreshStatusAndData()
        return _uiState.value.isLinked
    }

    suspend fun cancelOnboarding() {
        val state = _uiState.value
        if (state.isLinked || state.linkingBusy) return
        val pending = state.status?.isLinking == true || state.activeLink != null
        cancelDeviceLinking()
        if (pending) runOnboardingStatusOp(requiresPrimary = false) { api.cancelOnboarding() }
    }

    fun cancelDeviceLinking() {
        if (_uiState.value.isLinked) return
        onboardingRequest++
        statusRequest++
        _uiState.update { current ->
            val resetStatus = current.status?.takeIf { !it.isLinked }?.withoutLinkSession()
            emptyState.copy(
                linkedDeviceOnly = current.linkedDeviceOnly,
                status = resetStatus ?: current.status,
                activeLink = null,
                linkDismissed = resetStatus != null,
                linkingBusy = false,
                errorBanner = null,
                statusMessage = null,
            )
        }
    }

    suspend fun confirmDeviceLinking(): Boolean = confirmDeviceLink() && _uiState.value.isLinked

    fun setUnlinkConfirmOpen(open: Boolean) {
        _uiState.update { it.copy(unlinkConfirmOpen = open) }
    }

    suspend fun unlinkDevice(): Boolean {
        if (!isActiveAccount()) return false
        settingsRequest++
        statusRequest++
        _uiState.update { it.copy(unlinkConfirmOpen = false, settingsOpen = false, linkingBusy = true, loadingStatus = false) }
        return when (val res = api.signOut()) {
            is SignalApiResult.Ok -> {
                if (!clearAccount()) return true
                _uiState.update {
                    it.copy(
                        status = res.value ?: SignalStatus(
                            state = SignalConnectionState.DISCONNECTED,
                            connected = false,
                            linking = false,
                        ),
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
        _uiState.update { it.copy(filter = filter, filterVisit = Any(), listCurrent = false) }
        return refreshChats()
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { state ->
            state.copy(
                searchQuery = query,
                searchEdit = SignalSearchEdit(),
                loadingChats = false,
                searchResults = emptyList(),
            )
        }
    }

    suspend fun runSearch(edit: SignalSearchEdit? = uiState.value.searchEdit): Boolean {
        val state = _uiState.value
        if (!isActiveAccount() || edit == null || edit !== state.searchEdit || !edit.claim()) return false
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

    // spec/app/signal/index.md, "Marking through the displayed message leaves later arrivals unread"
    suspend fun markListedRead(shown: SignalUiState): Boolean {
        if (_uiState.value !== shown || !isActiveAccount() || !shown.canMarkListed) return false
        val listed = shown.listedChats.filter { it.accepted && it.unreadCount > 0 }
        val visit = chatVisit
        val batch = Any()
        fun current(): Boolean = isActiveAccount() && visit == chatVisit && _uiState.value.run {
            markingListed === batch && activeChatId == null && overlay == null && !reviewingAction &&
                searchEdit === shown.searchEdit && filterVisit === shown.filterVisit &&
                listCurrent && chats === shown.chats && !loadingChats && !loadingStatus && !unreachable && !notOffered
        }
        _uiState.update { it.copy(markingListed = batch, overlay = null, errorBanner = null, statusMessage = null) }
        try {
            val confirmed = mutableMapOf<String, Int>()
            withTimeoutOrNull(10_000L) {
                for (chat in listed) {
                    if (!current()) break
                    val id = chat.listedMessageId ?: continue
                    when (val response = api.markRead(chat.id, id, listed = chat)) {
                        is SignalApiResult.Ok -> confirmed[chat.id] = response.value
                        is SignalApiResult.Error -> if (response.httpStatus in setOf(401, 403, 429)) break
                        else -> break
                    }
                }
            }
            if (!current()) {
                _uiState.update { state ->
                    if (state.markingListed === batch && visit == chatVisit && state.activeChatId == null &&
                        state.searchEdit === shown.searchEdit && state.filterVisit === shown.filterVisit &&
                        state.errorBanner == null && state.chats !== shown.chats
                    ) state.copy(errorBanner = SIGNAL_LISTED_FAILED) else state
                }
                return false
            }
            val complete = confirmed.size == listed.size
            listRequest++
            _uiState.update { state ->
                val rows = state.chats.map { row -> confirmed[row.id]?.let { row.copy(unreadCount = it) } ?: row }
                state.copy(
                    chats = if (state.filter.unreadOnly) rows.filter { it.unreadCount > 0 } else rows,
                    chatsById = state.chatsById + rows.associateBy { it.id },
                    statusMessage = if (complete) SIGNAL_LISTED_DONE else null,
                    errorBanner = if (complete) null else SIGNAL_LISTED_FAILED,
                )
            }
            return complete
        } finally {
            _uiState.update { if (it.markingListed === batch) it.copy(markingListed = null) else it }
        }
    }

    suspend fun syncFromPhone(): Boolean {
        val start = _uiState.value
        if (!isActiveAccount() || !start.canRequestSync || start.activeChatId != null || start.notOffered ||
            start.unreachable || start.unlinkConfirmOpen || start.settingsOpen || start.overlay != null
        ) return false
        val account = accountRevision
        val request = ++syncRequest
        val visit = chatVisit
        fun current() = request == syncRequest && account == accountRevision && visit == chatVisit && isActiveAccount()
        _uiState.update { it.copy(syncingFromPhone = true, statusMessage = null) }
        try {
            val result = api.requestSync()
            if (!current()) return false
            val nativeSync = emptyState.linkedDeviceOnly || start.status?.backend == "android-loopback"
            if (nativeSync && result is SignalApiResult.Error &&
                result.httpStatus == 429 && result.code == "RATE_LIMITED"
            ) {
                _uiState.update { it.copy(syncingFromPhone = false, syncCoolingDown = true, statusMessage = RECENT_SYNC) }
                delay(3_000L)
                return false
            }
            if (result is SignalApiResult.Unreachable) {
                _uiState.update { it.copy(unreachable = true, errorBanner = result.message) }
                return false
            }
            refreshStatusAndData()
            if (!current()) return false
            val refreshed = _uiState.value
            if (refreshed.errorBanner != null || refreshed.notOffered || refreshed.unreachable ||
                refreshed.loadingStatus || refreshed.loadingChats
            ) return false
            if (result is SignalApiResult.Error) {
                _uiState.update { it.copy(errorBanner = result.message) }
                return false
            }
            val notice = if (result is SignalApiResult.Ok) {
                SYNC_REQUESTED
            } else {
                "Phone sync is unavailable. Refreshed chats on this device."
            }
            _uiState.update { it.copy(statusMessage = notice) }
            return true
        } finally {
            if (request == syncRequest && account == accountRevision) {
                _uiState.update { state ->
                    state.copy(
                        syncingFromPhone = false,
                        syncCoolingDown = false,
                        statusMessage = state.statusMessage.takeUnless { it == RECENT_SYNC },
                    )
                }
            }
        }
    }

    suspend fun refreshChats(isBackgroundPoll: Boolean = false): Boolean {
        val state = _uiState.value
        if (!state.isLinked) return false
        if (!isBackgroundPoll) {
            _uiState.update { it.copy(loadingChats = true) }
        }
        val request = ++listRequest
        val account = accountRevision
        val res = api.listChats(filter = state.filter)
        if (request != listRequest || account != accountRevision || state.filterVisit !== _uiState.value.filterVisit) return false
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
                        listCurrent = foreground,
                        chatsById = mergedById,
                        activeChatSnapshot = refreshedSnapshot,
                        requestCount = res.value.requestCount,
                        statusMessage = current.statusMessage.takeUnless { it == SYNC_REQUESTED && isBackgroundPoll && sorted.isNotEmpty() },
                        loadingChats = false,
                        unreachable = false,
                        errorBanner = if (isBackgroundPoll && !current.unreachable) current.errorBanner else null,
                    )
                }
            }
            is SignalApiResult.Error -> _uiState.update { it.copy(loadingChats = false, listCurrent = false, errorBanner = res.message) }
            is SignalApiResult.Unreachable -> _uiState.update { it.copy(loadingChats = false, listCurrent = false, unreachable = true, errorBanner = res.message) }
            SignalApiResult.NotOffered -> _uiState.update { it.copy(loadingChats = false, listCurrent = false, notOffered = true) }
        }
        return res is SignalApiResult.Ok
    }

    suspend fun createNewChat(recipient: String, title: String? = null): Boolean {
        val cleanRecipient = recipient.trim()
        if (cleanRecipient.isEmpty()) {
            _uiState.update { it.copy(errorBanner = "Enter a phone number or username.") }
            return false
        }
        val phone = dialablePhoneNumber(cleanRecipient)
        suspend fun known() = phone?.let { chatWithNumber(it) }?.let { SignalApiResult.Ok(it) }
        return createConversation {
            known() ?: when (val created = api.createChat(phone ?: cleanRecipient, title)) {
                is SignalApiResult.Ok -> known() ?: created
                else -> created
            }
        }
    }

    /** The agent lists chats past its 50 newest only once it has read them, which starting a chat makes it do. */
    private suspend fun chatWithNumber(phone: String): SignalChat? {
        val key = canonicalPhoneKey(phone)
        fun Collection<SignalChat>.known() = singleOrNull { it.number?.let(::canonicalPhoneKey) == key }
        _uiState.value.chatsById.values.known()?.let { return it }
        for (filter in listOf(SignalChatFilter.ALL, SignalChatFilter.REQUESTS, SignalChatFilter.ARCHIVED)) {
            var cursor = ""
            do {
                val page = (api.listChats(filter = filter, cursor = cursor) as? SignalApiResult.Ok)?.value ?: return null
                page.chats.known()?.let { return it }
                cursor = page.nextCursor
            } while (cursor.isNotEmpty())
        }
        return null
    }

    suspend fun createGroup(title: String, members: List<String>): Boolean {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) {
            _uiState.update { it.copy(errorBanner = "Enter a group name.") }
            return false
        }
        return createConversation { api.createGroup(cleanTitle, members) }
    }

    private fun isActiveAccount(): Boolean =
        foreground && _uiState.value.run { isLinked && !checkingIdentity && !linkingBusy }

    private fun <T : Any> SignalApiResult<T>.valueOrReport(): T? {
        when (this) {
            is SignalApiResult.Ok -> return value
            is SignalApiResult.Error -> reportError(message)
            is SignalApiResult.Unreachable -> _uiState.update { it.copy(unreachable = true, errorBanner = message) }
            SignalApiResult.NotOffered -> _uiState.update { it.copy(notOffered = true) }
        }
        return null
    }

    private suspend fun createConversation(op: suspend () -> SignalApiResult<SignalChat>): Boolean {
        if (!isActiveAccount() || creatingChat || _uiState.value.activeChatId != null) return false
        val visit = chatVisit
        val account = accountRevision
        creatingChat = true
        try {
            val result = op()
            if (visit != chatVisit || !isActiveAccount()) return false
            val created = result.valueOrReport() ?: return false
            _uiState.update { current ->
                current.copy(
                    chatsById = current.chatsById + (created.id to created),
                    chats = sortChats((current.chats.filterNot { it.id == created.id }) + created),
                    errorBanner = null,
                )
            }
            openChat(created.id, fallbackTitle = created.title)
            return accountRevision == account && _uiState.value.activeChatId == created.id
        } finally {
            if (accountRevision == account) creatingChat = false
        }
    }

    suspend fun togglePinChat(chat: SignalChat): Boolean =
        runChatMutation(chat.id, { it.copy(pinned = !chat.pinned) }) { api.pinChat(chat.id, !chat.pinned) }

    suspend fun toggleMuteChat(chat: SignalChat): Boolean =
        runChatMutation(chat.id, { it.copy(muted = !chat.muted) }) { api.muteChat(chat.id, !chat.muted) }

    suspend fun toggleArchiveChat(chat: SignalChat): Boolean =
        runChatMutation(chat.id, { it.copy(archived = !chat.archived) }) { api.archiveChat(chat.id, !chat.archived) }

    suspend fun respondToRequest(chatId: String, decision: String): Boolean {
        val ok = runChatMutation(
            chatId,
            { if (decision == "accept") it.copy(requestState = "Accepted", blocked = false) else it },
        ) { api.respondRequest(chatId, decision) }
        if (ok && (decision == "delete" || decision == "block") && _uiState.value.activeChatId == chatId) {
            closeChat()
        }
        return ok
    }

    suspend fun setDisappearingTimer(chatId: String, seconds: Int): Boolean =
        runChatMutation(chatId, { it.copy(disappearingSeconds = seconds.coerceAtLeast(0)) }) {
            api.setDisappearing(chatId, seconds)
        }

    suspend fun leaveGroup(groupId: String): Boolean {
        val ok = runChatMutation(groupId, { it.copy(isMember = false) }) { api.leaveGroup(groupId) }
        if (ok && _uiState.value.activeChatId == groupId) {
            closeChat()
        }
        return ok
    }

    private suspend fun runChatMutation(
        chatId: String,
        confirmed: (SignalChat) -> SignalChat,
        op: suspend () -> SignalApiResult<Unit>,
    ): Boolean {
        if (!isActiveAccount()) return false
        val visit = chatVisit
        val result = op()
        if (visit != chatVisit || !isActiveAccount() || result.valueOrReport() == null) return false
        _uiState.update { state ->
            fun change(row: SignalChat) = if (row.id == chatId) confirmed(row) else row
            state.copy(
                chats = state.chats.map(::change),
                chatsById = state.chatsById.mapValues { change(it.value) },
                activeChatSnapshot = state.activeChatSnapshot?.let(::change),
            )
        }
        refreshChats()
        return visit == chatVisit && isActiveAccount()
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
                title = signalTitle(chatId, fallbackTitle),
            )
        val visit = ++chatVisit
        pendingExport = null
        closeSafetyNumber()
        initialComposerRevision = composerRevision
        _uiState.update {
            it.copy(
                draftingReply = false,
                sendingMessage = false,
                mutatingMessageId = null,
                photoViewerOpen = false,
                activeChatId = chatId,
                chatVisit = Any(),
                overlay = null,
                activeChatSnapshot = existing,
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
        presence.select(chatId)
        if (chatVisit != visit) return
        loadHistory(chatId, markAsRead = true)
    }

    suspend fun closeChat() {
        chatVisit++
        pendingExport = null
        closeSafetyNumber()
        _uiState.update {
            it.copy(
                draftingReply = false,
                sendingMessage = false,
                mutatingMessageId = null,
                photoViewerOpen = false,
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
        if (state.activeChatId != message.chatId || message.isDeleted) return null
        return state.messages.singleOrNull {
            it.id == message.id && it.chatId == message.chatId && !it.isDeleted &&
                it.isOutbound == message.isOutbound && it.senderId == message.senderId
        }
    }

    fun setPhotoViewerOpen(open: Boolean) {
        _uiState.update { it.copy(photoViewerOpen = open) }
    }

    fun setOverlay(overlay: SignalOverlay?) {
        _uiState.update { it.copy(overlay = overlay) }
    }

    fun setActionTarget(message: SignalMessage?) {
        _uiState.update { it.copy(actionTarget = message?.let(::currentMessage)) }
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

    private inline fun updateChat(origin: SignalUiState, change: (SignalUiState) -> SignalUiState) {
        _uiState.update { current ->
            if (current.chatVisit === origin.chatVisit && current.activeChatId == origin.activeChatId &&
                current.status?.aci == origin.status?.aci) {
                change(current)
            } else current
        }
    }

    suspend fun sendMessage(userInitiatedTap: Boolean = true): Boolean {
        if (!userInitiatedTap) return false
        val state = _uiState.value
        if (!state.canSendMessage || !isActiveAccount()) return false
        if (state.editingMessage != null) {
            return saveEditedMessage()
        }
        val chatId = state.activeChatId ?: return false
        val text = state.composerText.trim()
        val attachments = state.pendingAttachments
        val replyTarget = state.replyingToMessage
        if (replyTarget != null && currentMessage(replyTarget)?.text != replyTarget.text) {
            reportError("Message changed. Review your reply again.")
            return false
        }
        val replyId = replyTarget?.numericId
        if (replyTarget != null && replyId == null) {
            updateChat(state) { it.copy(errorBanner = "Cannot reply to this message on the current Signal bridge.") }
            return false
        }
        updateChat(state) { it.copy(sendingMessage = true, errorBanner = null) }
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
                        openChat(
                            sent.chatId,
                            prefillDraft = _uiState.value.composerText.takeIf { revision != composerRevision },
                            fallbackTitle = state.activeChat?.title,
                        )
                        return true
                    }
                    historyRequest++
                    updateChat(state) { current ->
                        val merged = current.messages.withMessage(sent)
                        val updatedChats = current.chats.map { row ->
                            if (row.id == chatId) {
                                row.copy(lastMessage = sent.previewLabel, lastMessageAt = sent.timestamp, listedMessageId = null, unreadCount = 0)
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
                            loadingMessages = false,
                            chats = sortChats(updatedChats),
                            chatsById = if (updatedChatEntry != null) current.chatsById + (chatId to updatedChatEntry) else current.chatsById,
                            activeChatSnapshot = updatedChatEntry ?: current.activeChatSnapshot,
                            composerText = if (revision == composerRevision) "" else current.composerText,
                            replyingToMessage = current.replyingToMessage.takeUnless { it === state.replyingToMessage },
                            pendingAttachments = current.pendingAttachments.filterNot { pending -> attachments.any { it === pending } },
                            attachmentPayloads = nextPayloads,
                            sendingMessage = false,
                            errorBanner = null,
                        )
                    }
                    loadHistory(chatId, isBackgroundPoll = true, sent = sent)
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
            if (chatVisit == visit) updateChat(state) { it.copy(sendingMessage = false) }
            throw cancelled
        }
    }

    suspend fun saveEditedMessage(): Boolean {
        val state = _uiState.value
        val chatId = state.activeChatId ?: return false
        if (!state.canSendMessage || !isActiveAccount()) return false
        val target = state.editingMessage ?: return false
        if (currentMessage(target)?.text != target.text) {
            reportError("Message changed. Cancel this edit and review it again.")
            return false
        }
        val numericId = target.numericId ?: run {
            updateChat(state) { it.copy(errorBanner = "Cannot edit this message on the current Signal bridge.") }
            return false
        }
        val newText = state.composerText.trim()
        if (newText.isEmpty() || state.sendingMessage || state.mutatingMessageId != null) return false
        updateChat(state) { it.copy(sendingMessage = true, mutatingMessageId = target.id, errorBanner = null) }
        val visit = chatVisit
        val revision = ++composerRevision
        return try {
            val res = api.editMessage(chatId, numericId, newText)
            if (chatVisit != visit) return res is SignalApiResult.Ok
            when (res) {
                is SignalApiResult.Ok -> {
                    val serverMsg = res.value
                    updateChat(state) { current ->
                        current.copy(
                            messages = current.messages.map { msg ->
                                if (msg.id == target.id) {
                                    serverMsg ?: msg.copy(text = newText, edited = true, editCount = msg.editCount + 1)
                                } else {
                                    msg
                                }
                            },
                            editingMessage = when {
                                current.editingMessage !== target -> current.editingMessage
                                revision == composerRevision -> null
                                else -> serverMsg ?: target.copy(text = newText, edited = true, editCount = target.editCount + 1)
                            },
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
            if (chatVisit == visit) updateChat(state) { it.copy(sendingMessage = false, mutatingMessageId = null) }
            throw cancelled
        }
    }

    suspend fun reactToMessage(messageId: String, emoji: String): Boolean {
        val state = _uiState.value
        val chatId = state.activeChatId ?: return false
        if (state.messages.singleOrNull { it.id == messageId && it.chatId == chatId && !it.isDeleted } == null) {
            return false
        }
        val numericId = messageId.trim().toLongOrNull()?.takeIf { it > 0L } ?: run {
            updateChat(state) { it.copy(errorBanner = "Cannot react to this message on the current Signal bridge.") }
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
                    updateChat(state) { current ->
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
        if (currentMessage(target)?.text != target.text) {
            updateChat(state) { it.copy(pendingDeleteMessage = null, errorBanner = "Message changed. Review it again.") }
            return false
        }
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
        val visit = chatVisit
        return try {
            val res = api.deleteMessage(chatId, numericId, effectiveForEveryone)
            if (chatVisit != visit) return res is SignalApiResult.Ok
            when (res) {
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
            if (chatVisit == visit) updateChat(state) { it.copy(mutatingMessageId = null) }
            throw cancelled
        }
    }

    suspend fun generateAiDraftReply(): Boolean {
        val state = _uiState.value
        val chat = state.activeChat ?: return false
        if (!isActiveAccount() || !state.canRequestAiDraft) return false
        updateChat(state) { it.copy(draftingReply = true, errorBanner = null, statusMessage = null) }
        val visit = chatVisit
        val revision = composerRevision
        val res = try {
            api.requestReplyDraft(chat, state.messages)
        } catch (cancelled: CancellationException) {
            updateChat(state) { it.copy(draftingReply = false) }
            throw cancelled
        }
        if (visit != chatVisit) return false
        val current = _uiState.value
        if (current.chatVisit !== state.chatVisit || current.replyingToMessage != state.replyingToMessage ||
            current.editingMessage != state.editingMessage || revision != composerRevision || !isActiveAccount() || current.messages != state.messages ||
            current.reviewingAction || current.containsCredentials || current.activeChat?.canWrite != true
        ) {
            updateChat(state) { it.copy(draftingReply = false) }
            return false
        }
        return when (res) {
            is ReplyDraftResult.Drafted -> {
                composerRevision++
                updateChat(state) {
                    it.copy(
                        composerText = res.draft,
                        draftingReply = false,
                    )
                }
                true
            }
            ReplyDraftResult.Empty -> {
                updateChat(state) { it.copy(draftingReply = false, statusMessage = "No suggestion available.") }
                false
            }
            is ReplyDraftResult.Failed -> {
                updateChat(state) { it.copy(draftingReply = false, errorBanner = res.reason) }
                false
            }
        }
    }

    // ---- Safety Number, Settings, Devices & Policy ----

    suspend fun openSafetyNumber(chatId: String): Boolean =
        requestSafetyNumber(chatId, null)

    suspend fun verifySafetyNumber(
        chatId: String,
        displayed: SignalSafetyNumber? = _uiState.value.safetyNumberSheet,
    ): Boolean {
        if (displayed == null || displayed.state == "Verified" || displayed.chatId != chatId) return false
        return requestSafetyNumber(chatId, displayed)
    }

    private suspend fun requestSafetyNumber(chatId: String, expected: SignalSafetyNumber?): Boolean {
        val state = _uiState.value
        if (!isActiveAccount() || state.activeChatId != chatId || state.safetyBusy ||
            state.safetyNumberSheet !== expected
        ) return false
        val request = ++safetyRequest
        val visit = chatVisit
        fun current() = safetyRequest == request && chatVisit == visit && isActiveAccount() &&
            _uiState.value.safetyNumberSheet === expected
        _uiState.update { it.copy(safetyBusy = true, errorBanner = null) }
        try {
            val result = api.getSafetyNumber(chatId)
            if (!current()) return false
            val number = result.valueOrReport() ?: return false
            if (expected == null) {
                _uiState.update { it.copy(safetyNumberSheet = number) }
                return true
            }
            if (number != expected) {
                reportError("The safety number changed. Compare the new number before verifying.")
                return false
            }
            val receipt = api.verifySafetyNumber(chatId)
            if (!current()) return false
            val verified = receipt.valueOrReport() ?: return false
            if (verified.state != "Verified" || verified.digits != expected.digits ||
                verified.fingerprint != expected.fingerprint
            ) {
                reportError("Signal did not confirm the safety number you reviewed.")
                return false
            }
            _uiState.update { it.copy(safetyNumberSheet = verified) }
            refreshChats()
            return safetyRequest == request && chatVisit == visit
        } finally {
            if (request == safetyRequest) {
                _uiState.update {
                    it.copy(safetyBusy = false, safetyNumberSheet = it.safetyNumberSheet.takeUnless { sheet -> sheet === expected })
                }
            }
        }
    }

    fun closeSafetyNumber() {
        safetyRequest++
        _uiState.update { it.copy(safetyNumberSheet = null, safetyBusy = false) }
    }

    suspend fun setSettingsOpen(open: Boolean) {
        if (open && !isActiveAccount()) return
        val request = ++settingsRequest
        _uiState.update {
            it.copy(settingsOpen = open, settingsBusy = false, linkedDevices = emptyList(), policyReady = false)
        }
        if (!open) return
        loadDevices(request)
        if (!settingsCurrent(request)) return
        val policy = api.getPolicy()
        if (!settingsCurrent(request)) return
        val parsed = policy.valueOrReport() ?: return
        _uiState.update { it.copy(agentPolicy = parsed, policyReady = true) }
    }

    private fun settingsCurrent(request: Long): Boolean =
        request == settingsRequest && _uiState.value.settingsOpen && isActiveAccount()

    private suspend fun loadDevices(request: Long) {
        val result = api.listDevices()
        if (!settingsCurrent(request)) return
        val devices = result.valueOrReport() ?: return
        _uiState.update { state ->
            state.copy(linkedDevices = devices.map { device ->
                if (device.id == state.status?.deviceId) device.copy(isCurrent = true) else device
            })
        }
    }

    suspend fun unlinkCompanionDevice(deviceId: Int): Boolean {
        val state = _uiState.value
        val device = state.linkedDevices.singleOrNull { it.id == deviceId } ?: return false
        if (device.isPrimary || device.isCurrent || deviceId == state.status?.deviceId) return false
        return changeSettings { request ->
            val receipt = api.unlinkDevice(deviceId)
            if (!settingsCurrent(request) || receipt.valueOrReport() == null) return@changeSettings false
            loadDevices(request)
            settingsCurrent(request) && _uiState.value.linkedDevices.none { it.id == deviceId }
        }
    }

    suspend fun updatePolicy(policy: SignalAgentPolicy): Boolean = changeSettings { request ->
        if (!_uiState.value.policyReady) return@changeSettings false
        val result = api.updatePolicy(policy)
        if (!settingsCurrent(request)) return@changeSettings false
        val applied = result.valueOrReport() ?: return@changeSettings false
        _uiState.update { it.copy(agentPolicy = applied, errorBanner = null) }
        true
    }

    private suspend fun changeSettings(action: suspend (Long) -> Boolean): Boolean {
        val request = settingsRequest
        if (!settingsCurrent(request) || _uiState.value.settingsBusy) return false
        _uiState.update { it.copy(settingsBusy = true) }
        return try {
            action(request)
        } finally {
            if (request == settingsRequest) _uiState.update { it.copy(settingsBusy = false) }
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
        _uiState.update { it.copy(inChatSearchQuery = query, inChatSearchEdit = SignalSearchEdit(), inChatSearchResults = emptyList()) }
    }

    suspend fun runInChatSearch(edit: SignalSearchEdit? = uiState.value.inChatSearchEdit): Boolean {
        val state = _uiState.value
        val chatId = state.activeChatId ?: return false
        if (!isActiveAccount() || !state.inChatSearchOpen || edit == null || state.inChatSearchEdit !== edit || !edit.claim()) return false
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
                is SignalApiResult.Ok -> current.copy(inChatSearchResults = response.value.filter { it.chatId == chatId })
                is SignalApiResult.Error -> current.copy(errorBanner = response.message)
                is SignalApiResult.Unreachable -> current.copy(unreachable = true, errorBanner = response.message)
                SignalApiResult.NotOffered -> current.copy(notOffered = true)
            }
        }
        return response is SignalApiResult.Ok && uiState.value.inChatSearchEdit === edit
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

    suspend fun editProposal(expected: SignalSendProposal?): Boolean {
        val state = _uiState.value
        val proposal = state.pendingProposal ?: return false
        if (!isActiveAccount() || proposal !== expected || !proposal.canEditDraft || state.proposalBusy) return false
        if (!canReplaceConversation(allowUntouchedPrefill = false, editingProposal = true)) {
            reportError("Finish your current draft before editing this suggestion.")
            return false
        }
        val chat = state.chatsById[proposal.chatId] ?: return false
        if (!chat.canWrite) return false
        if (state.activeChatId != chat.id) {
            val expectedVisit = chatVisit + 1
            openChat(chat.id, fallbackTitle = chat.title)
            if (chatVisit != expectedVisit) return false
        }
        val latest = _uiState.value
        if (!isActiveAccount() || latest.pendingProposal !== expected || latest.activeChatId != chat.id ||
            !canReplaceConversation(allowUntouchedPrefill = false, editingProposal = true)
        ) return false
        updateComposer(proposal.text)
        return true
    }

    suspend fun decideProposal(expected: SignalSendProposal?, approve: Boolean): Boolean {
        val state = _uiState.value
        val proposal = state.pendingProposal ?: return false
        if (!isActiveAccount() || state.proposalBusy || proposal !== expected) return false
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

    internal fun canReplaceConversation(allowUntouchedPrefill: Boolean, editingProposal: Boolean = false): Boolean {
        val state = _uiState.value
        if (editingProposal) {
            if (state.unlinkConfirmOpen || state.pendingDeleteMessage != null || state.settingsOpen ||
                state.safetyNumberSheet != null || state.proposalBusy
            ) return false
        } else if (state.reviewingAction) return false
        return state.overlay == null && !state.photoViewerOpen && state.actionTarget == null &&
            !state.sendingMessage && !state.draftingReply &&
            state.mutatingMessageId == null && state.editingMessage == null && state.replyingToMessage == null &&
            state.pendingAttachments.isEmpty() && (state.composerText.isBlank() ||
                (allowUntouchedPrefill && composerRevision == initialComposerRevision))
    }

    suspend fun handleDeepLink(parsed: ParsedSignalIntent) {
        val state = _uiState.value
        if (!state.isLinked) return
        val needle = parsed.chatQuery?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val phone = needle.takeIf { input -> input.all { it.isDigit() || it in "+- ()." } }
            ?.let(::canonicalPhoneKey)?.takeIf { it.count(Char::isDigit) >= 7 }
        val candidates = state.chatsById.values.ifEmpty { state.chats }
        val byId = candidates.filter { it.id == needle || it.aci?.equals(needle, ignoreCase = true) == true }
        val matched = when {
            byId.isNotEmpty() -> byId.singleOrNull()
            phone != null -> candidates.singleOrNull { it.number?.let(::canonicalPhoneKey) == phone }
            else -> candidates.singleOrNull { it.title.equals(needle, ignoreCase = true) }
        }
        if (matched == null) {
            reportError("Could not identify a unique Signal conversation. Choose the contact in Signal.")
            return
        }
        if (!canReplaceConversation(allowUntouchedPrefill = false)) {
            reportError("Finish or discard your current Signal draft before opening this link.")
            return
        }
        openChat(matched.id, prefillDraft = parsed.draftText, fallbackTitle = matched.title)
    }

    fun dismissBanner() {
        _uiState.update { it.copy(errorBanner = null, statusMessage = null) }
    }

    private fun List<SignalMessage>.withMessage(message: SignalMessage): List<SignalMessage> =
        (filterNot { it.id == message.id } + message)
            .sortedWith(compareBy<SignalMessage> { it.timestamp }.thenBy { it.id })

    private suspend fun loadHistory(
        chatId: String,
        markAsRead: Boolean = false,
        isBackgroundPoll: Boolean = false,
        sent: SignalMessage? = null,
    ) {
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
                val page = res.value.messages
                val messages = if (sent == null || page.any { it.id == sent.id }) page else page.withMessage(sent)
                val shown = _uiState.value.messages.mapTo(HashSet()) { it.id }
                val arrived = messages.any { !it.isOutbound && it.id !in shown }
                _uiState.update { current ->
                    current.copy(
                        messages = messages,
                        actionTarget = current.actionTarget?.takeIf { it in messages && !it.isDeleted },
                        loadingMessages = false,
                        loadedHistoryChatId = chatId,
                        errorBanner = if (isBackgroundPoll && !current.unreachable) current.errorBanner else null,
                    )
                }
                val active = _uiState.value.activeChat
                if (presence.isResumed && active?.accepted == true && (markAsRead || arrived || active.unreadCount > 0)) {
                    val newest = messages.lastOrNull() ?: return
                    val newestReadTarget = newest.numericId ?: newest.timestamp.takeIf { it > 0L }
                    if (newestReadTarget != null) {
                        when (val readRes = api.markRead(chatId, newestReadTarget, timestamp = newest.timestamp)) {
                            is SignalApiResult.Ok -> {
                                if (!presence.isResumed || chatVisit != visit || request != historyRequest) return
                                val nextUnread = readRes.value
                                _uiState.update { state ->
                                    val updatedChat = state.chatsById[chatId]?.copy(unreadCount = nextUnread)
                                    state.copy(
                                        chats = state.chats.map { row ->
                                            if (row.id == chatId) row.copy(unreadCount = nextUnread) else row
                                        },
                                        chatsById = if (updatedChat != null) state.chatsById + (chatId to updatedChat) else state.chatsById,
                                        activeChatSnapshot = state.activeChatSnapshot?.let { row ->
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
            is SignalApiResult.Error -> _uiState.update { it.copy(loadingMessages = false, loadedHistoryChatId = null, errorBanner = res.message) }
            is SignalApiResult.Unreachable -> _uiState.update {
                it.copy(loadingMessages = false, loadedHistoryChatId = null, unreachable = true, errorBanner = res.message)
            }
            SignalApiResult.NotOffered -> _uiState.update { it.copy(loadingMessages = false, loadedHistoryChatId = null, notOffered = true) }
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
                    // The linked phone supplied inbox order for rows without local message history.
                    .thenBy { if ((it.lastMessageAt ?: 0L) == 0L) "" else it.title.lowercase(Locale.ROOT) },
            )

        fun isSensitiveThread(chatId: String, messages: List<SignalMessage>): Boolean =
            chatId == "user:777000" || messages.any { it.containsCredentials }
    }
}

object SignalContextBuilder {
    fun fromState(state: SignalUiState): ForegroundContextSnapshot {
        if (state.checkingIdentity || (state.reviewingAction && state.safetyNumberSheet == null)) {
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
        val conversation = state.activeChatId != null
        return ForegroundContextSnapshot(
            view = "signal",
            route = if (conversation) "/signal/chat" else "/signal",
            screen = if (conversation) "conversation" else "chats",
            summary = if (conversation) "Signal conversation" else "Signal chats",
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
        val toList = firstLower == null || firstLower in setOf("list", "inbox", "chats")
        val current = store.uiState.value
        if (!chatId.isNullOrBlank() && chatId == current.activeChatId && draft == null &&
            current.isLinked && !current.checkingIdentity
        ) {
            verified.reply(true, """{"view":"signal","chat":"${BinderJsonCodec.escape(chatId)}"}""", null)
            return true
        }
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
            val listed = store.uiState.value.chats.singleOrNull { it.id == chatId }
            if (listed == null) {
                if (draft != null) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                    return false
                }
                store.closeChat()
                store.updateSearchQuery("")
                verified.reply(true, """{"view":"signal"}""", null)
                return true
            }
            val expectedVisit = store.chatVisit + 1
            store.openChat(chatId, prefillDraft = draft, fallbackTitle = listed.title)
            if (expectedVisit != store.chatVisit || store.uiState.value.activeChatId != chatId) {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                return false
            }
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
            store.updateSearchQuery("")
        }
        verified.reply(true, """{"view":"signal"}""", null)
        return true
    }
}

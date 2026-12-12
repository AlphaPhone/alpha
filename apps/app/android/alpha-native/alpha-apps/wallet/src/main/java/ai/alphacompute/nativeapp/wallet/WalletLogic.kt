package ai.alphacompute.nativeapp.wallet

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class WalletSheet {
    NONE,
    RECEIVE,
    SEND,
    REVIEW_TRANSFER,
    ADD_PASS,
    PASS_DETAIL,
}

data class SendDraftState(
    val selectedHoldingKey: String = "",
    val recipient: String = "",
    val amount: String = "",
    val error: String? = null,
    val isSubmitting: Boolean = false,
)

data class WalletUiState(
    val activeTab: WalletSectionTab = WalletSectionTab.CRYPTO,
    val isLoading: Boolean = false,
    val custody: WalletCustody = WalletCustody.UNLINKED,
    val canHold: Boolean = false,
    val accounts: List<WalletAccount> = emptyList(),
    val holdings: List<WalletHolding> = emptyList(),
    val unreadFamilies: List<WalletFamily> = emptyList(),
    val pendingRequests: List<WalletPendingRequest> = emptyList(),
    val pendingAgentApprovals: List<AgentApprovalItem> = emptyList(),
    val operations: List<WalletOperation> = emptyList(),
    val activeSheet: WalletSheet = WalletSheet.NONE,
    val selectedReceiveFamily: WalletFamily = WalletFamily.EVM,
    val copiedAddress: String? = null,
    val sendDraft: SendDraftState = SendDraftState(),
    val activeReview: WalletReviewTerms? = null,
    val isReviewLoading: Boolean = false,
    val isDeciding: Boolean = false,
    val isMutatingCustody: Boolean = false,
    val biometricAvailable: Boolean = false,
    val noticeMessage: String? = null,
    val errorMessage: String? = null,
    val passes: List<WalletPassRecord> = emptyList(),
    val selectedPassId: String? = null,
    val addPassMode: AddPassMode = AddPassMode.MANUAL,
    val passBrightnessBoosted: Boolean = false,
    val copiedPassCode: String? = null,
    val isImportingPass: Boolean = false,
    val isOpeningBankLink: Boolean = false,
    val passNoticeMessage: String? = null,
    val passErrorMessage: String? = null,
) {
    val selectedPass: WalletPassRecord?
        get() = selectedPassId?.let { id -> passes.firstOrNull { it.id == id } }
    val canSend: Boolean
        get() = custody == WalletCustody.READY && accounts.any { it.canSend } && holdings.isNotEmpty()

    val canReceive: Boolean
        get() = (custody == WalletCustody.READY || custody == WalletCustody.UNAVAILABLE) && accounts.isNotEmpty()

    val totalPendingApprovalsCount: Int
        get() = pendingRequests.size + pendingAgentApprovals.size

    val sendableHoldings: List<WalletHolding>
        get() = holdings.filter { holding ->
            accounts.any { acc -> acc.family == holding.family && acc.canSend }
        }

    val primaryHeroBalanceText: String
        get() {
            if (holdings.isEmpty()) {
                val primarySymbol = accounts.firstOrNull()?.nativeSymbol ?: "ETH"
                return "0 $primarySymbol"
            }
            val first = holdings.first()
            return "${first.formattedAmount} ${first.symbol}"
        }

    val secondaryHeroSummary: String
        get() {
            val parts = mutableListOf<String>()
            if (holdings.size > 1) {
                parts += holdings.drop(1).take(2).joinToString(" | ") { "${it.formattedAmount} ${it.symbol}" }
            }
            if (accounts.isNotEmpty()) {
                val netCount = accounts.size
                parts += if (netCount == 1) accounts.first().network else "$netCount networks active"
            }
            return parts.joinToString(" | ")
        }
}

internal sealed interface PendingWalletAgentOpen {
    val verified: VerifiedAgentOpen

    data class Receive(
        override val verified: VerifiedAgentOpen,
        val family: WalletFamily?,
    ) : PendingWalletAgentOpen

    data class Send(
        override val verified: VerifiedAgentOpen,
        val recipient: String?,
        val amount: String?,
    ) : PendingWalletAgentOpen
}

class WalletStore(
    private val apiClient: WalletApiClient,
    private val biometricAuthenticator: WalletBiometricAuthenticator,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val passRepository: WalletPassRepository = InMemoryWalletPassRepository(),
) {
    private val _uiState = MutableStateFlow(
        WalletUiState(biometricAvailable = biometricAuthenticator.isDeviceBiometricAvailable()),
    )
    val uiState: StateFlow<WalletUiState> = _uiState.asStateFlow()
    private var refreshGeneration: Long = 0L
    private val passMutex = Mutex()
    private var passesLoaded = false
    private var hasCompletedLiveRefresh = false
    private var pendingAgentOpen: PendingWalletAgentOpen? = null

    suspend fun refresh() {
        val generation = ++refreshGeneration
        val bioAvailable = biometricAuthenticator.isDeviceBiometricAvailable()
        if (!apiClient.isAgentLinked) {
            hasCompletedLiveRefresh = false
            _uiState.update {
                it.copy(
                    isLoading = false,
                    custody = WalletCustody.UNLINKED,
                    biometricAvailable = bioAvailable,
                    errorMessage = null,
                )
            }
            return
        }

        _uiState.update { it.copy(isLoading = true, biometricAvailable = bioAvailable, errorMessage = null) }

        try {
            when (val statusResult = apiClient.getStatus()) {
                is WalletApiResult.Unavailable -> {
                    if (generation != refreshGeneration) return
                    val stillLinked = apiClient.isAgentLinked
                    if (!stillLinked) {
                        hasCompletedLiveRefresh = false
                    }
                    _uiState.update { state ->
                        val nextCustody = if (!stillLinked) WalletCustody.UNLINKED else state.custody
                        val suppressUninitializedError =
                            nextCustody == WalletCustody.UNLINKED || nextCustody == WalletCustody.NONE
                        state.copy(
                            isLoading = false,
                            custody = nextCustody,
                            errorMessage = if (suppressUninitializedError) null else statusResult.message,
                        )
                    }
                    if (stillLinked) {
                        drainPendingAgentOpen()
                    }
                    return
                }
                is WalletApiResult.Refused -> {
                    if (generation != refreshGeneration) return
                    hasCompletedLiveRefresh = true
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = statusResult.message,
                        )
                    }
                    drainPendingAgentOpen()
                    return
                }
                is WalletApiResult.Ok -> {
                    if (generation != refreshGeneration) return
                    val status = statusResult.data
                    val defaultReceive = status.accounts.firstOrNull()?.family ?: WalletFamily.EVM
                    _uiState.update { state ->
                        state.copy(
                            custody = status.custody,
                            canHold = status.canHold,
                            accounts = status.accounts,
                            errorMessage = null,
                            selectedReceiveFamily = if (status.accounts.any { it.family == state.selectedReceiveFamily }) {
                                state.selectedReceiveFamily
                            } else {
                                defaultReceive
                            },
                        )
                    }

                    if (status.custody == WalletCustody.READY || status.custody == WalletCustody.UNAVAILABLE) {
                        loadWalletDetails(generation)
                    } else {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                holdings = emptyList(),
                                unreadFamilies = emptyList(),
                                pendingRequests = emptyList(),
                                pendingAgentApprovals = emptyList(),
                                operations = emptyList(),
                                errorMessage = null,
                            )
                        }
                    }
                    if (generation == refreshGeneration) {
                        hasCompletedLiveRefresh = true
                        drainPendingAgentOpen()
                    }
                }
            }
        } catch (e: CancellationException) {
            if (generation == refreshGeneration) {
                _uiState.update { it.copy(isLoading = false) }
            }
            throw e
        }
    }

    private suspend fun loadWalletDetails(expectedGeneration: Long? = null) {
        val holdingsRes = apiClient.getHoldings()
        val requestsRes = apiClient.getPendingRequests()
        val activityRes = apiClient.getActivity()
        val approvalsRes = apiClient.getPendingAgentApprovals()
        if (expectedGeneration != null && expectedGeneration != refreshGeneration) return

        _uiState.update { state ->
            var nextError: String? = null
            val nextHoldings = when (holdingsRes) {
                is WalletApiResult.Ok -> holdingsRes.data.holdings
                is WalletApiResult.Unavailable -> {
                    nextError = holdingsRes.message
                    state.holdings
                }
                is WalletApiResult.Refused -> {
                    nextError = holdingsRes.message
                    state.holdings
                }
            }
            val nextUnread = if (holdingsRes is WalletApiResult.Ok) holdingsRes.data.unreadFamilies else state.unreadFamilies
            val nextRequests = if (requestsRes is WalletApiResult.Ok) requestsRes.data else state.pendingRequests
            val nextOps = if (activityRes is WalletApiResult.Ok) activityRes.data else state.operations
            val nextApprovals = if (approvalsRes is WalletApiResult.Ok) approvalsRes.data else state.pendingAgentApprovals

            state.copy(
                isLoading = false,
                holdings = nextHoldings,
                unreadFamilies = nextUnread,
                pendingRequests = nextRequests,
                operations = nextOps,
                pendingAgentApprovals = nextApprovals,
                errorMessage = nextError,
            )
        }
    }

    suspend fun createWallet() {
        _uiState.update { it.copy(isMutatingCustody = true, errorMessage = null, noticeMessage = null) }
        try {
            when (val res = apiClient.createWallet()) {
                is WalletApiResult.Ok -> {
                    _uiState.update {
                        it.copy(
                            isMutatingCustody = false,
                            custody = res.data.custody,
                            canHold = res.data.canHold,
                            accounts = res.data.accounts,
                            noticeMessage = "Alpha Wallet created and sealed on device.",
                        )
                    }
                    if (res.data.custody == WalletCustody.READY) {
                        loadWalletDetails()
                    }
                }
                is WalletApiResult.Refused -> {
                    _uiState.update { it.copy(isMutatingCustody = false, errorMessage = res.message) }
                }
                is WalletApiResult.Unavailable -> {
                    _uiState.update { it.copy(isMutatingCustody = false, errorMessage = res.message) }
                }
            }
        } catch (e: CancellationException) {
            _uiState.update { it.copy(isMutatingCustody = false) }
            throw e
        }
    }

    suspend fun switchWallet(on: Boolean) {
        _uiState.update { it.copy(isMutatingCustody = true, errorMessage = null, noticeMessage = null) }
        try {
            when (val res = apiClient.switchWallet(on)) {
                is WalletApiResult.Ok -> {
                    _uiState.update {
                        it.copy(
                            isMutatingCustody = false,
                            custody = res.data.custody,
                            canHold = res.data.canHold,
                            accounts = res.data.accounts,
                            activeSheet = if (!on) WalletSheet.NONE else it.activeSheet,
                            activeReview = if (!on) null else it.activeReview,
                            noticeMessage = if (on) "Wallet turned on." else "Wallet paused.",
                        )
                    }
                    if (res.data.custody == WalletCustody.READY) {
                        loadWalletDetails()
                    }
                }
                is WalletApiResult.Refused -> {
                    _uiState.update { it.copy(isMutatingCustody = false, errorMessage = res.message) }
                }
                is WalletApiResult.Unavailable -> {
                    _uiState.update { it.copy(isMutatingCustody = false, errorMessage = res.message) }
                }
            }
        } catch (e: CancellationException) {
            _uiState.update { it.copy(isMutatingCustody = false) }
            throw e
        }
    }

    fun openReceiveSheet(family: WalletFamily? = null) {
        if (!_uiState.value.canReceive) return
        _uiState.update { state ->
            val targetFamily = family
                ?.takeIf { f -> state.accounts.any { it.family == f } }
                ?: state.accounts.firstOrNull()?.family
                ?: WalletFamily.EVM
            state.copy(
                activeSheet = WalletSheet.RECEIVE,
                selectedReceiveFamily = targetFamily,
                copiedAddress = null,
            )
        }
    }

    fun selectReceiveFamily(family: WalletFamily) {
        _uiState.update { it.copy(selectedReceiveFamily = family, copiedAddress = null) }
    }

    fun markAddressCopied(address: String) {
        _uiState.update { it.copy(copiedAddress = address, noticeMessage = "Address copied to clipboard.") }
    }

    fun openSendSheet() {
        val sendable = _uiState.value.sendableHoldings
        if (!_uiState.value.canSend || sendable.isEmpty()) return
        val defaultKey = holdingKey(sendable.first())
        _uiState.update {
            it.copy(
                activeSheet = WalletSheet.SEND,
                sendDraft = SendDraftState(selectedHoldingKey = defaultKey),
                activeReview = null,
                errorMessage = null,
            )
        }
    }

    fun selectSendHolding(holding: WalletHolding) {
        _uiState.update { state ->
            state.copy(sendDraft = state.sendDraft.copy(selectedHoldingKey = holdingKey(holding), error = null))
        }
    }

    fun updateSendRecipient(recipient: String) {
        _uiState.update { state ->
            state.copy(sendDraft = state.sendDraft.copy(recipient = recipient, error = null))
        }
    }

    fun updateSendAmount(amount: String) {
        _uiState.update { state ->
            state.copy(sendDraft = state.sendDraft.copy(amount = amount, error = null))
        }
    }

    fun fillMaxSendAmount() {
        val state = _uiState.value
        val selected = resolveSelectedSendHolding(state) ?: return
        _uiState.update {
            it.copy(sendDraft = it.sendDraft.copy(amount = selected.formattedAmount, error = null))
        }
    }

    suspend fun submitSendForReview(): Boolean {
        val state = _uiState.value
        val holding = resolveSelectedSendHolding(state) ?: return false
        val recipient = state.sendDraft.recipient.trim()
        val amount = state.sendDraft.amount.trim()

        if (!WalletUnits.isValidRecipient(holding.family, recipient)) {
            _uiState.update {
                it.copy(sendDraft = it.sendDraft.copy(error = "Enter a valid ${holding.family.displayName} recipient address."))
            }
            return false
        }
        if (WalletUnits.parseHumanAmountToAtomic(amount, holding.decimals) == null) {
            _uiState.update {
                it.copy(sendDraft = it.sendDraft.copy(error = "Enter a positive ${holding.symbol} amount."))
            }
            return false
        }

        _uiState.update { it.copy(sendDraft = it.sendDraft.copy(isSubmitting = true, error = null)) }
        when (val askResult = apiClient.submitSendRequest(holding.family, holding.asset, recipient, amount)) {
            is WalletApiResult.Ok -> {
                _uiState.update { it.copy(sendDraft = SendDraftState()) }
                return openTransferReview(askResult.data.id)
            }
            is WalletApiResult.Refused -> {
                _uiState.update {
                    it.copy(sendDraft = it.sendDraft.copy(isSubmitting = false, error = askResult.message))
                }
                return false
            }
            is WalletApiResult.Unavailable -> {
                _uiState.update {
                    it.copy(sendDraft = it.sendDraft.copy(isSubmitting = false, error = askResult.message))
                }
                return false
            }
        }
    }

    suspend fun openTransferReview(requestId: Long): Boolean {
        _uiState.update {
            it.copy(
                activeSheet = WalletSheet.REVIEW_TRANSFER,
                isReviewLoading = true,
                activeReview = null,
                errorMessage = null,
            )
        }
        return when (val res = apiClient.openReview(requestId)) {
            is WalletApiResult.Ok -> {
                _uiState.update {
                    it.copy(
                        isReviewLoading = false,
                        activeReview = res.data,
                    )
                }
                true
            }
            is WalletApiResult.Refused -> {
                _uiState.update {
                    it.copy(
                        isReviewLoading = false,
                        activeSheet = WalletSheet.NONE,
                        errorMessage = res.message,
                    )
                }
                false
            }
            is WalletApiResult.Unavailable -> {
                _uiState.update {
                    it.copy(
                        isReviewLoading = false,
                        activeSheet = WalletSheet.NONE,
                        errorMessage = res.message,
                    )
                }
                false
            }
        }
    }

    suspend fun approveActiveReview(): Boolean {
        val terms = _uiState.value.activeReview ?: return false
        if (nowMs() > terms.expiresAtMs) {
            _uiState.update {
                it.copy(
                    errorMessage = "Review expired. Reopen review to get fresh terms before approving.",
                )
            }
            return false
        }

        val gateOutcome = biometricAuthenticator.authenticate(
            title = "Approve Wallet Transfer",
            subtitle = "Send ${terms.formattedAmount} ${terms.symbol} to ${WalletUnits.abbreviateAddress(terms.recipient)}",
        )
        if (gateOutcome == BiometricGateOutcome.CANCELLED) {
            _uiState.update { it.copy(noticeMessage = "Approval cancelled.") }
            return false
        }
        if (gateOutcome == BiometricGateOutcome.FAILED) {
            _uiState.update { it.copy(errorMessage = "Biometric verification failed. Transfer not sent.") }
            return false
        }

        if (nowMs() > terms.expiresAtMs) {
            _uiState.update { it.copy(errorMessage = "Review expired during verification. Reopen review.") }
            return false
        }

        _uiState.update { it.copy(isDeciding = true, errorMessage = null) }
        val result = apiClient.decideTransfer(
            requestId = terms.requestId,
            approve = true,
            intentId = terms.intentId,
            commitment = terms.commitment,
        )
        return when (result) {
            is WalletApiResult.Ok -> {
                val statusMsg = if (result.data.equals("unresolved", ignoreCase = true)) {
                    "Transfer signed; broadcast pending confirmation."
                } else {
                    "Transfer submitted (${terms.formattedAmount} ${terms.symbol})."
                }
                _uiState.update {
                    it.copy(
                        isDeciding = false,
                        activeReview = null,
                        activeSheet = WalletSheet.NONE,
                        noticeMessage = statusMsg,
                    )
                }
                refresh()
                true
            }
            is WalletApiResult.Refused -> {
                _uiState.update { it.copy(isDeciding = false, errorMessage = result.message) }
                false
            }
            is WalletApiResult.Unavailable -> {
                _uiState.update { it.copy(isDeciding = false, errorMessage = result.message) }
                false
            }
        }
    }

    suspend fun declineTransferRequest(requestId: Long): Boolean {
        _uiState.update { it.copy(isDeciding = true, errorMessage = null) }
        val result = apiClient.decideTransfer(requestId = requestId, approve = false)
        return when (result) {
            is WalletApiResult.Ok -> {
                _uiState.update {
                    it.copy(
                        isDeciding = false,
                        activeReview = if (it.activeReview?.requestId == requestId) null else it.activeReview,
                        activeSheet = if (it.activeReview?.requestId == requestId) WalletSheet.NONE else it.activeSheet,
                        noticeMessage = "Transfer request declined.",
                    )
                }
                refresh()
                true
            }
            is WalletApiResult.Refused -> {
                _uiState.update { it.copy(isDeciding = false, errorMessage = result.message) }
                false
            }
            is WalletApiResult.Unavailable -> {
                _uiState.update { it.copy(isDeciding = false, errorMessage = result.message) }
                false
            }
        }
    }

    suspend fun resolveAgentApproval(item: AgentApprovalItem, approve: Boolean): Boolean {
        if (approve) {
            val gateOutcome = biometricAuthenticator.authenticate(
                title = "Approve Agent Request",
                subtitle = item.summary,
            )
            if (gateOutcome == BiometricGateOutcome.CANCELLED) {
                _uiState.update { it.copy(noticeMessage = "Approval cancelled.") }
                return false
            }
            if (gateOutcome == BiometricGateOutcome.FAILED) {
                _uiState.update { it.copy(errorMessage = "Biometric verification failed.") }
                return false
            }
        }

        _uiState.update { it.copy(isDeciding = true, errorMessage = null) }
        return when (val res = apiClient.resolveAgentApproval(item.id, item.revision, approve)) {
            is WalletApiResult.Ok -> {
                _uiState.update {
                    it.copy(
                        isDeciding = false,
                        noticeMessage = if (approve) "Approved agent request." else "Declined agent request.",
                    )
                }
                refresh()
                true
            }
            is WalletApiResult.Refused -> {
                _uiState.update { it.copy(isDeciding = false, errorMessage = res.message) }
                false
            }
            is WalletApiResult.Unavailable -> {
                _uiState.update { it.copy(isDeciding = false, errorMessage = res.message) }
                false
            }
        }
    }

    fun closeSheet() {
        _uiState.update {
            it.copy(
                activeSheet = WalletSheet.NONE,
                activeReview = null,
                isReviewLoading = false,
                copiedAddress = null,
                selectedPassId = null,
                passBrightnessBoosted = false,
                copiedPassCode = null,
            )
        }
    }

    internal fun cancelPendingAgentOpen(errorCode: String = AlphaAgentOpenContract.FAIL_NOT_READY) {
        val pending = pendingAgentOpen ?: return
        pendingAgentOpen = null
        pending.verified.reply(false, null, errorCode)
    }

    internal fun requestAgentOpenReceive(
        verified: VerifiedAgentOpen,
        family: WalletFamily?,
    ): Boolean {
        return enqueueOrApplyAgentOpen(PendingWalletAgentOpen.Receive(verified, family))
    }

    internal fun requestAgentOpenSend(
        verified: VerifiedAgentOpen,
        recipient: String?,
        amount: String?,
    ): Boolean {
        return enqueueOrApplyAgentOpen(PendingWalletAgentOpen.Send(verified, recipient, amount))
    }

    private fun enqueueOrApplyAgentOpen(pending: PendingWalletAgentOpen): Boolean {
        cancelPendingAgentOpen()
        val state = _uiState.value
        val readyToEvaluate = hasCompletedLiveRefresh &&
            !state.isLoading &&
            state.custody != WalletCustody.UNLINKED
        if (readyToEvaluate) {
            return applyPendingAgentOpen(pending)
        }
        pendingAgentOpen = pending
        return true
    }

    private fun drainPendingAgentOpen() {
        val pending = pendingAgentOpen ?: return
        pendingAgentOpen = null
        applyPendingAgentOpen(pending)
    }

    private fun applyPendingAgentOpen(pending: PendingWalletAgentOpen): Boolean {
        return when (pending) {
            is PendingWalletAgentOpen.Receive -> {
                if (_uiState.value.canReceive) {
                    selectTab(WalletSectionTab.CRYPTO)
                    openReceiveSheet(pending.family)
                    pending.verified.reply(true, """{"view":"wallet","sheet":"receive"}""", null)
                    true
                } else {
                    pending.verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                    false
                }
            }
            is PendingWalletAgentOpen.Send -> {
                if (_uiState.value.canSend) {
                    selectTab(WalletSectionTab.CRYPTO)
                    openSendSheet()
                    pending.recipient?.let(::updateSendRecipient)
                    pending.amount?.let(::updateSendAmount)
                    pending.verified.reply(true, """{"view":"wallet","sheet":"send"}""", null)
                    true
                } else {
                    pending.verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                    false
                }
            }
        }
    }

    fun dismissNotice() {
        _uiState.update { it.copy(noticeMessage = null, errorMessage = null) }
    }

    fun selectTab(tab: WalletSectionTab) {
        _uiState.update { state ->
            if (state.activeTab == tab) return@update state
            if (tab == WalletSectionTab.CRYPTO) {
                val closePassSheet = state.activeSheet == WalletSheet.ADD_PASS || state.activeSheet == WalletSheet.PASS_DETAIL
                state.copy(
                    activeTab = tab,
                    activeSheet = if (closePassSheet) WalletSheet.NONE else state.activeSheet,
                    selectedPassId = null,
                    passBrightnessBoosted = false,
                    copiedPassCode = null,
                )
            } else {
                state.copy(activeTab = tab)
            }
        }
    }

    suspend fun loadPasses() {
        passMutex.withLock { ensurePassesLoaded() }
    }

    private suspend fun <T> withLoadedPasses(block: suspend () -> T): T = passMutex.withLock {
        ensurePassesLoaded()
        block()
    }

    private suspend fun ensurePassesLoaded() {
        if (passesLoaded) return
        val loaded = try {
            passRepository.load()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (loaded == null ||
            loaded.size > WalletPassSecurity.MAX_PASSES ||
            loaded.any { WalletPassSecurity.containsPaymentCardData(it) } ||
            loaded.distinctBy { it.id }.size != loaded.size
        ) {
            _uiState.update { it.copy(passErrorMessage = PASS_STORE_UNREADABLE_MESSAGE, passNoticeMessage = null) }
            return
        }
        passesLoaded = true
        _uiState.update { it.copy(passes = loaded) }
    }

    fun openAddPassSheet(mode: AddPassMode = AddPassMode.MANUAL) {
        _uiState.update {
            it.copy(
                activeTab = WalletSectionTab.PASSES,
                activeSheet = WalletSheet.ADD_PASS,
                addPassMode = mode,
                selectedPassId = null,
                passBrightnessBoosted = false,
                passErrorMessage = null,
            )
        }
    }

    fun selectAddPassMode(mode: AddPassMode) {
        _uiState.update { it.copy(addPassMode = mode, passErrorMessage = null) }
    }

    fun selectPass(id: String) {
        _uiState.update { state ->
            if (state.activeTab != WalletSectionTab.PASSES || state.selectedPassId == id) {
                return@update state
            }
            val pass = state.passes.firstOrNull { it.id == id } ?: return@update state
            state.copy(
                activeSheet = WalletSheet.PASS_DETAIL,
                selectedPassId = pass.id,
                passBrightnessBoosted = pass.hasBarcode,
                copiedPassCode = null,
                passErrorMessage = null,
            )
        }
    }

    fun togglePassBrightness() {
        if (_uiState.value.selectedPassId == null) return
        _uiState.update { it.copy(passBrightnessBoosted = !it.passBrightnessBoosted) }
    }

    fun markPassCodeCopied(code: String) {
        _uiState.update { it.copy(copiedPassCode = code, passNoticeMessage = "Code copied to clipboard.") }
    }

    fun dismissPassNotice() {
        _uiState.update { it.copy(passNoticeMessage = null, passErrorMessage = null) }
    }

    fun beginBankLinkOpen(): Boolean {
        var began = false
        _uiState.update {
            began = !it.isOpeningBankLink
            if (began) it.copy(isOpeningBankLink = true, passNoticeMessage = null, passErrorMessage = null) else it
        }
        return began
    }

    fun reportBankLinkResult(opened: Boolean) {
        _uiState.update {
            if (!it.isOpeningBankLink) {
                it
            } else if (opened) {
                it.copy(isOpeningBankLink = false, passNoticeMessage = "Opened bank portal in browser.", passErrorMessage = null)
            } else {
                it.copy(isOpeningBankLink = false, passErrorMessage = "Could not open that bank quick-link.", passNoticeMessage = null)
            }
        }
    }

    fun setImportingPass(importing: Boolean) {
        _uiState.update { it.copy(isImportingPass = importing) }
    }

    fun reportPassImportError(message: String) {
        _uiState.update {
            it.copy(
                isImportingPass = false,
                passErrorMessage = message,
                passNoticeMessage = null,
            )
        }
    }

    suspend fun addManualPass(draft: ManualPassDraft): PassSaveResult {
        val cleanTitle = draft.title.trim().take(WalletPassSecurity.MAX_TITLE_LENGTH)
        if (cleanTitle.isEmpty()) {
            val msg = "Enter a pass title."
            _uiState.update { it.copy(passErrorMessage = msg, passNoticeMessage = null) }
            return PassSaveResult.Rejected(msg)
        }
        val cleanOrg = draft.organization.trim().take(WalletPassSecurity.MAX_ORG_LENGTH)
        val cleanSubtitle = draft.subtitle.trim().take(WalletPassSecurity.MAX_SUBTITLE_LENGTH)
        val cleanBarcode = if (draft.barcodeFormat == PassBarcodeFormat.NONE) {
            ""
        } else {
            draft.barcodeValue.trim().take(WalletPassSecurity.MAX_BARCODE_LENGTH)
        }
        val cleanNotes = draft.notes.trim().take(WalletPassSecurity.MAX_NOTES_LENGTH)
        val extraFields = if (draft.detailValue.trim().isNotEmpty()) {
            listOf(
                PassField(
                    key = "detail",
                    label = draft.detailLabel.trim().ifEmpty { "Details" },
                    value = draft.detailValue.trim(),
                ),
            )
        } else {
            emptyList()
        }
        val effectiveFormat = if (cleanBarcode.isEmpty()) PassBarcodeFormat.NONE else draft.barcodeFormat
        val effectiveKind = if (draft.kind == PassKind.BANK_LINK) PassKind.MEMBERSHIP_CARD else draft.kind
        val record = WalletPassRecord(
            id = "pass-${UUID.randomUUID()}",
            kind = effectiveKind,
            title = cleanTitle,
            organization = cleanOrg,
            subtitle = cleanSubtitle,
            barcodeFormat = effectiveFormat,
            barcodeValue = cleanBarcode,
            primaryFields = extraFields,
            notes = cleanNotes,
            addedAtMs = nowMs(),
        )
        if (WalletPassSecurity.containsPaymentCardData(record)) {
            _uiState.update {
                it.copy(passErrorMessage = WalletPassSecurity.PAN_REJECTED_MESSAGE, passNoticeMessage = null)
            }
            return PassSaveResult.Rejected(WalletPassSecurity.PAN_REJECTED_MESSAGE, isPanRejection = true)
        }
        return persistNewPass(record, notice = "Pass saved to this device.")
    }

    suspend fun addBankLink(name: String, rawUrl: String, accentColor: String = ""): PassSaveResult {
        val validation = WalletPassSecurity.validateBankLinkUrl(rawUrl)
        if (validation is BankUrlValidation.Invalid) {
            _uiState.update { it.copy(passErrorMessage = validation.reason, passNoticeMessage = null) }
            return PassSaveResult.Rejected(validation.reason)
        }
        val valid = validation as BankUrlValidation.Valid
        val cleanName = name.trim().take(WalletPassSecurity.MAX_TITLE_LENGTH).ifEmpty { valid.host }
        val record = WalletPassRecord(
            id = "bank-${UUID.randomUUID()}",
            kind = PassKind.BANK_LINK,
            title = cleanName,
            organization = cleanName,
            subtitle = valid.host,
            barcodeFormat = PassBarcodeFormat.NONE,
            barcodeValue = "",
            bankUrl = valid.url,
            backgroundColor = WalletPassSecurity.sanitizeColor(accentColor),
            addedAtMs = nowMs(),
        )
        if (WalletPassSecurity.containsPaymentCardData(record)) {
            _uiState.update {
                it.copy(passErrorMessage = WalletPassSecurity.PAN_REJECTED_MESSAGE, passNoticeMessage = null)
            }
            return PassSaveResult.Rejected(WalletPassSecurity.PAN_REJECTED_MESSAGE, isPanRejection = true)
        }
        return persistNewPass(record, notice = "Bank quick-link saved.")
    }

    suspend fun importPkpass(bytes: ByteArray): PassSaveResult {
        _uiState.update { it.copy(isImportingPass = true, passErrorMessage = null) }
        return try {
            when (val parsed = WalletPkpassParser.parse(bytes, id = "pkpass-${UUID.randomUUID()}", addedAtMs = nowMs())) {
                is PkpassParseResult.Ok -> {
                    persistNewPass(parsed.record, notice = "Imported .pkpass into Wallet.")
                }
                is PkpassParseResult.PanRejected -> {
                    _uiState.update {
                        it.copy(
                            passErrorMessage = parsed.message,
                            passNoticeMessage = null,
                        )
                    }
                    PassSaveResult.Rejected(parsed.message, isPanRejection = true)
                }
                is PkpassParseResult.Invalid -> {
                    _uiState.update {
                        it.copy(
                            passErrorMessage = parsed.message,
                            passNoticeMessage = null,
                        )
                    }
                    PassSaveResult.Rejected(parsed.message)
                }
            }
        } finally {
            _uiState.update { it.copy(isImportingPass = false) }
        }
    }

    suspend fun togglePinPass(id: String) = withLoadedPasses {
        val current = _uiState.value.passes
        val target = current.firstOrNull { it.id == id } ?: return@withLoadedPasses
        if (target.archived) return@withLoadedPasses
        val updated = current.map { pass ->
            if (pass.id == id) pass.copy(pinned = !pass.pinned) else pass
        }
        val err = savePassesSafely(updated)
        if (err != null) {
            _uiState.update { it.copy(passErrorMessage = err, passNoticeMessage = null) }
            return@withLoadedPasses
        }
        _uiState.update { it.copy(passes = updated, passErrorMessage = null) }
    }

    suspend fun toggleArchivePass(id: String) = withLoadedPasses {
        val current = _uiState.value.passes
        if (current.none { it.id == id }) return@withLoadedPasses
        val updated = current.map { pass ->
            if (pass.id == id) {
                val nextArchived = !pass.archived
                pass.copy(archived = nextArchived, pinned = if (nextArchived) false else pass.pinned)
            } else {
                pass
            }
        }
        val err = savePassesSafely(updated)
        if (err != null) {
            _uiState.update { it.copy(passErrorMessage = err, passNoticeMessage = null) }
            return@withLoadedPasses
        }
        _uiState.update { it.copy(passes = updated, passErrorMessage = null) }
    }

    suspend fun deletePass(id: String) = withLoadedPasses {
        val current = _uiState.value.passes
        if (current.none { it.id == id }) return@withLoadedPasses
        val remaining = current.filterNot { it.id == id }
        val err = savePassesSafely(remaining)
        if (err != null) {
            _uiState.update { it.copy(passErrorMessage = err, passNoticeMessage = null) }
            return@withLoadedPasses
        }
        val closingSelected = _uiState.value.selectedPassId == id
        _uiState.update { state ->
            state.copy(
                passes = remaining,
                selectedPassId = if (closingSelected) null else state.selectedPassId,
                activeSheet = if (closingSelected && state.activeSheet == WalletSheet.PASS_DETAIL) {
                    WalletSheet.NONE
                } else {
                    state.activeSheet
                },
                passBrightnessBoosted = if (closingSelected) false else state.passBrightnessBoosted,
                copiedPassCode = if (closingSelected) null else state.copiedPassCode,
                passNoticeMessage = "Pass removed from this device.",
                passErrorMessage = null,
            )
        }
    }

    private suspend fun persistNewPass(record: WalletPassRecord, notice: String): PassSaveResult = withLoadedPasses {
        val current = _uiState.value.passes
        if (current.size >= WalletPassSecurity.MAX_PASSES) {
            val msg = "Pass limit reached (${WalletPassSecurity.MAX_PASSES}). Delete an old pass first."
            _uiState.update { it.copy(passErrorMessage = msg, passNoticeMessage = null) }
            return@withLoadedPasses PassSaveResult.Rejected(msg)
        }
        val updated = current + record
        val err = savePassesSafely(updated)
        if (err != null) {
            _uiState.update { it.copy(passErrorMessage = err, passNoticeMessage = null) }
            return@withLoadedPasses PassSaveResult.Rejected(err)
        }
        _uiState.update {
            it.copy(
                activeTab = WalletSectionTab.PASSES,
                passes = updated,
                activeSheet = WalletSheet.NONE,
                selectedPassId = null,
                passBrightnessBoosted = false,
                passNoticeMessage = notice,
                passErrorMessage = null,
            )
        }
        PassSaveResult.Saved(record)
    }

    private suspend fun savePassesSafely(passes: List<WalletPassRecord>): String? {
        if (!passesLoaded) return PASS_STORE_UNREADABLE_MESSAGE
        return try {
            passRepository.save(passes)
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: PassStoreLimitException) {
            e.message ?: "Saved passes exceed the 2 MB device storage limit."
        } catch (_: Exception) {
            "Could not persist passes on device."
        }
    }

    companion object {
        const val PASS_STORE_UNREADABLE_MESSAGE =
            "Saved passes could not be read, so changes are not saved to keep them safe."

        fun holdingKey(holding: WalletHolding): String = "${holding.family.wireName}:${holding.asset}"

        fun resolveSelectedSendHolding(state: WalletUiState): WalletHolding? {
            val sendable = state.sendableHoldings
            if (sendable.isEmpty()) return null
            return sendable.firstOrNull { holdingKey(it) == state.sendDraft.selectedHoldingKey }
                ?: sendable.first()
        }
    }
}

object WalletContextBuilder {
    fun fromState(state: WalletUiState): ForegroundContextSnapshot {
        val sensitive = state.activeSheet != WalletSheet.NONE || state.activeReview != null
        val screen = when (state.activeSheet) {
            WalletSheet.RECEIVE -> "receive"
            WalletSheet.SEND -> "send"
            WalletSheet.REVIEW_TRANSFER -> "review-transfer"
            WalletSheet.ADD_PASS -> "add-pass"
            WalletSheet.PASS_DETAIL -> "pass-detail"
            WalletSheet.NONE -> if (state.activeTab == WalletSectionTab.PASSES) {
                "passes"
            } else {
                when (state.custody) {
                    WalletCustody.UNLINKED -> "unlinked"
                    WalletCustody.NONE -> "setup"
                    WalletCustody.OFF -> "paused"
                    WalletCustody.UNAVAILABLE -> "unavailable"
                    WalletCustody.READY -> "overview"
                }
            }
        }
        val summary = when {
            sensitive -> "Wallet action in progress"
            state.activeTab == WalletSectionTab.PASSES -> "${state.passes.size} saved passes"
            state.custody == WalletCustody.READY -> "${state.holdings.size} holdings | ${state.totalPendingApprovalsCount} pending approvals"
            state.custody == WalletCustody.NONE -> "Wallet setup required"
            state.custody == WalletCustody.OFF -> "Wallet paused"
            else -> "Wallet"
        }
        return ForegroundContextSnapshot(
            view = "wallet",
            route = "/wallet/$screen",
            screen = screen,
            summary = summary,
            sensitive = sensitive,
            metadata = mapOf(
                "custody" to state.custody.name.lowercase(Locale.ROOT),
                "pendingApprovals" to state.totalPendingApprovalsCount.toString(),
                "holdingCount" to state.holdings.size.toString(),
                "passCount" to state.passes.size.toString(),
            ),
        )
    }
}

object WalletAgentOpenHandler {
    fun apply(store: WalletStore, verified: VerifiedAgentOpen): Boolean {
        val target = verified.parseTarget()
        if (target == null || !AlphaAgentOpenRouter.hostMatchesView(target.host, "wallet")) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        val segment = target.firstSegment()?.lowercase(Locale.ROOT)
        when (segment) {
            null, "overview", "activity", "approvals" -> {
                store.cancelPendingAgentOpen()
                store.selectTab(WalletSectionTab.CRYPTO)
                store.closeSheet()
                verified.reply(true, """{"view":"wallet"}""", null)
                return true
            }
            "passes", "cards" -> {
                store.cancelPendingAgentOpen()
                store.closeSheet()
                store.selectTab(WalletSectionTab.PASSES)
                verified.reply(true, """{"view":"wallet","tab":"passes"}""", null)
                return true
            }
            "receive" -> {
                val family = WalletFamily.fromWire(target.queryOrPayload("family", "chain"))
                return store.requestAgentOpenReceive(verified, family)
            }
            "send" -> {
                return store.requestAgentOpenSend(
                    verified = verified,
                    recipient = target.queryOrPayload("recipient", "to"),
                    amount = target.queryOrPayload("amount"),
                )
            }
            else -> {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                return false
            }
        }
    }
}

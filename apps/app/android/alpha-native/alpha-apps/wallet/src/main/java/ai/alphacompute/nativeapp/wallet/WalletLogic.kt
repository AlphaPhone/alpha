package ai.alphacompute.nativeapp.wallet

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class WalletSheet {
    NONE,
    RECEIVE,
    SEND,
    REVIEW_TRANSFER,
}

data class SendDraftState(
    val selectedHoldingKey: String = "",
    val recipient: String = "",
    val amount: String = "",
    val error: String? = null,
    val isSubmitting: Boolean = false,
)

data class WalletUiState(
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
) {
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

class WalletStore(
    private val apiClient: WalletApiClient,
    private val biometricAuthenticator: WalletBiometricAuthenticator,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private val _uiState = MutableStateFlow(
        WalletUiState(biometricAvailable = biometricAuthenticator.isDeviceBiometricAvailable()),
    )
    val uiState: StateFlow<WalletUiState> = _uiState.asStateFlow()
    private var refreshGeneration: Long = 0L

    suspend fun refresh() {
        val generation = ++refreshGeneration
        val bioAvailable = biometricAuthenticator.isDeviceBiometricAvailable()
        if (!apiClient.isAgentLinked) {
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
                    _uiState.update { state ->
                        val nextCustody = if (!apiClient.isAgentLinked) WalletCustody.UNLINKED else state.custody
                        val suppressUninitializedError =
                            nextCustody == WalletCustody.UNLINKED || nextCustody == WalletCustody.NONE
                        state.copy(
                            isLoading = false,
                            custody = nextCustody,
                            errorMessage = if (suppressUninitializedError) null else statusResult.message,
                        )
                    }
                    return
                }
                is WalletApiResult.Refused -> {
                    if (generation != refreshGeneration) return
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = statusResult.message,
                        )
                    }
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
            )
        }
    }

    fun dismissNotice() {
        _uiState.update { it.copy(noticeMessage = null, errorMessage = null) }
    }

    companion object {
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
            WalletSheet.NONE -> when (state.custody) {
                WalletCustody.UNLINKED -> "unlinked"
                WalletCustody.NONE -> "setup"
                WalletCustody.OFF -> "paused"
                WalletCustody.UNAVAILABLE -> "unavailable"
                WalletCustody.READY -> "overview"
            }
        }
        val summary = when {
            sensitive -> "Wallet action in progress"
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
                store.closeSheet()
                verified.reply(true, """{"view":"wallet"}""", null)
                return true
            }
            "receive" -> {
                val family = WalletFamily.fromWire(target.queryOrPayload("family", "chain"))
                if (store.uiState.value.canReceive) {
                    store.openReceiveSheet(family)
                }
                verified.reply(true, """{"view":"wallet","sheet":"receive"}""", null)
                return true
            }
            "send" -> {
                if (store.uiState.value.canSend) {
                    store.openSendSheet()
                    target.queryOrPayload("recipient", "to")?.let(store::updateSendRecipient)
                    target.queryOrPayload("amount")?.let(store::updateSendAmount)
                }
                verified.reply(true, """{"view":"wallet","sheet":"send"}""", null)
                return true
            }
            else -> {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                return false
            }
        }
    }
}

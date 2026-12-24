package ai.alphacompute.nativeapp.wallet

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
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

enum class WalletCopy { READY, COPIED, FAILED }

data class WalletUiState(
    val activeTab: WalletSectionTab = WalletSectionTab.CRYPTO,
    val isLoading: Boolean = false,
    val custody: WalletCustody = WalletCustody.UNLINKED,
    val canHold: Boolean = false,
    val accounts: List<WalletAccount> = emptyList(),
    val holdings: List<WalletHolding> = emptyList(),
    val unreadFamilies: List<WalletFamily> = emptyList(),
    val pendingRequests: List<WalletPendingRequest> = emptyList(),
    val spentRequests: Set<Long> = emptySet(),
    val pendingAgentApprovals: List<AgentApprovalItem> = emptyList(),
    val operations: List<WalletOperation> = emptyList(),
    val operationsUnread: Boolean = false,
    val activeSheet: WalletSheet = WalletSheet.NONE,
    val selectedReceiveFamily: WalletFamily = WalletFamily.EVM,
    val copyStatus: WalletCopy = WalletCopy.READY,
    val sendDraft: SendDraftState = SendDraftState(),
    val activeReview: WalletReviewTerms? = null,
    val isReviewLoading: Boolean = false,
    val isDeciding: Boolean = false,
    val isMutatingCustody: Boolean = false,
    val biometricAvailable: Boolean = false,
    val unsureMessage: String? = null,
    val noticeMessage: String? = null,
    val errorMessage: String? = null,
    val passes: List<WalletPassRecord> = emptyList(),
    val selectedPassId: String? = null,
    val addPassMode: AddPassMode = AddPassMode.MANUAL,
    val passEditor: PassEditor = PassEditor(),
    val isSavingPass: Boolean = false,
    val passBrightnessBoosted: Boolean = false,
    val isImportingPass: Boolean = false,
    val isOpeningBankLink: Boolean = false,
    val passNoticeMessage: String? = null,
    val passErrorMessage: String? = null,
) {
    val receiveAccount: WalletAccount?
        get() = accounts.firstOrNull { it.family == selectedReceiveFamily } ?: accounts.firstOrNull()

    val selectedPass: WalletPassRecord?
        get() = selectedPassId?.let { id -> passes.firstOrNull { it.id == id } }

    val isCryptoBusy: Boolean
        get() = isLoading || isMutatingCustody || isDeciding

    val canSend: Boolean
        get() = custody == WalletCustody.READY && !isCryptoBusy && sendableHoldings.isNotEmpty()

    val canReceive: Boolean
        get() = !isCryptoBusy && (custody == WalletCustody.READY || custody == WalletCustody.UNAVAILABLE) &&
            accounts.isNotEmpty()

    val totalPendingApprovalsCount: Int
        get() = pendingRequests.size + pendingAgentApprovals.size

    val sendableHoldings: List<WalletHolding>
        get() = holdings.filter { holding ->
            holding.chainId.isNotBlank() && holding.family !in unreadFamilies && holding.asset.isNotBlank() &&
                holding.decimals in 0..36 && holding.atomicUnits.matches(Regex("[0-9]{1,78}")) &&
                holding.atomicUnits.any { it != '0' } && accounts.count { acc ->
                    acc.family == holding.family && acc.chainId == holding.chainId && acc.connected && acc.canSend
                } == 1
        }

    val balanceNotice: String?
        get() = when {
            holdings.isNotEmpty() -> null
            isLoading -> "Checking balance…"
            unreadFamilies.isNotEmpty() -> "Balance unavailable"
            else -> null
        }

    val operationsNotice: String?
        get() = when {
            operations.isNotEmpty() -> null
            isLoading -> "Checking past transfers…"
            operationsUnread -> "Past transfers unavailable"
            else -> "No past transfers"
        }

    val bannerMessage: String?
        get() = listOfNotNull(
            unsureMessage, errorMessage.takeUnless { custody == WalletCustody.UNLINKED } ?: noticeMessage,
        ).joinToString(" ").ifEmpty { null }

    val primaryHeroBalanceText: String
        get() {
            balanceNotice?.let { return it }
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
    private val passRepository: WalletPassRepository = InMemoryWalletPassRepository(),
    before: WalletUiState? = null,
) {
    private val _uiState = MutableStateFlow(
        WalletUiState(
            spentRequests = before?.spentRequests.orEmpty(),
            unsureMessage = before?.unsureMessage,
            biometricAvailable = biometricAuthenticator.isDeviceBiometricAvailable(),
        ),
    )
    val uiState: StateFlow<WalletUiState> = _uiState.asStateFlow()
    private val unanswered = mutableListOf<String>()
    private var refreshGeneration: Long = 0L
    private val passMutex = Mutex()
    private var passesLoaded = false
    private var sheetGeneration = 0L
    internal var passVisit = 0L
        private set

    // spec/app/wallet/transfer.md, "When Alpha opens again, the form and any review are closed, and an asking or a decision that was sent is unknown"
    internal fun detachCrypto() {
        refreshGeneration++
        sheetGeneration++
        val cutShort = unanswered.lastOrNull()
        unanswered.clear()
        _uiState.update { it.resetCrypto().copy(unsureMessage = cutShort ?: it.unsureMessage) }
    }

    private fun WalletUiState.resetCrypto() = WalletUiState(
        spentRequests = spentRequests,
        unsureMessage = unsureMessage,
        biometricAvailable = biometricAvailable,
        activeTab = activeTab,
        activeSheet = if (activeSheet == WalletSheet.ADD_PASS || activeSheet == WalletSheet.PASS_DETAIL) activeSheet else WalletSheet.NONE,
        passes = passes,
        selectedPassId = selectedPassId,
        addPassMode = addPassMode,
        passEditor = passEditor,
        isSavingPass = isSavingPass,
        passBrightnessBoosted = passBrightnessBoosted,
        copyStatus = if (activeSheet == WalletSheet.PASS_DETAIL) copyStatus else WalletCopy.READY,
        isImportingPass = isImportingPass,
        isOpeningBankLink = isOpeningBankLink,
        passNoticeMessage = passNoticeMessage,
        passErrorMessage = passErrorMessage,
    )

    suspend fun refresh() {
        val connected = apiClient.isAgentLinked
        val state = _uiState.value
        if (connected && (state.isMutatingCustody || state.isDeciding || state.sendDraft.isSubmitting || state.isReviewLoading)) return
        val generation = ++refreshGeneration
        val bioAvailable = biometricAuthenticator.isDeviceBiometricAvailable()
        if (!connected) {
            sheetGeneration++
            _uiState.update { it.resetCrypto().copy(biometricAvailable = bioAvailable) }
            return
        }

        _uiState.update { it.copy(isLoading = true, biometricAvailable = bioAvailable, errorMessage = null) }

        try {
            when (val statusResult = apiClient.getStatus()) {
                is WalletApiResult.Unavailable, is WalletApiResult.Refused -> {
                    if (generation != refreshGeneration) return
                    sheetGeneration++
                    val linked = apiClient.isAgentLinked
                    _uiState.update { state ->
                        val custody = if (linked) state.custody else WalletCustody.UNLINKED
                        val hasWallet = custody == WalletCustody.READY || custody == WalletCustody.UNAVAILABLE
                        val message = when (statusResult) {
                            is WalletApiResult.Refused -> statusResult.message
                            is WalletApiResult.Unavailable -> statusResult.message.takeUnless {
                                custody == WalletCustody.UNLINKED || custody == WalletCustody.NONE
                            }
                            else -> null
                        }
                        // Keep the current tab and passes. The old account, approvals and
                        // spendable balances no longer have a verified status.
                        state.resetCrypto().copy(
                            custody = custody,
                            unreadFamilies = if (hasWallet) WalletFamily.entries else emptyList(),
                            operationsUnread = hasWallet,
                            errorMessage = message,
                        )
                    }
                    return
                }
                is WalletApiResult.Ok -> {
                    if (generation != refreshGeneration) return
                    val status = statusResult.data
                    val defaultReceive = status.accounts.firstOrNull()?.family ?: WalletFamily.EVM
                    val before = _uiState.value
                    val replaced = before.custody != status.custody || before.accounts != status.accounts
                    if (replaced) sheetGeneration++
                    _uiState.update { state ->
                        val base = if (replaced) state.resetCrypto().copy(
                            isLoading = true, biometricAvailable = bioAvailable, noticeMessage = state.noticeMessage,
                        ) else state
                        base.copy(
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

        val failure = listOf(holdingsRes, requestsRes, activityRes, approvalsRes).firstNotNullOfOrNull { result ->
            when (result) {
                is WalletApiResult.Ok -> null
                is WalletApiResult.Unavailable -> result.message
                is WalletApiResult.Refused -> result.message
            }
        }
        val balances = (holdingsRes as? WalletApiResult.Ok)?.data
        val unread = balances?.unreadFamilies ?: WalletFamily.entries
        val closeReview = _uiState.value.activeSheet == WalletSheet.REVIEW_TRANSFER &&
            (balances == null || requestsRes !is WalletApiResult.Ok || _uiState.value.activeReview?.family in unread)
        if (closeReview) sheetGeneration++
        _uiState.update { state ->
            state.copy(
                isLoading = false,
                holdings = balances?.holdings.orEmpty().filterNot { it.family in unread },
                unreadFamilies = unread,
                pendingRequests = (requestsRes as? WalletApiResult.Ok)?.data.orEmpty().sortedByDescending { it.isAgentAsked },
                operations = (activityRes as? WalletApiResult.Ok)?.data.orEmpty(),
                operationsUnread = activityRes !is WalletApiResult.Ok,
                pendingAgentApprovals = (approvalsRes as? WalletApiResult.Ok)?.data.orEmpty(),
                activeReview = if (closeReview) null else state.activeReview,
                activeSheet = if (closeReview) WalletSheet.NONE else state.activeSheet,
                isReviewLoading = !closeReview && state.isReviewLoading,
                errorMessage = failure,
            )
        }
    }

    // spec/app/wallet/transfer.md, "A decision ends as the agent says: submitted, signed but unresolved, declined, turned down, or unknown"
    /** Sends once what the agent may act on; the owner is told [unsure] when no answer can be trusted or the session ends first. */
    private suspend fun <T> sendOnce(unsure: String, send: suspend () -> WalletApiResult<T>): WalletApiResult<T> {
        unanswered += unsure
        _uiState.update { it.copy(unsureMessage = null) }
        val result = send()
        unanswered -= unsure
        if (result is WalletApiResult.Unavailable) tellUnsure(unsure)
        return result
    }

    private fun tellUnsure(message: String) {
        _uiState.update { it.copy(unsureMessage = message, noticeMessage = null, errorMessage = null) }
    }

    private suspend fun rereadAfterUnknown() {
        _uiState.first { !it.sendDraft.isSubmitting && !it.isReviewLoading }
        refresh()
    }

    suspend fun createWallet() = changeCustody("Alpha Wallet created and sealed on device.") {
        apiClient.createWallet()
    }

    suspend fun switchWallet(on: Boolean) = changeCustody(if (on) "Wallet turned on." else "Wallet paused.") {
        closeSheet()
        apiClient.switchWallet(on)
    }

    private suspend fun changeCustody(
        notice: String,
        mutate: suspend () -> WalletApiResult<WalletStatusPayload>,
    ) {
        if (_uiState.value.isCryptoBusy) return
        val generation = ++refreshGeneration
        _uiState.update { it.copy(isMutatingCustody = true, unsureMessage = null, errorMessage = null, noticeMessage = null) }
        try {
            val result = mutate()
            if (generation != refreshGeneration) return
            when (result) {
                is WalletApiResult.Ok -> {
                    val status = result.data
                    val ready = status.custody == WalletCustody.READY
                    _uiState.update {
                        it.resetCrypto().copy(
                            isLoading = ready,
                            custody = status.custody,
                            canHold = status.canHold,
                            accounts = status.accounts,
                            noticeMessage = notice,
                        )
                    }
                    if (ready) loadWalletDetails(generation)
                }
                is WalletApiResult.Refused -> _uiState.update { it.copy(errorMessage = result.message) }
                is WalletApiResult.Unavailable -> _uiState.update { it.copy(errorMessage = result.message) }
            }
        } finally {
            if (generation == refreshGeneration) {
                _uiState.update { it.copy(isMutatingCustody = false, isLoading = false) }
            }
        }
    }

    fun openReceiveSheet(family: WalletFamily? = null) {
        if (!_uiState.value.canReceive) return
        sheetGeneration++
        _uiState.update { state ->
            val targetFamily = family
                ?.takeIf { f -> state.accounts.any { it.family == f } }
                ?: state.accounts.firstOrNull()?.family
                ?: WalletFamily.EVM
            state.copy(
                activeSheet = WalletSheet.RECEIVE,
                activeReview = null,
                isReviewLoading = false,
                sendDraft = SendDraftState(),
                selectedReceiveFamily = targetFamily,
                copyStatus = WalletCopy.READY,
            )
        }
    }

    fun selectReceiveFamily(family: WalletFamily) {
        _uiState.update { it.copy(selectedReceiveFamily = family, copyStatus = WalletCopy.READY) }
    }

    internal fun hideReceive() {
        if (_uiState.value.activeSheet == WalletSheet.RECEIVE) closeSheet()
    }

    internal fun copyShown(
        shown: WalletUiState,
        text: String,
        current: () -> Boolean,
        write: (String) -> Boolean,
    ) {
        val expected = when (shown.activeSheet) {
            WalletSheet.RECEIVE -> shown.receiveAccount?.address?.takeIf {
                shown.activeTab == WalletSectionTab.CRYPTO && shown.canReceive
            }
            WalletSheet.PASS_DETAIL -> shown.selectedPass?.takeIf {
                shown.activeTab == WalletSectionTab.PASSES && it.hasBarcode
            }?.barcodeValue
            else -> null
        }
        if (text.isBlank() || expected != text || shown !== _uiState.value || !current()) return
        val copied = try {
            write(text)
        } catch (_: RuntimeException) {
            false
        }
        if (shown !== _uiState.value || !current()) return
        _uiState.compareAndSet(shown, shown.copy(copyStatus = if (copied) WalletCopy.COPIED else WalletCopy.FAILED))
    }

    fun openSendSheet() {
        val sendable = _uiState.value.sendableHoldings
        if (!_uiState.value.canSend || sendable.isEmpty()) return
        sheetGeneration++
        val defaultKey = holdingKey(sendable.first())
        _uiState.update {
            it.copy(
                activeSheet = WalletSheet.SEND,
                isReviewLoading = false,
                sendDraft = SendDraftState(selectedHoldingKey = defaultKey),
                activeReview = null,
                errorMessage = null,
            )
        }
    }

    fun selectSendHolding(holding: WalletHolding) {
        if (_uiState.value.sendDraft.isSubmitting || holding !in _uiState.value.sendableHoldings) return
        _uiState.update { state ->
            state.copy(sendDraft = state.sendDraft.copy(selectedHoldingKey = holdingKey(holding), error = null))
        }
    }

    fun updateSendRecipient(recipient: String) {
        if (_uiState.value.sendDraft.isSubmitting) return
        _uiState.update { state ->
            state.copy(sendDraft = state.sendDraft.copy(recipient = recipient, error = null))
        }
    }

    fun updateSendAmount(amount: String) {
        if (_uiState.value.sendDraft.isSubmitting) return
        _uiState.update { state ->
            state.copy(sendDraft = state.sendDraft.copy(amount = amount, error = null))
        }
    }

    fun fillMaxSendAmount() {
        if (_uiState.value.sendDraft.isSubmitting) return
        val state = _uiState.value
        val selected = resolveSelectedSendHolding(state) ?: return
        _uiState.update {
            it.copy(sendDraft = it.sendDraft.copy(amount = WalletUnits.formatAtomicUnits(selected.atomicUnits, selected.decimals, selected.decimals), error = null))
        }
    }

    suspend fun submitSendForReview(): Boolean {
        val state = _uiState.value
        if (!state.canSend || state.sendDraft.isSubmitting || state.activeSheet != WalletSheet.SEND) return false
        val holding = resolveSelectedSendHolding(state) ?: return false
        val recipient = state.sendDraft.recipient.trim()
        val amount = state.sendDraft.amount.trim()

        if (!WalletUnits.isValidRecipient(holding.family, recipient)) {
            _uiState.update {
                it.copy(sendDraft = it.sendDraft.copy(error = "Enter a valid ${holding.family.displayName} recipient address."))
            }
            return false
        }
        val units = WalletUnits.parseHumanAmountToAtomic(amount, holding.decimals)
        if (units == null || units.toBigInteger() > holding.atomicUnits.toBigInteger()) {
            _uiState.update {
                it.copy(sendDraft = it.sendDraft.copy(error = "Enter a positive ${holding.symbol} amount within the available balance."))
            }
            return false
        }
        val generation = sheetGeneration
        val draft = state.sendDraft.copy(isSubmitting = true, error = null)
        _uiState.update { it.copy(sendDraft = draft) }
        try {
            val result = sendOnce("Couldn't confirm the request. Check pending requests before sending again.") {
                apiClient.submitSendRequest(holding.family, holding.asset, recipient, amount)
            }
            val current = _uiState.value
            val shown = generation == sheetGeneration && current.activeSheet == WalletSheet.SEND && current.sendDraft === draft
            when (result) {
                is WalletApiResult.Ok -> {
                    val asked = result.data
                    _uiState.update { state ->
                        state.copy(pendingRequests = state.pendingRequests.filterNot { it.id == asked.id } + asked)
                    }
                    if (shown && current.canSend && resolveSelectedSendHolding(current) == holding && !asked.isAgentAsked &&
                        asked.family == holding.family && asked.asset == holding.asset && asked.symbol == holding.symbol &&
                        sameAddress(holding.family, asked.recipient, recipient) &&
                        WalletUnits.parseHumanAmountToAtomic(asked.amount, holding.decimals) == units
                    ) return openTransferReview(asked.id, asked, holding)
                    if (shown) {
                        closeSheet()
                        tellUnsure("The returned request does not match this draft. Check pending requests.")
                    }
                    rereadAfterUnknown()
                }
                is WalletApiResult.Refused -> if (shown) {
                    _uiState.update { it.copy(sendDraft = draft.copy(isSubmitting = false, error = result.message)) }
                }
                is WalletApiResult.Unavailable -> {
                    if (shown) closeSheet()
                    rereadAfterUnknown()
                }
            }
            return false
        } finally {
            _uiState.update { if (it.sendDraft === draft) it.copy(sendDraft = draft.copy(isSubmitting = false)) else it }
        }
    }

    suspend fun openTransferReview(requestId: Long): Boolean = openTransferReview(
        requestId, _uiState.value.pendingRequests.firstOrNull { it.id == requestId }, null,
    )

    private suspend fun openTransferReview(
        requestId: Long,
        expected: WalletPendingRequest?,
        selected: WalletHolding?,
    ): Boolean {
        if (requestId <= 0L || _uiState.value.isCryptoBusy || _uiState.value.custody != WalletCustody.READY ||
            requestId in _uiState.value.spentRequests) return false
        val generation = ++sheetGeneration
        _uiState.update {
            it.copy(
                activeSheet = WalletSheet.REVIEW_TRANSFER, isReviewLoading = true, activeReview = null,
                sendDraft = SendDraftState(), errorMessage = null,
            )
        }
        try {
            val result = apiClient.openReview(requestId)
            val current = _uiState.value
            if (generation != sheetGeneration || current.activeSheet != WalletSheet.REVIEW_TRANSFER) return false
            val error = when (result) {
                is WalletApiResult.Ok -> {
                    val terms = result.data
                    if (terms.requestId == requestId && nowMs() < terms.expiresAtMs && current.accepts(terms) &&
                        (expected == null || terms.matches(expected)) &&
                        (selected == null || (selected.chainId == terms.chainId && selected.decimals == terms.decimals))
                    ) {
                        _uiState.update { it.copy(isReviewLoading = false, activeReview = terms) }
                        return true
                    }
                    "The review expired or does not match the request and wallet."
                }
                is WalletApiResult.Refused -> result.message
                is WalletApiResult.Unavailable -> result.message
            }
            _uiState.update { it.copy(isReviewLoading = false, activeSheet = WalletSheet.NONE, errorMessage = error) }
            return false
        } catch (error: CancellationException) {
            if (generation == sheetGeneration) closeSheet()
            throw error
        }
    }

    private fun sameAddress(family: WalletFamily, first: String, second: String): Boolean =
        first.equals(second, ignoreCase = family == WalletFamily.EVM)

    private fun WalletReviewTerms.matches(expected: WalletPendingRequest) =
        family == expected.family && asset == expected.asset && symbol == expected.symbol &&
            sameAddress(family, recipient, expected.recipient) &&
            (expected.account == null || sameAddress(family, account, expected.account)) &&
            WalletUnits.parseHumanAmountToAtomic(expected.amount, decimals) == atomicUnits

    private fun WalletUiState.accepts(terms: WalletReviewTerms) =
        custody == WalletCustody.READY && !isLoading && terms.family !in unreadFamilies && accounts.any {
            it.family == terms.family && it.chainId == terms.chainId && it.connected && it.canSend &&
                sameAddress(terms.family, it.address, terms.account)
        }

    private suspend fun confirmApproval(title: String, subtitle: String): Boolean {
        if (_uiState.value.isCryptoBusy) return false
        _uiState.update { it.copy(isDeciding = true, unsureMessage = null, errorMessage = null, noticeMessage = null) }
        var verified = false
        try {
            when (biometricAuthenticator.authenticate(title, subtitle)) {
                BiometricGateOutcome.AUTHENTICATED -> verified = true
                BiometricGateOutcome.CANCELLED -> _uiState.update { it.copy(noticeMessage = "Approval cancelled.") }
                BiometricGateOutcome.FAILED -> _uiState.update { it.copy(errorMessage = "Device verification failed.") }
                BiometricGateOutcome.UNAVAILABLE -> _uiState.update {
                    it.copy(errorMessage = "Device authentication is required to approve.")
                }
            }
            return verified
        } finally {
            if (!verified) _uiState.update { it.copy(isDeciding = false) }
        }
    }

    suspend fun approveActiveReview(): Boolean {
        val terms = _uiState.value.activeReview ?: return false
        if (nowMs() >= terms.expiresAtMs) {
            _uiState.update {
                it.copy(
                    errorMessage = "Review expired. Reopen review to get fresh terms before approving.",
                )
            }
            return false
        }

        val confirmed = confirmApproval(
            title = "Approve Wallet Transfer",
            subtitle = "Send ${terms.formattedAmount} ${terms.symbol} to ${WalletUnits.abbreviateAddress(terms.recipient)}",
        )
        if (!confirmed) return false
        val current = _uiState.value
        if (current.activeSheet != WalletSheet.REVIEW_TRANSFER || current.activeReview !== terms ||
            nowMs() >= terms.expiresAtMs || !current.accepts(terms) || !apiClient.isAgentLinked) {
            _uiState.update { it.copy(isDeciding = false, errorMessage = "Review expired or changed. Reopen it to approve.") }
            return false
        }
        _uiState.update { it.copy(spentRequests = it.spentRequests + terms.requestId) }
        val result = sendOnce("Couldn't confirm the transfer. Check past transfers before sending again.") {
            apiClient.decideTransfer(
                requestId = terms.requestId,
                approve = true,
                intentId = terms.intentId,
                commitment = terms.commitment,
            )
        }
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
                _uiState.update {
                    it.copy(isDeciding = false, spentRequests = it.spentRequests - terms.requestId, errorMessage = result.message)
                }
                false
            }
            is WalletApiResult.Unavailable -> {
                _uiState.update { it.copy(isDeciding = false, activeReview = null, activeSheet = WalletSheet.NONE) }
                rereadAfterUnknown()
                false
            }
        }
    }

    suspend fun declineTransferRequest(requestId: Long): Boolean {
        if (_uiState.value.isCryptoBusy) return false
        _uiState.update { it.copy(isDeciding = true, errorMessage = null) }
        val result = sendOnce("Couldn't confirm the decline. Check pending requests.") {
            apiClient.decideTransfer(requestId = requestId, approve = false)
        }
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
                _uiState.update {
                    it.copy(
                        isDeciding = false,
                        activeReview = if (it.activeReview?.requestId == requestId) null else it.activeReview,
                        activeSheet = if (it.activeReview?.requestId == requestId) WalletSheet.NONE else it.activeSheet,
                    )
                }
                rereadAfterUnknown()
                false
            }
        }
    }

    suspend fun resolveAgentApproval(item: AgentApprovalItem, approve: Boolean): Boolean {
        if (_uiState.value.isCryptoBusy || item !in _uiState.value.pendingAgentApprovals) return false
        if (approve) {
            if (!confirmApproval("Approve Agent Request", item.summary)) return false
            if (item !in _uiState.value.pendingAgentApprovals || !apiClient.isAgentLinked) {
                _uiState.update { it.copy(isDeciding = false, errorMessage = "Request changed. Review it again.") }
                return false
            }
        }

        _uiState.update { it.copy(isDeciding = true, errorMessage = null) }
        val res = sendOnce("Couldn't confirm the decision. Check pending requests.") {
            apiClient.resolveAgentApproval(item.id, item.revision, approve)
        }
        return when (res) {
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
                _uiState.update { it.copy(isDeciding = false) }
                rereadAfterUnknown()
                false
            }
        }
    }

    fun closeSheet() {
        sheetGeneration++
        passVisit++
        _uiState.update {
            it.copy(
                activeSheet = WalletSheet.NONE,
                activeReview = null,
                sendDraft = SendDraftState(),
                isReviewLoading = false,
                copyStatus = WalletCopy.READY,
                passEditor = PassEditor(),
                selectedPassId = null,
                passBrightnessBoosted = false,
            )
        }
    }

    fun dismissNotice() {
        _uiState.update { it.copy(unsureMessage = null, noticeMessage = null, errorMessage = null) }
    }

    fun selectTab(tab: WalletSectionTab) {
        if (_uiState.value.activeTab == tab || _uiState.value.isDeciding) return
        if (_uiState.value.activeSheet != WalletSheet.NONE) closeSheet()
        passVisit++
        _uiState.update { it.copy(activeTab = tab) }
    }

    suspend fun loadPasses(refresh: Boolean = false) {
        passMutex.withLock {
            if (refresh) passesLoaded = false
            ensurePassesLoaded()
        }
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
            loaded.any { it.id.isBlank() || it.title.isBlank() || (it.pinned && it.archived) ||
                (it.kind == PassKind.BANK_LINK && (it.barcodeValue.isNotEmpty() ||
                    it.barcodeFormat != PassBarcodeFormat.NONE || WalletBankLinkRouting.resolve(it.bankUrl) == null)) ||
                WalletPassSecurity.containsPaymentCardData(it)
            } ||
            loaded.distinctBy { it.id }.size != loaded.size
        ) {
            _uiState.update { it.copy(passErrorMessage = PASS_STORE_UNREADABLE_MESSAGE, passNoticeMessage = null) }
            return
        }
        passesLoaded = true
        val selected = _uiState.value.selectedPass
        if (selected != null && selected !in loaded) closeSheet()
        _uiState.update {
            it.copy(passes = loaded, passErrorMessage = it.passErrorMessage?.takeUnless { msg ->
                msg == PASS_STORE_UNREADABLE_MESSAGE
            })
        }
    }

    fun openAddPassSheet(mode: AddPassMode = AddPassMode.MANUAL) {
        if (_uiState.value.activeSheet != WalletSheet.NONE || _uiState.value.isDeciding) return
        passVisit++
        _uiState.update {
            it.copy(
                activeTab = WalletSectionTab.PASSES,
                activeSheet = WalletSheet.ADD_PASS,
                addPassMode = mode,
                passEditor = PassEditor(),
                selectedPassId = null,
                passBrightnessBoosted = false,
                passErrorMessage = null,
            )
        }
    }

    fun selectAddPassMode(mode: AddPassMode) {
        val state = _uiState.value
        if (state.activeSheet != WalletSheet.ADD_PASS || state.isSavingPass || state.addPassMode == mode) return
        passVisit++
        _uiState.update { it.copy(addPassMode = mode, passErrorMessage = null) }
    }

    fun updatePassEditor(transform: (PassEditor) -> PassEditor) {
        _uiState.update { state ->
            if (state.activeSheet != WalletSheet.ADD_PASS || state.isSavingPass) state
            else state.copy(passEditor = transform(state.passEditor), passErrorMessage = null)
        }
    }

    internal suspend fun submitPass(
        visit: Long,
        mode: AddPassMode,
        submit: suspend () -> PassSaveResult,
    ) {
        val state = _uiState.value
        if (passVisit != visit || state.activeSheet != WalletSheet.ADD_PASS ||
            state.addPassMode != mode || state.isSavingPass || state.isImportingPass
        ) return
        _uiState.update { it.copy(isSavingPass = true) }
        try {
            submit()
        } finally {
            _uiState.update { it.copy(isSavingPass = false) }
        }
    }

    fun selectPass(id: String) {
        val before = _uiState.value
        if (before.activeTab != WalletSectionTab.PASSES || before.selectedPassId == id || before.isDeciding) return
        val pass = before.passes.firstOrNull { it.id == id } ?: return
        passVisit++
        _uiState.update { state ->
            state.copy(
                activeSheet = WalletSheet.PASS_DETAIL,
                selectedPassId = pass.id,
                passEditor = PassEditor(),
                passBrightnessBoosted = pass.hasBarcode,
                copyStatus = WalletCopy.READY,
                passErrorMessage = null,
            )
        }
    }

    fun togglePassBrightness() {
        if (_uiState.value.selectedPassId == null) return
        _uiState.update { it.copy(passBrightnessBoosted = !it.passBrightnessBoosted) }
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
        val cleanTitle = draft.title.trim().shortened(WalletPassSecurity.MAX_TITLE_LENGTH)
        if (cleanTitle.isEmpty()) {
            val msg = "Enter a pass title."
            _uiState.update { it.copy(passErrorMessage = msg, passNoticeMessage = null) }
            return PassSaveResult.Rejected(msg)
        }
        val cleanOrg = draft.organization.trim().shortened(WalletPassSecurity.MAX_ORG_LENGTH)
        val cleanSubtitle = draft.subtitle.trim().shortened(WalletPassSecurity.MAX_SUBTITLE_LENGTH)
        val cleanBarcode = if (draft.barcodeFormat == PassBarcodeFormat.NONE) {
            ""
        } else {
            if (draft.barcodeValue.length > WalletPassSecurity.MAX_BARCODE_LENGTH) {
                val message = "The barcode is too long. Enter a shorter code."
                reportPassImportError(message)
                return PassSaveResult.Rejected(message)
            }
            draft.barcodeValue.takeUnless { it.isBlank() }.orEmpty()
        }
        val cleanNotes = draft.notes.trim().shortened(WalletPassSecurity.MAX_NOTES_LENGTH)
        val cleanDetail = draft.detailValue.trim().shortened(80)
        val extraFields = if (cleanDetail.isNotEmpty()) {
            listOf(
                PassField(
                    key = "detail",
                    label = draft.detailLabel.trim().shortened(48).ifEmpty { "Details" },
                    value = cleanDetail,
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
        val cleanName = name.trim().shortened(WalletPassSecurity.MAX_TITLE_LENGTH).ifEmpty { valid.host }
        val record = WalletPassRecord(
            id = "bank-${UUID.randomUUID()}",
            kind = PassKind.BANK_LINK,
            title = cleanName,
            organization = cleanName.shortened(WalletPassSecurity.MAX_ORG_LENGTH),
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

    suspend fun importPkpass(bytes: ByteArray, visit: Long = passVisit): PassSaveResult {
        _uiState.update { it.copy(isImportingPass = true, passErrorMessage = null) }
        return try {
            val addedAt = nowMs()
            val parsed = withContext(Dispatchers.Default) {
                WalletPkpassParser.parse(bytes, id = "pkpass-${UUID.randomUUID()}", addedAtMs = addedAt)
            }
            if (visit != passVisit) return PassSaveResult.Rejected("Import dismissed.")
            when (parsed) {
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
        if (closingSelected) passVisit++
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
                copyStatus = if (closingSelected) WalletCopy.READY else state.copyStatus,
                passNoticeMessage = "Pass removed from this device.",
                passErrorMessage = null,
            )
        }
    }

    private suspend fun persistNewPass(
        record: WalletPassRecord,
        notice: String,
        visit: Long = passVisit,
    ): PassSaveResult = withLoadedPasses {
        if (visit != passVisit) return@withLoadedPasses PassSaveResult.Rejected("Pass entry dismissed.")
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
        val stillEditing = visit == passVisit
        if (stillEditing) passVisit++
        _uiState.update {
            if (!stillEditing) return@update it.copy(passes = updated, passNoticeMessage = notice)
            it.copy(
                activeTab = WalletSectionTab.PASSES,
                passEditor = PassEditor(),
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
        } catch (_: PassStoreChangedException) {
            passesLoaded = false
            ensurePassesLoaded()
            "Passes changed in another window. Review the latest list and try again."
        } catch (e: PassStoreLimitException) {
            e.message ?: "Saved passes exceed the 2 MB device storage limit."
        } catch (_: Exception) {
            "Could not persist passes on device."
        }
    }

    companion object {
        const val PASS_STORE_UNREADABLE_MESSAGE =
            "Saved passes could not be read, so changes are not saved to keep them safe."

        fun holdingKey(holding: WalletHolding): String = "${holding.family.wireName}:${holding.chainId}:${holding.asset}"

        fun resolveSelectedSendHolding(state: WalletUiState): WalletHolding? {
            val sendable = state.sendableHoldings
            if (sendable.isEmpty()) return null
            return sendable.singleOrNull { holdingKey(it) == state.sendDraft.selectedHoldingKey }
        }
    }
}

object WalletContextBuilder {
    fun fromState(state: WalletUiState): ForegroundContextSnapshot {
        val sensitive = state.activeSheet != WalletSheet.NONE || state.requiresSecureWindow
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
            metadata = if (sensitive) emptyMap() else mapOf(
                "custody" to state.custody.name.lowercase(Locale.ROOT),
                "pendingApprovals" to state.totalPendingApprovalsCount.toString(),
                "holdingCount" to state.holdings.size.toString(),
                "passCount" to state.passes.size.toString(),
            ),
        )
    }
}

/** Hold only the one-use token until the live account and its wallet state can be checked together. */
internal class PendingWalletOpen<T : Any>(
    private val consume: (T, ResidentSession?) -> VerifiedAgentOpen?,
) {
    private var pending: T? = null

    fun replace(token: T) {
        cancel()
        pending = token
    }

    fun cancel() {
        val token = pending ?: return
        pending = null
        consume(token, null)
    }

    fun deliver(
        store: WalletStore,
        owner: ResidentSession,
        current: ResidentSession?,
        loaded: Boolean,
        resumed: Boolean,
    ) {
        val token = pending ?: return
        if (owner !== current) return cancel()
        if (!loaded || !resumed || store.uiState.value.isLoading) return
        pending = null
        consume(token, owner)?.let { WalletAgentOpenHandler.apply(store, it) }
    }
}

object WalletAgentOpenHandler {
    fun apply(store: WalletStore, verified: VerifiedAgentOpen): Boolean {
        val target = verified.parseTarget()
        if (target == null || !AlphaAgentOpenRouter.hostMatchesView(target.host, "wallet") ||
            target.pathSegments.size > 1
        ) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        val state = store.uiState.value
        if (state.isCryptoBusy || state.isReviewLoading ||
            state.activeSheet == WalletSheet.ADD_PASS || state.isImportingPass ||
            state.isSavingPass || state.activeSheet == WalletSheet.REVIEW_TRANSFER ||
            (state.activeSheet == WalletSheet.SEND && (state.sendDraft.isSubmitting ||
                state.sendDraft.recipient.isNotEmpty() || state.sendDraft.amount.isNotEmpty()))
        ) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
            return false
        }
        val segment = target.firstSegment()?.lowercase(Locale.ROOT)
        val familyName = target.queryOrPayload("family", "chain")
        val family = WalletFamily.fromWire(familyName)
        if (familyName != null && family == null) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        when (segment) {
            null, "overview", "activity", "approvals" -> {
                store.selectTab(WalletSectionTab.CRYPTO)
                store.closeSheet()
                verified.reply(true, """{"view":"wallet"}""", null)
                return true
            }
            "passes", "cards" -> {
                store.closeSheet()
                store.selectTab(WalletSectionTab.PASSES)
                verified.reply(true, """{"view":"wallet","tab":"passes"}""", null)
                return true
            }
            "receive" -> {
                if (!state.canReceive || (family != null && state.accounts.none { it.family == family })) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                    return false
                }
                store.selectTab(WalletSectionTab.CRYPTO)
                store.openReceiveSheet(family)
                verified.reply(true, """{"view":"wallet","sheet":"receive"}""", null)
                return true
            }
            "send" -> {
                val holding = state.sendableHoldings.firstOrNull { family == null || it.family == family }
                if (!state.canSend || holding == null) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                    return false
                }
                store.selectTab(WalletSectionTab.CRYPTO)
                store.openSendSheet()
                store.selectSendHolding(holding)
                target.queryOrPayload("recipient", "to")?.let(store::updateSendRecipient)
                target.queryOrPayload("amount")?.let(store::updateSendAmount)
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

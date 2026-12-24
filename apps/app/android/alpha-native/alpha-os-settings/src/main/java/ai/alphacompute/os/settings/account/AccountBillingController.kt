package ai.alphacompute.os.settings.account

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.nativeapp.common.ipc.AlphaGoogleConnect
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.os.settings.bridge.SettingsBrokerReply
import ai.alphacompute.os.settings.bridge.SettingsJson
import ai.alphacompute.os.settings.bridge.SettingsJsonValue
import ai.alphacompute.os.settings.bridge.SettingsPlatformBridge
import ai.alphacompute.os.settings.oobe.AlphaOobeContract
import java.net.URI
import java.security.MessageDigest
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ResidentOwnerInfo(
    val id: String,
    val role: String,
    val mode: String,
)

data class SignInAccountInfo(
    val signedIn: Boolean = false,
    val userId: String? = null,
    val organizationId: String? = null,
    val credentialId: String? = null,
    val keyExpiresAtMs: Long? = null,
    val emailEnabled: Boolean = true,
    val smsEnabled: Boolean = true,
    val googleEnabled: Boolean = true,
)

data class CloudUserProfile(
    val id: String,
    val name: String,
    val email: String,
    val phone: String,
    val organizationId: String,
    val organizationName: String,
) {
    val displayName: String?
        get() = name.takeIf { it.isNotBlank() && it != id }

    val primaryContact: String?
        get() = email.ifBlank { phone }.takeIf { it.isNotBlank() } ?: displayName

    val organizationLabel: String?
        get() = organizationName.takeIf { it.isNotBlank() && it != organizationId }
}

enum class SubscriptionControl(val wireName: String) {
    CANCEL("cancel"), KEEP("undo"), UPGRADE("upgrade"), DOWNGRADE("downgrade"),
}

class PlanSwitchReview(
    val owner: SignInAccountInfo,
    val subscription: BillingPlanSummary,
    val offer: PlanOfferItem,
    val direction: SubscriptionControl,
    val quoteId: String,
    val effectiveAt: Long,
    val expiresAt: Long,
    val dueNowCents: Int,
)

data class BillingPlanSummary(
    val accountStatus: String,
    val planKey: String,
    val planSource: String,
    val planDisplayName: String,
    val balanceUsdMicros: Long,
    val effectiveUntilMs: Long?,
    val subscriptionId: String?,
    val subscriptionPlanKey: String?,
    val subscriptionStatus: String?,
    val subscriptionRevision: Long,
    val subscriptionPeriodEndMs: Long?,
    val subscriptionControl: SubscriptionControl?,
    val cancelAtPeriodEnd: Boolean,
    val allowanceGrantedMicros: Long?,
    val allowanceAvailableMicros: Long?,
    val allowanceResetsAtMs: Long?,
    val fundingInference: String,
    val includedPlanUsage: Boolean,
    val complimentaryCompute: Boolean = false,
    val sponsoredInference: Boolean = false,
    val allowanceOpen: Boolean = false,
    internal val verifiedSnapshot: Boolean = false,
) {
    val canFundChat: Boolean
        get() = accountStatus == "active" && (includedPlanUsage || complimentaryCompute || sponsoredInference ||
            when (fundingInference) {
                "creditsOnly" -> balanceUsdMicros > 0
                "allowanceThenCredits" -> balanceUsdMicros > 0 || (allowanceOpen && (allowanceAvailableMicros ?: 0) > 0)
                else -> false
            })

    val personalComputeLabel: String?
        get() = if (complimentaryCompute) "Unlimited cloud chat and speech · Free for life" else null

    val lifetimePro: Boolean
        get() = includedPlanUsage && planSource == "grant" && planKey == "pro_monthly" && effectiveUntilMs == null

    val subscriptionPlanName: String?
        get() = when (subscriptionPlanKey) {
            "pro_monthly" -> "Alpha Pro"
            "plus_monthly" -> "Alpha Plus"
            else -> null
        }

    val allowanceLabel: String?
        get() = allowanceAvailableMicros?.takeIf {
            fundingInference == "allowanceThenCredits" && allowanceOpen && it > 0
        }?.let { "${formatUsdMicros(it)} allowance left" }

    val usageLabel: String
        get() = when {
            includedPlanUsage -> "Unlimited usage"
            balanceUsdMicros == 0L -> allowanceLabel ?: "$formattedBalance balance"
            else -> "$formattedBalance balance"
        }

    val usagePercent: Int?
        get() {
            if (includedPlanUsage) return null
            val granted = allowanceGrantedMicros ?: return null
            val available = allowanceAvailableMicros ?: return null
            if (granted <= 0L) return null
            val used = (granted - available.coerceAtLeast(0L)).coerceAtLeast(0L)
            return ((used.toDouble() / granted.toDouble()) * 100.0).toInt().coerceIn(0, 100)
        }

    val formattedBalance: String
        get() = formatUsdMicros(balanceUsdMicros)
}

data class PlanOfferItem(
    val key: String,
    val name: String,
    val amountCents: Int,
    val currency: String,
    val interval: String,
    val allowanceUsd: String,
    val includedPlanUsage: Boolean,
) {
    val formattedPrice: String
        get() = formatCents(amountCents, currency) + if (interval.isNotBlank()) " / $interval" else ""

    val priceAndUsage: String
        get() = when {
            includedPlanUsage -> "$formattedPrice - Unlimited usage"
            allowanceUsd.isNotBlank() -> "$formattedPrice - \$$allowanceUsd monthly compute allowance"
            else -> formattedPrice
        }
}

data class BillingInvoiceItem(
    val id: String,
    val number: String,
    val dateMs: Long,
    val status: String,
    val amountDueCents: Int,
    val amountPaidCents: Int,
    val currency: String,
    val hostedInvoiceUrl: String?,
) {
    val formattedAmount: String
        get() = formatCents(if (amountPaidCents > 0) amountPaidCents else amountDueCents, currency)
}

private fun trimReferral(code: String) = code.trim { it.isWhitespace() || it == '\uFEFF' }

data class ReferralSummary(
    val code: String,
    val totalReferrals: Int,
    val isActive: Boolean,
)

data class GoogleAccountLink(
    val grantId: String,
    val email: String,
    val linkedAt: String,
    val capabilities: List<String>,
    val canReadMail: Boolean,
    val canModifyMail: Boolean,
    val canSendMail: Boolean,
    val canUseCalendar: Boolean,
    val canReadDrive: Boolean = false,
    val canManageDrive: Boolean = false,
    val driveAvailable: Boolean = false,
    val capabilitiesKnown: Boolean = false,
) {
    internal val canDisconnect: Boolean get() = grantId.matches(Regex("[A-Za-z0-9_-]{1,256}"))

    internal val permissionLines: List<String>
        get() = buildList {
            val mail = buildList {
                if (canModifyMail) add(if (canSendMail) "Read, manage and send" else "Read and manage") else {
                    if (canReadMail) add("Read")
                    if ("google.gmail.manage" in capabilities || "google.gmail.mailbox" in capabilities) add("Manage")
                    if ("google.gmail.drafts" in capabilities) add("Drafts")
                }
                if (canSendMail && !canModifyMail) add("Send")
            }
            if (mail.isNotEmpty()) add("Gmail · " + mail.joinToString(", "))
            if (canUseCalendar) {
                add(if ("google.calendar.write" in capabilities) "Calendar · Read and edit" else "Calendar · Read only")
            }
            if (canReadDrive) add(when {
                !driveAvailable -> "Drive · Access unverified"
                canManageDrive -> "Drive · Read and manage"
                else -> "Drive · Read only"
            })
        }
}

enum class GoogleStep { MAIL, DRIVE, VERIFY, DISCONNECT, CONSENT }
data class GoogleActionError(val step: GoogleStep, val message: String, val grantId: String? = null)

enum class GoogleDriveAccess { READ, MANAGE }

data class AgentGoogleConsent(val gmail: Boolean, val calendar: Boolean, val drive: Boolean)

enum class AgentRecoveryStatus {
    IDLE,
    SIGNED_OUT,
    RECONNECTING,
    VERIFIED,
    CONNECTED_UNVERIFIED,
    NEEDS_RETRY,
}

data class EmailSignInFlowState(
    val active: Boolean = false,
    val email: String = "",
    val awaitingCode: Boolean = false,
    val awaitingSecondFactor: Boolean = false,
    val fromGoogle: Boolean = false,
    val secondFactorMethod: String? = null,
    val attemptId: Int? = null,
    val busy: Boolean = false,
    val feedback: String? = null,
) {
    val needsSmsDelivery: Boolean
        get() = awaitingSecondFactor && secondFactorMethod == "sms" && !awaitingCode
}

private fun SignInAccountInfo.matchesCloudAccount(profile: CloudUserProfile?): Boolean =
    signedIn && !credentialId.isNullOrBlank() &&
        (profile == null || (profile.id == userId && profile.organizationId == organizationId))

class AgentStartReview internal constructor(internal val ticket: String) {
    val records = ticket.startsWith(AlphaIpcContract.RECORDS_REVIEW_PREFIX)
    val restartRequired = ticket == AlphaIpcContract.RECORDS_RESTART_REQUIRED
    val label get() = when {
        restartRequired -> "Archive unconfirmed. Restart your phone."
        records -> "Review kept records"
        else -> "Start agent"
    }
}

data class AccountBillingUiState(
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val busyAction: String? = null,
    val platformConnected: Boolean = false,
    val agentConnected: Boolean = false,
    val agentStartReview: AgentStartReview? = null,
    val agentRecoveryStatus: AgentRecoveryStatus = AgentRecoveryStatus.IDLE,
    val residentOwner: ResidentOwnerInfo? = null,
    val signIn: SignInAccountInfo = SignInAccountInfo(),
    val profile: CloudUserProfile? = null,
    val plan: BillingPlanSummary? = null,
    val planRefreshAtMs: Long? = null,
    val offers: List<PlanOfferItem> = emptyList(),
    val planSwitch: PlanSwitchReview? = null,
    val invoices: List<BillingInvoiceItem> = emptyList(),
    val referral: ReferralSummary? = null,
    val googleAccounts: List<GoogleAccountLink> = emptyList(),
    val googleAccountsKnown: Boolean = false,
    val googleError: GoogleActionError? = null,
    val awaitingGoogleReturn: Boolean = false,
    val awaitingSignInReturn: Boolean = false,
    val awaitingBillingPageReturn: Boolean = false,
    val checkoutPendingUntil: Long? = null,
    private val hasPaymentReceipt: Boolean = false,
    val codePending: Boolean = false,
    private val checkedCode: ((String) -> Boolean)? = null,
    val googleLeaseUpgradeNeeded: Boolean = false,
    val agentGmailChangesAllowed: Boolean = false,
    val agentCalendarEditsAllowed: Boolean = false,
    val agentDriveChangesAllowed: Boolean = false,
    val cloudPolicyNotice: String? = null,
    val billingManagementNotice: String? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val emailSignIn: EmailSignInFlowState = EmailSignInFlowState(),
    private val googleVisitAbandoned: Boolean = false,
) {
    val isSignedIn: Boolean
        get() = signIn.signedIn || profile != null

    internal val canSkipSignIn: Boolean
        get() = !isSignedIn && !emailSignIn.busy &&
            (busyAction == null || (busyAction == "google-sign-in" && googleVisitAbandoned))

    private val verifiedCloudPlan: BillingPlanSummary?
        get() = plan?.takeIf { loaded && !loading && signIn.matchesCloudAccount(profile) && it.verifiedSnapshot }

    internal val cloudChatReady: Boolean
        get() = agentConnected && agentRecoveryStatus == AgentRecoveryStatus.VERIFIED && verifiedCloudPlan?.canFundChat == true

    internal val needsCloudPlan: Boolean
        get() {
            val current = verifiedCloudPlan ?: return false
            return current.accountStatus == "active" && current.planSource == "free" && current.balanceUsdMicros == 0L &&
                !current.canFundChat && !codePending && checkoutPendingUntil == null && !awaitingBillingPageReturn && busyAction == null
        }

    internal val canCheckPayment: Boolean
        get() = hasPaymentReceipt && checkoutPendingUntil != null && signIn.signedIn &&
            !loading && busyAction == null && !awaitingBillingPageReturn

    internal val canEditGoogle: Boolean
        get() = loaded && platformConnected && !loading && busyAction == null &&
            signIn.signedIn && !signIn.credentialId.isNullOrBlank()

    internal val canConnectGoogle: Boolean
        get() = canEditGoogle && googleAccountsKnown && !googleLeaseUpgradeNeeded && !awaitingGoogleReturn

    internal val canUseCodes: Boolean
        get() = loaded && !loading && busyAction == null && signIn.matchesCloudAccount(profile)

    internal val canSubmitCode: Boolean
        get() = canUseCodes && !codePending && !awaitingBillingPageReturn && checkoutPendingUntil == null && planSwitch == null

    internal fun codeIssue(raw: String, redeem: Boolean): String? {
        if (raw.isBlank()) return null
        val code = if (redeem) AccountBillingController.normalizeCode(raw) else trimReferral(raw).uppercase(Locale.ROOT)
        if (code.length !in 1..100) return "Enter a code of up to 100 characters."
        return if (checkedCode?.invoke(code) == true) "This code may already have worked. Check your plan instead of resending it." else null
    }

    val hasBillingCustomer: Boolean
        get() = signIn.signedIn && !signIn.credentialId.isNullOrBlank() && plan?.accountStatus == "active" &&
            (!plan.subscriptionId.isNullOrBlank() || invoices.isNotEmpty())

    val codeNotice: String?
        get() = if (codePending && !loading && busyAction == null) {
            "A code may be pending. Refresh to check your plan before changing billing or entering another code."
        } else null

    val checkoutNotice: String?
        get() = checkoutPendingUntil?.let {
            "Checkout is unconfirmed. New payments are paused until confirmation or " +
                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it)) + "."
        }

    val availableSubscriptionControl: SubscriptionControl?
        get() = plan?.subscriptionControl?.takeIf {
            !codePending && checkoutPendingUntil == null && hasBillingCustomer && !signIn.userId.isNullOrBlank() && !signIn.organizationId.isNullOrBlank() &&
                !awaitingBillingPageReturn && (profile == null || (profile.id == signIn.userId && profile.organizationId == signIn.organizationId))
        }

    internal val hasPlanChoices: Boolean
        get() = offers.any(::canChoosePlan)

    fun canChoosePlan(offer: PlanOfferItem): Boolean {
        if (codePending || loading || busyAction != null || planSwitch != null || awaitingBillingPageReturn || checkoutPendingUntil != null ||
            (profile != null && (profile.id != signIn.userId || profile.organizationId != signIn.organizationId)) ||
            !signIn.signedIn || signIn.credentialId.isNullOrBlank() || plan?.accountStatus != "active" ||
            plan.lifetimePro || offers.singleOrNull { it.key == offer.key } != offer) return false
        if (plan.planSource == "free") {
            if (plan.planKey != "free" || plan.balanceUsdMicros > 0 || plan.canFundChat) return false
            return (plan.subscriptionId == null && plan.subscriptionStatus == null) ||
                plan.subscriptionStatus in setOf("canceled", "incomplete_expired")
        }
        return availableSubscriptionControl == SubscriptionControl.CANCEL && offer.key != plan.subscriptionPlanKey
    }

    val hubStatusPill: String
        get() = when {
            !loaded && loading -> "Checking"
            !isSignedIn -> "Sign in"
            plan != null -> plan.planDisplayName
            else -> "Signed in"
        }

    val hubSummaryLine: String
        get() = when {
            profile != null && plan != null ->
                "${profile.primaryContact ?: "Alpha Cloud"} - ${plan.planDisplayName} (${plan.usageLabel})"
            profile != null -> {
                val count = googleAccounts.size
                val label = if (count == 1) "1 Google account" else "$count Google accounts"
                "${profile.primaryContact ?: "Alpha Cloud"} - $label"
            }
            signIn.signedIn ->
                "Alpha Cloud signed in - Billing, referrals & Google"
            else ->
                "Sign in to Alpha Cloud for plans, billing & Google"
        }
}

class AccountBillingController(
    private val bridge: SettingsPlatformBridge,
    dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val idempotencyKeyProvider: () -> String = { UUID.randomUUID().toString() },
    private val onSignOutCompleted: () -> Unit = {},
    private val retryDelayMs: Long = 250L,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val reservations: CheckoutReservations = CheckoutReservations(),
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val _state = MutableStateFlow(AccountBillingUiState())
    val state: StateFlow<AccountBillingUiState> = _state.asStateFlow()

    private val calendarSync = GoogleDisconnectSync(bridge)
    private var lastPlanTimeMs = 0L

    private fun planTimeMs(): Long {
        lastPlanTimeMs = maxOf(lastPlanTimeMs, clockMs())
        return lastPlanTimeMs
    }

    private var refreshJob: Job? = null
    private var actionJob: Job? = null
    private var emailSession: ResidentSession? = null
    private var unsubscribeEvents: (() -> Unit)? = null
    private var lastSyncedAccount: SignInAccountInfo? = null
    private var wasSignedOutBeforeLogin: Boolean = false
    /** A status bridge can echo this credential after its explicit signed-out receipt. */
    private var retiredCredential: String? = null

    private fun SignInAccountInfo.retired() = signedIn && retiredCredential != null &&
        (credentialId.isNullOrBlank() || credentialId == retiredCredential)

    private sealed interface CheckoutAnswer {
        val command: String
        data class Open(
            override val command: String,
            val session: String,
            val url: String,
            val expiresAt: Long,
        ) : CheckoutAnswer
        data class Completed(override val command: String) : CheckoutAnswer
        data class Expired(override val command: String) : CheckoutAnswer
    }

    private enum class BrowserVisit { OPEN, UNOPENED, RETURNED }

    private data class CheckoutReceipt(val command: String, val session: String, val visit: BrowserVisit)

    private data class Checkout(
        val owner: SignInAccountInfo,
        val hold: CheckoutReservations.Hold,
        val receipt: CheckoutReceipt? = null,
        val awaitingPlan: Boolean = false,
        val completed: Boolean = false,
    ) {
        val deadline get() = hold.deadline
    }
    private var pendingCheckout: Checkout? = null
    private var billingReturnJob: Job? = null
    private var billingVisit = Any()
    private var signInVisit = Any()
    private var accountPageVisible = false
    private var referralReadVisit: Any? = null

    // spec/app/account/codes.md, "Story: Share or apply a referral"
    fun enterBilling() {
        if (accountPageVisible) return
        accountPageVisible = true
        val visit = billingVisit
        scope.launch {
            // Let a submission or browser return finish. Its refresh may already read this visit's referral.
            actionJob?.join()
            billingReturnJob?.join()
            refreshJob?.join()
            if (billingVisit === visit && referralReadVisit !== visit) refresh()
        }
    }

    fun leaveBilling() {
        accountPageVisible = false
        billingVisit = Any()
        _state.update { it.copy(planSwitch = null, referral = null) }
    }

    fun start() {
        bridge.start()
        if (unsubscribeEvents == null) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                reservations.changes.collectLatest {
                    val previous = _state.value
                    val active = reservations.active(previous.signIn, clockMs())
                    if (active == null && previous.checkoutPendingUntil != null && pendingCheckout == null && !previous.loading) {
                        refresh()
                    } else {
                        _state.update {
                            it.copy(
                                checkoutPendingUntil = active?.deadline,
                                codePending = reservations.blocksBilling(it.signIn),
                                checkedCode = reservations.checkedCode(it.signIn),
                            )
                        }
                    }
                }
            }
            scope.launch {
                state.map { it.planRefreshAtMs }.distinctUntilChanged().collectLatest { until ->
                    if (until == null) return@collectLatest
                    val remaining = until - planTimeMs()
                    val started = android.os.SystemClock.elapsedRealtime()
                    delay(remaining)
                    if (planTimeMs() >= until || android.os.SystemClock.elapsedRealtime() - started >= remaining) {
                        lastPlanTimeMs = maxOf(lastPlanTimeMs, until)
                        _state.update { current ->
                            if (current.planRefreshAtMs != until) current
                            else current.copy(plan = null, offers = emptyList(), planSwitch = null)
                        }
                    }
                }
            }
            scope.launch {
                state.map { it.checkoutPendingUntil }.distinctUntilChanged().collectLatest { deadline ->
                    if (deadline == null) return@collectLatest
                    delay(deadline - clockMs())
                    if (clockMs() >= deadline) onActivityResumed()
                }
            }
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                bridge.residentSession.drop(1).collectLatest { session ->
                    _state.update { current ->
                        current.copy(
                            emailSignIn = if (session !== emailSession && current.emailSignIn.hasAttempt) {
                                EmailSignInFlowState()
                            } else current.emailSignIn,
                            agentConnected = false,
                            agentStartReview = null,
                            residentOwner = null,
                            statusMessage = current.statusMessage?.takeUnless { it == RECONNECTED || it == VERIFIED },
                            agentRecoveryStatus = when {
                                current.agentRecoveryStatus == AgentRecoveryStatus.RECONNECTING -> AgentRecoveryStatus.RECONNECTING
                                current.isSignedIn -> AgentRecoveryStatus.NEEDS_RETRY
                                else -> AgentRecoveryStatus.SIGNED_OUT
                            },
                        )
                    }
                    val snapshot = _state.value
                    if (session == null || (!snapshot.loading && !snapshot.isSignedIn)) {
                        revalidateIdleAccount(snapshot)
                        return@collectLatest
                    }
                    refreshJob?.join()
                    val current = _state.value
                    if (!current.isSignedIn || current.loading || current.agentRecoveryStatus != AgentRecoveryStatus.NEEDS_RETRY) return@collectLatest
                    val result = probeAgentIdentity()
                    if (revalidateIdleAccount(current) && result.session === session && session === bridge.residentSession.value) {
                        _state.update {
                            it.copy(
                                agentConnected = true,
                                residentOwner = result.owner,
                                agentRecoveryStatus = result.status,
                                errorMessage = it.errorMessage?.takeUnless { message -> message == RECONNECT_FAILED },
                            )
                        }
                    }
                }
            }
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                bridge.agentStartReview?.drop(1)?.collectLatest { ticket ->
                    if (ticket == null) {
                        _state.update { it.copy(agentStartReview = null) }
                        return@collectLatest
                    }
                    actionJob?.join()
                    refreshJob?.join()
                    val shown = _state.value
                    if (shown.agentStartReview?.ticket != ticket) revalidateIdleAccount(shown, offered = ticket)
                }
            }
            unsubscribeEvents = bridge.observePlatformEvents { eventName, eventPayload ->
                scope.launch {
                    when (eventName) {
                        AlphaIpcContract.CREDENTIAL_RETIRED -> {
                            signInVisit = Any()
                            _state.value = AccountBillingUiState(loaded = true, busyAction = _state.value.busyAction)
                            refresh(force = true, triggerAgentRehandshake = false, retryAccountChange = true, requireSignInCheck = true)
                        }
                        "signInReadinessChanged" -> {
                            val methods = SettingsJson.parseObject(eventPayload) ?: return@launch
                            if (methods.str("environment") != "production" || methods.bool("methodsKnown") == null) return@launch
                            _state.update { state ->
                                if (state.isSignedIn) state else state.copy(signIn = state.signIn.withMethods(methods))
                            }
                        }
                        "signInSettled" -> {
                            val verdict = SettingsJson.parseObject(eventPayload)?.str("verdict")
                            if (verdict == "signed-in-as" || verdict == "account-confirmed") {
                                val shown = _state.value
                                if (shown.busyAction in setOf("apply-referral", "redeem-code") &&
                                    confirmedAccount()?.sameAccount(shown.signIn) == true) return@launch
                                _state.update { it.copy(awaitingSignInReturn = false) }
                                refresh(force = true, triggerAgentRehandshake = true)
                            }
                        }
                        "billingReturned" -> handleBillingReturned(eventPayload)
                    }
                }
            }
        }
        refresh()
    }

    fun onActivityResumed() {
        val current = _state.value
        val awaitingReturn = current.awaitingGoogleReturn || current.awaitingSignInReturn || current.awaitingBillingPageReturn
        val triggerRehandshake = current.awaitingSignInReturn
        if (awaitingReturn) {
            _state.update {
                it.copy(
                    awaitingGoogleReturn = false,
                    awaitingSignInReturn = false,
                    awaitingBillingPageReturn = false,
                )
            }
        }
        when {
            pendingCheckout != null -> handleBillingReturned(null, triggerAgentRehandshake = triggerRehandshake)
            current.planRefreshAtMs != null && (current.plan == null || planTimeMs() >= current.planRefreshAtMs) ->
                refresh(force = true, triggerAgentRehandshake = triggerRehandshake)
            awaitingReturn || current.checkoutPendingUntil != null || reservations.checkable(current.signIn) != null ->
                refresh(force = true, triggerAgentRehandshake = triggerRehandshake)
            else -> scope.launch { revalidateIdleAccount(current, resumed = true) }
        }
    }

    private suspend fun confirmedAccount(): SignInAccountInfo? =
        confirmedAccount(bridge.signInCall("status", PRODUCTION_ENV_JSON))

    private fun confirmedAccount(raw: String?): SignInAccountInfo? =
        decodedAccount(raw)?.takeUnless { it.retired() }

    private fun decodedAccount(raw: String?): SignInAccountInfo? {
        val status = SettingsJson.parseObject(raw) ?: return null
        if (status.bool("ok") == false || !status.str("error").isNullOrBlank()) return null
        return parseSignInStatus(status).takeIf {
            if (it.signedIn) !it.credentialId.isNullOrBlank() else isSignOutConfirmed(status)
        }
    }

    private suspend fun revalidateIdleAccount(
        snapshot: AccountBillingUiState,
        resumed: Boolean = false,
        offered: String? = null,
    ): Boolean {
        val previousRefresh = refreshJob
        if (!snapshot.loaded || snapshot.loading || previousRefresh?.isActive == true) return false
        while (true) {
            val idle = _state.first { it.busyAction == null }
            if (previousRefresh !== refreshJob || idle.loading || idle.signIn != snapshot.signIn) return false
            val action = actionJob
            val account = confirmedAccount() ?: return false
            if (previousRefresh !== refreshJob || _state.value.signIn != snapshot.signIn) return false
            if (action !== actionJob || _state.value.busyAction != null) continue
            if (idle === snapshot && bridge.residentSession.value == null &&
                (snapshot.signIn.sameAccount(account) || (!snapshot.isSignedIn && !account.signedIn))) {
                val review = offered?.let(::AgentStartReview) ?: ownerStartReview()
                _state.update {
                    if (it === snapshot && bridge.residentSession.value == null) it.copy(agentStartReview = review) else it
                }
            }
            if (snapshot.signIn.sameAccount(account)) {
                if (!resumed || reservations.checkable(account) == null) return _state.value === snapshot
                refresh(force = false, triggerAgentRehandshake = false, retryAccountChange = true, observedAccount = account)
                return false
            }
            if (!snapshot.isSignedIn && !account.signedIn) {
                _state.update { current ->
                    if (current === snapshot) current.copy(signIn = account) else current
                }
                return false
            }
            retireAccount(account)
            refresh(force = false, triggerAgentRehandshake = false, retryAccountChange = true, observedAccount = account)
            return false
        }
    }

    private fun retireAccount(account: SignInAccountInfo) {
        signInVisit = Any()
        pendingCheckout = null
        _state.value = AccountBillingUiState(
            loaded = true,
            busyAction = _state.value.busyAction,
            platformConnected = true,
            signIn = account,
            agentRecoveryStatus = if (account.signedIn) AgentRecoveryStatus.NEEDS_RETRY else AgentRecoveryStatus.SIGNED_OUT,
        )
    }

    private suspend fun matchesCheckoutOwner(checkout: Checkout): Boolean {
        val shown = _state.value.signIn
        return checkout.owner.sameAccount(shown) && matchesReviewedAccount(shown)
    }

    private fun checkableCheckout(owner: SignInAccountInfo): Checkout? = pendingCheckout?.takeIf {
        it.receipt != null && !it.awaitingPlan && !it.completed && it.owner.sameAccount(owner) &&
            reservations.active(owner, clockMs()) == it.hold
    }

    // spec/app/account/billing.md, "Story: Pay in the browser"; spec/app/account/billing.md, "Story: Keep billing to its sign-in"
    fun checkPayment(reviewed: AccountBillingUiState) {
        if (reviewed !== _state.value || !reviewed.canCheckPayment || actionJob?.isActive == true || billingReturnJob?.isActive == true) return
        val pending = pendingCheckout
        if (pending != null && pending.owner.sameAccount(reviewed.signIn) && clockMs() >= pending.deadline) {
            return expireCheckout(pending)
        }
        val checkout = checkableCheckout(reviewed.signIn) ?: return refresh()
        reconcileCheckout(checkout, consumeReturn = false, triggerAgentRehandshake = false)
    }

    private fun handleBillingReturned(eventPayload: String?, triggerAgentRehandshake: Boolean = false) {
        if (billingReturnJob?.isActive == true) return
        if (_state.value.awaitingBillingPageReturn) return
        val pending = pendingCheckout ?: return refresh()
        val receipt = pending.receipt
        if (eventPayload != null && (receipt == null || receipt.visit != BrowserVisit.OPEN ||
                SettingsJson.parseObject(eventPayload)?.str("session") != receipt.session)) return
        val opening = actionJob
        if ((receipt == null || receipt.visit == BrowserVisit.OPEN) && opening?.isActive == true) {
            scope.launch {
                opening.join()
                if (pendingCheckout === pending) handleBillingReturned(eventPayload, triggerAgentRehandshake)
            }
            return
        }
        if (receipt == null) {
            if (clockMs() >= pending.deadline) {
                expireCheckout(pending)
                return
            }
            refresh(force = triggerAgentRehandshake, triggerAgentRehandshake = triggerAgentRehandshake)
            return
        }
        val checkout = if (eventPayload == null) pending else pending.copy(receipt = receipt.copy(visit = BrowserVisit.RETURNED))
        pendingCheckout = checkout
        reconcileCheckout(checkout, receipt.visit != BrowserVisit.UNOPENED, triggerAgentRehandshake)
    }

    private fun reconcileCheckout(checkout: Checkout, consumeReturn: Boolean, triggerAgentRehandshake: Boolean) {
        _state.update { it.copy(hasPaymentReceipt = false) }
        billingReturnJob = scope.launch {
            if (consumeReturn) bridge.corePluginCall("AlphaDevice", "takeBillingReturn", "{}")
            refreshJob?.join()
            if (!checkout.awaitingPlan && pendingCheckout === checkout && matchesCheckoutOwner(checkout)) {
                confirmCheckout(checkout)
            }
            refreshJob?.join()
            refresh(force = triggerAgentRehandshake, triggerAgentRehandshake = triggerAgentRehandshake)
        }
    }

    private fun expireCheckout(checkout: Checkout) {
        billingReturnJob = scope.launch {
            reservations.update(checkout.hold)
            if (pendingCheckout !== checkout) return@launch
            pendingCheckout = null
            _state.update { it.copy(statusMessage = CHECKOUT_EXPIRED) }
            refresh()
        }
    }

    private suspend fun confirmCheckout(checkout: Checkout) {
        val receipt = checkout.receipt ?: return
        if (pendingCheckout !== checkout) return
        if (clockMs() >= checkout.deadline) {
            reservations.update(checkout.hold)
            if (pendingCheckout !== checkout) return
            pendingCheckout = null
            _state.update { it.copy(statusMessage = CHECKOUT_EXPIRED) }
            return
        }
        if (reservations.active(checkout.owner, clockMs()) != checkout.hold) return
        val reply = bridge.cloudRequest(
            method = "POST",
            path = PATH_SUBSCRIPTION_CHECKOUT_CONFIRM,
            bodyJson = SettingsJson.obj("sessionId" to SettingsJson.quote(receipt.session)),
            expectedCredentialId = checkout.owner.credentialId,
        )
        val sameOwner = matchesCheckoutOwner(checkout)
        if (pendingCheckout !== checkout) return
        if (!sameOwner) {
            pendingCheckout = checkout.copy(awaitingPlan = true)
            return
        }
        val answer = checkoutAnswer(reply)?.takeIf { it.command == receipt.command }
        val open = (answer as? CheckoutAnswer.Open)?.takeIf { it.session == receipt.session }
        val deadline = minOf(checkout.deadline, open?.expiresAt ?: checkout.deadline)
        val expired = answer is CheckoutAnswer.Expired || clockMs() >= deadline
        if (!reservations.update(checkout.hold, if (expired && answer !is CheckoutAnswer.Completed) null else deadline) ||
            pendingCheckout !== checkout) return
        pendingCheckout = when {
            answer is CheckoutAnswer.Completed -> checkout.copy(awaitingPlan = true, completed = true)
            expired -> null
            open != null -> checkout.copy(hold = checkout.hold.copy(deadline = deadline))
            else -> checkout.copy(awaitingPlan = true)
        }
        val message = when {
            answer is CheckoutAnswer.Completed -> "Subscription confirmed."
            receipt.visit == BrowserVisit.UNOPENED -> CHECKOUT_UNOPENED
            expired -> CHECKOUT_EXPIRED
            open != null -> "Payment is still pending."
            else -> CHECKOUT_UNCONFIRMED
        }
        _state.update { it.copy(statusMessage = message) }
    }

    fun close() {
        refreshJob?.cancel()
        actionJob?.cancel()
        unsubscribeEvents?.invoke()
        unsubscribeEvents = null
        scope.cancel()
    }

    fun clearFeedback() {
        _state.update {
            it.copy(
                billingManagementNotice = null,
                statusMessage = null,
                errorMessage = null,
                googleError = null,
            )
        }
    }

    fun refresh(force: Boolean = false, triggerAgentRehandshake: Boolean = false) =
        refresh(force, triggerAgentRehandshake, retryAccountChange = true)

    private fun refresh(
        force: Boolean,
        triggerAgentRehandshake: Boolean,
        retryAccountChange: Boolean,
        observedAccount: SignInAccountInfo? = null,
        requireSignInCheck: Boolean = false,
    ) {
        if (!force && refreshJob?.isActive == true) return
        if (force) {
            refreshJob?.cancel()
        }
        val visit = Any()
        billingVisit = visit
        _state.update { current ->
            current.copy(
                loading = true,
                agentStartReview = null,
                planSwitch = null,
                referral = null,
                errorMessage = null,
                googleError = null,
            )
        }
        val checking = pendingCheckout?.takeIf { it.awaitingPlan }
        refreshJob = scope.launch {
            reservations.restore()
            val observedCodes = reservations.changes.value.codes
            val signInRaw = if (observedAccount == null) readSignIn(retry = force && !_state.value.isSignedIn) else null
            val signInInfo = observedAccount ?: parseSignInStatus(signInRaw)
            if (signInInfo.retired()) {
                currentCoroutineContext().ensureActive()
                _state.update { it.copy(loading = false) }
                return@launch
            }
            if ((pendingCheckout != null || requireSignInCheck) && observedAccount == null && confirmedAccount(signInRaw) == null) {
                currentCoroutineContext().ensureActive()
                _state.value = AccountBillingUiState(loaded = true, errorMessage = "Could not verify the account. Refresh to check your plan.")
                return@launch
            }
            val pendingCode = reservations.checkable(signInInfo)
            val platformReachable = observedAccount != null || signInRaw != null || bridge.isPlatformConnected
            val savedGoogleConsent = if (signInInfo.signedIn && !signInInfo.credentialId.isNullOrBlank()) {
                parseAgentGoogleConsent(bridge.diagnosticsFactsJson())?.takeIf {
                    parseSignInStatus(bridge.signInCall("status", PRODUCTION_ENV_JSON)) == signInInfo
                }
            } else {
                null
            }

            val credentialChanged = signInInfo.signedIn &&
                (wasSignedOutBeforeLogin || lastSyncedAccount?.sameAccount(signInInfo) == false)
            val needsRehandshake = signInInfo.signedIn && (credentialChanged || triggerAgentRehandshake)

            if (credentialChanged || !signInInfo.signedIn) {
                pendingCheckout = null
                _state.update { current ->
                    current.copy(
                        profile = null,
                        plan = null,
                        offers = emptyList(),
                        invoices = emptyList(),
                        referral = null,
                        googleAccounts = emptyList(),
                        googleAccountsKnown = false,
                        awaitingGoogleReturn = false,
                        signIn = signInInfo,
                        emailSignIn = if (signInInfo.signedIn) EmailSignInFlowState() else current.emailSignIn,
                        codePending = reservations.blocksBilling(signInInfo),
                        checkedCode = null,
                        checkoutPendingUntil = null,
                        awaitingBillingPageReturn = false,
                        billingManagementNotice = null,
                        statusMessage = current.statusMessage.takeUnless { current.signIn.signedIn },
                        agentConnected = false,
                        residentOwner = null,
                        agentGmailChangesAllowed = false,
                        agentCalendarEditsAllowed = false,
                        agentDriveChangesAllowed = false,
                        agentRecoveryStatus = if (signInInfo.signedIn) AgentRecoveryStatus.RECONNECTING else AgentRecoveryStatus.SIGNED_OUT,
                        googleLeaseUpgradeNeeded = false,
                    )
                }
            }

            val handshake = when {
                !signInInfo.signedIn -> AgentHandshakeOutcome()
                needsRehandshake -> performAgentRehandshake(signInInfo)
                else -> probeAgentIdentity()
            }

            var profile: CloudUserProfile? = null
            var plan: BillingPlanSummary? = null
            var planRefreshAtMs: Long? = null
            var offers: List<PlanOfferItem> = emptyList()
            var invoices: List<BillingInvoiceItem> = emptyList()
            var referral: ReferralSummary? = null
            var googleAccounts: List<GoogleAccountLink> = emptyList()
            var refreshedGoogleAccounts = false
            var policyNotice: String? = null
            var leaseUpgradeNeeded = false
            var cloudSignedOut = false

            val shouldProbeUser = platformReachable && (signInInfo.signedIn ||
                (retiredCredential == null && observedAccount == null && signInRaw == null))
            if (shouldProbeUser) {
                val userReply = bridge.cloudRequest(
                    method = "GET",
                    path = PATH_USER,
                    expectedCredentialId = signInInfo.credentialId,
                )
                when {
                    userReply.isSuccess -> {
                        profile = parseCloudUser(userReply.body)
                    }
                    userReply.isPolicyDenied && signInInfo.signedIn -> {
                        policyNotice = CLOUD_POLICY_NOTICE
                    }
                    userReply.isUnauthorized -> {
                        if (pendingCheckout != null && userReply.status != 401) {
                            currentCoroutineContext().ensureActive()
                            _state.value = AccountBillingUiState(loaded = true, errorMessage = "Could not verify the account. Refresh to check your plan.")
                            return@launch
                        }
                        cloudSignedOut = true
                    }
                }

                val shouldReadCloudDetails = (signInInfo.signedIn || profile != null) &&
                    !cloudSignedOut &&
                    policyNotice == null

                if (shouldReadCloudDetails) {
                    val limitsReply = bridge.cloudRequest(
                        method = "GET",
                        path = PATH_BILLING_LIMITS,
                        expectedCredentialId = signInInfo.credentialId,
                    )
                    if (limitsReply.isSuccess) {
                        plan = parseBillingSnapshot(limitsReply.body, checkingCode = pendingCode != null)
                        planRefreshAtMs = plan?.let { freshnessDeadline(limitsReply.body, it, planTimeMs()) }
                        if (planRefreshAtMs != null && planTimeMs() >= planRefreshAtMs) plan = null
                    } else if (limitsReply.isPolicyDenied) {
                        policyNotice = CLOUD_POLICY_NOTICE
                    }

                    val plansReply = bridge.cloudRequest(
                        method = "GET",
                        path = PATH_SUBSCRIPTION_PLANS,
                    )
                    if (plansReply.isSuccess) {
                        offers = parsePlanOffers(plansReply.body)
                    }

                    val invoicesReply = bridge.cloudRequest(
                        method = "GET",
                        path = PATH_BILLING_INVOICES,
                        expectedCredentialId = signInInfo.credentialId,
                    )
                    if (invoicesReply.isSuccess) {
                        invoices = parseInvoices(invoicesReply.body)
                    }

                    if (accountPageVisible && billingVisit === visit && signInInfo.matchesCloudAccount(profile)) {
                        referralReadVisit = visit
                        val referralsReply = bridge.cloudRequest(
                            method = "GET",
                            path = PATH_REFERRALS,
                            expectedCredentialId = signInInfo.credentialId,
                        )
                        if (referralsReply.isSuccess) {
                            referral = parseReferral(referralsReply.body)?.takeIf { it.isActive }
                        }
                    }

                    val listing = calendarSync.withChanges(signInInfo) {
                        val fresh = readGoogleAccounts(signInInfo)
                        if (fresh.complete && fresh.links != null) {
                            calendarSync.reconcile(signInInfo, fresh.links) {
                                confirmedAccount()?.let { signInInfo.sameAccount(it) } == true
                            }
                        }
                        fresh
                    }
                    googleAccounts = listing.links.orEmpty()
                    refreshedGoogleAccounts = listing.links != null
                    leaseUpgradeNeeded = listing.leaseNeeded
                }
            }

            if (checking?.completed == true && pendingCheckout === checking && !cloudSignedOut &&
                checking.owner.sameAccount(signInInfo) && plan != null) {
                reservations.update(checking.hold)
            }
            val startReview = if (cloudSignedOut) null else ownerStartReview()
            val verified = if (signInInfo.signedIn && !cloudSignedOut) readSignIn() else null
            val confirmed = if (signInInfo.signedIn) confirmedAccount(verified) else observedAccount ?: confirmedAccount(signInRaw)
            currentCoroutineContext().ensureActive()
            val retired = confirmed != null && reservations.retireOtherCodes(confirmed, observedCodes)
            if (planRefreshAtMs != null && planTimeMs() >= planRefreshAtMs) plan = null
            val codeChecked = pendingCode != null && confirmed != null && signInInfo.sameAccount(confirmed) &&
                signInInfo.matchesCloudAccount(profile) && plan?.accountStatus == "active" && reservations.planChecked(pendingCode)
            val last = if (retired || codeChecked) readSignIn() else verified
            val changed = signInInfo.signedIn && !cloudSignedOut && !signInInfo.sameAccount(parseSignInStatus(last))
            currentCoroutineContext().ensureActive()
            if (changed) {
                _state.value = AccountBillingUiState(loaded = true, errorMessage = "Account changed. Refresh to check the current account.")
                if (retryAccountChange) refresh(force = true, triggerAgentRehandshake = false, retryAccountChange = false)
                return@launch
            }
            val resolvedSignIn = if (cloudSignedOut) {
                signInInfo.copy(signedIn = false, credentialId = null)
            } else {
                signInInfo
            }

            if (resolvedSignIn.signedIn) {
                if (checking != null && pendingCheckout === checking && checking.owner.sameAccount(resolvedSignIn) && plan != null) {
                    pendingCheckout = when {
                        !checking.completed -> checking.copy(owner = resolvedSignIn, awaitingPlan = false)
                        reservations.active(resolvedSignIn, clockMs()) == checking.hold -> checking
                        else -> null
                    }
                }
                lastSyncedAccount = resolvedSignIn
                wasSignedOutBeforeLogin = false
            } else {
                pendingCheckout = null
                lastSyncedAccount = null
                wasSignedOutBeforeLogin = true
            }

            _state.update { current ->
                val active = handshake.current()
                current.copy(
                    loaded = true,
                    loading = false,
                    platformConnected = platformReachable,
                    agentConnected = resolvedSignIn.signedIn && active.agentConnected,
                    agentStartReview = startReview?.takeIf { confirmed != null && bridge.residentSession.value == null },
                    agentRecoveryStatus = if (resolvedSignIn.signedIn) active.status else AgentRecoveryStatus.SIGNED_OUT,
                    residentOwner = active.owner.takeIf { resolvedSignIn.signedIn },
                    signIn = resolvedSignIn,
                    emailSignIn = if (resolvedSignIn.signedIn || profile != null) EmailSignInFlowState() else current.emailSignIn,
                    codePending = reservations.blocksBilling(resolvedSignIn),
                    checkedCode = reservations.checkedCode(resolvedSignIn),
                    statusMessage = when {
                        cloudSignedOut -> null
                        codeChecked -> CODE_UNKNOWN
                        else -> current.statusMessage
                    },
                    checkoutPendingUntil = reservations.active(resolvedSignIn, clockMs())?.deadline,
                    hasPaymentReceipt = checkableCheckout(resolvedSignIn) != null,
                    awaitingBillingPageReturn = current.awaitingBillingPageReturn && resolvedSignIn.sameAccount(current.signIn),
                    profile = if (cloudSignedOut) null else profile,
                    plan = if (cloudSignedOut) null else plan,
                    planRefreshAtMs = if (cloudSignedOut || !resolvedSignIn.signedIn) null else planRefreshAtMs,
                    offers = if (cloudSignedOut) emptyList() else offers,
                    invoices = if (cloudSignedOut) emptyList() else invoices,
                    referral = if (cloudSignedOut || billingVisit !== visit) null else referral,
                    googleAccounts = if (cloudSignedOut) emptyList() else googleAccounts,
                    googleAccountsKnown = !cloudSignedOut && resolvedSignIn.signedIn && refreshedGoogleAccounts,
                    awaitingGoogleReturn = if (cloudSignedOut || !resolvedSignIn.signedIn || refreshedGoogleAccounts) {
                        false
                    } else {
                        current.awaitingGoogleReturn
                    },
                    googleLeaseUpgradeNeeded = if (cloudSignedOut) false else leaseUpgradeNeeded,
                    agentGmailChangesAllowed = resolvedSignIn.signedIn && savedGoogleConsent?.gmail == true,
                    agentCalendarEditsAllowed = resolvedSignIn.signedIn && savedGoogleConsent?.calendar == true,
                    agentDriveChangesAllowed = resolvedSignIn.signedIn && savedGoogleConsent?.drive == true,
                    cloudPolicyNotice = if (cloudSignedOut || !resolvedSignIn.signedIn) null else policyNotice,
                )
            }
        }
    }

    fun openSignIn() {
        val current = _state.value.signIn
        when {
            current.googleEnabled -> startGoogleSignIn()
            current.emailEnabled -> openEmailSignInForm()
            else -> {
                _state.update {
                    it.copy(
                        awaitingSignInReturn = false,
                        errorMessage = "No Alpha Cloud sign-in method is available right now.",
                    )
                }
            }
        }
    }

    private fun SettingsJsonValue.Obj.failedGoogleSignIn(): Boolean =
        hasFailure() || ("ok" in entries && bool("ok") != true)

    fun startGoogleSignIn(resumeWelcome: (() -> Unit)? = null) {
        val shown = _state.value
        if (shown.isSignedIn || !shown.signIn.googleEnabled || shown.emailSignIn.busy || shown.emailSignIn.attemptId != null) return
        var session = bridge.residentSession.value
        val visit = signInVisit
        launchAction("google-sign-in") {
            if (visit !== signInVisit) return@launchAction
            _state.update { it.copy(awaitingSignInReturn = true) }
            val args = if (resumeWelcome != null) {
                SettingsJson.obj("environment" to SettingsJson.quote("production"), AlphaOobeContract.EXTRA_RESUME_RETURN to "true")
            } else PRODUCTION_ENV_JSON
            fun current(): Boolean {
                val now = _state.value
                val active = bridge.residentSession.value
                if (session == null) session = active
                return signInVisit === visit && !now.isSignedIn && now.signIn.sameIdentity(shown.signIn) &&
                    active === session
            }
            val raw = bridge.signInCall("startGoogle", args, ::current)
            val reply = SettingsJson.parseObject(raw)
            val err = reply?.str("error")
            val verdict = reply?.str("verdict")
            val attempt = reply?.integer("attempt")?.takeIf { it in 1L..Int.MAX_VALUE.toLong() }?.toInt()
            if (visit !== signInVisit) {
                if (reply != null && attempt != null && verdict == "factor-asked" && !reply.failedGoogleSignIn()) {
                    cancelClosedEmailAttempt(attempt, shown.signIn, session)
                }
                return@launchAction
            }
            when {
                reply == null && !current() -> _state.update { it.copy(awaitingSignInReturn = false) }
                reply == null || reply.failedGoogleSignIn() -> {
                    _state.update {
                        it.copy(
                            awaitingSignInReturn = false,
                            errorMessage = formatSignInFailure(err, reply?.str("message"), "Unable to start Google sign-in."),
                        )
                    }
                }
                verdict == "factor-asked" -> {
                    val current = _state.value
                    _state.update { it.copy(awaitingSignInReturn = false) }
                    if (current.isSignedIn || current.emailSignIn !== shown.emailSignIn ||
                        bridge.residentSession.value !== session) return@launchAction
                    if (attempt == null) {
                        _state.update { it.copy(errorMessage = "Restart Google sign-in to verify your account.") }
                        return@launchAction
                    }
                    emailSession = session
                    requestSecondFactor(EmailSignInFlowState(active = true, fromGoogle = true, attemptId = attempt), attempt, reply)
                    resumeWelcome?.invoke()
                }
                verdict == "ended" -> {
                    resumeWelcome?.invoke()
                    val problem = reply.str("problem")
                    _state.update {
                        it.copy(
                            awaitingSignInReturn = false,
                            errorMessage = formatSignInFailure(problem, reply.str("message"), "Google sign-in did not complete."),
                        )
                    }
                }
                verdict == "signed-in-as" || verdict == "account-confirmed" -> {
                    resumeWelcome?.invoke()
                    _state.update {
                        it.copy(
                            awaitingSignInReturn = false,
                            statusMessage = null,
                            errorMessage = null,
                        )
                    }
                    refresh(force = true, triggerAgentRehandshake = true)
                }
                else -> {
                    _state.update { it.copy(statusMessage = "Continue signing in with Google in your browser.") }
                    refresh(force = true, triggerAgentRehandshake = true)
                }
            }
        }
    }

    fun openEmailSignInForm() {
        _state.update {
            it.copy(
                emailSignIn = EmailSignInFlowState(active = true),
                errorMessage = null,
                statusMessage = null,
            )
        }
    }

    fun closeEmailSignInForm() {
        signInVisit = Any()
        val current = _state.value
        val session = emailSession
        _state.update {
            it.copy(
                awaitingSignInReturn = false,
                emailSignIn = EmailSignInFlowState(),
                googleVisitAbandoned = it.busyAction == "google-sign-in",
            )
        }
        current.emailSignIn.attemptId?.let { attempt ->
            scope.launch { cancelClosedEmailAttempt(attempt, current.signIn, session) }
        }
    }

    private suspend fun cancelClosedEmailAttempt(attempt: Int, owner: SignInAccountInfo, session: ResidentSession?) {
        fun canCancel() = _state.value.let {
            !it.emailSignIn.active && !it.isSignedIn && it.signIn.sameIdentity(owner) && bridge.residentSession.value === session
        }
        if (canCancel()) invokeSignInMethod("cancel", SettingsJson.obj("attempt" to attempt.toString()), ::canCancel)
    }

    private val EmailSignInFlowState.hasAttempt: Boolean get() = busy || attemptId != null

    private fun currentEmailAttempt(pending: EmailSignInFlowState): Boolean {
        val current = _state.value
        if (current.emailSignIn !== pending) return false
        if (!current.isSignedIn && bridge.residentSession.value === emailSession) return true
        _state.update { if (it.emailSignIn === pending) it.copy(emailSignIn = EmailSignInFlowState()) else it }
        return false
    }

    fun startEmailSignIn(rawEmail: String) {
        val shown = _state.value
        val owner = shown.signIn
        if (shown.isSignedIn || !owner.emailEnabled || shown.emailSignIn.busy || shown.emailSignIn.attemptId != null ||
            shown.busyAction == "google-sign-in") return
        val email = rawEmail.trim()
        if (!email.contains('@') || email.length < 5) {
            _state.update {
                it.copy(
                    emailSignIn = it.emailSignIn.copy(feedback = "Enter a valid email address."),
                )
            }
            return
        }
        val session = bridge.residentSession.value
        emailSession = session
        val pending = EmailSignInFlowState(active = true, email = email, busy = true)
        _state.update { it.copy(emailSignIn = pending) }
        scope.launch {
            if (!currentEmailAttempt(pending)) return@launch
            val payload = SettingsJson.obj(
                "email" to SettingsJson.quote(email),
                "environment" to SettingsJson.quote("production"),
            )
            val reply = invokeSignInMethod("startEmail", payload) { currentEmailAttempt(pending) }
            val err = reply?.str("error")
            val verdict = reply?.str("verdict")
            val attempt = reply?.takeIf {
                !it.hasFailure() && it.bool("ok") != false &&
                    (verdict == "code-on-its-way" || (verdict == null && it.bool("ok") == true))
            }?.integer("attempt")?.takeIf { it in 1L..Int.MAX_VALUE.toLong() }?.toInt()
            if (!currentEmailAttempt(pending)) {
                if (attempt != null) cancelClosedEmailAttempt(attempt, owner, session)
                return@launch
            }
            if (attempt != null) {
                _state.update {
                    it.copy(
                        emailSignIn = EmailSignInFlowState(
                            active = true,
                            email = email,
                            awaitingCode = true,
                            awaitingSecondFactor = false,
                            secondFactorMethod = null,
                            attemptId = attempt,
                            busy = false,
                            feedback = "Verification code sent to $email.",
                        ),
                    )
                }
            } else {
                val problem = reply?.str("problem") ?: err
                _state.update {
                    it.copy(
                        emailSignIn = it.emailSignIn.copy(
                            busy = false,
                            feedback = formatSignInFailure(problem, reply?.str("message"), "Could not send verification code."),
                        ),
                    )
                }
            }
        }
    }

    fun retrySmsCode() {
        val flow = _state.value.emailSignIn
        if (flow.busy || !flow.needsSmsDelivery) return
        val attempt = flow.attemptId ?: return
        requestSmsCode(flow, attempt)
    }

    private fun AccountBillingUiState.restartCode(flow: EmailSignInFlowState, feedback: String): AccountBillingUiState =
        if (flow.fromGoogle) copy(emailSignIn = EmailSignInFlowState(), errorMessage = "Restart Google sign-in to verify your account.")
        else copy(emailSignIn = EmailSignInFlowState(active = true, email = flow.email, feedback = feedback))

    private fun requestSecondFactor(flow: EmailSignInFlowState, attempt: Int, reply: SettingsJsonValue.Obj) {
        val factors = reply.arr("factors")?.strings().orEmpty()
        val factor = listOf("totp", "sms").firstOrNull { it in factors }
        if (factor == null) {
            _state.update { it.restartCode(flow, "Request a new verification code.") }
            return
        }
        val challenge = flow.copy(
            awaitingCode = factor == "totp",
            awaitingSecondFactor = true,
            secondFactorMethod = factor,
            busy = false,
            feedback = if (factor == "totp") "Enter your authenticator code." else null,
        )
        if (factor == "sms") requestSmsCode(challenge, attempt)
        else _state.update { it.copy(emailSignIn = challenge) }
    }

    private fun SettingsJsonValue.Obj.terminalSignInFailure(attempt: Int): String? {
        if ("attempt" in entries && integer("attempt") != attempt.toLong()) return null
        val reason = str("problem") ?: str("error")
        return when {
            reason == "invalid-input" -> "Request a new verification code."
            str("verdict") == "ended" || reason in setOf("expired", "cancelled", "too-many-attempts") ->
                formatSignInFailure(reason, str("message"), "Request a new verification code.")
            else -> null
        }
    }

    private fun requestSmsCode(flow: EmailSignInFlowState, attempt: Int) {
        val pending = flow.copy(busy = true, feedback = null)
        _state.update { it.copy(emailSignIn = pending) }
        scope.launch {
            if (!currentEmailAttempt(pending)) return@launch
            val reply = invokeSignInMethod("sendFactorCode", SettingsJson.obj("attempt" to attempt.toString())) {
                currentEmailAttempt(pending)
            }
            if (!currentEmailAttempt(pending)) return@launch
            val ended = reply?.terminalSignInFailure(attempt)
            val sent = reply != null && !reply.hasFailure() && reply.bool("ok") != false &&
                reply.integer("attempt") == attempt.toLong()
            _state.update {
                if (it.emailSignIn !== pending) return@update it
                if (ended != null) return@update it.restartCode(flow, ended)
                it.copy(
                    emailSignIn = pending.copy(
                        awaitingCode = sent,
                        busy = false,
                        feedback = if (sent) "Enter the code sent to your phone." else "Couldn’t send the SMS code. Try again.",
                    ),
                )
            }
        }
    }

    fun verifyEmailCode(rawCode: String) {
        val currentFlow = _state.value.emailSignIn
        if (currentFlow.busy || !currentFlow.awaitingCode) return
        if (rawCode.length != 6 || rawCode.any { it !in '0'..'9' }) {
            _state.update {
                it.copy(
                    emailSignIn = it.emailSignIn.copy(feedback = "Enter the 6-digit verification code."),
                )
            }
            return
        }
        val attempt = currentFlow.attemptId
        if (attempt == null) {
            _state.update {
                it.copy(
                    emailSignIn = it.emailSignIn.copy(
                        awaitingCode = false,
                        awaitingSecondFactor = false,
                        secondFactorMethod = null,
                        feedback = "Request a new verification code first.",
                    ),
                )
            }
            return
        }
        val pending = currentFlow.copy(busy = true, feedback = null)
        _state.update { it.copy(emailSignIn = pending) }
        scope.launch {
            if (!currentEmailAttempt(pending)) return@launch
            val secondFactor = currentFlow.secondFactorMethod?.takeIf { currentFlow.awaitingSecondFactor && it.isNotBlank() }
            val payload = if (secondFactor != null) {
                SettingsJson.obj(
                    "attempt" to attempt.toString(),
                    "code" to SettingsJson.quote(rawCode),
                    "method" to SettingsJson.quote(secondFactor),
                )
            } else {
                SettingsJson.obj(
                    "attempt" to attempt.toString(),
                    "code" to SettingsJson.quote(rawCode),
                )
            }
            val reply = invokeSignInMethod("verify", payload) { currentEmailAttempt(pending) }
            if (!currentEmailAttempt(pending)) return@launch
            val err = reply?.str("error")
            val verdict = reply?.str("verdict")
            val ended = reply?.terminalSignInFailure(attempt)
            when {
                ended != null -> _state.update { it.restartCode(currentFlow, ended) }
                reply == null || reply.hasFailure() || reply.bool("ok") == false ||
                    ("attempt" in reply.entries && reply.integer("attempt") != attempt.toLong()) -> {
                    _state.update {
                        it.copy(
                            emailSignIn = it.emailSignIn.copy(
                                busy = false,
                                feedback = formatSignInFailure(err, reply?.str("message"), "Verification code was not accepted."),
                            ),
                        )
                    }
                }
                verdict == "factor-asked" -> requestSecondFactor(currentFlow, attempt, reply)
                verdict == "try-again" -> {
                    val retryReason = reply.str("retry")
                    _state.update {
                        it.copy(
                            emailSignIn = it.emailSignIn.copy(
                                busy = false,
                                feedback = formatSignInFailure(retryReason, reply.str("message"), "Verification code was not accepted. Try again."),
                            ),
                        )
                    }
                }
                verdict == "signed-in-as" || verdict == "account-confirmed" -> {
                    _state.update {
                        it.copy(
                            emailSignIn = EmailSignInFlowState(),
                            awaitingSignInReturn = false,
                            statusMessage = null,
                            errorMessage = null,
                        )
                    }
                    refresh(force = true, triggerAgentRehandshake = true)
                }
                else -> _state.update {
                    it.copy(emailSignIn = currentFlow.copy(feedback = "Couldn’t confirm sign-in. Try again."))
                }
            }
        }
    }

    private suspend fun readSignIn(retry: Boolean = false): String? {
        val args = if (retry) """{"environment":"production","retry":true}""" else PRODUCTION_ENV_JSON
        return bridge.signInCall("status", args)
            ?: bridge.corePluginCall("ElizaSignIn", "status", args).result?.let { SettingsJson.encode(it) }
    }

    private fun SignInAccountInfo.sameIdentity(other: SignInAccountInfo): Boolean =
        signedIn == other.signedIn && credentialId == other.credentialId &&
            userId == other.userId && organizationId == other.organizationId

    private fun SignInAccountInfo.sameAccount(other: SignInAccountInfo): Boolean =
        signedIn && sameIdentity(other)

    private suspend fun matchesReviewedAccount(reviewed: SignInAccountInfo): Boolean {
        fun active() = _state.value.signIn == reviewed && !_state.value.loading
        if (!active()) return false
        val current = confirmedAccount() ?: return false
        if (!active()) return false
        if (reviewed.sameAccount(current)) return true
        retireAccount(current)
        return false
    }

    fun signOut(reviewed: SignInAccountInfo = _state.value.signIn) {
        if (!reviewed.signedIn || reviewed.credentialId.isNullOrBlank() ||
            reviewed != _state.value.signIn || _state.value.loading) return
        launchAction("sign-out") {
            if (!matchesReviewedAccount(reviewed)) {
                refresh(force = true)
                return@launchAction
            }
            val review = bridge.agentLifecycle("reviewSignOut:${reviewed.credentialId}")
            if (!matchesReviewedAccount(reviewed) || !review.isSuccess ||
                SettingsJson.parseObject(review.body)?.bool("reviewed") != true) {
                _state.update {
                    if (it.signIn != reviewed) it else it.copy(errorMessage = "Could not verify the account and stop Alpha. Review the account and try again.")
                }
                return@launchAction
            }
            val args = SettingsJson.obj(
                "environment" to SettingsJson.quote("production"),
                "expectedCredentialId" to SettingsJson.quote(reviewed.credentialId),
            )
            val reply = SettingsJson.parseObject(bridge.signInCall("signOut", args))
            if (isSignOutConfirmed(reply)) {
                fun replaced() = _state.value.signIn.let { it.signedIn && !it.sameAccount(reviewed) }
                retiredCredential = reviewed.credentialId
                if (!replaced()) {
                    refreshJob?.cancel()
                    billingVisit = Any()
                    lastSyncedAccount = null
                    wasSignedOutBeforeLogin = true
                    retireAccount(reviewed.copy(
                        signedIn = false, userId = null, organizationId = null, credentialId = null, keyExpiresAtMs = null,
                    ))
                }
                reservations.forgetCodes(reviewed)
                if (replaced()) return@launchAction
                bridge.setAgentGoogleConsentForAccount(reviewed.credentialId, false, false, false)
                val current = decodedAccount(bridge.signInCall("status", PRODUCTION_ENV_JSON))
                if (replaced()) return@launchAction
                if (current == null || (current.signedIn && !current.sameAccount(reviewed))) {
                    val replacement = current?.takeUnless { it.retired() }
                    if (replacement != null) retireAccount(replacement)
                    refresh(force = true, triggerAgentRehandshake = false, retryAccountChange = true,
                        observedAccount = replacement, requireSignInCheck = true)
                    return@launchAction
                }
                bridge.reconnectAgent()
                _state.update { it.copy(statusMessage = "Signed out of Alpha Cloud. Session tokens cleared.", errorMessage = null) }
                onSignOutCompleted()
            } else {
                matchesReviewedAccount(reviewed)
                _state.update {
                    if (it.signIn != reviewed) it else it.copy(errorMessage = "Sign-out could not be completed.")
                }
            }
        }
    }

    // spec/app/account/index.md, "Only the owner can start the agent from Account when a retry needs their decision"
    private suspend fun ownerStartReview(): AgentStartReview? {
        if (bridge.residentSession.value != null) return null
        val status = bridge.agentStatusJson()
        val ticket = if (status == null) bridge.agentStartReview?.value else SettingsJson.parseObject(status)?.str("agentStartReview")
        return ticket?.takeIf { it.isNotBlank() }?.let(::AgentStartReview)
    }

    fun startResidentAgent(reviewed: AccountBillingUiState, current: () -> Boolean) =
        resumeAgent(reviewed, current, null)

    // spec/app/account/records.md, "Story: Restart after a failure that kept records"
    fun reviewRecords(reviewed: AccountBillingUiState, current: () -> Boolean, open: (String) -> Unit) =
        resumeAgent(reviewed, current, open)

    private fun resumeAgent(reviewed: AccountBillingUiState, current: () -> Boolean, open: ((String) -> Unit)?) {
        val review = reviewed.agentStartReview ?: return
        if (review.restartRequired || review.records != (open != null)) return
        fun stillShown() = current() && !_state.value.loading && _state.value.agentStartReview === review &&
            _state.value.signIn == reviewed.signIn && bridge.residentSession.value == null
        if (!stillShown()) return
        launchAction("start-agent") {
            val account = confirmedAccount()
            if (!stillShown()) return@launchAction
            if (account == null || reviewed.signIn.signedIn != account.signedIn ||
                (account.signedIn && !reviewed.signIn.sameAccount(account))) {
                refresh(force = true)
                return@launchAction
            }
            if (open != null) {
                if (ownerStartReview()?.ticket != review.ticket || !stillShown()) {
                    refresh(force = true)
                    return@launchAction
                }
                runCatching { open(review.ticket) }.onFailure {
                    _state.update { it.copy(errorMessage = "Could not open the records review. Try again.") }
                }
                return@launchAction
            }
            val reply = bridge.agentLifecycle("startAccount:" + review.ticket + ":" + account.credentialId.orEmpty(), ::stillShown)
            if (reply.isSuccess && SettingsJson.parseObject(reply.body)?.bool("requested") == true) {
                bridge.reconnectAgent()
            }
            refresh(force = true)
        }
    }

    fun reconnectResidentAgent() {
        launchAction("reconnect-agent") {
            val reviewed = _state.value.signIn
            if (!matchesReviewedAccount(reviewed)) {
                refresh(force = true)
                return@launchAction
            }
            val handshake = performAgentRehandshake(reviewed)
            val review = ownerStartReview()
            if (!matchesReviewedAccount(reviewed)) {
                refresh(force = true)
                return@launchAction
            }
            val outcome = handshake.current()
            _state.update { current ->
                current.copy(
                    agentConnected = outcome.agentConnected,
                    agentStartReview = review?.takeIf { bridge.residentSession.value == null },
                    residentOwner = outcome.owner,
                    agentRecoveryStatus = outcome.status,
                    statusMessage = when (outcome.status) {
                        AgentRecoveryStatus.VERIFIED -> VERIFIED
                        AgentRecoveryStatus.CONNECTED_UNVERIFIED -> RECONNECTED
                        else -> null
                    },
                    errorMessage = if (review == null && outcome.status == AgentRecoveryStatus.NEEDS_RETRY) {
                        RECONNECT_FAILED
                    } else {
                        null
                    },
                )
            }
        }
    }

    private suspend fun offerStillAvailable(offer: PlanOfferItem): Boolean {
        val reply = bridge.cloudRequest(method = "GET", path = PATH_SUBSCRIPTION_PLANS)
        return reply.isSuccess && offer in parsePlanOffers(reply.body)
    }

    private fun finishPlanReview(message: String) {
        _state.update { it.copy(billingManagementNotice = message) }
        refresh()
    }

    fun chooseBillingPlan(planKey: String, reviewed: AccountBillingUiState = _state.value) {
        val plan = reviewed.plan ?: return
        val offer = reviewed.offers.singleOrNull { it.key == planKey } ?: return
        if (!reviewed.canChoosePlan(offer) || !_state.value.canChoosePlan(offer) ||
            plan != _state.value.plan || !beginBilling(reviewed)) return
        val startedAt = clockMs()
        val visit = billingVisit
        if (plan.planSource != "free") {
            val id = plan.subscriptionId ?: return
            val direction = if (planKey == "pro_monthly") SubscriptionControl.UPGRADE else SubscriptionControl.DOWNGRADE
            launchAction("review-$planKey", reviewed.signIn) {
                suspend fun current() = matchesReviewedAccount(reviewed.signIn) && billingVisit === visit &&
                    _state.value.plan == plan && offer in _state.value.offers
                if (!current()) return@launchAction
                val reply = bridge.cloudRequest(
                    method = "POST",
                    path = "/api/v1/subscriptions/${direction.wireName}/review",
                    bodyJson = SettingsJson.obj(
                        "targetPlanKey" to SettingsJson.quote(planKey),
                        "subscriptionId" to SettingsJson.quote(id),
                        "expectedSubscriptionRevision" to plan.subscriptionRevision.toString(),
                    ),
                    expectedCredentialId = reviewed.signIn.credentialId,
                )
                if (!current()) return@launchAction
                if (!reply.isSuccess) return@launchAction planRefused(reply, direction)
                val quote = switchQuote(reply.body, reviewed.signIn, plan, offer, direction, clockMs())
                    ?: return@launchAction finishPlanReview(REVIEW_AGAIN)
                _state.update { it.copy(planSwitch = quote) }
            }
            return
        }
        launchAction("checkout-$planKey", reviewed.signIn) {
            if (!matchesReviewedAccount(reviewed.signIn)) return@launchAction
            val available = offerStillAvailable(offer)
            if (!matchesReviewedAccount(reviewed.signIn) || billingVisit !== visit || _state.value.plan != plan) return@launchAction
            if (!available) return@launchAction finishPlanReview(REVIEW_AGAIN)
            val limits = bridge.cloudRequest(
                method = "GET",
                path = PATH_BILLING_LIMITS,
                expectedCredentialId = reviewed.signIn.credentialId,
            )
            if (!matchesReviewedAccount(reviewed.signIn) || billingVisit !== visit || _state.value.plan != plan) return@launchAction
            if (!limits.isSuccess || parseBillingSnapshot(limits.body) != plan) return@launchAction finishPlanReview(REVIEW_AGAIN)
            val key = idempotencyKeyProvider()
            val body = SettingsJson.obj(
                "planKey" to SettingsJson.quote(planKey),
                "idempotencyKey" to SettingsJson.quote(key),
                "presentation" to SettingsJson.quote("mobile"),
            )
            val headers = SettingsJson.obj("Idempotency-Key" to SettingsJson.quote(key))
            val hold = reservations.reserve(reviewed.signIn, clockMs(), startedAt + CHECKOUT_LIFE_MS)
                ?: return@launchAction finishPlanReview("Checkout could not start. Check your plan before trying again.")
            val reservation = Checkout(reviewed.signIn, hold)
            try {
                currentCoroutineContext().ensureActive()
                if (!matchesReviewedAccount(reviewed.signIn) || billingVisit !== visit || _state.value.plan != plan ||
                    offer !in _state.value.offers || reservations.active(reviewed.signIn, clockMs()) != hold) return@launchAction
                currentCoroutineContext().ensureActive()
                pendingCheckout = reservation
            } finally {
                if (pendingCheckout !== reservation) withContext(NonCancellable) { reservations.update(hold) }
            }
            val reply = bridge.cloudRequest(
                method = "POST",
                path = PATH_SUBSCRIPTION_CHECKOUT,
                headersJson = headers,
                bodyJson = body,
                expectedCredentialId = reviewed.signIn.credentialId,
            )
            val current = matchesReviewedAccount(reviewed.signIn)
            if (pendingCheckout !== reservation) return@launchAction
            if (clockMs() >= hold.deadline) return@launchAction expireCheckout(reservation)
            if (reservations.active(reviewed.signIn, clockMs()) != hold) return@launchAction
            val refused = reply.isPolicyDenied || reply.status in DECLINED ||
                reply.errorCode == "disconnected" || reply.errorCode == "body-too-large"
            if (refused) {
                reservations.update(hold)
                if (pendingCheckout !== reservation) return@launchAction
                pendingCheckout = null
                refresh()
                if (current) reportCloudFailure(reply, "Could not start subscription checkout.")
                return@launchAction
            }
            val answer = if (current && billingVisit === visit && _state.value.plan == plan) checkoutAnswer(reply) else null
            if (answer == null) {
                pendingCheckout = reservation.copy(awaitingPlan = true)
                _state.update { it.copy(statusMessage = CHECKOUT_UNCONFIRMED) }
                refresh()
                return@launchAction
            }
            val message = when (answer) {
                is CheckoutAnswer.Completed -> {
                    pendingCheckout = reservation.copy(awaitingPlan = true, completed = true)
                    null
                }
                is CheckoutAnswer.Expired -> CHECKOUT_EXPIRED
                is CheckoutAnswer.Open -> {
                    val deadline = minOf(answer.expiresAt, reservation.deadline)
                    if (clockMs() >= deadline) CHECKOUT_EXPIRED else {
                        if (!reservations.update(hold, deadline)) {
                            if (pendingCheckout === reservation) {
                                pendingCheckout = reservation.copy(awaitingPlan = true)
                                _state.update { it.copy(statusMessage = CHECKOUT_UNCONFIRMED) }
                                refresh()
                            }
                            return@launchAction
                        }
                        if (pendingCheckout !== reservation) return@launchAction
                        val receipt = CheckoutReceipt(answer.command, answer.session, BrowserVisit.OPEN)
                        val checkout = Checkout(reviewed.signIn, hold.copy(deadline = deadline), receipt)
                        pendingCheckout = checkout
                        val opened = openVerifiedUrl(answer.url) {
                            matchesReviewedAccount(reviewed.signIn) && pendingCheckout === checkout &&
                                billingVisit === visit && _state.value.plan == plan && clockMs() < deadline
                        }
                        if (pendingCheckout !== checkout) return@launchAction
                        if (!opened) pendingCheckout = checkout.copy(receipt = receipt.copy(visit = BrowserVisit.UNOPENED))
                        if (canOpenBilling(reviewed) && billingVisit === visit) {
                            _state.update {
                                it.copy(
                                    statusMessage = if (opened) "Opened checkout in browser." else CHECKOUT_UNOPENED,
                                    hasPaymentReceipt = opened && checkableCheckout(it.signIn) != null,
                                )
                            }
                        }
                        if (!opened) handleBillingReturned(null)
                        return@launchAction
                    }
                }
            }
            if (message == CHECKOUT_EXPIRED) {
                reservations.update(hold)
                if (pendingCheckout !== reservation) return@launchAction
                pendingCheckout = null
            }
            _state.update { it.copy(statusMessage = message) }
            refresh()
        }
    }

    fun openBillingPortal(reviewed: AccountBillingUiState = _state.value) {
        if (!reviewed.hasBillingCustomer || !_state.value.hasBillingCustomer || !beginBilling(reviewed)) return
        val visit = billingVisit
        launchAction("portal", reviewed.signIn) {
            if (!matchesReviewedAccount(reviewed.signIn)) return@launchAction
            val reply = bridge.cloudRequest(
                method = "POST",
                path = PATH_SUBSCRIPTION_PORTAL,
                bodyJson = "{}",
                expectedCredentialId = reviewed.signIn.credentialId,
            )
            if (!matchesReviewedAccount(reviewed.signIn) || !canOpenBilling(reviewed) ||
                !_state.value.hasBillingCustomer || billingVisit !== visit) return@launchAction
            if (!reply.isSuccess) {
                if (reply.status == 428 || isFreshSessionBillingRefusal(reply)) {
                    val latestInvoiceUrl = if (reply.status == 0 && reply.errorCode == "not-listed") {
                        reviewed.invoices.firstNotNullOfOrNull { it.hostedInvoiceUrl }
                    } else null
                    val opened = latestInvoiceUrl != null && openReviewedInvoice(reviewed, visit, latestInvoiceUrl)
                    if (!canOpenBilling(reviewed) || billingVisit !== visit) return@launchAction
                    if (opened) {
                        _state.update {
                            it.copy(
                                statusMessage = "Opened your latest Stripe invoice.",
                                billingManagementNotice = BILLING_PORTAL_INVOICE_FALLBACK_NOTICE,
                                errorMessage = null,
                            )
                        }
                    } else {
                        _state.update {
                            it.copy(
                                statusMessage = null,
                                billingManagementNotice = BILLING_PORTAL_UNAVAILABLE_NOTICE,
                                errorMessage = null,
                            )
                        }
                    }
                    refresh()
                    return@launchAction
                }
                refresh()
                reportCloudFailure(reply, "Could not open billing portal.")
                return@launchAction
            }
            val url = parseStripeBillingUrl(SettingsJson.parseObject(reply.body)?.str("url"))
                ?.takeIf { URI(it).host.equals("billing.stripe.com", ignoreCase = true) }
            openBillingPage(reviewed, visit, url, "Opened billing portal.", "Billing portal link is unavailable.")
        }
    }

    private suspend fun openBillingPage(
        reviewed: AccountBillingUiState, visit: Any, url: String?, success: String, failure: String,
    ) {
        _state.update { it.copy(awaitingBillingPageReturn = true) }
        val opened = url != null && openVerifiedUrl(url) {
            matchesReviewedAccount(reviewed.signIn) && _state.value.awaitingBillingPageReturn &&
                _state.value.hasBillingCustomer && _state.value.plan == reviewed.plan && billingVisit === visit
        }
        if (!_state.value.awaitingBillingPageReturn || _state.value.signIn != reviewed.signIn) return
        if (opened) {
            _state.update { it.copy(statusMessage = success) }
        } else {
            _state.update { it.copy(awaitingBillingPageReturn = false) }
            refresh()
            _state.update { it.copy(errorMessage = failure) }
        }
    }

    private fun beginBilling(reviewed: AccountBillingUiState): Boolean {
        if (!canOpenBilling(reviewed) || actionJob?.isActive == true || billingReturnJob?.isActive == true) return false
        if (reservations.active(reviewed.signIn, clockMs()) != null) return false
        val pending = pendingCheckout ?: return true
        if (clockMs() < pending.deadline) return false
        pendingCheckout = null
        return true
    }

    private fun canOpenBilling(reviewed: AccountBillingUiState): Boolean {
        val current = _state.value
        return !reservations.blocksBilling(reviewed.signIn) && current.planSwitch == null && !current.awaitingBillingPageReturn &&
            !reviewed.loading && !current.loading && reviewed.signIn.signedIn &&
            !reviewed.signIn.credentialId.isNullOrBlank() && reviewed.signIn == current.signIn
    }

    private suspend fun openReviewedInvoice(reviewed: AccountBillingUiState, visit: Any, url: String): Boolean {
        val invoice = reviewed.invoices.firstOrNull { it.hostedInvoiceUrl == url } ?: return false
        return openVerifiedUrl(url) {
            matchesReviewedAccount(reviewed.signIn) && billingVisit === visit && invoice in _state.value.invoices
        }
    }

    fun openInvoice(url: String, reviewed: AccountBillingUiState) {
        if (!beginBilling(reviewed)) return
        val visit = billingVisit
        launchAction("invoice", reviewed.signIn) {
            val opened = openReviewedInvoice(reviewed, visit, url)
            if (!canOpenBilling(reviewed) || billingVisit !== visit) return@launchAction
            if (opened) {
                _state.update { it.copy(statusMessage = "Opened invoice in browser.") }
            } else {
                _state.update { it.copy(errorMessage = "Could not open invoice link.") }
            }
        }
    }

    fun cancelSubscription(reviewed: AccountBillingUiState = _state.value) = changeSubscription(reviewed, SubscriptionControl.CANCEL)

    fun keepSubscription(reviewed: AccountBillingUiState = _state.value) = changeSubscription(reviewed, SubscriptionControl.KEEP)

    fun decidePlanSwitch(review: PlanSwitchReview, confirm: Boolean) {
        if (_state.value.planSwitch !== review) return
        _state.update { it.copy(planSwitch = null) }
        val state = _state.value
        if (!confirm || state.signIn != review.owner || state.plan != review.subscription || !state.canChoosePlan(review.offer)) return
        changeSubscription(state, review.direction, review)
    }

    private fun planRefused(reply: SettingsBrokerReply, action: SubscriptionControl) {
        val message = when {
            reply.isUnauthorized || reply.status == 428 || isFreshSessionBillingRefusal(reply) -> when (action) {
                SubscriptionControl.KEEP -> BILLING_KEEP_UNAVAILABLE_NOTICE
                SubscriptionControl.CANCEL -> BILLING_CANCEL_UNAVAILABLE_NOTICE
                else -> "Sign in again to change your plan."
            }
            reply.status in DECLINED -> CHANGE_DECLINED
            else -> CHANGE_UNCONFIRMED
        }
        finishPlanReview(message)
    }

    private fun changeSubscription(
        reviewed: AccountBillingUiState,
        action: SubscriptionControl,
        switch: PlanSwitchReview? = null,
    ) {
        val plan = reviewed.plan ?: return
        val subscriptionId = plan.subscriptionId ?: return
        val owner = reviewed.signIn
        val control = if (switch == null) action else SubscriptionControl.CANCEL
        val visit = billingVisit
        fun sameReview() = canOpenBilling(reviewed) && _state.value.plan == plan &&
            _state.value.availableSubscriptionControl == control && pendingCheckout == null && billingReturnJob?.isActive != true
        if (reviewed.availableSubscriptionControl != control || !beginBilling(reviewed) || !sameReview()) return
        launchAction("${action.wireName}-subscription", reviewed.signIn) {
            suspend fun current() = matchesReviewedAccount(owner) && sameReview()
            if (!current() || billingVisit !== visit) return@launchAction
            val quoteId = when {
                switch != null -> {
                    if (clockMs() >= switch.expiresAt) return@launchAction finishPlanReview(REVIEW_AGAIN)
                    val available = offerStillAvailable(switch.offer)
                    if (!current() || billingVisit !== visit) return@launchAction
                    if (!available || clockMs() >= switch.expiresAt) return@launchAction finishPlanReview(REVIEW_AGAIN)
                    switch.quoteId
                }
                action == SubscriptionControl.KEEP -> {
                    val review = bridge.cloudRequest(
                        method = "GET",
                        path = PATH_SUBSCRIPTION_CANCEL_UNDO_REVIEW,
                        expectedCredentialId = owner.credentialId,
                    )
                    if (!current() || billingVisit !== visit) return@launchAction
                    if (!review.isSuccess) return@launchAction planRefused(review, action)
                    renewalQuote(review.body, plan, clockMs())
                        ?: return@launchAction finishPlanReview("Renewal details changed. Review your plan again.")
                }
                else -> null
            }
            val path = when (action) {
                SubscriptionControl.CANCEL -> PATH_SUBSCRIPTION_CANCEL
                SubscriptionControl.KEEP -> PATH_SUBSCRIPTION_CANCEL_UNDO
                else -> "/api/v1/subscriptions/${action.wireName}/confirm"
            }
            val key = idempotencyKeyProvider()
            val reply = bridge.cloudRequest(
                method = "POST",
                path = path,
                bodyJson = SettingsJson.obj(
                    "subscriptionId" to if (switch == null) SettingsJson.quote(subscriptionId) else null,
                    "expectedSubscriptionRevision" to plan.subscriptionRevision.toString(),
                    "idempotencyKey" to SettingsJson.quote(key),
                    "quoteId" to quoteId?.let(SettingsJson::quote),
                ),
                expectedCredentialId = owner.credentialId,
            )
            if (!current()) {
                if (_state.value.signIn == owner) refresh(force = true)
                return@launchAction
            }
            if (!reply.isSuccess) return@launchAction planRefused(reply, action)
            val command = commandResult(reply.body, action, owner, plan, key)
            val message = when (command?.status) {
                "succeeded" -> when (action) {
                    SubscriptionControl.KEEP -> "Subscription renewal restored."
                    SubscriptionControl.CANCEL -> "Subscription will end at the close of the current period."
                    SubscriptionControl.UPGRADE -> "Your plan was upgraded."
                    SubscriptionControl.DOWNGRADE -> "Your plan will change at renewal."
                }
                "awaiting_payment" -> {
                    if (action != SubscriptionControl.UPGRADE || billingVisit !== visit) {
                        return@launchAction finishPlanReview(CHANGE_UNCONFIRMED)
                    }
                    val payment = bridge.cloudRequest(
                        method = "POST",
                        path = "/api/v1/subscriptions/upgrade/${command.id}/payment",
                        bodyJson = "{}",
                        expectedCredentialId = owner.credentialId,
                    )
                    if (!current()) return@launchAction
                    if (billingVisit !== visit) return@launchAction finishPlanReview(CHANGE_UNCONFIRMED)
                    val url = if (payment.isSuccess) invoicePage(SettingsJson.parseObject(payment.body)?.str("url")) else null
                    return@launchAction openBillingPage(reviewed, visit, url,
                        "Finish payment in your browser.", "Could not open the payment page. Checking your plan.")
                }
                "rejected" -> CHANGE_DECLINED
                "dispatched" -> "Your plan change is pending. Checking your plan."
                else -> CHANGE_UNCONFIRMED
            }
            _state.update { it.copy(statusMessage = message) }
            refresh()
        }
    }

    // spec/app/account/codes.md, "Story: Keep codes to their sign-in"
    private suspend fun codeOwnerCurrent(reviewed: AccountBillingUiState, visit: Any, current: () -> Boolean): Boolean {
        fun present() = visit === billingVisit && current() && _state.value.signIn == reviewed.signIn
        if (!present()) return false
        val verified = matchesReviewedAccount(reviewed.signIn)
        currentCoroutineContext().ensureActive()
        if (!present()) return false
        if (!verified) {
            _state.update { it.copy(referral = null, errorMessage = "Could not verify this account. Refresh to check.") }
        }
        return verified
    }

    // spec/app/account/codes.md, "Story: Share or apply a referral"
    internal fun useReferral(reviewed: AccountBillingUiState, current: () -> Boolean, deliver: (String) -> Boolean) {
        val referral = reviewed.referral?.takeIf { it.isActive } ?: return
        if (!current() || !reviewed.canUseCodes || reviewed !== _state.value) return
        val visit = billingVisit
        launchAction("share-referral") {
            if (!codeOwnerCurrent(reviewed, visit, current) || _state.value.referral !== referral) return@launchAction
            if (!runCatching { deliver(referral.code) }.getOrDefault(false)) {
                _state.update { it.copy(errorMessage = "Could not copy or share this referral code.") }
            }
        }
    }

    // spec/app/account/codes.md, "Story: Redeem a code"
    fun redeemCode(rawCode: String, reviewed: AccountBillingUiState, current: () -> Boolean) =
        submitCode(normalizeCode(rawCode), reviewed, current, redeem = true)

    fun applyReferralCode(rawCode: String, reviewed: AccountBillingUiState, current: () -> Boolean) =
        submitCode(trimReferral(rawCode), reviewed, current, redeem = false)

    private fun submitCode(code: String, reviewed: AccountBillingUiState, current: () -> Boolean, redeem: Boolean) {
        if (!current() || reviewed !== _state.value || !reviewed.canSubmitCode || !beginBilling(reviewed)) return
        if (code.isEmpty() || code.length > 100) {
            _state.update { it.copy(errorMessage = "Enter a code of up to 100 characters.") }
            return
        }
        val visit = billingVisit
        launchAction(if (redeem) "redeem-code" else "apply-referral") {
            if (!codeOwnerCurrent(reviewed, visit, current)) return@launchAction
            val receipt = reservations.reserveCode(reviewed.signIn, code.uppercase(Locale.ROOT), clockMs())
            if (receipt == null) {
                if (codeOwnerCurrent(reviewed, visit, current)) {
                    _state.update { it.copy(errorMessage = "Code not sent. Check your plan and any earlier submission.") }
                }
                return@launchAction
            }
            var known = true
            val outcome = try {
                currentCoroutineContext().ensureActive()
                if (!codeOwnerCurrent(reviewed, visit, current) || !reservations.holdsCode(receipt)) return@launchAction
                known = false
                val reply = try {
                    sendCode(code, redeem, requireNotNull(reviewed.signIn.credentialId))
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                    SettingsBrokerReply()
                }
                if (!codeOwnerCurrent(reviewed, visit, current) || !reservations.holdsCode(receipt)) return@launchAction
                codeOutcome(reply, redeem, clockMs()).also { known = it != CodeOutcome.UNKNOWN }
            } finally {
                withContext(NonCancellable) { reservations.finishCode(receipt, known) }
            }
            if (!codeOwnerCurrent(reviewed, visit, current)) return@launchAction
            if (outcome.refreshPlan) {
                _state.update { it.copy(statusMessage = outcome.message) }
                refresh()
            } else {
                _state.update { it.copy(errorMessage = outcome.message) }
            }
        }
    }

    private enum class CodeOutcome(val message: String, val refreshPlan: Boolean = false) {
        REDEEMED("Code redeemed.", true),
        APPLIED("Referral code applied.", true),
        REFUSED("Code could not be redeemed."),
        REFERRAL_REFUSED("Referral code could not be applied."),
        INVALID("Invalid referral code."),
        USED("A referral code was already applied."),
        UNKNOWN(CODE_UNKNOWN, true),
    }

    private suspend fun sendCode(code: String, redeem: Boolean, credential: String): SettingsBrokerReply {
        if (!redeem) return bridge.cloudRequest(
            method = "POST",
            path = PATH_REFERRALS_APPLY,
            bodyJson = SettingsJson.obj("code" to SettingsJson.quote(code)),
            expectedCredentialId = credential,
        )
        val key = idempotencyKeyProvider()
        return bridge.cloudRequest(
            method = "POST",
            path = PATH_SUBSCRIPTION_REDEEM,
            headersJson = SettingsJson.obj("Idempotency-Key" to SettingsJson.quote(key)),
            bodyJson = SettingsJson.obj(
                "code" to SettingsJson.quote(code),
                "idempotencyKey" to SettingsJson.quote(key),
            ),
            expectedCredentialId = credential,
        )
    }

    // spec/app/account/google.md, "Story: Keep Google to its sign-in"
    private suspend fun googleVisitCurrent(reviewed: SignInAccountInfo, visit: Any, current: () -> Boolean): Boolean {
        if (billingVisit !== visit || !current()) return false
        val verified = matchesReviewedAccount(reviewed)
        if (billingVisit !== visit || !current()) return false
        if (!verified) refresh(force = true)
        return verified
    }

    fun connectGoogleAccount(
        drive: GoogleDriveAccess? = null,
        reviewed: SignInAccountInfo = _state.value.signIn,
        current: () -> Boolean = { true },
    ) {
        if (!current() || reviewed != _state.value.signIn || !_state.value.canConnectGoogle) return
        val visit = billingVisit
        launchAction("connect-google") {
            if (!googleVisitCurrent(reviewed, visit, current)) return@launchAction
            val capabilities = when (drive) {
                null -> DEFAULT_GOOGLE_CAPABILITIES
                GoogleDriveAccess.READ -> listOf("google.basic_identity", "google.drive.read")
                GoogleDriveAccess.MANAGE -> listOf("google.basic_identity", "google.drive.read", "google.drive.write")
            }
            val redirectUrl = AlphaGoogleConnect.newReturnUrl()
            val body = SettingsJson.obj(
                "capabilities" to SettingsJson.stringArray(capabilities),
                "redirectUrl" to SettingsJson.quote(redirectUrl),
            )
            val reply = bridge.cloudRequest(
                method = "POST",
                path = PATH_GOOGLE_CONNECT_INITIATE,
                bodyJson = body,
                expectedCredentialId = null,
            )
            if (!googleVisitCurrent(reviewed, visit, current)) return@launchAction
            val step = if (drive == null) GoogleStep.MAIL else GoogleStep.DRIVE
            if (!reply.isSuccess) {
                _state.update { it.copy(googleError = googleFailure(step, reply)) }
                return@launchAction
            }
            val rawAuthUrl = SettingsJson.parseObject(reply.body)?.str("authUrl")
            val verifiedGoogleUrl = parseGoogleAuthUrl(rawAuthUrl)
            if (verifiedGoogleUrl != null) {
                _state.update { it.copy(awaitingGoogleReturn = true) }
                val opened = openVerifiedUrl(verifiedGoogleUrl) {
                    _state.value.awaitingGoogleReturn && googleVisitCurrent(reviewed, visit, current)
                }
                if (opened) return@launchAction
                if (_state.value.signIn != reviewed || !_state.value.awaitingGoogleReturn) return@launchAction
                _state.update { it.copy(awaitingGoogleReturn = false) }
            }
            if (billingVisit === visit && current()) {
                _state.update { it.copy(googleError = GoogleActionError(step, "Couldn’t open Google sign-in. Try again.")) }
            }
        }
    }

    fun upgradeGoogleMailLease(reviewed: SignInAccountInfo = _state.value.signIn, current: () -> Boolean = { true }) {
        val shown = _state.value
        if (!current() || reviewed != shown.signIn || !shown.canEditGoogle || !shown.googleLeaseUpgradeNeeded) return
        val visit = billingVisit
        launchAction("google-mail-lease") {
            if (!googleVisitCurrent(reviewed, visit, current)) return@launchAction
            val reply = SettingsJson.parseObject(bridge.signInCall("upgradeMailLease", PRODUCTION_ENV_JSON))
            if (billingVisit !== visit || _state.value.signIn != reviewed) return@launchAction
            if (reply?.str("verdict") == "signed-in-as" && !reply.hasFailure() && reply.bool("ok") != false) {
                refresh()
            } else if (googleVisitCurrent(reviewed, visit, current)) {
                _state.update {
                    it.copy(googleError = GoogleActionError(GoogleStep.VERIFY, "Couldn’t verify your Alpha sign-in. Try again."))
                }
            }
        }
    }

    private data class GoogleListing(
        val links: List<GoogleAccountLink>? = null,
        val complete: Boolean = false,
        val leaseNeeded: Boolean = false,
    )

    // spec/app/account/google.md, "The accounts are read again on the owner's request, one read at a time, and only the newest read is taken"
    private suspend fun readGoogleAccounts(owner: SignInAccountInfo): GoogleListing {
        val id = owner.credentialId?.takeIf { owner.signedIn && it.isNotBlank() } ?: return GoogleListing()
        val reply = bridge.cloudRequest(method = "GET", path = PATH_GOOGLE_ACCOUNTS, expectedCredentialId = id)
        if (isMailLeaseRefusal(reply)) return GoogleListing(leaseNeeded = true)
        val links = if (reply.isSuccess) googleList(reply.body) else null
        if (!links.isNullOrEmpty()) return GoogleListing(links, complete = true)
        if (links == null && reply.status != 404) return GoogleListing()
        val fallback = bridge.cloudRequest(method = "GET", path = PATH_GOOGLE_STATUS, expectedCredentialId = id)
        val single = if (fallback.isSuccess) parseGoogleSingleStatus(fallback.body) else emptyList()
        if (single.isNotEmpty()) return GoogleListing(single)
        if (links != null) return GoogleListing(links, complete = true)
        val status = SettingsJson.parseObject(fallback.body)
        if (fallback.isSuccess && status != null && !status.hasFailure() &&
            (status.obj("data") ?: status).bool("connected") == false
        ) return GoogleListing(emptyList())
        return GoogleListing(leaseNeeded = isMailLeaseRefusal(fallback))
    }

    // spec/app/account/google.md, "Story: Disconnect a Google account"
    fun disconnectGoogleAccount(
        grantId: String,
        reviewed: AccountBillingUiState = _state.value,
        current: () -> Boolean = { true },
    ) {
        val shown = _state.value
        if (!current() || !shown.canConnectGoogle || reviewed.signIn != shown.signIn ||
            reviewed.googleAccounts !== shown.googleAccounts
        ) return
        val selected = shown.googleAccounts.singleOrNull { it.grantId == grantId } ?: return
        if (!selected.canDisconnect) return
        val visit = billingVisit
        launchAction("disconnect-google") {
            calendarSync.withChanges(reviewed.signIn) {
                if (!googleVisitCurrent(reviewed.signIn, visit, current)) return@withChanges
                val before = readGoogleAccounts(reviewed.signIn)
                if (!googleVisitCurrent(reviewed.signIn, visit, current)) return@withChanges
                if (before.links != reviewed.googleAccounts) {
                    _state.update {
                        it.copy(
                            googleAccounts = before.links ?: it.googleAccounts,
                            googleAccountsKnown = before.links != null,
                            googleLeaseUpgradeNeeded = before.leaseNeeded,
                            errorMessage = "Check your Google accounts before disconnecting.",
                        )
                    }
                    return@withChanges
                }
                suspend fun active() = googleVisitCurrent(reviewed.signIn, visit, current)
                if (before.complete) {
                    calendarSync.reconcile(reviewed.signIn, reviewed.googleAccounts, selected, ::active)
                    if (!active()) return@withChanges
                }
                calendarSync.pause(reviewed.signIn, selected, ::active)
                if (!active()) return@withChanges
                val reply = bridge.cloudRequest(
                    method = "POST",
                    path = PATH_GOOGLE_DISCONNECT,
                    bodyJson = SettingsJson.obj("grantId" to SettingsJson.quote(grantId)),
                    expectedCredentialId = reviewed.signIn.credentialId,
                )
                if (!googleVisitCurrent(reviewed.signIn, visit, current)) return@withChanges
                val after = readGoogleAccounts(reviewed.signIn)
                if (!googleVisitCurrent(reviewed.signIn, visit, current)) return@withChanges
                if (after.complete && after.links != null) {
                    calendarSync.reconcile(reviewed.signIn, after.links, current = ::active)
                    if (!active()) return@withChanges
                }
                val stillConnected = after.links?.any { it.grantId == grantId } == true
                val disconnected = after.complete && !stillConnected
                _state.update {
                    it.copy(
                        googleAccounts = after.links ?: it.googleAccounts,
                        googleAccountsKnown = after.links != null,
                        googleLeaseUpgradeNeeded = after.leaseNeeded,
                        statusMessage = if (disconnected) "Google account disconnected." else null,
                        googleError = when {
                            disconnected -> null
                            stillConnected -> GoogleActionError(GoogleStep.DISCONNECT, "This Google account is still connected.", grantId)
                            else -> googleFailure(GoogleStep.DISCONNECT, reply, grantId)
                        },
                        errorMessage = if (!disconnected && after.links?.isEmpty() == true) {
                            "Couldn’t confirm disconnection. Refresh your accounts."
                        } else null,
                    )
                }
            }
        }
    }

    fun updateAgentGoogleConsent(
        gmailChanges: Boolean,
        calendarEdits: Boolean,
        driveChanges: Boolean = _state.value.agentDriveChangesAllowed,
        reviewed: SignInAccountInfo = _state.value.signIn,
    ) {
        if (!reviewed.signedIn || reviewed.credentialId.isNullOrBlank() || reviewed != _state.value.signIn) return
        launchAction("google-consent") {
            if (!matchesReviewedAccount(reviewed)) {
                refresh(force = true)
                return@launchAction
            }
            val saved = bridge.setAgentGoogleConsentForAccount(reviewed.credentialId, gmailChanges, calendarEdits, driveChanges)
            if (!matchesReviewedAccount(reviewed)) {
                refresh(force = true)
                return@launchAction
            }
            if (saved) {
                _state.update {
                    it.copy(
                        agentGmailChangesAllowed = gmailChanges,
                        agentCalendarEditsAllowed = calendarEdits,
                        agentDriveChangesAllowed = driveChanges,
                        statusMessage = "Updated Google write permissions.",
                    )
                }
            } else {
                _state.update {
                    it.copy(googleError = GoogleActionError(GoogleStep.CONSENT, "Couldn’t save Alpha permissions. Try again."))
                }
            }
        }
    }

    private data class AgentHandshakeOutcome(
        val session: ResidentSession? = null,
        val owner: ResidentOwnerInfo? = null,
    ) {
        val agentConnected get() = session != null
        val status get() = when {
            session == null -> AgentRecoveryStatus.NEEDS_RETRY
            owner == null -> AgentRecoveryStatus.CONNECTED_UNVERIFIED
            else -> AgentRecoveryStatus.VERIFIED
        }
    }

    private fun AgentHandshakeOutcome.current() =
        if (session === bridge.residentSession.value) this else AgentHandshakeOutcome()

    private suspend fun performAgentRehandshake(reviewed: SignInAccountInfo): AgentHandshakeOutcome {
        _state.update { it.copy(agentConnected = false, residentOwner = null, agentRecoveryStatus = AgentRecoveryStatus.RECONNECTING) }
        bridge.reconnectAgent()
        val credential = reviewed.credentialId?.takeIf { it.isNotBlank() } ?: return AgentHandshakeOutcome()
        bridge.agentLifecycle("ensureAccount:$credential")
        var lastOutcome = AgentHandshakeOutcome()
        for (attempt in 0 until AGENT_REHANDSHAKE_ATTEMPTS) {
            lastOutcome = probeAgentIdentity()
            if (lastOutcome.status == AgentRecoveryStatus.VERIFIED) {
                return lastOutcome
            }
            if (lastOutcome.status == AgentRecoveryStatus.CONNECTED_UNVERIFIED && attempt >= 1) {
                return lastOutcome
            }
            if (attempt + 1 < AGENT_REHANDSHAKE_ATTEMPTS && retryDelayMs > 0L) {
                delay(retryDelayMs)
            }
        }
        return lastOutcome
    }

    private suspend fun probeAgentIdentity(): AgentHandshakeOutcome {
        val session = bridge.residentSession.value ?: return AgentHandshakeOutcome()
        val me = bridge.agentRequest(session, "GET", PATH_AUTH_ME)
        if (session !== bridge.residentSession.value) return AgentHandshakeOutcome()
        if (me.isSuccess) return AgentHandshakeOutcome(session, parseResidentOwner(me.body))
        val status = bridge.agentRequest(session, "GET", PATH_AGENT_STATUS)
        return if (status.isSuccess) AgentHandshakeOutcome(session).current() else AgentHandshakeOutcome()
    }

    private fun launchAction(actionName: String, billing: SignInAccountInfo? = null, block: suspend () -> Unit) {
        if (actionJob?.isActive == true) return
        _state.update {
            it.copy(
                busyAction = actionName,
                googleVisitAbandoned = false,
                googleError = null,
                planSwitch = null,
                billingManagementNotice = null,
                errorMessage = null,
                statusMessage = null,
            )
        }
        actionJob = scope.launch {
            var admitted = false
            try {
                admitted = billing == null || reservations.enterBilling(billing)
                if (admitted) block()
            } finally {
                if (billing != null && admitted) withContext(NonCancellable) { reservations.leaveBilling(billing) }
                _state.update { it.copy(busyAction = null, googleVisitAbandoned = false, codePending = reservations.blocksBilling(it.signIn)) }
            }
        }
    }

    private suspend fun invokeSignInMethod(
        method: String,
        argsJson: String,
        canFallback: () -> Boolean = { true },
    ): SettingsJsonValue.Obj? {
        val directRaw = bridge.signInCall(method, argsJson)
        val direct = SettingsJson.parseObject(directRaw)
        if (direct != null && direct.str("error") != "rejected") {
            return direct
        }
        if (!canFallback()) return null
        val pluginReply = bridge.corePluginCall("ElizaSignIn", method, argsJson)
        if (pluginReply.ok) {
            return pluginReply.result ?: SettingsJsonValue.Obj(mapOf("ok" to SettingsJsonValue.Bool(true)))
        }
        if (pluginReply.errorMessage != null) {
            return SettingsJsonValue.Obj(
                mapOf(
                    "ok" to SettingsJsonValue.Bool(false),
                    "error" to SettingsJsonValue.Str(pluginReply.errorCode ?: "error"),
                    "message" to SettingsJsonValue.Str(pluginReply.errorMessage),
                ),
            )
        }
        return direct
    }

    private suspend fun openVerifiedUrl(url: String, current: suspend () -> Boolean): Boolean {
        val trimmed = url.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true) || !current()) return false
        val coreOpened = bridge.corePluginCall(
            pluginName = "ElizaCloud",
            method = "openExternal",
            argsJson = SettingsJson.obj(
                "url" to SettingsJson.quote(trimmed),
                "environment" to SettingsJson.quote("production"),
            ),
        )
        if (coreOpened.ok && coreOpened.result?.bool("opened") == true) {
            return true
        }
        return current() && bridge.openExternalUrl(trimmed)
    }

    private fun reportCloudFailure(reply: SettingsBrokerReply, fallback: String) {
        val message = when {
            reply.isPolicyDenied -> CLOUD_POLICY_NOTICE
            reply.isUnauthorized -> "Your Alpha Cloud session expired. Sign in again to continue."
            else -> fallback
        }
        _state.update { it.copy(errorMessage = message) }
    }

    companion object {
        private const val CODE_UNKNOWN = "Could not confirm the code. Check your plan. Alpha will not send that code again."

        private val DECLINED = setOf(400, 401, 402, 403, 404, 405, 406, 409, 410, 411, 412, 413, 414, 415, 416, 417, 422, 426, 428, 431, 451)
        private const val REVIEW_AGAIN = "The offer changed or expired. Review your plan again."
        private const val CHANGE_UNCONFIRMED = "Could not confirm the plan change. Checking your plan."
        private const val CHANGE_DECLINED = "Your plan change was declined. Review your plan before trying again."

        private fun switchQuote(
            raw: String, owner: SignInAccountInfo, plan: BillingPlanSummary, offer: PlanOfferItem,
            direction: SubscriptionControl, now: Long,
        ): PlanSwitchReview? {
            val body = SettingsJson.parseObject(raw) ?: return null
            val id = body.str("quoteId")?.takeIf { it.isNotBlank() && it.length <= 128 } ?: return null
            val review = body.obj("review") ?: return null
            val end = plan.subscriptionPeriodEndMs ?: return null
            val expires = review.integer("expiresAt") ?: return null
            val effective = review.integer("effectiveAt") ?: return null
            val due = review.obj("dueNow")?.integer("amountDueCents") ?: return null
            val monthly = review.obj("recurringEstimate")?.integer("amountDueCents") ?: return null
            if (review.str("kind") != "${direction.wireName}_estimate" || review.str("targetPlanKey") != offer.key ||
                expires <= now || expires > end || due > Int.MAX_VALUE || monthly != offer.amountCents.toLong()) return null
            if (direction == SubscriptionControl.DOWNGRADE) {
                if (due != 0L || effective != end) return null
            } else if (effective >= expires) return null
            return PlanSwitchReview(owner, plan, offer, direction, id, effective, expires, due.toInt())
        }

        private fun renewalQuote(raw: String, plan: BillingPlanSummary, now: Long): String? {
            val quote = SettingsJson.parseObject(raw) ?: return null
            val end = plan.subscriptionPeriodEndMs ?: return null
            val expires = quote.integer("expiresAt") ?: return null
            if (quote.str("kind") != "renewal_estimate" || quote.str("subscriptionId") != plan.subscriptionId ||
                quote.integer("expectedSubscriptionRevision") != plan.subscriptionRevision ||
                quote.str("planKey") != plan.subscriptionPlanKey || quote.integer("renewalAt") != end ||
                expires <= now || expires > end) return null
            return quote.str("quoteId")?.takeIf { it.isNotBlank() && it.length <= 128 }
        }

        private data class VerifiedCommand(val id: String, val status: String)

        private fun commandResult(
            raw: String,
            action: SubscriptionControl,
            owner: SignInAccountInfo,
            plan: BillingPlanSummary,
            key: String,
        ): VerifiedCommand? {
            val command = SettingsJson.parseObject(raw) ?: return null
            val bytes = "${owner.organizationId}\n${owner.userId}\n$key".toByteArray()
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val id = "cmd_" + digest.take(16).joinToString("") { "%02x".format(Locale.ROOT, it) }
            if (command.str("commandId") != id || command.str("kind") != action.wireName ||
                command.str("subscriptionId") != plan.subscriptionId || command.integer("expectedRevision") != plan.subscriptionRevision ||
                command.integer("createdAt") == null) return null
            val status = command.str("status") ?: return null
            if (status == "succeeded" && (command.integer("resultRevision") ?: 0L) <= plan.subscriptionRevision) return null
            return VerifiedCommand(id, status)
        }

        private const val CHECKOUT_LIFE_MS = 86_400_000L
        private const val CHECKOUT_EXPIRED = "Checkout expired. Checking your plan."
        private const val CHECKOUT_UNOPENED = "Could not open checkout link."
        private const val CHECKOUT_UNCONFIRMED = "Could not confirm checkout. Checking your plan."
        private val SESSION_ID = Regex("cs_[A-Za-z0-9_]{1,125}")

        private fun checkoutAnswer(reply: SettingsBrokerReply): CheckoutAnswer? {
            if (!reply.isSuccess) return null
            val body = SettingsJson.parseObject(reply.body) ?: return null
            val command = body.str("commandId")?.takeIf { it.isNotBlank() && it.length <= 128 } ?: return null
            return when (body.str("status")) {
                "completed" -> CheckoutAnswer.Completed(command)
                "expired", "stale_intent" -> CheckoutAnswer.Expired(command)
                "open" -> {
                    val session = body.str("sessionId")?.takeIf(SESSION_ID::matches) ?: return null
                    val expiresAt = body.integer("expiresAt") ?: return null
                    val url = parseStripeBillingUrl(body.str("checkoutUrl")) ?: return null
                    if ("uiMode" in body.entries || !URI(url).host.equals("checkout.stripe.com", ignoreCase = true)) return null
                    CheckoutAnswer.Open(command, session, url, expiresAt)
                }
                else -> null
            }
        }

        const val PATH_AUTH_ME = "/api/auth/me"
        private const val RECONNECTED = "Alpha reconnected."
        private const val VERIFIED = "Alpha reconnected and verified."
        private const val RECONNECT_FAILED = "Alpha did not respond yet. Try reconnecting again."
        const val PATH_AGENT_STATUS = "/api/status"
        const val PATH_USER = "/api/v1/user"
        private const val AGENT_REHANDSHAKE_ATTEMPTS = 3
        const val PATH_BILLING_LIMITS = "/api/v1/billing/limits"
        const val PATH_SUBSCRIPTION_PLANS = "/api/v1/subscriptions/plans"
        const val PATH_BILLING_INVOICES = "/api/v1/billing/invoices"
        const val PATH_SUBSCRIPTION_CHECKOUT = "/api/v1/subscriptions/checkout"
        const val PATH_SUBSCRIPTION_CHECKOUT_CONFIRM = "/api/v1/subscriptions/checkout/confirm"
        const val PATH_SUBSCRIPTION_PORTAL = "/api/v1/subscriptions/portal"
        const val PATH_SUBSCRIPTION_CANCEL = "/api/v1/subscriptions/cancel"
        const val PATH_SUBSCRIPTION_CANCEL_UNDO_REVIEW = "/api/v1/subscriptions/cancel/undo/review"
        const val PATH_SUBSCRIPTION_CANCEL_UNDO = "/api/v1/subscriptions/cancel/undo"
        const val PATH_SUBSCRIPTION_REDEEM = "/api/v1/subscription/redeem"
        const val PATH_REFERRALS = "/api/v1/referrals"
        const val PATH_REFERRALS_APPLY = "/api/v1/referrals/apply"
        const val PATH_GOOGLE_ACCOUNTS = "/api/v1/eliza/google/accounts"
        const val PATH_GOOGLE_STATUS = "/api/v1/eliza/google/status"
        const val PATH_GOOGLE_CONNECT_INITIATE = "/api/v1/eliza/google/connect/initiate"
        const val PATH_GOOGLE_DISCONNECT = "/api/v1/eliza/google/disconnect"

        private const val PRODUCTION_ENV_JSON = """{"environment":"production"}"""
        const val BILLING_SUPPORT_EMAIL = "developer@elizalabs.ai"
        private const val CLOUD_POLICY_NOTICE =
            "Alpha Core suite policy has not enabled Alpha Cloud proxy routes for Alpha OS Settings yet."
        private const val BILLING_PORTAL_INVOICE_FALLBACK_NOTICE =
            "Opened your latest Stripe invoice. For payment method updates or plan changes, contact $BILLING_SUPPORT_EMAIL."
        private const val BILLING_PORTAL_UNAVAILABLE_NOTICE =
            "Sign in again to manage billing. If you still need help, contact $BILLING_SUPPORT_EMAIL."
        private const val BILLING_CANCEL_UNAVAILABLE_NOTICE =
            "Sign in again to cancel before your next renewal. If you still need help, contact $BILLING_SUPPORT_EMAIL."
        private const val BILLING_KEEP_UNAVAILABLE_NOTICE =
            "Sign in again to keep your plan active. If you still need help, contact $BILLING_SUPPORT_EMAIL."
        private val STRIPE_BILLING_HOSTS = setOf(
            "checkout.stripe.com",
            "billing.stripe.com",
            "invoice.stripe.com",
        )

        val DEFAULT_GOOGLE_CAPABILITIES: List<String> = listOf(
            "google.basic_identity",
            "google.calendar.read",
            "google.calendar.write",
            "google.gmail.triage",
            "google.gmail.mailbox",
            "google.gmail.manage",
            "google.gmail.drafts",
            "google.gmail.send",
        )

        fun normalizeCode(raw: String): String =
            raw.filterNot { it == '-' || it == '\uFEFF' || it.isWhitespace() }.uppercase(Locale.ROOT)
                .replace('I', '1').replace('L', '1').replace('O', '0')

        private fun codeOutcome(reply: SettingsBrokerReply, redeem: Boolean, now: Long): CodeOutcome {
            val body = SettingsJson.parseObject(reply.body)
            if (!reply.isSuccess) {
                if (!reply.isPolicyDenied && reply.status !in DECLINED && reply.status != 429) return CodeOutcome.UNKNOWN
                if (redeem) return CodeOutcome.REFUSED
                return when (body?.str("error")) {
                    "referral_already_applied" -> CodeOutcome.USED
                    "not_found", "invalid_request", "grant_code_invalid" -> CodeOutcome.INVALID
                    else -> CodeOutcome.REFERRAL_REFUSED
                }
            }
            if (body == null || body.hasFailure()) return CodeOutcome.UNKNOWN
            if (!redeem) return if (body.bool("success") == true) CodeOutcome.APPLIED else CodeOutcome.UNKNOWN
            val grant = body.obj("grant") ?: return CodeOutcome.UNKNOWN
            val plan = body.obj("entitlement")?.obj("plan") ?: return CodeOutcome.UNKNOWN
            if (body.bool("replayed") == null || !validGrant(grant) || !validPlan(plan)) return CodeOutcome.UNKNOWN
            val until = grant.integer("effectiveUntil")
            if (grant.bool("revoked") == true || (until != null && until <= now)) return CodeOutcome.REFUSED
            if (plan.str("source") == "free") return CodeOutcome.UNKNOWN
            return CodeOutcome.REDEEMED
        }

        private fun SettingsJsonValue.Obj.hasFailure(): Boolean =
            "error" in entries || ("success" in entries && bool("success") != true)

        private val paidPlans = setOf("pro_monthly", "plus_monthly")

        private fun validPlan(plan: SettingsJsonValue.Obj): Boolean {
            if (plan.get("effectiveUntil") != SettingsJsonValue.Null && plan.integer("effectiveUntil") == null) return false
            return when (plan.str("source")) {
                "free" -> plan.str("key") == "free"
                "subscription", "grant" -> plan.str("key") in paidPlans
                else -> false
            }
        }

        private fun validGrant(grant: SettingsJsonValue.Obj): Boolean =
            listOf("id", "family").all { grant.str(it)?.let { value -> value.isNotBlank() && value.length <= 128 } == true } &&
                grant.str("planKey") in paidPlans && grant.integer("effectiveFrom") != null && grant.bool("revoked") != null &&
                (grant.get("effectiveUntil") == SettingsJsonValue.Null || grant.integer("effectiveUntil") != null)

        private fun SettingsJsonValue.Obj.amount(key: String): Long? =
            (get(key) as? SettingsJsonValue.Num)?.raw?.toLongOrNull()?.takeIf { it in -9_007_199_254_740_991L..9_007_199_254_740_991L }

        private fun validSubscription(value: SettingsJsonValue.Obj): Boolean {
            val control = value.obj("control") ?: return false
            val pending = value.get("pendingPlanKey")
            return value.str("id")?.let { it.isNotBlank() && it.length <= 128 } == true && value.str("planKey") in paidPlans &&
                value.str("status") in setOf("pending", "incomplete", "active", "dunning", "past_due", "unpaid", "canceled", "incomplete_expired") &&
                value.integer("revision") != null && value.bool("cancelAtPeriodEnd") != null &&
                value.integer("periodStart") != null && value.integer("periodEnd") != null &&
                (pending == SettingsJsonValue.Null || value.str("pendingPlanKey") in (paidPlans + "free")) &&
                (value.get("dunningEndsAt") == SettingsJsonValue.Null || value.integer("dunningEndsAt") != null) &&
                control.str("action") in setOf("cancel", "undo", "none") && control.bool("eligible") != null &&
                control.integer("expectedSubscriptionRevision") != null
        }

        // spec/app/account/codes.md, "A restart holds new codes until the plan is checked when an answer was lost, and keeps the lost code from being sent again"
        private fun validSnapshot(data: SettingsJsonValue.Obj): Boolean {
            val observed = data.integer("observedAt") ?: return false
            val plan = data.obj("plan") ?: return false
            val balance = data.obj("balance") ?: return false
            val funding = data.obj("funding") ?: return false
            val status = data.obj("account")?.str("status")
            if (data.integer("schemaVersion") != 3L || !validPlan(plan) || status !in setOf("active", "deleting", "erased") ||
                listOf("includedPlanUsage", "sponsoredInference", "sponsoredMaps").any { it in data.entries && data.bool(it) != true } ||
                balance.integer("revision") == null || balance.amount("usdMicros") == null ||
                listOf("speech", "inference", "maps").any { funding.str(it) !in setOf("creditsOnly", "allowanceThenCredits", "refused") } ||
                listOf("allowance", "subscription", "grant").any { data.get(it) != SettingsJsonValue.Null && data.obj(it) == null }
            ) return false
            if ("complimentaryCompute" in data.entries) {
                val benefit = data.obj("complimentaryCompute") ?: return false
                if (status != "active" || benefit.integer("priceMicros") != 0L || benefit.get("effectiveUntil") != SettingsJsonValue.Null) return false
            }
            val grant = data.obj("grant")
            val subscription = data.obj("subscription")
            if (grant != null && !validGrant(grant)) return false
            if (subscription != null && !validSubscription(subscription)) return false
            data.obj("allowance")?.let { allowance ->
                if (allowance.str("state") !in setOf("open", "expired", "closed", "clawed_back") ||
                    allowance.integer("periodStart") == null || allowance.integer("resetsAt") == null ||
                    listOf("granted", "adjustment", "available", "reserved", "settled", "expired", "clawedBack")
                        .any { allowance.amount(it) == null }) return false
            }
            val servingGrant = grant != null && grant.bool("revoked") == false && (grant.integer("effectiveFrom") ?: return false) <= observed &&
                (grant.integer("effectiveUntil") ?: Long.MAX_VALUE) > observed
            val paidSubscription = subscription?.str("status") in setOf("active", "dunning", "past_due", "unpaid")
            return when (plan.str("source")) {
                "grant" -> servingGrant && (plan.integer("effectiveUntil") ?: Long.MAX_VALUE) > observed
                "subscription" -> paidSubscription && subscription?.str("planKey") == plan.str("key")
                else -> !paidSubscription && !servingGrant && plan.get("effectiveUntil") == SettingsJsonValue.Null && data.bool("includedPlanUsage") != true
            }
        }

        fun parseAgentGoogleConsent(raw: String?): AgentGoogleConsent? {
            val root = SettingsJson.parseObject(raw) ?: return null
            val consent = root.obj("agentGoogleConsent") ?: return null
            if (consent.bool("saved") != true) return null
            val gmail = consent.bool("gmailChanges") ?: return null
            val calendar = consent.bool("calendarEdits") ?: return null
            val drive = if ("driveChanges" in consent.entries) consent.bool("driveChanges") ?: return null else false
            return AgentGoogleConsent(gmail, calendar, drive)
        }

        fun parseSignInStatus(raw: String?): SignInAccountInfo {
            val root = SettingsJson.parseObject(raw) ?: return SignInAccountInfo()
            return parseSignInStatus(root)
        }

        private fun parseSignInStatus(root: SettingsJsonValue.Obj): SignInAccountInfo {
            val account = root.obj("account")
            val signedIn = root.bool("signedIn") == true || account?.bool("signedIn") == true
            return SignInAccountInfo(
                signedIn = signedIn,
                userId = account?.str("userId") ?: root.str("userId"),
                organizationId = account?.str("organizationId") ?: root.str("organizationId"),
                credentialId = account?.str("credentialId") ?: root.str("credentialId"),
                keyExpiresAtMs = account?.long("keyExpiresAt") ?: root.long("keyExpiresAt"),
            ).withMethods(root)
        }

        private fun SignInAccountInfo.withMethods(root: SettingsJsonValue.Obj): SignInAccountInfo {
            val known = root.bool("methodsKnown")
            fun enabled(key: String, fallback: Boolean) =
                known != false && (root.bool(key) ?: (known == null && fallback))
            return copy(
                emailEnabled = enabled("email", emailEnabled),
                smsEnabled = enabled("sms", smsEnabled),
                googleEnabled = enabled("google", googleEnabled),
            )
        }

        fun parseResidentOwner(raw: String?): ResidentOwnerInfo? {
            val root = SettingsJson.parseObject(raw) ?: return null
            val identity = root.obj("identity") ?: return null
            val id = identity.str("id")?.trim().orEmpty()
            if (id.isEmpty()) return null
            val access = root.obj("access") ?: return null
            val role = access.str("role") ?: return null
            if (role != "OWNER") return null
            return ResidentOwnerInfo(id, role, access.str("mode") ?: return null)
        }

        fun parseCloudUser(raw: String?): CloudUserProfile? {
            val root = SettingsJson.parseObject(raw) ?: return null
            val data = root.obj("data") ?: root
            val id = data.str("id")?.trim().orEmpty()
            val email = data.str("email")?.trim().orEmpty()
            val phone = data.str("phone")?.trim().orEmpty()
            if (id.isEmpty() && email.isEmpty() && phone.isEmpty()) return null
            val org = data.obj("organization")
            return CloudUserProfile(
                id = id,
                name = data.str("name")?.trim().orEmpty().ifBlank { email.substringBefore('@') },
                email = email,
                phone = phone,
                organizationId = data.str("organization_id") ?: org?.str("id").orEmpty(),
                organizationName = org?.str("name").orEmpty(),
            )
        }

        private fun SettingsJsonValue.Obj.integer(key: String): Long? =
            (entries[key] as? SettingsJsonValue.Num)?.raw?.toLongOrNull()?.takeIf { it in 0L..9_007_199_254_740_991L }

        private fun subscriptionControl(subscription: SettingsJsonValue.Obj, revision: Long): SubscriptionControl? {
            val control = subscription.obj("control") ?: return null
            if (control.bool("eligible") != true || revision <= 0 || control.integer("expectedSubscriptionRevision") != revision ||
                subscription.str("id").isNullOrBlank() || subscription.str("status") != "active" ||
                subscription.str("planKey") !in setOf("pro_monthly", "plus_monthly") ||
                (subscription.integer("periodEnd") ?: 0L) <= 0 || subscription.str("pendingPlanKey") != null) return null
            val ending = subscription.bool("cancelAtPeriodEnd") ?: return null
            val action = if (ending) SubscriptionControl.KEEP else SubscriptionControl.CANCEL
            return action.takeIf { control.str("action") == it.wireName }
        }

        private fun freshnessDeadline(raw: String?, plan: BillingPlanSummary, now: Long): Long? {
            val root = SettingsJson.parseObject(raw)
            val observed = (root?.obj("data") ?: root)?.integer("observedAt")
            if (observed != null && observed > now + 60_000L) return now
            return listOfNotNull(
                observed?.plus(300_001L),
                plan.effectiveUntilMs,
                plan.allowanceResetsAtMs?.takeIf { plan.allowanceOpen },
            ).minOrNull()
        }

        fun parseBillingSnapshot(raw: String?, checkingCode: Boolean = false): BillingPlanSummary? {
            val root = SettingsJson.parseObject(raw) ?: return null
            val data = root.obj("data") ?: root
            val accountStatus = data.obj("account")?.str("status") ?: "unknown"
            val versioned = "schemaVersion" in data.entries
            if (root.hasFailure() || data.hasFailure() || (versioned && !validSnapshot(data))) return null
            if (checkingCode && (!versioned || root.obj("data") == null || accountStatus != "active")) return null
            val balance = data.obj("balance")?.get("usdMicros") as? SettingsJsonValue.Num
            val balanceMicros = balance?.raw?.toLongOrNull()
            val planObj = data.obj("plan") ?: return null
            val planKey = planObj.str("key")?.takeIf { it == "free" || it == "plus_monthly" || it == "pro_monthly" } ?: return null
            val planSource = planObj.str("source") ?: return null
            val subscriptionObj = data.obj("subscription")
            if (planSource == "free") {
                if (balanceMicros == null || planKey != "free") return null
                if (data.get("subscription") != SettingsJsonValue.Null &&
                    (subscriptionObj?.str("id").isNullOrBlank() || subscriptionObj?.str("status").isNullOrBlank())) return null
            }
            val revision = subscriptionObj?.integer("revision") ?: 0L
            val includedUsage = data.bool("includedPlanUsage") == true
            val grantObj = data.obj("grant")
            val allowanceObj = data.obj("allowance")
            val fundingObj = data.obj("funding")

            val effectiveUntil = if (versioned) planObj.integer("effectiveUntil") else planObj.long("effectiveUntil") ?: when (planSource) {
                "subscription" -> subscriptionObj?.long("periodEnd")
                "grant" -> grantObj?.long("effectiveUntil")
                else -> null
            }

            val displayName = when {
                planKey == "pro_monthly" -> "Alpha Pro"
                planKey == "plus_monthly" -> "Alpha Plus"
                planSource == "grant" -> "Sponsored"
                (balanceMicros ?: 0L) > 0L -> "Credits"
                else -> "Free"
            }

            return BillingPlanSummary(
                accountStatus = accountStatus,
                planKey = planKey,
                planSource = planSource,
                planDisplayName = displayName,
                balanceUsdMicros = balanceMicros ?: 0L,
                effectiveUntilMs = effectiveUntil,
                subscriptionId = subscriptionObj?.str("id"),
                subscriptionPlanKey = subscriptionObj?.str("planKey"),
                subscriptionStatus = subscriptionObj?.str("status"),
                subscriptionRevision = revision,
                subscriptionPeriodEndMs = subscriptionObj?.integer("periodEnd"),
                subscriptionControl = if (accountStatus == "active" && subscriptionObj != null &&
                    (planSource == "subscription" || includedUsage)) subscriptionControl(subscriptionObj, revision) else null,
                cancelAtPeriodEnd = subscriptionObj?.bool("cancelAtPeriodEnd") == true,
                allowanceGrantedMicros = allowanceObj?.long("granted"),
                allowanceAvailableMicros = allowanceObj?.long("available"),
                allowanceResetsAtMs = allowanceObj?.long("resetsAt"),
                fundingInference = fundingObj?.str("inference") ?: "unknown",
                includedPlanUsage = includedUsage,
                complimentaryCompute = versioned && data.obj("complimentaryCompute") != null,
                sponsoredInference = versioned && data.bool("sponsoredInference") == true,
                allowanceOpen = allowanceObj?.str("state") == "open",
                verifiedSnapshot = versioned,
            )
        }

        fun parsePlanOffers(raw: String?): List<PlanOfferItem> {
            val root = SettingsJson.parseObject(raw) ?: return emptyList()
            val plans = root.arr("plans") ?: root.arr("data") ?: return emptyList()
            return plans.objects().mapNotNull { obj ->
                val key = obj.str("key")?.trim().orEmpty()
                val name = obj.str("name")?.trim().orEmpty()
                val amount = obj.integer("amountCents")?.takeIf { it in 1L..Int.MAX_VALUE.toLong() } ?: return@mapNotNull null
                if (key !in setOf("plus_monthly", "pro_monthly") || name.isEmpty() ||
                    obj.str("currency") != "usd" || obj.str("interval") != "month") return@mapNotNull null
                PlanOfferItem(
                    key = key,
                    name = name,
                    amountCents = amount.toInt(),
                    currency = "usd",
                    interval = "month",
                    allowanceUsd = obj.obj("allowance")?.str("amountUsd") ?: "",
                    includedPlanUsage = obj.bool("includedPlanUsage") == true,
                )
            }.groupBy { it.key }.values.mapNotNull { it.singleOrNull() }.sortedBy { it.amountCents }
        }

        private fun invoicePage(raw: String?) = parseStripeBillingUrl(raw)?.takeIf {
            val uri = URI(it).normalize()
            uri.host.equals("invoice.stripe.com", ignoreCase = true) &&
                uri.rawPath.startsWith("/i/") && uri.rawPath.length > 3
        }

        fun parseInvoices(raw: String?): List<BillingInvoiceItem> {
            val root = SettingsJson.parseObject(raw) ?: return emptyList()
            val items = root.arr("invoices") ?: root.arr("data") ?: return emptyList()
            return items.objects().mapNotNull { obj ->
                val id = obj.str("id")?.trim().orEmpty()
                if (id.isEmpty()) return@mapNotNull null
                BillingInvoiceItem(
                    id = id,
                    number = obj.str("number")?.takeIf { it.isNotBlank() } ?: id,
                    dateMs = normalizeEpochMs(obj.long("date") ?: 0L),
                    status = obj.str("status") ?: "unknown",
                    amountDueCents = obj.int("amountDueCents") ?: 0,
                    amountPaidCents = obj.int("amountPaidCents") ?: 0,
                    currency = obj.str("currency") ?: "usd",
                    hostedInvoiceUrl = invoicePage(obj.str("hostedInvoiceUrl")),
                )
            }
        }

        fun parseReferral(raw: String?): ReferralSummary? {
            val root = SettingsJson.parseObject(raw) ?: return null
            val data = root.obj("data") ?: root
            val code = data.str("code")?.trim().orEmpty()
            if (root.hasFailure() || data.hasFailure() || code.isEmpty()) return null
            val count = data.integer(if ("total_referrals" in data.entries) "total_referrals" else "totalReferrals") ?: return null
            if (count > Int.MAX_VALUE) return null
            return ReferralSummary(
                code = code,
                totalReferrals = count.toInt(),
                isActive = if ("is_active" in data.entries) data.bool("is_active") == true else data.bool("isActive") == true,
            )
        }

        fun isSignOutConfirmed(reply: SettingsJsonValue.Obj?): Boolean {
            if (reply == null) return false
            if (reply.bool("ok") == false) return false
            if (!reply.str("error").isNullOrBlank()) return false
            val kind = reply.str("kind")?.trim()
            if (!kind.isNullOrEmpty() && kind != "signedOut") return false
            if (reply.bool("signedIn") == true) return false
            val accountSignedIn = reply.obj("account")?.bool("signedIn")
            if (accountSignedIn == true) return false
            return accountSignedIn == false || reply.bool("signedIn") == false
        }

        internal fun googleFailure(step: GoogleStep, reply: SettingsBrokerReply, grant: String? = null): GoogleActionError {
            val failure = when {
                reply.isPolicyDenied -> "Google access is unavailable on this build."
                reply.isUnauthorized -> "Sign in to Alpha again to continue."
                isMailLeaseRefusal(reply) -> "Refresh your accounts and verify your Alpha sign-in."
                step == GoogleStep.DISCONNECT -> "Couldn’t confirm disconnection. Refresh your accounts."
                step == GoogleStep.DRIVE -> "Couldn’t request Drive access. Try again."
                reply.status == 400 -> "Couldn’t start Google sign-in. Try again."
                else -> "Couldn’t connect to Google. Try again."
            }
            return GoogleActionError(step, failure, grant)
        }

        fun isMailLeaseRefusal(reply: SettingsBrokerReply): Boolean {
            val code = reply.errorCode?.lowercase(Locale.ROOT).orEmpty()
            if (code == "mail-lease-upgrade-required" || code == "mail-lease-required") return true
            if (reply.status != 403) return false
            val body = SettingsJson.parseObject(reply.body) ?: return false
            return listOf("error", "reason").any { field ->
                val marker = body.str(field)?.lowercase(Locale.ROOT)?.replace('_', '-')?.replace(' ', '-')
                marker == "mail-lease-required" || marker == "mail-lease-upgrade-required"
            }
        }

        fun parseGoogleAuthUrl(raw: String?): String? {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return null
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            if (!"https".equals(uri.scheme, ignoreCase = true)) return null
            if (!"accounts.google.com".equals(uri.host, ignoreCase = true)) return null
            if (uri.port != -1 && uri.port != 443) return null
            if (uri.path != "/o/oauth2/v2/auth") return null
            if (uri.rawUserInfo != null || uri.rawAuthority.orEmpty().contains('@')) return null
            return trimmed
        }

        fun parseStripeBillingUrl(raw: String?): String? {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return null
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            if (!"https".equals(uri.scheme, ignoreCase = true)) return null
            val host = uri.host?.lowercase(Locale.ROOT) ?: return null
            if (host !in STRIPE_BILLING_HOSTS) return null
            if (uri.port != -1 && uri.port != 443) return null
            if (uri.rawUserInfo != null || uri.rawAuthority.orEmpty().contains('@')) return null
            return trimmed
        }

        fun isFreshSessionBillingRefusal(reply: SettingsBrokerReply): Boolean {
            if (reply.isPolicyDenied) return true
            val code = reply.errorCode?.lowercase(Locale.ROOT).orEmpty()
            return code == "not-listed" ||
                code == "not_listed" ||
                code == "cloud-not-listed" ||
                code.contains("reauth") ||
                code.contains("fresh-session") ||
                code.contains("fresh_session") ||
                code.contains("step-up") ||
                code.contains("step_up")
        }

        fun parseGoogleAccounts(raw: String?): List<GoogleAccountLink> = googleList(raw).orEmpty()

        private fun googleList(raw: String?): List<GoogleAccountLink>? {
            val parsed = SettingsJson.parse(raw) ?: return null
            val rows = when (parsed) {
                is SettingsJsonValue.Arr -> parsed
                is SettingsJsonValue.Obj -> {
                    if (parsed.hasFailure() || parsed.bool("ok") == false) return null
                    val nested = parsed.obj("data") ?: parsed
                    if (nested.hasFailure() || nested.bool("ok") == false) return null
                    nested.arr("accounts") ?: nested.arr("connections") ?: parsed.arr("data")
                }
                else -> null
            } ?: return null
            val seen = HashSet<String>()
            return rows.items.mapNotNull { value ->
                val obj = value as? SettingsJsonValue.Obj ?: return null
                val id = obj.str("connectionId") ?: obj.str("grantId") ?: obj.str("id") ?: return null
                if (!id.matches(Regex("[A-Za-z0-9_-]{1,256}")) || !seen.add(id) || obj.hasFailure() ||
                    ("connected" in obj.entries && obj.bool("connected") == null)
                ) return null
                if (obj.bool("connected") == false) return@mapNotNull null
                parseGoogleEntry(obj) ?: return null
            }
        }

        fun parseGoogleSingleStatus(raw: String?): List<GoogleAccountLink> {
            val root = SettingsJson.parseObject(raw) ?: return emptyList()
            val entry = parseGoogleEntry(root.obj("data") ?: root)
            return listOfNotNull(entry)
        }

        private fun parseGoogleEntry(obj: SettingsJsonValue.Obj): GoogleAccountLink? {
            if (obj.bool("connected") == false || obj.bool("configured") == false ||
                obj.str("side")?.let { it != "owner" } == true || obj.str("provider")?.let { it != "google" } == true
            ) return null
            val email = obj.obj("identity")?.str("email")?.trim().orEmpty()
                .ifBlank { obj.str("email")?.trim().orEmpty() }
            val grantId = obj.str("connectionId")?.trim().orEmpty()
                .ifBlank { obj.str("grantId")?.trim().orEmpty() }
                .ifBlank { obj.str("id")?.trim().orEmpty() }
            if (email.isEmpty() && grantId.isEmpty()) return null
            val caps = obj.arr("grantedCapabilities")?.strings().orEmpty()
            val read = obj.bool("connected") == true && !obj.str("connectionId").isNullOrBlank() &&
                "google.gmail.triage" in caps
            val modify = read && ("google.gmail.manage" in caps || "google.gmail.mailbox" in caps)
            val identity = obj.obj("identity")
            val driveIdentity = listOf(obj.str("connectionId"), identity?.str("id"), identity?.str("email"))
            val driveAvailable = obj.bool("connected") == true && obj.bool("configured") == true &&
                obj.str("side") == "owner" && obj.str("provider") == "google" && "google.drive.read" in caps &&
                driveIdentity.all { !it.isNullOrBlank() && it == it.trim() && it.length <= 512 && it.none(Char::isISOControl) }
            val send = caps.contains("google.gmail.send")
            val calendar = caps.contains("google.calendar.read") || caps.contains("google.calendar.write")
            return GoogleAccountLink(
                grantId = grantId,
                email = email.ifBlank { grantId },
                linkedAt = obj.str("linkedAt").orEmpty(),
                capabilities = caps,
                canReadMail = read,
                canModifyMail = modify,
                canSendMail = send,
                canUseCalendar = calendar,
                canReadDrive = "google.drive.read" in caps || "google.drive.write" in caps,
                canManageDrive = "google.drive.write" in caps,
                driveAvailable = driveAvailable,
                capabilitiesKnown = obj.bool("connected") == true && obj.str("connectionId") == grantId &&
                    ("configured" !in obj.entries || obj.bool("configured") == true) &&
                    ("provider" !in obj.entries || obj.str("provider") == "google") &&
                    ("side" !in obj.entries || obj.str("side") == "owner") &&
                    obj.arr("grantedCapabilities")?.items?.all {
                        it is SettingsJsonValue.Str && it.value.isNotBlank() && it.value == it.value.trim()
                    } == true,
            )
        }

        private fun formatSignInFailure(code: String?, message: String?, fallback: String): String {
            return when (code?.trim()?.lowercase(Locale.ROOT)) {
                "wrong-code" -> "Incorrect verification code. Try again."
                "expired" -> "Verification code expired. Request a new code."
                "too-many-attempts" -> "Too many attempts. Request a new verification code."
                "cancelled" -> "Sign-in cancelled."
                "busy" -> "Please wait a moment before requesting another code."
                "google-unavailable" -> "Google sign-in is unavailable on this device. Try email code instead."
                "unavailable" -> "Could not reach Alpha Cloud. Check your connection and try again."
                "invalid-input" -> "Invalid sign-in input. Check your entry and try again."
                else -> message?.takeIf { it.isNotBlank() && it != code } ?: fallback
            }
        }

    }
}

internal fun formatUsdMicros(micros: Long): String {
    val negative = micros < 0L
    val absMicros = if (negative) -micros else micros
    val cents = (absMicros + 5_000L) / 10_000L
    val dollars = cents / 100L
    val remCents = cents % 100L
    val sign = if (negative) "-" else ""
    return String.format(Locale.US, "%s$%d.%02d", sign, dollars, remCents)
}

internal fun formatCents(cents: Int, currency: String): String {
    val dollars = cents / 100
    val rem = kotlin.math.abs(cents % 100)
    val prefix = if (currency.equals("usd", ignoreCase = true)) "$" else "${currency.uppercase(Locale.ROOT)} "
    return String.format(Locale.US, "%s%d.%02d", prefix, dollars, rem)
}

internal fun normalizeEpochMs(raw: Long): Long =
    if (raw in 1L..9_999_999_999L) raw * 1000L else raw

internal fun formatShortDate(epochMs: Long?): String {
    if (epochMs == null || epochMs <= 0L) return ""
    return runCatching {
        DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.US).format(Date(normalizeEpochMs(epochMs)))
    }.getOrDefault("")
}

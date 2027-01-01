package ai.alphacompute.os.settings.screens

import ai.alphacompute.nativeapp.common.screen.WithholdScreen
import ai.alphacompute.nativeui.components.AndroidSettingsScaffold
import ai.alphacompute.nativeui.components.SettingsActionRow
import ai.alphacompute.nativeui.components.SettingsCardGroup
import ai.alphacompute.nativeui.components.SettingsInfoBanner
import ai.alphacompute.nativeui.components.SettingsSectionHeader
import ai.alphacompute.nativeui.components.SettingsSwitchRow
import ai.alphacompute.nativeui.components.StatusPill
import ai.alphacompute.nativeui.components.StatusTone
import ai.alphacompute.os.settings.account.AccountBillingUiState
import ai.alphacompute.os.settings.account.GoogleDriveAccess
import ai.alphacompute.os.settings.account.GoogleStep
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import ai.alphacompute.os.settings.account.AgentRecoveryStatus
import ai.alphacompute.os.settings.account.GoogleAccountLink
import ai.alphacompute.os.settings.account.SignInAccountInfo
import ai.alphacompute.os.settings.account.SubscriptionControl
import ai.alphacompute.os.settings.account.PlanSwitchReview
import ai.alphacompute.os.settings.account.formatCents
import ai.alphacompute.os.settings.account.formatShortDate
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CardGiftcard
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.CreditCard
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Mail
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect

@Composable
internal fun PlanSwitchDialog(
    review: PlanSwitchReview?,
    onDecision: (PlanSwitchReview, Boolean) -> Unit,
    onLeave: () -> Unit,
    onEnter: () -> Unit = {},
) {
    LifecycleResumeEffect(Unit) {
        onEnter()
        onPauseOrDispose { onLeave() }
    }
    review ?: return
    val due = formatCents(review.dueNowCents, review.offer.currency)
    val starts = if (review.direction == SubscriptionControl.DOWNGRADE) {
        "The change takes effect on ${formatShortDate(review.effectiveAt)}."
    } else "The change takes effect immediately."
    WithholdScreen()
    AlertDialog(
        onDismissRequest = { onDecision(review, false) },
        title = { Text("Switch to ${review.offer.name}?") },
        text = { Text("$due due now. Estimated renewal at ${review.offer.formattedPrice}. $starts") },
        confirmButton = {
            TextButton(onClick = { onDecision(review, true) }) { Text("Confirm change") }
        },
        dismissButton = {
            TextButton(onClick = { onDecision(review, false) }) { Text("Not now") }
        },
    )
}

// spec/app/account/change.md, "Cancelling is reviewed with the date the plan stays until, and a plan set to end can be kept"
internal class CancellationReview {
    class Question

    private var resumed = false
    var shown by mutableStateOf<Question?>(null)
        private set

    fun enter() { resumed = true }

    fun leave() {
        resumed = false
        shown = null
    }

    fun ask() {
        if (resumed && shown == null) shown = Question()
    }

    fun take(question: Question): Boolean {
        if (shown !== question) return false
        shown = null
        return true
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AccountBillingScreen(
    state: AccountBillingUiState,
    ownerReviewReady: Boolean,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onOpenSignIn: () -> Unit,
    onStartGoogleSignIn: () -> Unit,
    onOpenEmailSignIn: () -> Unit,
    onCloseEmailSignIn: () -> Unit,
    onSendEmailCode: (String) -> Unit,
    onRetrySms: () -> Unit,
    onVerifyEmailCode: (String) -> Unit,
    onSignOut: () -> Unit,
    onChoosePlan: (String) -> Unit,
    onCheckPayment: () -> Unit,
    onOpenBillingPortal: () -> Unit,
    onOpenInvoice: (String) -> Unit,
    onCancelSubscription: () -> Unit,
    onKeepSubscription: () -> Unit,
    onRedeemCode: (String) -> Unit,
    onCopyReferralCode: () -> Unit,
    onShareReferralCode: () -> Unit,
    onApplyReferralCode: (String) -> Unit,
    onConnectGoogle: (GoogleDriveAccess?, SignInAccountInfo) -> Unit,
    onDisconnectGoogle: (String) -> Unit,
    onUpdateGoogleConsent: (gmailChanges: Boolean, calendarEdits: Boolean, driveChanges: Boolean, reviewed: SignInAccountInfo) -> Unit,
    serving: Boolean = false,
    onStartResidentAgent: () -> Unit = {},
    onReviewRecords: () -> Unit = {},
    onReconnectResidentAgent: () -> Unit = {},
    onUpgradeGoogleMailLease: () -> Unit = {},
    driveFocusRequest: Int? = null,
    onDriveFocusHandled: (Int) -> Unit = {},
) {
    val list = rememberLazyListState()
    LaunchedEffect(driveFocusRequest, state.loaded, state.isSignedIn) {
        val request = driveFocusRequest ?: return@LaunchedEffect
        if (!state.loaded) return@LaunchedEffect
        // Google accounts follows the profile. Never launch consent from a navigation request.
        if (state.isSignedIn) list.scrollToItem(1)
        onDriveFocusHandled(request)
    }
    val anyBusy = state.loading || state.busyAction != null
    var showSignOutConfirm by remember(state.signIn, anyBusy) { mutableStateOf(false) }
    val cancellation = remember(state.signIn, state.plan, state.availableSubscriptionControl, state.planSwitch, anyBusy) {
        CancellationReview()
    }
    LifecycleResumeEffect(cancellation) {
        cancellation.enter()
        onPauseOrDispose { cancellation.leave() }
    }
    var disconnectTarget by remember(state.signIn, state.googleAccounts, anyBusy) { mutableStateOf<GoogleAccountLink?>(null) }
    var redeemInput by remember(state.signIn) { mutableStateOf("") }
    var referralInput by remember(state.signIn) { mutableStateOf("") }
    var emailInput by remember(state.signIn) { mutableStateOf(state.emailSignIn.email) }
    var otpInput by remember(state.signIn, state.emailSignIn.attemptId, state.emailSignIn.secondFactorMethod, state.emailSignIn.awaitingCode) {
        mutableStateOf("")
    }

    LaunchedEffect(state.emailSignIn.active, state.emailSignIn.email) {
        if (!state.emailSignIn.active && state.emailSignIn.email.isBlank()) {
            emailInput = ""
        }
    }

    if (showSignOutConfirm) {
        WithholdScreen()
        AlertDialog(
            onDismissRequest = { showSignOutConfirm = false },
            title = { Text("Sign out of Alpha Cloud?") },
            text = {
                Text("Cloud billing, Gmail sync, and Google account links will pause until you sign back in.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showSignOutConfirm = false
                        onSignOut()
                    },
                ) {
                    Text("Sign out", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showSignOutConfirm = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    val question = cancellation.shown
    if (question != null && state.availableSubscriptionControl == SubscriptionControl.CANCEL) {
        WithholdScreen()
        AlertDialog(
            onDismissRequest = { cancellation.take(question) },
            title = { Text("Cancel subscription at period end?") },
            text = {
                val end = formatShortDate(state.plan?.subscriptionPeriodEndMs)
                Text("Your paid subscription stays active through $end. It will end without renewing.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (cancellation.take(question)) onCancelSubscription()
                    },
                ) {
                    Text("Cancel subscription", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { cancellation.take(question) }) {
                    Text("Keep subscription")
                }
            },
        )
    }

    disconnectTarget?.let { account ->
        WithholdScreen()
        AlertDialog(
            onDismissRequest = { disconnectTarget = null },
            title = { Text("Disconnect Google account?") },
            text = {
                Text("Disconnect ${account.email} from Alpha Cloud? Alpha will lose access to this account’s Google services.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val grantId = account.grantId
                        disconnectTarget = null
                        onDisconnectGoogle(grantId)
                    },
                    enabled = state.canConnectGoogle && account.canDisconnect && state.googleAccounts.singleOrNull { it.grantId == account.grantId } == account,
                ) {
                    Text("Disconnect", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { disconnectTarget = null }) {
                    Text("Cancel")
                }
            },
        )
    }

    AndroidSettingsScaffold(
        title = "Account & billing",
        listState = list,
        onNavigateBack = onBack,
        actions = {
            IconButton(onClick = onRefresh, enabled = !anyBusy) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "Refresh account status",
                )
            }
        },
    ) {
        item(key = "account_hero") {
            SettingsCardGroup {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.AccountCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = when {
                                        state.isSignedIn -> state.profile?.displayName ?: "Alpha Cloud"
                                        else -> "Sign in to Alpha Cloud"
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val detail = when {
                                    state.isSignedIn -> state.profile?.let { profile -> profile.primaryContact?.takeUnless { it == profile.displayName } }
                                    !state.platformConnected -> "Connect to Alpha to sign in and manage billing."
                                    else -> "Sign in to see your plan and manage your account."
                                }
                                if (detail != null) {
                                    Text(
                                        text = detail,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (state.loading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                )
                            } else {
                                StatusPill(
                                    label = when {
                                        !state.platformConnected -> "Offline"
                                        state.isSignedIn -> "Signed in"
                                        else -> "Signed out"
                                    },
                                    tone = when {
                                        !state.platformConnected -> StatusTone.Warn
                                        state.isSignedIn -> StatusTone.Ok
                                        else -> StatusTone.Neutral
                                    },
                                )
                            }
                        }

                        if (!state.errorMessage.isNullOrBlank()) {
                            Text(
                                text = state.errorMessage,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                        } else if (!state.statusMessage.isNullOrBlank()) {
                            Text(
                                text = state.statusMessage,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }

                        if (!state.cloudPolicyNotice.isNullOrBlank()) {
                            Text(
                                text = state.cloudPolicyNotice,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        if (!state.isSignedIn) {
                            if (state.emailSignIn.attemptId == null) {
                                Button(
                                    onClick = onOpenSignIn,
                                    enabled = !anyBusy && !state.emailSignIn.busy && state.platformConnected,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.Login,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Sign in to Alpha Cloud")
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    OutlinedButton(
                                        onClick = onStartGoogleSignIn,
                                        enabled = !anyBusy && !state.emailSignIn.busy && state.platformConnected && state.signIn.googleEnabled,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text("Google")
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            if (state.emailSignIn.active) {
                                                onCloseEmailSignIn()
                                            } else {
                                                onOpenEmailSignIn()
                                            }
                                        },
                                        enabled = !anyBusy && !state.emailSignIn.busy && state.platformConnected && state.signIn.emailEnabled,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Email,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(if (state.emailSignIn.active) "Hide email" else "Email code")
                                    }
                                }
                            }
                            if (state.emailSignIn.active) {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    if (!state.emailSignIn.fromGoogle) {
                                        OutlinedTextField(
                                            value = emailInput,
                                            onValueChange = { emailInput = it },
                                            label = { Text("Email address") },
                                            singleLine = true,
                                            enabled = !state.emailSignIn.busy && state.emailSignIn.attemptId == null,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                    if (state.emailSignIn.awaitingCode) {
                                        OutlinedTextField(
                                            value = otpInput,
                                            onValueChange = { otpInput = it },
                                            label = {
                                                Text(
                                                    if (state.emailSignIn.awaitingSecondFactor) {
                                                        "Second-factor code"
                                                    } else {
                                                        "6-digit verification code"
                                                    },
                                                )
                                            },
                                            singleLine = true,
                                            enabled = !state.emailSignIn.busy,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                    if (!state.emailSignIn.feedback.isNullOrBlank()) {
                                        Text(
                                            text = state.emailSignIn.feedback,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Button(
                                        onClick = {
                                            when {
                                                state.emailSignIn.needsSmsDelivery -> onRetrySms()
                                                state.emailSignIn.awaitingCode -> onVerifyEmailCode(otpInput)
                                                else -> onSendEmailCode(emailInput)
                                            }
                                        },
                                        enabled = !anyBusy && !state.emailSignIn.busy && when {
                                            state.emailSignIn.needsSmsDelivery -> true
                                            state.emailSignIn.awaitingCode -> otpInput.isNotBlank()
                                            else -> state.signIn.emailEnabled && emailInput.isNotBlank()
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(
                                            when {
                                                state.emailSignIn.needsSmsDelivery -> "Retry SMS"
                                                state.emailSignIn.awaitingSecondFactor -> "Confirm second factor"
                                                state.emailSignIn.awaitingCode -> "Verify code"
                                                else -> "Send sign-in code"
                                            },
                                        )
                                    }
                                    if (state.emailSignIn.attemptId != null) {
                                        TextButton(onClick = onCloseEmailSignIn, enabled = !state.emailSignIn.busy) {
                                            Text("Cancel")
                                        }
                                    }
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                OutlinedButton(
                                    onClick = onRefresh,
                                    enabled = !anyBusy,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Refresh")
                                }
                                OutlinedButton(
                                    onClick = { showSignOutConfirm = true },
                                    enabled = !anyBusy,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.Logout,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Sign out")
                                }
                            }
                        }
                    }
                }
                item {
                    val isReconnecting = state.agentRecoveryStatus == AgentRecoveryStatus.RECONNECTING
                    val decision = state.agentStartReview?.takeUnless { serving }
                    val canStart = decision != null && !decision.restartRequired
                    val canReconnect = decision == null && !serving && state.isSignedIn && state.agentRecoveryStatus == AgentRecoveryStatus.NEEDS_RETRY
                    val ownerSummary = when {
                        isReconnecting -> "Reconnecting Alpha service…"
                        decision?.restartRequired == true -> decision.label
                        decision?.records == true -> "Alpha kept records after a storage failure."
                        canStart -> "Stopped. Start Alpha when you’re ready."
                        state.residentOwner != null ->
                            "Connected (${state.residentOwner.role.lowercase()})"
                        !state.isSignedIn && serving -> "Alpha is running on this device"
                        !state.isSignedIn -> "Sign in to connect your cloud session"
                        state.agentConnected -> "Connected"
                        else -> "Offline - tap Reconnect after signing in"
                    }
                    SettingsActionRow(
                        title = "Alpha service",
                        summary = ownerSummary,
                        leadingIcon = Icons.Rounded.VerifiedUser,
                        onClick = if (canReconnect && !anyBusy) onReconnectResidentAgent else null,
                        trailingContent = {
                            if (isReconnecting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                )
                            } else if (canStart || canReconnect) {
                                OutlinedButton(
                                    onClick = when {
                                        decision?.records == true -> onReviewRecords
                                        canStart -> onStartResidentAgent
                                        else -> onReconnectResidentAgent
                                    },
                                    enabled = !anyBusy && (!canStart || ownerReviewReady),
                                ) {
                                    Text(decision?.label ?: "Reconnect")
                                }
                            } else if (decision?.restartRequired != true) {
                                StatusPill(
                                    label = when {
                                        state.residentOwner != null -> "Verified"
                                        !state.isSignedIn && serving -> "Running"
                                        !state.isSignedIn -> "Signed out"
                                        state.agentConnected -> "Connected"
                                        else -> "Standby"
                                    },
                                    tone = when {
                                        state.residentOwner != null -> StatusTone.Ok
                                        state.agentConnected || serving -> StatusTone.Active
                                        else -> StatusTone.Neutral
                                    },
                                )
                            }
                        },
                    )
                }
                if (state.isSignedIn) {
                    val orgName = state.profile?.organizationLabel.orEmpty()
                    val expiry = formatShortDate(state.signIn.keyExpiresAtMs)
                    if (orgName.isNotBlank() || expiry.isNotBlank()) {
                        item {
                            val detail = buildList {
                                if (orgName.isNotBlank()) add(orgName)
                                if (expiry.isNotBlank()) add("Device key expires $expiry")
                            }.joinToString(" - ")
                            SettingsActionRow(
                                title = "Device custody",
                                summary = detail,
                                leadingIcon = Icons.Rounded.Shield,
                                trailingContent = {
                                    StatusPill(label = "Hardware bound", tone = StatusTone.Ok)
                                },
                            )
                        }
                    }
                }
            }
        }

        if (state.isSignedIn) {
            item(key = "google_header") { SettingsSectionHeader(title = "Google accounts") }
            item(key = "google_group") {
                SettingsCardGroup {
                    state.googleAccounts.forEach { account ->
                        item {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp)) {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    itemVerticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.padding(end = 8.dp)) {
                                        Text(account.email, style = MaterialTheme.typography.titleMedium)
                                        account.permissionLines.forEach { line ->
                                            Text(line, style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                    TextButton(
                                        onClick = { disconnectTarget = account },
                                        enabled = state.canConnectGoogle && account.canDisconnect,
                                    ) { Text("Disconnect", color = MaterialTheme.colorScheme.error) }
                                }
                                GoogleError(state, GoogleStep.DISCONNECT, account.grantId)
                            }
                        }
                    }
                    when {
                        state.googleLeaseUpgradeNeeded -> item {
                            SettingsActionRow(
                                title = "Verify Alpha sign-in", leadingIcon = Icons.Rounded.VerifiedUser,
                                enabled = !anyBusy && state.platformConnected, showChevron = true,
                                onClick = onUpgradeGoogleMailLease,
                            )
                            GoogleError(state, GoogleStep.VERIFY)
                        }
                        state.awaitingGoogleReturn -> item {
                            SettingsActionRow(
                                title = "Check accounts", summary = "Finish connecting in your browser first.",
                                leadingIcon = Icons.Rounded.Refresh, enabled = !anyBusy && state.platformConnected,
                                onClick = onRefresh,
                            )
                        }
                        !state.googleAccountsKnown || !state.platformConnected ||
                            !state.signIn.signedIn || state.signIn.credentialId.isNullOrBlank() -> item {
                            SettingsActionRow(
                                title = if (state.loading) "Checking Google accounts…" else "Check Google accounts",
                                leadingIcon = Icons.Rounded.Refresh, enabled = !anyBusy, onClick = onRefresh,
                            )
                        }
                        else -> {
                            item {
                                SettingsActionRow(
                                    title = if (state.googleAccounts.isEmpty()) "Connect Gmail & Calendar" else "Gmail & Calendar",
                                    summary = "Read, manage and send mail. Read and edit events.",
                                    leadingIcon = Icons.Rounded.Mail, showChevron = true,
                                    enabled = state.canConnectGoogle,
                                    onClick = { onConnectGoogle(null, state.signIn) },
                                )
                                GoogleError(state, GoogleStep.MAIL)
                            }
                            item {
                                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp)) {
                                    Text("Google Drive", style = MaterialTheme.typography.titleMedium)
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(
                                            onClick = { onConnectGoogle(GoogleDriveAccess.READ, state.signIn) },
                                            enabled = state.canConnectGoogle,
                                            modifier = Modifier.semantics { contentDescription = "Read Drive files" },
                                        ) { Text("Read only") }
                                        OutlinedButton(
                                            onClick = { onConnectGoogle(GoogleDriveAccess.MANAGE, state.signIn) },
                                            enabled = state.canConnectGoogle,
                                            modifier = Modifier.semantics { contentDescription = "Read and manage Drive files" },
                                        ) { Text("Read and manage") }
                                    }
                                    GoogleError(state, GoogleStep.DRIVE)
                                }
                            }
                        }
                    }
                }
            }
            item(key = "google_agent_header") { SettingsSectionHeader(title = "Alpha permissions") }
            item(key = "google_agent_access") {
                SettingsCardGroup {
                    item {
                        SettingsSwitchRow(
                            title = "Gmail changes",
                            titleModifier = Modifier.semantics { contentDescription = "Allow Alpha Gmail changes" },
                            checked = state.agentGmailChangesAllowed, enabled = state.canEditGoogle,
                            leadingIcon = Icons.Rounded.Mail,
                            onCheckedChange = { enabled ->
                                onUpdateGoogleConsent(enabled, state.agentCalendarEditsAllowed, state.agentDriveChangesAllowed, state.signIn)
                            },
                        )
                    }
                    item {
                        SettingsSwitchRow(
                            title = "Calendar edits",
                            titleModifier = Modifier.semantics { contentDescription = "Allow Alpha Calendar edits" },
                            checked = state.agentCalendarEditsAllowed, enabled = state.canEditGoogle,
                            leadingIcon = Icons.Rounded.CalendarMonth,
                            onCheckedChange = { enabled ->
                                onUpdateGoogleConsent(state.agentGmailChangesAllowed, enabled, state.agentDriveChangesAllowed, state.signIn)
                            },
                        )
                    }
                    item {
                        SettingsSwitchRow(
                            title = "Drive changes",
                            titleModifier = Modifier.semantics { contentDescription = "Allow Alpha Drive changes" },
                            checked = state.agentDriveChangesAllowed, enabled = state.canEditGoogle,
                            leadingIcon = Icons.Rounded.Folder,
                            onCheckedChange = { enabled ->
                                onUpdateGoogleConsent(state.agentGmailChangesAllowed, state.agentCalendarEditsAllowed, enabled, state.signIn)
                            },
                        )
                        GoogleError(state, GoogleStep.CONSENT)
                    }
                }
            }

            item(key = "billing_header") {
                SettingsSectionHeader(title = "Plan & billing")
            }

            item(key = "billing_group") {
                SettingsCardGroup {
                    val plan = state.plan
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = plan?.planDisplayName ?: "Plan status",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    val subSummary = when {
                                        plan == null -> "Refresh to check your plan."
                                        state.needsCloudPlan && state.hasPlanChoices -> "Choose a plan or redeem a code to use Alpha Cloud."
                                        state.needsCloudPlan -> "Redeem a code or refresh to check available plans."
                                        plan.sponsoredInference && !plan.includedPlanUsage -> "Chat included"
                                        plan.lifetimePro -> "Complimentary lifetime membership"
                                        plan.planSource == "subscription" && plan.cancelAtPeriodEnd && plan.effectiveUntilMs != null ->
                                            "Cancels on ${formatShortDate(plan.effectiveUntilMs)}"
                                        plan.effectiveUntilMs != null ->
                                            "Active through ${formatShortDate(plan.effectiveUntilMs)}"
                                        plan.includedPlanUsage -> "Active membership"
                                        else -> plan.allowanceLabel ?: "Credit balance"
                                    }
                                    Text(
                                        text = subSummary,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                StatusPill(
                                    label = when {
                                        plan == null -> "Unavailable"
                                        state.needsCloudPlan -> "AI off"
                                        plan.includedPlanUsage -> plan.usageLabel
                                        plan.cancelAtPeriodEnd -> "Ending"
                                        else -> plan.formattedBalance
                                    },
                                    tone = when {
                                        plan == null || state.needsCloudPlan -> StatusTone.Neutral
                                        plan.planSource == "subscription" && plan.cancelAtPeriodEnd -> StatusTone.Warn
                                        else -> StatusTone.Ok
                                    },
                                )
                            }

                            plan?.personalComputeLabel?.let { Text(it) }
                            if (plan?.planSource == "grant" && plan.subscriptionId != null && plan.subscriptionPlanName != null) {
                                Text(
                                    text = "Paid subscription: ${plan.subscriptionPlanName}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }

                            state.checkoutNotice?.let { Text(it) }
                            if (state.canCheckPayment) {
                                OutlinedButton(onClick = onCheckPayment) { Text("Check payment status") }
                            }
                            state.codeNotice?.let { Text(it) }
                            val usagePct = plan?.usagePercent
                            if (usagePct != null) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    LinearProgressIndicator(
                                        progress = { usagePct / 100f },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    val resetDate = formatShortDate(plan.allowanceResetsAtMs)
                                    val resetLabel = if (resetDate.isNotBlank()) " - Resets $resetDate" else ""
                                    Text(
                                        text = "Monthly allowance: $usagePct% used$resetLabel",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                if (state.hasBillingCustomer) {
                                    Button(
                                        onClick = onOpenBillingPortal,
                                        enabled = !anyBusy && !state.codePending && !state.awaitingBillingPageReturn && state.checkoutPendingUntil == null,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Manage billing")
                                    }
                                }
                                state.availableSubscriptionControl?.let { action ->
                                    val cancel = action == SubscriptionControl.CANCEL
                                    OutlinedButton(
                                        onClick = { if (cancel) cancellation.ask() else onKeepSubscription() },
                                        enabled = !anyBusy,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text(if (cancel) "Cancel subscription" else "Keep subscription")
                                    }
                                }
                            }
                        }
                    }

                    if (plan != null && state.hasPlanChoices) state.offers.forEach { offer ->
                        val isCurrent = plan.planSource != "free" && plan.subscriptionPlanKey == offer.key
                        val available = state.canChoosePlan(offer)
                        item {
                            SettingsActionRow(
                                title = offer.name,
                                summary = offer.priceAndUsage,
                                leadingIcon = Icons.Rounded.CreditCard,
                                enabled = available,
                                onClick = if (!available) null else {
                                    { onChoosePlan(offer.key) }
                                },
                                trailingContent = {
                                    StatusPill(
                                        label = when {
                                            isCurrent -> "Current"
                                            !available -> "Unavailable"
                                            plan.planSource == "free" -> "Choose"
                                            else -> "Review"
                                        },
                                        tone = if (isCurrent) StatusTone.Ok else if (available) StatusTone.Active else StatusTone.Neutral,
                                    )
                                },
                            )
                        }
                    }

                    if (plan != null && !plan.lifetimePro) item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "Redeem a subscription code",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            val redeemInputIssue = state.codeIssue(redeemInput, redeem = true)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                OutlinedTextField(
                                    value = redeemInput,
                                    isError = redeemInputIssue != null,
                                    onValueChange = { redeemInput = it },
                                    placeholder = { Text("XXXX-XXXX-XXXX") },
                                    singleLine = true,
                                    enabled = !anyBusy,
                                    modifier = Modifier.weight(1f),
                                )
                                Button(
                                    onClick = {
                                        val code = redeemInput
                                        redeemInput = ""
                                        onRedeemCode(code)
                                    },
                                    enabled = state.canSubmitCode && redeemInput.isNotBlank() && redeemInputIssue == null,
                                ) {
                                    Text("Redeem")
                                }
                            }
                            redeemInputIssue?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }

            if (!state.billingManagementNotice.isNullOrBlank()) {
                item(key = "billing_management_notice") {
                    SettingsInfoBanner(
                        icon = Icons.Rounded.CreditCard,
                        text = state.billingManagementNotice,
                    )
                }
            }

            if (state.invoices.isNotEmpty()) {
                item(key = "invoices_header") {
                    SettingsSectionHeader(title = "Recent invoices")
                }
                item(key = "invoices_group") {
                    SettingsCardGroup {
                        state.invoices.take(6).forEach { invoice ->
                            item {
                                val dateLabel = formatShortDate(invoice.dateMs)
                                SettingsActionRow(
                                    title = invoice.number,
                                    summary = listOf(invoice.formattedAmount, dateLabel)
                                        .filter { it.isNotBlank() }
                                        .joinToString(" - "),
                                    leadingIcon = Icons.AutoMirrored.Rounded.ReceiptLong,
                                    enabled = !anyBusy && !state.codePending && !state.awaitingBillingPageReturn && state.checkoutPendingUntil == null,
                                    showChevron = invoice.hostedInvoiceUrl != null,
                                    onClick = invoice.hostedInvoiceUrl?.let { url ->
                                        { onOpenInvoice(url) }
                                    },
                                    trailingContent = {
                                        StatusPill(
                                            label = invoice.status.replaceFirstChar { it.uppercase() },
                                            tone = if (invoice.status == "paid") StatusTone.Ok else StatusTone.Warn,
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            }

            item(key = "referrals_header") {
                SettingsSectionHeader(title = "Referrals")
            }

            item(key = "referrals_group") {
                SettingsCardGroup {
                    val referral = state.referral
                    if (referral != null) {
                        item {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Your referral code",
                                            style = MaterialTheme.typography.titleMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        Text(
                                            text = referral.code,
                                            style = MaterialTheme.typography.titleLarge,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                    StatusPill(
                                        label = "${referral.totalReferrals} referred",
                                        tone = if (referral.isActive) StatusTone.Ok else StatusTone.Neutral,
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    OutlinedButton(
                                        onClick = onCopyReferralCode,
                                        enabled = state.canUseCodes,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.ContentCopy,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Copy")
                                    }
                                    Button(
                                        onClick = onShareReferralCode,
                                        enabled = state.canUseCodes,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Share,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Share")
                                    }
                                }
                            }
                        }
                    } else {
                        item {
                            SettingsActionRow(
                                title = "Your referral code",
                                summary = "Referral status unavailable from Alpha Cloud.",
                                leadingIcon = Icons.Rounded.CardGiftcard,
                            )
                        }
                    }

                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "Apply a friend's referral code",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            val referralInputIssue = state.codeIssue(referralInput, redeem = false)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                OutlinedTextField(
                                    value = referralInput,
                                    isError = referralInputIssue != null,
                                    onValueChange = { referralInput = it },
                                    placeholder = { Text("Referral code") },
                                    singleLine = true,
                                    enabled = !anyBusy,
                                    modifier = Modifier.weight(1f),
                                )
                                Button(
                                    onClick = {
                                        val code = referralInput
                                        referralInput = ""
                                        onApplyReferralCode(code)
                                    },
                                    enabled = state.canSubmitCode && referralInput.isNotBlank() && referralInputIssue == null,
                                ) {
                                    Text("Apply")
                                }
                            }
                            referralInputIssue?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
        }

        item(key = "account_footer") {
            SettingsInfoBanner(
                icon = Icons.Rounded.Shield,
                text = "Your account credentials stay secured on this device. Settings never stores raw cloud tokens on disk.",
            )
        }

        item(key = "account_bottom_spacer") {
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun GoogleError(state: AccountBillingUiState, step: GoogleStep, grant: String? = null) {
    val problem = state.googleError?.takeIf { it.step == step && it.grantId == grant } ?: return
    val inset = if (step == GoogleStep.DRIVE || step == GoogleStep.DISCONNECT) 0.dp else 18.dp
    Text(
        problem.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
        modifier = Modifier.fillMaxWidth().padding(horizontal = inset, vertical = 8.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

package ai.alphacompute.os.settings.screens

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
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Mail
import androidx.compose.material.icons.rounded.PersonAdd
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
) {
    LifecycleResumeEffect(Unit) { onPauseOrDispose { onLeave() } }
    review ?: return
    val due = formatCents(review.dueNowCents, review.offer.currency)
    val starts = if (review.direction == SubscriptionControl.DOWNGRADE) {
        "The change takes effect on ${formatShortDate(review.effectiveAt)}."
    } else "The change takes effect immediately."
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AccountBillingScreen(
    state: AccountBillingUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onOpenSignIn: () -> Unit,
    onStartGoogleSignIn: () -> Unit,
    onOpenEmailSignIn: () -> Unit,
    onCloseEmailSignIn: () -> Unit,
    onSendEmailCode: (String) -> Unit,
    onVerifyEmailCode: (String) -> Unit,
    onSignOut: () -> Unit,
    onChoosePlan: (String) -> Unit,
    onOpenBillingPortal: () -> Unit,
    onOpenInvoice: (String) -> Unit,
    onCancelSubscription: () -> Unit,
    onKeepSubscription: () -> Unit,
    onRedeemCode: (String) -> Unit,
    onCopyReferralCode: (String) -> Unit,
    onShareReferralCode: (String) -> Unit,
    onApplyReferralCode: (String) -> Unit,
    onConnectGoogle: (GoogleDriveAccess?, SignInAccountInfo) -> Unit,
    onDisconnectGoogle: (String) -> Unit,
    onUpdateGoogleConsent: (gmailChanges: Boolean, calendarEdits: Boolean, driveChanges: Boolean, reviewed: SignInAccountInfo) -> Unit,
    onReconnectResidentAgent: () -> Unit = {},
    onUpgradeGoogleMailLease: () -> Unit = {},
) {
    val anyBusy = state.loading || state.busyAction != null
    var showSignOutConfirm by remember(state.signIn, anyBusy) { mutableStateOf(false) }
    var showCancelSubConfirm by remember(state.signIn, state.plan, anyBusy) { mutableStateOf(false) }
    var disconnectTarget by remember(state.signIn, state.googleAccounts, anyBusy) { mutableStateOf<GoogleAccountLink?>(null) }
    var redeemInput by remember(state.signIn) { mutableStateOf("") }
    var referralInput by remember(state.signIn) { mutableStateOf("") }
    var emailInput by remember(state.signIn) { mutableStateOf(state.emailSignIn.email) }
    var otpInput by remember(state.signIn, state.emailSignIn.attemptId) { mutableStateOf("") }

    LaunchedEffect(state.emailSignIn.active, state.emailSignIn.awaitingCode, state.emailSignIn.awaitingSecondFactor) {
        if (!state.emailSignIn.awaitingCode || state.emailSignIn.awaitingSecondFactor) {
            otpInput = ""
        }
        if (!state.emailSignIn.active && state.emailSignIn.email.isBlank()) {
            emailInput = ""
        }
    }

    if (showSignOutConfirm) {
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

    if (showCancelSubConfirm && state.availableSubscriptionControl == SubscriptionControl.CANCEL) {
        AlertDialog(
            onDismissRequest = { showCancelSubConfirm = false },
            title = { Text("Cancel subscription at period end?") },
            text = {
                val end = formatShortDate(state.plan?.subscriptionPeriodEndMs)
                Text("Your paid subscription stays active through $end. It will end without renewing.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showCancelSubConfirm = false
                        onCancelSubscription()
                    },
                ) {
                    Text("Cancel subscription", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCancelSubConfirm = false }) {
                    Text("Keep subscription")
                }
            },
        )
    }

    disconnectTarget?.let { account ->
        AlertDialog(
            onDismissRequest = { disconnectTarget = null },
            title = { Text("Disconnect Google account?") },
            text = {
                Text("Remove ${account.email} from Alpha Cloud? Inbox and Calendar sync for this account will stop.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val grantId = account.grantId
                        disconnectTarget = null
                        onDisconnectGoogle(grantId)
                    },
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
                                        state.profile != null -> state.profile.name.ifBlank { state.profile.primaryContact }
                                        state.isSignedIn -> "Alpha Cloud Account"
                                        else -> "Sign in to Alpha Cloud"
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = when {
                                        state.profile != null -> state.profile.primaryContact
                                        state.signIn.userId != null -> "User ${state.signIn.userId}"
                                        !state.platformConnected -> "Connect to Alpha to sign in and manage billing."
                                        else -> "Sign in to see your plan and manage your account."
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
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
                            Button(
                                onClick = onOpenSignIn,
                                enabled = !anyBusy && state.platformConnected,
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
                                    enabled = !anyBusy && state.platformConnected && state.signIn.googleEnabled,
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
                                    enabled = !anyBusy && state.platformConnected && state.signIn.emailEnabled,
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
                            if (state.emailSignIn.active) {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    OutlinedTextField(
                                        value = emailInput,
                                        onValueChange = { emailInput = it },
                                        label = { Text("Email address") },
                                        singleLine = true,
                                        enabled = !state.emailSignIn.busy,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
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
                                            if (state.emailSignIn.awaitingCode) {
                                                onVerifyEmailCode(otpInput)
                                            } else {
                                                onSendEmailCode(emailInput)
                                            }
                                        },
                                        enabled = !state.emailSignIn.busy,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(
                                            when {
                                                state.emailSignIn.awaitingSecondFactor -> "Confirm second factor"
                                                state.emailSignIn.awaitingCode -> "Verify code"
                                                else -> "Send sign-in code"
                                            },
                                        )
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
                    val ownerSummary = when {
                        isReconnecting -> "Reconnecting Alpha service..."
                        state.residentOwner != null ->
                            "Connected (${state.residentOwner.role.lowercase()})"
                        !state.isSignedIn -> "Sign in to connect your cloud session"
                        state.agentConnected -> "Connected"
                        else -> "Offline - tap Reconnect after signing in"
                    }
                    SettingsActionRow(
                        title = "Alpha service",
                        summary = ownerSummary,
                        leadingIcon = Icons.Rounded.VerifiedUser,
                        onClick = if (state.isSignedIn && !isReconnecting && state.agentRecoveryStatus == AgentRecoveryStatus.NEEDS_RETRY) {
                            onReconnectResidentAgent
                        } else {
                            null
                        },
                        trailingContent = {
                            if (isReconnecting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                )
                            } else if (state.isSignedIn && state.agentRecoveryStatus == AgentRecoveryStatus.NEEDS_RETRY) {
                                OutlinedButton(
                                    onClick = onReconnectResidentAgent,
                                    enabled = !anyBusy,
                                ) {
                                    Text("Reconnect")
                                }
                            } else {
                                StatusPill(
                                    label = when {
                                        state.residentOwner != null -> "Verified"
                                        !state.isSignedIn -> "Signed out"
                                        state.agentConnected -> "Connected"
                                        else -> "Standby"
                                    },
                                    tone = when {
                                        state.residentOwner != null -> StatusTone.Ok
                                        state.agentConnected -> StatusTone.Active
                                        else -> StatusTone.Neutral
                                    },
                                )
                            }
                        },
                    )
                }
                if (state.isSignedIn) {
                    val orgName = state.profile?.organizationName?.takeIf { it.isNotBlank() }
                        ?: state.profile?.organizationId?.takeIf { it.isNotBlank() }
                        ?: state.signIn.organizationId.orEmpty()
                    val expiry = formatShortDate(state.signIn.keyExpiresAtMs)
                    if (orgName.isNotBlank() || expiry.isNotBlank()) {
                        item {
                            val detail = buildList {
                                if (orgName.isNotBlank()) add("Org: $orgName")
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
                                        plan == null -> "Tap refresh to read live billing limits from Alpha Cloud."
                                        plan.lifetimePro -> "Complimentary lifetime membership"
                                        plan.planSource == "subscription" && plan.cancelAtPeriodEnd && plan.effectiveUntilMs != null ->
                                            "Cancels on ${formatShortDate(plan.effectiveUntilMs)}"
                                        plan.effectiveUntilMs != null ->
                                            "Active through ${formatShortDate(plan.effectiveUntilMs)}"
                                        plan.includedPlanUsage -> "Active membership"
                                        else -> "Credit balance ${plan.formattedBalance}"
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
                                        plan.includedPlanUsage -> plan.usageLabel
                                        plan.cancelAtPeriodEnd -> "Ending"
                                        else -> plan.formattedBalance
                                    },
                                    tone = when {
                                        plan == null -> StatusTone.Neutral
                                        plan.planSource == "subscription" && plan.cancelAtPeriodEnd -> StatusTone.Warn
                                        else -> StatusTone.Ok
                                    },
                                )
                            }

                            if (plan?.planSource == "grant" && plan.subscriptionId != null && plan.subscriptionPlanName != null) {
                                Text(
                                    text = "Paid subscription: ${plan.subscriptionPlanName}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }

                            state.checkoutNotice?.let { Text(it) }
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
                                        enabled = !anyBusy && !state.awaitingBillingPageReturn && state.checkoutPendingUntil == null,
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
                                        onClick = { if (cancel) showCancelSubConfirm = true else onKeepSubscription() },
                                        enabled = !anyBusy,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text(if (cancel) "Cancel subscription" else "Keep subscription")
                                    }
                                }
                            }
                        }
                    }

                    if (plan != null && !plan.lifetimePro) state.offers.forEach { offer ->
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
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                OutlinedTextField(
                                    value = redeemInput,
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
                                    enabled = !anyBusy && redeemInput.isNotBlank(),
                                ) {
                                    Text("Redeem")
                                }
                            }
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
                                    enabled = state.checkoutPendingUntil == null,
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
                                        onClick = { onCopyReferralCode(referral.code) },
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
                                        onClick = { onShareReferralCode(referral.code) },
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
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                OutlinedTextField(
                                    value = referralInput,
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
                                    enabled = !anyBusy && referralInput.isNotBlank(),
                                ) {
                                    Text("Apply")
                                }
                            }
                        }
                    }
                }
            }

            item(key = "google_header") {
                val googleHeading = if (state.googleAccounts.isEmpty()) {
                    "Google accounts"
                } else {
                    "Google accounts (${state.googleAccounts.size} connected)"
                }
                SettingsSectionHeader(title = googleHeading)
            }

            if (state.awaitingGoogleReturn) {
                item(key = "google_awaiting_banner") {
                    SettingsCardGroup {
                        item {
                            SettingsActionRow(
                                title = "Finish connecting Google in your browser",
                                summary = "Tap Check accounts after approving access.",
                                leadingIcon = Icons.Rounded.Refresh,
                                onClick = onRefresh,
                                trailingContent = {
                                    OutlinedButton(
                                        onClick = onRefresh,
                                        enabled = !anyBusy,
                                    ) {
                                        Text("Check accounts")
                                    }
                                },
                            )
                        }
                    }
                }
            }

            if (state.googleLeaseUpgradeNeeded) {
                item(key = "google_lease_banner") {
                    SettingsCardGroup {
                        item {
                            SettingsActionRow(
                                title = "Verify sign-in for Google mail",
                                summary = "Confirm your Alpha sign-in once to list connected Google accounts.",
                                leadingIcon = Icons.Rounded.VerifiedUser,
                                onClick = onUpgradeGoogleMailLease,
                                trailingContent = {
                                    Button(
                                        onClick = onUpgradeGoogleMailLease,
                                        enabled = !anyBusy,
                                    ) {
                                        Text("Verify")
                                    }
                                },
                            )
                        }
                    }
                }
            }

            item(key = "google_group") {
                SettingsCardGroup {
                    if (state.googleAccounts.isEmpty()) {
                        item {
                            SettingsActionRow(
                                title = "No Google account connected",
                                summary = "Connect Google to unlock native Inbox and Calendar sync.",
                                leadingIcon = Icons.Rounded.Mail,
                                trailingContent = {
                                    StatusPill(label = "Not linked", tone = StatusTone.Neutral)
                                },
                            )
                        }
                    } else {
                        state.googleAccounts.forEach { account ->
                            item {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 20.dp, vertical = 16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = account.email,
                                                style = MaterialTheme.typography.titleMedium,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (account.linkedAt.isNotBlank()) {
                                                Text(
                                                    text = "Linked ${account.linkedAt.take(10)}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                        OutlinedButton(
                                            onClick = { disconnectTarget = account },
                                            enabled = !anyBusy && account.grantId.isNotBlank(),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.LinkOff,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Disconnect")
                                        }
                                    }
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        if (account.canReadMail) {
                                            StatusPill(label = "Gmail read", tone = StatusTone.Ok)
                                        }
                                        if (account.canModifyMail) {
                                            StatusPill(label = "Gmail manage", tone = StatusTone.Active)
                                        }
                                        if (account.canSendMail) {
                                            StatusPill(label = "Gmail send", tone = StatusTone.Active)
                                        }
                                        if (account.canUseCalendar) {
                                            StatusPill(label = "Calendar", tone = StatusTone.Ok)
                                        }
                                        if (account.canReadDrive) {
                                            StatusPill(
                                                label = if (account.canManageDrive) "Drive manage" else "Drive read",
                                                tone = if (account.canManageDrive) StatusTone.Active else StatusTone.Ok,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 14.dp),
                        ) {
                            Button(
                                onClick = { onConnectGoogle(null, state.signIn) },
                                enabled = !anyBusy,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PersonAdd,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    if (state.googleAccounts.isEmpty()) {
                                        "Connect Google account"
                                    } else {
                                        "Add another Google account"
                                    },
                                )
                            }
                        }
                    }

                    item {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("Connect Google Drive", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Choose what to request from Google. You control Alpha’s ability to make changes separately.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = { onConnectGoogle(GoogleDriveAccess.READ, state.signIn) },
                                    enabled = !anyBusy && state.platformConnected,
                                ) { Text("Read Drive files") }
                                OutlinedButton(
                                    onClick = { onConnectGoogle(GoogleDriveAccess.MANAGE, state.signIn) },
                                    enabled = !anyBusy && state.platformConnected,
                                ) { Text("Read and manage Drive files") }
                            }
                        }
                    }

                    item {
                        SettingsSwitchRow(
                            title = "Allow Alpha Gmail changes",
                            summary = "Let Alpha draft, archive, or label emails when asked.",
                            checked = state.agentGmailChangesAllowed,
                            enabled = !anyBusy && state.loaded && state.platformConnected,
                            leadingIcon = Icons.Rounded.Mail,
                            onCheckedChange = { enabled ->
                                onUpdateGoogleConsent(enabled, state.agentCalendarEditsAllowed, state.agentDriveChangesAllowed, state.signIn)
                            },
                        )
                    }

                    item {
                        SettingsSwitchRow(
                            title = "Allow Alpha Calendar edits",
                            summary = "Let Alpha create or update Google Calendar events.",
                            checked = state.agentCalendarEditsAllowed,
                            enabled = !anyBusy && state.loaded && state.platformConnected,
                            leadingIcon = Icons.Rounded.CalendarMonth,
                            onCheckedChange = { enabled ->
                                onUpdateGoogleConsent(state.agentGmailChangesAllowed, enabled, state.agentDriveChangesAllowed, state.signIn)
                            },
                        )
                    }
                    item {
                        SettingsSwitchRow(
                            title = "Allow Alpha Drive changes",
                            summary = "Allow Alpha to request edits to files on connected Google Drive accounts.",
                            checked = state.agentDriveChangesAllowed,
                            enabled = !anyBusy && state.loaded && state.platformConnected && state.signIn.signedIn,
                            leadingIcon = Icons.Rounded.Folder,
                            onCheckedChange = { enabled ->
                                onUpdateGoogleConsent(state.agentGmailChangesAllowed, state.agentCalendarEditsAllowed, enabled, state.signIn)
                            },
                        )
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

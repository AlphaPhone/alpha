package ai.alphacompute.nativeapp.wallet

import ai.alphacompute.nativeui.theme.AlphaTheme
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WalletScreen(
    uiState: WalletUiState,
    onRefresh: () -> Unit,
    onCreateWallet: () -> Unit,
    onSwitchWallet: (Boolean) -> Unit,
    onOpenReceive: () -> Unit,
    onSelectReceiveFamily: (WalletFamily) -> Unit,
    onCopyAddress: (String) -> Unit,
    onOpenSend: () -> Unit,
    onSelectSendHolding: (WalletHolding) -> Unit,
    onUpdateSendRecipient: (String) -> Unit,
    onUpdateSendAmount: (String) -> Unit,
    onFillMaxAmount: () -> Unit,
    onSubmitSendForReview: () -> Unit,
    onOpenTransferReview: (Long) -> Unit,
    onApproveActiveReview: () -> Unit,
    onDeclineTransferRequest: (Long) -> Unit,
    onResolveAgentApproval: (AgentApprovalItem, Boolean) -> Unit,
    onCloseSheet: () -> Unit,
    onDismissNotice: () -> Unit,
    onCoverChanged: (Any, Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val semantic = AlphaTheme.colors

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.AccountBalanceWallet,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = "Wallet",
                    style = MaterialTheme.typography.headlineSmall,
                    color = colors.onBackground,
                )
            }
            IconButton(onClick = onRefresh, enabled = !uiState.isLoading) {
                if (uiState.isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = colors.primary,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Refresh wallet",
                        tint = colors.onSurface,
                    )
                }
            }
        }

        if (uiState.noticeMessage != null || uiState.errorMessage != null) {
            val isError = uiState.errorMessage != null
            val message = uiState.errorMessage ?: uiState.noticeMessage.orEmpty()
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                shape = RoundedCornerShape(14.dp),
                color = if (isError) semantic.errorContainer else colors.surfaceContainerLow,
                border = BorderStroke(1.dp, if (isError) semantic.error.copy(alpha = 0.6f) else colors.outlineVariant),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isError) colors.onSurface else colors.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismissNotice, modifier = Modifier.size(26.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Dismiss",
                            tint = colors.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }

        when (uiState.custody) {
            WalletCustody.UNLINKED -> {
                WalletStateCard(
                    icon = Icons.Rounded.LinkOff,
                    title = "Connect Alpha Core",
                    description = "Wallet keys and transaction approvals are sealed inside the Alpha Core Resident Agent. Open or connect Alpha Core to view balances and approve transfers.",
                    primaryLabel = "Retry connection",
                    isBusy = uiState.isLoading,
                    onPrimary = onRefresh,
                )
            }
            WalletCustody.NONE -> {
                WalletStateCard(
                    icon = Icons.Rounded.Shield,
                    title = if (uiState.canHold) "Set up Alpha Wallet" else "Device storage key required",
                    description = if (uiState.canHold) {
                        "Create a hardware-sealed self-custody wallet managed by your local Resident Agent. Every outbound transfer requires explicit review and device confirmation."
                    } else {
                        "This device has not provisioned a storage key yet. Unlock Alpha Core and try again."
                    },
                    primaryLabel = if (uiState.canHold) "Create Wallet" else "Check again",
                    isBusy = uiState.isMutatingCustody || uiState.isLoading,
                    onPrimary = if (uiState.canHold) onCreateWallet else onRefresh,
                )
            }
            WalletCustody.OFF -> {
                WalletStateCard(
                    icon = Icons.Rounded.PowerSettingsNew,
                    title = "Wallet paused",
                    description = "Your sealed wallet is currently switched off. Turn it back on to view live balances, receive addresses, and approve transfers.",
                    primaryLabel = "Turn Wallet On",
                    isBusy = uiState.isMutatingCustody,
                    onPrimary = { onSwitchWallet(true) },
                )
            }
            WalletCustody.READY, WalletCustody.UNAVAILABLE -> {
                WalletReadyContent(
                    uiState = uiState,
                    onOpenReceive = onOpenReceive,
                    onOpenSend = onOpenSend,
                    onOpenTransferReview = onOpenTransferReview,
                    onDeclineTransferRequest = onDeclineTransferRequest,
                    onResolveAgentApproval = onResolveAgentApproval,
                    onTurnOff = { onSwitchWallet(false) },
                )
            }
        }
    }

    if (uiState.activeSheet != WalletSheet.NONE) {
        val coverToken = remember { Any() }
        DisposableEffect(coverToken) {
            onCoverChanged(coverToken, true)
            onDispose { onCoverChanged(coverToken, false) }
        }
    }

    when (uiState.activeSheet) {
        WalletSheet.NONE -> Unit
        WalletSheet.RECEIVE -> {
            ModalBottomSheet(
                onDismissRequest = onCloseSheet,
                containerColor = colors.surfaceContainerLow,
                contentColor = colors.onSurface,
            ) {
                ReceiveSheetContent(
                    accounts = uiState.accounts,
                    selectedFamily = uiState.selectedReceiveFamily,
                    copiedAddress = uiState.copiedAddress,
                    onSelectFamily = onSelectReceiveFamily,
                    onCopyAddress = onCopyAddress,
                )
            }
        }
        WalletSheet.SEND -> {
            ModalBottomSheet(
                onDismissRequest = onCloseSheet,
                containerColor = colors.surfaceContainerLow,
                contentColor = colors.onSurface,
            ) {
                SendSheetContent(
                    uiState = uiState,
                    onSelectHolding = onSelectSendHolding,
                    onRecipientChange = onUpdateSendRecipient,
                    onAmountChange = onUpdateSendAmount,
                    onFillMax = onFillMaxAmount,
                    onSubmitForReview = onSubmitSendForReview,
                )
            }
        }
        WalletSheet.REVIEW_TRANSFER -> {
            ModalBottomSheet(
                onDismissRequest = onCloseSheet,
                containerColor = colors.surfaceContainerLow,
                contentColor = colors.onSurface,
            ) {
                ReviewTransferSheetContent(
                    terms = uiState.activeReview,
                    isLoading = uiState.isReviewLoading,
                    isDeciding = uiState.isDeciding,
                    biometricAvailable = uiState.biometricAvailable,
                    onApprove = onApproveActiveReview,
                    onDecline = { id -> onDeclineTransferRequest(id) },
                )
            }
        }
    }
}

@Composable
private fun WalletStateCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    description: String,
    primaryLabel: String,
    isBusy: Boolean,
    onPrimary: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            color = colors.surfaceContainerLow,
            border = BorderStroke(1.dp, colors.outlineVariant),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.Start,
            ) {
                Surface(
                    shape = CircleShape,
                    color = colors.surfaceContainerHigh,
                    border = BorderStroke(1.dp, colors.outlineVariant),
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier
                            .padding(12.dp)
                            .size(24.dp),
                    )
                }
                Text(title, style = MaterialTheme.typography.titleLarge, color = colors.onSurface)
                Text(description, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                Spacer(modifier = Modifier.height(6.dp))
                Button(
                    onClick = onPrimary,
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = colors.onPrimary),
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = colors.onPrimary)
                    } else {
                        Text(primaryLabel)
                    }
                }
            }
        }
    }
}

@Composable
private fun WalletReadyContent(
    uiState: WalletUiState,
    onOpenReceive: () -> Unit,
    onOpenSend: () -> Unit,
    onOpenTransferReview: (Long) -> Unit,
    onDeclineTransferRequest: (Long) -> Unit,
    onResolveAgentApproval: (AgentApprovalItem, Boolean) -> Unit,
    onTurnOff: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val semantic = AlphaTheme.colors

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (uiState.custody == WalletCustody.UNAVAILABLE) {
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = semantic.warnContainer,
                    border = BorderStroke(1.dp, semantic.warn.copy(alpha = 0.6f)),
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = semantic.warn)
                        Text(
                            text = "Sealed keys are currently unavailable on this launch. Signing is disabled.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurface,
                        )
                    }
                }
            }
        }

        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                color = colors.surfaceContainerLow,
                border = BorderStroke(1.dp, colors.outlineVariant),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "TOTAL BALANCE",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                    )
                    Text(
                        text = uiState.primaryHeroBalanceText,
                        style = MaterialTheme.typography.displaySmall.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (uiState.secondaryHeroSummary.isNotBlank()) {
                        Text(
                            text = uiState.secondaryHeroSummary,
                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                            color = colors.onSurfaceVariant,
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            onClick = onOpenSend,
                            enabled = uiState.canSend,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = colors.onPrimary),
                        ) {
                            Icon(Icons.Rounded.ArrowUpward, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Send")
                        }
                        OutlinedButton(
                            onClick = onOpenReceive,
                            enabled = uiState.canReceive,
                            modifier = Modifier.weight(1f),
                            border = BorderStroke(1.dp, colors.outlineVariant),
                        ) {
                            Icon(Icons.Rounded.ArrowDownward, contentDescription = null, tint = colors.onSurface, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Receive", color = colors.onSurface)
                        }
                    }
                }
            }
        }

        if (uiState.pendingRequests.isNotEmpty() || uiState.pendingAgentApprovals.isNotEmpty()) {
            item {
                Text(
                    text = "Awaiting Your Approval (${uiState.totalPendingApprovalsCount})",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.primary,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            items(uiState.pendingRequests, key = { "req-${it.id}" }) { req ->
                PendingWalletRequestRow(
                    request = req,
                    isBusy = uiState.isDeciding,
                    onReview = { onOpenTransferReview(req.id) },
                    onDecline = { onDeclineTransferRequest(req.id) },
                )
            }
            items(uiState.pendingAgentApprovals, key = { "app-${it.id}" }) { item ->
                PendingAgentApprovalRow(
                    item = item,
                    isBusy = uiState.isDeciding,
                    onApprove = { onResolveAgentApproval(item, true) },
                    onDecline = { onResolveAgentApproval(item, false) },
                )
            }
        }

        item {
            Text(
                text = "Assets",
                style = MaterialTheme.typography.labelLarge,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }

        if (uiState.accounts.isEmpty() && uiState.holdings.isEmpty()) {
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = colors.surfaceContainerLow,
                    border = BorderStroke(1.dp, colors.outlineVariant),
                ) {
                    Text(
                        text = "No wallet accounts available yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        } else {
            items(uiState.accounts, key = { "acc-${it.family.wireName}" }) { account ->
                val isUnread = account.family in uiState.unreadFamilies
                val accountHoldings = uiState.holdings.filter { it.family == account.family }
                if (isUnread) {
                    AssetStatusRow(
                        title = account.network,
                        subtitle = WalletUnits.abbreviateAddress(account.address),
                        trailingText = "Unread",
                        isWarning = true,
                    )
                } else if (accountHoldings.isEmpty()) {
                    AssetStatusRow(
                        title = "0 ${account.nativeSymbol}",
                        subtitle = "${account.network} | ${WalletUnits.abbreviateAddress(account.address)}",
                        trailingText = if (account.connected) "0" else "Offline",
                        isWarning = !account.connected,
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        accountHoldings.forEach { holding ->
                            AssetStatusRow(
                                title = "${holding.formattedAmount} ${holding.symbol}",
                                subtitle = "${account.network} | ${WalletUnits.abbreviateAddress(account.address)}",
                                trailingText = holding.symbol,
                                isWarning = false,
                            )
                        }
                    }
                }
            }
        }

        item {
            Text(
                text = "Transaction History",
                style = MaterialTheme.typography.labelLarge,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
        }

        if (uiState.operations.isEmpty()) {
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = colors.surfaceContainerLow,
                    border = BorderStroke(1.dp, colors.outlineVariant),
                ) {
                    Text(
                        text = "No transfers recorded yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        } else {
            items(uiState.operations, key = { it.intentId }) { op ->
                TransactionHistoryRow(operation = op)
            }
        }

        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                TextButton(
                    onClick = onTurnOff,
                    enabled = !uiState.isMutatingCustody,
                ) {
                    Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Pause wallet", color = colors.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun PendingWalletRequestRow(
    request: WalletPendingRequest,
    isBusy: Boolean,
    onReview: () -> Unit,
    onDecline: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.6f)),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${request.amount} ${request.symbol}",
                    style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                    color = colors.onSurface,
                )
                Text(
                    text = if (request.isAgentAsked) "Agent request" else "Owner transfer",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.primary,
                )
            }
            Text(
                text = "To: ${WalletUnits.abbreviateAddress(request.recipient)} (${request.family.displayName})",
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = colors.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onReview,
                    enabled = !isBusy,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = colors.onPrimary),
                ) {
                    Text("Review")
                }
                OutlinedButton(
                    onClick = onDecline,
                    enabled = !isBusy,
                    border = BorderStroke(1.dp, colors.outlineVariant),
                ) {
                    Text("Decline", color = colors.onSurface)
                }
            }
        }
    }
}

@Composable
private fun PendingAgentApprovalRow(
    item: AgentApprovalItem,
    isBusy: Boolean,
    onApprove: () -> Unit,
    onDecline: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.6f)),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Rounded.VerifiedUser, contentDescription = null, tint = colors.primary, modifier = Modifier.size(18.dp))
                Text(item.summary, style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onApprove,
                    enabled = !isBusy,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = colors.onPrimary),
                ) {
                    Text("Approve")
                }
                OutlinedButton(
                    onClick = onDecline,
                    enabled = !isBusy,
                    border = BorderStroke(1.dp, colors.outlineVariant),
                ) {
                    Text("Reject", color = colors.onSurface)
                }
            }
        }
    }
}

@Composable
private fun AssetStatusRow(
    title: String,
    subtitle: String,
    trailingText: String,
    isWarning: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val semantic = AlphaTheme.colors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                    color = colors.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = trailingText,
                style = MaterialTheme.typography.labelMedium,
                color = if (isWarning) semantic.warn else colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun TransactionHistoryRow(operation: WalletOperation) {
    val colors = MaterialTheme.colorScheme
    val semantic = AlphaTheme.colors
    val dateLabel = remember(operation.reservedAtMs) {
        if (operation.reservedAtMs <= 0L) "" else SimpleDateFormat("MMM d, HH:mm", Locale.US).format(Date(operation.reservedAtMs))
    }
    val statusColor = when (operation.fate) {
        TransferFate.CONFIRMED -> semantic.ok
        TransferFate.PENDING -> colors.primary
        TransferFate.FAILED -> semantic.error
        TransferFate.NOT_SENT -> colors.onSurfaceVariant
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "${operation.formattedAmount} ${operation.symbol}",
                    style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                    color = colors.onSurface,
                )
                Text(
                    text = "To ${WalletUnits.abbreviateAddress(operation.recipient)}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = colors.onSurfaceVariant,
                )
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = operation.fate.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = statusColor,
                )
                if (dateLabel.isNotBlank()) {
                    Text(
                        text = dateLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun ReceiveSheetContent(
    accounts: List<WalletAccount>,
    selectedFamily: WalletFamily,
    copiedAddress: String?,
    onSelectFamily: (WalletFamily) -> Unit,
    onCopyAddress: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val activeAccount = accounts.firstOrNull { it.family == selectedFamily } ?: accounts.firstOrNull()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "Receive",
            style = MaterialTheme.typography.titleLarge,
            color = colors.onSurface,
            modifier = Modifier.align(Alignment.Start),
        )

        if (accounts.size > 1) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                accounts.forEach { acc ->
                    val selected = acc.family == activeAccount?.family
                    Surface(
                        onClick = { onSelectFamily(acc.family) },
                        modifier = Modifier.weight(1f),
                        shape = CircleShape,
                        color = if (selected) colors.primary else colors.surfaceContainer,
                        border = BorderStroke(1.dp, if (selected) colors.primary else colors.outlineVariant),
                    ) {
                        Box(
                            modifier = Modifier.padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = acc.network,
                                style = MaterialTheme.typography.labelLarge,
                                color = if (selected) colors.onPrimary else colors.onSurface,
                            )
                        }
                    }
                }
            }
        }

        if (activeAccount != null) {
            val qrMatrix = remember(activeAccount.address) {
                runCatching { WalletQrGenerator.encode(activeAccount.address) }.getOrNull()
            }
            if (qrMatrix != null) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = Color.White,
                    border = BorderStroke(1.dp, colors.outlineVariant),
                ) {
                    QrCodeVectorCanvas(
                        matrix = qrMatrix,
                        modifier = Modifier
                            .padding(16.dp)
                            .size(204.dp),
                    )
                }
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = colors.surfaceContainer,
                border = BorderStroke(1.dp, colors.outlineVariant),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "${activeAccount.network} Address",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                    )
                    Text(
                        text = activeAccount.address,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = colors.onSurface,
                    )
                }
            }

            val isCopied = copiedAddress == activeAccount.address
            Button(
                onClick = { onCopyAddress(activeAccount.address) },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = colors.onPrimary),
            ) {
                Icon(
                    imageVector = if (isCopied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(if (isCopied) "Address Copied" else "Copy Address")
            }
        }
    }
}

@Composable
private fun QrCodeVectorCanvas(
    matrix: QrMatrix,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        drawRect(color = Color.White)
        val quietModules = 2
        val total = matrix.size + quietModules * 2
        val cell = minOf(size.width, size.height) / total.toFloat()
        val offsetX = (size.width - cell * total) / 2f
        val offsetY = (size.height - cell * total) / 2f

        for (r in 0 until matrix.size) {
            for (c in 0 until matrix.size) {
                if (matrix.isDark(r, c)) {
                    drawRect(
                        color = Color.Black,
                        topLeft = Offset(offsetX + (c + quietModules) * cell, offsetY + (r + quietModules) * cell),
                        size = Size(cell + 0.5f, cell + 0.5f),
                    )
                }
            }
        }
    }
}

@Composable
private fun SendSheetContent(
    uiState: WalletUiState,
    onSelectHolding: (WalletHolding) -> Unit,
    onRecipientChange: (String) -> Unit,
    onAmountChange: (String) -> Unit,
    onFillMax: () -> Unit,
    onSubmitForReview: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val sendable = uiState.sendableHoldings
    val selected = WalletStore.resolveSelectedSendHolding(uiState)
    val draft = uiState.sendDraft

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .imePadding()
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Send", style = MaterialTheme.typography.titleLarge, color = colors.onSurface)

        if (draft.error != null) {
            Text(draft.error, style = MaterialTheme.typography.bodySmall, color = colors.error)
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            sendable.forEach { holding ->
                val isSelected = selected != null &&
                    WalletStore.holdingKey(holding) == WalletStore.holdingKey(selected)
                Surface(
                    onClick = { onSelectHolding(holding) },
                    shape = RoundedCornerShape(14.dp),
                    color = colors.surfaceContainer,
                    border = BorderStroke(
                        width = if (isSelected) 1.5.dp else 1.dp,
                        color = if (isSelected) colors.primary else colors.outlineVariant,
                    ),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${holding.formattedAmount} ${holding.symbol}",
                            style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                            color = colors.onSurface,
                        )
                        Text(
                            text = holding.family.displayName,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isSelected) colors.primary else colors.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        val fieldColors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = colors.primary,
            unfocusedBorderColor = colors.outlineVariant,
            focusedTextColor = colors.onSurface,
            unfocusedTextColor = colors.onSurface,
            cursorColor = colors.primary,
        )

        OutlinedTextField(
            value = draft.recipient,
            onValueChange = onRecipientChange,
            label = { Text("Recipient address") },
            singleLine = true,
            colors = fieldColors,
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = draft.amount,
            onValueChange = onAmountChange,
            label = { Text(selected?.let { "Amount (${it.symbol})" } ?: "Amount") },
            singleLine = true,
            trailingIcon = {
                TextButton(onClick = onFillMax) {
                    Text("MAX", color = colors.primary)
                }
            },
            colors = fieldColors,
            modifier = Modifier.fillMaxWidth(),
        )

        Button(
            onClick = onSubmitForReview,
            enabled = !draft.isSubmitting && selected != null && draft.recipient.isNotBlank() && draft.amount.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = colors.onPrimary),
        ) {
            if (draft.isSubmitting) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = colors.onPrimary)
            } else {
                Text("Review Transfer")
            }
        }
    }
}

@Composable
private fun ReviewTransferSheetContent(
    terms: WalletReviewTerms?,
    isLoading: Boolean,
    isDeciding: Boolean,
    biometricAvailable: Boolean,
    onApprove: () -> Unit,
    onDecline: (Long) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Review Transfer", style = MaterialTheme.typography.titleLarge, color = colors.onSurface)

        if (isLoading || terms == null) {
            Row(
                modifier = Modifier.padding(vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = colors.primary)
                Text("Reading exact signing terms...", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
            return
        }

        val expiryClock = remember(terms.expiresAtMs) {
            SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(terms.expiresAtMs))
        }

        Text(
            text = "${terms.formattedAmount} ${terms.symbol}",
            style = MaterialTheme.typography.headlineMedium.copy(
                fontWeight = FontWeight.SemiBold,
                fontFeatureSettings = "tnum",
            ),
            color = colors.onSurface,
        )

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = colors.surfaceContainer,
            border = BorderStroke(1.dp, colors.outlineVariant),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ReviewTermLine("Network", terms.network)
                HorizontalDivider(color = colors.outlineVariant)
                ReviewTermLine("Recipient", terms.recipient, monospace = true)
                HorizontalDivider(color = colors.outlineVariant)
                ReviewTermLine("Maximum Fee", "${terms.formattedMaxFee} ${terms.feeSymbol}")
                HorizontalDivider(color = colors.outlineVariant)
                ReviewTermLine("Quote Expires", expiryClock)
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Fingerprint,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = if (biometricAvailable) {
                    "Biometric or device credential verification required to sign."
                } else {
                    "No device lock enrolled: approving directly against verified review commitment."
                },
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = { onDecline(terms.requestId) },
                enabled = !isDeciding,
                modifier = Modifier.weight(1f),
                border = BorderStroke(1.dp, colors.outlineVariant),
            ) {
                Text("Decline", color = colors.onSurface)
            }
            Button(
                onClick = onApprove,
                enabled = !isDeciding,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = colors.onPrimary),
            ) {
                if (isDeciding) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = colors.onPrimary)
                } else {
                    Text("Approve & Sign")
                }
            }
        }
    }
}

@Composable
private fun ReviewTermLine(
    label: String,
    value: String,
    monospace: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
                fontFeatureSettings = "tnum",
            ),
            color = colors.onSurface,
        )
    }
}

package ai.alphacompute.nativeapp.telegram

import ai.alphacompute.nativeapp.chatkit.ALPHA_DOCK_BOTTOM_CLEARANCE
import ai.alphacompute.nativeapp.chatkit.AlphaInkTokens
import ai.alphacompute.nativeapp.chatkit.ChatClipboardHelper
import ai.alphacompute.nativeapp.chatkit.ChatComposerBar
import ai.alphacompute.nativeapp.chatkit.ChatListRow
import ai.alphacompute.nativeapp.chatkit.ChatTimeFormatter
import ai.alphacompute.nativeapp.chatkit.EmptyCenterMessage
import ai.alphacompute.nativeapp.chatkit.HairlineCard
import ai.alphacompute.nativeapp.chatkit.PendingProposalCard
import ai.alphacompute.nativeapp.chatkit.QrProvisioningCard
import ai.alphacompute.nativeapp.chatkit.StatusInfoBanner
import ai.alphacompute.nativeapp.common.ui.ContactMonogramAvatar
import ai.alphacompute.nativeapp.common.ui.MaterialPillSearchBar
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val TelegramPreviewUnread = Color(0xFFD4D4DC)

@Composable
internal fun TelegramScreen(
    uiState: TelegramUiState,
    onRetryStatus: () -> Unit,
    onSelectCountry: (TelegramCountry) -> Unit,
    onPhoneChange: (String) -> Unit,
    onSubmitPhone: () -> Unit,
    onCodeChange: (String) -> Unit,
    onSubmitCode: () -> Unit,
    onResendCode: () -> Unit,
    onPasswordChange: (String) -> Unit,
    onSubmitPassword: () -> Unit,
    onStartQr: () -> Unit,
    onBackToPhone: () -> Unit,
    onFilterChange: (TelegramChatFilter) -> Unit,
    onSearchChange: (String) -> Unit,
    onRunSearch: () -> Unit,
    onOpenChat: (String) -> Unit,
    onCloseChat: () -> Unit,
    onComposerChange: (String) -> Unit,
    onSendMessage: () -> Unit,
    onRequestAiDraft: () -> Unit,
    onToggleMute: () -> Unit,
    onInChatSearchToggle: (Boolean) -> Unit,
    onInChatSearchQueryChange: (String) -> Unit,
    onRunInChatSearch: () -> Unit,
    onNewChatDialogChange: (Boolean) -> Unit,
    onNewChatUsernameChange: (String) -> Unit,
    onResolveNewChat: () -> Unit,
    onApproveProposal: () -> Unit,
    onDeclineProposal: () -> Unit,
    onSignOutConfirmChange: (Boolean) -> Unit,
    onSignOut: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    when {
        uiState.notOffered -> {
            TelegramUnavailableScreen(
                title = "Telegram is not available",
                subtitle = "Telegram messaging is not enabled yet.",
                onRetry = onRetryStatus,
            )
        }
        uiState.status == null && uiState.unreachable -> {
            TelegramUnavailableScreen(
                title = "Connecting to Alpha",
                subtitle = uiState.errorBanner ?: "Waiting for Alpha to connect.",
                onRetry = onRetryStatus,
            )
        }
        uiState.status == null -> {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(color = AlphaInkTokens.AccentElectric)
            }
        }
        !uiState.isSignedIn -> {
            TelegramAuthScreen(
                uiState = uiState,
                onSelectCountry = onSelectCountry,
                onPhoneChange = onPhoneChange,
                onSubmitPhone = onSubmitPhone,
                onCodeChange = onCodeChange,
                onSubmitCode = onSubmitCode,
                onResendCode = onResendCode,
                onPasswordChange = onPasswordChange,
                onSubmitPassword = onSubmitPassword,
                onStartQr = onStartQr,
                onBackToPhone = onBackToPhone,
                onRetryStatus = onRetryStatus,
                onDismissBanner = onDismissBanner,
            )
        }
        uiState.activeChat != null -> {
            TelegramConversationScreen(
                chat = uiState.activeChat!!,
                uiState = uiState,
                onBack = onCloseChat,
                onComposerChange = onComposerChange,
                onSendMessage = onSendMessage,
                onRequestAiDraft = onRequestAiDraft,
                onToggleMute = onToggleMute,
                onInChatSearchToggle = onInChatSearchToggle,
                onInChatSearchQueryChange = onInChatSearchQueryChange,
                onRunInChatSearch = onRunInChatSearch,
                onApproveProposal = onApproveProposal,
                onDeclineProposal = onDeclineProposal,
                onDismissBanner = onDismissBanner,
            )
        }
        else -> {
            TelegramChatsListScreen(
                uiState = uiState,
                onFilterChange = onFilterChange,
                onSearchChange = onSearchChange,
                onRunSearch = onRunSearch,
                onOpenChat = onOpenChat,
                onRefresh = onRetryStatus,
                onNewChatClick = { onNewChatDialogChange(true) },
                onSignOutClick = { onSignOutConfirmChange(true) },
                onApproveProposal = onApproveProposal,
                onDeclineProposal = onDeclineProposal,
                onDismissBanner = onDismissBanner,
            )
        }
    }

    if (uiState.newChatDialogOpen) {
        AlertDialog(
            onDismissRequest = { onNewChatDialogChange(false) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            title = { Text("New Telegram chat") },
            text = {
                OutlinedTextField(
                    value = uiState.newChatUsername,
                    onValueChange = onNewChatUsernameChange,
                    label = { Text("Username (e.g. @alex)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = onResolveNewChat,
                    enabled = uiState.newChatUsername.isNotBlank(),
                ) {
                    Text("Open")
                }
            },
            dismissButton = {
                TextButton(onClick = { onNewChatDialogChange(false) }) {
                    Text("Cancel")
                }
            },
        )
    }

    if (uiState.signOutConfirmOpen) {
        AlertDialog(
            onDismissRequest = { onSignOutConfirmChange(false) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            title = { Text("Disconnect Telegram?") },
            text = { Text("Sign out of Telegram on this phone?") },
            confirmButton = {
                Button(
                    onClick = onSignOut,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text("Disconnect")
                }
            },
            dismissButton = {
                TextButton(onClick = { onSignOutConfirmChange(false) }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun TelegramUnavailableScreen(
    title: String,
    subtitle: String,
    onRetry: () -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(bottom = ALPHA_DOCK_BOTTOM_CLEARANCE),
            contentAlignment = Alignment.Center,
        ) {
            EmptyCenterMessage(
                title = title,
                subtitle = subtitle,
                icon = Icons.Outlined.CloudOff,
                action = {
                    Button(
                        onClick = onRetry,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AlphaInkTokens.AccentElectric,
                            contentColor = AlphaInkTokens.InkPrimary,
                        ),
                    ) {
                        Text("Retry")
                    }
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TelegramAuthScreen(
    uiState: TelegramUiState,
    onSelectCountry: (TelegramCountry) -> Unit,
    onPhoneChange: (String) -> Unit,
    onSubmitPhone: () -> Unit,
    onCodeChange: (String) -> Unit,
    onSubmitCode: () -> Unit,
    onResendCode: () -> Unit,
    onPasswordChange: (String) -> Unit,
    onSubmitPassword: () -> Unit,
    onStartQr: () -> Unit,
    onBackToPhone: () -> Unit,
    onRetryStatus: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    val context = LocalContext.current
    val status = uiState.status ?: return
    var countryMenuExpanded by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
                title = {
                    Text(
                        text = "Telegram",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                actions = {
                    IconButton(onClick = onRetryStatus) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Refresh status")
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = ALPHA_DOCK_BOTTOM_CLEARANCE + 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (!uiState.errorBanner.isNullOrBlank()) {
                StatusInfoBanner(
                    message = uiState.errorBanner,
                    isError = true,
                    onDismiss = onDismissBanner,
                    modifier = Modifier.padding(horizontal = 0.dp),
                )
            }

            when (status.stage) {
                TelegramAuthStage.CODE_PENDING -> {
                    HairlineCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Text(
                                text = "Enter verification code",
                                style = MaterialTheme.typography.titleLarge,
                            )
                            Text(
                                text = status.codeHint?.phone?.takeIf { it.isNotBlank() }?.let {
                                    "Sent to $it via ${status.codeHint.delivery}."
                                } ?: "Check your Telegram app or SMS for the sign-in code.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedTextField(
                                value = uiState.codeInput,
                                onValueChange = onCodeChange,
                                label = { Text("Verification code") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Button(
                                onClick = onSubmitCode,
                                enabled = !uiState.authBusy && uiState.codeInput.filter(Char::isDigit).length >= 4,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = AlphaInkTokens.AccentElectric,
                                    contentColor = AlphaInkTokens.InkPrimary,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                if (uiState.authBusy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = AlphaInkTokens.InkPrimary,
                                    )
                                } else {
                                    Text("Verify code")
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                TextButton(onClick = onBackToPhone, enabled = !uiState.authBusy) {
                                    Text("Change number")
                                }
                                TextButton(onClick = onResendCode, enabled = !uiState.authBusy) {
                                    Text("Resend code")
                                }
                            }
                        }
                    }
                }
                TelegramAuthStage.TWO_FACTOR_REQUIRED -> {
                    HairlineCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Text(
                                text = "Two-step password",
                                style = MaterialTheme.typography.titleLarge,
                            )
                            Text(
                                text = status.passwordHint?.let { "Password hint: $it" }
                                    ?: "Your account is protected with a Telegram cloud password.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedTextField(
                                value = uiState.passwordInput,
                                onValueChange = onPasswordChange,
                                label = { Text("Cloud password") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Button(
                                onClick = onSubmitPassword,
                                enabled = !uiState.authBusy && uiState.passwordInput.isNotBlank(),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = AlphaInkTokens.AccentElectric,
                                    contentColor = AlphaInkTokens.InkPrimary,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(if (uiState.authBusy) "Unlocking..." else "Unlock account")
                            }
                            TextButton(onClick = onBackToPhone, enabled = !uiState.authBusy) {
                                Text("Back to phone entry")
                            }
                        }
                    }
                }
                TelegramAuthStage.QR_PENDING -> {
                    val qrUrl = status.qrUrl
                    if (!qrUrl.isNullOrBlank()) {
                        QrProvisioningCard(
                            title = "Scan with Telegram",
                            subtitle = "Scan this QR code from Telegram on another device.",
                            uri = qrUrl,
                            steps = listOf(
                                "1. Open Telegram on another signed-in device",
                                "2. Go to Settings > Devices > Link Desktop Device",
                                "3. Point your camera at this QR code",
                            ),
                            statusLabel = "Waiting for confirmation...",
                            isRefreshing = uiState.authBusy,
                            onCopyLink = { ChatClipboardHelper.copyText(context, "Telegram Login URI", qrUrl) },
                            onRefresh = onStartQr,
                        )
                    } else {
                        HairlineCard(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                CircularProgressIndicator(color = AlphaInkTokens.AccentElectric)
                                Text("Generating QR code...")
                                OutlinedButton(onClick = onStartQr, enabled = !uiState.authBusy) {
                                    Text("Generate new QR")
                                }
                            }
                        }
                    }
                    TextButton(onClick = onBackToPhone) {
                        Text("Sign in with phone number instead")
                    }
                }
                else -> {
                    HairlineCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Text(
                                text = "Sign in to Telegram",
                                style = MaterialTheme.typography.titleLarge,
                            )
                            Text(
                                text = "Sign in with your phone number or scan a QR code.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Box {
                                OutlinedButton(
                                    onClick = { countryMenuExpanded = true },
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("${uiState.selectedCountry.code} ${uiState.selectedCountry.dial} - ${uiState.selectedCountry.name}")
                                }
                                DropdownMenu(
                                    expanded = countryMenuExpanded,
                                    onDismissRequest = { countryMenuExpanded = false },
                                ) {
                                    TelegramPhoneNormalizer.countries.forEach { country ->
                                        DropdownMenuItem(
                                            text = { Text("${country.code} ${country.dial} ${country.name}") },
                                            onClick = {
                                                onSelectCountry(country)
                                                countryMenuExpanded = false
                                            },
                                        )
                                    }
                                }
                            }
                            OutlinedTextField(
                                value = uiState.phoneInput,
                                onValueChange = onPhoneChange,
                                label = { Text("Phone number") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Button(
                                onClick = onSubmitPhone,
                                enabled = !uiState.authBusy && TelegramPhoneNormalizer.normalize(
                                    uiState.selectedCountry.dial,
                                    uiState.phoneInput,
                                ) != null,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = AlphaInkTokens.AccentElectric,
                                    contentColor = AlphaInkTokens.InkPrimary,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(if (uiState.authBusy) "Sending code..." else "Send code")
                            }
                            OutlinedButton(
                                onClick = onStartQr,
                                enabled = !uiState.authBusy,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.QrCode2,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Sign in with QR code")
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TelegramChatsListScreen(
    uiState: TelegramUiState,
    onFilterChange: (TelegramChatFilter) -> Unit,
    onSearchChange: (String) -> Unit,
    onRunSearch: () -> Unit,
    onOpenChat: (String) -> Unit,
    onRefresh: () -> Unit,
    onNewChatClick: () -> Unit,
    onSignOutClick: () -> Unit,
    onApproveProposal: () -> Unit,
    onDeclineProposal: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    val accountLabel = uiState.status?.user?.username?.let { "@$it" }
        ?: uiState.status?.user?.displayName.orEmpty()
    val unreadChats = remember(uiState.chats) { TelegramReceiptResolver.unreadChatCount(uiState.chats) }

    Scaffold(
        containerColor = AlphaInkTokens.CanvasBlack,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(AlphaInkTokens.CanvasBlack)
                    .statusBarsPadding(),
            ) {
                TopAppBar(
                    windowInsets = WindowInsets(0, 0, 0, 0),
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = AlphaInkTokens.CanvasBlack,
                    ),
                    title = {
                        Column {
                            Text(
                                text = "Telegram",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = AlphaInkTokens.InkPrimary,
                            )
                            if (accountLabel.isNotBlank()) {
                                Text(
                                    text = accountLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AlphaInkTokens.InkMuted,
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = onRefresh) {
                            Icon(
                                Icons.Outlined.Refresh,
                                contentDescription = TELEGRAM_REFRESH_LABEL,
                                tint = AlphaInkTokens.InkPrimary,
                            )
                        }
                        IconButton(onClick = onSignOutClick) {
                            Icon(
                                Icons.AutoMirrored.Outlined.Logout,
                                contentDescription = "Disconnect Telegram",
                                tint = AlphaInkTokens.InkMuted,
                            )
                        }
                    },
                )
                Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    MaterialPillSearchBar(
                        query = uiState.searchQuery,
                        onQueryChange = { next ->
                            onSearchChange(next)
                            onRunSearch()
                        },
                        placeholder = TELEGRAM_SEARCH_LABEL,
                    )
                }
                TelegramFolderTabStrip(
                    selected = uiState.filter,
                    unreadChats = unreadChats,
                    onSelect = onFilterChange,
                )
                HorizontalDivider(thickness = 1.dp, color = AlphaInkTokens.HairlineBorder)
            }
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = onNewChatClick,
                shape = CircleShape,
                containerColor = AlphaInkTokens.AccentElectric,
                contentColor = AlphaInkTokens.InkPrimary,
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(bottom = ALPHA_DOCK_BOTTOM_CLEARANCE),
            ) {
                Icon(Icons.Rounded.Edit, contentDescription = TELEGRAM_NEW_CHAT_LABEL)
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(AlphaInkTokens.CanvasBlack)
                .padding(innerPadding),
            contentPadding = PaddingValues(bottom = 184.dp),
        ) {
            if (!uiState.errorBanner.isNullOrBlank()) {
                item(key = "tg-error") {
                    StatusInfoBanner(
                        message = uiState.errorBanner,
                        isError = true,
                        onDismiss = onDismissBanner,
                    )
                }
            }

            uiState.pendingProposal?.let { proposal ->
                item(key = "tg-proposal-${proposal.id}") {
                    PendingProposalCard(
                        heading = "Draft waiting for approval",
                        recipientLabel = proposal.title,
                        messageText = proposal.text,
                        busy = uiState.proposalBusy,
                        onApprove = onApproveProposal,
                        onDecline = onDeclineProposal,
                    )
                }
            }

            val searchResults = uiState.searchResults
            if (searchResults != null && uiState.searchQuery.isNotBlank()) {
                if (searchResults.messages.isNotEmpty()) {
                    item(key = "search-msg-hdr") {
                        Text(
                            text = "Matching messages (${searchResults.messages.size})",
                            style = MaterialTheme.typography.labelMedium,
                            color = AlphaInkTokens.InkMuted,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                    items(searchResults.messages, key = { "hit-${it.chat}-${it.id}" }) { hit ->
                        val title = uiState.chats.firstOrNull { it.chat == hit.chat }?.title ?: hit.fromName ?: hit.chat
                        ChatListRow(
                            title = title,
                            preview = hit.text,
                            timeLabel = ChatTimeFormatter.formatListTimestamp(hit.epochMs),
                            unreadCount = 0,
                            onClick = { onOpenChat(hit.chat) },
                        )
                    }
                }
            }

            val displayedChats = if (uiState.searchQuery.isBlank()) {
                uiState.chats
            } else {
                val needle = uiState.searchQuery.trim().lowercase()
                uiState.chats.filter { chat ->
                    chat.title.lowercase().contains(needle) ||
                        chat.username?.lowercase()?.contains(needle) == true ||
                        chat.lastMessage?.text?.lowercase()?.contains(needle) == true
                }
            }

            if (displayedChats.isEmpty() && !uiState.loadingChats) {
                item(key = "tg-empty") {
                    EmptyCenterMessage(
                        title = if (uiState.searchQuery.isBlank()) "No Telegram chats" else "No matching chats",
                        subtitle = if (uiState.searchQuery.isBlank()) {
                            "Start a new chat by username or pull to refresh."
                        } else {
                            "Try another name or keyword."
                        },
                        icon = Icons.AutoMirrored.Rounded.Send,
                    )
                }
            }

            items(displayedChats, key = { it.chat }) { chat ->
                TelegramChatRow(
                    chat = chat,
                    onClick = { onOpenChat(chat.chat) },
                )
            }
        }
    }
}

@Composable
private fun TelegramFolderTabStrip(
    selected: TelegramChatFilter,
    unreadChats: Int,
    onSelect: (TelegramChatFilter) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        TelegramChatFilter.entries.forEach { filter ->
            val isSelected = selected == filter
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onSelect(filter) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        text = filter.label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (isSelected) AlphaInkTokens.InkPrimary else AlphaInkTokens.InkMuted,
                    )
                    if (filter == TelegramChatFilter.UNREAD && unreadChats > 0) {
                        Box(
                            modifier = Modifier
                                .height(18.dp)
                                .widthIn(min = 18.dp)
                                .clip(CircleShape)
                                .background(
                                    if (isSelected) AlphaInkTokens.AccentElectric else AlphaInkTokens.SurfaceElevated,
                                )
                                .padding(horizontal = 5.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = unreadChats.toString(),
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isSelected) AlphaInkTokens.InkPrimary else AlphaInkTokens.InkMuted,
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(5.dp))
                Box(
                    modifier = Modifier
                        .width(28.dp)
                        .height(2.5.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (isSelected) AlphaInkTokens.AccentElectric else Color.Transparent),
                )
            }
        }
    }
}

@Composable
private fun TelegramChatRow(
    chat: TelegramChat,
    onClick: () -> Unit,
) {
    val last = chat.lastMessage
    val isUnread = chat.unread > 0
    val receipt = TelegramReceiptResolver.resolveForChatList(chat)
    val timeLabel = ChatTimeFormatter.formatListTimestamp(last?.epochMs)
    val senderPrefix = when {
        last == null -> null
        last.out -> "You"
        chat.isGroupChat && !last.fromName.isNullOrBlank() -> last.fromName
        else -> null
    }
    val previewBody = last?.text?.takeIf { it.isNotBlank() } ?: "No messages yet"

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ContactMonogramAvatar(name = chat.title, size = 50.dp)
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (chat.isBroadcastChannel) {
                            Icon(
                                imageVector = Icons.Outlined.Campaign,
                                contentDescription = "Channel",
                                tint = AlphaInkTokens.InkMuted,
                                modifier = Modifier
                                    .padding(end = 5.dp)
                                    .size(15.dp),
                            )
                        } else if (chat.isGroupChat) {
                            Icon(
                                imageVector = Icons.Outlined.Group,
                                contentDescription = "Group",
                                tint = AlphaInkTokens.InkMuted,
                                modifier = Modifier
                                    .padding(end = 5.dp)
                                    .size(15.dp),
                            )
                        }
                        Text(
                            text = chat.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = if (isUnread) FontWeight.Bold else FontWeight.SemiBold,
                            color = AlphaInkTokens.InkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (chat.isMuted) {
                            Spacer(modifier = Modifier.width(5.dp))
                            Icon(
                                imageVector = Icons.Outlined.NotificationsOff,
                                contentDescription = "Muted",
                                tint = AlphaInkTokens.InkMuted,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    if (receipt != TelegramReceiptState.NONE) {
                        TelegramReceiptIcon(
                            state = receipt,
                            modifier = Modifier.padding(end = 4.dp),
                        )
                    }
                    if (timeLabel.isNotBlank()) {
                        Text(
                            text = timeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (isUnread && !chat.isMuted) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isUnread && !chat.isMuted) AlphaInkTokens.InkPrimary else AlphaInkTokens.InkMuted,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (!senderPrefix.isNullOrBlank()) {
                            Text(
                                text = "$senderPrefix: ",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = AlphaInkTokens.InkPrimary,
                                maxLines = 1,
                            )
                        }
                        Text(
                            text = previewBody,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (isUnread) TelegramPreviewUnread else AlphaInkTokens.InkMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (chat.mentions > 0) {
                        Spacer(modifier = Modifier.width(6.dp))
                        TelegramUnreadPill(
                            text = "@",
                            muted = false,
                        )
                    }
                    if (isUnread) {
                        Spacer(modifier = Modifier.width(6.dp))
                        TelegramUnreadPill(
                            text = chat.unread.toString(),
                            muted = chat.isMuted,
                        )
                    } else if (chat.pinned) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Icon(
                            imageVector = Icons.Outlined.PushPin,
                            contentDescription = "Pinned",
                            tint = AlphaInkTokens.InkMuted,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            }
        }
        HorizontalDivider(
            modifier = Modifier.padding(start = 78.dp, end = 16.dp),
            thickness = 0.5.dp,
            color = AlphaInkTokens.HairlineBorder,
        )
    }
}

@Composable
private fun TelegramUnreadPill(
    text: String,
    muted: Boolean,
) {
    Box(
        modifier = Modifier
            .height(21.dp)
            .widthIn(min = 21.dp)
            .clip(CircleShape)
            .background(if (muted) AlphaInkTokens.HairlineBorder else AlphaInkTokens.AccentElectric)
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = if (muted) AlphaInkTokens.InkMuted else AlphaInkTokens.InkPrimary,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun TelegramReceiptIcon(
    state: TelegramReceiptState,
    modifier: Modifier = Modifier,
    onBlue: Boolean = false,
) {
    when (state) {
        TelegramReceiptState.READ -> Icon(
            imageVector = Icons.Rounded.DoneAll,
            contentDescription = "Read",
            tint = if (onBlue) AlphaInkTokens.InkPrimary else AlphaInkTokens.InkSecondary,
            modifier = modifier.size(15.dp),
        )
        TelegramReceiptState.SENT -> Icon(
            imageVector = Icons.Rounded.Done,
            contentDescription = "Sent",
            tint = if (onBlue) AlphaInkTokens.InkPrimary.copy(alpha = 0.72f) else AlphaInkTokens.InkMuted,
            modifier = modifier.size(15.dp),
        )
        TelegramReceiptState.NONE -> Unit
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TelegramConversationScreen(
    chat: TelegramChat,
    uiState: TelegramUiState,
    onBack: () -> Unit,
    onComposerChange: (String) -> Unit,
    onSendMessage: () -> Unit,
    onRequestAiDraft: () -> Unit,
    onToggleMute: () -> Unit,
    onInChatSearchToggle: (Boolean) -> Unit,
    onInChatSearchQueryChange: (String) -> Unit,
    onRunInChatSearch: () -> Unit,
    onApproveProposal: () -> Unit,
    onDeclineProposal: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(uiState.messages.size) {
        if (uiState.messages.isNotEmpty()) {
            listState.animateScrollToItem(uiState.messages.lastIndex)
        }
    }

    Scaffold(
        containerColor = AlphaInkTokens.CanvasBlack,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(AlphaInkTokens.CanvasBlack)
                    .statusBarsPadding(),
            ) {
                TopAppBar(
                    windowInsets = WindowInsets(0, 0, 0, 0),
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = AlphaInkTokens.CanvasBlack,
                    ),
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = TELEGRAM_BACK_LABEL,
                                tint = AlphaInkTokens.InkPrimary,
                            )
                        }
                    },
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            ContactMonogramAvatar(name = chat.title, size = 36.dp)
                            Column {
                                Text(
                                    text = chat.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = AlphaInkTokens.InkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val subtitle = when {
                                    !chat.username.isNullOrBlank() -> "@${chat.username}"
                                    chat.isBroadcastChannel -> "Channel"
                                    chat.isGroupChat -> "Group"
                                    else -> "Telegram"
                                }
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AlphaInkTokens.InkMuted,
                                    maxLines = 1,
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = { onInChatSearchToggle(!uiState.inChatSearchOpen) }) {
                            Icon(
                                Icons.Outlined.Search,
                                contentDescription = "Search in chat",
                                tint = AlphaInkTokens.InkPrimary,
                            )
                        }
                        IconButton(onClick = onToggleMute) {
                            Icon(
                                imageVector = if (chat.isMuted) {
                                    Icons.Outlined.NotificationsOff
                                } else {
                                    Icons.Outlined.NotificationsActive
                                },
                                contentDescription = if (chat.isMuted) "Unmute chat" else "Mute chat",
                                tint = if (chat.isMuted) AlphaInkTokens.InkMuted else AlphaInkTokens.InkPrimary,
                            )
                        }
                    },
                )
                if (uiState.inChatSearchOpen) {
                    Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                        MaterialPillSearchBar(
                            query = uiState.inChatSearchQuery,
                            onQueryChange = { next ->
                                onInChatSearchQueryChange(next)
                                onRunInChatSearch()
                            },
                            placeholder = "Search messages in chat",
                        )
                    }
                }
                HorizontalDivider(thickness = 1.dp, color = AlphaInkTokens.HairlineBorder)
            }
        },
        bottomBar = {
            if (chat.canPost) {
                ChatComposerBar(
                    value = uiState.composerText,
                    placeholder = TELEGRAM_MESSAGE_FIELD_LABEL,
                    onValueChange = onComposerChange,
                    onSend = onSendMessage,
                    onRequestAiDraft = onRequestAiDraft,
                    isDraftLoading = uiState.draftingReply,
                    isSending = uiState.sendingMessage,
                    aiDraftLabel = TELEGRAM_AI_DRAFT_LABEL,
                )
            } else {
                Surface(
                    color = AlphaInkTokens.SurfaceObsidian,
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(bottom = ALPHA_DOCK_BOTTOM_CLEARANCE),
                ) {
                    Column {
                        HorizontalDivider(thickness = 1.dp, color = AlphaInkTokens.HairlineBorder)
                        Text(
                            text = "Broadcast channel is read-only.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AlphaInkTokens.InkMuted,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        val displayMessages = if (uiState.inChatSearchOpen && uiState.inChatSearchQuery.isNotBlank()) {
            uiState.inChatSearchHits
        } else {
            uiState.messages
        }
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .background(AlphaInkTokens.CanvasBlack)
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        ) {
            if (!uiState.errorBanner.isNullOrBlank()) {
                item(key = "conv-err") {
                    StatusInfoBanner(
                        message = uiState.errorBanner,
                        isError = true,
                        onDismiss = onDismissBanner,
                    )
                }
            }
            if (!uiState.statusMessage.isNullOrBlank()) {
                item(key = "conv-status") {
                    StatusInfoBanner(
                        message = uiState.statusMessage,
                        isError = false,
                        onDismiss = onDismissBanner,
                    )
                }
            }
            uiState.pendingProposal?.takeIf { it.chat == chat.chat }?.let { proposal ->
                item(key = "conv-proposal-${proposal.id}") {
                    PendingProposalCard(
                        heading = "Draft for ${chat.title}",
                        recipientLabel = proposal.title,
                        messageText = proposal.text,
                        busy = uiState.proposalBusy,
                        onApprove = onApproveProposal,
                        onDecline = onDeclineProposal,
                    )
                }
            }
            if (uiState.loadingMessages && displayMessages.isEmpty()) {
                item(key = "conv-loading") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = AlphaInkTokens.AccentElectric)
                    }
                }
            }
            itemsIndexed(displayMessages, key = { _, msg -> msg.id }) { index, msg ->
                val prev = displayMessages.getOrNull(index - 1)
                val next = displayMessages.getOrNull(index + 1)
                val dateLabel = ChatTimeFormatter.formatDateGroup(msg.epochMs)
                val prevDateLabel = prev?.let { ChatTimeFormatter.formatDateGroup(it.epochMs) }
                val showDate = prev == null || prevDateLabel != dateLabel
                val groupedPrev = prev != null && !showDate && prev.out == msg.out && prev.fromName == msg.fromName
                val groupedNext = next != null && next.out == msg.out && next.fromName == msg.fromName &&
                    ChatTimeFormatter.formatDateGroup(next.epochMs) == dateLabel
                val receipt = TelegramReceiptResolver.resolveForMessage(
                    message = msg,
                    chat = chat,
                    conversationMessages = uiState.messages,
                )
                val replyTarget = TelegramReceiptResolver.findReplyTarget(uiState.messages, msg.replyTo)

                if (showDate) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = AlphaInkTokens.SurfaceObsidian,
                            border = BorderStroke(1.dp, AlphaInkTokens.HairlineBorder),
                        ) {
                            Text(
                                text = dateLabel,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = AlphaInkTokens.InkMuted,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                            )
                        }
                    }
                } else {
                    Spacer(modifier = Modifier.height(if (groupedPrev) 3.dp else 8.dp))
                }

                TelegramMessageBubble(
                    message = msg,
                    senderName = if (!msg.out && chat.kind != "DirectMessage" && !groupedPrev) msg.fromName else null,
                    replyTarget = replyTarget,
                    replyFallbackTitle = chat.title,
                    timeLabel = ChatTimeFormatter.formatBubbleTime(msg.epochMs),
                    receipt = receipt,
                    groupedWithPrev = groupedPrev,
                    groupedWithNext = groupedNext,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun TelegramMessageBubble(
    message: TelegramMessage,
    senderName: String?,
    replyTarget: TelegramMessage?,
    replyFallbackTitle: String,
    timeLabel: String,
    receipt: TelegramReceiptState,
    groupedWithPrev: Boolean,
    groupedWithNext: Boolean,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val shape = if (message.out) {
        RoundedCornerShape(
            topStart = 18.dp,
            topEnd = if (groupedWithPrev) 6.dp else 18.dp,
            bottomStart = 18.dp,
            bottomEnd = if (groupedWithNext) 6.dp else 4.dp,
        )
    } else {
        RoundedCornerShape(
            topStart = if (groupedWithPrev) 6.dp else 18.dp,
            topEnd = 18.dp,
            bottomStart = if (groupedWithNext) 6.dp else 4.dp,
            bottomEnd = 18.dp,
        )
    }
    val bubbleColor = if (message.out) AlphaInkTokens.AccentElectric else AlphaInkTokens.SurfaceElevated
    val bubbleBorder = if (message.out) AlphaInkTokens.AccentElectric else AlphaInkTokens.HairlineBorder
    val inlineCompact = !message.text.contains('\n') &&
        message.text.length <= 22 &&
        senderName.isNullOrBlank() &&
        replyTarget == null &&
        message.reactions.isEmpty()

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (message.out) Alignment.End else Alignment.Start,
    ) {
        Surface(
            shape = shape,
            color = bubbleColor,
            contentColor = AlphaInkTokens.InkPrimary,
            border = BorderStroke(1.dp, bubbleBorder),
            modifier = Modifier
                .widthIn(max = 304.dp)
                .clip(shape)
                .combinedClickable(
                    onClick = {},
                    onLongClick = {
                        ChatClipboardHelper.copyText(context, "Message", message.text)
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    },
                ),
        ) {
            if (inlineCompact) {
                Row(
                    modifier = Modifier.padding(start = 12.dp, end = 10.dp, top = 8.dp, bottom = 7.dp),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = message.text,
                        style = MaterialTheme.typography.bodyLarge,
                        color = AlphaInkTokens.InkPrimary,
                    )
                    TelegramInlineMeta(
                        edited = message.editDateSec != null,
                        timeLabel = timeLabel,
                        receipt = receipt,
                        onBlue = message.out,
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .width(IntrinsicSize.Max)
                        .padding(start = 12.dp, end = 10.dp, top = 8.dp, bottom = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (!senderName.isNullOrBlank()) {
                        Text(
                            text = senderName,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = AlphaInkTokens.InkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (replyTarget != null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Min)
                                .clip(RoundedCornerShape(6.dp))
                                .background(AlphaInkTokens.CanvasBlack.copy(alpha = 0.25f))
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(2.dp)
                                    .fillMaxHeight()
                                    .background(AlphaInkTokens.InkPrimary),
                            )
                            Column {
                                Text(
                                    text = if (replyTarget.out) "You" else replyTarget.fromName ?: replyFallbackTitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = AlphaInkTokens.InkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = replyTarget.text,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (message.out) AlphaInkTokens.InkPrimary.copy(alpha = 0.8f) else AlphaInkTokens.InkMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    Text(
                        text = message.text,
                        style = MaterialTheme.typography.bodyLarge,
                        color = AlphaInkTokens.InkPrimary,
                        lineHeight = 21.sp,
                    )
                    if (message.reactions.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(top = 2.dp),
                        ) {
                            message.reactions.forEach { reaction ->
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = if (reaction.chosen) AlphaInkTokens.AccentElectric else AlphaInkTokens.SurfaceObsidian,
                                    border = BorderStroke(
                                        1.dp,
                                        if (reaction.chosen) AlphaInkTokens.InkPrimary.copy(alpha = 0.5f) else AlphaInkTokens.HairlineBorder,
                                    ),
                                ) {
                                    Text(
                                        text = "${reaction.emoji} ${reaction.count}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = AlphaInkTokens.InkPrimary,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TelegramInlineMeta(
                            edited = message.editDateSec != null,
                            timeLabel = timeLabel,
                            receipt = receipt,
                            onBlue = message.out,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TelegramInlineMeta(
    edited: Boolean,
    timeLabel: String,
    receipt: TelegramReceiptState,
    onBlue: Boolean = false,
) {
    val metaColor = if (onBlue) AlphaInkTokens.InkPrimary.copy(alpha = 0.78f) else AlphaInkTokens.InkMuted
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        if (edited) {
            Text(
                text = "edited",
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                fontStyle = FontStyle.Italic,
                color = metaColor,
            )
        }
        if (timeLabel.isNotBlank()) {
            Text(
                text = timeLabel,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 11.sp,
                color = metaColor,
            )
        }
        TelegramReceiptIcon(state = receipt, onBlue = onBlue)
    }
}

package ai.alphacompute.nativeapp.telegram

import ai.alphacompute.nativeapp.chatkit.ChatClipboardHelper
import ai.alphacompute.nativeapp.chatkit.ChatComposerBar
import ai.alphacompute.nativeapp.chatkit.ChatListRow
import ai.alphacompute.nativeapp.chatkit.ChatMessageBubble
import ai.alphacompute.nativeapp.chatkit.ChatTimeFormatter
import ai.alphacompute.nativeapp.chatkit.EmptyCenterMessage
import ai.alphacompute.nativeapp.chatkit.HairlineCard
import ai.alphacompute.nativeapp.chatkit.PendingProposalCard
import ai.alphacompute.nativeapp.chatkit.QrProvisioningCard
import ai.alphacompute.nativeapp.chatkit.StatusInfoBanner
import ai.alphacompute.nativeapp.common.ui.ContactMonogramAvatar
import ai.alphacompute.nativeapp.common.ui.MaterialPillSearchBar
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.AddComment
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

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
                title = "Telegram is not enabled on this phone",
                subtitle = "The resident agent does not expose Telegram account routes yet.",
                onRetry = onRetryStatus,
            )
        }
        uiState.status == null && uiState.unreachable -> {
            TelegramUnavailableScreen(
                title = "Connect Alpha Core",
                subtitle = uiState.errorBanner ?: "Waiting for resident agent Binder connection.",
                onRetry = onRetryStatus,
            )
        }
        uiState.status == null -> {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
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
            text = { Text("Sign out of your Telegram account on this phone and clear the active resident session.") },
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
                .navigationBarsPadding(),
            contentAlignment = Alignment.Center,
        ) {
            EmptyCenterMessage(
                title = title,
                subtitle = subtitle,
                icon = Icons.Outlined.CloudOff,
                action = {
                    Button(onClick = onRetry) {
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
                .padding(horizontal = 20.dp, vertical = 16.dp)
                .navigationBarsPadding(),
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
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                if (uiState.authBusy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary,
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
                            subtitle = "Link this Alpha Phone directly through your resident agent.",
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
                                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                                Text("Requesting Telegram QR sign-in token...")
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
                                text = "Authenticate directly through the Alpha resident agent. Your session stays private on device.",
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
    val accountLabel = uiState.status?.user?.displayName.orEmpty()
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding(),
            ) {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                    ),
                    title = {
                        Column {
                            Text(
                                text = "Telegram",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (accountLabel.isNotBlank()) {
                                Text(
                                    text = accountLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = onRefresh) {
                            Icon(Icons.Outlined.Refresh, contentDescription = TELEGRAM_REFRESH_LABEL)
                        }
                        IconButton(onClick = onSignOutClick) {
                            Icon(Icons.AutoMirrored.Outlined.Logout, contentDescription = "Disconnect Telegram")
                        }
                    },
                )
                Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    MaterialPillSearchBar(
                        query = uiState.searchQuery,
                        onQueryChange = { next ->
                            onSearchChange(next)
                            onRunSearch()
                        },
                        placeholder = TELEGRAM_SEARCH_LABEL,
                    )
                }
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(TelegramChatFilter.entries) { filter ->
                        FilterChip(
                            selected = uiState.filter == filter,
                            onClick = { onFilterChange(filter) },
                            label = { Text(filter.label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                        )
                    }
                }
                HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
            }
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = onNewChatClick,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.navigationBarsPadding(),
            ) {
                Icon(Icons.Outlined.AddComment, contentDescription = TELEGRAM_NEW_CHAT_LABEL)
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(bottom = 96.dp),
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
                        heading = "Agent proposal waiting for approval",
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
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                            "Start a new chat by username or refresh from the resident agent."
                        } else {
                            "Try another name or keyword."
                        },
                        icon = Icons.AutoMirrored.Rounded.Send,
                    )
                }
            }

            items(displayedChats, key = { it.chat }) { chat ->
                val preview = buildString {
                    val last = chat.lastMessage
                    if (last != null) {
                        if (last.out) append("You: ")
                        append(last.text)
                    }
                }
                ChatListRow(
                    title = chat.title,
                    preview = preview,
                    timeLabel = ChatTimeFormatter.formatListTimestamp(chat.lastMessage?.epochMs),
                    unreadCount = chat.unread,
                    mentionCount = chat.mentions,
                    isPinned = chat.pinned,
                    isMuted = chat.isMuted,
                    onClick = { onOpenChat(chat.chat) },
                )
            }
        }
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
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding(),
            ) {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                    ),
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = TELEGRAM_BACK_LABEL,
                            )
                        }
                    },
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            ContactMonogramAvatar(name = chat.title, size = 34.dp)
                            Column {
                                Text(
                                    text = chat.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val subtitle = when {
                                    !chat.username.isNullOrBlank() -> "@${chat.username}"
                                    chat.isBroadcastChannel -> "Channel"
                                    else -> "Telegram"
                                }
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = { onInChatSearchToggle(!uiState.inChatSearchOpen) }) {
                            Icon(Icons.Outlined.Search, contentDescription = "Search in chat")
                        }
                        IconButton(onClick = onToggleMute) {
                            Icon(
                                imageVector = if (chat.isMuted) Icons.Outlined.NotificationsOff else Icons.Outlined.NotificationsActive,
                                contentDescription = if (chat.isMuted) "Unmute chat" else "Mute chat",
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
                HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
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
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding(),
                ) {
                    Text(
                        text = "Broadcast channel is read-only.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    )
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
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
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
                        heading = "Agent proposal for ${chat.title}",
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
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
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

                if (showDate) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = dateLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.height(if (groupedPrev) 3.dp else 10.dp))
                }

                ChatMessageBubble(
                    body = msg.text,
                    fromMe = msg.out,
                    senderName = if (!msg.out && chat.kind != "DirectMessage") msg.fromName else null,
                    timeLabel = ChatTimeFormatter.formatBubbleTime(msg.epochMs),
                    metaSuffix = if (msg.editDateSec != null) "Edited" else null,
                    groupedWithPrev = groupedPrev,
                    groupedWithNext = groupedNext,
                    showMeta = !groupedNext,
                    footerContent = if (msg.reactions.isNotEmpty()) {
                        {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                msg.reactions.forEach { reaction ->
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    ) {
                                        Text(
                                            text = "${reaction.emoji} ${reaction.count}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        null
                    },
                )
            }
        }
    }
}

package ai.alphacompute.nativeapp.signal

import ai.alphacompute.nativeapp.chatkit.AlphaInkTokens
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
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun SignalScreen(
    uiState: SignalUiState,
    onRetryStatus: () -> Unit,
    onDeviceNameChange: (String) -> Unit,
    onStartLink: () -> Unit,
    onPollLinkStatus: () -> Unit,
    onFilterChange: (SignalChatFilter) -> Unit,
    onSearchChange: (String) -> Unit,
    onRunSearch: () -> Unit,
    onOpenChat: (String) -> Unit,
    onCloseChat: () -> Unit,
    onComposerChange: (String) -> Unit,
    onSendMessage: () -> Unit,
    onRequestAiDraft: () -> Unit,
    onInChatSearchToggle: (Boolean) -> Unit,
    onInChatSearchQueryChange: (String) -> Unit,
    onRunInChatSearch: () -> Unit,
    onApproveProposal: () -> Unit,
    onDeclineProposal: () -> Unit,
    onUnlinkConfirmChange: (Boolean) -> Unit,
    onConfirmUnlink: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    when {
        uiState.notOffered -> {
            SignalUnavailableScreen(
                title = "Signal bridge is not enabled",
                subtitle = "The resident agent does not expose Signal account routes yet.",
                onRetry = onRetryStatus,
            )
        }
        uiState.status == null && uiState.unreachable -> {
            SignalUnavailableScreen(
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
        !uiState.isLinked -> {
            SignalLinkOnboardingScreen(
                uiState = uiState,
                onDeviceNameChange = onDeviceNameChange,
                onStartLink = onStartLink,
                onPollLinkStatus = onPollLinkStatus,
                onDismissBanner = onDismissBanner,
            )
        }
        uiState.activeChat != null -> {
            SignalConversationScreen(
                chat = uiState.activeChat!!,
                uiState = uiState,
                onBack = onCloseChat,
                onComposerChange = onComposerChange,
                onSendMessage = onSendMessage,
                onRequestAiDraft = onRequestAiDraft,
                onInChatSearchToggle = onInChatSearchToggle,
                onInChatSearchQueryChange = onInChatSearchQueryChange,
                onRunInChatSearch = onRunInChatSearch,
                onApproveProposal = onApproveProposal,
                onDeclineProposal = onDeclineProposal,
                onDismissBanner = onDismissBanner,
            )
        }
        else -> {
            SignalChatsListScreen(
                uiState = uiState,
                onFilterChange = onFilterChange,
                onSearchChange = onSearchChange,
                onRunSearch = onRunSearch,
                onOpenChat = onOpenChat,
                onRefresh = onRetryStatus,
                onUnlinkClick = { onUnlinkConfirmChange(true) },
                onApproveProposal = onApproveProposal,
                onDeclineProposal = onDeclineProposal,
                onDismissBanner = onDismissBanner,
            )
        }
    }

    if (uiState.unlinkConfirmOpen) {
        AlertDialog(
            onDismissRequest = { onUnlinkConfirmChange(false) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            title = { Text("Unlink Signal device?") },
            text = {
                Text("Disconnect this Alpha Phone from Signal and wipe local Signal Protocol session keys.")
            },
            confirmButton = {
                Button(
                    onClick = onConfirmUnlink,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text("Unlink & Wipe")
                }
            },
            dismissButton = {
                TextButton(onClick = { onUnlinkConfirmChange(false) }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun SignalUnavailableScreen(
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
                action = { Button(onClick = onRetry) { Text("Retry") } },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SignalLinkOnboardingScreen(
    uiState: SignalUiState,
    onDeviceNameChange: (String) -> Unit,
    onStartLink: () -> Unit,
    onPollLinkStatus: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    val context = LocalContext.current
    val provisioningUri = uiState.activeProvisioningUri

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = "Alpha Signal",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onPollLinkStatus) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Check link status")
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
            if (!uiState.statusMessage.isNullOrBlank()) {
                StatusInfoBanner(
                    message = uiState.statusMessage,
                    isError = false,
                    onDismiss = onDismissBanner,
                    modifier = Modifier.padding(horizontal = 0.dp),
                )
            }

            if (uiState.isLinkingFlow && !provisioningUri.isNullOrBlank()) {
                QrProvisioningCard(
                    title = "Link with Signal",
                    subtitle = "Scan this QR code from Signal on your primary phone to link end-to-end encrypted messaging.",
                    uri = provisioningUri,
                    steps = listOf(
                        "1. Open Signal on your primary phone",
                        "2. Tap Settings > Linked Devices > Link New Device",
                        "3. Scan this QR code to approve ${uiState.activeLink?.deviceName ?: uiState.deviceNameInput}",
                    ),
                    statusLabel = "Polling encrypted link status...",
                    isRefreshing = uiState.linkingBusy,
                    onCopyLink = {
                        ChatClipboardHelper.copyText(context, "Signal Link URI", provisioningUri)
                    },
                    onRefresh = onStartLink,
                )
            } else {
                HairlineCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(22.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.VerifiedUser,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(30.dp),
                        )
                        Text(
                            text = "End-to-End Encrypted Signal",
                            style = MaterialTheme.typography.titleLarge,
                        )
                        Text(
                            text = "Link Alpha Phone as a Signal linked device backed by on-device libsignal cryptography. Private keys never leave your device.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedTextField(
                            value = uiState.deviceNameInput,
                            onValueChange = onDeviceNameChange,
                            label = { Text("Linked device name") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = onStartLink,
                            enabled = !uiState.linkingBusy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (uiState.linkingBusy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Outlined.QrCode2,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Generate Link QR Code")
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
private fun SignalChatsListScreen(
    uiState: SignalUiState,
    onFilterChange: (SignalChatFilter) -> Unit,
    onSearchChange: (String) -> Unit,
    onRunSearch: () -> Unit,
    onOpenChat: (String) -> Unit,
    onRefresh: () -> Unit,
    onUnlinkClick: () -> Unit,
    onApproveProposal: () -> Unit,
    onDeclineProposal: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    val status = uiState.status
    val subtitle = buildString {
        append(status?.number ?: status?.deviceName ?: "Linked device")
        if (status?.websocketConnected == true) append(" | Live E2EE")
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
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                    title = {
                        Column {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "Signal",
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (status?.websocketConnected == true) {
                                                AlphaInkTokens.StatusOk
                                            } else {
                                                MaterialTheme.colorScheme.outline
                                            },
                                        ),
                                )
                            }
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    actions = {
                        IconButton(onClick = onRefresh) {
                            Icon(Icons.Outlined.Refresh, contentDescription = SIGNAL_REFRESH_LABEL)
                        }
                        IconButton(onClick = onUnlinkClick) {
                            Icon(Icons.AutoMirrored.Outlined.Logout, contentDescription = "Unlink Signal")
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
                        placeholder = SIGNAL_SEARCH_LABEL,
                    )
                }
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(SignalChatFilter.entries) { filter ->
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
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(bottom = 32.dp),
        ) {
            if (!uiState.errorBanner.isNullOrBlank()) {
                item(key = "sig-err") {
                    StatusInfoBanner(
                        message = uiState.errorBanner,
                        isError = true,
                        onDismiss = onDismissBanner,
                    )
                }
            }
            uiState.pendingProposal?.let { proposal ->
                item(key = "sig-proposal-${proposal.id}") {
                    PendingProposalCard(
                        heading = "Agent Signal proposal waiting for approval",
                        recipientLabel = proposal.chatTitle,
                        messageText = proposal.text,
                        busy = uiState.proposalBusy,
                        onApprove = onApproveProposal,
                        onDecline = onDeclineProposal,
                    )
                }
            }

            if (uiState.searchQuery.isNotBlank() && uiState.searchResults.isNotEmpty()) {
                item(key = "sig-hits-hdr") {
                    Text(
                        text = "Matching encrypted messages (${uiState.searchResults.size})",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                items(uiState.searchResults, key = { "hit-${it.chatId}-${it.messageId}" }) { hit ->
                    ChatListRow(
                        title = hit.chatTitle,
                        preview = "${hit.senderName}: ${hit.text}",
                        timeLabel = ChatTimeFormatter.formatListTimestamp(hit.timestamp),
                        unreadCount = 0,
                        isEncrypted = true,
                        onClick = { onOpenChat(hit.chatId) },
                    )
                }
            }

            val visible = if (uiState.searchQuery.isBlank()) {
                uiState.chats
            } else {
                val needle = uiState.searchQuery.trim().lowercase()
                uiState.chats.filter {
                    it.title.lowercase().contains(needle) ||
                        it.number?.lowercase()?.contains(needle) == true ||
                        it.lastMessage?.lowercase()?.contains(needle) == true
                }
            }

            if (visible.isEmpty() && !uiState.loadingChats) {
                item(key = "sig-empty") {
                    EmptyCenterMessage(
                        title = if (uiState.searchQuery.isBlank()) "No Signal chats yet" else "No matching chats",
                        subtitle = "Incoming and synced Signal conversations will appear here automatically.",
                        icon = Icons.Rounded.Lock,
                    )
                }
            }

            items(visible, key = { it.id }) { chat ->
                ChatListRow(
                    title = chat.title,
                    preview = chat.lastMessage.orEmpty(),
                    timeLabel = ChatTimeFormatter.formatListTimestamp(chat.lastMessageAt),
                    unreadCount = chat.unreadCount,
                    isEncrypted = true,
                    onClick = { onOpenChat(chat.id) },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SignalConversationScreen(
    chat: SignalChat,
    uiState: SignalUiState,
    onBack: () -> Unit,
    onComposerChange: (String) -> Unit,
    onSendMessage: () -> Unit,
    onRequestAiDraft: () -> Unit,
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
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = SIGNAL_BACK_LABEL,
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
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Lock,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(11.dp),
                                    )
                                    Text(
                                        text = if (chat.isGroup) "Encrypted group" else chat.number ?: "End-to-end encrypted",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = { onInChatSearchToggle(!uiState.inChatSearchOpen) }) {
                            Icon(Icons.Outlined.Search, contentDescription = "Search in chat")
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
            ChatComposerBar(
                value = uiState.composerText,
                placeholder = SIGNAL_MESSAGE_FIELD_LABEL,
                onValueChange = onComposerChange,
                onSend = onSendMessage,
                onRequestAiDraft = onRequestAiDraft,
                isDraftLoading = uiState.draftingReply,
                isSending = uiState.sendingMessage,
                aiDraftLabel = SIGNAL_AI_DRAFT_LABEL,
            )
        },
    ) { innerPadding ->
        val showSearch = uiState.inChatSearchOpen && uiState.inChatSearchQuery.isNotBlank()
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        ) {
            if (!uiState.errorBanner.isNullOrBlank()) {
                item(key = "sig-conv-err") {
                    StatusInfoBanner(
                        message = uiState.errorBanner,
                        isError = true,
                        onDismiss = onDismissBanner,
                    )
                }
            }
            if (!uiState.statusMessage.isNullOrBlank()) {
                item(key = "sig-conv-status") {
                    StatusInfoBanner(
                        message = uiState.statusMessage,
                        isError = false,
                        onDismiss = onDismissBanner,
                    )
                }
            }
            uiState.pendingProposal?.takeIf { it.chatId == chat.id }?.let { proposal ->
                item(key = "sig-conv-proposal-${proposal.id}") {
                    PendingProposalCard(
                        heading = "Agent proposal for ${chat.title}",
                        recipientLabel = proposal.chatTitle,
                        messageText = proposal.text,
                        busy = uiState.proposalBusy,
                        onApprove = onApproveProposal,
                        onDecline = onDeclineProposal,
                    )
                }
            }
            if (showSearch) {
                items(uiState.inChatSearchResults, key = { "sh-${it.messageId}" }) { hit ->
                    Spacer(modifier = Modifier.height(8.dp))
                    ChatMessageBubble(
                        body = hit.text,
                        fromMe = false,
                        senderName = hit.senderName,
                        timeLabel = ChatTimeFormatter.formatBubbleTime(hit.timestamp),
                    )
                }
            } else {
                if (uiState.loadingMessages && uiState.messages.isEmpty()) {
                    item(key = "sig-loading") {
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
                itemsIndexed(uiState.messages, key = { _, msg -> msg.id }) { index, msg ->
                    val prev = uiState.messages.getOrNull(index - 1)
                    val next = uiState.messages.getOrNull(index + 1)
                    val dateLabel = ChatTimeFormatter.formatDateGroup(msg.timestamp)
                    val prevDate = prev?.let { ChatTimeFormatter.formatDateGroup(it.timestamp) }
                    val showDate = prev == null || prevDate != dateLabel
                    val groupedPrev = prev != null && !showDate && prev.isOutbound == msg.isOutbound && prev.senderId == msg.senderId
                    val groupedNext = next != null && next.isOutbound == msg.isOutbound && next.senderId == msg.senderId &&
                        ChatTimeFormatter.formatDateGroup(next.timestamp) == dateLabel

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
                        fromMe = msg.isOutbound,
                        senderName = if (!msg.isOutbound && chat.isGroup) msg.senderName else null,
                        timeLabel = ChatTimeFormatter.formatBubbleTime(msg.timestamp),
                        metaSuffix = if (msg.isOutbound) "E2EE" else null,
                        groupedWithPrev = groupedPrev,
                        groupedWithNext = groupedNext,
                        showMeta = !groupedNext,
                    )
                }
            }
        }
    }
}

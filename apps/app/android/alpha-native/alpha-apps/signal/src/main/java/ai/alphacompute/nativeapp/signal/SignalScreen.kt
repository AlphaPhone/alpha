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
import ai.alphacompute.nativeapp.common.ui.AlphaBrandBlue
import ai.alphacompute.nativeapp.common.ui.AlphaEditorialTitle
import ai.alphacompute.nativeapp.common.ui.AlphaSegmentedFilterRail
import ai.alphacompute.nativeapp.common.ui.ContactMonogramAvatar
import ai.alphacompute.nativeapp.common.ui.MaterialPillSearchBar
import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Image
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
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
    onCancelLink: () -> Unit = {},
    onConfirmLink: () -> Unit = {},
    onPollLinkStatus: () -> Unit,
    onFilterChange: (SignalChatFilter) -> Unit,
    onSearchChange: (String) -> Unit,
    onRunSearch: () -> Unit,
    onOpenChat: (String) -> Unit,
    onCloseChat: () -> Unit,
    onComposerChange: (String) -> Unit,
    onSendMessage: () -> Unit,
    onRequestAiDraft: () -> Unit,
    onPickPhoto: () -> Unit = {},
    onPickFile: () -> Unit = {},
    onRemovePendingAttachment: (String) -> Unit = {},
    onLoadAttachment: (String) -> Unit = {},
    onSaveAttachment: (SignalAttachment, ByteArray) -> Unit = { _, _ -> },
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
                title = "Signal unavailable",
                subtitle = "Signal is not configured on this device yet.",
                onRetry = onRetryStatus,
            )
        }
        uiState.status == null && uiState.unreachable -> {
            SignalUnavailableScreen(
                title = "Signal is starting",
                subtitle = uiState.errorBanner ?: "Connecting to Signal...",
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
                onCancelLink = onCancelLink,
                onConfirmLink = onConfirmLink,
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
                onPickPhoto = onPickPhoto,
                onPickFile = onPickFile,
                onRemovePendingAttachment = onRemovePendingAttachment,
                onLoadAttachment = onLoadAttachment,
                onSaveAttachment = onSaveAttachment,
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
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AlphaEditorialTitle(text = "Signal")
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(bottom = 96.dp),
                contentAlignment = Alignment.Center,
            ) {
                EmptyCenterMessage(
                    title = title,
                    subtitle = subtitle,
                    icon = Icons.Outlined.CloudOff,
                    action = {
                        Button(
                            onClick = onRetry,
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AlphaBrandBlue,
                                contentColor = Color.White,
                            ),
                            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp),
                        ) {
                            Text("Try again")
                        }
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SignalLinkOnboardingScreen(
    uiState: SignalUiState,
    onDeviceNameChange: (String) -> Unit,
    onStartLink: () -> Unit,
    onCancelLink: () -> Unit,
    onConfirmLink: () -> Unit,
    onPollLinkStatus: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    val context = LocalContext.current
    val provisioningUri = uiState.activeProvisioningUri

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AlphaEditorialTitle(
                    text = "Signal",
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onPollLinkStatus) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = "Check link status",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 112.dp)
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

            if (uiState.needsLinkNamingConfirmation) {
                HairlineCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(22.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text(
                            text = "Finish linking Signal",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Your primary phone approved linking. Confirm the device name to complete setup.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedTextField(
                            value = uiState.deviceNameInput,
                            onValueChange = onDeviceNameChange,
                            label = { Text("Linked device name") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(onClick = onCancelLink, enabled = !uiState.linkingBusy) {
                                Text("Back")
                            }
                            Button(
                                onClick = onConfirmLink,
                                enabled = !uiState.linkingBusy && uiState.deviceNameInput.isNotBlank(),
                                shape = RoundedCornerShape(999.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = AlphaBrandBlue,
                                    contentColor = Color.White,
                                ),
                                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                            ) {
                                if (uiState.linkingBusy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = Color.White,
                                    )
                                } else {
                                    Text("Finish linking")
                                }
                            }
                        }
                    }
                }
            } else if (uiState.isLinkingFlow && !provisioningUri.isNullOrBlank()) {
                QrProvisioningCard(
                    title = "Link with Signal",
                    subtitle = "Scan this QR code from Signal on your primary phone to link end-to-end encrypted messaging.",
                    uri = provisioningUri,
                    steps = listOf(
                        "1. Open Signal on your primary phone",
                        "2. Tap Settings > Linked Devices > Link New Device",
                        "3. Scan this QR code to approve ${uiState.activeLink?.deviceName ?: uiState.deviceNameInput}",
                    ),
                    statusLabel = if (uiState.isQrExpired) {
                        "QR code expired. Tap refresh to generate a new code."
                    } else {
                        "Polling encrypted link status..."
                    },
                    isRefreshing = uiState.linkingBusy,
                    onCopyLink = {
                        ChatClipboardHelper.copyText(context, "Signal Link URI", provisioningUri)
                    },
                    onRefresh = onStartLink,
                )
                TextButton(
                    onClick = onCancelLink,
                    enabled = !uiState.linkingBusy,
                ) {
                    Text("Change device name or cancel")
                }
            } else {
                val configured = uiState.status?.configured != false
                HairlineCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(22.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text(
                            text = "Link Signal",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = if (!configured) {
                                "Signal is not set up on this phone."
                            } else {
                                "Link this phone to your Signal account for end-to-end encrypted messaging. Private keys stay on your device."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedTextField(
                            value = uiState.deviceNameInput,
                            onValueChange = onDeviceNameChange,
                            label = { Text("Linked device name") },
                            singleLine = true,
                            enabled = configured && !uiState.linkingBusy,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            Button(
                                onClick = onStartLink,
                                enabled = configured && !uiState.linkingBusy,
                                shape = RoundedCornerShape(999.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = AlphaBrandBlue,
                                    contentColor = Color.White,
                                ),
                                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                            ) {
                                if (uiState.linkingBusy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = Color.White,
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Outlined.QrCode2,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Generate QR code")
                                }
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
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            AlphaEditorialTitle(text = "Signal")
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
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
                        if (subtitle.isNotBlank()) {
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    IconButton(onClick = onRefresh) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = SIGNAL_REFRESH_LABEL,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = onUnlinkClick) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.Logout,
                            contentDescription = "Unlink Signal",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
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
                AlphaSegmentedFilterRail(
                    items = SignalChatFilter.entries,
                    selected = uiState.filter,
                    labelOf = { it.label },
                    onSelect = onFilterChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(bottom = 112.dp),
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
                        heading = proposal.displayActionHeading,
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

            if (visible.isEmpty() && uiState.searchResults.isEmpty() && !uiState.loadingChats) {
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
    onPickPhoto: () -> Unit,
    onPickFile: () -> Unit,
    onRemovePendingAttachment: (String) -> Unit,
    onLoadAttachment: (String) -> Unit,
    onSaveAttachment: (SignalAttachment, ByteArray) -> Unit,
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
                    windowInsets = WindowInsets(0, 0, 0, 0),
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
                            Icon(Icons.Outlined.Search, contentDescription = SIGNAL_CHAT_SEARCH_BUTTON)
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
                            placeholder = SIGNAL_CHAT_SEARCH_FIELD,
                        )
                    }
                }
                HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
            }
        },
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface),
            ) {
                if (uiState.pendingAttachments.isNotEmpty()) {
                    SignalPendingAttachmentsRow(
                        attachments = uiState.pendingAttachments,
                        onRemove = onRemovePendingAttachment,
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .clickable(enabled = !uiState.sendingMessage, onClick = onPickPhoto),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Image,
                                contentDescription = "Attach photo",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "Photo",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .clickable(enabled = !uiState.sendingMessage, onClick = onPickFile),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.AttachFile,
                                contentDescription = "Attach file",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "File",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = if (uiState.pendingAttachments.isEmpty()) {
                            "E2EE media"
                        } else {
                            "${uiState.pendingAttachments.size}/${SignalStore.MAX_PENDING_ATTACHMENTS} attached"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                ChatComposerBar(
                    value = uiState.composerText,
                    placeholder = if (uiState.pendingAttachments.isEmpty()) SIGNAL_MESSAGE_FIELD_LABEL else SIGNAL_CAPTION_FIELD_LABEL,
                    onValueChange = onComposerChange,
                    onSend = onSendMessage,
                    onRequestAiDraft = onRequestAiDraft,
                    isDraftLoading = uiState.draftingReply,
                    isSending = uiState.sendingMessage,
                    sendEnabled = uiState.canSendMessage,
                    aiDraftLabel = SIGNAL_AI_DRAFT_LABEL,
                )
            }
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
                        heading = proposal.displayActionHeading,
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
                        body = msg.text.ifBlank { msg.previewLabel },
                        fromMe = msg.isOutbound,
                        senderName = if (!msg.isOutbound && chat.isGroup) msg.senderName else null,
                        timeLabel = ChatTimeFormatter.formatBubbleTime(msg.timestamp),
                        metaSuffix = if (msg.isOutbound) "E2EE" else null,
                        groupedWithPrev = groupedPrev,
                        groupedWithNext = groupedNext,
                        showMeta = !groupedNext,
                        footerContent = if (msg.attachments.isEmpty()) {
                            null
                        } else {
                            {
                                SignalMessageAttachmentsFooter(
                                    attachments = msg.attachments,
                                    fromMe = msg.isOutbound,
                                    payloads = uiState.attachmentPayloads,
                                    loadingIds = uiState.loadingAttachmentIds,
                                    errors = uiState.attachmentErrors,
                                    onLoadAttachment = onLoadAttachment,
                                    onSaveAttachment = onSaveAttachment,
                                )
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun SignalPendingAttachmentsRow(
    attachments: List<PendingSignalAttachment>,
    onRemove: (String) -> Unit,
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(attachments, key = { it.localId }) { item ->
            val preview = remember(item.localId, item.bytes.size) {
                if (item.isImage) decodeScaledPreviewBitmap(item.bytes, maxDim = 256) else null
            }
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Row(
                    modifier = Modifier.padding(start = 8.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (preview != null) {
                        Image(
                            bitmap = preview,
                            contentDescription = item.fileName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(8.dp)),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.Description,
                            contentDescription = item.fileName,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Column(modifier = Modifier.width(116.dp)) {
                        Text(
                            text = item.fileName,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = formatSignalAttachmentSize(item.sizeBytes),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    IconButton(
                        onClick = { onRemove(item.localId) },
                        modifier = Modifier.size(26.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "Remove ${item.fileName}",
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SignalMessageAttachmentsFooter(
    attachments: List<SignalAttachment>,
    fromMe: Boolean,
    payloads: Map<String, SignalAttachmentPayload>,
    loadingIds: Set<String>,
    errors: Map<String, String>,
    onLoadAttachment: (String) -> Unit,
    onSaveAttachment: (SignalAttachment, ByteArray) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (att in attachments) {
            val payload = payloads[att.id]
            val loading = loadingIds.contains(att.id)
            val error = errors[att.id]

            if (att.isImage) {
                LaunchedEffect(att.id) {
                    if (payload == null && !loading && error == null && att.sizeBytes in 1..SignalStore.AUTO_LOAD_IMAGE_MAX_BYTES) {
                        onLoadAttachment(att.id)
                    }
                }
                val bitmap = remember(att.id, payload?.bytes?.size) {
                    payload?.bytes?.let { decodeScaledPreviewBitmap(it, maxDim = 960) }
                }
                if (bitmap != null && payload != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Image(
                            bitmap = bitmap,
                            contentDescription = att.displayName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 120.dp, max = 240.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onSaveAttachment(att, payload.bytes) },
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = listOfNotNull(
                                    att.displayName,
                                    formatSignalAttachmentSize(att.sizeBytes).takeIf { it.isNotBlank() },
                                ).joinToString(" | "),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (fromMe) Color.White.copy(alpha = 0.85f) else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "Save",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (fromMe) Color.White else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .clickable { onSaveAttachment(att, payload.bytes) }
                                    .padding(start = 8.dp),
                            )
                        }
                    }
                } else {
                    SignalAttachmentActionCard(
                        att = att,
                        fromMe = fromMe,
                        loading = loading,
                        downloaded = payload != null,
                        error = error,
                        onClick = {
                            if (payload != null) onSaveAttachment(att, payload.bytes) else onLoadAttachment(att.id)
                        },
                    )
                }
            } else {
                SignalAttachmentActionCard(
                    att = att,
                    fromMe = fromMe,
                    loading = loading,
                    downloaded = payload != null,
                    error = error,
                    onClick = {
                        if (payload != null) onSaveAttachment(att, payload.bytes) else onLoadAttachment(att.id)
                    },
                )
            }
        }
    }
}

@Composable
private fun SignalAttachmentActionCard(
    att: SignalAttachment,
    fromMe: Boolean,
    loading: Boolean,
    downloaded: Boolean,
    error: String?,
    onClick: () -> Unit,
) {
    val cardBg = if (fromMe) {
        Color.White.copy(alpha = 0.14f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    val fg = if (fromMe) Color.White else MaterialTheme.colorScheme.onSurface
    val subFg = if (fromMe) Color.White.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = cardBg,
        border = BorderStroke(1.dp, fg.copy(alpha = 0.2f)),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = !loading, onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = if (att.isImage) Icons.Outlined.Image else Icons.Outlined.Description,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(22.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = att.displayName,
                    style = MaterialTheme.typography.labelLarge,
                    color = fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val detail = error ?: listOfNotNull(
                    formatSignalAttachmentSize(att.sizeBytes).takeIf { it.isNotBlank() },
                    if (downloaded) "Tap to save" else "Encrypted on Signal CDN",
                ).joinToString(" | ")
                Text(
                    text = detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = subFg,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = fg,
                )
            } else {
                Icon(
                    imageVector = Icons.Outlined.Download,
                    contentDescription = if (downloaded) "Save attachment" else "Download attachment",
                    tint = fg,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

private fun decodeScaledPreviewBitmap(bytes: ByteArray, maxDim: Int): ImageBitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) {
        sample *= 2
    }
    val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)?.asImageBitmap()
}.getOrNull()

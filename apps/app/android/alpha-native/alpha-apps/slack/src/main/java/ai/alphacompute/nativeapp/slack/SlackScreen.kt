package ai.alphacompute.nativeapp.slack

import ai.alphacompute.nativeapp.chatkit.ChatComposerBar
import ai.alphacompute.nativeapp.chatkit.ChatListRow
import ai.alphacompute.nativeapp.chatkit.ChatMessageBubble
import ai.alphacompute.nativeapp.chatkit.ChatTimeFormatter
import ai.alphacompute.nativeapp.chatkit.EmptyCenterMessage
import ai.alphacompute.nativeapp.chatkit.HairlineCard
import ai.alphacompute.nativeapp.chatkit.PendingProposalCard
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.AddComment
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun SlackScreen(
    uiState: SlackUiState,
    onRetry: () -> Unit,
    onConnectWorkspace: () -> Unit,
    onCancelConnect: () -> Unit,
    onSelectWorkspace: (String) -> Unit,
    onSectionChange: (SlackSection) -> Unit,
    onSearchChange: (String) -> Unit,
    onRunSearch: () -> Unit,
    onOpenConversation: (String) -> Unit,
    onCloseConversation: () -> Unit,
    onOpenThread: (String) -> Unit,
    onCloseThread: () -> Unit,
    onComposerChange: (String) -> Unit,
    onSendMessage: () -> Unit,
    onRequestAiDraft: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleReaction: (ts: String, name: String, currentlyMine: Boolean) -> Unit,
    onNewDmDialogChange: (Boolean) -> Unit,
    onNewDmQueryChange: (String) -> Unit,
    onSelectDmUser: (String) -> Unit,
    onApproveDraft: (SlackDraft) -> Unit,
    onDeclineDraft: (SlackDraft) -> Unit,
    onSignOutConfirmChange: (Boolean) -> Unit,
    onSignOut: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    when {
        uiState.unreachable && uiState.accounts.isEmpty() -> {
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
                        title = "Connect Alpha Core",
                        subtitle = uiState.errorBanner ?: "Waiting for resident agent Binder connection.",
                        icon = Icons.Outlined.CloudOff,
                        action = { Button(onClick = onRetry) { Text("Retry") } },
                    )
                }
            }
        }
        !uiState.isConnected -> {
            SlackOnboardingScreen(
                uiState = uiState,
                onConnectWorkspace = onConnectWorkspace,
                onCancelConnect = onCancelConnect,
                onRetry = onRetry,
                onDismissBanner = onDismissBanner,
            )
        }
        uiState.activeConversation != null -> {
            SlackConversationScreen(
                conversation = uiState.activeConversation!!,
                uiState = uiState,
                onBack = {
                    if (uiState.activeThreadTs != null) onCloseThread() else onCloseConversation()
                },
                onOpenThread = onOpenThread,
                onComposerChange = onComposerChange,
                onSendMessage = onSendMessage,
                onRequestAiDraft = onRequestAiDraft,
                onToggleMute = onToggleMute,
                onToggleReaction = onToggleReaction,
                onDismissBanner = onDismissBanner,
            )
        }
        else -> {
            SlackChannelsListScreen(
                uiState = uiState,
                onSelectWorkspace = onSelectWorkspace,
                onConnectAnother = onConnectWorkspace,
                onSectionChange = onSectionChange,
                onSearchChange = onSearchChange,
                onRunSearch = onRunSearch,
                onOpenConversation = onOpenConversation,
                onRefresh = onRetry,
                onNewDmClick = { onNewDmDialogChange(true) },
                onApproveDraft = onApproveDraft,
                onDeclineDraft = onDeclineDraft,
                onSignOutClick = { onSignOutConfirmChange(true) },
                onDismissBanner = onDismissBanner,
            )
        }
    }

    if (uiState.newDmDialogOpen) {
        AlertDialog(
            onDismissRequest = { onNewDmDialogChange(false) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            title = { Text("New direct message") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = uiState.newDmQuery,
                        onValueChange = onNewDmQueryChange,
                        label = { Text("Find a person") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (uiState.newDmUsers.isEmpty()) {
                        Text(
                            text = "Type a name or handle to find workspace members.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Column {
                            uiState.newDmUsers.take(6).forEach { user ->
                                ListItem(
                                    headlineContent = { Text(user.displayName) },
                                    supportingContent = { Text("@${user.name}") },
                                    modifier = Modifier.clickable { onSelectDmUser(user.id) },
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { onNewDmDialogChange(false) }) {
                    Text("Close")
                }
            },
        )
    }

    if (uiState.signOutConfirmOpen) {
        val team = uiState.activeAccount?.teamName ?: "workspace"
        AlertDialog(
            onDismissRequest = { onSignOutConfirmChange(false) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            title = { Text("Disconnect $team?") },
            text = { Text("Sign out of $team on this device and revoke its local resident token.") },
            confirmButton = {
                Button(
                    onClick = onSignOut,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text("Sign out")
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SlackOnboardingScreen(
    uiState: SlackUiState,
    onConnectWorkspace: () -> Unit,
    onCancelConnect: () -> Unit,
    onRetry: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                title = {
                    Text(
                        text = "Slack",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                actions = {
                    IconButton(onClick = onRetry) {
                        Icon(Icons.Outlined.Refresh, contentDescription = SLACK_REFRESH_LABEL)
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 20.dp, vertical = 20.dp)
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
            HairlineCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Tag,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(30.dp),
                    )
                    Text(
                        text = "Connect Slack",
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        text = if (uiState.signInState == "unconfigured") {
                            "Slack OAuth client credentials are not configured on the resident agent."
                        } else {
                            "Authorize your Slack workspace in the system browser. Tokens remain inside the resident agent on device."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (uiState.isOAuthInProgress) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = "Waiting for Slack browser return...",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        OutlinedButton(
                            onClick = onCancelConnect,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Cancel")
                        }
                    } else {
                        Button(
                            onClick = onConnectWorkspace,
                            enabled = uiState.signInState != "unconfigured" && !uiState.loadingAccounts,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Connect workspace")
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SlackChannelsListScreen(
    uiState: SlackUiState,
    onSelectWorkspace: (String) -> Unit,
    onConnectAnother: () -> Unit,
    onSectionChange: (SlackSection) -> Unit,
    onSearchChange: (String) -> Unit,
    onRunSearch: () -> Unit,
    onOpenConversation: (String) -> Unit,
    onRefresh: () -> Unit,
    onNewDmClick: () -> Unit,
    onApproveDraft: (SlackDraft) -> Unit,
    onDeclineDraft: (SlackDraft) -> Unit,
    onSignOutClick: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    val activeAccount = uiState.activeAccount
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
                            Text(
                                text = activeAccount?.teamName ?: "Slack",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (activeAccount != null && activeAccount.userName.isNotBlank()) {
                                Text(
                                    text = "@${activeAccount.userName}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = onRefresh) {
                            Icon(Icons.Outlined.Refresh, contentDescription = SLACK_REFRESH_LABEL)
                        }
                        IconButton(onClick = onSignOutClick) {
                            Icon(Icons.AutoMirrored.Outlined.Logout, contentDescription = "Sign out workspace")
                        }
                    },
                )
                if (uiState.accounts.size > 1) {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(uiState.accounts, key = { it.accountId }) { account ->
                            FilterChip(
                                selected = account.accountId == activeAccount?.accountId,
                                onClick = { onSelectWorkspace(account.accountId) },
                                label = { Text(account.teamName) },
                            )
                        }
                        item(key = "add-ws") {
                            OutlinedButton(
                                onClick = onConnectAnother,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                            ) {
                                Text("+ Workspace")
                            }
                        }
                    }
                }
                Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    MaterialPillSearchBar(
                        query = uiState.searchQuery,
                        onQueryChange = { next ->
                            onSearchChange(next)
                            onRunSearch()
                        },
                        placeholder = SLACK_SEARCH_LABEL,
                    )
                }
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(SlackSection.entries) { section ->
                        FilterChip(
                            selected = uiState.section == section,
                            onClick = { onSectionChange(section) },
                            label = { Text(section.label) },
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
                onClick = onNewDmClick,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.navigationBarsPadding(),
            ) {
                Icon(Icons.Outlined.AddComment, contentDescription = SLACK_NEW_DM_LABEL)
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
                item(key = "slack-err") {
                    StatusInfoBanner(
                        message = uiState.errorBanner,
                        isError = true,
                        onDismiss = onDismissBanner,
                    )
                }
            }
            if (!uiState.statusMessage.isNullOrBlank()) {
                item(key = "slack-status") {
                    StatusInfoBanner(
                        message = uiState.statusMessage,
                        isError = false,
                        onDismiss = onDismissBanner,
                    )
                }
            }

            items(uiState.openDrafts, key = { "draft-${it.id}" }) { draft ->
                PendingProposalCard(
                    heading = "Agent Slack draft (${draft.teamName})",
                    recipientLabel = draft.destination,
                    messageText = SlackTextFormatter.formatMessageText(draft.text, uiState.directory),
                    busy = uiState.draftBusy,
                    onApprove = { onApproveDraft(draft) },
                    onDecline = { onDeclineDraft(draft) },
                )
            }

            if (uiState.searchQuery.isNotBlank() && uiState.searchMatches.isNotEmpty()) {
                item(key = "slack-matches-hdr") {
                    Text(
                        text = "Matching messages (${uiState.searchMatches.size})",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                items(uiState.searchMatches, key = { "m-${it.channel}-${it.ts}" }) { match ->
                    ChatListRow(
                        title = if (match.channel.startsWith("D")) match.channelName else "#${match.channelName.trimStart('#')}",
                        preview = "${match.userName}: ${SlackTextFormatter.formatMessageText(match.text, uiState.directory)}",
                        timeLabel = ChatTimeFormatter.formatListTimestamp(match.epochMs),
                        unreadCount = 0,
                        onClick = { onOpenConversation(match.channel) },
                    )
                }
            }

            val visible = if (uiState.searchQuery.isBlank()) {
                uiState.conversations
            } else {
                val needle = uiState.searchQuery.trim().lowercase()
                uiState.conversations.filter {
                    it.displayTitle.lowercase().contains(needle) ||
                        it.topic?.lowercase()?.contains(needle) == true
                }
            }

            if (visible.isEmpty() && !uiState.loadingConversations) {
                item(key = "slack-empty") {
                    EmptyCenterMessage(
                        title = if (uiState.searchQuery.isBlank()) "No conversations" else "No matching channels",
                        subtitle = "Switch filters or start a new direct message.",
                        icon = Icons.Outlined.Forum,
                    )
                }
            }

            items(visible, key = { it.id }) { conv ->
                val preview = conv.topic?.takeIf { it.isNotBlank() }
                    ?: if (conv.isChannel) "Channel" else "Direct message"
                ChatListRow(
                    title = conv.displayTitle,
                    avatarName = conv.name.ifBlank { conv.title },
                    preview = preview,
                    timeLabel = ChatTimeFormatter.formatListTimestamp(SlackTextFormatter.tsToEpochMs(conv.latestTs)),
                    unreadCount = conv.unread,
                    mentionCount = conv.mentions,
                    isMuted = conv.muted,
                    onClick = { onOpenConversation(conv.id) },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SlackConversationScreen(
    conversation: SlackConversation,
    uiState: SlackUiState,
    onBack: () -> Unit,
    onOpenThread: (String) -> Unit,
    onComposerChange: (String) -> Unit,
    onSendMessage: () -> Unit,
    onRequestAiDraft: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleReaction: (ts: String, name: String, currentlyMine: Boolean) -> Unit,
    onDismissBanner: () -> Unit,
) {
    val isThread = uiState.activeThreadTs != null
    val displayMessages = if (isThread) uiState.threadReplies else uiState.messages
    val listState = rememberLazyListState()
    LaunchedEffect(displayMessages.size) {
        if (displayMessages.isNotEmpty()) {
            listState.animateScrollToItem(displayMessages.lastIndex)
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
                                contentDescription = if (isThread) SLACK_BACK_CHANNEL_LABEL else SLACK_BACK_LABEL,
                            )
                        }
                    },
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            ContactMonogramAvatar(name = conversation.name.ifBlank { conversation.title }, size = 34.dp)
                            Column {
                                Text(
                                    text = if (isThread) "Thread in ${conversation.displayTitle}" else conversation.displayTitle,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val subtitle = if (isThread) {
                                    "${displayMessages.size} replies"
                                } else {
                                    conversation.topic ?: uiState.activeAccount?.teamName ?: "Slack"
                                }
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    },
                    actions = {
                        if (!isThread) {
                            IconButton(onClick = onToggleMute) {
                                Icon(
                                    imageVector = if (conversation.muted) Icons.Outlined.NotificationsOff else Icons.Outlined.NotificationsActive,
                                    contentDescription = if (conversation.muted) "Unmute channel" else "Mute channel",
                                )
                            }
                        }
                    },
                )
                HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
            }
        },
        bottomBar = {
            ChatComposerBar(
                value = uiState.composerText,
                placeholder = if (isThread) "Reply in thread" else "Message ${conversation.displayTitle}",
                onValueChange = onComposerChange,
                onSend = onSendMessage,
                onRequestAiDraft = onRequestAiDraft,
                isDraftLoading = uiState.draftingReply,
                isSending = uiState.sendingMessage,
                aiDraftLabel = SLACK_AI_DRAFT_LABEL,
            )
        },
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        ) {
            if (!uiState.errorBanner.isNullOrBlank()) {
                item(key = "slk-conv-err") {
                    StatusInfoBanner(
                        message = uiState.errorBanner,
                        isError = true,
                        onDismiss = onDismissBanner,
                    )
                }
            }
            if (!uiState.statusMessage.isNullOrBlank()) {
                item(key = "slk-conv-status") {
                    StatusInfoBanner(
                        message = uiState.statusMessage,
                        isError = false,
                        onDismiss = onDismissBanner,
                    )
                }
            }
            if (uiState.loadingMessages && displayMessages.isEmpty()) {
                item(key = "slk-loading") {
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
            itemsIndexed(displayMessages, key = { _, msg -> msg.ts }) { index, msg ->
                val prev = displayMessages.getOrNull(index - 1)
                val next = displayMessages.getOrNull(index + 1)
                val dateLabel = ChatTimeFormatter.formatDateGroup(msg.epochMs)
                val prevDate = prev?.let { ChatTimeFormatter.formatDateGroup(it.epochMs) }
                val showDate = prev == null || prevDate != dateLabel
                val groupedPrev = prev != null && !showDate && prev.own == msg.own && prev.user == msg.user
                val groupedNext = next != null && next.own == msg.own && next.user == msg.user &&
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

                val formattedText = SlackTextFormatter.formatMessageText(msg.text, uiState.directory)
                val hasFooter = msg.reactions.isNotEmpty() || (!isThread && msg.replyCount > 0)
                ChatMessageBubble(
                    body = formattedText,
                    fromMe = msg.own,
                    senderName = if (!msg.own) uiState.directory[msg.user]?.displayName ?: msg.userName else null,
                    timeLabel = ChatTimeFormatter.formatBubbleTime(msg.epochMs),
                    metaSuffix = if (msg.edited) "Edited" else null,
                    groupedWithPrev = groupedPrev,
                    groupedWithNext = groupedNext,
                    showMeta = !groupedNext,
                    footerContent = if (hasFooter) {
                        {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (msg.reactions.isNotEmpty()) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        msg.reactions.forEach { reaction ->
                                            Surface(
                                                shape = RoundedCornerShape(10.dp),
                                                color = if (reaction.mine) {
                                                    MaterialTheme.colorScheme.primaryContainer
                                                } else {
                                                    MaterialTheme.colorScheme.surfaceContainerLow
                                                },
                                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                                modifier = Modifier.clickable {
                                                    onToggleReaction(msg.ts, reaction.name, reaction.mine)
                                                },
                                            ) {
                                                Text(
                                                    text = "${SlackTextFormatter.reactionDisplay(reaction.name)} ${reaction.count}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                                if (!isThread && msg.replyCount > 0) {
                                    Text(
                                        text = if (msg.replyCount == 1) "1 reply" else "${msg.replyCount} replies",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (msg.own) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.clickable { onOpenThread(msg.ts) },
                                    )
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

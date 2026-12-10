package ai.alphacompute.nativeapp.slack

import ai.alphacompute.nativeapp.chatkit.ALPHA_DOCK_BOTTOM_CLEARANCE
import ai.alphacompute.nativeapp.chatkit.AlphaInkTokens
import ai.alphacompute.nativeapp.chatkit.ChatClipboardHelper
import ai.alphacompute.nativeapp.chatkit.ChatListRow
import ai.alphacompute.nativeapp.chatkit.ChatTimeFormatter
import ai.alphacompute.nativeapp.chatkit.CountBadgePill
import ai.alphacompute.nativeapp.chatkit.EmptyCenterMessage
import ai.alphacompute.nativeapp.chatkit.HairlineCard
import ai.alphacompute.nativeapp.chatkit.PendingProposalCard
import ai.alphacompute.nativeapp.chatkit.StatusInfoBanner
import ai.alphacompute.nativeapp.common.ui.MaterialPillSearchBar
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.AddComment
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val SlackMutedRowInk = Color(0xFFB8B8C0)

@Composable
internal fun SlackScreen(
    uiState: SlackUiState,
    onRetry: () -> Unit,
    onConnectWorkspace: () -> Unit,
    onCancelConnect: () -> Unit,
    onSelectWorkspace: (String) -> Unit,
    onWorkspaceSwitcherChange: (Boolean) -> Unit,
    onToggleChannelsCollapsed: () -> Unit,
    onToggleDirectMessagesCollapsed: () -> Unit,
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
                containerColor = AlphaInkTokens.CanvasBlack,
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
                        title = "Connecting to Alpha",
                        subtitle = uiState.errorBanner ?: "Waiting for Alpha to connect.",
                        icon = Icons.Outlined.CloudOff,
                        action = {
                            Button(
                                onClick = onRetry,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = AlphaInkTokens.AccentElectric,
                                    contentColor = AlphaInkTokens.InkPrimary,
                                ),
                            ) { Text("Retry") }
                        },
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
                onWorkspaceSwitcherChange = onWorkspaceSwitcherChange,
                onToggleChannelsCollapsed = onToggleChannelsCollapsed,
                onToggleDirectMessagesCollapsed = onToggleDirectMessagesCollapsed,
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
            containerColor = AlphaInkTokens.SurfaceObsidian,
            title = { Text("New direct message", color = AlphaInkTokens.InkPrimary) },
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
                            color = AlphaInkTokens.InkMuted,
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
            containerColor = AlphaInkTokens.SurfaceObsidian,
            title = { Text("Disconnect $team?", color = AlphaInkTokens.InkPrimary) },
            text = { Text("Sign out of $team on this phone?") },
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
        containerColor = AlphaInkTokens.CanvasBlack,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = AlphaInkTokens.CanvasBlack),
                title = {
                    Text(
                        text = "Slack",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = AlphaInkTokens.InkPrimary,
                    )
                },
                actions = {
                    IconButton(onClick = onRetry) {
                        Icon(
                            Icons.Outlined.Refresh,
                            contentDescription = SLACK_REFRESH_LABEL,
                            tint = AlphaInkTokens.InkPrimary,
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = ALPHA_DOCK_BOTTOM_CLEARANCE + 20.dp),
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
            HairlineCard(
                modifier = Modifier.fillMaxWidth(),
                containerColor = AlphaInkTokens.SurfaceObsidian,
            ) {
                Column(
                    modifier = Modifier.padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Tag,
                        contentDescription = null,
                        tint = AlphaInkTokens.InkPrimary,
                        modifier = Modifier.size(30.dp),
                    )
                    Text(
                        text = "Connect Slack",
                        style = MaterialTheme.typography.titleLarge,
                        color = AlphaInkTokens.InkPrimary,
                    )
                    Text(
                        text = if (uiState.signInState == "unconfigured") {
                            "Slack sign-in is not configured yet."
                        } else {
                            "Sign in with your browser to connect your Slack workspace."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = AlphaInkTokens.InkMuted,
                    )
                    if (uiState.isOAuthInProgress) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = AlphaInkTokens.AccentElectric,
                            )
                            Text(
                                text = "Waiting for Slack browser return...",
                                style = MaterialTheme.typography.bodyMedium,
                                color = AlphaInkTokens.InkSecondary,
                            )
                        }
                        OutlinedButton(
                            onClick = onCancelConnect,
                            border = BorderStroke(1.dp, AlphaInkTokens.HairlineBorder),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Cancel")
                        }
                    } else {
                        Button(
                            onClick = onConnectWorkspace,
                            enabled = uiState.signInState != "unconfigured" && !uiState.loadingAccounts,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AlphaInkTokens.AccentElectric,
                                contentColor = AlphaInkTokens.InkPrimary,
                            ),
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
    onWorkspaceSwitcherChange: (Boolean) -> Unit,
    onToggleChannelsCollapsed: () -> Unit,
    onToggleDirectMessagesCollapsed: () -> Unit,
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
    val groups = remember(uiState.conversations, uiState.section, uiState.searchQuery) {
        SlackChannelGrouping.partition(uiState.conversations, uiState.section, uiState.searchQuery)
    }
    val showWorkspaceRail = uiState.workspaceSwitcherOpen || uiState.accounts.size > 1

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
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = AlphaInkTokens.CanvasBlack),
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onWorkspaceSwitcherChange(!uiState.workspaceSwitcherOpen) }
                                .padding(vertical = 4.dp, horizontal = 2.dp),
                        ) {
                            SlackSquareAvatar(
                                monogram = SlackTextFormatter.workspaceMonogram(activeAccount?.teamName ?: "Slack"),
                                size = 34.dp,
                                cornerRadius = 9.dp,
                                highlighted = true,
                            )
                            Column(modifier = Modifier.weight(1f, fill = false)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = activeAccount?.teamName ?: "Slack",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = AlphaInkTokens.InkPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Icon(
                                        imageVector = if (uiState.workspaceSwitcherOpen) {
                                            Icons.Rounded.KeyboardArrowUp
                                        } else {
                                            Icons.Rounded.KeyboardArrowDown
                                        },
                                        contentDescription = "Switch workspace",
                                        tint = AlphaInkTokens.InkMuted,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                if (activeAccount != null && activeAccount.userName.isNotBlank()) {
                                    Text(
                                        text = "@${activeAccount.userName}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = AlphaInkTokens.InkMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = onRefresh) {
                            Icon(
                                Icons.Outlined.Refresh,
                                contentDescription = SLACK_REFRESH_LABEL,
                                tint = AlphaInkTokens.InkPrimary,
                            )
                        }
                        IconButton(onClick = onSignOutClick) {
                            Icon(
                                Icons.AutoMirrored.Outlined.Logout,
                                contentDescription = "Sign out workspace",
                                tint = AlphaInkTokens.InkMuted,
                            )
                        }
                    },
                )

                if (showWorkspaceRail) {
                    SlackWorkspaceRail(
                        accounts = uiState.accounts,
                        activeAccountId = activeAccount?.accountId,
                        onSelectWorkspace = onSelectWorkspace,
                        onConnectAnother = onConnectAnother,
                    )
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
                        val selected = uiState.section == section
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) AlphaInkTokens.AccentElectric else AlphaInkTokens.SurfaceObsidian,
                            border = BorderStroke(
                                width = 1.dp,
                                color = if (selected) AlphaInkTokens.AccentElectric else AlphaInkTokens.HairlineBorder,
                            ),
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onSectionChange(section) },
                        ) {
                            Text(
                                text = section.label,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) AlphaInkTokens.InkPrimary else AlphaInkTokens.InkMuted,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
                HorizontalDivider(thickness = 1.dp, color = AlphaInkTokens.HairlineBorder)
            }
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = onNewDmClick,
                containerColor = AlphaInkTokens.AccentElectric,
                contentColor = AlphaInkTokens.InkPrimary,
                shape = CircleShape,
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(bottom = ALPHA_DOCK_BOTTOM_CLEARANCE),
            ) {
                Icon(Icons.Outlined.AddComment, contentDescription = SLACK_NEW_DM_LABEL)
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
                    heading = "Draft for ${draft.teamName}",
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
                        color = AlphaInkTokens.InkMuted,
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

            if (groups.totalCount == 0 && !uiState.loadingConversations) {
                item(key = "slack-empty") {
                    EmptyCenterMessage(
                        title = if (uiState.searchQuery.isBlank()) "No conversations" else "No matching channels",
                        subtitle = "Switch filters or start a new direct message.",
                        icon = Icons.Outlined.Forum,
                    )
                }
            }

            val showChannelsSection = uiState.section != SlackSection.DIRECT &&
                (groups.channels.isNotEmpty() || uiState.section == SlackSection.ALL)
            val showDirectSection = uiState.section != SlackSection.CHANNELS &&
                (groups.directMessages.isNotEmpty() || uiState.section == SlackSection.ALL)

            if (showChannelsSection) {
                item(key = "slack-section-channels") {
                    SlackSidebarSectionHeader(
                        title = "Channels",
                        count = groups.channels.size,
                        unreadCount = groups.channelsUnread,
                        collapsed = uiState.channelsCollapsed,
                        onToggle = onToggleChannelsCollapsed,
                    )
                }
                if (!uiState.channelsCollapsed) {
                    if (groups.channels.isEmpty() && !uiState.loadingConversations) {
                        item(key = "slack-channels-none") {
                            Text(
                                text = "No channels yet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = AlphaInkTokens.InkMuted,
                                modifier = Modifier.padding(start = 42.dp, end = 16.dp, top = 4.dp, bottom = 10.dp),
                            )
                        }
                    } else {
                        items(groups.channels, key = { "ch-${it.id}" }) { conv ->
                            SlackChannelRow(
                                conversation = conv,
                                onClick = { onOpenConversation(conv.id) },
                            )
                        }
                    }
                }
                item(key = "slack-section-channels-div") {
                    HorizontalDivider(
                        modifier = Modifier.padding(top = 6.dp),
                        thickness = 1.dp,
                        color = AlphaInkTokens.HairlineBorder,
                    )
                }
            }

            if (showDirectSection) {
                item(key = "slack-section-dms") {
                    SlackSidebarSectionHeader(
                        title = "Direct Messages",
                        count = groups.directMessages.size,
                        unreadCount = groups.directMessagesUnread,
                        collapsed = uiState.directMessagesCollapsed,
                        onToggle = onToggleDirectMessagesCollapsed,
                        trailingAction = {
                            IconButton(
                                onClick = onNewDmClick,
                                modifier = Modifier.size(30.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = "Start direct message",
                                    tint = AlphaInkTokens.InkMuted,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        },
                    )
                }
                if (!uiState.directMessagesCollapsed) {
                    if (groups.directMessages.isEmpty() && !uiState.loadingConversations) {
                        item(key = "slack-dms-none") {
                            Text(
                                text = "No direct messages yet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = AlphaInkTokens.InkMuted,
                                modifier = Modifier.padding(start = 42.dp, end = 16.dp, top = 4.dp, bottom = 10.dp),
                            )
                        }
                    } else {
                        items(groups.directMessages, key = { "dm-${it.id}" }) { conv ->
                            SlackDirectMessageRow(
                                conversation = conv,
                                onClick = { onOpenConversation(conv.id) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SlackWorkspaceRail(
    accounts: List<SlackAccount>,
    activeAccountId: String?,
    onSelectWorkspace: (String) -> Unit,
    onConnectAnother: () -> Unit,
) {
    Surface(
        color = AlphaInkTokens.SurfaceObsidian,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            HorizontalDivider(thickness = 1.dp, color = AlphaInkTokens.HairlineBorder)
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(accounts, key = { it.accountId }) { account ->
                    val selected = account.accountId == activeAccountId
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (selected) AlphaInkTokens.AccentElectric else AlphaInkTokens.SurfaceElevated,
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (selected) AlphaInkTokens.AccentElectric else AlphaInkTokens.HairlineBorder,
                        ),
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelectWorkspace(account.accountId) },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        ) {
                            SlackSquareAvatar(
                                monogram = SlackTextFormatter.workspaceMonogram(account.teamName),
                                size = 26.dp,
                                cornerRadius = 7.dp,
                                highlighted = false,
                            )
                            Text(
                                text = account.teamName,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) AlphaInkTokens.InkPrimary else SlackMutedRowInk,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                item(key = "add-workspace-rail") {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = AlphaInkTokens.SurfaceElevated,
                        border = BorderStroke(1.dp, AlphaInkTokens.HairlineBorder),
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(onClick = onConnectAnother),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = "Add workspace",
                                tint = AlphaInkTokens.InkPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "Workspace",
                                style = MaterialTheme.typography.labelMedium,
                                color = AlphaInkTokens.InkPrimary,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
            }
            HorizontalDivider(thickness = 1.dp, color = AlphaInkTokens.HairlineBorder)
        }
    }
}

@Composable
private fun SlackSidebarSectionHeader(
    title: String,
    count: Int,
    unreadCount: Int,
    collapsed: Boolean,
    onToggle: () -> Unit,
    trailingAction: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (collapsed) Icons.Rounded.KeyboardArrowRight else Icons.Rounded.KeyboardArrowDown,
            contentDescription = if (collapsed) "Expand $title" else "Collapse $title",
            tint = AlphaInkTokens.InkMuted,
            modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = if (collapsed && unreadCount > 0) AlphaInkTokens.InkPrimary else AlphaInkTokens.InkMuted,
            modifier = Modifier.weight(1f),
        )
        if (collapsed && unreadCount > 0) {
            CountBadgePill(text = unreadCount.toString())
            Spacer(modifier = Modifier.width(6.dp))
        } else if (count > 0) {
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelSmall,
                color = AlphaInkTokens.InkMuted,
                modifier = Modifier.padding(end = 6.dp),
            )
        }
        if (trailingAction != null) {
            trailingAction()
        }
    }
}

@Composable
private fun SlackChannelRow(
    conversation: SlackConversation,
    onClick: () -> Unit,
) {
    val isUnread = conversation.unread > 0
    val cleanName = conversation.name.ifBlank { conversation.title }.trimStart('#')
    val titleColor = when {
        isUnread -> AlphaInkTokens.InkPrimary
        conversation.muted -> AlphaInkTokens.InkMuted
        else -> SlackMutedRowInk
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 18.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (conversation.isPrivateChannel) Icons.Rounded.Lock else Icons.Outlined.Tag,
            contentDescription = if (conversation.isPrivateChannel) "Private channel" else "Channel",
            tint = if (isUnread) AlphaInkTokens.InkPrimary else AlphaInkTokens.InkMuted,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = cleanName,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (isUnread) FontWeight.Bold else FontWeight.Normal,
                    color = titleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (conversation.muted) {
                    Icon(
                        imageVector = Icons.Outlined.NotificationsOff,
                        contentDescription = "Muted",
                        tint = AlphaInkTokens.InkMuted,
                        modifier = Modifier.size(13.dp),
                    )
                }
            }
            if (!conversation.topic.isNullOrBlank()) {
                Text(
                    text = conversation.topic,
                    style = MaterialTheme.typography.bodySmall,
                    color = AlphaInkTokens.InkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (conversation.mentions > 0) {
            Spacer(modifier = Modifier.width(6.dp))
            CountBadgePill(text = "@${conversation.mentions}")
        }
        if (isUnread) {
            Spacer(modifier = Modifier.width(6.dp))
            CountBadgePill(text = conversation.unread.toString())
        }
    }
}

@Composable
private fun SlackDirectMessageRow(
    conversation: SlackConversation,
    onClick: () -> Unit,
) {
    val isUnread = conversation.unread > 0
    val timeLabel = ChatTimeFormatter.formatListTimestamp(SlackTextFormatter.tsToEpochMs(conversation.latestTs))
    val titleColor = when {
        isUnread -> AlphaInkTokens.InkPrimary
        conversation.muted -> AlphaInkTokens.InkMuted
        else -> SlackMutedRowInk
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SlackSquareAvatar(
            monogram = SlackTextFormatter.workspaceMonogram(conversation.displayTitle),
            size = 30.dp,
            cornerRadius = 8.dp,
            highlighted = isUnread,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = conversation.displayTitle,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (isUnread) FontWeight.Bold else FontWeight.Normal,
                    color = titleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (conversation.muted) {
                    Icon(
                        imageVector = Icons.Outlined.NotificationsOff,
                        contentDescription = "Muted",
                        tint = AlphaInkTokens.InkMuted,
                        modifier = Modifier.size(13.dp),
                    )
                }
            }
        }
        if (timeLabel.isNotBlank() && !isUnread && conversation.mentions == 0) {
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = timeLabel,
                style = MaterialTheme.typography.labelSmall,
                color = AlphaInkTokens.InkMuted,
            )
        }
        if (conversation.mentions > 0) {
            Spacer(modifier = Modifier.width(6.dp))
            CountBadgePill(text = "@${conversation.mentions}")
        }
        if (isUnread) {
            Spacer(modifier = Modifier.width(6.dp))
            CountBadgePill(text = conversation.unread.toString())
        }
    }
}

@Composable
private fun SlackSquareAvatar(
    monogram: String,
    size: Dp,
    cornerRadius: Dp,
    highlighted: Boolean = false,
) {
    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = Modifier
            .size(size)
            .clip(shape)
            .background(if (highlighted) AlphaInkTokens.AccentElectric else AlphaInkTokens.SurfaceElevated)
            .border(
                width = 1.dp,
                color = if (highlighted) AlphaInkTokens.AccentElectric else AlphaInkTokens.HairlineBorder,
                shape = shape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = monogram,
            style = MaterialTheme.typography.labelMedium,
            fontSize = if (size <= 28.dp) 10.sp else 12.sp,
            fontWeight = FontWeight.Bold,
            color = AlphaInkTokens.InkPrimary,
            maxLines = 1,
        )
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
    val threadPresentation = remember(uiState.activeThreadTs, uiState.messages, uiState.threadReplies) {
        SlackChannelGrouping.buildThreadPresentation(
            activeThreadTs = uiState.activeThreadTs,
            channelMessages = uiState.messages,
            threadReplies = uiState.threadReplies,
        )
    }
    val feedMessages = if (isThread) threadPresentation.replies else uiState.messages
    val listState = rememberLazyListState()
    LaunchedEffect(feedMessages.size, isThread) {
        if (feedMessages.isNotEmpty()) {
            val targetIndex = (feedMessages.lastIndex + if (isThread && threadPresentation.parent != null) 2 else 0)
            listState.animateScrollToItem(targetIndex.coerceAtLeast(0))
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
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = AlphaInkTokens.CanvasBlack),
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = if (isThread) SLACK_BACK_CHANNEL_LABEL else SLACK_BACK_LABEL,
                                tint = AlphaInkTokens.InkPrimary,
                            )
                        }
                    },
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (isThread) {
                                Box(
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(AlphaInkTokens.AccentElectric),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Forum,
                                        contentDescription = null,
                                        tint = AlphaInkTokens.InkPrimary,
                                        modifier = Modifier.size(17.dp),
                                    )
                                }
                            } else if (conversation.isChannel) {
                                Box(
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(AlphaInkTokens.SurfaceElevated)
                                        .border(1.dp, AlphaInkTokens.HairlineBorder, RoundedCornerShape(8.dp)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = if (conversation.isPrivateChannel) Icons.Rounded.Lock else Icons.Outlined.Tag,
                                        contentDescription = null,
                                        tint = AlphaInkTokens.InkPrimary,
                                        modifier = Modifier.size(17.dp),
                                    )
                                }
                            } else {
                                SlackSquareAvatar(
                                    monogram = SlackTextFormatter.workspaceMonogram(conversation.displayTitle),
                                    size = 32.dp,
                                    cornerRadius = 8.dp,
                                )
                            }
                            Column {
                                Text(
                                    text = if (isThread) "Thread" else conversation.displayTitle,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = AlphaInkTokens.InkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val subtitle = if (isThread) {
                                    "${conversation.displayTitle} | ${threadPresentation.replyCount} ${if (threadPresentation.replyCount == 1) "reply" else "replies"}"
                                } else {
                                    conversation.topic ?: uiState.activeAccount?.teamName ?: "Slack"
                                }
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AlphaInkTokens.InkMuted,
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
                                    imageVector = if (conversation.muted) {
                                        Icons.Outlined.NotificationsOff
                                    } else {
                                        Icons.Outlined.NotificationsActive
                                    },
                                    contentDescription = if (conversation.muted) "Unmute channel" else "Mute channel",
                                    tint = if (conversation.muted) AlphaInkTokens.InkMuted else AlphaInkTokens.InkPrimary,
                                )
                            }
                        }
                    },
                )
                HorizontalDivider(thickness = 1.dp, color = AlphaInkTokens.HairlineBorder)
            }
        },
        bottomBar = {
            SlackComposerBar(
                value = uiState.composerText,
                placeholder = if (isThread) {
                    "Reply in thread"
                } else {
                    "Message ${conversation.displayTitle}"
                },
                onValueChange = onComposerChange,
                onSend = onSendMessage,
                onRequestAiDraft = onRequestAiDraft,
                isDraftLoading = uiState.draftingReply,
                isSending = uiState.sendingMessage,
            )
        },
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .background(AlphaInkTokens.CanvasBlack)
                .padding(innerPadding),
            contentPadding = PaddingValues(top = 8.dp, bottom = 16.dp),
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
            if (uiState.loadingMessages && feedMessages.isEmpty() && threadPresentation.parent == null) {
                item(key = "slk-loading") {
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

            if (isThread && threadPresentation.parent != null) {
                item(key = "thread-parent-${threadPresentation.parent.ts}") {
                    Surface(
                        color = AlphaInkTokens.SurfaceObsidian,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        SlackMessageRow(
                            message = threadPresentation.parent,
                            directory = uiState.directory,
                            groupedWithPrev = false,
                            isThread = true,
                            onOpenThread = null,
                            onToggleReaction = onToggleReaction,
                        )
                    }
                }
                item(key = "thread-divider") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        val replyLabel = when (threadPresentation.replyCount) {
                            0 -> "Start a thread"
                            1 -> "1 reply"
                            else -> "${threadPresentation.replyCount} replies"
                        }
                        Text(
                            text = replyLabel,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = AlphaInkTokens.InkMuted,
                        )
                        HorizontalDivider(
                            modifier = Modifier.weight(1f),
                            thickness = 1.dp,
                            color = AlphaInkTokens.HairlineBorder,
                        )
                    }
                }
            }

            itemsIndexed(feedMessages, key = { _, msg -> msg.ts }) { index, msg ->
                val prev = feedMessages.getOrNull(index - 1)
                val dateLabel = ChatTimeFormatter.formatDateGroup(msg.epochMs)
                val prevDate = prev?.let { ChatTimeFormatter.formatDateGroup(it.epochMs) }
                val showDate = !isThread && (prev == null || prevDate != dateLabel)
                val groupedPrev = prev != null && !showDate && prev.own == msg.own && prev.user == msg.user

                if (showDate) {
                    SlackDateDivider(label = dateLabel)
                }

                SlackMessageRow(
                    message = msg,
                    directory = uiState.directory,
                    groupedWithPrev = groupedPrev,
                    isThread = isThread,
                    onOpenThread = if (!isThread) ({ onOpenThread(msg.ts) }) else null,
                    onToggleReaction = onToggleReaction,
                )
            }
        }
    }
}

@Composable
private fun SlackDateDivider(label: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            thickness = 1.dp,
            color = AlphaInkTokens.HairlineBorder,
        )
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = AlphaInkTokens.SurfaceObsidian,
            border = BorderStroke(1.dp, AlphaInkTokens.HairlineBorder),
            modifier = Modifier.padding(horizontal = 10.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = AlphaInkTokens.InkMuted,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
            )
        }
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            thickness = 1.dp,
            color = AlphaInkTokens.HairlineBorder,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun SlackMessageRow(
    message: SlackMessage,
    directory: Map<String, SlackUser>,
    groupedWithPrev: Boolean,
    isThread: Boolean,
    onOpenThread: (() -> Unit)?,
    onToggleReaction: (ts: String, name: String, currentlyMine: Boolean) -> Unit,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val senderName = directory[message.user]?.displayName
        ?: message.userName.ifBlank { "Member" }
    val formattedText = SlackTextFormatter.formatMessageText(message.text, directory)
    val timeLabel = ChatTimeFormatter.formatBubbleTime(message.epochMs)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = {},
                onLongClick = {
                    ChatClipboardHelper.copyText(context, "Slack message", formattedText)
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                },
            )
            .padding(
                start = 16.dp,
                end = 16.dp,
                top = if (groupedWithPrev) 2.dp else 10.dp,
                bottom = 4.dp,
            ),
        verticalAlignment = Alignment.Top,
    ) {
        if (groupedWithPrev) {
            Spacer(modifier = Modifier.width(36.dp))
        } else {
            SlackSquareAvatar(
                monogram = SlackTextFormatter.workspaceMonogram(senderName),
                size = 36.dp,
                cornerRadius = 8.dp,
                highlighted = message.own,
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (!groupedWithPrev) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = senderName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = AlphaInkTokens.InkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (message.own) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = AlphaInkTokens.SurfaceElevated,
                            border = BorderStroke(1.dp, AlphaInkTokens.HairlineBorder),
                        ) {
                            Text(
                                text = "you",
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 10.sp,
                                color = AlphaInkTokens.InkSecondary,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                            )
                        }
                    }
                    if (timeLabel.isNotBlank()) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = timeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = AlphaInkTokens.InkMuted,
                        )
                    }
                    if (message.edited) {
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = "(edited)",
                            style = MaterialTheme.typography.labelSmall,
                            color = AlphaInkTokens.InkMuted,
                        )
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    if (!isThread && onOpenThread != null) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.Reply,
                            contentDescription = "Reply in thread",
                            tint = AlphaInkTokens.InkMuted,
                            modifier = Modifier
                                .size(22.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(onClick = onOpenThread)
                                .padding(2.dp),
                        )
                    }
                }
            }

            Text(
                text = formattedText,
                style = MaterialTheme.typography.bodyLarge,
                color = AlphaInkTokens.InkPrimary,
                lineHeight = 21.sp,
            )

            if (message.reactions.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(top = 2.dp),
                ) {
                    message.reactions.forEach { reaction ->
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (reaction.mine) AlphaInkTokens.AccentElectric else AlphaInkTokens.SurfaceElevated,
                            border = BorderStroke(
                                width = 1.dp,
                                color = if (reaction.mine) AlphaInkTokens.AccentElectric else AlphaInkTokens.HairlineBorder,
                            ),
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .clickable { onToggleReaction(message.ts, reaction.name, reaction.mine) },
                        ) {
                            Text(
                                text = "${SlackTextFormatter.reactionDisplay(reaction.name)} ${reaction.count}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = AlphaInkTokens.InkPrimary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                }
            }

            if (!isThread && message.replyCount > 0 && onOpenThread != null) {
                val lastReplyTime = message.latestReply
                    ?.let { SlackTextFormatter.tsToEpochMs(it) }
                    ?.takeIf { it > 0L }
                    ?.let { ChatTimeFormatter.formatListTimestamp(it) }
                    .orEmpty()
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = AlphaInkTokens.SurfaceObsidian,
                    border = BorderStroke(1.dp, AlphaInkTokens.HairlineBorder),
                    modifier = Modifier
                        .padding(top = 3.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onOpenThread),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Forum,
                            contentDescription = null,
                            tint = AlphaInkTokens.InkPrimary,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = if (message.replyCount == 1) "1 reply" else "${message.replyCount} replies",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = AlphaInkTokens.InkPrimary,
                        )
                        if (lastReplyTime.isNotBlank()) {
                            Text(
                                text = "Last reply $lastReplyTime",
                                style = MaterialTheme.typography.labelSmall,
                                color = AlphaInkTokens.InkMuted,
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = "Open thread",
                            tint = AlphaInkTokens.InkMuted,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SlackComposerBar(
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    onRequestAiDraft: () -> Unit,
    isDraftLoading: Boolean,
    isSending: Boolean,
) {
    val sendEnabled = value.isNotBlank() && !isSending
    val density = LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > WindowInsets.navigationBars.getBottom(density)
    Surface(
        color = AlphaInkTokens.SurfaceObsidian,
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding()
            .padding(bottom = if (imeVisible) 0.dp else ALPHA_DOCK_BOTTOM_CLEARANCE),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(thickness = 1.dp, color = AlphaInkTokens.HairlineBorder)
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = AlphaInkTokens.SurfaceElevated,
                border = BorderStroke(1.dp, AlphaInkTokens.HairlineBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 42.dp)
                            .padding(start = 14.dp, end = 14.dp, top = 11.dp, bottom = 6.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (value.isEmpty()) {
                            Text(
                                text = placeholder,
                                style = MaterialTheme.typography.bodyLarge,
                                color = AlphaInkTokens.InkMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = value,
                            onValueChange = onValueChange,
                            maxLines = 5,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(
                                color = AlphaInkTokens.InkPrimary,
                            ),
                            cursorBrush = SolidColor(AlphaInkTokens.InkPrimary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(
                                onSend = { if (sendEnabled) onSend() },
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = AlphaInkTokens.SurfaceObsidian,
                            border = BorderStroke(1.dp, AlphaInkTokens.HairlineBorder),
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(enabled = !isDraftLoading && !isSending, onClick = onRequestAiDraft),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                if (isDraftLoading) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp,
                                        color = AlphaInkTokens.AccentElectric,
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Outlined.EditNote,
                                        contentDescription = SLACK_AI_DRAFT_LABEL,
                                        tint = AlphaInkTokens.InkPrimary,
                                        modifier = Modifier.size(15.dp),
                                    )
                                }
                                Text(
                                    text = "Draft",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AlphaInkTokens.InkPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (sendEnabled) AlphaInkTokens.AccentElectric else AlphaInkTokens.SurfaceObsidian,
                            border = if (sendEnabled) null else BorderStroke(1.dp, AlphaInkTokens.HairlineBorder),
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(enabled = sendEnabled, onClick = onSend),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                if (isSending) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = AlphaInkTokens.InkPrimary,
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.Send,
                                        contentDescription = "Send",
                                        tint = if (sendEnabled) AlphaInkTokens.InkPrimary else AlphaInkTokens.InkMuted,
                                        modifier = Modifier.size(17.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

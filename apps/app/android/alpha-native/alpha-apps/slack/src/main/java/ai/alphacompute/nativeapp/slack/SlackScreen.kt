package ai.alphacompute.nativeapp.slack

import ai.alphacompute.nativeapp.chatkit.ChatClipboardHelper
import ai.alphacompute.nativeapp.chatkit.ChatComposerBar
import ai.alphacompute.nativeapp.chatkit.ChatListRow
import ai.alphacompute.nativeapp.chatkit.ChatTimeFormatter
import ai.alphacompute.nativeapp.chatkit.CircularAvatarImage
import ai.alphacompute.nativeapp.chatkit.CountBadgePill
import ai.alphacompute.nativeapp.chatkit.EmptyCenterMessage
import ai.alphacompute.nativeapp.chatkit.HairlineCard
import ai.alphacompute.nativeapp.chatkit.PendingProposalCard
import ai.alphacompute.nativeapp.chatkit.StatusInfoBanner
import ai.alphacompute.nativeapp.common.ui.AlphaBrandBlue
import ai.alphacompute.nativeapp.common.ui.AlphaEntryField
import ai.alphacompute.nativeapp.common.ui.AlphaEntryHeader
import ai.alphacompute.nativeapp.common.ui.AlphaEntrySheet
import ai.alphacompute.nativeapp.common.ui.AlphaEditorialTitle
import ai.alphacompute.nativeapp.common.ui.AlphaSegmentedFilterRail
import ai.alphacompute.nativeapp.common.ui.ContactMonogramAvatar
import ai.alphacompute.nativeapp.common.screen.screenPlacement
import ai.alphacompute.nativeapp.common.screen.showsGroup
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

@Composable
internal fun SlackScreen(
    mounts: SlackMounts,
    uiState: SlackUiState,
    avatarLoader: SlackAvatarLoader<ImageBitmap>? = null,
    onRetry: () -> Unit,
    onConnectWorkspace: () -> Unit,
    onCancelConnect: () -> Unit,
    onSelectWorkspace: (String) -> Unit,
    onWorkspaceSwitcherChange: (Boolean) -> Unit,
    onMenuChange: (Boolean) -> Unit,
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
    onPickFile: () -> Unit = {},
    onClearPendingUpload: () -> Unit = {},
    onMessageActionTargetChange: (SlackMessage?) -> Unit,
    onBeginEditMessage: (SlackMessage) -> Unit = {},
    onCancelEditMessage: () -> Unit = {},
    onRequestDeleteMessage: (SlackMessage) -> Unit = {},
    onDismissDeleteMessage: () -> Unit = {},
    onConfirmDeleteMessage: () -> Unit = {},
    onToggleMute: () -> Unit,
    onToggleReaction: (ts: String, name: String, currentlyMine: Boolean) -> Unit,
    onNewDmDialogChange: (Boolean) -> Unit,
    onNewDmQueryChange: (String) -> Unit,
    onSelectDmUser: (String) -> Unit,
    onMemberProfile: (SlackUser?) -> Unit,
    onMessageProfile: (SlackUser) -> Unit,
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
                        AlphaEditorialTitle(text = "Slack")
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(bottom = 96.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        EmptyCenterMessage(
                            title = "Slack is not ready yet",
                            subtitle = uiState.errorBanner ?: "Could not reach Alpha. Try again in a moment.",
                            icon = Icons.Outlined.CloudOff,
                            action = {
                                Button(
                                    onClick = onRetry,
                                    shape = CircleShape,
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
        !uiState.isConnected -> {
            SlackOnboardingScreen(
                uiState = uiState,
                onConnectWorkspace = onConnectWorkspace,
                onCancelConnect = onCancelConnect,
                onDismissBanner = onDismissBanner,
            )
        }
        uiState.activeConversation != null -> {
            SlackConversationScreen(
                mounts = mounts,
                onMemberProfile = onMemberProfile,
                conversation = uiState.activeConversation!!,
                uiState = uiState,
                avatarLoader = avatarLoader,
                onBack = {
                    if (uiState.activeThreadTs != null) onCloseThread() else onCloseConversation()
                },
                onOpenThread = onOpenThread,
                onComposerChange = onComposerChange,
                onSendMessage = onSendMessage,
                onRequestAiDraft = onRequestAiDraft,
                onPickFile = onPickFile,
                onClearPendingUpload = onClearPendingUpload,
                onMessageActionTargetChange = onMessageActionTargetChange,
                onBeginEditMessage = onBeginEditMessage,
                onCancelEditMessage = onCancelEditMessage,
                onRequestDeleteMessage = onRequestDeleteMessage,
                onToggleMute = onToggleMute,
                onToggleReaction = onToggleReaction,
                onDismissBanner = onDismissBanner,
            )
        }
        else -> {
            SlackChannelsListScreen(
                mounts = mounts,
                onMemberProfile = onMemberProfile,
                uiState = uiState,
                avatarLoader = avatarLoader,
                onSelectWorkspace = onSelectWorkspace,
                onWorkspaceSwitcherChange = onWorkspaceSwitcherChange,
                onMenuChange = onMenuChange,
                onToggleChannelsCollapsed = onToggleChannelsCollapsed,
                onToggleDirectMessagesCollapsed = onToggleDirectMessagesCollapsed,
                onConnectAnother = onConnectWorkspace,
                onCancelConnect = onCancelConnect,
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
        val close = { onNewDmDialogChange(false) }
        AlphaEntrySheet(onDismiss = close) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AlphaEntryHeader(
                    title = "New direct message",
                    onCancel = close,
                    cancelLabel = "Close",
                    cancelModifier = Modifier.screenPlacement(mounts.controls, SlackPanel.DM, "Close"),
                )
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    AlphaEntryField(
                        value = uiState.newDmQuery,
                        onValueChange = onNewDmQueryChange,
                        label = SLACK_PERSON_LABEL,
                        modifier = Modifier.fillMaxWidth().screenPlacement(mounts.controls, SlackPanel.DM, SLACK_PERSON_LABEL),
                    )
                }
                if (uiState.newDmUsers.isNotEmpty()) {
                    LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 324.dp)) {
                        items(uiState.newDmUsers.take(6)) { user ->
                            val userAvatar = rememberSlackAvatar(avatarLoader, SlackAvatarResolver.forUser(user))
                            ListItem(
                                leadingContent = {
                                    CircularAvatarImage(
                                        name = user.displayName,
                                        avatarBitmap = userAvatar,
                                        size = 36.dp,
                                    )
                                },
                                headlineContent = { Text(user.displayName) },
                                supportingContent = {
                                    SlackTextFormatter.memberLabel(user.id, user.name)?.let { Text("@$it") }
                                },
                                modifier = Modifier.clickable { onSelectDmUser(user.id) },
                            )
                        }
                    }
                }
            }
        }
    }

    uiState.memberProfile?.let { person ->
        val avatar = rememberSlackAvatar(avatarLoader, SlackAvatarResolver.forUser(person))
        val handle = SlackTextFormatter.memberLabel(person.id, person.name)
        AlertDialog(
            onDismissRequest = { onMemberProfile(null) },
            icon = { CircularAvatarImage(name = person.displayName, avatarBitmap = avatar, size = 64.dp) },
            title = { Text(person.displayName) },
            text = { if (handle != null) Text("@$handle") },
            dismissButton = { TextButton(onClick = { onMemberProfile(null) }) { Text("Close") } },
            confirmButton = {
                if (uiState.canMessageProfile(person)) {
                    TextButton(onClick = { onMessageProfile(person) }) { Text("Message") }
                }
            },
        )
    }

    if (uiState.pendingDeleteMessage != null) {
        AlertDialog(
            onDismissRequest = onDismissDeleteMessage,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            title = { Text("Delete message?", color = MaterialTheme.colorScheme.onSurface) },
            text = { Text("This permanently deletes your message from Slack.") },
            confirmButton = {
                Button(
                    onClick = onConfirmDeleteMessage,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissDeleteMessage) {
                    Text("Cancel")
                }
            },
        )
    }

    if (uiState.signOutConfirmOpen) {
        val team = uiState.activeAccount?.teamName ?: "workspace"
        AlertDialog(
            onDismissRequest = { onSignOutConfirmChange(false) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            title = { Text("Disconnect $team?", color = MaterialTheme.colorScheme.onSurface) },
            text = { Text("Sign out of $team on this phone?") },
            confirmButton = {
                Button(
                    onClick = onSignOut,
                    shape = CircleShape,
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

@Composable
private fun SlackOnboardingScreen(
    uiState: SlackUiState,
    onConnectWorkspace: () -> Unit,
    onCancelConnect: () -> Unit,
    onDismissBanner: () -> Unit,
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
                    .padding(start = 20.dp, end = 16.dp, top = 8.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AlphaEditorialTitle(text = "Slack")
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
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
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Column(
                        modifier = Modifier.padding(22.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Tag,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "Slack",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = "Connect Slack",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = if (uiState.signInState == "unconfigured") {
                                "Slack sign-in is not set up on this phone."
                            } else {
                                "Approve Alpha in your browser. If Slack asks to get its app after signing in, close the browser and tap Connect workspace again."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            lineHeight = 21.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        if (uiState.isOAuthInProgress) {
                            val progressLabel = when {
                                uiState.startingOAuth -> "Starting Slack sign-in..."
                                uiState.completingOAuth -> "Finishing Slack sign-in..."
                                else -> "Waiting for Slack..."
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = AlphaBrandBlue,
                                    )
                                    Text(
                                        text = progressLabel,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                                if (!uiState.completingOAuth) {
                                    TextButton(onClick = onCancelConnect) {
                                        Text("Cancel", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                Button(
                                    onClick = onConnectWorkspace,
                                    enabled = uiState.signInState != "unconfigured" && !uiState.loadingAccounts,
                                    shape = CircleShape,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = AlphaBrandBlue,
                                        contentColor = Color.White,
                                        disabledContainerColor = AlphaBrandBlue.copy(alpha = 0.45f),
                                        disabledContentColor = Color.White,
                                    ),
                                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
                                ) {
                                    Text(
                                        text = "Connect workspace",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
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

@Composable
private fun SlackChannelsListScreen(
    mounts: SlackMounts,
    onMemberProfile: (SlackUser) -> Unit,
    uiState: SlackUiState,
    avatarLoader: SlackAvatarLoader<ImageBitmap>?,
    onSelectWorkspace: (String) -> Unit,
    onWorkspaceSwitcherChange: (Boolean) -> Unit,
    onMenuChange: (Boolean) -> Unit,
    onToggleChannelsCollapsed: () -> Unit,
    onToggleDirectMessagesCollapsed: () -> Unit,
    onConnectAnother: () -> Unit,
    onCancelConnect: () -> Unit,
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
    val groups = remember(uiState.conversations, uiState.section, uiState.searchQuery, uiState.directory, activeAccount) {
        SlackChannelGrouping.partition(
            conversations = uiState.conversations,
            section = uiState.section,
            searchQuery = uiState.searchQuery,
            directory = uiState.directory,
            activeAccount = activeAccount,
        )
    }
    val showWorkspaceRail = uiState.workspaceSwitcherOpen || uiState.accounts.size > 1

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
                    .statusBarsPadding(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .clip(CircleShape)
                            .clickable { onWorkspaceSwitcherChange(!uiState.workspaceSwitcherOpen) }
                            .padding(vertical = 4.dp, horizontal = 2.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(AlphaBrandBlue),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = SlackTextFormatter.workspaceMonogram(activeAccount?.teamName ?: "S"),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                maxLines = 1,
                            )
                        }
                        Text(
                            text = activeAccount?.teamName ?: "Slack",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onBackground,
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
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(onClick = onNewDmClick, modifier = Modifier.screenPlacement(mounts.controls, SlackPanel.CHANNELS, SLACK_NEW_DM_LABEL)) {
                        Icon(
                            Icons.Outlined.Edit,
                            contentDescription = SLACK_NEW_DM_LABEL,
                            tint = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                    Box {
                        IconButton(onClick = { onMenuChange(true) }, modifier = Modifier.screenPlacement(mounts.controls, SlackPanel.CHANNELS, SLACK_MENU_LABEL)) {
                            Icon(
                                Icons.Rounded.MoreHoriz,
                                contentDescription = SLACK_MENU_LABEL,
                                tint = MaterialTheme.colorScheme.onBackground,
                            )
                        }
                        DropdownMenu(
                            expanded = uiState.menuOpen,
                            onDismissRequest = { onMenuChange(false) },
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            DropdownMenuItem(
                                text = { Text(SLACK_REFRESH_LABEL) },
                                modifier = Modifier.screenPlacement(mounts.controls, SlackPanel.MENU, SLACK_REFRESH_LABEL),
                                onClick = {
                                    onMenuChange(false)
                                    onRefresh()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Add workspace") },
                                onClick = {
                                    onMenuChange(false)
                                    onConnectAnother()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Sign out") },
                                onClick = {
                                    onMenuChange(false)
                                    onSignOutClick()
                                },
                            )
                        }
                    }
                }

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
                        onPlaced = mounts::placeSearch,
                    )
                }

                AlphaSegmentedFilterRail(
                    items = SlackSection.entries,
                    selected = uiState.section,
                    labelOf = { it.label },
                    onSelect = onSectionChange,
                    itemModifier = { Modifier.screenPlacement(mounts.controls, SlackPanel.CHANNELS, it.label) },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(innerPadding),
            contentPadding = PaddingValues(top = 4.dp, bottom = 112.dp),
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
            if (uiState.isOAuthInProgress) {
                item(key = "slack-oauth-adding") {
                    val progressLabel = when {
                        uiState.startingOAuth -> "Starting Slack sign-in..."
                        uiState.completingOAuth -> "Finishing Slack sign-in..."
                        else -> "Waiting for Slack..."
                    }
                    HairlineCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = AlphaBrandBlue,
                                )
                                Text(
                                    text = progressLabel,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            if (!uiState.completingOAuth) {
                                TextButton(onClick = onCancelConnect) {
                                    Text("Cancel", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }

            items(uiState.openDrafts, key = { "draft-${it.id}" }) { draft ->
                PendingProposalCard(
                    heading = "Draft for ${draft.teamName}",
                    recipientLabel = SlackTextFormatter.knownSystemUserName(draft.destination) ?: draft.destination,
                    messageText = SlackTextFormatter.formatMessageText(draft.text, uiState.directory, uiState.unknownMembers),
                    busy = uiState.draftBusy,
                    onApprove = { onApproveDraft(draft) },
                    onDecline = { onDeclineDraft(draft) },
                )
            }

            if (uiState.searchQuery.isNotBlank() && uiState.searchMatches.isNotEmpty()) {
                item(key = "slack-matches-hdr") {
                    Text(
                        text = "MATCHING MESSAGES",
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                    )
                }
                items(uiState.searchMatches, key = { "m-${it.channel}-${it.ts}" }) { match ->
                    val matchAvatar = rememberSlackAvatar(
                        avatarLoader = avatarLoader,
                        rawUrl = SlackAvatarResolver.forUser(uiState.directory[match.user]),
                    )
                    ChatListRow(
                        title = SlackTextFormatter.formatSearchChannelTitle(
                            match = match,
                            conversations = uiState.conversations,
                            directory = uiState.directory,
                            activeAccount = activeAccount,
                        ),
                        preview = "",
                        previewContent = { modifier ->
                            SlackMessageText(
                                raw = match.text,
                                directory = uiState.directory,
                                unknown = uiState.unknownMembers,
                                avatarLoader = avatarLoader,
                                onMemberProfile = onMemberProfile,
                                sender = SlackTextFormatter.senderName(match.user, match.userName, uiState.directory),
                                modifier = modifier,
                            )
                        },
                        timeLabel = ChatTimeFormatter.formatListTimestamp(match.epochMs),
                        unreadCount = 0,
                        avatarBitmap = matchAvatar,
                        onClick = { onOpenConversation(match.channel) },
                    )
                }
            }

            if (groups.totalCount == 0 && uiState.searchMatches.isEmpty() && !uiState.loadingConversations) {
                item(key = "slack-empty") {
                    EmptyCenterMessage(
                        title = if (uiState.searchQuery.isBlank()) "No conversations" else "No matching channels",
                        subtitle = "Switch filters or start a direct message.",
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
                        title = "CHANNELS",
                        unreadCount = groups.channelsUnread,
                        collapsed = uiState.channelsCollapsed,
                        onToggle = onToggleChannelsCollapsed,
                    )
                }
                if (!uiState.channelsCollapsed) {
                    if (groups.channels.isEmpty() && !uiState.loadingConversations) {
                        item(key = "slack-channels-none") {
                            Text(
                                text = "No channels here",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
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
            }

            if (showDirectSection) {
                item(key = "slack-section-dms") {
                    SlackSidebarSectionHeader(
                        title = "DIRECT MESSAGES",
                        unreadCount = groups.directMessagesUnread,
                        collapsed = uiState.directMessagesCollapsed,
                        onToggle = onToggleDirectMessagesCollapsed,
                    )
                }
                if (!uiState.directMessagesCollapsed) {
                    if (groups.directMessages.isEmpty() && !uiState.loadingConversations) {
                        item(key = "slack-dms-none") {
                            Text(
                                text = "No direct messages yet",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                            )
                        }
                    } else {
                        items(groups.directMessages, key = { "dm-${it.id}" }) { conv ->
                            SlackDirectMessageRow(
                                conversation = conv,
                                directory = uiState.directory,
                                activeAccount = activeAccount,
                                avatarLoader = avatarLoader,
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
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(accounts, key = { it.accountId }) { account ->
            val selected = account.accountId == activeAccountId
            Surface(
                shape = CircleShape,
                color = if (selected) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable { onSelectWorkspace(account.accountId) },
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = account.teamName,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (selected) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        item(key = "add-workspace-rail") {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onConnectAnother),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "Add workspace",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Add",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun SlackSidebarSectionHeader(
    title: String,
    unreadCount: Int,
    collapsed: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.3.sp),
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (collapsed && unreadCount > 0) {
            CountBadgePill(text = unreadCount.toString())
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
    val timeLabel = ChatTimeFormatter.formatListTimestamp(SlackTextFormatter.tsToEpochMs(conversation.latestTs))

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (conversation.isPrivateChannel) Icons.Rounded.Lock else Icons.Outlined.Tag,
                contentDescription = if (conversation.isPrivateChannel) "Private channel" else "Channel",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(17.dp),
            )
        }
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = cleanName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = if (isUnread) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (conversation.muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (conversation.muted) {
                    Icon(
                        imageVector = Icons.Outlined.NotificationsOff,
                        contentDescription = "Muted",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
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
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (conversation.mentions > 0) {
            Spacer(modifier = Modifier.width(6.dp))
            CountBadgePill(text = "@${conversation.mentions}")
        }
        if (isUnread) {
            Spacer(modifier = Modifier.width(6.dp))
            CountBadgePill(text = conversation.unread.toString(), muted = conversation.muted)
        }
    }
}

@Composable
private fun SlackDirectMessageRow(
    conversation: SlackConversation,
    directory: Map<String, SlackUser>,
    activeAccount: SlackAccount?,
    avatarLoader: SlackAvatarLoader<ImageBitmap>?,
    onClick: () -> Unit,
) {
    val isUnread = conversation.unread > 0
    val displayTitle = SlackTextFormatter.formatTitle(conversation, directory, activeAccount)
    val timeLabel = ChatTimeFormatter.formatListTimestamp(SlackTextFormatter.tsToEpochMs(conversation.latestTs))
    val peerAvatar = rememberSlackAvatar(
        avatarLoader = avatarLoader,
        rawUrl = SlackAvatarResolver.forConversation(conversation, directory),
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularAvatarImage(
            name = displayTitle,
            avatarBitmap = peerAvatar,
            size = 38.dp,
        )
        Spacer(modifier = Modifier.width(14.dp))
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = displayTitle,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = if (isUnread) FontWeight.SemiBold else FontWeight.Medium,
                color = if (conversation.muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (conversation.muted) {
                Icon(
                    imageVector = Icons.Outlined.NotificationsOff,
                    contentDescription = "Muted",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(13.dp),
                )
            }
        }
        if (timeLabel.isNotBlank() && !isUnread && conversation.mentions == 0) {
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = timeLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (conversation.mentions > 0) {
            Spacer(modifier = Modifier.width(6.dp))
            CountBadgePill(text = "@${conversation.mentions}")
        }
        if (isUnread) {
            Spacer(modifier = Modifier.width(6.dp))
            CountBadgePill(text = conversation.unread.toString(), muted = conversation.muted)
        }
    }
}

@Composable
private fun SlackAvatarBadge(
    monogram: String,
    size: Dp,
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = monogram,
            style = MaterialTheme.typography.labelMedium,
            fontSize = if (size <= 28.dp) 10.sp else 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SlackConversationScreen(
    mounts: SlackMounts,
    onMemberProfile: (SlackUser) -> Unit,
    conversation: SlackConversation,
    uiState: SlackUiState,
    avatarLoader: SlackAvatarLoader<ImageBitmap>?,
    onBack: () -> Unit,
    onOpenThread: (String) -> Unit,
    onComposerChange: (String) -> Unit,
    onSendMessage: () -> Unit,
    onRequestAiDraft: () -> Unit,
    onPickFile: () -> Unit,
    onClearPendingUpload: () -> Unit,
    onMessageActionTargetChange: (SlackMessage?) -> Unit,
    onBeginEditMessage: (SlackMessage) -> Unit,
    onCancelEditMessage: () -> Unit,
    onRequestDeleteMessage: (SlackMessage) -> Unit,
    onToggleMute: () -> Unit,
    onToggleReaction: (ts: String, name: String, currentlyMine: Boolean) -> Unit,
    onDismissBanner: () -> Unit,
) {
    val context = LocalContext.current
    val isThread = uiState.activeThreadTs != null
    val panel = SlackPanel.Conversation(uiState.panelVisit)
    val backLabel = if (isThread) SLACK_BACK_CHANNEL_LABEL else SLACK_BACK_LABEL
    val conversationTitle = SlackTextFormatter.formatTitle(conversation, uiState.directory, uiState.activeAccount)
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
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
                    .statusBarsPadding(),
            ) {
                TopAppBar(
                    windowInsets = WindowInsets(0, 0, 0, 0),
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                    navigationIcon = {
                        IconButton(onClick = onBack, modifier = Modifier.screenPlacement(mounts.controls, panel, backLabel)) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = backLabel,
                                tint = MaterialTheme.colorScheme.onBackground,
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
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Forum,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            } else if (conversation.isChannel) {
                                Box(
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = if (conversation.isPrivateChannel) Icons.Rounded.Lock else Icons.Outlined.Tag,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            } else {
                                val dmHeaderAvatar = rememberSlackAvatar(
                                    avatarLoader = avatarLoader,
                                    rawUrl = SlackAvatarResolver.forConversation(conversation, uiState.directory),
                                )
                                CircularAvatarImage(
                                    name = conversationTitle,
                                    avatarBitmap = dmHeaderAvatar,
                                    size = 32.dp,
                                )
                            }
                            Column {
                                Text(
                                    text = if (isThread) "Thread" else conversationTitle,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val subtitle = if (isThread) {
                                    "$conversationTitle \u00B7 ${threadPresentation.replyCount} ${if (threadPresentation.replyCount == 1) "reply" else "replies"}"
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
                                    imageVector = if (conversation.muted) {
                                        Icons.Outlined.NotificationsOff
                                    } else {
                                        Icons.Outlined.NotificationsActive
                                    },
                                    contentDescription = if (conversation.muted) "Unmute channel" else "Mute channel",
                                    tint = if (conversation.muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onBackground,
                                )
                            }
                        }
                    },
                )
                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
            }
        },
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background),
            ) {
                uiState.editingMessage?.let { editing ->
                    SlackComposerContextBanner(
                        title = "Editing message",
                        detail = SlackTextFormatter.formatMessageText(editing.text, uiState.directory, uiState.unknownMembers),
                        busy = uiState.sendingMessage,
                        onClear = onCancelEditMessage,
                    )
                } ?: uiState.pendingUpload?.let { upload ->
                    val sizeLabel = SlackUploadPolicy.formatSize(upload.sizeBytes)
                    val detail = listOfNotNull(
                        sizeLabel.takeIf { it.isNotBlank() },
                        upload.mimeType,
                        if (uiState.uploadingFile) "Uploading..." else null,
                    ).joinToString(" | ")
                    SlackComposerContextBanner(
                        title = upload.fileName,
                        detail = detail,
                        busy = uiState.uploadingFile,
                        onClear = onClearPendingUpload,
                    )
                }
                if (uiState.editingMessage == null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .clickable(
                                    enabled = !uiState.uploadingFile && !uiState.sendingMessage,
                                    onClick = onPickFile,
                                ),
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
                                    text = "Attach file",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                        Spacer(modifier = Modifier.weight(1f))
                        Text(
                            text = if (uiState.uploadingFile) {
                                "Uploading..."
                            } else if (uiState.pendingUpload != null) {
                                "Ready to upload"
                            } else {
                                "Max 4 MB"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                val edit = if (uiState.editingMessage != null) {
                    remember(uiState.composerText, uiState.directory, uiState.unknownMembers) {
                        SlackMentionEdit(uiState.composerText, uiState.directory, uiState.unknownMembers)
                    }
                } else null
                ChatComposerBar(
                    value = edit?.text ?: uiState.composerText,
                    fieldModifier = Modifier.screenPlacement(mounts.controls, panel, SLACK_MESSAGE_FIELD_LABEL),
                    placeholder = when {
                        uiState.editingMessage != null -> "Edit message"
                        uiState.pendingUpload != null -> "Add a comment (optional)"
                        isThread -> "Reply in thread"
                        else -> "Message $conversationTitle"
                    },
                    onValueChange = { onComposerChange(edit?.edited(it) ?: it) },
                    onSend = onSendMessage,
                    onRequestAiDraft = if (uiState.editingMessage == null) onRequestAiDraft else null,
                    isDraftLoading = uiState.draftingReply,
                    isSending = uiState.sendingMessage || uiState.uploadingFile,
                    sendEnabled = uiState.canSendMessage,
                )
            }
        },
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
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
                        CircularProgressIndicator(color = AlphaBrandBlue)
                    }
                }
            }

            if (isThread && threadPresentation.parent != null) {
                item(key = "thread-parent-${threadPresentation.parent.ts}") {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        SlackMessageRow(
                            message = threadPresentation.parent,
                            directory = uiState.directory,
                            unknown = uiState.unknownMembers,
                            onMemberProfile = onMemberProfile,
                            avatarLoader = avatarLoader,
                            groupedWithPrev = false,
                            isThread = true,
                            onOpenThread = null,
                            onLongPress = { onMessageActionTargetChange(threadPresentation.parent) },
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
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        HorizontalDivider(
                            modifier = Modifier.weight(1f),
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant,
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
                    unknown = uiState.unknownMembers,
                    onMemberProfile = onMemberProfile,
                    avatarLoader = avatarLoader,
                    groupedWithPrev = groupedPrev,
                    isThread = isThread,
                    onOpenThread = if (!isThread) ({ onOpenThread(msg.ts) }) else null,
                    threadModifier = if (!isThread && msg.replyCount > 0) {
                        Modifier.screenPlacement(mounts.controls, panel, msg.threadAnchor) { listState.showsGroup(msg.ts) }
                    } else Modifier,
                    onLongPress = { onMessageActionTargetChange(msg) },
                    onToggleReaction = onToggleReaction,
                )
            }
        }
    }

    uiState.messageActionTarget?.let { target ->
        val formatted = SlackTextFormatter.formatMessageText(target.text, uiState.directory, uiState.unknownMembers)
        val quickReactions = listOf("+1", "heart", "tada", "eyes", "fire", "rocket")
        ModalBottomSheet(
            onDismissRequest = { onMessageActionTargetChange(null) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    quickReactions.forEach { reactionName ->
                        val mine = target.reactions.any { it.name == reactionName && it.mine }
                        Surface(
                            shape = CircleShape,
                            color = if (mine) AlphaBrandBlue else MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable {
                                    onMessageActionTargetChange(null)
                                    onToggleReaction(target.ts, reactionName, mine)
                                },
                        ) {
                            Text(
                                text = SlackTextFormatter.reactionDisplay(reactionName),
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                if (!isThread) {
                    ListItem(
                        leadingContent = { Icon(Icons.AutoMirrored.Outlined.Reply, contentDescription = null) },
                        headlineContent = { Text("Reply in thread") },
                        modifier = Modifier.clickable {
                            onMessageActionTargetChange(null)
                            onOpenThread(target.ts)
                        },
                    )
                }
                if (formatted.isNotBlank()) {
                    ListItem(
                        leadingContent = { Icon(Icons.Outlined.ContentCopy, contentDescription = null) },
                        headlineContent = { Text("Copy text") },
                        modifier = Modifier.clickable {
                            ChatClipboardHelper.copyText(context, "Slack message", formatted)
                            onMessageActionTargetChange(null)
                        },
                    )
                }
                if (target.own) {
                    ListItem(
                        leadingContent = { Icon(Icons.Outlined.Edit, contentDescription = null) },
                        headlineContent = { Text("Edit message") },
                        modifier = Modifier.clickable {
                            onMessageActionTargetChange(null)
                            onBeginEditMessage(target)
                        },
                    )
                    ListItem(
                        leadingContent = {
                            Icon(
                                Icons.Outlined.Delete,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                            )
                        },
                        headlineContent = {
                            Text("Delete message", color = MaterialTheme.colorScheme.error)
                        },
                        modifier = Modifier.clickable {
                            onMessageActionTargetChange(null)
                            onRequestDeleteMessage(target)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun SlackComposerContextBanner(
    title: String,
    detail: String,
    busy: Boolean,
    onClear: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(30.dp)
                    .background(AlphaBrandBlue, RoundedCornerShape(2.dp)),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (detail.isNotBlank()) {
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .padding(end = 8.dp)
                        .size(18.dp),
                    strokeWidth = 2.dp,
                    color = AlphaBrandBlue,
                )
            } else {
                IconButton(onClick = onClear, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = "Cancel",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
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
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
        )
    }
}

@Composable
private fun SlackMessageText(
    raw: String,
    directory: Map<String, SlackUser>,
    unknown: Set<String>,
    avatarLoader: SlackAvatarLoader<ImageBitmap>?,
    onMemberProfile: (SlackUser) -> Unit,
    sender: String? = null,
    modifier: Modifier = Modifier,
) {
    val link = TextLinkStyles(style = SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline))
    val avatars = mutableMapOf<String, InlineTextContent>()
    val text = buildAnnotatedString {
        if (sender != null) append("$sender: ")
        var pos = 0
        for (token in SlackTextFormatter.memberTokens(raw)) {
            append(SlackTextFormatter.formatMessageText(raw.substring(pos, token.range.first), directory, unknown))
            val id = token.groupValues[1]
            val name = SlackTextFormatter.mentionName(id, token.groupValues[2], directory, unknown)
            val member = SlackTextFormatter.namedMember(id, directory)
            if (member == null) {
                append(name)
            } else {
                val key = "member-${token.range.first}"
                avatars[key] = InlineTextContent(Placeholder(1.2.em, 1.2.em, PlaceholderVerticalAlign.Center)) {
                    val avatar = rememberSlackAvatar(avatarLoader, SlackAvatarResolver.forUser(member))
                    CircularAvatarImage(name = member.displayName, avatarBitmap = avatar, size = 18.dp)
                }
                pushLink(LinkAnnotation.Clickable(tag = key, styles = link, linkInteractionListener = { onMemberProfile(member) }))
                appendInlineContent(key, " ")
                append(name)
                pop()
            }
            pos = token.range.last + 1
        }
        append(SlackTextFormatter.formatMessageText(raw.substring(pos), directory, unknown))
    }
    Text(
        text = text,
        modifier = modifier,
        inlineContent = avatars,
        style = if (sender == null) MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp) else MaterialTheme.typography.bodyMedium,
        color = if (sender == null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = if (sender == null) Int.MAX_VALUE else 1,
        overflow = if (sender == null) TextOverflow.Clip else TextOverflow.Ellipsis,
    )
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun SlackMessageRow(
    message: SlackMessage,
    directory: Map<String, SlackUser>,
    unknown: Set<String>,
    onMemberProfile: (SlackUser) -> Unit,
    avatarLoader: SlackAvatarLoader<ImageBitmap>?,
    groupedWithPrev: Boolean,
    isThread: Boolean,
    onOpenThread: (() -> Unit)?,
    threadModifier: Modifier = Modifier,
    onLongPress: () -> Unit,
    onToggleReaction: (ts: String, name: String, currentlyMine: Boolean) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val senderName = SlackTextFormatter.senderName(message.user, message.userName, directory)
    val senderAvatar = if (!groupedWithPrev) {
        rememberSlackAvatar(
            avatarLoader = avatarLoader,
            rawUrl = SlackAvatarResolver.forMessage(message, directory),
        )
    } else {
        null
    }
    val timeLabel = ChatTimeFormatter.formatBubbleTime(message.epochMs)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics {
                onClick(label = "Show message actions") {
                    onLongPress()
                    true
                }
            }
            .combinedClickable(
                onClick = {},
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongPress()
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
        } else if (senderAvatar != null) {
            CircularAvatarImage(
                name = senderName,
                avatarBitmap = senderAvatar,
                size = 36.dp,
            )
        } else {
            SlackAvatarBadge(
                monogram = SlackTextFormatter.workspaceMonogram(senderName),
                size = 36.dp,
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (!groupedWithPrev) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FlowRow(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = senderName,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (timeLabel.isNotBlank()) {
                            Text(
                                text = timeLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (message.edited) {
                            Text(
                                text = "(edited)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (!isThread && onOpenThread != null) {
                        IconButton(onClick = onOpenThread, modifier = Modifier.size(48.dp)) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.Reply,
                                contentDescription = "Reply in thread",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }

            if (message.text.isNotBlank()) {
                SlackMessageText(message.text, directory, unknown, avatarLoader, onMemberProfile)
            }

            if (message.files.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(top = 2.dp),
                ) {
                    message.files.forEach { file ->
                        val sizeText = SlackUploadPolicy.formatSize(file.size)
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.AttachFile,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    text = if (sizeText.isNotBlank()) "${file.displayName} ($sizeText)" else file.displayName,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            if (message.reactions.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(top = 2.dp),
                ) {
                    message.reactions.forEach { reaction ->
                        Surface(
                            shape = CircleShape,
                            color = if (reaction.mine) AlphaBrandBlue else MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable { onToggleReaction(message.ts, reaction.name, reaction.mine) },
                        ) {
                            Text(
                                text = "${SlackTextFormatter.reactionDisplay(reaction.name)} ${reaction.count}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = if (reaction.mine) Color.White else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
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
                Row(
                    modifier = threadModifier
                        .padding(top = 4.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onOpenThread)
                        .heightIn(min = 48.dp)
                        .padding(vertical = 4.dp, horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Forum,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(15.dp),
                    )
                    FlowRow(
                        modifier = Modifier.weight(1f, fill = false),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = if (message.replyCount == 1) "1 reply" else "${message.replyCount} replies",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        if (lastReplyTime.isNotBlank()) {
                            Text(
                                text = lastReplyTime,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = SLACK_OPEN_THREAD_LABEL,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

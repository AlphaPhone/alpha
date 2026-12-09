package ai.alphacompute.nativeapp.inbox

import ai.alphacompute.nativeapp.common.ui.ContactMonogramAvatar
import ai.alphacompute.nativeapp.common.ui.MaterialPillSearchBar
import ai.alphacompute.nativeui.theme.AlphaTheme
import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Reply
import androidx.compose.material.icons.automirrored.rounded.ReplyAll
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.HideImage
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MailOutline
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private val AlphaBrandBlue = Color(0xFF0000FF)
private val AlphaAccentLight = Color(0xFF8A93FF)

@Composable
internal fun InboxScreen(
    uiState: InboxUiState,
    remoteImageLoader: InboxRemoteImageLoader,
    onSearchChange: (String) -> Unit,
    onSearchSubmit: () -> Unit,
    onSelectAccount: (String) -> Unit,
    onSelectFolder: (MailFolder) -> Unit,
    onToggleUnreadOnly: () -> Unit,
    onSetLoadRemoteImages: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onOpenMessage: (String) -> Unit,
    onCloseMessage: () -> Unit,
    onToggleStar: (String) -> Unit,
    onArchive: (String) -> Unit,
    onTrash: (String) -> Unit,
    onMarkUnread: (String) -> Unit,
    onOpenCompose: () -> Unit,
    onOpenReply: (MailSummary, Boolean) -> Unit,
    onUpdateDraft: ((ComposeDraft) -> ComposeDraft) -> Unit,
    onSendDraft: () -> Unit,
    onCloseCompose: () -> Unit,
    onConnectGoogle: () -> Unit,
    onOpenSettings: () -> Unit,
    onAskAlphaAboutMessage: (MailSummary) -> Unit,
    onClearNotice: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(uiState.statusNotice) {
        val notice = uiState.statusNotice
        if (!notice.isNullOrBlank()) {
            snackbarHostState.showSnackbar(notice, duration = SnackbarDuration.Short)
            onClearNotice()
        }
    }

    when {
        uiState.composeDraft != null -> {
            InboxComposeView(
                draft = uiState.composeDraft,
                fromEmail = uiState.activeAccount?.email,
                isSending = uiState.isSending,
                snackbarHostState = snackbarHostState,
                onUpdateDraft = onUpdateDraft,
                onSend = onSendDraft,
                onClose = onCloseCompose,
            )
        }
        uiState.selectedMessageId != null -> {
            InboxMessageViewer(
                uiState = uiState,
                remoteImageLoader = remoteImageLoader,
                snackbarHostState = snackbarHostState,
                onBack = onCloseMessage,
                onReply = { summary -> onOpenReply(summary, false) },
                onReplyAll = { summary -> onOpenReply(summary, true) },
                onArchive = onArchive,
                onTrash = onTrash,
                onToggleStar = onToggleStar,
                onMarkUnread = onMarkUnread,
                onSetLoadRemoteImages = onSetLoadRemoteImages,
                onAskAlpha = onAskAlphaAboutMessage,
            )
        }
        else -> {
            InboxListView(
                uiState = uiState,
                snackbarHostState = snackbarHostState,
                onSearchChange = onSearchChange,
                onSearchSubmit = onSearchSubmit,
                onSelectAccount = onSelectAccount,
                onSelectFolder = onSelectFolder,
                onToggleUnreadOnly = onToggleUnreadOnly,
                onSetLoadRemoteImages = onSetLoadRemoteImages,
                onRefresh = onRefresh,
                onLoadMore = onLoadMore,
                onOpenMessage = onOpenMessage,
                onToggleStar = onToggleStar,
                onOpenCompose = onOpenCompose,
                onConnectGoogle = onConnectGoogle,
                onOpenSettings = onOpenSettings,
            )
        }
    }
}

@Composable
private fun InboxListView(
    uiState: InboxUiState,
    snackbarHostState: SnackbarHostState,
    onSearchChange: (String) -> Unit,
    onSearchSubmit: () -> Unit,
    onSelectAccount: (String) -> Unit,
    onSelectFolder: (MailFolder) -> Unit,
    onToggleUnreadOnly: () -> Unit,
    onSetLoadRemoteImages: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onOpenMessage: (String) -> Unit,
    onToggleStar: (String) -> Unit,
    onOpenCompose: () -> Unit,
    onConnectGoogle: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    var accountMenuOpen by remember { mutableStateOf(false) }
    var optionsMenuOpen by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            if (uiState.activeAccount != null) {
                ExtendedFloatingActionButton(
                    onClick = onOpenCompose,
                    containerColor = AlphaBrandBlue,
                    contentColor = Color.White,
                    shape = RoundedCornerShape(18.dp),
                    icon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
                    text = { Text("Compose") },
                    modifier = Modifier.navigationBarsPadding(),
                )
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .statusBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Inbox",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    val subtitle = when (uiState.connectionStatus) {
                        InboxConnectionStatus.CONNECTED -> uiState.activeAccount?.email ?: "Connected"
                        InboxConnectionStatus.OFFLINE_CACHE -> "${uiState.activeAccount?.email ?: "Mail"} (Offline cache)"
                        InboxConnectionStatus.REAUTH_REQUIRED -> "Google sign-in required"
                        InboxConnectionStatus.UNLINKED -> "No mail account connected"
                        InboxConnectionStatus.LOADING -> "Checking account..."
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (uiState.connectionStatus == InboxConnectionStatus.REAUTH_REQUIRED) {
                            AlphaTheme.colors.warn
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (uiState.accounts.size > 1) {
                    Box {
                        Surface(
                            onClick = { accountMenuOpen = true },
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Text(
                                text = "${uiState.accounts.size} accounts",
                                style = MaterialTheme.typography.labelMedium,
                                color = AlphaAccentLight,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                        DropdownMenu(
                            expanded = accountMenuOpen,
                            onDismissRequest = { accountMenuOpen = false },
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            uiState.accounts.forEach { acc ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = acc.email,
                                            fontWeight = if (acc.connectionId == uiState.activeAccountId) {
                                                FontWeight.SemiBold
                                            } else {
                                                FontWeight.Normal
                                            },
                                        )
                                    },
                                    onClick = {
                                        accountMenuOpen = false
                                        onSelectAccount(acc.connectionId)
                                    },
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                }

                IconButton(onClick = onRefresh, enabled = !uiState.isLoadingList) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Refresh mail",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Box {
                    IconButton(onClick = { optionsMenuOpen = true }) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = "Inbox privacy options",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    DropdownMenu(
                        expanded = optionsMenuOpen,
                        onDismissRequest = { optionsMenuOpen = false },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        DropdownMenuItem(
                            text = {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = "Load remote images",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = if (uiState.loadRemoteImages) {
                                            "HTTPS images in messages"
                                        } else {
                                            "Blocked by default for privacy"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            },
                            trailingIcon = {
                                Switch(
                                    checked = uiState.loadRemoteImages,
                                    onCheckedChange = { checked -> onSetLoadRemoteImages(checked) },
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = Color.White,
                                        checkedTrackColor = AlphaBrandBlue,
                                    ),
                                )
                            },
                            onClick = { onSetLoadRemoteImages(!uiState.loadRemoteImages) },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "Alpha Settings",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            },
                            onClick = {
                                optionsMenuOpen = false
                                onOpenSettings()
                            },
                        )
                    }
                }
            }

            if (uiState.isLoadingList) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    color = AlphaAccentLight,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerLow,
                )
            }

            if (uiState.connectionStatus == InboxConnectionStatus.UNLINKED && uiState.messages.isEmpty()) {
                ConnectAccountPromptCard(
                    reauth = false,
                    onConnect = onConnectGoogle,
                    onOpenSettings = onOpenSettings,
                    onRetry = onRefresh,
                )
                return@Column
            }

            if (uiState.connectionStatus == InboxConnectionStatus.REAUTH_REQUIRED && uiState.messages.isEmpty()) {
                ConnectAccountPromptCard(
                    reauth = true,
                    onConnect = onConnectGoogle,
                    onOpenSettings = onOpenSettings,
                    onRetry = onRefresh,
                )
                return@Column
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                MaterialPillSearchBar(
                    query = uiState.searchQuery,
                    onQueryChange = onSearchChange,
                    placeholder = INBOX_SEARCH_LABEL,
                    trailingContent = {
                        if (uiState.searchQuery.isNotBlank()) {
                            TextButton(onClick = onSearchSubmit) {
                                Text("Go", color = AlphaAccentLight)
                            }
                        }
                    },
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    onClick = onToggleUnreadOnly,
                    shape = CircleShape,
                    color = if (uiState.unreadOnly) AlphaBrandBlue else MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(
                        1.dp,
                        if (uiState.unreadOnly) AlphaBrandBlue else AlphaAccentLight.copy(alpha = 0.55f),
                    ),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(if (uiState.unreadOnly) Color.White else AlphaAccentLight),
                        )
                        Text(
                            text = if (uiState.unreadCount > 0) "Unread (${uiState.unreadCount})" else "Unread",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (uiState.unreadOnly) Color.White else AlphaAccentLight,
                        )
                    }
                }

                MailFolder.entries.forEach { folder ->
                    val selected = uiState.folder == folder
                    Surface(
                        onClick = { onSelectFolder(folder) },
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) AlphaBrandBlue else MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(
                            1.dp,
                            if (selected) AlphaBrandBlue else MaterialTheme.colorScheme.outlineVariant,
                        ),
                    ) {
                        Text(
                            text = folder.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (selected) Color.White else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        )
                    }
                }
            }

            if (uiState.connectionStatus == InboxConnectionStatus.OFFLINE_CACHE) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, AlphaTheme.colors.warn.copy(alpha = 0.5f)),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Showing saved offline mail. Pull or tap refresh when back online.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AlphaTheme.colors.warn,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            val visible = uiState.visibleMessages
            if (visible.isEmpty() && !uiState.isLoadingList) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = if (uiState.searchQuery.isNotBlank()) "No messages match search" else "No mail in ${uiState.folder.label}",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = if (uiState.unreadOnly) "Clear the Unread filter to see all messages." else "Pull refresh to check for new mail.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(visible, key = { it.id }) { item ->
                        MailThreadRow(
                            message = item,
                            onClick = { onOpenMessage(item.id) },
                            onToggleStar = { onToggleStar(item.id) },
                        )
                    }
                    if (!uiState.nextPageToken.isNullOrBlank()) {
                        item(key = "load-more") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                OutlinedButton(onClick = onLoadMore, enabled = !uiState.isLoadingList) {
                                    Text("Load older messages")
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
private fun ConnectAccountPromptCard(
    reauth: Boolean,
    onConnect: () -> Unit,
    onOpenSettings: () -> Unit,
    onRetry: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(AlphaBrandBlue.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MailOutline,
                        contentDescription = null,
                        tint = AlphaAccentLight,
                        modifier = Modifier.size(28.dp),
                    )
                }
                Text(
                    text = if (reauth) "Reconnect Google Mail" else "Connect your mail account",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = if (reauth) {
                        "Your Google mail access needs renewed consent through Alpha Cloud."
                    } else {
                        "Link your Google account via Alpha Cloud to read threads, search, archive, and send messages natively."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Button(
                    onClick = onConnect,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AlphaBrandBlue,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (reauth) "Reconnect Google Account" else "Connect Google Account")
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Alpha Settings")
                    }
                    OutlinedButton(
                        onClick = onRetry,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Retry")
                    }
                }
            }
        }
    }
}

@Composable
private fun MailThreadRow(
    message: MailSummary,
    onClick: () -> Unit,
    onToggleStar: () -> Unit,
) {
    val senderName = remember(message.from) { MailTextUtils.senderDisplayName(message.from) }
    val timeLabel = remember(message.receivedAt) { MailTextUtils.formatListTimestamp(message.receivedAt) }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            width = 1.dp,
            color = if (message.isUnread) {
                AlphaAccentLight.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.outlineVariant
            },
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Box(contentAlignment = Alignment.TopEnd) {
                ContactMonogramAvatar(name = senderName, size = 42.dp)
                if (message.isUnread) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(AlphaBrandBlue),
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = senderName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = if (message.isUnread) FontWeight.Bold else FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    if (message.hasAttachments) {
                        Icon(
                            imageVector = Icons.Outlined.AttachFile,
                            contentDescription = "Has attachments",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    Text(
                        text = timeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (message.isUnread) AlphaAccentLight else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Spacer(modifier = Modifier.height(2.dp))

                Text(
                    text = message.subject,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (message.isUnread) FontWeight.SemiBold else FontWeight.Normal,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                if (message.snippet.isNotBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = message.snippet,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            IconButton(
                onClick = onToggleStar,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = if (message.isStarred) Icons.Rounded.Star else Icons.Outlined.StarBorder,
                    contentDescription = if (message.isStarred) "Unstar" else "Star",
                    tint = if (message.isStarred) AlphaTheme.colors.warn else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InboxMessageViewer(
    uiState: InboxUiState,
    remoteImageLoader: InboxRemoteImageLoader,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onReply: (MailSummary) -> Unit,
    onReplyAll: (MailSummary) -> Unit,
    onArchive: (String) -> Unit,
    onTrash: (String) -> Unit,
    onToggleStar: (String) -> Unit,
    onMarkUnread: (String) -> Unit,
    onSetLoadRemoteImages: (Boolean) -> Unit,
    onAskAlpha: (MailSummary) -> Unit,
) {
    val activeSummary = uiState.threadMessages.lastOrNull()?.summary
        ?: uiState.messages.firstOrNull { it.id == uiState.selectedMessageId }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                ),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    Text(
                        text = activeSummary?.subject ?: "Message",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium,
                    )
                },
                actions = {
                    if (activeSummary != null) {
                        IconButton(onClick = { onArchive(activeSummary.id) }, enabled = !uiState.isOperating) {
                            Icon(Icons.Outlined.Archive, contentDescription = "Archive")
                        }
                        IconButton(onClick = { onToggleStar(activeSummary.id) }) {
                            Icon(
                                imageVector = if (activeSummary.isStarred) Icons.Rounded.Star else Icons.Outlined.StarBorder,
                                contentDescription = if (activeSummary.isStarred) "Unstar" else "Star",
                                tint = if (activeSummary.isStarred) AlphaTheme.colors.warn else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        IconButton(onClick = { onMarkUnread(activeSummary.id) }) {
                            Icon(Icons.Outlined.MarkEmailUnread, contentDescription = "Mark unread")
                        }
                        IconButton(onClick = { onTrash(activeSummary.id) }, enabled = !uiState.isOperating) {
                            Icon(Icons.Outlined.Delete, contentDescription = "Trash")
                        }
                    }
                },
                modifier = Modifier.statusBarsPadding(),
            )
        },
        bottomBar = {
            if (activeSummary != null) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            onClick = { onReply(activeSummary) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AlphaBrandBlue,
                                contentColor = Color.White,
                            ),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.Reply, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Reply")
                        }
                        OutlinedButton(
                            onClick = { onReplyAll(activeSummary) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.ReplyAll, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Reply all")
                        }
                        OutlinedButton(onClick = { onAskAlpha(activeSummary) }) {
                            Text("Ask Alpha", color = AlphaAccentLight)
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (uiState.isLoadingThread) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    color = AlphaAccentLight,
                )
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (activeSummary != null) {
                    item(key = "subject-header") {
                        Text(
                            text = activeSummary.subject,
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                }
                items(uiState.threadMessages, key = { it.summary.id }) { msg ->
                    MessageBodyCard(
                        msg = msg,
                        loadRemoteImages = uiState.loadRemoteImages,
                        remoteImageLoader = remoteImageLoader,
                        onSetLoadRemoteImages = onSetLoadRemoteImages,
                    )
                }
            }
        }
    }
}

@Composable
private fun MessageBodyCard(
    msg: MailFullMessage,
    loadRemoteImages: Boolean,
    remoteImageLoader: InboxRemoteImageLoader,
    onSetLoadRemoteImages: (Boolean) -> Unit,
) {
    val senderName = remember(msg.summary.from) { MailTextUtils.senderDisplayName(msg.summary.from) }
    val dateLabel = remember(msg.summary.receivedAt) { MailTextUtils.formatFullTimestamp(msg.summary.receivedAt) }
    val remoteImages = remember(msg.bodyHtml) { MailRemoteImageParser.extractRemoteImages(msg.bodyHtml) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ContactMonogramAvatar(name = senderName, size = 38.dp)
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = senderName,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = msg.summary.from,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = dateLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (msg.summary.to.isNotEmpty()) {
                Text(
                    text = "To: ${msg.summary.to.joinToString(", ")}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (msg.summary.cc.isNotEmpty()) {
                Text(
                    text = "Cc: ${msg.summary.cc.joinToString(", ")}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Text(
                text = msg.bodyText.ifBlank { msg.summary.snippet.ifBlank { "(Empty message)" } },
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )

            if (remoteImages.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                RemoteImagesSection(
                    images = remoteImages,
                    loadRemoteImages = loadRemoteImages,
                    remoteImageLoader = remoteImageLoader,
                    onSetLoadRemoteImages = onSetLoadRemoteImages,
                )
            }

            if (msg.attachments.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    msg.attachments.forEach { att ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.AttachFile,
                                    contentDescription = null,
                                    tint = AlphaAccentLight,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = att.name,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = MailTextUtils.formatSize(att.sizeBytes),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RemoteImagesSection(
    images: List<MailRemoteImage>,
    loadRemoteImages: Boolean,
    remoteImageLoader: InboxRemoteImageLoader,
    onSetLoadRemoteImages: (Boolean) -> Unit,
) {
    if (!loadRemoteImages) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.HideImage,
                        contentDescription = null,
                        tint = AlphaAccentLight,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "${images.size} remote ${if (images.size == 1) "image" else "images"} hidden",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Text(
                    text = "External images are blocked by default to protect your privacy.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(onClick = { onSetLoadRemoteImages(true) }) {
                    Text("Load remote images", color = AlphaAccentLight)
                }
            }
        }
        return
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.Image,
                contentDescription = null,
                tint = AlphaAccentLight,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "Remote images (${images.size})",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { onSetLoadRemoteImages(false) }) {
                Text("Hide images", color = AlphaAccentLight)
            }
        }
        images.forEach { img ->
            RemoteMessageImageItem(
                image = img,
                remoteImageLoader = remoteImageLoader,
            )
        }
    }
}

@Composable
private fun RemoteMessageImageItem(
    image: MailRemoteImage,
    remoteImageLoader: InboxRemoteImageLoader,
) {
    var bitmap by remember(image.url) { mutableStateOf<Bitmap?>(null) }
    var loading by remember(image.url) { mutableStateOf(true) }

    LaunchedEffect(image.url) {
        loading = true
        bitmap = remoteImageLoader.loadBitmap(image.url)
        loading = false
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            when {
                bitmap != null -> {
                    Image(
                        bitmap = bitmap!!.asImageBitmap(),
                        contentDescription = image.altText.ifBlank { "Remote email image" },
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .clip(RoundedCornerShape(8.dp)),
                    )
                }
                loading -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(104.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            color = AlphaAccentLight,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
                else -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.HideImage,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = image.altText.ifBlank { "Image unavailable" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (bitmap != null && image.altText.isNotBlank()) {
                Text(
                    text = image.altText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InboxComposeView(
    draft: ComposeDraft,
    fromEmail: String?,
    isSending: Boolean,
    snackbarHostState: SnackbarHostState,
    onUpdateDraft: ((ComposeDraft) -> ComposeDraft) -> Unit,
    onSend: () -> Unit,
    onClose: () -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                ),
                navigationIcon = {
                    IconButton(onClick = onClose, enabled = !isSending) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close compose")
                    }
                },
                title = { Text(draft.mode.title) },
                actions = {
                    Button(
                        onClick = onSend,
                        enabled = !isSending && draft.toText.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AlphaBrandBlue,
                            contentColor = Color.White,
                        ),
                        modifier = Modifier.padding(end = 12.dp),
                    ) {
                        if (isSending) {
                            CircularProgressIndicator(
                                color = Color.White,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp),
                            )
                        } else {
                            Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Send")
                        }
                    }
                },
                modifier = Modifier.statusBarsPadding(),
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!fromEmail.isNullOrBlank()) {
                Text(
                    text = "From: $fromEmail",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedTextField(
                value = draft.toText,
                onValueChange = { value -> onUpdateDraft { it.copy(toText = value) } },
                label = { Text("To") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = draft.ccText,
                onValueChange = { value -> onUpdateDraft { it.copy(ccText = value) } },
                label = { Text("Cc (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = draft.subject,
                onValueChange = { value -> onUpdateDraft { it.copy(subject = value) } },
                label = { Text("Subject") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = draft.bodyText,
                onValueChange = { value -> onUpdateDraft { it.copy(bodyText = value) } },
                label = { Text("Message") },
                minLines = 8,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

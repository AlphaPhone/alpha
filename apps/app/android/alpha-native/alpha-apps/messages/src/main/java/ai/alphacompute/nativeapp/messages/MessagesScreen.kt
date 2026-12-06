package ai.alphacompute.nativeapp.messages

import ai.alphacompute.nativeapp.common.ui.ContactMonogramAvatar
import ai.alphacompute.nativeapp.common.ui.MaterialPillSearchBar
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
fun MessagesScreen(
    uiState: MessagesUiState,
    onSearchChange: (String) -> Unit,
    onOpenThread: (String) -> Unit,
    onCloseThread: () -> Unit,
    onComposerChange: (String) -> Unit,
    onSendMessage: () -> Unit,
    onSendAttachmentCaption: (String) -> Unit,
    onDismissDigest: () -> Unit,
    onNewChatDialogChange: (Boolean) -> Unit,
    onNewChatDraftChange: (NewChatField, String) -> Unit,
    onAttachSheetChange: (Boolean) -> Unit,
    onStartChat: (name: String, phone: String, initialMessage: String) -> Unit,
    onRequestPermissions: () -> Unit = {},
) {
    val activeThread = uiState.activeThread
    if (activeThread == null) {
        ConversationListScreen(
            uiState = uiState,
            onSearchChange = onSearchChange,
            onOpenThread = onOpenThread,
            onDismissDigest = onDismissDigest,
            onNewChatClick = { onNewChatDialogChange(true) },
            onRequestPermissions = onRequestPermissions,
        )
    } else {
        ConversationThreadScreen(
            thread = activeThread,
            composerText = uiState.composerText,
            showAttachSheet = uiState.showAttachSheet,
            onBack = onCloseThread,
            onComposerChange = onComposerChange,
            onSendMessage = onSendMessage,
            onAttachSheetChange = onAttachSheetChange,
            onSendAttachmentCaption = onSendAttachmentCaption,
        )
    }

    uiState.newChatDraft?.let { draft ->
        NewChatDialog(
            draft = draft,
            onDraftChange = onNewChatDraftChange,
            onDismiss = { onNewChatDialogChange(false) },
            onCreate = onStartChat,
        )
    }
}

@Composable
private fun ConversationListScreen(
    uiState: MessagesUiState,
    onSearchChange: (String) -> Unit,
    onOpenThread: (String) -> Unit,
    onDismissDigest: () -> Unit,
    onNewChatClick: () -> Unit,
    onRequestPermissions: () -> Unit,
) {
    val visibleThreads = remember(uiState.threads, uiState.searchQuery) {
        MessagesOrganizer.filterThreads(uiState.threads, uiState.searchQuery)
    }
    val digestSubtitle = remember(uiState.threads, uiState.digestDismissed) {
        if (uiState.digestDismissed) null else MessagesOrganizer.buildGroupedNotificationSummary(uiState.threads)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                MaterialPillSearchBar(
                    query = uiState.searchQuery,
                    onQueryChange = onSearchChange,
                    placeholder = MESSAGES_SEARCH_LABEL,
                )
            }
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onNewChatClick,
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.navigationBarsPadding(),
                icon = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.Chat,
                        contentDescription = null,
                    )
                },
                text = { Text(MESSAGES_START_CHAT_LABEL) },
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(bottom = 96.dp),
        ) {
            if (!uiState.permissions.readSms && uiState.searchQuery.isBlank()) {
                item(key = "sms-perm-row") {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Allow SMS access to show device conversations",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = onRequestPermissions) {
                                Text("Allow")
                            }
                        }
                    }
                }
            }

            if (digestSubtitle != null && uiState.searchQuery.isBlank()) {
                item(key = "notification-digest") {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Notifications,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = digestSubtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = onDismissDigest,
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = "Dismiss summary",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }

            if (visibleThreads.isEmpty()) {
                item(key = "messages-empty") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (uiState.searchQuery.isBlank()) "No conversations yet" else "No matching messages",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            itemsIndexed(visibleThreads, key = { _, thread -> thread.id }) { _, thread ->
                ConversationRow(
                    thread = thread,
                    onClick = { onOpenThread(thread.id) },
                )
            }
        }
    }
}

@Composable
private fun ConversationRow(
    thread: MessageThread,
    onClick: () -> Unit,
) {
    val isUnread = thread.unreadCount > 0
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ContactMonogramAvatar(name = thread.senderName, size = 48.dp)
        Spacer(modifier = Modifier.width(14.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = thread.senderName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = if (isUnread) FontWeight.SemiBold else FontWeight.Normal,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = thread.timeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (isUnread) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (isUnread) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val previewText = buildString {
                    val last = thread.messages.lastOrNull()
                    if (last?.fromMe == true) append("You: ")
                    append(thread.latestBody.ifBlank { "No messages yet" })
                }
                Text(
                    text = previewText,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (isUnread) FontWeight.Medium else FontWeight.Normal,
                    color = if (isUnread) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )

                if (thread.isPinned && !isUnread) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Icon(
                        imageVector = Icons.Outlined.PushPin,
                        contentDescription = "Pinned",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(15.dp),
                    )
                }

                if (isUnread) {
                    Spacer(modifier = Modifier.width(10.dp))
                    Box(
                        modifier = Modifier
                            .height(22.dp)
                            .widthIn(min = 22.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary)
                            .padding(horizontal = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = thread.unreadCount.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConversationThreadScreen(
    thread: MessageThread,
    composerText: String,
    showAttachSheet: Boolean,
    onBack: () -> Unit,
    onComposerChange: (String) -> Unit,
    onSendMessage: () -> Unit,
    onAttachSheetChange: (Boolean) -> Unit,
    onSendAttachmentCaption: (String) -> Unit,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(thread.messages.size) {
        if (thread.messages.isNotEmpty()) {
            listState.animateScrollToItem(thread.messages.lastIndex)
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = MESSAGES_BACK_LABEL,
                        )
                    }
                },
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ContactMonogramAvatar(name = thread.senderName, size = 36.dp)
                        Column {
                            Text(
                                text = thread.senderName,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (thread.transport == MessageTransportKind.RCS) {
                                    "RCS · End-to-end encrypted"
                                } else {
                                    "SMS · ${thread.phoneNumber}"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                },
            )
        },
        bottomBar = {
            // Pure native Material 3 SMS/RCS composer - ZERO cheesy AI reply chips!
            MessageComposerBar(
                value = composerText,
                transport = thread.transport,
                onValueChange = onComposerChange,
                onAttachClick = { onAttachSheetChange(true) },
                onSend = onSendMessage,
            )
        },
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        ) {
            itemsIndexed(thread.messages, key = { _, msg -> msg.id }) { index, msg ->
                val prev = thread.messages.getOrNull(index - 1)
                val next = thread.messages.getOrNull(index + 1)
                val showDateHeader = prev == null || prev.dateGroup != msg.dateGroup
                val groupedWithPrev = prev != null && prev.fromMe == msg.fromMe && !showDateHeader
                val groupedWithNext = next != null && next.fromMe == msg.fromMe && next.dateGroup == msg.dateGroup

                if (showDateHeader) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = msg.dateGroup,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.height(if (groupedWithPrev) 3.dp else 12.dp))
                }

                MessageBubbleItem(
                    message = msg,
                    groupedWithPrev = groupedWithPrev,
                    groupedWithNext = groupedWithNext,
                    showDeliveryMeta = !groupedWithNext,
                )
            }
        }
    }

    if (showAttachSheet) {
        ModalBottomSheet(
            onDismissRequest = { onAttachSheetChange(false) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
            ) {
                ListItem(
                    leadingContent = { Icon(Icons.Outlined.Image, contentDescription = null) },
                    headlineContent = { Text("Photo") },
                    modifier = Modifier.clickable { onSendAttachmentCaption("Shared a photo") },
                )
                ListItem(
                    leadingContent = { Icon(Icons.Outlined.LocationOn, contentDescription = null) },
                    headlineContent = { Text("Current location") },
                    modifier = Modifier.clickable { onSendAttachmentCaption("Shared location · San Francisco, CA") },
                )
                ListItem(
                    leadingContent = { Icon(Icons.Outlined.Person, contentDescription = null) },
                    headlineContent = { Text("Contact card") },
                    modifier = Modifier.clickable { onSendAttachmentCaption("Shared contact card") },
                )
            }
        }
    }
}

@Composable
private fun MessageBubbleItem(
    message: MessageBubble,
    groupedWithPrev: Boolean,
    groupedWithNext: Boolean,
    showDeliveryMeta: Boolean,
) {
    val shape = if (message.fromMe) {
        RoundedCornerShape(
            topStart = 20.dp,
            topEnd = if (groupedWithPrev) 6.dp else 20.dp,
            bottomStart = 20.dp,
            bottomEnd = if (groupedWithNext) 6.dp else 20.dp,
        )
    } else {
        RoundedCornerShape(
            topStart = if (groupedWithPrev) 6.dp else 20.dp,
            topEnd = 20.dp,
            bottomStart = if (groupedWithNext) 6.dp else 20.dp,
            bottomEnd = 20.dp,
        )
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (message.fromMe) Alignment.End else Alignment.Start,
    ) {
        Surface(
            shape = shape,
            color = if (message.fromMe) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            },
            contentColor = if (message.fromMe) {
                MaterialTheme.colorScheme.onPrimary
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            modifier = Modifier.widthIn(max = 296.dp),
        ) {
            Text(
                text = message.body,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(horizontal = 15.dp, vertical = 10.dp),
            )
        }

        if (showDeliveryMeta) {
            val meta = if (message.fromMe && message.deliveryLabel != null) {
                "${message.timeLabel} · ${message.deliveryLabel}"
            } else {
                message.timeLabel
            }
            Text(
                text = meta,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp, start = 6.dp, end = 6.dp),
            )
        }
    }
}

@Composable
private fun MessageComposerBar(
    value: String,
    transport: MessageTransportKind,
    onValueChange: (String) -> Unit,
    onAttachClick: () -> Unit,
    onSend: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilledIconButton(
                onClick = onAttachClick,
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
                modifier = Modifier.size(44.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = "Attach",
                )
            }

            Surface(
                shape = RoundedCornerShape(26.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 16.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (value.isEmpty()) {
                            Text(
                                text = transport.composerLabel,
                                modifier = Modifier.clearAndSetSemantics {},
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = value,
                            onValueChange = onValueChange,
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(
                                onSend = { if (value.isNotBlank()) onSend() },
                            ),
                            modifier = Modifier.fillMaxWidth().semantics { contentDescription = transport.composerLabel },
                        )
                    }

                    FilledIconButton(
                        onClick = onSend,
                        enabled = value.isNotBlank(),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                        ),
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Send,
                            contentDescription = "Send",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NewChatDialog(
    draft: NewChatDraft,
    onDraftChange: (NewChatField, String) -> Unit,
    onDismiss: () -> Unit,
    onCreate: (name: String, phone: String, initialMessage: String) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New conversation") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = draft.recipient,
                    onValueChange = { onDraftChange(NewChatField.RECIPIENT, it) },
                    label = { Text(MESSAGES_RECIPIENT_LABEL) },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = draft.phoneNumber,
                    onValueChange = { onDraftChange(NewChatField.PHONE_NUMBER, it) },
                    label = { Text(MESSAGES_PHONE_NUMBER_LABEL) },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = draft.message,
                    onValueChange = { onDraftChange(NewChatField.MESSAGE, it) },
                    label = { Text("Message (optional)") },
                    maxLines = 3,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onCreate(draft.recipient, draft.phoneNumber, draft.message) },
                enabled = draft.recipient.isNotBlank() || draft.phoneNumber.isNotBlank(),
            ) {
                Text("Start")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(MESSAGES_CANCEL_NEW_CHAT_LABEL)
            }
        },
    )
}

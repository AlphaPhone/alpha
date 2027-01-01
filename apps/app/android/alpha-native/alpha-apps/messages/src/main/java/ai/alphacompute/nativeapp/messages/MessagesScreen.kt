package ai.alphacompute.nativeapp.messages

import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.screen.WithholdScreen
import ai.alphacompute.nativeapp.common.screen.showsItem
import ai.alphacompute.nativeapp.common.ui.AlphaBrandBlue
import ai.alphacompute.nativeapp.common.ui.AlphaEntryAction
import ai.alphacompute.nativeapp.common.ui.AlphaEntryField
import ai.alphacompute.nativeapp.common.ui.AlphaEntryHeader
import ai.alphacompute.nativeapp.common.ui.AlphaEntrySheet
import ai.alphacompute.nativeapp.common.ui.AlphaEditorialTitle
import ai.alphacompute.nativeapp.common.ui.ContactPhotoAvatar
import ai.alphacompute.nativeapp.common.ui.MaterialPillSearchBar
import ai.alphacompute.nativeapp.common.ui.alphaSheetInsets
import ai.alphacompute.nativeapp.common.ui.ownerComposerPadding
import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.net.Uri
import ai.alphacompute.ipc.AlphaIpcContract
import android.os.PersistableBundle
import android.view.View
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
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
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Clears both the Ask Alpha wide bar (88dp above nav) and the stowed white pill's 44dp touch target
// (64 + 10 + 2 + 44 = 120dp above nav) once combined with the composer row's 10dp bottom padding.
internal val MESSAGES_COMPOSER_ROW_VERTICAL_PADDING = 10.dp
internal val MESSAGES_COMPOSER_ASK_ALPHA_DOCK_CLEARANCE = 112.dp

@Composable
internal fun MessagesScreen(
    uiState: MessagesUiState,
    mounts: MessagesScreenMounts,
    onSearchChange: (String) -> Unit,
    onSearchPillPlaced: (MountedSearchPill, Boolean) -> Unit,
    onOpenThread: (String) -> Unit,
    onCloseThread: () -> Unit,
    onRetry: () -> Unit,
    onEarlier: () -> Unit,
    visible: Boolean,
    onShown: suspend (Set<String>) -> Unit,
    onComposerChange: (String) -> Unit,
    canSend: () -> Boolean,
    onSubmitted: () -> Unit,
    onRequestReplyDraft: () -> Unit = {},
    onDismissReplyDraftStatus: () -> Unit = {},
    onDismissSendError: () -> Unit = {},
    onNewChatDialogChange: (Boolean) -> Unit,
    onNewChatDraftChange: (NewChatField, String) -> NewChatDraft?,
    onAttachSheetChange: (Boolean) -> Unit,
    onStartChat: (name: String, phone: String, initialMessage: String) -> Boolean,
    onRequestPermissions: () -> Unit = {},
) {
    var handoff by remember(uiState.draftOwner) { mutableStateOf<NewChatHandoff?>(null) }
    val activeThread = uiState.activeThread
    if (activeThread == null) {
        ConversationListScreen(
            uiState = uiState,
            mounts = mounts,
            onSearchChange = onSearchChange,
            onSearchPillPlaced = onSearchPillPlaced,
            onOpenThread = onOpenThread,
            onEarlier = onEarlier,
            onRetry = onRetry,
            onOpenDraft = { if (it.isEmpty()) onNewChatDialogChange(true) else onStartChat("", it, "") },
            onNewChatClick = { onNewChatDialogChange(true) },
            onRequestPermissions = onRequestPermissions,
        )
    } else {
        ConversationThreadScreen(
            thread = activeThread,
            visible = visible && uiState.newChatDraft == null && uiState.dataSource == MessagesDataSource.SYSTEM_TELEPHONY,
            onShown = onShown,
            pageState = uiState,
            onEarlier = onEarlier,
            status = { MessageReadStatus(uiState, onRetry) },
            readVisit = uiState.readConversationVisit,
            composerText = uiState.composerText,
            attachmentVisit = uiState.attachmentVisit,
            mounts = mounts,
            hasSendSmsPermission = uiState.permissions.sendSms,
            lastSendError = uiState.lastSendError,
            isDraftingReply = uiState.isDraftingReply,
            replyDraftStatus = uiState.replyDraftStatus,
            onBack = onCloseThread,
            onComposerChange = onComposerChange,
            canSend = canSend,
            onSubmitted = onSubmitted,
            revision = uiState.draftRevision,
            owner = requireNotNull(uiState.draftOwner),
            visit = uiState.conversationVisit,
            handoff = handoff,
            onRequestReplyDraft = onRequestReplyDraft,
            onDismissReplyDraftStatus = onDismissReplyDraftStatus,
            onDismissSendError = onDismissSendError,
            onAttachSheetChange = onAttachSheetChange,
            onRequestPermissions = onRequestPermissions,
        )
    }

    uiState.newChatDraft?.let { draft ->
        NewChatDialog(
            owner = requireNotNull(uiState.draftOwner),
            draft = draft,
            visible = visible,
            recipientError = uiState.lastSendError,
            mounts = mounts,
            onDraftChange = onNewChatDraftChange,
            onDismiss = { onNewChatDialogChange(false) },
            onCreate = onStartChat,
            onTransfer = { handoff = it.handoff(draft, uiState.conversationVisit + 1) },
        )
    }
}

@Composable
private fun MessageReadStatus(state: MessagesUiState, onRetry: () -> Unit) {
    val text = when {
        state.dataSource == MessagesDataSource.PROVIDER_UNAVAILABLE -> "Could not refresh messages."
        state.noticeMissing -> "This message is no longer available."
        else -> return
    }
    TextButton(onClick = onRetry, modifier = Modifier.fillMaxWidth()) { Text("$text Retry") }
}

@Composable
private fun ConversationListScreen(
    uiState: MessagesUiState,
    mounts: MessagesScreenMounts,
    onSearchChange: (String) -> Unit,
    onSearchPillPlaced: (MountedSearchPill, Boolean) -> Unit,
    onOpenThread: (String) -> Unit,
    onRetry: () -> Unit,
    onEarlier: () -> Unit,
    onOpenDraft: (String) -> Unit,
    onNewChatClick: () -> Unit,
    onRequestPermissions: () -> Unit,
) {
    val view = LocalView.current
    val list = rememberLazyListState()
    val layout = remember(view, list) { MessageListLayout(view, list) }
    val page = remember(uiState, layout) {
        DrawnMessagePage(EarlierPage.CONVERSATIONS, list, uiState) {
            layout.attached && view.isAttachedToWindow && view.isShown &&
                layout.viewport?.takeIf { it.isAttached }?.boundsInWindow()?.isEmpty == false
        }
    }
    fun report() {
        if (layout.attached) mounts.list(DrawnMessageList(layout.mount, uiState.searchQuery))
    }
    DisposableEffect(layout, mounts) {
        layout.attached = true
        onDispose {
            layout.attached = false
            mounts.retireList(layout.mount)
        }
    }
    SideEffect { report() }
    val visibleThreads = remember(uiState.threads, uiState.searchQuery) {
        MessagesOrganizer.filterThreads(uiState.threads, uiState.searchQuery)
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .onGloballyPositioned {
                        layout.content.coordinates = it
                        report()
                    },
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    MaterialPillSearchBar(
                        query = uiState.searchQuery,
                        onQueryChange = onSearchChange,
                        placeholder = MESSAGES_SEARCH_LABEL,
                        onPlaced = onSearchPillPlaced,
                    )
                }
                if (uiState.newChatDraft == null && uiState.searchQuery.isBlank() && uiState.draftOwner != null) {
                    SavedMessageDrafts(uiState.draftOwner, onOpenDraft)
                }
                MessageReadStatus(uiState, onRetry)
            }
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onNewChatClick,
                shape = CircleShape,
                containerColor = AlphaBrandBlue,
                contentColor = Color.White,
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(bottom = 84.dp)
                    .semantics { contentDescription = MESSAGES_START_CHAT_LABEL }
                    .onGloballyPositioned {
                        layout.startChat.coordinates = it
                        report()
                    },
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
            state = list,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding()
                .messagePage(page, mounts)
                .onGloballyPositioned { layout.viewport = it },
            contentPadding = PaddingValues(top = 6.dp, bottom = 168.dp),
        ) {
            if (!uiState.permissions.readSms && uiState.searchQuery.isBlank() && visibleThreads.isNotEmpty()) {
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
                                text = "Allow SMS access to show conversations",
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

            if (visibleThreads.isEmpty() && uiState.dataSource != MessagesDataSource.PROVIDER_UNAVAILABLE) {
                item(key = "messages-empty") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 32.dp, vertical = 84.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.Chat,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(30.dp),
                        )
                        Text(
                            text = when {
                                !uiState.permissions.readSms && uiState.searchQuery.isBlank() -> "Messages access off"
                                uiState.searchQuery.isBlank() -> "No conversations yet"
                                else -> "No matching messages"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        if (!uiState.permissions.readSms && uiState.searchQuery.isBlank()) {
                            Text(
                                text = "Allow SMS access to read and send text messages.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Button(
                                onClick = onRequestPermissions,
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = AlphaBrandBlue,
                                    contentColor = Color.White,
                                ),
                                contentPadding = PaddingValues(horizontal = 28.dp, vertical = 12.dp),
                            ) {
                                Text("Allow")
                            }
                        }
                    }
                }
            }

            itemsIndexed(visibleThreads, key = { _, thread -> thread.id }) { index, thread ->
                val row = remember(layout, thread, index) { MessageRowLayout(layout, thread, index + 1) }
                DisposableEffect(row, mounts) {
                    onDispose {
                        row.coordinates = null
                        mounts.row(row.mount, false)
                    }
                }
                ConversationRow(
                    thread = thread,
                    onClick = { onOpenThread(thread.id) },
                    modifier = Modifier.onGloballyPositioned {
                        row.coordinates = it
                        if (thread.canOpenReadConversation()) mounts.row(row.mount, true)
                    },
                )
            }
            if (uiState.moreThreads) {
                item(key = page.pane.key) {
                    EarlierButton(page, mounts, onEarlier) { row, bottom ->
                        layout.showsRow(page.pane.key, row, bottom)
                    }
                }
            }
        }
    }
}

@Composable
private fun ConversationRow(
    thread: MessageThread,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val isUnread = thread.unreadCount > 0
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ContactPhotoAvatar(
                name = thread.senderName,
                size = 46.dp,
                phoneNumber = thread.phoneNumber,
            )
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
                        fontWeight = if (isUnread) FontWeight.SemiBold else FontWeight.Medium,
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
                        color = if (isUnread) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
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
                                .height(21.dp)
                                .widthIn(min = 21.dp)
                                .clip(CircleShape)
                                .background(AlphaBrandBlue)
                                .padding(horizontal = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = thread.unreadCount.toString(),
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
        HorizontalDivider(
            modifier = Modifier.padding(start = 80.dp, end = 20.dp),
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConversationThreadScreen(
    thread: MessageThread,
    visible: Boolean,
    onShown: suspend (Set<String>) -> Unit,
    pageState: MessagesUiState,
    onEarlier: () -> Unit,
    status: @Composable () -> Unit,
    readVisit: ReadConversationVisit?,
    composerText: String,
    revision: Long,
    owner: String,
    visit: Long,
    handoff: NewChatHandoff?,
    attachmentVisit: MessageAttachmentVisit?,
    mounts: MessagesScreenMounts,
    hasSendSmsPermission: Boolean,
    lastSendError: String?,
    isDraftingReply: Boolean,
    replyDraftStatus: String?,
    onBack: () -> Unit,
    onComposerChange: (String) -> Unit,
    canSend: () -> Boolean,
    onSubmitted: () -> Unit,
    onRequestReplyDraft: () -> Unit,
    onDismissReplyDraftStatus: () -> Unit,
    onDismissSendError: () -> Unit,
    onAttachSheetChange: (Boolean) -> Unit,
    onRequestPermissions: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val listState = rememberLazyListState()
    val hasEarlier = pageState.earlierMessages
    val page = remember(pageState, listState, view) {
        DrawnMessagePage(EarlierPage.MESSAGES, listState, pageState) {
            view.isAttachedToWindow && view.isShown && listState.layoutInfo.visibleItemsInfo.isNotEmpty()
        }
    }
    val carrier = rememberCarrierComposer(
        thread, composerText, revision, owner, visit, canSend, onSubmitted, onComposerChange, handoff,
    )
    val readLayout = remember(readVisit, view, listState) {
        readVisit?.let { ReadThreadLayout(it, view) { listState.layoutInfo.visibleItemsInfo.isNotEmpty() } }
    }
    fun reportReadThread() {
        if (readLayout != null && readLayout.attached) mounts.readThread(DrawnReadThread(readLayout.mount))
    }
    if (readLayout != null) {
        DisposableEffect(readLayout, mounts) {
            readLayout.attached = true
            onDispose {
                readLayout.attached = false
                mounts.retireReadThread(readLayout.mount)
            }
        }
        SideEffect { reportReadThread() }
    }
    val recipients = remember(thread.phoneNumber) { conversationRecipients(thread.phoneNumber) }
    val isGroup = recipients.size > 1
    val singleRecipient = recipients.singleOrNull()
    var showPeopleSheet by remember(thread.id, visit) { mutableStateOf(false) }
    var openingContact by remember(thread.id, visit) { mutableStateOf(false) }
    var contactLookupDone by remember(
        thread.id, thread.phoneNumber, pageState.permissions.readContacts, pageState.pageRevision,
    ) { mutableStateOf(false) }
    var singleContactMatch by remember(
        thread.id, thread.phoneNumber, pageState.permissions.readContacts, pageState.pageRevision,
    ) { mutableStateOf<ResolvedContactMatch?>(null) }
    LaunchedEffect(thread.id, singleRecipient, pageState.permissions.readContacts, pageState.pageRevision) {
        if (singleRecipient != null && pageState.permissions.readContacts) {
            singleContactMatch = withContext(Dispatchers.IO) { lookupContactByPhone(context, singleRecipient) }
            contactLookupDone = true
        } else {
            singleContactMatch = null
            contactLookupDone = false
        }
    }
    val contactScope = rememberCoroutineScope()
    fun openRecipient(number: String) {
        if (openingContact) return
        openingContact = true
        contactScope.launch {
            try {
                val hasRead = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) ==
                    PackageManager.PERMISSION_GRANTED
                val match = if (hasRead) withContext(Dispatchers.IO) { lookupContactByPhone(context, number) } else null
                openPersonInContacts(context, number, preResolved = match, lookupAlreadyDone = true)
            } finally {
                openingContact = false
            }
        }
    }
    val actionsAllowed = visible && attachmentVisit == null && !showPeopleSheet && LocalWindowInfo.current.isWindowFocused
    var selected by remember(thread.id, visit, actionsAllowed) { mutableStateOf<MessageBubble?>(null) }
    val lastId = thread.messages.lastOrNull()?.id
    val anchor = pageState.noticeAnchor
    var positioned by remember(visit, anchor?.target, lastId) { mutableStateOf(false) }
    LaunchedEffect(visit, anchor, lastId) {
        if (thread.messages.isEmpty() || (positioned && anchor?.pending == null)) return@LaunchedEffect
        val target = anchor?.pending?.let { notice -> thread.messages.indexOfFirst { it.notice == notice } }
        val index = target?.takeIf { it >= 0 } ?: thread.messages.lastIndex
        listState.scrollToItem(index + if (hasEarlier) 1 else 0)
        positioned = true
    }
    val report by rememberUpdatedState(onShown)
    val acknowledge = visible && positioned && readVisit == null && attachmentVisit == null && !showPeopleSheet &&
        LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(acknowledge, thread, visit, anchor?.pending) {
        if (!acknowledge) return@LaunchedEffect
        snapshotFlow {
            val layout = listState.layoutInfo
            if (listState.isScrollInProgress) emptySet() else layout.visibleItemsInfo.mapNotNullTo(mutableSetOf()) {
                if (it.offset < layout.viewportEndOffset && it.offset + it.size > layout.viewportStartOffset) it.key as? String else null
            }
        }.collect { ids -> if (ids.isNotEmpty()) report(ids) }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Column(modifier = Modifier.fillMaxWidth().statusBarsPadding()) {
                TopAppBar(
                    windowInsets = WindowInsets(0, 0, 0, 0),
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        scrolledContainerColor = MaterialTheme.colorScheme.background,
                    ),
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = if (readLayout == null) Modifier else Modifier.onGloballyPositioned {
                            readLayout.back.coordinates = it
                            reportReadThread()
                        },
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = MESSAGES_BACK_LABEL,
                        )
                    }
                },
                title = {
                    val offerAddContact = singleRecipient != null &&
                        pageState.permissions.readContacts &&
                        contactLookupDone &&
                        singleContactMatch == null &&
                        !isShortCodeNumber(singleRecipient)
                    val subtitle = formatThreadSubtitle(
                        transport = thread.transport,
                        senderName = thread.senderName,
                        phoneNumber = thread.phoneNumber,
                        recipientCount = recipients.size,
                        hasPictures = carrier.pictures.isNotEmpty(),
                        offerAddContact = offerAddContact,
                    )
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .then(
                                if (recipients.isNotEmpty()) {
                                    Modifier.clickable(
                                        role = Role.Button,
                                        onClickLabel = if (isGroup) {
                                            "Show conversation people"
                                        } else {
                                            "Open contact for ${thread.senderName}"
                                        },
                                        onClick = {
                                            if (isGroup) {
                                                showPeopleSheet = true
                                            } else {
                                                openRecipient(recipients.single())
                                            }
                                        },
                                    )
                                } else {
                                    Modifier
                                },
                            )
                            .heightIn(min = 48.dp)
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ContactPhotoAvatar(
                            name = thread.senderName,
                            size = 36.dp,
                            phoneNumber = thread.phoneNumber,
                        )
                        Column(modifier = Modifier.weight(1f, fill = false)) {
                            Text(
                                text = thread.senderName,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                actions = {
                    if (SmsSendGate.destination(thread.phoneNumber) != null) {
                        IconButton(onClick = { openDialer(context, thread.phoneNumber) }) {
                            Icon(
                                imageVector = Icons.Outlined.Call,
                                contentDescription = "Call ${thread.senderName}",
                            )
                        }
                    }
                },
            )
            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            status()
            }
        },
        bottomBar = {
            DisposableEffect(thread.id) {
                onDispose { mounts.composer(thread.id, false) }
            }
            Column(modifier = Modifier.fillMaxWidth()) {
                if (lastSendError != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = lastSendError,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            if (composerText.isNotBlank()) {
                                TextButton(onClick = carrier.submit) {
                                    Text("Retry")
                                }
                            }
                            IconButton(
                                onClick = onDismissSendError,
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = "Dismiss error",
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                } else if (replyDraftStatus != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = replyDraftStatus,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = onDismissReplyDraftStatus,
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = "Dismiss draft notice",
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                } else if (!hasSendSmsPermission && thread.transport == MessageTransportKind.SMS) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Allow SMS send permission to send over carrier",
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
                SideEffect { if (!carrier.editable) mounts.composer(thread.id, false) }
                CarrierSummary(carrier)
                MessageComposerBar(
                    visit = visit,
                    canSend = carrier.editable && (composerText.isNotBlank() || carrier.pictures.isNotEmpty()),
                    editable = carrier.editable,
                    value = composerText,
                    thread = thread,
                    readVisit = readVisit,
                    mounts = mounts,
                    modifier = Modifier.onGloballyPositioned { mounts.composer(thread.id, carrier.editable && it.fullyVisible()) },
                    canDraftReply = carrier.editable && composerText.isBlank() && MessagesReplyDraftCodec.canDraftForThread(thread),
                    isDraftingReply = isDraftingReply,
                    onValueChange = { next ->
                        if (carrier.editable) {
                            if (CarrierSend.recipients(thread.phoneNumber) != null) carrier.draft.edit(next, carrier.pictures)
                            onComposerChange(next)
                        }
                    },
                    onAttachClick = { onAttachSheetChange(true) },
                    onRequestReplyDraft = onRequestReplyDraft,
                    onSend = carrier.submit,
                )
            }
        },
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .messagePage(page, mounts)
                .then(if (readLayout == null) Modifier else Modifier.onGloballyPositioned {
                    readLayout.body.coordinates = it
                    reportReadThread()
                }),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        ) {
            if (hasEarlier) {
                item(key = page.pane.key) {
                    EarlierButton(page, mounts, onEarlier) { row, bottom ->
                        listState.showsItem(page.pane.key, 0) && row.boundsInWindow().bottom <= bottom
                    }
                }
            }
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
                    selected = actionsAllowed && selected == msg,
                    select = { if (actionsAllowed) selected = if (it) msg else null },
                    groupedWithPrev = groupedWithPrev,
                    groupedWithNext = groupedWithNext,
                    showDeliveryMeta = !groupedWithNext,
                )
            }
        }
    }

    if (showPeopleSheet && isGroup) {
        var groupMatches by remember(recipients, pageState.permissions.readContacts, pageState.pageRevision) {
            mutableStateOf<Map<String, ResolvedContactMatch?>>(emptyMap())
        }
        LaunchedEffect(showPeopleSheet, recipients, pageState.permissions.readContacts, pageState.pageRevision) {
            if (!pageState.permissions.readContacts) {
                groupMatches = emptyMap()
                return@LaunchedEffect
            }
            groupMatches = withContext(Dispatchers.IO) {
                recipients.associateWith { lookupContactByPhone(context, it) }
            }
        }
        WithholdScreen()
        ModalBottomSheet(
            contentWindowInsets = { alphaSheetInsets() },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            onDismissRequest = { showPeopleSheet = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("People", style = MaterialTheme.typography.titleMedium)
                    IconButton(onClick = { showPeopleSheet = false }) {
                        Icon(Icons.Outlined.Close, contentDescription = "Close people")
                    }
                }
                recipients.forEach { number ->
                    val match = groupMatches[number]
                    val display = match?.displayName ?: number
                    val supporting = when {
                        match?.displayName != null -> number
                        pageState.permissions.readContacts && !isShortCodeNumber(number) -> "Add contact"
                        else -> null
                    }
                    ListItem(
                        leadingContent = {
                            ContactPhotoAvatar(
                                name = display,
                                size = 40.dp,
                                phoneNumber = number,
                            )
                        },
                        headlineContent = {
                            Text(
                                text = display,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        supportingContent = supporting?.let { text ->
                            {
                                Text(
                                    text = text,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        },
                        modifier = Modifier.clickable(
                            role = Role.Button,
                            onClickLabel = "Open contact for $display",
                        ) {
                            showPeopleSheet = false
                            openRecipient(number)
                        },
                    )
                }
            }
        }
    }

    if (attachmentVisit != null) {
        DisposableEffect(attachmentVisit) {
            onDispose { mounts.attachment(attachmentVisit, false) }
        }
        ModalBottomSheet(
            contentWindowInsets = { alphaSheetInsets() },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            onDismissRequest = { onAttachSheetChange(false) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(MESSAGES_ATTACHMENTS_TITLE, style = MaterialTheme.typography.titleMedium)
                    IconButton(
                        onClick = { onAttachSheetChange(false) },
                        modifier = Modifier.onGloballyPositioned { mounts.attachment(attachmentVisit, it.fullyVisible()) },
                    ) {
                        Icon(Icons.Outlined.Close, contentDescription = MESSAGES_CLOSE_ATTACHMENTS_LABEL)
                    }
                }
                CarrierAttachmentOptions(carrier) { onAttachSheetChange(false) }
                ListItem(
                    leadingContent = { Icon(Icons.Outlined.ContentPaste, contentDescription = null) },
                    headlineContent = { Text("Paste from clipboard") },
                    modifier = Modifier.clickable {
                        val clip = readClipboardText(context)
                        if (carrier.editable && !clip.isNullOrBlank()) {
                            val next = if (composerText.isBlank()) clip else "$composerText $clip"
                            onComposerChange(next)
                        }
                        onAttachSheetChange(false)
                    },
                )
                if (SmsSendGate.destination(thread.phoneNumber) != null) {
                    ListItem(
                        leadingContent = { Icon(Icons.Outlined.Call, contentDescription = null) },
                        headlineContent = { Text("Call ${thread.senderName}") },
                        modifier = Modifier.clickable {
                            onAttachSheetChange(false)
                            openDialer(context, thread.phoneNumber)
                        },
                    )
                    ListItem(
                        leadingContent = { Icon(Icons.Outlined.ContentCopy, contentDescription = null) },
                        headlineContent = { Text("Copy phone number") },
                        supportingContent = { Text(thread.phoneNumber) },
                        modifier = Modifier.clickable {
                            copyToClipboard(context, "Phone number", thread.phoneNumber)
                            onAttachSheetChange(false)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun Modifier.messagePage(page: DrawnMessagePage, mounts: MessagesScreenMounts): Modifier {
    DisposableEffect(page, mounts) {
        onDispose { mounts.page(page, false) }
    }
    return drawWithContent {
        drawContent()
        mounts.page(page, true)
    }
}

@Composable
private fun EarlierButton(
    page: DrawnMessagePage,
    mounts: MessagesScreenMounts,
    onEarlier: () -> Unit,
    visible: (LayoutCoordinates, Float) -> Boolean,
) {
    val view = LocalView.current
    val layout = remember(page, view) { MessageControlLayout(view, { it.fullyVisibleIn(view) }, page.stillDrawn) }
    val button = remember(layout) {
        MountedEarlier(page) { bottom ->
            layout.mount.stillDrawn() && layout.coordinates?.let { visible(it, bottom) } == true
        }
    }
    DisposableEffect(button, mounts) {
        onDispose {
            layout.coordinates = null
            mounts.earlier(button, false)
        }
    }
    TextButton(
        onClick = onEarlier,
        modifier = Modifier.fillMaxWidth().onGloballyPositioned { layout.coordinates = it }.drawWithContent {
            drawContent()
            mounts.earlier(button, true)
        },
    ) { Text(page.pane.label) }
}

private fun LayoutCoordinates.fullyVisible(): Boolean {
    if (!isAttached) return false
    val bounds = boundsInWindow()
    return !bounds.isEmpty && bounds.width + 1 >= size.width && bounds.height + 1 >= size.height
}

private fun openDialer(context: Context, phoneNumber: String) {
    val dialable = phoneNumber.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
    if (dialable.isEmpty()) return
    val intent = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", dialable, null))
    runCatching { context.startActivity(intent) }
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val manager = context.getSystemService(ClipboardManager::class.java) ?: return
    runCatching {
        val clip = ClipData.newPlainText(label, text)
        clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        manager.setPrimaryClip(clip)
    }
}

private fun readClipboardText(context: Context): String? {
    val manager = context.getSystemService(ClipboardManager::class.java) ?: return null
    return runCatching {
        val clip = manager.primaryClip ?: return@runCatching null
        if (clip.itemCount <= 0) return@runCatching null
        clip.getItemAt(0)?.coerceToText(context)?.toString()
    }.getOrNull()
}

private val webLink = Regex("""\bhttps?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
private val linkStyles = TextLinkStyles(style = SpanStyle(textDecoration = TextDecoration.Underline))

// spec/app/messages/index.md, "A tap toggles message actions and a stationary hold opens them"
internal fun messageLinks(body: String, open: (String) -> Unit) = buildAnnotatedString {
    append(body)
    for (match in webLink.findAll(body)) {
        val token = match.value.trimEnd('.', ',', '!', '?', ';', ':')
        if (token.length > 8192) continue
        val excess = (token.count { it == ')' } - token.count { it == '(' }).coerceAtLeast(0)
        val raw = token.dropLast(minOf(excess, token.length - token.trimEnd(')').length))
        val url = runCatching { java.net.URI(raw) }.getOrNull() ?: continue
        if (url.host.isNullOrBlank() || url.rawUserInfo != null || url.port > 65535 ||
            raw.any { it.category == CharCategory.FORMAT }
        ) continue
        val start = match.range.first
        addLink(LinkAnnotation.Clickable("link-$start", linkStyles) { open(raw) }, start, start + raw.length)
    }
}

private fun openMessageLink(context: Context, url: String) {
    val browser = AlphaIpcContract.NATIVE_BROWSER_PACKAGE
    runCatching {
        check(AlphaIpcContract.hasCoreSignature(context, browser))
        context.startActivity(
            Intent(Intent.ACTION_VIEW, url.toUri().normalizeScheme())
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .setPackage(browser),
        )
    }.onFailure { Toast.makeText(context, "Browser could not open that link", Toast.LENGTH_SHORT).show() }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubbleItem(
    message: MessageBubble,
    selected: Boolean,
    select: (Boolean) -> Unit,
    groupedWithPrev: Boolean,
    groupedWithNext: Boolean,
    showDeliveryMeta: Boolean,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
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
                AlphaBrandBlue
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            },
            contentColor = if (message.fromMe) {
                Color.White
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            modifier = Modifier
                .widthIn(max = 296.dp)
                .clip(shape)
                .combinedClickable(
                    enabled = message.body.isNotEmpty(),
                    onClickLabel = if (selected) "Hide message actions" else "Show message actions",
                    onClick = { select(!selected) },
                    onLongClick = {
                        select(true)
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    },
                ),
        ) {
            Text(
                text = remember(message.body, context) {
                    messageLinks(message.body) { openMessageLink(context, it) }
                },
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(horizontal = 15.dp, vertical = 10.dp),
            )
        }

        if (selected) {
            TextButton(onClick = {
                select(false)
                copyToClipboard(context, "Message", message.body)
            }) { Text("Copy message") }
        }
        message.media?.let { MmsMedia(it) }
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
    visit: Long,
    canSend: Boolean,
    editable: Boolean,
    value: String,
    thread: MessageThread,
    readVisit: ReadConversationVisit?,
    mounts: MessagesScreenMounts,
    modifier: Modifier,
    canDraftReply: Boolean = false,
    isDraftingReply: Boolean = false,
    onValueChange: (String) -> Unit,
    onAttachClick: () -> Unit,
    onRequestReplyDraft: () -> Unit = {},
    onSend: () -> Unit,
) {
    val transport = thread.transport
    val view = LocalView.current
    val currentValue by rememberUpdatedState(value)
    val layout = remember(thread.id, transport, readVisit, view) {
        MessageReplyLayout(thread.id, transport, readVisit, view) { currentValue }
    }
    fun reportReply() {
        if (!editable) mounts.retireReply(layout.mount)
        else if (layout.attached) mounts.reply(DrawnMessageReply(layout.mount))
    }
    DisposableEffect(layout, mounts) {
        layout.attached = true
        onDispose {
            layout.attached = false
            mounts.retireReply(layout.mount)
        }
    }
    SideEffect { reportReply() }
    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier
            .fillMaxWidth()
            .ownerComposerPadding(visit, MESSAGES_COMPOSER_ASK_ALPHA_DOCK_CLEARANCE),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = MESSAGES_COMPOSER_ROW_VERTICAL_PADDING),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilledIconButton(
                onClick = onAttachClick,
                enabled = editable,
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
                modifier = modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = MESSAGES_ATTACH_LABEL,
                )
            }

            Surface(
                shape = RoundedCornerShape(26.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp, max = 120.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (value.isEmpty()) {
                            Text(
                                text = transport.composerLabel,
                                modifier = Modifier.clearAndSetSemantics {}.onGloballyPositioned {
                                    layout.placeholder = it
                                    reportReply()
                                },
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = value,
                            onValueChange = onValueChange,
                            readOnly = !editable,
                            onTextLayout = {
                                layout.laidOutText = it.layoutInput.text.text
                                reportReply()
                            },
                            maxLines = 4,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(
                                onSend = { if (canSend) onSend() },
                            ),
                            modifier = Modifier.fillMaxWidth()
                                .onGloballyPositioned {
                                    layout.field = it
                                    reportReply()
                                }
                                .semantics { contentDescription = transport.composerLabel },
                        )
                    }

                    FilledIconButton(
                        onClick = onSend,
                        enabled = canSend,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = AlphaBrandBlue,
                            contentColor = Color.White,
                            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                        ),
                        modifier = Modifier.size(48.dp),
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
    owner: String,
    draft: NewChatDraft,
    visible: Boolean,
    recipientError: String?,
    mounts: MessagesScreenMounts,
    onDraftChange: (NewChatField, String) -> NewChatDraft?,
    onDismiss: () -> Unit,
    onCreate: (name: String, phone: String, initialMessage: String) -> Boolean,
    onTransfer: (MessageDraftEditor) -> Unit,
) {
    val editor = rememberNewChatEditor(owner, draft, visible, onDraftChange)
    if (!visible) return
    val latestDraft by rememberUpdatedState(draft)
    val scope = key(editor) { rememberCoroutineScope() }
    fun discard() {
        if (!editor.ready && editor.failure != null) {
            onDismiss()
            return
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (editor.discardNewChat() && latestDraft === draft) onDismiss()
        }
    }
    AlphaEntrySheet(
        onDismiss = onDismiss,
        allowDismiss = { editor.mayLeave(latestDraft) },
    ) {
        val view = LocalView.current
        val layout = remember(editor, view) {
            NewChatLayout(draft.visit, view, { editor.canSave }, { editor.mayLeave(latestDraft) })
        }
        fun report() {
            if (layout.attached) mounts.newChat(layout.drawn(draft))
        }
        DisposableEffect(layout, mounts) {
            layout.attached = true
            onDispose {
                layout.attached = false
                mounts.retireNewChat(layout.mount)
            }
        }
        SideEffect { report() }
        NewConversationSheetContent(
            draft = draft,
            ready = editor.ready && editor.conflict == null && !editor.discarding,
            canContinue = editor.mayLeave(draft),
            error = editor.failure ?: recipientError,
            onEdit = { field, value ->
                if (!editor.discarding) onDraftChange(field, value)?.let { editor.edit(it.encodeFields(), emptyList()) }
            },
            onCancel = ::discard,
            onContinue = {
                if (latestDraft === draft && editor.mayLeave(draft) &&
                    onCreate(draft.recipient, draft.phoneNumber, draft.message)
                ) {
                    if (draft.message.isBlank()) editor.edit("", emptyList()) else onTransfer(editor)
                }
            },
            controlModifier = { field ->
                Modifier.onGloballyPositioned {
                    val control = if (field == null) layout.cancel else layout.fields.getValue(field)
                    control.coordinates = it
                    report()
                }
            },
            onTitlePlaced = {
                layout.title.coordinates = it
                report()
            },
            retry = if (editor.failure == null || editor.discarding) null else editor::retry,
        )
    }
}

@Composable
internal fun NewConversationSheetContent(
    draft: NewChatDraft,
    ready: Boolean,
    error: String?,
    onEdit: (NewChatField, String) -> Unit,
    onCancel: () -> Unit,
    onContinue: () -> Unit,
    controlModifier: (NewChatField?) -> Modifier = { Modifier },
    onTitlePlaced: (LayoutCoordinates) -> Unit = {},
    retry: (() -> Unit)? = null,
    canContinue: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    val valid = CarrierSend.recipients(draft.phoneNumber.ifBlank { draft.recipient }) != null
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
    ) {
        AlphaEntryHeader(
            title = "New conversation",
            onCancel = onCancel,
            titleModifier = Modifier.onGloballyPositioned(onTitlePlaced),
            cancelModifier = controlModifier(null),
            cancelLabel = MESSAGES_CANCEL_NEW_CHAT_LABEL,
        )
        Surface(shape = RoundedCornerShape(20.dp), color = colors.surfaceContainerHigh) {
            Column {
                AlphaEntryField(
                    value = draft.phoneNumber,
                    onValueChange = { onEdit(NewChatField.PHONE_NUMBER, it) },
                    label = NewChatField.PHONE_NUMBER.label,
                    icon = Icons.Outlined.Call,
                    modifier = controlModifier(NewChatField.PHONE_NUMBER),
                    readOnly = !ready,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Next),
                )
                HorizontalDivider(Modifier.padding(start = 48.dp), color = colors.outlineVariant)
                AlphaEntryField(
                    value = draft.recipient,
                    onValueChange = { onEdit(NewChatField.RECIPIENT, it) },
                    label = NewChatField.RECIPIENT.label,
                    placeholder = "Name (optional)",
                    icon = Icons.Outlined.Person,
                    modifier = controlModifier(NewChatField.RECIPIENT),
                    readOnly = !ready,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                )
            }
        }
        if (error != null) {
            Text(error, Modifier.padding(top = 8.dp), color = colors.error, style = MaterialTheme.typography.bodyMedium)
            if (retry != null) TextButton(onClick = retry) { Text("Retry") }
        } else if (draft.phoneNumber.isNotBlank() && !valid) {
            Text("Check the number. Separate numbers with commas.", Modifier.padding(top = 8.dp),
                color = colors.error, style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(12.dp))
        Surface(shape = RoundedCornerShape(20.dp), color = colors.surfaceContainerHigh) {
            AlphaEntryField(
                value = draft.message,
                onValueChange = { onEdit(NewChatField.MESSAGE, it) },
                label = NewChatField.MESSAGE.label,
                modifier = controlModifier(NewChatField.MESSAGE),
                readOnly = !ready,
                multiline = true,
            )
        }
        Spacer(Modifier.height(20.dp))
        AlphaEntryAction("Continue", enabled = valid && ready && canContinue, onClick = onContinue)
    }
}

private class MessageListLayout(private val view: View, private val list: LazyListState) {
    var attached = false
    var viewport: LayoutCoordinates? = null
    val content = MessageControlLayout(view, LayoutCoordinates::fullyVisible) { attached }
    val startChat = MessageControlLayout(view, LayoutCoordinates::fullyVisible) { attached }
    val mount = MountedMessageList(content.mount, startChat.mount)

    fun showsRow(key: String, row: LayoutCoordinates, bottom: Float): Boolean {
        if (!attached || !view.isAttachedToWindow || !view.isShown || !list.showsItem(key) || !row.fullyVisible()) return false
        val bounds = row.boundsInWindow()
        val window = viewport?.takeIf { it.isAttached }?.boundsInWindow() ?: return false
        val button = startChat.coordinates?.takeIf { it.isAttached }?.boundsInWindow()
        return bounds.left >= window.left - 1 && bounds.top >= window.top - 1 &&
            bounds.right <= window.right + 1 && bounds.bottom <= window.bottom + 1 &&
            bounds.bottom <= bottom && (button == null || !button.overlaps(bounds))
    }
}

private class MessageRowLayout(list: MessageListLayout, thread: MessageThread, position: Int) {
    var coordinates: LayoutCoordinates? = null
    val mount = MountedMessageRow(list.mount, thread, position) { bottom ->
        coordinates?.let { list.showsRow(thread.id, it, bottom) } == true
    }
}

private class ReadThreadLayout(visit: ReadConversationVisit, view: View, hasDrawnMessages: () -> Boolean) {
    var attached = false
    val back = MessageControlLayout(view, LayoutCoordinates::fullyVisible) { attached }
    val body = MessageControlLayout(view, { !it.boundsInWindow().isEmpty && hasDrawnMessages() }) { attached }
    val mount = MountedReadThread(visit, back.mount, body.mount)
}

private class MessageReplyLayout(
    threadId: String,
    transport: MessageTransportKind,
    visit: ReadConversationVisit?,
    view: View,
    currentValue: () -> String,
) {
    var attached = false
    var field: LayoutCoordinates? = null
    var placeholder: LayoutCoordinates? = null
    var laidOutText: String? = null
    val mount = MountedMessageReply(threadId, transport, visit) {
        laidOutText?.takeIf { text ->
            attached && view.isAttachedToWindow && view.isShown && text == currentValue() &&
                field?.fullyVisible() == true && (text.isNotEmpty() || placeholder?.fullyVisible() == true)
        }
    }
}

private class NewChatLayout(
    visit: NewChatVisit,
    private val view: View,
    canEdit: () -> Boolean,
    canDismiss: () -> Boolean,
) {
    var attached = false
    val title = control { true }
    val fields = NewChatField.entries.associateWith { control(canEdit) }
    val cancel = control(canDismiss)
    val mount = MountedNewChat(visit, title.mount)

    private fun control(available: () -> Boolean) =
        MessageControlLayout(view, { it.fullyVisibleIn(view) }) { attached && available() }

    fun drawn(draft: NewChatDraft) = DrawnNewChat(mount, draft, fields.mapValues { it.value.mount }, cancel.mount)
}

private class MessageControlLayout(view: View, visible: (LayoutCoordinates) -> Boolean, attached: () -> Boolean) {
    var coordinates: LayoutCoordinates? = null
    val mount = MountedMessageControl {
        attached() && view.isAttachedToWindow && view.isShown && coordinates?.let(visible) == true
    }
}

private fun LayoutCoordinates.fullyVisibleIn(view: View): Boolean {
    if (!fullyVisible()) return false
    val window = Rect()
    view.getWindowVisibleDisplayFrame(window)
    if (window.isEmpty) return false
    val start = localToScreen(Offset.Zero)
    val end = localToScreen(Offset(size.width.toFloat(), size.height.toFloat()))
    return start.x >= window.left - 1 && start.y >= window.top - 1 &&
        end.x <= window.right + 1 && end.y <= window.bottom + 1
}

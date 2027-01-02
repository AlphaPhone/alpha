package ai.alphacompute.nativeapp.inbox

import ai.alphacompute.nativeapp.common.ui.AlphaBrandBlue
import ai.alphacompute.nativeapp.common.ui.AlphaEditorialTitle
import ai.alphacompute.nativeapp.common.ui.AlphaSegmentedFilterRail
import ai.alphacompute.nativeapp.common.ui.MaterialPillSearchBar
import ai.alphacompute.nativeapp.common.ui.ownerTextField
import ai.alphacompute.nativeapp.common.ui.rememberOwnerIme
import ai.alphacompute.nativeui.theme.AlphaTheme
import ai.alphacompute.nativeui.theme.LocalAlphaDarkTheme
import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Forward
import androidx.compose.material.icons.automirrored.rounded.Reply
import androidx.compose.material.icons.automirrored.rounded.ReplyAll
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.HideImage
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MailOutline
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import ai.alphacompute.nativeapp.common.screen.screenPlacement
import ai.alphacompute.nativeapp.common.screen.showsGroup
import ai.alphacompute.nativeapp.common.screen.showsItem
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val LocalInboxPlacements = staticCompositionLocalOf<ScreenPlacements<InboxGroup>> {
    error("Missing Inbox placements")
}

internal val LocalInboxMail = staticCompositionLocalOf<InboxMailPlacements> {
    error("Missing Inbox mail placements")
}

internal class InboxMailPlacements(private val changed: () -> Unit) {
    private val rows = ScreenPlacements(InboxGroup.MAIN, changed)
    private val mounted = mutableMapOf<String, MountedInboxRow>()
    private var reader: Pair<State<MailFullMessage>, LayoutCoordinates>? = null

    @Composable
    fun row(position: Int, message: MailSummary, current: () -> Boolean): Modifier {
        val slot = position.toString()
        val row = remember(position, message) { MountedInboxRow(position, message) }
        DisposableEffect(row) {
            mounted[slot] = row
            onDispose { mounted.remove(slot, row) }
        }
        return Modifier.screenPlacement(rows, InboxGroup.MAIN, slot, current)
    }

    fun visible(bottom: Float) = rows.visible(InboxGroup.MAIN) { _, bounds -> bounds.bottom <= bottom }
        .mapNotNull { mounted[it] }.sortedBy { it.position }

    @Composable
    fun body(message: MailFullMessage): Modifier {
        val current = rememberUpdatedState(message)
        DisposableEffect(current) {
            onDispose {
                if (reader?.first === current) {
                    reader = null
                    changed()
                }
            }
        }
        return Modifier.onGloballyPositioned {
            reader = current to it
            changed()
        }
    }

    fun renderedBody() = reader?.takeIf { (_, bounds) ->
        bounds.isAttached && !bounds.boundsInWindow().isEmpty
    }?.first?.value
}

@Composable
private fun Modifier.mailTarget(label: String, group: InboxGroup = InboxGroup.MAIN) =
    screenPlacement(LocalInboxPlacements.current, group, label)

private val INBOX_DOCK_CLEARANCE = 96.dp
private val INBOX_BODY_PADDING = 16.dp

@Composable
internal fun InboxScreen(
    uiState: InboxUiState,
    remoteImageLoader: InboxRemoteImageLoader,
    onSearchOpen: (Boolean) -> Unit,
    onMenuOpen: (Boolean) -> Unit,
    onSearchPlaced: (MountedSearchPill, Boolean) -> Unit,
    avatarLoader: InboxSenderAvatarLoader,
    onSearchChange: (String) -> Unit,
    onSearchSubmit: () -> Unit,
    onSelectAccount: (String) -> Unit,
    onSelectFolder: (MailFolder) -> Unit,
    onToggleUnreadOnly: () -> Unit,
    onShowImages: (String) -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onOpenMessage: (String) -> Unit,
    onCloseMessage: () -> Unit,
    onToggleStar: (String) -> Unit,
    onArchive: (String) -> Unit,
    onTrash: (String) -> Unit,
    onRestore: (String) -> Unit,
    onUndoAction: () -> Unit,
    onClearPendingUndo: (Long) -> Unit,
    onToggleRead: () -> Unit,
    onDownloadAttachment: (String, MailAttachment) -> Unit,
    onOpenCompose: () -> Unit,
    onOpenReply: (MailSummary, Boolean) -> Unit,
    onOpenForward: (MailSummary) -> Unit,
    onUpdateDraft: ((ComposeDraft) -> ComposeDraft) -> Unit,
    onSendDraft: (String?) -> Unit,
    onCloseCompose: () -> Unit,
    onAnswerDiscard: (Boolean) -> Unit,
    onConfirmReplaceDraft: () -> Unit = {},
    onDismissPendingDraft: () -> Unit = {},
    onConnectGoogle: () -> Unit,
    onOpenSettings: () -> Unit,
    onNoticeSettings: () -> Unit,
    onOpenLink: (String) -> Unit,
    onAskAlphaAboutMessage: (MailSummary) -> Unit,
    onClearNotice: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(uiState.statusNotice, uiState.pendingUndo?.id) {
        val notice = uiState.statusNotice
        if (!notice.isNullOrBlank()) {
            val activeUndo = uiState.pendingUndo?.takeIf { it.notice == notice }
            snackbarHostState.currentSnackbarData?.dismiss()
            val result = try {
                snackbarHostState.showSnackbar(MailNotice(notice, activeUndo?.id))
            } catch (ce: CancellationException) {
                activeUndo?.let { onClearPendingUndo(it.id) }
                throw ce
            }
            onClearNotice()
            if (activeUndo != null) {
                if (result == SnackbarResult.ActionPerformed) {
                    onUndoAction()
                } else {
                    onClearPendingUndo(activeUndo.id)
                }
            }
        }
    }

    when {
        uiState.composeDraft != null -> {
            InboxComposeView(
                draft = uiState.composeDraft,
                pendingReplacement = uiState.pendingComposeDraft,
                unconfirmedSend = uiState.unconfirmedSend,
                canReplace = uiState.composeSender == null || uiState.composeAccount != null,
                fromEmail = uiState.composeAccount?.email,
                senderChoices = uiState.senderChoices,
                isSending = uiState.isSending,
                canSend = uiState.composeAccount?.canSend == true && uiState.connectionStatus == InboxConnectionStatus.CONNECTED,
                snackbarHostState = snackbarHostState,
                onSelectSender = onSelectAccount,
                onUpdateDraft = onUpdateDraft,
                onSend = onSendDraft,
                onClose = onCloseCompose,
                onDiscard = onAnswerDiscard.takeIf { uiState.discarding },
                onConfirmReplaceDraft = onConfirmReplaceDraft,
                onDismissPendingDraft = onDismissPendingDraft,
            )
        }
        uiState.selectedMessageId != null -> {
            InboxMessageViewer(
                uiState = uiState,
                remoteImageLoader = remoteImageLoader,
                avatarLoader = avatarLoader,
                snackbarHostState = snackbarHostState,
                onBack = onCloseMessage,
                onReply = { summary -> onOpenReply(summary, false) },
                onReplyAll = { summary -> onOpenReply(summary, true) },
                onForward = onOpenForward,
                onArchive = onArchive,
                onTrash = onTrash,
                onRestore = onRestore,
                onToggleStar = onToggleStar,
                onToggleRead = onToggleRead,
                onDownloadAttachment = onDownloadAttachment,
                onShowImages = onShowImages,
                onOpenLink = onOpenLink,
                onRetryLoad = { uiState.selectedMessageId?.let(onOpenMessage) },
                onAskAlpha = onAskAlphaAboutMessage,
            )
        }
        else -> {
            InboxListView(
                uiState = uiState,
                avatarLoader = avatarLoader,
                snackbarHostState = snackbarHostState,
                onSearchOpen = onSearchOpen,
                onMenuOpen = onMenuOpen,
                onSearchPlaced = onSearchPlaced,
                onSearchChange = onSearchChange,
                onSearchSubmit = onSearchSubmit,
                onSelectAccount = onSelectAccount,
                onSelectFolder = onSelectFolder,
                onToggleUnreadOnly = onToggleUnreadOnly,
                onRefresh = onRefresh,
                onLoadMore = onLoadMore,
                onOpenMessage = onOpenMessage,
                onArchive = onArchive,
                onToggleStar = onToggleStar,
                onOpenCompose = onOpenCompose,
                onConnectGoogle = onConnectGoogle,
                onOpenSettings = onOpenSettings,
                onNoticeSettings = onNoticeSettings,
            )
        }
    }
}

private class MailNotice(override val message: String, val undoId: Long?) : SnackbarVisuals {
    override val actionLabel = undoId?.let { "Undo" }
    override val duration = SnackbarDuration.Short
    override val withDismissAction = false
}

@Composable
private fun InboxSnackbarHost(
    hostState: SnackbarHostState,
    modifier: Modifier = Modifier,
) {
    SnackbarHost(
        hostState = hostState,
        modifier = modifier,
    ) { data ->
        val undoId = (data.visuals as? MailNotice)?.undoId
        Snackbar(
            snackbarData = data,
            modifier = if (undoId != null && hostState.currentSnackbarData === data) {
                Modifier.mailTarget("Undo-$undoId")
            } else Modifier,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = MaterialTheme.colorScheme.onSurface,
            actionColor = Color(0xFF8A93FF),
            shape = RoundedCornerShape(14.dp),
        )
    }
}

@Composable
private fun InboxListView(
    uiState: InboxUiState,
    avatarLoader: InboxSenderAvatarLoader,
    snackbarHostState: SnackbarHostState,
    onSearchOpen: (Boolean) -> Unit,
    onMenuOpen: (Boolean) -> Unit,
    onSearchPlaced: (MountedSearchPill, Boolean) -> Unit,
    onSearchChange: (String) -> Unit,
    onSearchSubmit: () -> Unit,
    onSelectAccount: (String) -> Unit,
    onSelectFolder: (MailFolder) -> Unit,
    onToggleUnreadOnly: () -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onOpenMessage: (String) -> Unit,
    onArchive: (String) -> Unit,
    onToggleStar: (String) -> Unit,
    onOpenCompose: () -> Unit,
    onConnectGoogle: () -> Unit,
    onOpenSettings: () -> Unit,
    onNoticeSettings: () -> Unit,
) {
    val showSearchField = uiState.showsSearch
    val isDisconnected = uiState.disconnected
    val searchAction = if (showSearchField) INBOX_CLOSE_SEARCH else INBOX_SEARCH_LABEL

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = {
            InboxSnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(bottom = INBOX_DOCK_CLEARANCE),
            )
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
                    .padding(
                        start = if (isDisconnected) 20.dp else 16.dp,
                        end = 8.dp,
                        top = 8.dp,
                        bottom = 6.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (isDisconnected) 0.dp else 4.dp),
            ) {
                if (isDisconnected) {
                    AlphaEditorialTitle(
                        text = "Inbox",
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    AlphaSegmentedFilterRail(
                        items = MailFolder.entries,
                        selected = uiState.folder,
                        labelOf = { it.label },
                        badgeOf = { folder -> if (folder == MailFolder.INBOX) uiState.unreadCount else 0 },
                        onSelect = onSelectFolder,
                        itemModifier = { Modifier.mailTarget(it.label) },
                        modifier = Modifier.weight(1f),
                    )
                }
                IconButton(
                    onClick = { onSearchOpen(!showSearchField) },
                    modifier = Modifier.mailTarget(searchAction).size(40.dp),
                ) {
                    Icon(
                        imageVector = if (showSearchField) Icons.Rounded.Close else Icons.Rounded.Search,
                        contentDescription = searchAction,
                        tint = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.size(21.dp),
                    )
                }
                IconButton(
                    onClick = if (isDisconnected) onConnectGoogle else onOpenCompose,
                    modifier = Modifier.mailTarget(INBOX_NEW).size(40.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = INBOX_NEW,
                        tint = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.size(23.dp),
                    )
                }
                if (!isDisconnected) {
                    Box {
                        IconButton(
                            onClick = { onMenuOpen(true) },
                            modifier = Modifier.mailTarget(INBOX_OPTIONS).size(40.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreHoriz,
                                contentDescription = INBOX_OPTIONS,
                                tint = MaterialTheme.colorScheme.onBackground,
                            )
                        }
                        DropdownMenu(
                            expanded = uiState.menuOpen,
                            onDismissRequest = { onMenuOpen(false) },
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            DropdownMenuItem(
                                modifier = Modifier.mailTarget("Refresh mail", InboxGroup.MENU),
                                text = { Text("Refresh mail") },
                                onClick = {
                                    onMenuOpen(false)
                                    onRefresh()
                                },
                            )
                            DropdownMenuItem(
                                modifier = Modifier.mailTarget(uiState.unreadAction, InboxGroup.MENU),
                                text = { Text(uiState.unreadAction) },
                                onClick = {
                                    onMenuOpen(false)
                                    onToggleUnreadOnly()
                                },
                            )
                            if (uiState.accounts.size > 1) {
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
                                            onMenuOpen(false)
                                            onSelectAccount(acc.connectionId)
                                        },
                                    )
                                }
                            }
                            if (uiState.activeAccount != null) {
                                DropdownMenuItem(
                                    text = { Text("Mail notifications") },
                                    onClick = {
                                        onNoticeSettings()
                                        onMenuOpen(false)
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Account settings") },
                                onClick = {
                                    onMenuOpen(false)
                                    onOpenSettings()
                                },
                            )
                        }
                    }
                }
            }

            if (uiState.isLoadingList) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    color = AlphaBrandBlue,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerLow,
                )
            }

            if (isDisconnected) {
                ConnectAccountEmptyState(
                    reauth = uiState.connectionStatus == InboxConnectionStatus.REAUTH_REQUIRED,
                    onConnect = onConnectGoogle,
                    onRetry = onRefresh,
                )
                return@Column
            }

            if (showSearchField) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    MaterialPillSearchBar(
                        query = uiState.searchQuery,
                        onQueryChange = onSearchChange,
                        placeholder = INBOX_SEARCH_LABEL,
                        onPlaced = onSearchPlaced,
                        trailingContent = {
                            if (uiState.searchQuery.isNotBlank()) {
                                TextButton(
                                    onClick = onSearchSubmit,
                                    modifier = Modifier.mailTarget("Search").wrapContentHeight(),
                                ) {
                                    Text("Search", color = MaterialTheme.colorScheme.onSurface)
                                }
                            }
                        },
                    )
                }
            }

            if (uiState.unreadOnly) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        onClick = onToggleUnreadOnly,
                        modifier = Modifier.mailTarget(INBOX_CLEAR_UNREAD),
                        shape = CircleShape,
                        color = AlphaBrandBlue,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "Unread",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White,
                            )
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = INBOX_CLEAR_UNREAD,
                                tint = Color.White,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
            }

            if (uiState.connectionStatus == InboxConnectionStatus.OFFLINE_CACHE) {
                Text(
                    text = "Showing saved offline mail",
                    style = MaterialTheme.typography.bodySmall,
                    color = AlphaTheme.colors.warn,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }

            val visible = uiState.visibleMessages
            if (visible.isEmpty() && !uiState.isLoadingList) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 32.dp)
                        .padding(bottom = INBOX_DOCK_CLEARANCE),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MailOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(30.dp),
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = if (uiState.searchQuery.isNotBlank()) "No messages match search" else "No mail in ${uiState.folder.label}",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = if (uiState.unreadOnly) "Clear the Unread filter to see all messages." else "Pull or refresh from the menu to check for new mail.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                val canSwipeArchiveFolder = uiState.folder == MailFolder.INBOX ||
                    uiState.folder == MailFolder.STARRED ||
                    uiState.folder == MailFolder.ALL
                val list = rememberLazyListState()
                LazyColumn(
                    state = list,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = 4.dp, bottom = 112.dp),
                ) {
                    itemsIndexed(visible, key = { _, item -> item.id }) { index, item ->
                        val isDraft = !item.draftId.isNullOrBlank() || item.labels.contains("DRAFT")
                        val current = {
                            !isDraft && snackbarHostState.currentSnackbarData == null && list.showsItem(item.id, index)
                        }
                        if (canSwipeArchiveFolder && !isDraft) {
                            SwipeableArchiveRow(
                                position = index + 1,
                                current = current,
                                message = item,
                                removesFromCurrentFolder = uiState.folder == MailFolder.INBOX,
                                isOperating = uiState.isOperating,
                                avatarLoader = avatarLoader,
                                allowRemoteAvatars = uiState.loadRemoteImages,
                                onClick = { onOpenMessage(item.id) },
                                onArchive = { onArchive(item.id) },
                                onToggleStar = { onToggleStar(item.id) },
                            )
                        } else {
                            MailThreadRow(
                                position = index + 1,
                                current = current,
                                message = item,
                                avatarLoader = avatarLoader,
                                allowRemoteAvatars = uiState.loadRemoteImages,
                                onClick = { onOpenMessage(item.id) },
                                onToggleStar = { onToggleStar(item.id) },
                            )
                        }
                    }
                    if (!uiState.nextPageToken.isNullOrBlank()) {
                        item(key = "load-more") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 14.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                OutlinedButton(
                                    onClick = onLoadMore,
                                    modifier = Modifier.screenPlacement(LocalInboxPlacements.current, InboxGroup.MAIN, INBOX_LOAD_MORE) {
                                        list.showsGroup("load-more", visible.size)
                                    },
                                    enabled = !uiState.isLoadingList,
                                    shape = CircleShape,
                                ) {
                                    Text(INBOX_LOAD_MORE)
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
private fun ConnectAccountEmptyState(
    reauth: Boolean,
    onConnect: () -> Unit,
    onRetry: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 36.dp)
            .padding(bottom = INBOX_DOCK_CLEARANCE),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.MailOutline,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(30.dp),
        )
        Spacer(modifier = Modifier.height(12.dp))
        var titleFits by remember(reauth) { mutableStateOf(false) }
        Text(
            text = if (reauth) "Reconnect mail" else INBOX_SIGNED_OUT_TITLE,
            onTextLayout = { titleFits = !it.hasVisualOverflow },
            modifier = if (!reauth && titleFits) Modifier.mailTarget(INBOX_SIGNED_OUT_TITLE) else Modifier,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Normal,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = if (reauth) {
                "Your mail connection needs to be renewed to continue syncing."
            } else {
                "Gmail reaches Alpha through your Alpha account."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            lineHeight = 20.sp,
        )
        Spacer(modifier = Modifier.height(22.dp))
        Button(
            onClick = onConnect,
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = AlphaBrandBlue,
                contentColor = Color.White,
            ),
            contentPadding = PaddingValues(horizontal = 28.dp, vertical = 12.dp),
        ) {
            Text(
                text = if (reauth) "Reconnect" else "Sign in",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        TextButton(onClick = onRetry) {
            Text(
                text = "Try again",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun InboxSenderAvatar(
    from: String,
    displayName: String,
    size: Dp,
    avatarLoader: InboxSenderAvatarLoader,
    allowRemoteLogos: Boolean,
    modifier: Modifier = Modifier,
) {
    val darkTheme = LocalAlphaDarkTheme.current ?: isSystemInDarkTheme()
    val resolved = remember(from, displayName) {
        InboxSenderAvatarPalette.resolve(rawFrom = from, displayName = displayName)
    }
    val revision = avatarLoader.contactRevision
    var loadedAvatar by remember(avatarLoader, revision, from, allowRemoteLogos) {
        mutableStateOf(avatarLoader.peek(from, allowRemoteLogos))
    }
    LaunchedEffect(avatarLoader, revision, from, allowRemoteLogos) {
        loadedAvatar = avatarLoader.load(from, allowRemoteLogos)
    }

    val container = if (darkTheme) resolved.tone.darkContainer else resolved.tone.lightContainer
    val foreground = if (darkTheme) resolved.tone.darkForeground else resolved.tone.lightForeground
    val fontSize = when {
        size >= 44.dp -> 15.sp
        size >= 38.dp -> 14.sp
        else -> 12.sp
    }
    val active = loadedAvatar
    if (active != null) {
        val backingColor = when (active.kind) {
            SenderAvatarSourceKind.CONTACT_PHOTO -> container
            SenderAvatarSourceKind.BRAND_LOGO -> if (darkTheme) Color(0xFFF5F5F7) else Color.White
        }
        val ringColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (darkTheme) 0.55f else 0.45f)
        Box(
            modifier = modifier
                .size(size)
                .clip(CircleShape)
                .background(backingColor)
                .border(0.75.dp, ringColor, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                bitmap = active.image.asImageBitmap(),
                contentDescription = displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape),
            )
        }
        return
    }

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(container)
            .border(0.75.dp, foreground.copy(alpha = if (darkTheme) 0.18f else 0.14f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = resolved.initials,
            color = foreground,
            fontSize = fontSize,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeableArchiveRow(
    position: Int,
    current: () -> Boolean,
    message: MailSummary,
    removesFromCurrentFolder: Boolean,
    isOperating: Boolean,
    avatarLoader: InboxSenderAvatarLoader,
    allowRemoteAvatars: Boolean,
    onClick: () -> Unit,
    onArchive: () -> Unit,
    onToggleStar: () -> Unit,
) {
    val currentIsOperating by rememberUpdatedState(isOperating)
    val currentRemovesFromFolder by rememberUpdatedState(removesFromCurrentFolder)
    val currentOnArchive by rememberUpdatedState(onArchive)
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { target ->
            if (target == SwipeToDismissBoxValue.EndToStart && !currentIsOperating) {
                currentOnArchive()
                currentRemovesFromFolder
            } else {
                false
            }
        },
        positionalThreshold = { totalDistance -> totalDistance * 0.35f },
    )
    LaunchedEffect(dismissState.currentValue, isOperating) {
        if (dismissState.currentValue == SwipeToDismissBoxValue.EndToStart && !isOperating) {
            dismissState.reset()
        }
    }
    SwipeToDismissBox(
        state = dismissState,
        enableDismissFromStartToEnd = false,
        enableDismissFromEndToStart = !isOperating,
        backgroundContent = {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(AlphaBrandBlue.copy(alpha = 0.22f))
                    .padding(horizontal = 24.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Archive",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Icon(
                        imageVector = Icons.Outlined.Archive,
                        contentDescription = "Archive",
                        tint = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        },
    ) {
        Box(modifier = Modifier.background(MaterialTheme.colorScheme.background)) {
            MailThreadRow(
                position = position,
                current = { current() && dismissState.requireOffset() == 0f },
                message = message,
                avatarLoader = avatarLoader,
                allowRemoteAvatars = allowRemoteAvatars,
                onClick = onClick,
                onToggleStar = onToggleStar,
            )
        }
    }
}

@Composable
private fun MailThreadRow(
    position: Int,
    current: () -> Boolean,
    message: MailSummary,
    avatarLoader: InboxSenderAvatarLoader,
    allowRemoteAvatars: Boolean,
    onClick: () -> Unit,
    onToggleStar: () -> Unit,
) {
    val isDraft = !message.draftId.isNullOrBlank() || message.labels.contains("DRAFT")
    val senderName = remember(message.from) { MailTextUtils.decodeHtmlEntities(MailTextUtils.senderDisplayName(message.from)) }
    val timeLabel = remember(message.receivedAt) { MailTextUtils.formatListTimestamp(message.receivedAt) }
    val decodedSubject = remember(message.subject) { MailTextUtils.decodeHtmlEntities(message.subject) }
    val decodedSnippet = remember(message.snippet) { MailTextUtils.decodeHtmlEntities(message.snippet) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = LocalInboxMail.current.row(position, message, current)
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(start = 18.dp, end = 16.dp, top = 13.dp, bottom = 13.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Box(contentAlignment = Alignment.TopEnd) {
                InboxSenderAvatar(
                    from = message.from,
                    displayName = senderName,
                    size = 42.dp,
                    avatarLoader = avatarLoader,
                    allowRemoteLogos = allowRemoteAvatars,
                )
                if (message.isUnread) {
                    Box(
                        modifier = Modifier
                            .size(11.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.background)
                            .padding(1.5.dp)
                            .clip(CircleShape)
                            .background(AlphaBrandBlue),
                    )
                }
            }

            Spacer(modifier = Modifier.width(14.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isDraft) {
                        Text(
                            text = "Draft",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFF8A93FF),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    Text(
                        text = senderName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = if (message.isUnread) FontWeight.SemiBold else FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    if (message.hasAttachments) {
                        Icon(
                            imageVector = Icons.Outlined.AttachFile,
                            contentDescription = "Has attachments",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    if (timeLabel.isNotBlank()) {
                        Text(
                            text = timeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (message.isUnread) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (message.isUnread) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(2.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = decodedSubject,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (message.isUnread) FontWeight.SemiBold else FontWeight.Normal,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )

                        if (decodedSnippet.isNotBlank()) {
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = decodedSnippet,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    if (!isDraft) {
                        Spacer(modifier = Modifier.width(8.dp))

                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .clickable(onClick = onToggleStar),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (message.isStarred) Icons.Rounded.Star else Icons.Outlined.StarBorder,
                                contentDescription = if (message.isStarred) "Unstar" else "Star",
                                tint = if (message.isStarred) AlphaTheme.colors.warn else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                }
            }
        }
        HorizontalDivider(
            modifier = Modifier.padding(start = 74.dp, end = 16.dp),
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
        )
    }
}

// spec/app/inbox/marking.md, "Story: Mark mail read or unread"
@Composable
internal fun InboxReadToggle(uiState: InboxUiState, onToggle: () -> Unit) {
    val target = uiState.readTarget ?: return
    IconButton(onClick = onToggle, modifier = Modifier.size(48.dp), enabled = !uiState.isOperating) {
        Icon(
            imageVector = if (target.isUnread) Icons.Outlined.MarkEmailRead else Icons.Outlined.MarkEmailUnread,
            contentDescription = if (target.isUnread) "Mark read" else "Mark unread",
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InboxMessageViewer(
    uiState: InboxUiState,
    remoteImageLoader: InboxRemoteImageLoader,
    avatarLoader: InboxSenderAvatarLoader,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onReply: (MailSummary) -> Unit,
    onReplyAll: (MailSummary) -> Unit,
    onForward: (MailSummary) -> Unit,
    onArchive: (String) -> Unit,
    onTrash: (String) -> Unit,
    onRestore: (String) -> Unit,
    onToggleStar: (String) -> Unit,
    onToggleRead: () -> Unit,
    onDownloadAttachment: (String, MailAttachment) -> Unit,
    onShowImages: (String) -> Unit,
    onOpenLink: (String) -> Unit,
    onRetryLoad: () -> Unit,
    onAskAlpha: (MailSummary) -> Unit,
) {
    val activeSummary = uiState.activeSummary
    val inTrash = uiState.folder == MailFolder.TRASH || activeSummary?.labels?.contains("TRASH") == true
    val inArchive = uiState.folder == MailFolder.ARCHIVE

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { InboxSnackbarHost(snackbarHostState) },
        topBar = {
            Column(modifier = Modifier.fillMaxWidth().statusBarsPadding()) {
                TopAppBar(
                    windowInsets = WindowInsets(0, 0, 0, 0),
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        titleContentColor = MaterialTheme.colorScheme.onBackground,
                    ),
                    navigationIcon = {
                        IconButton(onClick = onBack, modifier = Modifier.mailTarget("Back")) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                        }
                    },
                    title = {},
                    actions = {
                        if (activeSummary != null) {
                            if (inTrash || inArchive) {
                                IconButton(
                                    onClick = { onRestore(activeSummary.id) },
                                    modifier = Modifier.mailTarget("Restore to Inbox"),
                                    enabled = !uiState.isOperating,
                                ) {
                                    Icon(
                                        imageVector = if (inTrash) Icons.Outlined.RestoreFromTrash else Icons.Outlined.Unarchive,
                                        contentDescription = "Restore to Inbox",
                                    )
                                }
                            } else {
                                IconButton(onClick = { onArchive(activeSummary.id) }, enabled = !uiState.isOperating) {
                                    Icon(Icons.Outlined.Archive, contentDescription = "Archive")
                                }
                            }
                            IconButton(onClick = { onToggleStar(activeSummary.id) }) {
                                Icon(
                                    imageVector = if (activeSummary.isStarred) Icons.Rounded.Star else Icons.Outlined.StarBorder,
                                    contentDescription = if (activeSummary.isStarred) "Unstar" else "Star",
                                    tint = if (activeSummary.isStarred) AlphaTheme.colors.warn else MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            InboxReadToggle(uiState, onToggleRead)
                            if (!inTrash) {
                                IconButton(onClick = { onTrash(activeSummary.id) }, enabled = !uiState.isOperating) {
                                    Icon(Icons.Outlined.Delete, contentDescription = "Trash")
                                }
                            }
                        }
                    },
                )
            }
        },
        bottomBar = {
            if (activeSummary != null) {
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(bottom = INBOX_DOCK_CLEARANCE),
                ) {
                    Column {
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = { onReply(activeSummary) },
                                shape = CircleShape,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = AlphaBrandBlue,
                                    contentColor = Color.White,
                                ),
                                modifier = Modifier.mailTarget("Reply").weight(1f),
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.Reply, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(5.dp))
                                Text("Reply", maxLines = 1, softWrap = false)
                            }
                            FilledTonalButton(
                                onClick = { onReplyAll(activeSummary) },
                                shape = CircleShape,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                modifier = Modifier.mailTarget("Reply all").weight(1f),
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.ReplyAll, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(5.dp))
                                Text("Reply all", maxLines = 1, softWrap = false)
                            }
                            OutlinedButton(
                                onClick = { onForward(activeSummary) },
                                shape = CircleShape,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                modifier = Modifier.mailTarget("Forward").weight(1f),
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.Forward, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(5.dp))
                                Text("Forward", maxLines = 1, softWrap = false)
                            }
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
                    color = AlphaBrandBlue,
                )
            }

            val selected = uiState.threadMessages.indexOfFirst { it.summary.id == uiState.selectedMessageId }
            val reader = key(uiState.selectedMessageId, selected) {
                rememberLazyListState(initialFirstVisibleItemIndex = if (selected > 0) selected + 1 else 0)
            }
            LazyColumn(
                state = reader,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (activeSummary != null) {
                    item(key = "subject-header") {
                        Text(
                            text = remember(activeSummary.subject) {
                                MailTextUtils.decodeHtmlEntities(activeSummary.subject)
                            },
                            fontFamily = FontFamily.Default,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 20.sp,
                            lineHeight = 26.sp,
                            letterSpacing = (-0.2).sp,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                }
                items(uiState.threadMessages, key = { it.summary.id }) { msg ->
                    MessageBodySection(
                        msg = msg,
                        selected = !uiState.isLoadingThread && activeSummary === msg.summary && !msg.previewOnly,
                        loadRemoteImages = uiState.canLoadMessageImages(msg),
                        allowRemoteAvatars = uiState.loadRemoteImages,
                        downloadingAttachmentKey = uiState.downloadingAttachmentKey,
                        remoteImageLoader = remoteImageLoader,
                        avatarLoader = avatarLoader,
                        onShowImages = { onShowImages(msg.summary.id) },
                        onOpenLink = onOpenLink,
                        onDownloadAttachment = { att -> onDownloadAttachment(msg.summary.id, att) },
                    )
                    if (msg.summary.id == uiState.selectedMessageId && msg.summary.draftId == null) {
                        TextButton(
                            enabled = !uiState.isLoadingThread && !uiState.isOperating &&
                                uiState.connectionStatus == InboxConnectionStatus.CONNECTED,
                            onClick = { onAskAlpha(msg.summary) },
                        ) { Text("Ask Alpha about this email") }
                    }
                }
                if (uiState.threadMessages.isEmpty() && activeSummary != null) {
                    item(key = "message-preview-fallback") {
                        MessageLoadingPreviewSection(
                            summary = activeSummary,
                            avatarLoader = avatarLoader,
                            allowRemoteAvatars = uiState.loadRemoteImages,
                            isLoading = uiState.isLoadingThread,
                            onRetry = onRetryLoad,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageSenderHeader(
    from: String,
    receivedAt: String,
    to: List<String>,
    avatarLoader: InboxSenderAvatarLoader,
    allowRemoteAvatars: Boolean,
    cc: List<String> = emptyList(),
) {
    val senderName = remember(from) {
        MailTextUtils.decodeHtmlEntities(MailTextUtils.senderDisplayName(from))
    }
    val dateLabel = remember(receivedAt) {
        MailTextUtils.formatFullTimestamp(receivedAt)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        InboxSenderAvatar(
            from = from,
            displayName = senderName,
            size = 38.dp,
            avatarLoader = avatarLoader,
            allowRemoteLogos = allowRemoteAvatars,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = senderName,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = from,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = dateLabel,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
        )
    }

    if (to.isNotEmpty()) {
        Text(
            text = "To ${to.joinToString(", ")}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (cc.isNotEmpty()) {
        Text(
            text = "Cc ${cc.joinToString(", ")}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
}

@Composable
private fun MessageLoadingPreviewSection(
    summary: MailSummary,
    avatarLoader: InboxSenderAvatarLoader,
    allowRemoteAvatars: Boolean,
    isLoading: Boolean,
    onRetry: () -> Unit,
) {
    val decodedSnippet = remember(summary.snippet) {
        MailTextUtils.decodeHtmlEntities(summary.snippet)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MessageSenderHeader(
            from = summary.from,
            receivedAt = summary.receivedAt,
            to = summary.to,
            avatarLoader = avatarLoader,
            allowRemoteAvatars = allowRemoteAvatars,
            cc = summary.cc,
        )

        if (decodedSnippet.isNotBlank()) {
            Text(
                text = decodedSnippet,
                style = MaterialTheme.typography.bodyLarge,
                lineHeight = 24.sp,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }

        if (isLoading) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(
                    color = AlphaBrandBlue,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "Loading full message…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            OutlinedButton(
                onClick = onRetry,
                shape = CircleShape,
            ) {
                Text("Load full message")
            }
        }
    }
}

private sealed interface MessageBodyRendering {
    data object Parsing : MessageBodyRendering
    data class Rich(val email: ParsedRichEmail) : MessageBodyRendering
    data class Plain(val remoteImages: List<MailRemoteImage>) : MessageBodyRendering
}

@Composable
private fun MessageBodySection(
    msg: MailFullMessage,
    selected: Boolean,
    loadRemoteImages: Boolean,
    allowRemoteAvatars: Boolean,
    downloadingAttachmentKey: String?,
    remoteImageLoader: InboxRemoteImageLoader,
    avatarLoader: InboxSenderAvatarLoader,
    onShowImages: () -> Unit,
    onOpenLink: (String) -> Unit,
    onDownloadAttachment: (MailAttachment) -> Unit,
) {
    val darkTheme = LocalAlphaDarkTheme.current ?: isSystemInDarkTheme()
    val rendering by key(msg.bodyHtml) {
        produceState<MessageBodyRendering>(MessageBodyRendering.Parsing) {
            value = withContext(Dispatchers.Default) {
                InboxRichBodyParser.parse(msg.bodyHtml)?.let(MessageBodyRendering::Rich)
                    ?: MessageBodyRendering.Plain(MailRemoteImageParser.extractRemoteImages(msg.bodyHtml))
            }
        }
    }
    val body = if (selected && rendering != MessageBodyRendering.Parsing) LocalInboxMail.current.body(msg) else Modifier
    val parsedRich = (rendering as? MessageBodyRendering.Rich)?.email
    val fallbackRemoteImages = (rendering as? MessageBodyRendering.Plain)?.remoteImages.orEmpty()

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MessageSenderHeader(
            from = msg.summary.from,
            receivedAt = msg.summary.receivedAt,
            to = msg.summary.to,
            avatarLoader = avatarLoader,
            allowRemoteAvatars = allowRemoteAvatars,
            cc = msg.summary.cc,
        )

        if (parsedRich != null) {
            if (parsedRich.remoteImageCount > 0 && !loadRemoteImages) {
                BlockedRemoteImagesBanner(
                    imageCount = parsedRich.remoteImageCount,
                    onShowImages = onShowImages,
                )
            }
            RichEmailBlocksView(
                modifier = body,
                blocks = parsedRich.blocks,
                loadRemoteImages = loadRemoteImages,
                darkTheme = darkTheme,
                remoteImageLoader = remoteImageLoader,
                onShowImages = onShowImages,
                onOpenLink = onOpenLink,
            )
        } else {
            Text(
                modifier = body,
                text = msg.bodyText.ifBlank { msg.summary.snippet.ifBlank { "(Empty message)" } },
                style = MaterialTheme.typography.bodyLarge,
                lineHeight = 24.sp,
                color = MaterialTheme.colorScheme.onSurface,
            )

            if (fallbackRemoteImages.isNotEmpty()) {
                RemoteImagesSection(
                    images = fallbackRemoteImages,
                    loadRemoteImages = loadRemoteImages,
                    remoteImageLoader = remoteImageLoader,
                    onShowImages = onShowImages,
                )
            }
        }

        if (msg.attachments.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                msg.attachments.forEach { att ->
                    val attKey = "${msg.summary.id}:${att.partId}"
                    val isDownloading = downloadingAttachmentKey == attKey
                    Surface(
                        onClick = { onDownloadAttachment(att) },
                        enabled = downloadingAttachmentKey == null,
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.AttachFile,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = att.name,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = if (isDownloading) "Saving to Files / Downloads…" else MailTextUtils.formatSize(att.sizeBytes),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            if (isDownloading) {
                                CircularProgressIndicator(
                                    color = AlphaBrandBlue,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp),
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Outlined.Download,
                                    contentDescription = "Save ${att.name}",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    }
}

@Composable
private fun BlockedRemoteImagesBanner(
    imageCount: Int,
    onShowImages: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.HideImage,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "$imageCount remote ${if (imageCount == 1) "image" else "images"} hidden",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "Blocked to protect your privacy.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onShowImages) {
                Text("Show images", color = AlphaBrandBlue)
            }
        }
    }
}

@Composable
private fun RichEmailBlocksView(
    modifier: Modifier,
    blocks: List<MailRichBlock>,
    loadRemoteImages: Boolean,
    darkTheme: Boolean,
    remoteImageLoader: InboxRemoteImageLoader,
    onShowImages: () -> Unit,
    onOpenLink: (String) -> Unit,
) {
    val linkColor = if (darkTheme) Color(0xFF8A93FF) else AlphaBrandBlue
    val codeBackground = if (darkTheme) Color(0xFF16161B) else Color(0xFFF1F1F5)
    var reviewedLink by remember(blocks) { mutableStateOf<MailLinkReview?>(null) }
    val onReviewLink = remember<(MailLinkReview) -> Unit> { { link -> reviewedLink = link } }
    reviewedLink?.let { link ->
        LinkReviewDialog(
            link = link,
            onOpen = {
                reviewedLink = null
                onOpenLink(link.url)
            },
            onDismiss = { reviewedLink = null },
        )
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        blocks.forEach { block ->
            when (block) {
                is MailRichBlock.Heading -> {
                    val annotated = remember(block.spans, linkColor, codeBackground, onReviewLink) {
                        buildRichAnnotatedString(block.spans, linkColor, codeBackground, onReviewLink)
                    }
                    val style = when (block.level) {
                        1 -> MaterialTheme.typography.titleLarge
                        2 -> MaterialTheme.typography.titleMedium
                        else -> MaterialTheme.typography.titleSmall
                    }
                    Text(
                        text = annotated,
                        style = style,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                is MailRichBlock.Paragraph -> {
                    val annotated = remember(block.spans, linkColor, codeBackground, onReviewLink) {
                        buildRichAnnotatedString(block.spans, linkColor, codeBackground, onReviewLink)
                    }
                    Text(
                        text = annotated,
                        style = MaterialTheme.typography.bodyLarge,
                        lineHeight = 24.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                is MailRichBlock.Bullet -> {
                    val annotated = remember(block.spans, linkColor, codeBackground, onReviewLink) {
                        buildRichAnnotatedString(block.spans, linkColor, codeBackground, onReviewLink)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            text = "*",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = annotated,
                            style = MaterialTheme.typography.bodyLarge,
                            lineHeight = 24.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                is MailRichBlock.Quote -> {
                    val annotated = remember(block.spans, linkColor, codeBackground, onReviewLink) {
                        buildRichAnnotatedString(block.spans, linkColor, codeBackground, onReviewLink)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(2.5.dp)
                                .heightIn(min = 24.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(MaterialTheme.colorScheme.outlineVariant),
                        )
                        Text(
                            text = annotated,
                            style = MaterialTheme.typography.bodyMedium,
                            lineHeight = 22.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                is MailRichBlock.Divider -> {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                    )
                }
                is MailRichBlock.InlineImage -> {
                    InlineRichImageBlock(
                        block = block,
                        loadRemoteImages = loadRemoteImages,
                        remoteImageLoader = remoteImageLoader,
                        onShowImages = onShowImages,
                    )
                }
            }
        }
    }
}

private data class MailLinkReview(val url: String, val textNamesOtherDestination: Boolean)

@Composable
private fun LinkReviewDialog(
    link: MailLinkReview,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        modifier = Modifier.mailTarget("Open link?", InboxGroup.REVIEW),
        onDismissRequest = onDismiss,
        title = { Text("Open link?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(link.url, style = MaterialTheme.typography.bodyMedium)
                if (link.textNamesOtherDestination) {
                    Text(
                        "The link's text names a different destination.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onOpen) { Text("Open") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private fun buildRichAnnotatedString(
    spans: List<MailInlineSpan>,
    linkColor: Color,
    codeBackground: Color,
    onReviewLink: (MailLinkReview) -> Unit,
): AnnotatedString = buildAnnotatedString {
    var openLinkUrl: String? = null
    for ((index, span) in spans.withIndex()) {
        val style = SpanStyle(
            fontWeight = if (span.bold) FontWeight.SemiBold else null,
            fontStyle = if (span.italic) FontStyle.Italic else null,
            textDecoration = if (span.underline) TextDecoration.Underline else null,
            fontFamily = if (span.code) FontFamily.Monospace else null,
            background = if (span.code) codeBackground else Color.Unspecified,
        )
        val linkUrl = span.linkUrl
        if (openLinkUrl != null && openLinkUrl != linkUrl) {
            pop()
            openLinkUrl = null
        }
        if (linkUrl != null && openLinkUrl == null) {
            val linkText = spans.drop(index).takeWhile { it.linkUrl == linkUrl }.joinToString("") { it.text }
            val review = MailLinkReview(
                url = linkUrl,
                textNamesOtherDestination = InboxRichBodyParser.linkTextNamesOtherDestination(linkText, linkUrl),
            )
            pushLink(
                LinkAnnotation.Clickable(
                    tag = linkUrl,
                    styles = TextLinkStyles(style = SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)),
                    linkInteractionListener = { onReviewLink(review) },
                ),
            )
            openLinkUrl = linkUrl
        }
        pushStyle(style)
        append(span.text)
        pop()
    }
    if (openLinkUrl != null) pop()
}

@Composable
private fun InlineRichImageBlock(
    block: MailRichBlock.InlineImage,
    loadRemoteImages: Boolean,
    remoteImageLoader: InboxRemoteImageLoader,
    onShowImages: () -> Unit,
) {
    when (val source = block.source) {
        is MailImageSource.DataUri -> {
            var bitmap by remember(source.base64Payload) { mutableStateOf<Bitmap?>(null) }
            LaunchedEffect(source.base64Payload) {
                bitmap = remoteImageLoader.decodeBase64Bitmap(source.base64Payload)
            }
            val loaded = bitmap
            if (loaded != null) {
                InlineDecodedImageCard(bitmap = loaded, altText = block.altText)
            }
        }
        is MailImageSource.RemoteHttps -> {
            if (!loadRemoteImages) {
                if (block.altText.isNotBlank()) {
                    Surface(
                        onClick = onShowImages,
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Image,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = block.altText,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            } else {
                RemoteMessageImageItem(
                    image = MailRemoteImage(url = source.url, altText = block.altText),
                    remoteImageLoader = remoteImageLoader,
                )
            }
        }
    }
}

@Composable
private fun InlineDecodedImageCard(
    bitmap: Bitmap,
    altText: String,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = altText.ifBlank { "Inline email image" },
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .clip(RoundedCornerShape(10.dp)),
            )
            if (altText.isNotBlank()) {
                Text(
                    text = altText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun RemoteImagesSection(
    images: List<MailRemoteImage>,
    loadRemoteImages: Boolean,
    remoteImageLoader: InboxRemoteImageLoader,
    onShowImages: () -> Unit,
) {
    if (!loadRemoteImages) {
        BlockedRemoteImagesBanner(
            imageCount = images.size,
            onShowImages = onShowImages,
        )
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
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "Remote images (${images.size})",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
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
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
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
                            .clip(RoundedCornerShape(10.dp)),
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
                            color = AlphaBrandBlue,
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
internal fun InboxComposeView(
    draft: ComposeDraft,
    pendingReplacement: ComposeDraft?,
    unconfirmedSend: String?,
    canReplace: Boolean,
    fromEmail: String?,
    senderChoices: List<GoogleMailAccount>,
    isSending: Boolean,
    canSend: Boolean,
    snackbarHostState: SnackbarHostState,
    onSelectSender: (String) -> Unit,
    onUpdateDraft: ((ComposeDraft) -> ComposeDraft) -> Unit,
    onSend: (String?) -> Unit,
    onClose: () -> Unit,
    onDiscard: ((Boolean) -> Unit)?,
    onConfirmReplaceDraft: () -> Unit,
    onDismissPendingDraft: () -> Unit,
) {
    val savedInGmail = draft.draftId != null || draft.expectedDigest != null
    val ready = onDiscard == null && canSend && !isSending && !savedInGmail && !fromEmail.isNullOrBlank() && draft.toText.isNotBlank()
    if (onDiscard != null && pendingReplacement == null && !isSending) {
        AlertDialog(
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            onDismissRequest = { onDiscard(false) },
            title = { Text("Discard this draft?") },
            text = {
                val detail = when {
                    unconfirmedSend != null -> "This email may already have been sent. Discarding the draft won’t recall it."
                    savedInGmail -> "Your copy in Gmail Drafts will stay there."
                    else -> "This removes the draft from this phone."
                }
                Text(detail, style = MaterialTheme.typography.bodyMedium)
            },
            confirmButton = { TextButton(onClick = { onDiscard(true) }) { Text("Discard") } },
            dismissButton = { TextButton(onClick = { onDiscard(false) }) { Text("Keep") } },
        )
    }
    var reviewAgain by remember(unconfirmedSend, draft, fromEmail, pendingReplacement, ready) { mutableStateOf(false) }
    if (reviewAgain && unconfirmedSend != null && ready && pendingReplacement == null) {
        AlertDialog(
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            onDismissRequest = { reviewAgain = false },
            title = { Text("Send this email again?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("The previous email may already have arrived. Sending again could deliver a duplicate.")
                    Text("From $fromEmail")
                    Text("To ${draft.toText}")
                    if (draft.ccText.isNotBlank()) Text("Cc ${draft.ccText}")
                    if (draft.bccText.isNotBlank()) Text("Bcc ${draft.bccText}")
                    Text(draft.subject)
                    draft.forwardAttachments?.attachments?.forEach { Text(it.name) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    reviewAgain = false
                    onSend(unconfirmedSend)
                }) { Text("Send again") }
            },
            dismissButton = { TextButton(onClick = { reviewAgain = false }) { Text("Cancel") } },
        )
    }
    if (pendingReplacement != null) {
        AlertDialog(
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            onDismissRequest = onDismissPendingDraft,
            title = { Text("Replace unsaved draft?") },
            text = {
                Text(
                    "You have an unsaved email draft open. Keep your current draft or replace it with the new one?",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(onClick = onConfirmReplaceDraft, enabled = canReplace) {
                    Text("Replace draft")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissPendingDraft) {
                    Text("Keep current")
                }
            },
        )
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { InboxSnackbarHost(snackbarHostState) },
        topBar = {
            Column(modifier = Modifier.fillMaxWidth().statusBarsPadding()) {
                TopAppBar(
                    windowInsets = WindowInsets(0, 0, 0, 0),
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        titleContentColor = MaterialTheme.colorScheme.onBackground,
                    ),
                    navigationIcon = {
                        IconButton(onClick = onClose, enabled = !isSending, modifier = Modifier.mailTarget(INBOX_CLOSE_COMPOSE)) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = INBOX_CLOSE_COMPOSE)
                        }
                    },
                    title = {
                        Text(
                            text = draft.mode.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    },
                    actions = {
                        FilledIconButton(
                            onClick = { if (unconfirmedSend == null) onSend(null) else reviewAgain = true },
                            enabled = ready && pendingReplacement == null,
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = AlphaBrandBlue,
                                contentColor = Color.White,
                                disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                            modifier = Modifier
                                .padding(end = 12.dp)
                                .size(42.dp),
                        ) {
                            if (isSending) {
                                CircularProgressIndicator(
                                    color = Color.White,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp),
                                )
                            } else {
                                Icon(
                                    Icons.AutoMirrored.Rounded.Send,
                                    contentDescription = if (unconfirmedSend == null) "Send" else "Review sending again",
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                        }
                    },
                )
            }
        },
    ) { innerPadding ->
        ComposeViewport(innerPadding) { bodyHeight ->
            if (unconfirmedSend != null || savedInGmail) {
                Text(
                    text = if (unconfirmedSend != null) UNCONFIRMED_SEND_NOTICE else SAVED_DRAFT_NOTICE,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (fromEmail.isNullOrBlank()) {
                if (senderChoices.isNotEmpty()) {
                    Column(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Choose an account to send this draft.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        senderChoices.forEach { account ->
                            OutlinedButton(onClick = { onSelectSender(account.connectionId) }) {
                                Text(account.email)
                            }
                        }
                    }
                } else {
                    Text(
                        text = "The sending account is unavailable. Reconnect it to send this draft.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                    )
                }
            } else {
                Text(
                    text = "From $fromEmail",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 20.dp),
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                )
            }
            ComposeInlineField(
                label = "To",
                value = draft.toText,
                placeholder = "Email address",
                onValueChange = { value -> onUpdateDraft { it.copy(toText = value) } },
            )
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 20.dp),
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
            )
            ComposeInlineField(
                label = "Cc",
                value = draft.ccText,
                placeholder = "Optional",
                onValueChange = { value -> onUpdateDraft { it.copy(ccText = value) } },
            )
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 20.dp),
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
            ) {
                if (draft.subject.isEmpty()) {
                    Text(
                        text = "Subject",
                        modifier = Modifier.clearAndSetSemantics {},
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                BasicTextField(
                    value = draft.subject,
                    onValueChange = { value -> onUpdateDraft { it.copy(subject = value) } },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.onSurface),
                    modifier = Modifier.composeField("Subject"),
                )
            }
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 20.dp),
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = INBOX_BODY_PADDING),
            ) {
                if (draft.bodyText.isEmpty()) {
                    Text(
                        text = "Write your message",
                        modifier = Modifier.clearAndSetSemantics {},
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                BasicTextField(
                    value = draft.bodyText,
                    onValueChange = { value -> onUpdateDraft { it.copy(bodyText = value) } },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                        lineHeight = 24.sp,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.onSurface),
                    modifier = Modifier.composeField(INBOX_BODY).height(bodyHeight),
                )
            }
            draft.forwardAttachments?.attachments?.forEach { att ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AttachFile,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = att.name,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = MailTextUtils.formatSize(att.sizeBytes),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(
                        enabled = !isSending,
                        onClick = {
                            onUpdateDraft { current ->
                                val carried = current.forwardAttachments
                                val kept = carried?.attachments.orEmpty().filterNot { it.partId == att.partId }
                                current.copy(forwardAttachments = carried?.takeIf { kept.isNotEmpty() }?.copy(attachments = kept))
                            }
                        },
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = "Remove ${att.name}")
                    }
                }
            }
        }
    }
}

@Composable
private fun ComposeViewport(innerPadding: PaddingValues, content: @Composable (Dp) -> Unit) {
    val density = LocalDensity.current
    val ime = rememberOwnerIme(LocalInboxPlacements.current)
    val imeVisible = ime.getBottom(density) > WindowInsets.navigationBars.getBottom(density)
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)
            .navigationBarsPadding()
            .windowInsetsPadding(ime)
            .padding(bottom = if (imeVisible) 16.dp else INBOX_DOCK_CLEARANCE),
    ) {
        val bodyHeight = (maxHeight - INBOX_BODY_PADDING * 2).coerceIn(48.dp, 240.dp)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            content(bodyHeight)
        }
    }
}

@Composable
private fun Modifier.composeField(label: String) =
    mailTarget(label).fillMaxWidth().ownerTextField(label)

@Composable
private fun ComposeInlineField(
    label: String,
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(34.dp).clearAndSetSemantics {},
        )
        Box(modifier = Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.onSurface),
                modifier = Modifier.composeField(label),
            )
        }
    }
}

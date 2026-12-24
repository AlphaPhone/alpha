package ai.alphacompute.nativeapp.phone

import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import ai.alphacompute.nativeapp.common.screen.screenPlacement
import ai.alphacompute.nativeapp.common.screen.screenRowPositions
import ai.alphacompute.nativeapp.common.screen.showsItem
import ai.alphacompute.nativeapp.common.ui.AlphaBrandBlue
import ai.alphacompute.nativeapp.common.ui.AlphaEntryAction
import ai.alphacompute.nativeapp.common.ui.AlphaEntryField
import ai.alphacompute.nativeapp.common.ui.AlphaEntryHeader
import ai.alphacompute.nativeapp.common.ui.AlphaEntrySheet
import ai.alphacompute.nativeapp.common.ui.AlphaSectionLabel
import ai.alphacompute.nativeapp.common.ui.AlphaSegmentedFilterRail
import ai.alphacompute.nativeapp.common.ui.ContactPhotoAvatar
import ai.alphacompute.nativeapp.common.ui.MaterialPillSearchBar
import ai.alphacompute.nativeapp.common.ui.alphaSheetInsets
import ai.alphacompute.nativeapp.common.ui.rememberAppBarOwnerInsets
import ai.alphacompute.nativeui.theme.LocalAlphaDarkTheme
import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.graphics.Rect
import android.view.View
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material.icons.automirrored.outlined.CallMade
import androidx.compose.material.icons.automirrored.outlined.CallMissed
import androidx.compose.material.icons.automirrored.outlined.CallReceived
import androidx.compose.material.icons.automirrored.outlined.Message
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.Voicemail
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Dialpad
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

@Composable
internal fun PhoneScreen(
    uiState: PhoneUiState,
    onSelectTab: (PhoneTab) -> Unit,
    onSelectRecentsFilter: (RecentsFilter) -> Unit,
    recentsFilters: ScreenPlacements<Unit>,
    onRetryVoicemail: () -> Unit,
    onSearchChange: (String) -> Unit,
    onSearchPillPlaced: (MountedSearchPill, Boolean) -> Unit,
    onToggleExpandRecent: (String) -> Unit,
    onRecentRowDrawn: (MountedRecentRow, DrawnRecentRow?) -> Unit,
    onEnrichRecent: (String) -> Unit,
    onSelectContact: (ContactEntry) -> Unit,
    onContactRowDrawn: (MountedContactRow, Boolean) -> Unit,
    onOpenRecentContact: (RecentContactTarget) -> Unit,
    onRecentContactDrawn: (MountedRecentContact, Boolean) -> Unit,
    onCloseContactDetail: (Long) -> Unit,
    onContactDetailDrawn: (Long, DrawnContactDetail?) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onNewContact: () -> Unit,
    onAddToContacts: (ContactDraftSource) -> Unit,
    onContactDraftSourceDrawn: (MountedContactDraftSource, Boolean) -> Unit,
    onNewContactDraftChange: (Long, NewContactField, String) -> Unit,
    onCloseContactDraft: (Long) -> Unit,
    onSaveContactDraft: (Long) -> Unit,
    onContactDraftDrawn: (DrawnContactDraft) -> Unit,
    onContactDraftRemoved: (MountedContactDraft) -> Unit,
    onDialChar: (String) -> Unit,
    onDialBackspace: () -> Unit,
    onDialClear: () -> Unit,
    onStartCall: (phoneNumber: String, displayName: String?) -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onAnswerCall: () -> Unit = {},
    onChooseLine: (Int) -> Unit = {},
    onEndCall: () -> Unit,
    callLogAsked: Boolean,
    onCallLogAction: (RecentsNotice) -> Unit,
    contactsAsked: Boolean = false,
    onRequestPermissions: () -> Unit = {},
    onTogglePlayVoicemail: (VoicemailEntry) -> Unit = {},
    onSeekVoicemail: (String, Long) -> Unit = { _, _ -> },
    onToggleVoicemailSpeaker: () -> Unit = {},
    onAskDeleteVoicemail: (VoicemailEntry) -> Unit = {},
    onKeepVoicemail: () -> Unit = {},
    onConfirmDeleteVoicemail: (VoicemailEntry) -> Unit = {},
    onOpenBlockedNumbers: () -> Unit = {},
    onCloseBlockedNumbers: () -> Unit = {},
    onBlockedInputChange: (String) -> Unit = {},
    onBlockNumber: (String, String?) -> Unit = { _, _ -> },
    onUnblockNumber: (String) -> Unit = {},
    onDismissStatusMessage: () -> Unit = {},
    onCallMinimized: (Long?) -> Unit = {},
) {
    val call = uiState.activeCall
    var callOverlayMinimized by remember(call?.token) { mutableStateOf(false) }
    val activity = LocalActivity.current
    fun minimizeCall(minimized: Boolean) {
        callOverlayMinimized = minimized
        onCallMinimized(call?.token.takeIf { minimized })
    }

    val hasModalSheet = uiState.contactDetail != null ||
        uiState.newContactDraft != null ||
        uiState.showBlockedNumbersSheet
    val canMinimizeCall = call != null && !callOverlayMinimized
    val canCollapseRecent = !hasModalSheet && uiState.selectedTab == PhoneTab.RECENTS && uiState.expandedRecentId != null
    val canClearSearch = !hasModalSheet && uiState.showsPhoneSearch && uiState.searchQuery.isNotEmpty()

    BackHandler(enabled = canMinimizeCall || canCollapseRecent || canClearSearch) {
        when {
            canMinimizeCall -> if (activity?.isLocked != true) minimizeCall(true)
            canCollapseRecent -> uiState.expandedRecentId?.let(onToggleExpandRecent)
            canClearSearch -> onSearchChange("")
        }
    }

    if (call != null && !callOverlayMinimized) {
        key(call.token) {
            ActiveCallOverlay(
                callState = call,
                onToggleMute = onToggleMute,
                onToggleSpeaker = onToggleSpeaker,
                onNotes = {
                    activity?.afterUnlock {
                        minimizeCall(true)
                        openCallNotes(activity, call.displayName)
                    }
                },
                onAnswerCall = onAnswerCall,
                onChooseLine = onChooseLine,
                onEndCall = onEndCall,
            )
        }
        return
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
                if (call != null) {
                    Surface(
                        color = AlphaBrandBlue,
                        contentColor = Color.White,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { minimizeCall(false) },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Active call \u00B7 ${call.displayName}",
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "Return",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
                val unreadVoicemails = uiState.voicemails.count { !it.isRead }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        tonalElevation = 0.dp,
                        modifier = Modifier.align(Alignment.Center),
                    ) {
                        Row(
                            modifier = Modifier.padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PhoneTabPillItem(
                                selected = uiState.selectedTab == PhoneTab.RECENTS,
                                icon = if (uiState.selectedTab == PhoneTab.RECENTS) Icons.Rounded.Schedule else Icons.Outlined.Schedule,
                                contentDescription = PhoneTab.RECENTS.label,
                                onClick = { onSelectTab(PhoneTab.RECENTS) },
                            )
                            PhoneTabPillItem(
                                selected = uiState.selectedTab == PhoneTab.KEYPAD,
                                icon = Icons.Rounded.Dialpad,
                                contentDescription = PhoneTab.KEYPAD.label,
                                onClick = { onSelectTab(PhoneTab.KEYPAD) },
                            )
                            if (uiState.voicemailReady) {
                                PhoneTabPillItem(
                                    selected = uiState.selectedTab == PhoneTab.VOICEMAIL,
                                    icon = Icons.Outlined.Voicemail,
                                    contentDescription = PhoneTab.VOICEMAIL.label,
                                    showBadge = unreadVoicemails > 0,
                                    onClick = { onSelectTab(PhoneTab.VOICEMAIL) },
                                )
                            }
                            PhoneTabPillItem(
                                selected = uiState.selectedTab == PhoneTab.CONTACTS,
                                icon = if (uiState.selectedTab == PhoneTab.CONTACTS) Icons.Rounded.People else Icons.Outlined.People,
                                contentDescription = PhoneTab.CONTACTS.label,
                                onClick = { onSelectTab(PhoneTab.CONTACTS) },
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.align(Alignment.CenterEnd),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (uiState.selectedTab == PhoneTab.CONTACTS) {
                            IconButton(onClick = onNewContact) {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = NEW_CONTACT_LABEL,
                                    tint = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                        } else if (uiState.selectedTab != PhoneTab.KEYPAD) {
                            IconButton(onClick = onOpenBlockedNumbers) {
                                Icon(
                                    imageVector = Icons.Outlined.Block,
                                    contentDescription = "Blocked numbers",
                                    tint = if (uiState.blockedNumbers.isNotEmpty()) {
                                        MaterialTheme.colorScheme.onBackground
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
                if (uiState.showsPhoneSearch) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                    ) {
                        MaterialPillSearchBar(
                            query = uiState.searchQuery,
                            onQueryChange = onSearchChange,
                            placeholder = PHONE_SEARCH_LABEL,
                            onPlaced = onSearchPillPlaced,
                        )
                    }
                }
                if (uiState.selectedTab == PhoneTab.RECENTS && uiState.recentsSource == PhoneDataSource.SYSTEM_PROVIDER) {
                    AlphaSegmentedFilterRail(
                        items = RecentsFilter.entries,
                        selected = uiState.recentsFilter,
                        labelOf = { it.label },
                        onSelect = onSelectRecentsFilter,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        itemModifier = { Modifier.screenPlacement(recentsFilters, Unit, it.label) },
                    )
                }
                val status = uiState.callNotice ?: uiState.phoneStatusMessage
                if (!status.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = status,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(onClick = onDismissStatusMessage, modifier = Modifier.size(48.dp)) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = "Dismiss status",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        when (uiState.selectedTab) {
            PhoneTab.RECENTS -> RecentsTab(
                recents = uiState.recents,
                contacts = uiState.contacts,
                blockedNumbers = uiState.blockedNumbers,
                searchQuery = uiState.searchQuery,
                recentsSource = uiState.recentsSource,
                recentsFilter = uiState.recentsFilter,
                callLogAsked = callLogAsked,
                onCallLogAction = onCallLogAction,
                expandedRecentId = uiState.expandedRecentId,
                onToggleExpand = { id ->
                    onToggleExpandRecent(id)
                    onEnrichRecent(id)
                },
                onRecentRowDrawn = onRecentRowDrawn,
                canRequestCall = uiState.canRequestCall,
                onCall = onStartCall,
                onOpenContact = onOpenRecentContact,
                onContactDrawn = onRecentContactDrawn,
                onAddContact = onAddToContacts,
                onContactDraftSourceDrawn = onContactDraftSourceDrawn,
                onBlockNumber = onBlockNumber,
                onUnblockNumber = onUnblockNumber,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            )

            PhoneTab.CONTACTS -> ContactsTab(
                contacts = uiState.contacts,
                searchQuery = uiState.searchQuery,
                hasContactsPermission = uiState.permissions.readContacts,
                contactsAsked = contactsAsked,
                onRequestPermissions = onRequestPermissions,
                onContactClick = onSelectContact,
                onContactRowDrawn = onContactRowDrawn,
                canRequestCall = uiState.canRequestCall,
                onQuickCall = { contact -> onStartCall(contact.phoneNumber, contact.name) },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            )

            PhoneTab.KEYPAD -> KeypadTab(
                dialInput = uiState.dialInput,
                contacts = uiState.contacts,
                onDialChar = onDialChar,
                onBackspace = onDialBackspace,
                onClear = onDialClear,
                canRequestCall = uiState.canRequestCall,
                onCall = onStartCall,
                onAddToContacts = onAddToContacts,
                onContactDraftSourceDrawn = onContactDraftSourceDrawn,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            )

            PhoneTab.VOICEMAIL -> VoicemailTab(
                voicemails = uiState.voicemails,
                voicemailSource = uiState.voicemailSource,
                onRetry = onRetryVoicemail,
                playback = uiState.voicemailPlayback,
                blockedNumbers = uiState.blockedNumbers,
                searchQuery = uiState.searchQuery,
                canPlay = uiState.activeCall == null,
                onTogglePlay = onTogglePlayVoicemail,
                onSeek = onSeekVoicemail,
                onToggleSpeaker = onToggleVoicemailSpeaker,
                canRequestCall = uiState.canRequestCall,
                onCall = onStartCall,
                onBlockNumber = onBlockNumber,
                onUnblockNumber = onUnblockNumber,
                onDelete = onAskDeleteVoicemail,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            )
        }
    }

    uiState.contactDetail?.let { detail ->
        val contact = detail.contact
        val isBlocked = PhoneBlockingUtils.isBlocked(contact.phoneNumber, uiState.blockedNumbers)
        ContactDetailBottomSheet(
            detail = detail,
            isBlocked = isBlocked,
            onToggleFavorite = { onToggleFavorite(contact.id) },
            canRequestCall = uiState.canRequestCall,
            onCall = { onStartCall(contact.phoneNumber, contact.name) },
            onToggleBlock = {
                if (isBlocked) {
                    onUnblockNumber(contact.phoneNumber)
                } else {
                    onBlockNumber(contact.phoneNumber, contact.name)
                }
            },
            onDismiss = { onCloseContactDetail(detail.visit) },
            onDrawn = onContactDetailDrawn,
        )
    }

    uiState.pendingVoicemailDelete?.let { voicemail ->
        AlertDialog(
            onDismissRequest = onKeepVoicemail,
            title = { Text("Delete this voicemail?") },
            text = { Text(voicemail.title) },
            confirmButton = { TextButton(onClick = { onConfirmDeleteVoicemail(voicemail) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = onKeepVoicemail) { Text("Keep") } },
        )
    }

    if (uiState.showBlockedNumbersSheet) {
        BlockedNumbersBottomSheet(
            blockedNumbers = uiState.blockedNumbers,
            canUseSystemBlocking = uiState.canUseSystemBlocking,
            inputNumber = uiState.blockedInput,
            onInputChange = onBlockedInputChange,
            onBlockSubmit = { onBlockNumber(uiState.blockedInput, null) },
            onUnblock = onUnblockNumber,
            onDismiss = onCloseBlockedNumbers,
        )
    }

    uiState.newContactDraft?.let { draft ->
        AddContactBottomSheet(
            draft = draft,
            onChange = { field, value -> onNewContactDraftChange(draft.visit, field, value) },
            onDismiss = { onCloseContactDraft(draft.visit) },
            onConfirm = { onSaveContactDraft(draft.visit) },
            onDrawn = onContactDraftDrawn,
            onRemoved = onContactDraftRemoved,
        )
    }
}

@Composable
private fun PhoneTabPillItem(
    selected: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    showBadge: Boolean = false,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (selected) MaterialTheme.colorScheme.onBackground else Color.Transparent,
        tonalElevation = 0.dp,
        modifier = Modifier.size(width = 50.dp, height = 42.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (selected) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(21.dp),
            )
            if (showBadge) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 8.dp, end = 10.dp)
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(AlphaBrandBlue),
                )
            }
        }
    }
}

private fun openSmsComposer(context: Context, phoneNumber: String) {
    val dialable = PhoneDialUriParser.parseDialableNumber(phoneNumber)
    if (dialable.isEmpty()) return
    val intent = Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", dialable, null))
    runCatching { context.startActivity(intent) }
}

internal val Activity.isLocked: Boolean
    get() = getSystemService(KeyguardManager::class.java).isKeyguardLocked

private fun Activity.afterUnlock(action: () -> Unit) {
    if (!isLocked) return action()
    getSystemService(KeyguardManager::class.java).requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
        override fun onDismissSucceeded() = action()
    })
}

private fun openCallNotes(context: Context, callerLabel: String) {
    val subject = "Call with $callerLabel"
    val directNotes = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        setPackage("ai.alphacompute.native.notes")
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_TEXT, "")
    }
    val openedDirect = runCatching {
        context.startActivity(directNotes)
        true
    }.getOrDefault(false)
    if (!openedDirect) {
        val fallback = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, "")
        }
        runCatching { context.startActivity(Intent.createChooser(fallback, "Take call notes")) }
    }
}

@Composable
private fun RecentsTab(
    recents: List<CallLogEntry>,
    contacts: List<ContactEntry>,
    blockedNumbers: List<BlockedNumberEntry>,
    searchQuery: String,
    recentsSource: PhoneDataSource,
    recentsFilter: RecentsFilter,
    callLogAsked: Boolean,
    onCallLogAction: (RecentsNotice) -> Unit,
    expandedRecentId: String?,
    onToggleExpand: (String) -> Unit,
    onRecentRowDrawn: (MountedRecentRow, DrawnRecentRow?) -> Unit,
    canRequestCall: Boolean,
    onCall: (String, String?) -> Unit,
    onOpenContact: (RecentContactTarget) -> Unit,
    onContactDrawn: (MountedRecentContact, Boolean) -> Unit,
    onAddContact: (ContactDraftSource) -> Unit,
    onContactDraftSourceDrawn: (MountedContactDraftSource, Boolean) -> Unit,
    onBlockNumber: (String, String?) -> Unit,
    onUnblockNumber: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val grouped = remember(recents, searchQuery) { recentCallGroups(recents, searchQuery) }
    val notice = recentsNotice(recentsSource, callLogAsked, searchQuery, grouped.isNotEmpty(), recentsFilter)
    val list = rememberLazyListState()

    LazyColumn(
        state = list,
        modifier = modifier,
        contentPadding = PaddingValues(top = 4.dp, bottom = 112.dp),
    ) {
        if (notice != null) {
            item(key = "recents-notice") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 48.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = notice.message,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    notice.action?.let { label ->
                        TextButton(onClick = { onCallLogAction(notice) }) { Text(label) }
                    }
                }
            }
            return@LazyColumn
        }
        grouped.forEach { (group, entries) ->
            item(key = "header-$group") {
                AlphaSectionLabel(text = group)
            }
            items(entries, key = { it.entry.id }) { (entry, position) ->
                val isExpanded = entry.id == expandedRecentId
                val title = entry.recentTitle
                val matchedContact = entry.contactId?.let { id -> contacts.firstOrNull { it.id == id } }
                val isBlocked = PhoneBlockingUtils.isBlocked(entry.phoneNumber, blockedNumbers)
                val geometry = remember(entry.id, position) { RecentRowGeometry() }
                val mount = remember(geometry, list) {
                    MountedRecentRow(
                        entry.id, position,
                        { bottom -> list.showsItem(entry.id) && geometry.headlineVisible(bottom) },
                        geometry::panelDrawn,
                    )
                }
                val transition = remember(mount) { MutableTransitionState(isExpanded) }
                val settled = transition.isIdle && transition.currentState == isExpanded
                val publishRow: () -> Unit = {
                    if (geometry.active && geometry.headline != null) {
                        val panel = if (!settled) null else if (isExpanded) RecentPanel.OPEN else RecentPanel.CLOSED
                        onRecentRowDrawn(mount, DrawnRecentRow(mount, geometry.headlineVisible(), panel, panel != null && geometry.panelDrawn(panel)))
                    }
                }
                DisposableEffect(mount) {
                    onDispose {
                        geometry.active = false
                        onRecentRowDrawn(mount, null)
                    }
                }
                SideEffect {
                    transition.targetState = isExpanded
                    publishRow()
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onToggleExpand(entry.id) }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().onGloballyPositioned {
                            geometry.headline = it
                            publishRow()
                        },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ContactPhotoAvatar(
                            name = title,
                            size = 44.dp,
                            contactId = matchedContact?.numericContactId,
                            photoUri = matchedContact?.photoUri,
                            photoThumbnailUri = matchedContact?.photoThumbnailUri,
                            phoneNumber = entry.phoneNumber,
                        )
                        Spacer(modifier = Modifier.width(14.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = title,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = if (entry.direction == CallDirection.MISSED) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (isBlocked) {
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = MaterialTheme.colorScheme.errorContainer,
                                    ) {
                                        Text(
                                            text = "Blocked",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(2.dp))

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    imageVector = when (entry.direction) {
                                        CallDirection.INCOMING -> Icons.AutoMirrored.Outlined.CallReceived
                                        CallDirection.OUTGOING -> Icons.AutoMirrored.Outlined.CallMade
                                        CallDirection.MISSED -> Icons.AutoMirrored.Outlined.CallMissed
                                        CallDirection.REJECTED, CallDirection.BLOCKED -> Icons.Outlined.Block
                                        CallDirection.VOICEMAIL -> Icons.Outlined.Voicemail
                                    },
                                    contentDescription = entry.direction.name,
                                    tint = when (entry.direction) {
                                        CallDirection.MISSED -> MaterialTheme.colorScheme.error
                                        CallDirection.VOICEMAIL -> MaterialTheme.colorScheme.primary
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    text = entry.recentSubtitle(matchedContact?.labelOf(entry.phoneNumber)),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            entry.agentInsight?.let { insight ->
                                Spacer(modifier = Modifier.height(4.dp))
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                ) {
                                    Text(
                                        text = if (insight.isVoicemailSummary) {
                                            "Voicemail · ${insight.detail}"
                                        } else {
                                            insight.detail
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = if (isExpanded) 3 else 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                    )
                                }
                            }
                        }

                        if (entry.phoneNumber.isNotBlank()) IconButton(enabled = canRequestCall, onClick = { onCall(entry.phoneNumber, entry.displayName) }) {
                            Icon(
                                imageVector = Icons.Outlined.Call,
                                contentDescription = "Call $title",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    AnimatedVisibility(visibleState = transition) {
                        val actions = rememberLazyListState()
                        val contactVisible = { list.showsItem(entry.id) && actions.showsItem("act-contact") }
                        DisposableEffect(mount) {
                            onDispose {
                                geometry.panel = null
                                publishRow()
                            }
                        }
                        LazyRow(
                            state = actions,
                            modifier = Modifier
                                .fillMaxWidth()
                                .onGloballyPositioned {
                                    geometry.panel = it
                                    publishRow()
                                }
                                .padding(top = 10.dp, start = 58.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (entry.phoneNumber.isNotBlank()) item(key = "act-msg") {
                                FilledTonalButton(
                                    onClick = { openSmsComposer(context, entry.phoneNumber) },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Icon(Icons.AutoMirrored.Outlined.Message, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.phone_action_message), style = MaterialTheme.typography.labelLarge)
                                }
                            }
                            if (matchedContact != null) {
                                item(key = "act-contact") {
                                    val target = RecentContactTarget(entry.id, matchedContact.id)
                                    FilledTonalButton(
                                        onClick = { onOpenContact(target) },
                                        modifier = Modifier.mountedPhoneRow(
                                            target, onContactDrawn, ::MountedRecentContact, isExpanded, contactVisible,
                                        ),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    ) {
                                        Icon(Icons.Outlined.Info, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(RECENT_CONTACT_LABEL, style = MaterialTheme.typography.labelLarge)
                                    }
                                }
                            } else if (entry.phoneNumber.isNotBlank()) {
                                item(key = "act-contact") {
                                    val source = ContactDraftSource.Recent(entry.id, entry.phoneNumber)
                                    FilledTonalButton(
                                        onClick = { onAddContact(source) },
                                        modifier = Modifier.mountedPhoneRow(
                                            source, onContactDraftSourceDrawn, ::MountedContactDraftSource, isExpanded, contactVisible,
                                        ),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    ) {
                                        Icon(Icons.Outlined.PersonAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(source.label, style = MaterialTheme.typography.labelLarge)
                                    }
                                }
                            }
                            if (entry.phoneNumber.isNotBlank()) item(key = "act-block") {
                                OutlinedButton(
                                    onClick = {
                                        if (isBlocked) {
                                            onUnblockNumber(entry.phoneNumber)
                                        } else {
                                            onBlockNumber(entry.phoneNumber, entry.displayName)
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Icon(Icons.Outlined.Block, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(if (isBlocked) R.string.phone_action_unblock else R.string.phone_action_block), style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private class RecentRowGeometry {
    var active = true
    var headline: LayoutCoordinates? = null
    var panel: LayoutCoordinates? = null

    fun headlineVisible(bottom: Float = Float.POSITIVE_INFINITY): Boolean = active && headline?.fullyVisible(bottom) == true

    fun panelDrawn(disclosure: RecentPanel, bottom: Float = Float.POSITIVE_INFINITY): Boolean {
        val placed = panel?.takeIf { it.isAttached }
        if (!active || disclosure == RecentPanel.CLOSED) return active && placed == null
        val bounds = placed?.boundsInWindow() ?: return false
        return !bounds.isEmpty && bounds.top < bottom
    }
}

@Composable
private fun ContactsTab(
    contacts: List<ContactEntry>,
    searchQuery: String,
    hasContactsPermission: Boolean,
    contactsAsked: Boolean,
    onRequestPermissions: () -> Unit,
    onContactClick: (ContactEntry) -> Unit,
    onContactRowDrawn: (MountedContactRow, Boolean) -> Unit,
    canRequestCall: Boolean,
    onQuickCall: (ContactEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    val rows = remember(contacts, searchQuery) { positionedContacts(contacts, searchQuery) }
    val list = rememberLazyListState()

    LazyColumn(
        state = list,
        modifier = modifier,
        contentPadding = PaddingValues(top = 4.dp, bottom = 112.dp),
    ) {
        if (!hasContactsPermission && searchQuery.isBlank()) {
            item(key = "contacts-perm-row") {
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
                            text = "Allow Contacts access to show device contacts",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onRequestPermissions) {
                            Text(if (contactsAsked) "Open Settings" else "Allow")
                        }
                    }
                }
            }
        }
        if (rows.favorites.isNotEmpty()) {
            item(key = "favorites-header") {
                AlphaSectionLabel(text = "Favorites")
            }
            item(key = "favorites-row") {
                val favorites = rememberLazyListState()
                LazyRow(
                    state = favorites,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    items(rows.favorites, key = { "fav-${it.contact.id}" }) { entry ->
                        val contact = entry.contact
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .width(68.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { onContactClick(contact) }
                                .mountedContactRow(entry, onContactRowDrawn) {
                                    list.showsItem("favorites-row") && favorites.showsItem("fav-${contact.id}", entry.position.number - 1)
                                }
                                .padding(vertical = 6.dp),
                        ) {
                            ContactPhotoAvatar(
                                name = contact.name,
                                size = 54.dp,
                                contactId = contact.numericContactId,
                                photoUri = contact.photoUri,
                                photoThumbnailUri = contact.photoThumbnailUri,
                                phoneNumber = contact.phoneNumber,
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = contact.name.substringBefore(" "),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            item(key = "favorites-divider") {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                )
            }
        }

        if (rows.alphabetical.isEmpty()) {
            item(key = "contacts-empty") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (searchQuery.isBlank()) "No contacts yet" else "No matching contacts",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        rows.alphabetical.forEach { (letter, sectionContacts) ->
            item(key = "letter-$letter") {
                Text(
                    text = letter.toString(),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                )
            }
            items(sectionContacts, key = { it.contact.id }) { entry ->
                val contact = entry.contact
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onContactClick(contact) }
                        .mountedContactRow(entry, onContactRowDrawn) { list.showsItem(contact.id) }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ContactPhotoAvatar(
                        name = contact.name,
                        size = 42.dp,
                        contactId = contact.numericContactId,
                        photoUri = contact.photoUri,
                        photoThumbnailUri = contact.photoThumbnailUri,
                        phoneNumber = contact.phoneNumber,
                    )
                    Spacer(modifier = Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = contact.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = buildString {
                                append(contact.phoneNumber)
                                contact.role?.let {
                                    append(" · ")
                                    append(it)
                                }
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(enabled = canRequestCall, onClick = { onQuickCall(contact) }) {
                        Icon(
                            imageVector = Icons.Outlined.Call,
                            contentDescription = "Call ${contact.name}",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

private class ContactRowGeometry {
    var bounds: LayoutCoordinates? = null
}

@Composable
private fun Modifier.mountedContactRow(
    source: PositionedContact,
    onDrawn: (MountedContactRow, Boolean) -> Unit,
    current: () -> Boolean,
): Modifier = mountedPhoneRow(source, onDrawn, ::MountedContactRow, source.position.number in screenRowPositions, current)

@Composable
private fun <Source : Any, Mount : Any> Modifier.mountedPhoneRow(
    source: Source,
    onDrawn: (Mount, Boolean) -> Unit,
    mount: (Source, (Float) -> Boolean) -> Mount,
    shown: Boolean = true,
    current: () -> Boolean,
): Modifier {
    if (!shown) return this
    val geometry = remember(source) { ContactRowGeometry() }
    val check = rememberUpdatedState(current)
    val mounted = remember(source) { mount(source) { bottom -> check.value() && geometry.bounds?.fullyVisible(bottom) == true } }
    DisposableEffect(mounted) {
        onDispose {
            geometry.bounds = null
            onDrawn(mounted, false)
        }
    }
    return onGloballyPositioned {
        geometry.bounds = it
        onDrawn(mounted, it.fullyVisible())
    }
}

internal class PortraitKeypad(width: Dp, available: Dp, dock: Dp) {
    private val readoutAndMatch = 132.dp
    private val call = 72.dp
    val gap = ((available - dock - call - 72.dp * 4 - readoutAndMatch * 2) / 6).coerceIn(6.dp, 12.dp)
    private val reserved = dock + readoutAndMatch + call + gap * 5
    val height = available.coerceAtLeast(reserved + 48.dp * 4)
    val diameter = minOf((height - reserved - readoutAndMatch - gap) / 4, width / 3, 72.dp).coerceAtLeast(48.dp)
    private val free = height - dock - call - diameter * 4 - gap * 4
    val bottom = dock + minOf(free / 2, free - readoutAndMatch - gap)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun KeypadTab(
    dialInput: String,
    contacts: List<ContactEntry>,
    onDialChar: (String) -> Unit,
    onBackspace: () -> Unit,
    onClear: () -> Unit,
    canRequestCall: Boolean,
    onCall: (String, String?) -> Unit,
    onAddToContacts: (ContactDraftSource) -> Unit,
    onContactDraftSourceDrawn: (MountedContactDraftSource, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val matches = remember(dialInput, contacts) { T9DialMatcher.matchContacts(dialInput, contacts) }

    val details: @Composable ColumnScope.() -> Unit = {
        val list = rememberLazyListState()
        LazyColumn(
            state = list,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(vertical = 8.dp),
        ) {
            if (dialInput.isNotEmpty() && matches.isEmpty()) {
                item(key = "keypad-add-contact") {
                    val source = ContactDraftSource.Keypad(dialInput)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onAddToContacts(source) }
                            .mountedPhoneRow(source, onContactDraftSourceDrawn, ::MountedContactDraftSource) {
                                list.showsItem("keypad-add-contact")
                            }
                            .padding(horizontal = 10.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.PersonAdd,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = source.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
            items(matches.take(4), key = { "t9-${it.id}" }) { match ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(enabled = canRequestCall) { onCall(match.phoneNumber, match.name) }
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ContactPhotoAvatar(
                        name = match.name,
                        size = 40.dp,
                        contactId = match.numericContactId,
                        photoUri = match.photoUri,
                        photoThumbnailUri = match.photoThumbnailUri,
                        phoneNumber = match.phoneNumber,
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = match.name,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${match.phoneLabel} · ${match.phoneNumber}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        imageVector = Icons.Outlined.Call,
                        contentDescription = "Call ${match.name}",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        // Formatted dialed number readout + backspace.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(60.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(modifier = Modifier.width(44.dp))
            Text(
                text = T9DialMatcher.formatDialNumber(dialInput),
                style = MaterialTheme.typography.displaySmall.copy(fontSize = 30.sp),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 1,
                modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState(), reverseScrolling = true),
            )
            if (dialInput.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .semantics { contentDescription = DIAL_BACKSPACE_LABEL }
                        .combinedClickable(
                            role = Role.Button,
                            onLongClickLabel = "Clear number",
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onBackspace()
                            },
                            onLongClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onClear()
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.Backspace,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Spacer(modifier = Modifier.width(48.dp))
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    }

    val keys: @Composable (Dp, Dp) -> Unit = { diameter, gap ->
        Column(
            verticalArrangement = Arrangement.spacedBy(gap),
            modifier = Modifier.fillMaxWidth(),
        ) {
            keypadRows.forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    row.forEach { key ->
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier
                                .size(diameter)
                                .clip(CircleShape)
                                .combinedClickable(
                                    enabled = dialInput.hasRoomForDialDigit,
                                    onLongClickLabel = if (key.digit == "0") "Enter plus" else null,
                                    role = Role.Button,
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onDialChar(key.digit)
                                    },
                                    onLongClick = if (key.digit == "0") {
                                        {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            onDialChar("+")
                                        }
                                    } else {
                                        null
                                    },
                                ),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxSize(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Text(
                                    text = key.digit,
                                    fontSize = if (diameter < 60.dp) 22.sp else 27.sp,
                                    fontWeight = FontWeight.Normal,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    lineHeight = if (diameter < 60.dp) 23.sp else 28.sp,
                                )
                                if (key.letters.isNotEmpty()) {
                                    Text(
                                        text = key.letters,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        letterSpacing = 1.1.sp,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

    }

    val placeCall: @Composable () -> Unit = {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = CircleShape,
                color = Color(0xFF05C853),
                contentColor = Color.White,
                modifier = Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .clickable(enabled = canRequestCall && dialInput.isNotEmpty(), role = Role.Button) {
                        onCall(dialInput, null)
                    },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Call,
                        contentDescription = "Place call",
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
        }
    }

    BoxWithConstraints(modifier.fillMaxSize().padding(horizontal = 20.dp).navigationBarsPadding()) {
        val insets = rememberAppBarOwnerInsets(PhoneTab.KEYPAD)
        val nav = WindowInsets.navigationBars
        val dock = with(LocalDensity.current) { (insets.getBottom(this) - nav.getBottom(this)).coerceAtLeast(0).toDp() }
        val wide = maxWidth >= 480.dp && maxHeight < 540.dp
        val panel = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
        if (wide) {
            val height = maxOf(maxHeight - dock, 228.dp)
            Row(panel.padding(bottom = dock).height(height), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(bottom = 12.dp)) {
                    details()
                    Spacer(Modifier.height(8.dp))
                    placeCall()
                }
                Column(Modifier.weight(1f)) {
                    keys(((height - 32.dp) / 4).coerceAtMost(72.dp), 8.dp)
                }
            }
        } else {
            val pad = PortraitKeypad(maxWidth, maxHeight, dock)
            Column(panel.height(pad.height)) {
                details()
                Spacer(Modifier.height(pad.gap))
                keys(pad.diameter, pad.gap)
                Spacer(Modifier.height(pad.gap))
                placeCall()
                Spacer(Modifier.height(pad.bottom))
            }
        }
    }
}

private fun LayoutCoordinates.fullyVisible(bottom: Float = Float.POSITIVE_INFINITY): Boolean {
    if (!isAttached) return false
    val bounds = boundsInWindow()
    return !bounds.isEmpty && bounds.bottom <= bottom && bounds.width + 1 >= size.width && bounds.height + 1 >= size.height
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ContactDetailBottomSheet(
    detail: PhoneContactDetail,
    isBlocked: Boolean,
    onToggleFavorite: () -> Unit,
    canRequestCall: Boolean,
    onCall: () -> Unit,
    onToggleBlock: () -> Unit,
    onDismiss: () -> Unit,
    onDrawn: (Long, DrawnContactDetail?) -> Unit,
) {
    val contact = detail.contact
    val context = LocalContext.current
    val geometry = remember(detail.visit) { ContactDetailGeometry() }
    val publish: () -> Unit = {
        if (geometry.mounted) onDrawn(detail.visit, DrawnContactDetail(
            detail.visit, geometry.close?.fullyVisible() == true, geometry.body?.fullyVisible() == true,
        ))
    }
    ModalBottomSheet(
        contentWindowInsets = { alphaSheetInsets() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            DisposableEffect(detail.visit) {
                geometry.mounted = true
                onDispose {
                    geometry.mounted = false
                    onDrawn(detail.visit, null)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(CONTACT_DETAILS_TITLE, style = MaterialTheme.typography.titleMedium)
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.onGloballyPositioned { geometry.close = it; publish() },
                ) {
                    Icon(Icons.Outlined.Close, contentDescription = CLOSE_CONTACT_DETAILS_LABEL)
                }
            }
            ContactPhotoAvatar(
                name = contact.name,
                size = 68.dp,
                contactId = contact.numericContactId,
                photoUri = contact.photoUri,
                photoThumbnailUri = contact.photoThumbnailUri,
                phoneNumber = contact.phoneNumber,
                preferHighRes = true,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = contact.name,
                modifier = Modifier.onGloballyPositioned { geometry.body = it; publish() },
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            contact.role?.let { role ->
                Text(
                    text = role,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(modifier = Modifier.height(18.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilledTonalButton(enabled = canRequestCall, onClick = onCall) {
                    Icon(Icons.Rounded.Call, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.phone_action_call))
                }
                FilledTonalButton(onClick = { openSmsComposer(context, contact.phoneNumber) }) {
                    Icon(Icons.AutoMirrored.Outlined.Message, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.phone_action_message))
                }
                FilledTonalButton(onClick = onToggleFavorite) {
                    Icon(
                        imageVector = if (contact.isFavorite) Icons.Rounded.Star else Icons.Outlined.StarBorder,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(if (contact.isFavorite) R.string.phone_action_starred else R.string.phone_action_star))
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column {
                        Text(
                            text = contact.phoneNumber,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = contact.phoneLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    contact.email?.let { email ->
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                        Column {
                            Text(
                                text = email,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = stringResource(R.string.phone_label_email),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            OutlinedButton(
                onClick = onToggleBlock,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Outlined.Block, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(if (isBlocked) R.string.phone_action_unblock_number else R.string.phone_action_block_number))
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

private class ContactDetailGeometry {
    var mounted = true
    var close: LayoutCoordinates? = null
    var body: LayoutCoordinates? = null
}

@Composable
private fun VoicemailTab(
    voicemails: List<VoicemailEntry>,
    voicemailSource: PhoneDataSource,
    onRetry: () -> Unit,
    playback: VoicemailPlaybackState,
    blockedNumbers: List<BlockedNumberEntry>,
    searchQuery: String,
    canPlay: Boolean,
    onTogglePlay: (VoicemailEntry) -> Unit,
    onSeek: (String, Long) -> Unit,
    onToggleSpeaker: () -> Unit,
    canRequestCall: Boolean,
    onCall: (String, String?) -> Unit,
    onBlockNumber: (String, String?) -> Unit,
    onUnblockNumber: (String) -> Unit,
    onDelete: (VoicemailEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val filtered = remember(voicemails, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) {
            voicemails
        } else {
            voicemails.filter { vm ->
                vm.displayName?.lowercase()?.contains(q) == true ||
                    vm.phoneNumber.lowercase().contains(q) ||
                    vm.transcript?.lowercase()?.contains(q) == true
            }
        }
    }
    val grouped = remember(filtered) { filtered.groupBy { it.groupLabel } }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(top = 4.dp, bottom = 112.dp),
    ) {
        if (voicemailSource == PhoneDataSource.FAILED) {
            item(key = "vm-failed") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 48.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("Couldn’t load voicemail", style = MaterialTheme.typography.bodyLarge)
                    TextButton(onClick = onRetry) { Text("Retry voicemail") }
                }
            }
            return@LazyColumn
        }

        if (grouped.isEmpty()) {
            item(key = "vm-empty") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 56.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Voicemail,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(36.dp),
                    )
                    Text(
                        text = if (searchQuery.isBlank()) "No voicemails" else "No matching voicemails",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        grouped.forEach { (group, itemsInGroup) ->
            item(key = "vm-header-$group") {
                AlphaSectionLabel(text = group)
            }
            items(itemsInGroup, key = { it.id }) { vm ->
                val title = vm.title
                val isBlocked = PhoneBlockingUtils.isBlocked(vm.phoneNumber, blockedNumbers)
                val isActive = playback.voicemailId == vm.id
                val isPlaying = isActive && playback.isPlaying
                val durationMs = if (isActive && playback.durationMs > 0L) {
                    playback.durationMs
                } else {
                    vm.durationSec.coerceAtLeast(1L) * 1000L
                }
                val positionMs = if (isActive) {
                    playback.positionMs.coerceIn(0L, durationMs.coerceAtLeast(1L))
                } else {
                    0L
                }
                val fraction = (positionMs.toFloat() / durationMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (!vm.isRead) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                        } else {
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
                        },
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ContactPhotoAvatar(
                                name = title,
                                size = 42.dp,
                                phoneNumber = vm.phoneNumber,
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    if (!vm.isRead) {
                                        Box(
                                            modifier = Modifier
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.primary),
                                        )
                                    }
                                    Text(
                                        text = title,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = if (!vm.isRead) FontWeight.SemiBold else FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (isBlocked) {
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = MaterialTheme.colorScheme.errorContainer,
                                        ) {
                                            Text(
                                                text = "Blocked",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onErrorContainer,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = "${vm.timeLabel} | ${vm.durationLabel}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(onClick = { onDelete(vm) }, modifier = Modifier.size(34.dp)) {
                                Icon(
                                    imageVector = Icons.Outlined.Delete,
                                    contentDescription = "Delete voicemail",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }

                        if (vm.hasAudioContent) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(CircleShape)
                                        .clickable(enabled = canPlay) { onTogglePlay(vm) },
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                            contentDescription = if (isPlaying) "Pause voicemail" else "Play voicemail",
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Slider(
                                        value = fraction,
                                        onValueChange = { next ->
                                            onSeek(vm.id, (next * durationMs.coerceAtLeast(1L)).toLong())
                                        },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(26.dp),
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            text = PhoneBlockingUtils.formatPlaybackMs(positionMs),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Text(
                                            text = PhoneBlockingUtils.formatPlaybackMs(durationMs),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                IconButton(onClick = onToggleSpeaker, modifier = Modifier.size(34.dp)) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                                        contentDescription = if (playback.speakerOn) "Speaker on" else "Earpiece",
                                        tint = if (playback.speakerOn) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        } else {
                            Text(
                                text = "Audio clip not downloaded on this device.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        if (!vm.transcript.isNullOrBlank()) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = "Transcript",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    Text(
                                        text = vm.transcript,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                        }

                        if (vm.phoneNumber.isNotBlank()) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            item(key = "vm-call") {
                                FilledTonalButton(
                                    enabled = canRequestCall,
                                    onClick = { onCall(vm.phoneNumber, vm.displayName) },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Icon(Icons.Rounded.Call, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.phone_action_call), style = MaterialTheme.typography.labelLarge)
                                }
                            }
                            item(key = "vm-msg") {
                                FilledTonalButton(
                                    onClick = { openSmsComposer(context, vm.phoneNumber) },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Icon(Icons.AutoMirrored.Outlined.Message, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.phone_action_message), style = MaterialTheme.typography.labelLarge)
                                }
                            }
                            item(key = "vm-block") {
                                OutlinedButton(
                                    onClick = {
                                        if (isBlocked) {
                                            onUnblockNumber(vm.phoneNumber)
                                        } else {
                                            onBlockNumber(vm.phoneNumber, vm.displayName)
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Icon(Icons.Outlined.Block, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(if (isBlocked) R.string.phone_action_unblock else R.string.phone_action_block), style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun Modifier.blockedNumbersSheetContent(scrollState: ScrollState): Modifier =
    fillMaxWidth()
        .verticalScroll(scrollState)
        .navigationBarsPadding()
        .padding(horizontal = 20.dp, vertical = 8.dp)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BlockedNumbersBottomSheet(
    blockedNumbers: List<BlockedNumberEntry>,
    canUseSystemBlocking: Boolean,
    inputNumber: String,
    onInputChange: (String) -> Unit,
    onBlockSubmit: () -> Unit,
    onUnblock: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        contentWindowInsets = { alphaSheetInsets() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.blockedNumbersSheetContent(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Blocked numbers",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Outlined.Close, contentDescription = "Close blocked numbers")
                }
            }

            Text(
                text = if (canUseSystemBlocking) {
                    "Android blocks calls only for numbers marked System. Local entries are labels."
                } else {
                    "Local entries label calls. To block calls, set Alpha Phone as the default Phone app and add the number again."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = inputNumber,
                    onValueChange = onInputChange,
                    label = { Text("Phone number") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                FilledTonalButton(
                    onClick = onBlockSubmit,
                    enabled = PhoneBlockingUtils.normalizeDigits(inputNumber).length >= 3,
                ) {
                    Text(stringResource(R.string.phone_action_block))
                }
            }

            if (blockedNumbers.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "No blocked numbers",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(260.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(blockedNumbers, key = { it.id }) { entry ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = entry.phoneNumber,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    val sub = buildString {
                                        if (!entry.label.isNullOrBlank()) {
                                            append(entry.label)
                                            append(" | ")
                                        }
                                        append(
                                            if (entry.source == BlockedNumberSource.SYSTEM) {
                                                "System"
                                            } else {
                                                "Local list"
                                            },
                                        )
                                    }
                                    Text(
                                        text = sub,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                TextButton(onClick = { onUnblock(entry.phoneNumber) }) {
                                    Text(stringResource(R.string.phone_action_unblock))
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun AddContactBottomSheet(
    draft: NewContactDraft,
    onChange: (NewContactField, String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    onDrawn: (DrawnContactDraft) -> Unit,
    onRemoved: (MountedContactDraft) -> Unit,
) {
    val layouts = remember(draft.visit) { mutableMapOf<View, ContactDraftLayout>() }
    fun layoutOf(view: View) = layouts.getOrPut(view) { ContactDraftLayout(draft.visit, view) }
    fun report(layout: ContactDraftLayout) {
        if (layout.attached) onDrawn(layout.drawn(draft))
    }
    AlphaEntrySheet(onDismiss = onDismiss) {
        val view = LocalView.current
        val layout = layoutOf(view)
        DisposableEffect(layout) {
            layout.attached = true
            onDispose {
                layout.attached = false
                layouts.remove(view, layout)
                onRemoved(layout.mount)
            }
        }
        SideEffect { report(layout) }
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AlphaEntryHeader(
                title = NEW_CONTACT_LABEL,
                onCancel = onDismiss,
                cancelLabel = CANCEL_CONTACT_LABEL,
                cancelModifier = Modifier.onGloballyPositioned {
                    layout.cancel.coordinates = it
                    report(layout)
                },
            )
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Column {
                    for (field in NewContactField.entries) {
                        if (field != NewContactField.entries.first()) {
                            HorizontalDivider(Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                        }
                        AlphaEntryField(
                            value = draft.value(field),
                            onValueChange = { onChange(field, it) },
                            label = field.label,
                            keyboardOptions = if (field == NewContactField.PHONE) {
                                KeyboardOptions(keyboardType = KeyboardType.Phone)
                            } else KeyboardOptions.Default,
                            modifier = Modifier.fillMaxWidth().onGloballyPositioned {
                                layout.fields.getValue(field).coordinates = it
                                report(layout)
                            },
                        )
                    }
                }
            }
            AlphaEntryAction(
                label = "Save",
                enabled = draft.name.isNotBlank() && draft.phone.isNotBlank(),
                onClick = onConfirm,
            )
        }
    }
}

private class ContactDraftLayout(visit: Long, view: View) {
    val mount = MountedContactDraft(visit)
    var attached = false
    val fields = NewContactField.entries.associateWith { ContactDraftControlLayout(view) { attached } }
    val cancel = ContactDraftControlLayout(view) { attached }

    fun drawn(draft: NewContactDraft) =
        DrawnContactDraft(mount, draft, fields.mapValues { it.value.mount }, cancel.mount).visible()
}

private class ContactDraftControlLayout(view: View, attached: () -> Boolean) {
    var coordinates: LayoutCoordinates? = null
    val mount = MountedContactDraftControl { attached() && coordinates?.fullyVisibleIn(view) == true }
}

private fun LayoutCoordinates.fullyVisibleIn(view: View): Boolean {
    if (!view.isAttachedToWindow || !view.isShown || !fullyVisible()) return false
    val window = Rect()
    view.getWindowVisibleDisplayFrame(window)
    if (window.isEmpty) return false
    val start = localToScreen(Offset.Zero)
    val end = localToScreen(Offset(size.width.toFloat(), size.height.toFloat()))
    return start.x >= window.left - 1 && start.y >= window.top - 1 &&
        end.x <= window.right + 1 && end.y <= window.bottom + 1
}

@Composable
private fun ActiveCallOverlay(
    callState: ActiveCallState,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onNotes: () -> Unit,
    onAnswerCall: () -> Unit,
    onChooseLine: (Int) -> Unit,
    onEndCall: () -> Unit,
) {
    val darkTheme = LocalAlphaDarkTheme.current ?: isSystemInDarkTheme()
    val answerGreenBg = if (darkTheme) Color(0xFF6DD58C) else Color(0xFF146C2E)
    val answerGreenFg = if (darkTheme) Color(0xFF0A3818) else Color(0xFFFFFFFF)
    val connectedAt = callState.connectedAtMs
    var elapsedSeconds by remember(callState.token, connectedAt) { mutableIntStateOf(0) }
    LaunchedEffect(callState.token, connectedAt) {
        if (connectedAt != null) {
            while (true) {
                elapsedSeconds = ((System.currentTimeMillis() - connectedAt).coerceAtLeast(0L) / 1000L).toInt()
                delay(1000L)
            }
        }
    }
    val statusText = when {
        callState.isIncomingRinging -> "Incoming call"
        callState.isHeld -> "On hold"
        callState.lines.isNotEmpty() -> "Choose a SIM to call from"
        connectedAt == null -> "Calling…"
        else -> {
            val mins = (elapsedSeconds / 60).toString().padStart(2, '0')
            val secs = (elapsedSeconds % 60).toString().padStart(2, '0')
            "$mins:$secs"
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        modifier = Modifier.fillMaxSize(),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .displayCutoutPadding()
                .windowInsetsPadding(rememberAppBarOwnerInsets(callState.token))
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            val sideBySide = maxWidth >= 480.dp && maxHeight < 400.dp
            val compact = maxHeight < 224.dp
            val showLabels = maxHeight >= 148.dp
            val showAvatar = maxHeight >= 400.dp
            val caller: @Composable (Modifier) -> Unit = { panel ->
                Column(
                    modifier = panel.verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
                ) {
                    if (showAvatar) {
                        ContactPhotoAvatar(
                            name = callState.displayName,
                            size = 84.dp,
                            phoneNumber = callState.phoneNumber,
                            preferHighRes = true,
                        )
                    }
                    Text(
                        text = statusText,
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = callState.displayName,
                        textAlign = TextAlign.Center,
                        style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (callState.phoneNumber.isNotBlank() && callState.phoneNumber != callState.displayName) {
                        Text(
                            text = callState.phoneNumber,
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            val actions: @Composable (Modifier) -> Unit = { panel ->
                Column(
                    modifier = panel,
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 20.dp, Alignment.CenterVertically),
                ) {
                    if (callState.lines.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            callState.lines.forEachIndexed { index, line ->
                                FilledTonalButton(onClick = { onChooseLine(index) }, modifier = Modifier.fillMaxWidth()) { Text(line) }
                            }
                        }
                    } else if (!callState.isIncomingRinging) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            CallControl(
                                Icons.Rounded.MicOff, "Mute", showLabels, Modifier.weight(1f),
                                active = callState.isMuted, onClick = onToggleMute,
                            )
                            CallControl(
                                Icons.AutoMirrored.Rounded.VolumeUp, "Speaker", showLabels, Modifier.weight(1f),
                                active = callState.isSpeakerOn, onClick = onToggleSpeaker,
                            )
                            CallControl(
                                Icons.AutoMirrored.Outlined.Message, "Notes", showLabels, Modifier.weight(1f),
                                active = null, onClick = onNotes,
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        val button = Modifier.size(width = 88.dp, height = if (compact) 48.dp else 60.dp)
                        if (callState.isIncomingRinging || callState.isHeld) {
                            FilledIconButton(
                                onClick = onAnswerCall,
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = answerGreenBg,
                                    contentColor = answerGreenFg,
                                ),
                                modifier = button,
                                shape = CircleShape,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Call,
                                    contentDescription = if (callState.isHeld) "Resume call" else "Answer call",
                                    modifier = Modifier.size(28.dp),
                                )
                            }
                        }
                        FilledIconButton(
                            onClick = onEndCall,
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ),
                            modifier = button,
                            shape = CircleShape,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CallEnd,
                                contentDescription = if (callState.isIncomingRinging) "Decline call" else "End call",
                                modifier = Modifier.size(28.dp),
                            )
                        }
                    }
                }
            }
            if (sideBySide) {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    caller(Modifier.weight(1f).fillMaxHeight())
                    actions(Modifier.weight(1f).fillMaxHeight())
                }
            } else {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    caller(Modifier.weight(1f).fillMaxWidth())
                    actions(Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun CallControl(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    showLabel: Boolean,
    modifier: Modifier,
    active: Boolean?,
    onClick: () -> Unit,
) {
    val action = if (active == null) Modifier.clickable(role = Role.Button, onClick = onClick)
    else Modifier.toggleable(value = active, role = Role.Switch) { onClick() }
    Column(
        modifier = modifier.then(action).semantics { contentDescription = label },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(if (showLabel) 56.dp else 48.dp)
                .clip(CircleShape)
                .background(
                    if (active == true) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceContainerHigh,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (active == true) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onSurface,
            )
        }
        if (showLabel) {
            Text(
                text = label,
                modifier = Modifier.clearAndSetSemantics {},
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

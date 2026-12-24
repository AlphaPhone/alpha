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
import ai.alphacompute.nativeapp.chatkit.QrCodeCanvas
import ai.alphacompute.nativeapp.chatkit.QrProvisioningCard
import ai.alphacompute.nativeapp.chatkit.StatusInfoBanner
import ai.alphacompute.nativeapp.chatkit.chatMessageActions
import ai.alphacompute.nativeapp.common.screen.screenPlacement
import ai.alphacompute.nativeapp.common.ui.AlphaBrandBlue
import ai.alphacompute.nativeapp.common.ui.AlphaContactPhotoLoader
import ai.alphacompute.nativeapp.common.ui.AlphaEditorialTitle
import ai.alphacompute.nativeapp.common.ui.AlphaEntryAction
import ai.alphacompute.nativeapp.common.ui.AlphaEntryField
import ai.alphacompute.nativeapp.common.ui.AlphaEntryHeader
import ai.alphacompute.nativeapp.common.ui.AlphaEntrySheet
import ai.alphacompute.nativeapp.common.ui.AlphaSegmentedFilterRail
import ai.alphacompute.nativeapp.common.ui.ContactMonogramAvatar
import ai.alphacompute.nativeapp.common.ui.ContactPhotoQuery
import ai.alphacompute.nativeapp.common.ui.MaterialPillSearchBar
import ai.alphacompute.nativeapp.common.ui.alphaSheetInsets
import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun SignalScreen(
    mounts: SignalScreenMounts,
    uiState: SignalUiState,
    contactPhotoLoader: AlphaContactPhotoLoader? = null,
    onRetryStatus: () -> Unit,
    onSyncFromPhone: () -> Unit,
    onMarkListedRead: () -> Unit,
    onSelectOnboardingChoice: (SignalOnboardingChoice) -> Unit = {},
    onDeviceNameChange: (String) -> Unit,
    onStartLink: () -> Unit,
    onCancelLink: () -> Unit = {},
    onConfirmLink: () -> Unit = {},
    onPollLinkStatus: () -> Unit,
    onRegisterPhoneChange: (String) -> Unit = {},
    onStartRegistration: (String) -> Unit = {},
    onRegisterCaptchaChange: (String) -> Unit = {},
    onSubmitCaptcha: () -> Unit = {},
    onRegisterCodeChange: (String) -> Unit = {},
    onVerifyCode: () -> Unit = {},
    onRegisterDisplayNameChange: (String) -> Unit = {},
    onRegisterPinChange: (String) -> Unit = {},
    onRegisterRegLockChange: (Boolean) -> Unit = {},
    onSaveProfilePin: () -> Unit = {},
    onMigrateMethodChange: (String) -> Unit = {},
    onMigratePhoneChange: (String) -> Unit = {},
    onStartMigration: (String) -> Unit = {},
    onMigratePinChange: (String) -> Unit = {},
    onVerifyMigrationPin: () -> Unit = {},
    onConfirmTransferSas: (Boolean) -> Unit = {},
    onMigratePassphraseChange: (String) -> Unit = {},
    onMigrateBackupPayloadChange: (String) -> Unit = {},
    onImportBackup: () -> Unit = {},
    onFilterChange: (SignalChatFilter) -> Unit,
    onSearchChange: (String) -> Unit,
    onRunSearch: (SignalSearchEdit) -> Unit,
    onOpenChat: (String, String?) -> Unit,
    onCloseChat: () -> Unit,
    onCreateChat: (String, String?) -> Unit = { _, _ -> },
    onCreateGroup: (String, List<String>) -> Unit = { _, _ -> },
    onTogglePin: (SignalChat) -> Unit = {},
    onToggleMute: (SignalChat) -> Unit = {},
    onToggleArchive: (SignalChat) -> Unit = {},
    onRespondRequest: (String, String) -> Unit = { _, _ -> },
    onSetDisappearing: (String, Int) -> Unit = { _, _ -> },
    onLeaveGroup: (String) -> Unit = {},
    onComposerChange: (String) -> Unit,
    onSendMessage: () -> Unit,
    onRequestAiDraft: () -> Unit,
    onOverlayChange: (SignalOverlay?) -> Unit = {},
    onActionTarget: (SignalMessage?) -> Unit = {},
    onPhotoViewerChange: (Boolean) -> Unit,
    onStartReply: (SignalMessage) -> Unit = {},
    onCancelReply: () -> Unit = {},
    onStartEdit: (SignalMessage) -> Unit = {},
    onCancelEdit: () -> Unit = {},
    onRequestDeleteMessage: (SignalMessage) -> Unit = {},
    onDismissDeleteMessage: () -> Unit = {},
    onConfirmDeleteMessage: (Boolean) -> Unit = {},
    onReactToMessage: (String, String) -> Unit = { _, _ -> },
    onPickPhoto: () -> Unit = {},
    onPickFile: () -> Unit = {},
    onRecordVoice: () -> Unit = {},
    onRemovePendingAttachment: (String) -> Unit = {},
    onLoadAttachment: (String) -> Unit = {},
    onSaveAttachment: (SignalAttachment, ByteArray) -> Unit = { _, _ -> },
    onInChatSearchToggle: (Boolean) -> Unit,
    onInChatSearchQueryChange: (String) -> Unit,
    onRunInChatSearch: (SignalSearchEdit) -> Unit,
    onOpenSafetyNumber: (String) -> Unit = {},
    onVerifySafetyNumber: (String) -> Unit = {},
    onCloseSafetyNumber: () -> Unit = {},
    onOpenSettings: (Boolean) -> Unit = {},
    onUnlinkCompanionDevice: (Int) -> Unit = {},
    onUpdatePolicy: (SignalAgentPolicy) -> Unit = {},
    onEditProposal: () -> Unit,
    onApproveProposal: () -> Unit,
    onDeclineProposal: () -> Unit,
    onUnlinkConfirmChange: (Boolean) -> Unit,
    onConfirmUnlink: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    val activeChat = uiState.activeChat
    when {
        uiState.notOffered || uiState.status?.configured == false -> {
            SignalUnavailableScreen(
                title = "Signal unavailable",
                subtitle = "Signal is not configured on this device yet.",
                onRetry = onRetryStatus,
            )
        }
        uiState.status == null && uiState.unreachable -> {
            SignalUnavailableScreen(
                title = "Signal is starting",
                subtitle = uiState.errorBanner ?: "Connecting to Signal…",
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
            SignalOnboardingScreen(
                uiState = uiState,
                onSelectChoice = onSelectOnboardingChoice,
                onDeviceNameChange = onDeviceNameChange,
                onStartLink = onStartLink,
                onCancelLink = onCancelLink,
                onConfirmLink = onConfirmLink,
                onPollLinkStatus = onPollLinkStatus,
                onRegisterPhoneChange = onRegisterPhoneChange,
                onStartRegistration = onStartRegistration,
                onRegisterCaptchaChange = onRegisterCaptchaChange,
                onSubmitCaptcha = onSubmitCaptcha,
                onRegisterCodeChange = onRegisterCodeChange,
                onVerifyCode = onVerifyCode,
                onRegisterDisplayNameChange = onRegisterDisplayNameChange,
                onRegisterPinChange = onRegisterPinChange,
                onRegisterRegLockChange = onRegisterRegLockChange,
                onSaveProfilePin = onSaveProfilePin,
                onMigrateMethodChange = onMigrateMethodChange,
                onMigratePhoneChange = onMigratePhoneChange,
                onStartMigration = onStartMigration,
                onMigratePinChange = onMigratePinChange,
                onVerifyMigrationPin = onVerifyMigrationPin,
                onConfirmTransferSas = onConfirmTransferSas,
                onMigratePassphraseChange = onMigratePassphraseChange,
                onMigrateBackupPayloadChange = onMigrateBackupPayloadChange,
                onImportBackup = onImportBackup,
                onDismissBanner = onDismissBanner,
            )
        }
        activeChat != null -> {
            SignalConversationScreen(
                mounts = mounts,
                chat = activeChat,
                uiState = uiState,
                contactPhotoLoader = contactPhotoLoader,
                onBack = onCloseChat,
                onTogglePin = { onTogglePin(activeChat) },
                onToggleMute = { onToggleMute(activeChat) },
                onToggleArchive = { onToggleArchive(activeChat) },
                onRespondRequest = { decision -> onRespondRequest(activeChat.id, decision) },
                onSetDisappearing = { seconds -> onSetDisappearing(activeChat.id, seconds) },
                onLeaveGroup = { onLeaveGroup(activeChat.id) },
                onOpenSafetyNumber = { onOpenSafetyNumber(activeChat.id) },
                onComposerChange = onComposerChange,
                onSendMessage = onSendMessage,
                onRequestAiDraft = onRequestAiDraft,
                onOverlayChange = onOverlayChange,
                onActionTarget = onActionTarget,
                onPhotoViewerChange = onPhotoViewerChange,
                onStartReply = onStartReply,
                onCancelReply = onCancelReply,
                onStartEdit = onStartEdit,
                onCancelEdit = onCancelEdit,
                onRequestDeleteMessage = onRequestDeleteMessage,
                onReactToMessage = onReactToMessage,
                onPickPhoto = onPickPhoto,
                onPickFile = onPickFile,
                onRecordVoice = onRecordVoice,
                onRemovePendingAttachment = onRemovePendingAttachment,
                onLoadAttachment = onLoadAttachment,
                onSaveAttachment = onSaveAttachment,
                onInChatSearchToggle = onInChatSearchToggle,
                onInChatSearchQueryChange = onInChatSearchQueryChange,
                onRunInChatSearch = onRunInChatSearch,
                onEditProposal = onEditProposal,
                onApproveProposal = onApproveProposal,
                onDeclineProposal = onDeclineProposal,
                onDismissBanner = onDismissBanner,
            )
        }
        else -> {
            SignalChatsListScreen(
                mounts = mounts,
                uiState = uiState,
                contactPhotoLoader = contactPhotoLoader,
                onFilterChange = onFilterChange,
                onSearchChange = onSearchChange,
                onRunSearch = onRunSearch,
                onOpenChat = onOpenChat,
                onOverlayChange = onOverlayChange,
                onCreateChat = onCreateChat,
                onCreateGroup = onCreateGroup,
                onSyncFromPhone = onSyncFromPhone,
                onMarkListedRead = onMarkListedRead,
                onOpenSettings = { onOpenSettings(true) },
                onEditProposal = onEditProposal,
                onRequestUnlink = { onUnlinkConfirmChange(true) },
                onApproveProposal = onApproveProposal,
                onDeclineProposal = onDeclineProposal,
                onDismissBanner = onDismissBanner,
            )
        }
    }

    uiState.safetyNumberSheet?.let { safety ->
        SignalSafetyNumberDialog(
            safety = safety,
            busy = uiState.safetyBusy,
            onVerify = { onVerifySafetyNumber(safety.chatId) },
            onDismiss = onCloseSafetyNumber,
        )
    }

    if (uiState.settingsOpen) {
        SignalSettingsDialog(
            uiState = uiState,
            onUnlinkCompanionDevice = onUnlinkCompanionDevice,
            onUpdatePolicy = onUpdatePolicy,
            onUnlinkThisDevice = {
                onOpenSettings(false)
                onUnlinkConfirmChange(true)
            },
            onDismiss = { onOpenSettings(false) },
        )
    }

    uiState.pendingDeleteMessage?.let { target ->
        AlertDialog(
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            onDismissRequest = onDismissDeleteMessage,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            title = { Text("Delete message?") },
            text = {
                Text(
                    if (target.isOutbound) {
                        "Choose whether to remove this message for everyone in the chat or only on this phone."
                    } else {
                        "Remove this message from this phone?"
                    },
                )
            },
            confirmButton = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (target.isOutbound) {
                        Button(
                            onClick = { onConfirmDeleteMessage(true) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ),
                        ) {
                            Text("Delete for everyone")
                        }
                        OutlinedButton(
                            onClick = { onConfirmDeleteMessage(false) },
                        ) {
                            Text("Delete for me")
                        }
                    } else {
                        Button(
                            onClick = { onConfirmDeleteMessage(false) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ),
                        ) {
                            Text("Delete for me")
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissDeleteMessage) {
                    Text("Cancel")
                }
            },
        )
    }

    if (uiState.unlinkConfirmOpen) {
        AlertDialog(
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            onDismissRequest = { onUnlinkConfirmChange(false) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            title = { Text("Unlink this device?") },
            text = {
                Text("You won't be able to send or receive messages until you link again.")
            },
            confirmButton = {
                Button(
                    onClick = onConfirmUnlink,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text("Unlink")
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
private fun SignalOnboardingScreen(
    uiState: SignalUiState,
    onSelectChoice: (SignalOnboardingChoice) -> Unit,
    onDeviceNameChange: (String) -> Unit,
    onStartLink: () -> Unit,
    onCancelLink: () -> Unit,
    onConfirmLink: () -> Unit,
    onPollLinkStatus: () -> Unit,
    onRegisterPhoneChange: (String) -> Unit,
    onStartRegistration: (String) -> Unit,
    onRegisterCaptchaChange: (String) -> Unit,
    onSubmitCaptcha: () -> Unit,
    onRegisterCodeChange: (String) -> Unit,
    onVerifyCode: () -> Unit,
    onRegisterDisplayNameChange: (String) -> Unit,
    onRegisterPinChange: (String) -> Unit,
    onRegisterRegLockChange: (Boolean) -> Unit,
    onSaveProfilePin: () -> Unit,
    onMigrateMethodChange: (String) -> Unit,
    onMigratePhoneChange: (String) -> Unit,
    onStartMigration: (String) -> Unit,
    onMigratePinChange: (String) -> Unit,
    onVerifyMigrationPin: () -> Unit,
    onConfirmTransferSas: (Boolean) -> Unit,
    onMigratePassphraseChange: (String) -> Unit,
    onMigrateBackupPayloadChange: (String) -> Unit,
    onImportBackup: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    val context = LocalContext.current
    val stage = uiState.status?.parsedStage
    val provisioningUri = uiState.activeProvisioningUri

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(start = 12.dp, end = 8.dp, top = 12.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (uiState.onboardingChoice != SignalOnboardingChoice.HUB) {
                    IconButton(onClick = onCancelLink, enabled = !uiState.linkingBusy) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.width(8.dp))
                }
                AlphaEditorialTitle(
                    text = "Signal",
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onPollLinkStatus) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = "Refresh status",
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
                .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 112.dp)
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

            if (stage == SignalAuthStage.SESSION_EXPIRED) {
                HairlineCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(22.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text("Session expired", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "This device was disconnected from Signal. Link or sign in again to continue.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(
                            onClick = { onSelectChoice(SignalOnboardingChoice.LINK) },
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = AlphaBrandBlue, contentColor = Color.White),
                        ) {
                            Text("Link again")
                        }
                    }
                }
            }

            when {
                stage == SignalAuthStage.LINK_SECONDARY_NAMING || uiState.needsLinkNamingConfirmation -> {
                    HairlineCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(22.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Text("Device linked", style = MaterialTheme.typography.titleLarge)
                            Text(
                                "Confirm a name for this device to finish setup.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedTextField(
                                value = uiState.deviceNameInput,
                                onValueChange = onDeviceNameChange,
                                label = { Text("Device name") },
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
                                    colors = ButtonDefaults.buttonColors(containerColor = AlphaBrandBlue, contentColor = Color.White),
                                ) {
                                    Text(if (uiState.linkingBusy) "Finishing…" else "Finish linking")
                                }
                            }
                        }
                    }
                }
                uiState.onboardingChoice == SignalOnboardingChoice.LINK &&
                    (uiState.isLinkingFlow || uiState.isQrExpired) &&
                    !uiState.hasLinkError &&
                    !provisioningUri.isNullOrBlank() -> {
                    QrProvisioningCard(
                        title = "Link with Signal",
                        subtitle = "Scan with Signal on your phone",
                        uri = provisioningUri,
                        steps = listOf(
                            "1. Open Signal on your phone",
                            "2. Tap Settings > Linked Devices > Link New Device",
                            "3. Scan this QR code",
                        ),
                        statusLabel = if (uiState.isQrExpired) {
                            "QR code expired. Tap New QR for a new code."
                        } else {
                            "Waiting for scan…"
                        },
                        isRefreshing = uiState.linkingBusy,
                        showSpinner = !uiState.isQrExpired,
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
                }
                uiState.onboardingChoice == SignalOnboardingChoice.LINK -> {
                    val failedLink = uiState.hasLinkError || !uiState.errorBanner.isNullOrBlank()
                    HairlineCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(22.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Text(
                                if (failedLink) "Linking failed" else "Link existing account",
                                style = MaterialTheme.typography.titleLarge,
                            )
                            Text(
                                if (failedLink) {
                                    "Device linking did not finish. Generate a new QR code to try again."
                                } else {
                                    "Link this phone to your existing Signal account."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedTextField(
                                value = uiState.deviceNameInput,
                                onValueChange = onDeviceNameChange,
                                label = { Text("Device name") },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                Button(
                                    onClick = onStartLink,
                                    enabled = !uiState.linkingBusy,
                                    shape = RoundedCornerShape(999.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = AlphaBrandBlue, contentColor = Color.White),
                                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                                ) {
                                    if (uiState.linkingBusy) {
                                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                                    } else {
                                        Icon(Icons.Outlined.QrCode2, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(if (failedLink) "New QR" else "Generate QR code")
                                    }
                                }
                            }
                        }
                    }
                }
                uiState.onboardingChoice == SignalOnboardingChoice.REGISTER -> {
                    SignalRegisterCard(
                        uiState = uiState,
                        stage = stage,
                        onPhoneChange = onRegisterPhoneChange,
                        onStartRegistration = onStartRegistration,
                        onCaptchaChange = onRegisterCaptchaChange,
                        onSubmitCaptcha = onSubmitCaptcha,
                        onCodeChange = onRegisterCodeChange,
                        onVerifyCode = onVerifyCode,
                        onDisplayNameChange = onRegisterDisplayNameChange,
                        onPinChange = onRegisterPinChange,
                        onRegLockChange = onRegisterRegLockChange,
                        onSaveProfilePin = onSaveProfilePin,
                    )
                }
                uiState.onboardingChoice == SignalOnboardingChoice.MIGRATE -> {
                    SignalMigrateCard(
                        uiState = uiState,
                        stage = stage,
                        onMethodChange = onMigrateMethodChange,
                        onPhoneChange = onMigratePhoneChange,
                        onStartMigration = onStartMigration,
                        onPinChange = onMigratePinChange,
                        onVerifyPin = onVerifyMigrationPin,
                        onConfirmSas = onConfirmTransferSas,
                        onPassphraseChange = onMigratePassphraseChange,
                        onBackupPayloadChange = onMigrateBackupPayloadChange,
                        onImportBackup = onImportBackup,
                    )
                }
                else -> {
                    SignalOnboardingHub(
                        linkedDeviceOnly = uiState.linkedDeviceOnly,
                        onChooseCreate = { onSelectChoice(SignalOnboardingChoice.REGISTER) },
                        onChooseLink = { onSelectChoice(SignalOnboardingChoice.LINK) },
                        onChooseMigrate = { onSelectChoice(SignalOnboardingChoice.MIGRATE) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SignalOnboardingHub(
    linkedDeviceOnly: Boolean,
    onChooseCreate: () -> Unit,
    onChooseLink: () -> Unit,
    onChooseMigrate: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SignalOnboardingOptionCard(
            title = "Create new account",
            subtitle = if (linkedDeviceOnly) {
                "Create your account on your primary phone, then link this device."
            } else "Register with your phone number",
            enabled = !linkedDeviceOnly,
            icon = Icons.Outlined.PersonAdd,
            onClick = onChooseCreate,
        )
        SignalOnboardingOptionCard(
            title = "Link existing account",
            subtitle = "Link this phone to your existing Signal account.",
            icon = Icons.Outlined.QrCode2,
            onClick = onChooseLink,
        )
        SignalOnboardingOptionCard(
            title = "Transfer or restore",
            subtitle = if (linkedDeviceOnly) {
                "Restore on your primary Signal phone before linking this device."
            } else "Recover with your Signal PIN, transfer from another phone, or import a backup.",
            enabled = !linkedDeviceOnly,
            icon = Icons.Outlined.Restore,
            onClick = onChooseMigrate,
        )
    }
}

@Composable
private fun SignalOnboardingOptionCard(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    HairlineCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) AlphaBrandBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(26.dp),
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SignalRegisterCard(
    uiState: SignalUiState,
    stage: SignalAuthStage?,
    onPhoneChange: (String) -> Unit,
    onStartRegistration: (String) -> Unit,
    onCaptchaChange: (String) -> Unit,
    onSubmitCaptcha: () -> Unit,
    onCodeChange: (String) -> Unit,
    onVerifyCode: () -> Unit,
    onDisplayNameChange: (String) -> Unit,
    onPinChange: (String) -> Unit,
    onRegLockChange: (Boolean) -> Unit,
    onSaveProfilePin: () -> Unit,
) {
    HairlineCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            when (stage) {
                SignalAuthStage.REGISTER_CAPTCHA -> {
                    Text("Complete CAPTCHA", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "Complete verification in your browser and paste the challenge token.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = uiState.registerCaptchaInput,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        onValueChange = onCaptchaChange,
                        label = { Text("CAPTCHA token") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = onSubmitCaptcha,
                        enabled = !uiState.linkingBusy,
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AlphaBrandBlue, contentColor = Color.White),
                    ) {
                        Text(if (uiState.linkingBusy) "Verifying…" else "Continue")
                    }
                }
                SignalAuthStage.REGISTER_VERIFY -> {
                    Text("Enter verification code", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "Enter the 6-digit code sent to ${uiState.registerPhoneInput.ifBlank { "your phone" }}.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = uiState.registerCodeInput,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        onValueChange = onCodeChange,
                        label = { Text("6-digit code") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onVerifyCode,
                            enabled = !uiState.linkingBusy,
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = AlphaBrandBlue, contentColor = Color.White),
                        ) {
                            Text(if (uiState.linkingBusy) "Checking…" else "Verify")
                        }
                        TextButton(onClick = { onStartRegistration("Voice") }, enabled = !uiState.linkingBusy) {
                            Text("Call me instead")
                        }
                    }
                }
                SignalAuthStage.REGISTER_PROFILE_PIN -> {
                    Text("Set up your profile", style = MaterialTheme.typography.titleLarge)
                    OutlinedTextField(
                        value = uiState.registerDisplayNameInput,
                        onValueChange = onDisplayNameChange,
                        label = { Text("Display name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = uiState.registerPinInput,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        onValueChange = onPinChange,
                        label = { Text("Signal PIN") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Registration lock", style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = uiState.registerRegLock, onCheckedChange = onRegLockChange)
                    }
                    Button(
                        onClick = onSaveProfilePin,
                        enabled = !uiState.linkingBusy,
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AlphaBrandBlue, contentColor = Color.White),
                    ) {
                        Text(if (uiState.linkingBusy) "Saving…" else "Finish setup")
                    }
                }
                else -> {
                    Text("Create new account", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "Enter your phone number to receive a verification code.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = uiState.registerPhoneInput,
                        onValueChange = onPhoneChange,
                        label = { Text("Phone number") },
                        placeholder = { Text("+1 415 555 0199") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onStartRegistration("Sms") },
                            enabled = !uiState.linkingBusy,
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = AlphaBrandBlue, contentColor = Color.White),
                        ) {
                            Text(if (uiState.linkingBusy) "Sending…" else "Send SMS code")
                        }
                        OutlinedButton(
                            onClick = { onStartRegistration("Voice") },
                            enabled = !uiState.linkingBusy,
                            shape = RoundedCornerShape(999.dp),
                        ) {
                            Text("Voice call")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SignalMigrateCard(
    uiState: SignalUiState,
    stage: SignalAuthStage?,
    onMethodChange: (String) -> Unit,
    onPhoneChange: (String) -> Unit,
    onStartMigration: (String) -> Unit,
    onPinChange: (String) -> Unit,
    onVerifyPin: () -> Unit,
    onConfirmSas: (Boolean) -> Unit,
    onPassphraseChange: (String) -> Unit,
    onBackupPayloadChange: (String) -> Unit,
    onImportBackup: () -> Unit,
) {
    HairlineCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            when (stage) {
                SignalAuthStage.MIGRATE_SVR_PIN -> {
                    Text("Enter your Signal PIN", style = MaterialTheme.typography.titleLarge)
                    OutlinedTextField(
                        value = uiState.migratePinInput,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        onValueChange = onPinChange,
                        label = { Text("Signal PIN") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = onVerifyPin,
                        enabled = !uiState.linkingBusy,
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AlphaBrandBlue, contentColor = Color.White),
                    ) {
                        Text(if (uiState.linkingBusy) "Restoring…" else "Restore")
                    }
                }
                SignalAuthStage.MIGRATE_DEVICE_TRANSFER -> {
                    Text("Verify transfer code", style = MaterialTheme.typography.titleLarge)
                    val sas = uiState.status?.transferSasCode.orEmpty()
                    uiState.status?.transferUri?.takeIf { it.startsWith("sgnl://transfer?") }?.let { uri ->
                        Text("Scan this code from your previous phone.")
                        QrCodeCanvas(payload = uri, modifier = Modifier.size(200.dp).align(Alignment.CenterHorizontally))
                    }
                    if (sas.isNotBlank()) {
                        Text(
                            text = sas,
                            style = MaterialTheme.typography.headlineMedium,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Center,
                        )
                    }
                    Text(
                        if (sas.isBlank()) "Waiting for a transfer code." else "Confirm that this code matches your other phone.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onConfirmSas(true) },
                            enabled = sas.isNotBlank() && !uiState.linkingBusy,
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = AlphaBrandBlue, contentColor = Color.White),
                        ) {
                            Text("Codes match")
                        }
                        OutlinedButton(onClick = { onConfirmSas(false) }, enabled = !uiState.linkingBusy) {
                            Text("Cancel")
                        }
                    }
                }
                SignalAuthStage.MIGRATE_BACKUP_IMPORT -> {
                    Text("Restore from backup", style = MaterialTheme.typography.titleLarge)
                    OutlinedTextField(
                        value = uiState.migratePassphraseInput,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        onValueChange = onPassphraseChange,
                        label = { Text("30-digit passphrase") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = uiState.migrateBackupPayloadInput,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        onValueChange = onBackupPayloadChange,
                        label = { Text("Backup data") },
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = onImportBackup,
                        enabled = !uiState.linkingBusy,
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AlphaBrandBlue, contentColor = Color.White),
                    ) {
                        Text(if (uiState.linkingBusy) "Restoring…" else "Import backup")
                    }
                }
                else -> {
                    Text("Transfer or restore", style = MaterialTheme.typography.titleLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = uiState.migrateMethod == "Svr2PinRecovery",
                            onClick = { onMethodChange("Svr2PinRecovery") },
                            label = { Text("Signal PIN") },
                        )
                        FilterChip(
                            selected = uiState.migrateMethod == "DirectDeviceTransfer",
                            onClick = { onMethodChange("DirectDeviceTransfer") },
                            label = { Text("Transfer") },
                        )
                        FilterChip(
                            selected = uiState.migrateMethod == "EncryptedBackupImport",
                            onClick = { onMethodChange("EncryptedBackupImport") },
                            label = { Text("Backup") },
                        )
                    }
                    if (uiState.migrateMethod == "Svr2PinRecovery") {
                        OutlinedTextField(
                            value = uiState.migratePhoneInput,
                            onValueChange = onPhoneChange,
                            label = { Text("Phone number") },
                            placeholder = { Text("+1 415 555 0199") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Button(
                        onClick = { onStartMigration(uiState.migrateMethod) },
                        enabled = !uiState.linkingBusy,
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AlphaBrandBlue, contentColor = Color.White),
                    ) {
                        Text(if (uiState.linkingBusy) "Starting…" else "Continue")
                    }
                }
            }
        }
    }
}

@Composable
internal fun SignalMarkListedReadItem(enabled: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(SIGNAL_MARK_LISTED_LABEL) },
        modifier = Modifier.heightIn(min = 48.dp),
        enabled = enabled,
        onClick = onClick,
    )
}

@Composable
private fun SignalChatsListScreen(
    mounts: SignalScreenMounts,
    uiState: SignalUiState,
    contactPhotoLoader: AlphaContactPhotoLoader?,
    onFilterChange: (SignalChatFilter) -> Unit,
    onSearchChange: (String) -> Unit,
    onRunSearch: (SignalSearchEdit) -> Unit,
    onOpenChat: (String, String?) -> Unit,
    onOverlayChange: (SignalOverlay?) -> Unit,
    onCreateChat: (String, String?) -> Unit,
    onCreateGroup: (String, List<String>) -> Unit,
    onSyncFromPhone: () -> Unit,
    onMarkListedRead: () -> Unit,
    onOpenSettings: () -> Unit,
    onEditProposal: () -> Unit,
    onRequestUnlink: () -> Unit,
    onApproveProposal: () -> Unit,
    onDeclineProposal: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    val status = uiState.status
    val chatsById = remember(uiState.chats) { uiState.chats.associateBy { it.id } }
    val unreadChats = remember(uiState.chats) { uiState.chats.count { it.unreadCount > 0 } }
    val visible = remember(uiState.chats, uiState.searchQuery) { uiState.listedChats }
    val listState = rememberLazyListState()
    LaunchedEffect(uiState.statusMessage, uiState.errorBanner) {
        if (uiState.statusMessage == SIGNAL_LISTED_DONE || uiState.errorBanner == SIGNAL_LISTED_FAILED) {
            listState.scrollToItem(0)
        }
    }
    val railFilters = remember(uiState.requestCount) { SignalChatFilter.railFilters(uiState.requestCount) }

    LaunchedEffect(uiState.searchEdit) {
        val edit = uiState.searchEdit ?: return@LaunchedEffect
        delay(250L)
        onRunSearch(edit)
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
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AlphaEditorialTitle(
                        text = "Signal",
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { onOverlayChange(SignalOverlay.NEW_CHAT) }) {
                        Icon(
                            imageVector = Icons.Outlined.Edit,
                            contentDescription = "New chat",
                            tint = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                    Box {
                        IconButton(onClick = { onOverlayChange(SignalOverlay.LIST_OPTIONS) }) {
                            Icon(
                                imageVector = Icons.Rounded.MoreHoriz,
                                contentDescription = "More Signal options",
                                tint = MaterialTheme.colorScheme.onBackground,
                            )
                        }
                        DropdownMenu(
                            expanded = uiState.overlay == SignalOverlay.LIST_OPTIONS,
                            onDismissRequest = { onOverlayChange(null) },
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            DropdownMenuItem(
                                text = { Text(SIGNAL_SYNC_LABEL) },
                                enabled = uiState.canRequestSync,
                                onClick = {
                                    onOverlayChange(null)
                                    onSyncFromPhone()
                                },
                            )
                            SignalMarkListedReadItem(uiState.canMarkListed, onMarkListedRead)
                            DropdownMenuItem(
                                text = {
                                    Text(if (uiState.filter == SignalChatFilter.ARCHIVED) "All chats" else "Archived")
                                },
                                onClick = {
                                    onOverlayChange(null)
                                    onFilterChange(
                                        if (uiState.filter == SignalChatFilter.ARCHIVED) {
                                            SignalChatFilter.ALL
                                        } else {
                                            SignalChatFilter.ARCHIVED
                                        },
                                    )
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(SignalChatFilter.NOTE_TO_SELF.label) },
                                onClick = {
                                    onOverlayChange(null)
                                    onFilterChange(SignalChatFilter.NOTE_TO_SELF)
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Settings") },
                                onClick = {
                                    onOverlayChange(null)
                                    onOpenSettings()
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "Unlink device",
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                },
                                onClick = {
                                    onOverlayChange(null)
                                    onRequestUnlink()
                                },
                            )
                        }
                    }
                }
                if (status != null && !status.websocketConnected) {
                    Text(
                        text = "Reconnecting…",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
                    )
                }
                Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    MaterialPillSearchBar(
                        query = uiState.searchQuery,
                        onQueryChange = onSearchChange,
                        placeholder = SIGNAL_SEARCH_LABEL,
                        onPlaced = mounts::listPlaced,
                    )
                }
                AlphaSegmentedFilterRail(
                    items = railFilters,
                    selected = uiState.filter,
                    labelOf = { it.label },
                    badgeOf = { filter ->
                        when (filter) {
                            SignalChatFilter.UNREAD -> unreadChats
                            SignalChatFilter.REQUESTS -> uiState.requestCount
                            else -> 0
                        }
                    },
                    itemModifier = { Modifier.screenPlacement(mounts.buttons, Unit, it.label) },
                    onSelect = onFilterChange,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
        },
    ) { innerPadding ->
        val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(top = 4.dp, bottom = navBottom + 112.dp),
        ) {
            if (uiState.filter !in railFilters) {
                item(key = "sig-off-rail-hdr") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = if (uiState.filter == SignalChatFilter.ARCHIVED) "Archived chats" else uiState.filter.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(onClick = { onFilterChange(SignalChatFilter.ALL) }) {
                            Text("All chats")
                        }
                    }
                }
            }
            if (uiState.errorBanner == null && !uiState.statusMessage.isNullOrBlank()) {
                item(key = "sig-info") {
                    StatusInfoBanner(message = uiState.statusMessage, isError = false, onDismiss = onDismissBanner)
                }
            }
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
                        recipientLabel = signalPersonLabel(proposal.chatTitle),
                        messageText = proposal.text,
                        busy = uiState.proposalBusy,
                        onEdit = onEditProposal.takeIf { proposal.canEditDraft && uiState.chatsById[proposal.chatId]?.canWrite == true },
                        approveLabel = proposal.approveLabel,
                        onApprove = onApproveProposal,
                        onDecline = onDeclineProposal,
                    )
                }
            }

            if (uiState.searchQuery.isNotBlank() && uiState.searchResults.isNotEmpty()) {
                item(key = "sig-hits-hdr") {
                    Text(
                        text = "Messages (${uiState.searchResults.size})",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                itemsIndexed(uiState.searchResults, key = { _, hit -> "hit-${hit.chatId}-${hit.messageId}" }) { index, hit ->
                    val person = chatsById[hit.chatId]?.let { rememberSignalDisplay(it, status?.aci, contactPhotoLoader) }
                    val title = person?.title ?: signalPersonLabel(hit.chatTitle)
                    ChatListRow(
                        title = title,
                        avatarName = person?.pattern?.let { "$it, result ${index + 1} of ${uiState.searchResults.size}" } ?: title,
                        preview = "${signalPersonLabel(hit.senderName)}: ${hit.text}",
                        timeLabel = ChatTimeFormatter.formatListTimestamp(hit.timestamp),
                        unreadCount = 0,
                        avatarBitmap = person?.avatar,
                        isEncrypted = false,
                        onClick = { onOpenChat(hit.chatId, hit.chatTitle) },
                    )
                }
            }

            if (visible.isEmpty() && uiState.searchResults.isEmpty() && !uiState.loadingChats &&
                !uiState.loadingStatus && uiState.errorBanner.isNullOrBlank() && !uiState.unreachable
            ) {
                item(key = "sig-empty") {
                    if (uiState.searchQuery.isNotBlank()) {
                        EmptyCenterMessage(
                            title = "No matching chats",
                            subtitle = "Try a different name or phone number.",
                            icon = Icons.Rounded.ChatBubbleOutline,
                        )
                    } else if (uiState.filter == SignalChatFilter.ARCHIVED) {
                        EmptyCenterMessage(
                            title = "No archived chats",
                            subtitle = "Archived conversations will appear here.",
                            icon = Icons.Rounded.ChatBubbleOutline,
                        )
                    } else if (uiState.filter != SignalChatFilter.ALL) {
                        EmptyCenterMessage(
                            title = "No chats in this filter",
                            subtitle = "Choose All to see your other chats.",
                            icon = Icons.Rounded.ChatBubbleOutline,
                        )
                    } else {
                        EmptyCenterMessage(
                            title = "No chats on this device",
                            subtitle = "Sync contacts from your phone. Old messages stay on your phone.",
                            icon = Icons.Rounded.ChatBubbleOutline,
                            action = {
                                FilledTonalButton(
                                    onClick = onSyncFromPhone,
                                    enabled = uiState.canRequestSync,
                                    shape = CircleShape,
                                ) {
                                    if (uiState.syncingFromPhone) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                    }
                                    Text(if (uiState.syncingFromPhone) "Syncing…" else SIGNAL_SYNC_LABEL)
                                }
                            },
                        )
                    }
                }
            }

            itemsIndexed(visible, key = { _, chat -> chat.id }) { index, chat ->
                val person = rememberSignalDisplay(chat, status?.aci, contactPhotoLoader)
                ChatListRow(
                    title = person.title,
                    avatarName = person.pattern?.let { "$it, chat ${index + 1} of ${visible.size}" } ?: person.title,
                    preview = chat.lastMessage.orEmpty(),
                    timeLabel = ChatTimeFormatter.formatListTimestamp(chat.lastMessageAt),
                    unreadCount = chat.unreadCount,
                    avatarBitmap = person.avatar,
                    isPinned = chat.pinned,
                    isMuted = chat.muted,
                    isEncrypted = false,
                    onClick = { onOpenChat(chat.id, chat.title) },
                )
            }
        }
    }

    if (uiState.overlay == SignalOverlay.NEW_CHAT) {
        SignalNewChatDialog(
            onDismiss = { onOverlayChange(null) },
            onCreateDirect = { recipient, title ->
                onOverlayChange(null)
                onCreateChat(recipient, title)
            },
            onCreateGroup = { title, members ->
                onOverlayChange(null)
                onCreateGroup(title, members)
            },
        )
    }
}

@Composable
private fun SignalNewChatDialog(
    onDismiss: () -> Unit,
    onCreateDirect: (String, String?) -> Unit,
    onCreateGroup: (String, List<String>) -> Unit,
) {
    var isGroup by remember { mutableStateOf(false) }
    var recipient by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var groupName by remember { mutableStateOf("") }
    var membersRaw by remember { mutableStateOf("") }

    AlphaEntrySheet(onDismiss = onDismiss, secure = true) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AlphaEntryHeader(title = if (isGroup) "New group" else "New chat", onCancel = onDismiss)
            AlphaSegmentedFilterRail(
                items = listOf(false, true),
                selected = isGroup,
                labelOf = { if (it) "Group" else "Direct" },
                onSelect = { isGroup = it },
            )
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Column(Modifier.fillMaxWidth()) {
                    if (isGroup) {
                        AlphaEntryField(value = groupName, onValueChange = { groupName = it }, label = "Group name")
                        HorizontalDivider()
                        AlphaEntryField(
                            value = membersRaw,
                            onValueChange = { membersRaw = it },
                            label = "Members (comma-separated)",
                            multiline = true,
                        )
                    } else {
                        AlphaEntryField(
                            value = recipient,
                            onValueChange = { recipient = it },
                            label = "Phone number or username",
                        )
                        HorizontalDivider()
                        AlphaEntryField(value = name, onValueChange = { name = it }, label = "Name (optional)")
                    }
                }
            }
            AlphaEntryAction(
                label = if (isGroup) "Create" else "Start",
                enabled = if (isGroup) groupName.isNotBlank() else recipient.isNotBlank(),
            ) {
                if (isGroup) {
                    val members = membersRaw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    onCreateGroup(groupName, members)
                } else {
                    onCreateDirect(recipient, name.takeIf { it.isNotBlank() })
                }
            }
        }
    }
}

@Composable
private fun rememberSignalThumbnail(photo: SignalThumbnail?): ImageBitmap? {
    if (photo == null) return null
    return androidx.compose.runtime.key(photo) {
        val result by produceState<ImageBitmap?>(initialValue = null, photo) {
            value = withContext(previewDispatcher) {
                runCatching {
                    val data = java.util.Base64.getDecoder().decode(photo.encoded)
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
                    if (bounds.outWidth == 64 && bounds.outHeight == 64 && bounds.outMimeType == "image/jpeg") {
                        BitmapFactory.decodeByteArray(data, 0, data.size)?.asImageBitmap()
                    } else null
                }.getOrNull()
            }
        }
        result
    }
}

private data class SignalDisplay(val title: String, val avatar: ImageBitmap?, val pattern: String? = null)

@Composable
private fun rememberSignalDisplay(chat: SignalChat, owner: String?, loader: AlphaContactPhotoLoader?): SignalDisplay {
    val contact = rememberSignalContact(chat, loader)
    val title = contact?.name?.takeIf { chat.nameLookupNumber() != null } ?: chat.safeLabel()
    val photo = rememberSignalThumbnail(chat.thumbnail) ?: rememberSignalContactPhoto(contact?.contactId, loader)
    if (photo != null) return SignalDisplay(title, photo)
    val pattern = remember(owner, chat.id, chat.aci, chat.number, chat.type, chat.title) {
        chat.signalPattern(owner)
    } ?: return SignalDisplay(title, null)
    val icon = remember(pattern) {
        val bitmap = createBitmap(96, 96)
        bitmap.eraseColor(pattern.color)
        val canvas = android.graphics.Canvas(bitmap)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE }
        for (y in 0..4) for (x in 0..4) {
            val bit = y * 3 + minOf(x, 4 - x)
            if (pattern.cells and (1 shl bit) != 0) canvas.drawCircle(24f + 12f * x, 24f + 12f * y, 5f, paint)
        }
        bitmap.asImageBitmap()
    }
    return SignalDisplay(title, icon, pattern.description)
}

@Composable
private fun rememberSignalContactPhoto(
    contactId: Long?,
    photoLoader: AlphaContactPhotoLoader?,
): ImageBitmap? {
    val query = remember(contactId) { contactId?.let { ContactPhotoQuery(contactId = it) } }
    val epoch = if (photoLoader != null) {
        photoLoader.cacheEpoch.collectAsState().value
    } else {
        0
    }
    val cachedNow = remember(photoLoader, query, epoch) {
        if (photoLoader != null && query != null) photoLoader.peek(query)?.asImageBitmap() else null
    }
    var loaded by remember(photoLoader, query, epoch) { mutableStateOf(cachedNow) }
    LaunchedEffect(photoLoader, query, epoch) {
        if (photoLoader == null || query == null) {
            loaded = null
            return@LaunchedEffect
        }
        val resolved = photoLoader.load(query)
        if (photoLoader.cacheEpoch.value != epoch) return@LaunchedEffect
        loaded = resolved?.asImageBitmap()
    }
    return loaded
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SignalConversationScreen(
    mounts: SignalScreenMounts,
    chat: SignalChat,
    uiState: SignalUiState,
    contactPhotoLoader: AlphaContactPhotoLoader?,
    onBack: () -> Unit,
    onTogglePin: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleArchive: () -> Unit,
    onRespondRequest: (String) -> Unit,
    onSetDisappearing: (Int) -> Unit,
    onLeaveGroup: () -> Unit,
    onOpenSafetyNumber: () -> Unit,
    onComposerChange: (String) -> Unit,
    onSendMessage: () -> Unit,
    onRequestAiDraft: () -> Unit,
    onOverlayChange: (SignalOverlay?) -> Unit,
    onActionTarget: (SignalMessage?) -> Unit,
    onPhotoViewerChange: (Boolean) -> Unit,
    onStartReply: (SignalMessage) -> Unit,
    onCancelReply: () -> Unit,
    onStartEdit: (SignalMessage) -> Unit,
    onCancelEdit: () -> Unit,
    onRequestDeleteMessage: (SignalMessage) -> Unit,
    onReactToMessage: (String, String) -> Unit,
    onPickPhoto: () -> Unit,
    onPickFile: () -> Unit,
    onRecordVoice: () -> Unit,
    onRemovePendingAttachment: (String) -> Unit,
    onLoadAttachment: (String) -> Unit,
    onSaveAttachment: (SignalAttachment, ByteArray) -> Unit,
    onInChatSearchToggle: (Boolean) -> Unit,
    onInChatSearchQueryChange: (String) -> Unit,
    onRunInChatSearch: (SignalSearchEdit) -> Unit,
    onEditProposal: () -> Unit,
    onApproveProposal: () -> Unit,
    onDeclineProposal: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    val context = LocalContext.current
    var previewPhoto by remember(chat.id, uiState.status?.aci) { mutableStateOf<Pair<SignalAttachment, ByteArray>?>(null) }
    val listState = rememberLazyListState()

    LaunchedEffect(uiState.messages.size, uiState.messages.lastOrNull()?.id) {
        if (uiState.messages.isNotEmpty()) {
            listState.animateScrollToItem(uiState.messages.lastIndex)
        }
    }

    LaunchedEffect(uiState.inChatSearchEdit) {
        val edit = uiState.inChatSearchEdit ?: return@LaunchedEffect
        delay(250L)
        onRunInChatSearch(edit)
    }

    val person = rememberSignalDisplay(chat, uiState.status?.aci, contactPhotoLoader)
    val displayTitle = person.title
    val headerSubtitle = when {
        chat.typing -> "Typing…"
        chat.isGroup -> if (chat.memberCount > 0) "${chat.memberCount} members" else "Group"
        !chat.number.isNullOrBlank() && chat.number != displayTitle -> chat.number
        else -> null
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
                        IconButton(
                            modifier = Modifier.screenPlacement(mounts.buttons, Unit, SIGNAL_BACK_LABEL),
                            onClick = onBack,
                        ) {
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
                            if (person.avatar != null) {
                                Image(person.avatar, contentDescription = person.pattern, modifier = Modifier.size(34.dp).clip(CircleShape))
                            } else {
                                ContactMonogramAvatar(name = displayTitle, size = 34.dp)
                            }
                            Column {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = displayTitle,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (chat.isSafetyVerified) {
                                        Icon(
                                            imageVector = Icons.Rounded.VerifiedUser,
                                            contentDescription = "Verified",
                                            tint = AlphaBrandBlue,
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }
                                    if (chat.disappearingSeconds > 0) {
                                        Icon(
                                            imageVector = Icons.Outlined.Timer,
                                            contentDescription = "Disappearing messages",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }
                                }
                                if (!headerSubtitle.isNullOrBlank()) {
                                    Text(
                                        text = headerSubtitle,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    },
                    actions = {
                        IconButton(
                            modifier = Modifier.screenPlacement(mounts.buttons, Unit, SIGNAL_CHAT_SEARCH_BUTTON),
                            onClick = { onInChatSearchToggle(!uiState.inChatSearchOpen) },
                        ) {
                            Icon(Icons.Outlined.Search, contentDescription = SIGNAL_CHAT_SEARCH_BUTTON)
                        }
                        Box {
                            IconButton(onClick = { onOverlayChange(SignalOverlay.CHAT_OPTIONS) }) {
                                Icon(Icons.Outlined.MoreVert, contentDescription = "Chat options")
                            }
                            DropdownMenu(expanded = uiState.overlay == SignalOverlay.CHAT_OPTIONS, onDismissRequest = { onOverlayChange(null) }) {
                                DropdownMenuItem(
                                    text = { Text("Disappearing messages (${formatDisappearingDuration(chat.disappearingSeconds)})") },
                                    onClick = {
                                        onOverlayChange(SignalOverlay.DISAPPEARING)
                                    },
                                )
                                if (!chat.isGroup) {
                                    DropdownMenuItem(
                                        text = { Text("Safety number") },
                                        onClick = {
                                            onOverlayChange(null)
                                            onOpenSafetyNumber()
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(if (chat.pinned) "Unpin" else "Pin") },
                                    onClick = {
                                        onOverlayChange(null)
                                        onTogglePin()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(if (chat.muted) "Unmute" else "Mute") },
                                    onClick = {
                                        onOverlayChange(null)
                                        onToggleMute()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(if (chat.archived) "Unarchive" else "Archive") },
                                    onClick = {
                                        onOverlayChange(null)
                                        onToggleArchive()
                                    },
                                )
                                if (chat.isGroup && chat.isMember) {
                                    DropdownMenuItem(
                                        text = { Text("Leave group", color = MaterialTheme.colorScheme.error) },
                                        onClick = {
                                            onOverlayChange(null)
                                            onLeaveGroup()
                                        },
                                    )
                                }
                            }
                        }
                    },
                )
                if (uiState.inChatSearchOpen) {
                    Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                        MaterialPillSearchBar(
                            query = uiState.inChatSearchQuery,
                            onQueryChange = onInChatSearchQueryChange,
                            placeholder = SIGNAL_CHAT_SEARCH_FIELD,
                            onPlaced = mounts::chatPlaced,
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
                uiState.editingMessage?.let { editing ->
                    SignalComposerContextBanner(
                        title = "Editing message",
                        detail = editing.text,
                        busy = uiState.sendingMessage,
                        onClear = onCancelEdit,
                    )
                } ?: uiState.replyingToMessage?.let { replying ->
                    val replySender = when {
                        replying.isOutbound -> "You"
                        chat.isGroup -> uiState.groupSenderLabel(replying)
                        else -> signalPersonLabel(replying.senderName, displayTitle)
                    }
                    SignalComposerContextBanner(
                        title = "Replying to $replySender",
                        detail = replying.previewLabel,
                        busy = false,
                        onClear = onCancelReply,
                    )
                }
                if (uiState.pendingAttachments.isNotEmpty()) {
                    SignalPendingAttachmentsRow(
                        attachments = uiState.pendingAttachments,
                        onRemove = onRemovePendingAttachment,
                    )
                }
                if (uiState.editingMessage == null && uiState.replyingToMessage == null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        IconButton(
                            onClick = onPickPhoto,
                            enabled = !uiState.sendingMessage,
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Image,
                                contentDescription = "Attach photo",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(
                            onClick = onPickFile,
                            enabled = !uiState.sendingMessage,
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.AttachFile,
                                contentDescription = "Attach file",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        if (uiState.canRecordVoice) {
                            TextButton(onClick = onRecordVoice) { Text("Voice") }
                        }
                        Spacer(modifier = Modifier.weight(1f))
                        if (uiState.pendingAttachments.isNotEmpty()) {
                            Text(
                                text = "${uiState.pendingAttachments.size}/${SignalStore.MAX_PENDING_ATTACHMENTS} attached",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(end = 8.dp),
                            )
                        }
                    }
                }
                val placeholder = when {
                    uiState.editingMessage != null -> "Edit message"
                    uiState.pendingAttachments.isNotEmpty() -> SIGNAL_CAPTION_FIELD_LABEL
                    uiState.replyingToMessage != null -> "Reply"
                    else -> SIGNAL_MESSAGE_FIELD_LABEL
                }
                ChatComposerBar(
                    visit = uiState.chatVisit ?: chat.id,
                    fieldModifier = Modifier.screenPlacement(mounts.buttons, Unit, placeholder),
                    value = uiState.composerText,
                    placeholder = placeholder,
                    onValueChange = onComposerChange,
                    onSend = onSendMessage,
                    onRequestAiDraft = onRequestAiDraft.takeIf { uiState.canRequestAiDraft || uiState.draftingReply },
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
            if (chat.isPendingRequest) {
                item(key = "sig-request-banner") {
                    HairlineCard(modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("Message request from ${displayTitle}", style = MaterialTheme.typography.titleSmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { onRespondRequest("accept") },
                                    colors = ButtonDefaults.buttonColors(containerColor = AlphaBrandBlue, contentColor = Color.White),
                                ) {
                                    Text("Accept")
                                }
                                OutlinedButton(onClick = { onRespondRequest("delete") }) {
                                    Text("Delete")
                                }
                                TextButton(onClick = { onRespondRequest("block") }) {
                                    Text("Block", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }
            if (chat.isSafetyChanged) {
                item(key = "sig-safety-banner") {
                    HairlineCard(modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Safety number with ${displayTitle} changed.",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = onOpenSafetyNumber) {
                                Text("Verify")
                            }
                        }
                    }
                }
            }
            uiState.pendingProposal?.takeIf { it.chatId == chat.id }?.let { proposal ->
                item(key = "sig-conv-proposal-${proposal.id}") {
                    PendingProposalCard(
                        heading = proposal.displayActionHeading,
                        recipientLabel = signalPersonLabel(proposal.chatTitle),
                        messageText = proposal.text,
                        busy = uiState.proposalBusy,
                        onEdit = onEditProposal.takeIf { proposal.canEditDraft && uiState.chatsById[proposal.chatId]?.canWrite == true },
                        approveLabel = proposal.approveLabel,
                        onApprove = onApproveProposal,
                        onDecline = onDeclineProposal,
                    )
                }
            }
            if (showSearch) {
                if (uiState.inChatSearchResults.isEmpty()) {
                    item(key = "sh-empty") {
                        EmptyCenterMessage(
                            title = "No matching messages",
                            subtitle = "Try another keyword.",
                            icon = Icons.Outlined.Search,
                        )
                    }
                } else {
                    items(uiState.inChatSearchResults, key = { "sh-${it.messageId}" }) { hit ->
                        val isMe = (!uiState.status?.aci.isNullOrBlank() && hit.senderId == uiState.status?.aci) ||
                            hit.senderName.equals("You", ignoreCase = true)
                        Spacer(modifier = Modifier.height(8.dp))
                        ChatMessageBubble(
                            body = hit.text,
                            fromMe = isMe,
                            senderName = if (isMe) null else signalPersonLabel(hit.senderName),
                            timeLabel = ChatTimeFormatter.formatBubbleTime(hit.timestamp),
                            onOpen = { onInChatSearchToggle(false) },
                        )
                    }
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

                    val resolvedQuote = msg.quote ?: msg.replyTo?.let { refId ->
                        uiState.messages.firstOrNull { it.id == refId }?.let { ref ->
                            SignalQuote(
                                id = ref.id,
                                author = when {
                                    ref.isOutbound -> "You"
                                    chat.isGroup -> uiState.groupSenderLabel(ref)
                                    else -> signalPersonLabel(ref.senderName, displayTitle)
                                },
                                text = ref.previewLabel,
                            )
                        }
                    }
                    SignalMessageBubble(
                        message = msg,
                        quote = resolvedQuote,
                        senderName = if (!msg.isOutbound && chat.isGroup) uiState.groupSenderLabel(msg) else null,
                        timeLabel = ChatTimeFormatter.formatBubbleTime(msg.timestamp),
                        groupedWithPrev = groupedPrev,
                        groupedWithNext = groupedNext,
                        showMeta = !groupedNext,
                        onLongPress = { onActionTarget(msg) },
                        onTapReaction = { emoji -> onReactToMessage(msg.id, emoji) },
                        footerContent = if (msg.isDeleted || msg.attachments.isEmpty()) {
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
                                    onPreviewImage = { att, bytes ->
                                        onPhotoViewerChange(true)
                                        previewPhoto = att to bytes
                                    },
                                    onSaveAttachment = onSaveAttachment,
                                )
                            }
                        },
                    )
                }
            }
        }
    }

    if (uiState.overlay == SignalOverlay.DISAPPEARING) {
        SignalDisappearingTimerDialog(
            currentSeconds = chat.disappearingSeconds,
            onSelect = { sec ->
                onOverlayChange(null)
                onSetDisappearing(sec)
            },
            onDismiss = { onOverlayChange(null) },
        )
    }

    uiState.actionTarget?.takeIf { it in uiState.messages && !it.isDeleted }?.let { target ->
        val quickEmojis = listOf(
            "\uD83D\uDC4D",
            "\u2764\uFE0F",
            "\uD83D\uDE02",
            "\uD83D\uDD25",
            "\uD83D\uDE4F",
            "\uD83D\uDC40",
        )
        ModalBottomSheet(
            contentWindowInsets = { alphaSheetInsets() },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            onDismissRequest = { onActionTarget(null) },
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    quickEmojis.forEach { emoji ->
                        val chosen = target.reactions.any { it.emoji == emoji && it.chosen }
                        Surface(
                            shape = CircleShape,
                            color = if (chosen) AlphaBrandBlue else MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable {
                                    onActionTarget(null)
                                    onReactToMessage(target.id, emoji)
                                },
                        ) {
                            Text(
                                text = emoji,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                ListItem(
                    leadingContent = { Icon(Icons.AutoMirrored.Outlined.Reply, contentDescription = null) },
                    headlineContent = { Text("Reply") },
                    modifier = Modifier.clickable {
                        onActionTarget(null)
                        onStartReply(target)
                    },
                )
                if (target.text.isNotBlank()) {
                    ListItem(
                        leadingContent = { Icon(Icons.Outlined.ContentCopy, contentDescription = null) },
                        headlineContent = { Text("Copy text") },
                        modifier = Modifier.clickable {
                            ChatClipboardHelper.copyText(context, "Signal message", target.text)
                            onActionTarget(null)
                        },
                    )
                }
                if (target.isOutbound) {
                    ListItem(
                        leadingContent = { Icon(Icons.Outlined.Edit, contentDescription = null) },
                        headlineContent = { Text("Edit") },
                        modifier = Modifier.clickable {
                            onActionTarget(null)
                            onStartEdit(target)
                        },
                    )
                }
                ListItem(
                    leadingContent = {
                        Icon(
                            Icons.Outlined.Delete,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                        )
                    },
                    headlineContent = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                    modifier = Modifier.clickable {
                        onActionTarget(null)
                        onRequestDeleteMessage(target)
                    },
                )
            }
        }
    }

    previewPhoto?.let { (att, bytes) ->
        DisposableEffect(Unit) { onDispose { onPhotoViewerChange(false) } }
        if (!uiState.containsAttachment(att, bytes)) {
            LaunchedEffect(att, bytes) { previewPhoto = null }
            return@let
        }
        SignalFullscreenPhotoDialog(
            attachment = att,
            bytes = bytes,
            onSave = { onSaveAttachment(att, bytes) },
            onDismiss = { previewPhoto = null },
        )
    }
}

@Composable
private fun SignalDisappearingTimerDialog(
    currentSeconds: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val options = listOf(0 to "Off", 30 to "30 seconds", 300 to "5 minutes", 3600 to "1 hour", 86400 to "1 day", 604800 to "1 week", 2419200 to "4 weeks")
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        title = { Text("Disappearing messages") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for ((sec, label) in options) {
                    TextButton(onClick = { onSelect(sec) }, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = if (sec == currentSeconds) "$label ✓" else label,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun SignalSafetyNumberDialog(
    safety: SignalSafetyNumber,
    busy: Boolean,
    onVerify: () -> Unit,
    onDismiss: () -> Unit,
) {
    val groups = safety.digitGroups
    AlertDialog(
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        title = { Text("Safety number") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (groups.isNotEmpty()) {
                    groups.chunked(3).forEach { row ->
                        Text(
                            text = row.joinToString("   "),
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                Text(
                    text = if (safety.state.equals("Verified", ignoreCase = true)) {
                        "Verified"
                    } else {
                        "Compare these numbers with your contact to verify."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            if (!safety.state.equals("Verified", ignoreCase = true)) {
                Button(
                    onClick = onVerify,
                    enabled = !busy,
                    colors = ButtonDefaults.buttonColors(containerColor = AlphaBrandBlue, contentColor = Color.White),
                ) {
                    Text(if (busy) "Verifying…" else "Mark as verified")
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun SignalSettingsDialog(
    uiState: SignalUiState,
    onUnlinkCompanionDevice: (Int) -> Unit,
    onUpdatePolicy: (SignalAgentPolicy) -> Unit,
    onUnlinkThisDevice: () -> Unit,
    onDismiss: () -> Unit,
) {
    val policy = uiState.agentPolicy
    var unlink by remember(uiState.linkedDevices) { mutableStateOf<SignalLinkedDevice?>(null) }
    unlink?.let { device ->
        AlertDialog(
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            onDismissRequest = { unlink = null },
            title = { Text("Unlink this companion?") },
            text = { Text(device.name) },
            confirmButton = {
                TextButton(
                    enabled = !uiState.settingsBusy,
                    onClick = {
                        unlink = null
                        onUnlinkCompanionDevice(device.id)
                    },
                ) {
                    Text("Unlink")
                }
            },
            dismissButton = { TextButton(onClick = { unlink = null }) { Text("Cancel") } },
        )
        return
    }
    AlertDialog(
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        title = { Text("Signal settings") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                uiState.status?.number?.takeIf { it.isNotBlank() }?.let { phone ->
                    Text(phone, style = MaterialTheme.typography.bodyMedium)
                    HorizontalDivider()
                }
                uiState.errorBanner?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Text("Ask Alpha", style = MaterialTheme.typography.titleSmall)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        if (policy.mode == "AutoReplyAllowlist") "Auto-reply" else "Ask before sending",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Switch(
                        enabled = uiState.policyReady && !uiState.settingsBusy,
                        checked = policy.mode == "AutoReplyAllowlist",
                        onCheckedChange = { auto ->
                            onUpdatePolicy(policy.copy(mode = if (auto) "AutoReplyAllowlist" else "ProposalOnly"))
                        },
                    )
                }
                if (uiState.linkedDevices.isNotEmpty()) {
                    HorizontalDivider()
                    Text("Linked devices", style = MaterialTheme.typography.titleSmall)
                    for (dev in uiState.linkedDevices) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = if (dev.isCurrent) "${dev.name} (this device)" else dev.name,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            if (!dev.isPrimary && !dev.isCurrent) {
                                TextButton(enabled = !uiState.settingsBusy, onClick = { unlink = dev }) {
                                    Text("Unlink", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
                HorizontalDivider()
                TextButton(enabled = !uiState.settingsBusy, onClick = onUnlinkThisDevice, modifier = Modifier.fillMaxWidth()) {
                    Text("Unlink this device", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

@Composable
private fun SignalFullscreenPhotoDialog(
    attachment: SignalAttachment,
    bytes: ByteArray,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val fullBitmap = rememberSignalPreview(bytes, maxDim = 2048)
    var scale by remember(attachment.id) { mutableFloatStateOf(1f) }
    var offset by remember(attachment.id) { mutableStateOf(Offset.Zero) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            val bitmap = fullBitmap
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = attachment.displayName,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(attachment.id) {
                            detectTapGestures(
                                onDoubleTap = {
                                    if (scale > 1.05f) {
                                        scale = 1f
                                        offset = Offset.Zero
                                    } else {
                                        scale = 2.5f
                                    }
                                },
                            )
                        }
                        .pointerInput(attachment.id) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val nextScale = (scale * zoom).coerceIn(1f, 4f)
                                scale = nextScale
                                offset = if (nextScale <= 1.01f) {
                                    Offset.Zero
                                } else {
                                    offset + pan
                                }
                            }
                        }
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        },
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .background(Color(0xB3000000))
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = "Close photo viewer",
                        tint = Color.White,
                    )
                }
                Text(
                    text = attachment.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onSave,
                    colors = ButtonDefaults.textButtonColors(contentColor = Color.White),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Download,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Save", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SignalMessageBubble(
    message: SignalMessage,
    quote: SignalQuote?,
    senderName: String?,
    timeLabel: String,
    groupedWithPrev: Boolean,
    groupedWithNext: Boolean,
    showMeta: Boolean,
    onLongPress: () -> Unit,
    onTapReaction: (String) -> Unit,
    footerContent: (@Composable () -> Unit)? = null,
) {
    val fromMe = message.isOutbound
    val shape = if (fromMe) {
        RoundedCornerShape(
            topStart = 18.dp,
            topEnd = if (groupedWithPrev) 6.dp else 18.dp,
            bottomStart = 18.dp,
            bottomEnd = if (groupedWithNext) 6.dp else 18.dp,
        )
    } else {
        RoundedCornerShape(
            topStart = if (groupedWithPrev) 6.dp else 18.dp,
            topEnd = 18.dp,
            bottomStart = if (groupedWithNext) 6.dp else 18.dp,
            bottomEnd = 18.dp,
        )
    }
    val bubbleColor = if (fromMe) AlphaInkTokens.AccentElectric else MaterialTheme.colorScheme.surfaceContainerHigh
    val contentColor = if (fromMe) Color.White else MaterialTheme.colorScheme.onSurface
    val mutedColor = if (fromMe) Color.White.copy(alpha = 0.78f) else MaterialTheme.colorScheme.onSurfaceVariant

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (fromMe) Alignment.End else Alignment.Start,
    ) {
        if (!fromMe && !senderName.isNullOrBlank() && !groupedWithPrev) {
            Text(
                text = senderName,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 6.dp, bottom = 3.dp),
            )
        }
        Surface(
            shape = shape,
            color = bubbleColor,
            contentColor = contentColor,
            modifier = Modifier
                .widthIn(max = 304.dp)
                .clip(shape)
                .chatMessageActions(if (message.isDeleted) null else onLongPress),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (quote != null && !message.isDeleted) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min)
                            .clip(RoundedCornerShape(8.dp))
                            .background(contentColor.copy(alpha = 0.1f))
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(2.dp)
                                .fillMaxHeight()
                                .background(contentColor),
                        )
                        Column {
                            Text(
                                text = signalPersonLabel(quote.author),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = contentColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = quote.text,
                                style = MaterialTheme.typography.bodySmall,
                                color = mutedColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                val body = when {
                    message.isDeleted && message.isOutbound -> "You deleted this message."
                    message.isDeleted -> "This message was deleted."
                    else -> message.text.ifBlank { message.previewLabel }
                }
                if (body.isNotBlank()) {
                    Text(
                        text = body,
                        style = MaterialTheme.typography.bodyLarge,
                        fontStyle = if (message.isDeleted) FontStyle.Italic else FontStyle.Normal,
                        color = if (message.isDeleted) mutedColor else contentColor,
                    )
                }
                if (footerContent != null) {
                    footerContent()
                }
                if (!message.isDeleted && message.reactions.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(top = 2.dp),
                    ) {
                        message.reactions.forEach { reaction ->
                            Surface(
                                shape = CircleShape,
                                color = if (reaction.chosen) contentColor.copy(alpha = 0.24f) else contentColor.copy(alpha = 0.12f),
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable { onTapReaction(reaction.emoji) },
                            ) {
                                Text(
                                    text = "${reaction.emoji} ${reaction.count}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = contentColor,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
        val metaParts = listOfNotNull(
            timeLabel.takeIf { it.isNotBlank() },
            if (message.edited && !message.isDeleted) "edited" else null,
            if (fromMe && !message.isDeleted) message.receiptIndicator else null,
        )
        if (showMeta && metaParts.isNotEmpty()) {
            Text(
                text = metaParts.joinToString(" | "),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp, start = 6.dp, end = 6.dp),
            )
        }
    }
}

@Composable
private fun SignalComposerContextBanner(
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
private fun SignalPendingAttachmentsRow(
    attachments: List<PendingSignalAttachment>,
    onRemove: (String) -> Unit,
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(attachments, key = { it.localId }) { item ->
            val preview = rememberSignalPreview(if (item.isImage) item.bytes else null, maxDim = 256)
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
                    val thumb = preview
                    if (thumb != null) {
                        Image(
                            bitmap = thumb,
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
    onPreviewImage: (SignalAttachment, ByteArray) -> Unit,
    onSaveAttachment: (SignalAttachment, ByteArray) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (att in attachments) {
            val payload = payloads[att.id]
            val loading = loadingIds.contains(att.id)
            val error = errors[att.id]

            if (att.isImage) {
                LaunchedEffect(att.id) {
                    if (payload == null && !loading && error == null &&
                        (att.sizeBytes == 0 || att.sizeBytes in 1..SignalStore.AUTO_LOAD_IMAGE_MAX_BYTES)
                    ) {
                        onLoadAttachment(att.id)
                    }
                }
                val decoded = rememberSignalPreview(payload?.bytes, maxDim = 960)
                if (decoded != null && payload != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Image(
                            bitmap = decoded,
                            contentDescription = att.displayName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 120.dp, max = 240.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onPreviewImage(att, payload.bytes) },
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
                                ).joinToString(" · "),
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
                            if (payload != null) onPreviewImage(att, payload.bytes) else onLoadAttachment(att.id)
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
                    text = if (att.isVoiceMessage) "Voice message" else att.displayName,
                    style = MaterialTheme.typography.labelLarge,
                    color = fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val detail = error ?: listOfNotNull(
                    formatSignalAttachmentSize(att.sizeBytes).takeIf { it.isNotBlank() },
                    if (downloaded) "Tap to save" else "Tap to download",
                ).joinToString(" · ")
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

private val previewDispatcher = Dispatchers.Default.limitedParallelism(2)

@Composable
private fun rememberSignalPreview(bytes: ByteArray?, maxDim: Int): ImageBitmap? {
    if (bytes == null) return null
    return androidx.compose.runtime.key(bytes, maxDim) {
        val bitmap by produceState<ImageBitmap?>(initialValue = null, bytes, maxDim) {
            value = withContext(previewDispatcher) { decodeScaledPreviewBitmap(bytes, maxDim) }
        }
        bitmap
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

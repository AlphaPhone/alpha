package ai.alphacompute.nativeapp.signal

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun SignalScreen(
    uiState: SignalUiState,
    onRetryStatus: () -> Unit,
    onSelectOnboardingChoice: (SignalOnboardingChoice) -> Unit = {},
    onDeviceNameChange: (String) -> Unit,
    onStartLink: () -> Unit,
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
    onRunSearch: () -> Unit,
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
    onStartReply: (SignalMessage) -> Unit = {},
    onStartEdit: (SignalMessage) -> Unit = {},
    onCancelReplyOrEdit: () -> Unit = {},
    onReactMessage: (SignalMessage, String) -> Unit = { _, _ -> },
    onDeleteMessage: (SignalMessage, Boolean) -> Unit = { _, _ -> },
    onRequestAiDraft: () -> Unit,
    onPickPhoto: () -> Unit = {},
    onPickFile: () -> Unit = {},
    onRemovePendingAttachment: (String) -> Unit = {},
    onLoadAttachment: (String) -> Unit = {},
    onSaveAttachment: (SignalAttachment, ByteArray) -> Unit = { _, _ -> },
    onInChatSearchToggle: (Boolean) -> Unit,
    onInChatSearchQueryChange: (String) -> Unit,
    onRunInChatSearch: () -> Unit,
    onOpenSafetyNumber: (String) -> Unit = {},
    onVerifySafetyNumber: (String) -> Unit = {},
    onCloseSafetyNumber: () -> Unit = {},
    onOpenSettings: (Boolean) -> Unit = {},
    onUnlinkCompanionDevice: (Int) -> Unit = {},
    onUpdatePolicy: (SignalAgentPolicy) -> Unit = {},
    onApproveProposal: () -> Unit,
    onDeclineProposal: () -> Unit,
    onUnlinkConfirmChange: (Boolean) -> Unit,
    onConfirmUnlink: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    val activeChat = uiState.activeChat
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
                chat = activeChat,
                uiState = uiState,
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
                onStartReply = onStartReply,
                onStartEdit = onStartEdit,
                onCancelReplyOrEdit = onCancelReplyOrEdit,
                onReactMessage = onReactMessage,
                onDeleteMessage = onDeleteMessage,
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
                onCreateChat = onCreateChat,
                onCreateGroup = onCreateGroup,
                onRefresh = onRetryStatus,
                onOpenSettings = { onOpenSettings(true) },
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

    if (uiState.unlinkConfirmOpen) {
        AlertDialog(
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
                    IconButton(onClick = { onSelectChoice(SignalOnboardingChoice.HUB) }) {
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
                stage == SignalAuthStage.LINK_SECONDARY_NAMING -> {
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
                                horizontalArrangement = Arrangement.End,
                            ) {
                                Button(
                                    onClick = onConfirmLink,
                                    enabled = !uiState.linkingBusy,
                                    shape = RoundedCornerShape(999.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = AlphaBrandBlue, contentColor = Color.White),
                                ) {
                                    Text(if (uiState.linkingBusy) "Finishing…" else "Finish linking")
                                }
                            }
                        }
                    }
                }
                uiState.onboardingChoice == SignalOnboardingChoice.LINK && uiState.isLinkingFlow && !provisioningUri.isNullOrBlank() -> {
                    QrProvisioningCard(
                        title = "Link with Signal",
                        subtitle = "Scan with Signal on your phone",
                        uri = provisioningUri,
                        steps = listOf(
                            "1. Open Signal on your phone",
                            "2. Tap Settings > Linked Devices > Link New Device",
                            "3. Scan this QR code",
                        ),
                        statusLabel = "Waiting for scan…",
                        isRefreshing = uiState.linkingBusy,
                        onCopyLink = {
                            ChatClipboardHelper.copyText(context, "Signal Link URI", provisioningUri)
                        },
                        onRefresh = onStartLink,
                    )
                }
                uiState.onboardingChoice == SignalOnboardingChoice.LINK -> {
                    HairlineCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(22.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Text("Link existing account", style = MaterialTheme.typography.titleLarge)
                            Text(
                                "Link this phone to your existing Signal account.",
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
                                        Text("Generate QR code")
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
    onChooseCreate: () -> Unit,
    onChooseLink: () -> Unit,
    onChooseMigrate: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SignalOnboardingOptionCard(
            title = "Create new account",
            subtitle = "Register with your phone number",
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
            subtitle = "Recover with your Signal PIN, transfer from another phone, or import a backup.",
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
    onClick: () -> Unit,
) {
    HairlineCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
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
                tint = AlphaBrandBlue,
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
                        "Confirm that this code matches your other phone.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onConfirmSas(true) },
                            enabled = !uiState.linkingBusy,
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
                        onValueChange = onPassphraseChange,
                        label = { Text("30-digit passphrase") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = uiState.migrateBackupPayloadInput,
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SignalChatsListScreen(
    uiState: SignalUiState,
    onFilterChange: (SignalChatFilter) -> Unit,
    onSearchChange: (String) -> Unit,
    onRunSearch: () -> Unit,
    onOpenChat: (String, String?) -> Unit,
    onCreateChat: (String, String?) -> Unit,
    onCreateGroup: (String, List<String>) -> Unit,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    onApproveProposal: () -> Unit,
    onDeclineProposal: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    val status = uiState.status
    val subtitle = status?.number ?: status?.deviceName.orEmpty()
    var newChatDialogOpen by remember { mutableStateOf(false) }

    LaunchedEffect(uiState.searchQuery) {
        delay(250L)
        onRunSearch()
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
                        AlphaEditorialTitle(text = "Signal")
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
                    IconButton(onClick = { newChatDialogOpen = true }) {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = "New chat",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = onRefresh) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = SIGNAL_REFRESH_LABEL,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            imageVector = Icons.Outlined.Settings,
                            contentDescription = "Signal settings",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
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
                    )
                }
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(SignalChatFilter.entries) { filter ->
                        val label = if (filter == SignalChatFilter.REQUESTS && uiState.requestCount > 0) {
                            "${filter.label} (${uiState.requestCount})"
                        } else {
                            filter.label
                        }
                        FilterChip(
                            selected = uiState.filter == filter,
                            onClick = { onFilterChange(filter) },
                            label = { Text(label) },
                        )
                    }
                }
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
                        text = "Messages (${uiState.searchResults.size})",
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
                        isEncrypted = false,
                        onClick = { onOpenChat(hit.chatId, hit.chatTitle) },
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

            if (visible.isEmpty() && !uiState.loadingChats) {
                item(key = "sig-empty") {
                    EmptyCenterMessage(
                        title = if (uiState.searchQuery.isBlank()) "No chats yet" else "No matching chats",
                        subtitle = "Start a new chat.",
                        icon = Icons.Rounded.ChatBubbleOutline,
                    )
                }
            }

            items(visible, key = { it.id }) { chat ->
                ChatListRow(
                    title = chat.title,
                    preview = chat.lastMessage.orEmpty(),
                    timeLabel = ChatTimeFormatter.formatListTimestamp(chat.lastMessageAt),
                    unreadCount = chat.unreadCount,
                    isPinned = chat.pinned,
                    isMuted = chat.muted,
                    isEncrypted = false,
                    onClick = { onOpenChat(chat.id, chat.title) },
                )
            }
        }
    }

    if (newChatDialogOpen) {
        SignalNewChatDialog(
            onDismiss = { newChatDialogOpen = false },
            onCreateDirect = { recipient, title ->
                newChatDialogOpen = false
                onCreateChat(recipient, title)
            },
            onCreateGroup = { title, members ->
                newChatDialogOpen = false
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
    var title by remember { mutableStateOf("") }
    var membersRaw by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        title = { Text(if (isGroup) "New group" else "New chat") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !isGroup, onClick = { isGroup = false }, label = { Text("Direct") })
                    FilterChip(selected = isGroup, onClick = { isGroup = true }, label = { Text("Group") })
                }
                if (isGroup) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text("Group name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = membersRaw,
                        onValueChange = { membersRaw = it },
                        label = { Text("Members (comma-separated)") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    OutlinedTextField(
                        value = recipient,
                        onValueChange = { recipient = it },
                        label = { Text("Phone number or username") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text("Name (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (isGroup) {
                        val members = membersRaw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                        onCreateGroup(title, members)
                    } else {
                        onCreateDirect(recipient, title.takeIf { it.isNotBlank() })
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = AlphaBrandBlue, contentColor = Color.White),
            ) {
                Text(if (isGroup) "Create" else "Start")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SignalConversationScreen(
    chat: SignalChat,
    uiState: SignalUiState,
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
    onStartReply: (SignalMessage) -> Unit,
    onStartEdit: (SignalMessage) -> Unit,
    onCancelReplyOrEdit: () -> Unit,
    onReactMessage: (SignalMessage, String) -> Unit,
    onDeleteMessage: (SignalMessage, Boolean) -> Unit,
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
    var menuExpanded by remember { mutableStateOf(false) }
    var disappearingDialogOpen by remember { mutableStateOf(false) }
    var selectedMessage by remember { mutableStateOf<SignalMessage?>(null) }
    var fullscreenImage by remember { mutableStateOf<Pair<SignalAttachment, ByteArray>?>(null) }

    LaunchedEffect(uiState.messages.size) {
        if (uiState.messages.isNotEmpty()) {
            listState.animateScrollToItem(uiState.messages.lastIndex)
        }
    }

    LaunchedEffect(uiState.inChatSearchOpen, uiState.inChatSearchQuery) {
        if (!uiState.inChatSearchOpen) return@LaunchedEffect
        delay(250L)
        onRunInChatSearch()
    }

    val headerSubtitle = when {
        chat.typing -> "Typing…"
        chat.isGroup -> if (chat.memberCount > 0) "${chat.memberCount} members" else "Group"
        !chat.number.isNullOrBlank() -> chat.number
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
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = chat.title,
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
                        IconButton(onClick = { onInChatSearchToggle(!uiState.inChatSearchOpen) }) {
                            Icon(Icons.Outlined.Search, contentDescription = "Search in chat")
                        }
                        Box {
                            IconButton(onClick = { menuExpanded = true }) {
                                Icon(Icons.Outlined.MoreVert, contentDescription = "Chat options")
                            }
                            DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                                DropdownMenuItem(
                                    text = { Text("Disappearing messages (${formatDisappearingDuration(chat.disappearingSeconds)})") },
                                    onClick = {
                                        menuExpanded = false
                                        disappearingDialogOpen = true
                                    },
                                )
                                if (!chat.isGroup) {
                                    DropdownMenuItem(
                                        text = { Text("Safety number") },
                                        onClick = {
                                            menuExpanded = false
                                            onOpenSafetyNumber()
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(if (chat.pinned) "Unpin" else "Pin") },
                                    onClick = {
                                        menuExpanded = false
                                        onTogglePin()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(if (chat.muted) "Unmute" else "Mute") },
                                    onClick = {
                                        menuExpanded = false
                                        onToggleMute()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(if (chat.archived) "Unarchive" else "Archive") },
                                    onClick = {
                                        menuExpanded = false
                                        onToggleArchive()
                                    },
                                )
                                if (chat.isGroup && chat.isMember) {
                                    DropdownMenuItem(
                                        text = { Text("Leave group", color = MaterialTheme.colorScheme.error) },
                                        onClick = {
                                            menuExpanded = false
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
                            placeholder = "Search messages in chat",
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
                uiState.replyingToMessage?.let { replying ->
                    SignalComposerContextBar(
                        label = "Replying to ${if (replying.isOutbound) "yourself" else replying.senderName}",
                        preview = replying.previewLabel,
                        onCancel = onCancelReplyOrEdit,
                    )
                }
                uiState.editingMessage?.let { editing ->
                    SignalComposerContextBar(
                        label = "Editing message",
                        preview = editing.text,
                        onCancel = onCancelReplyOrEdit,
                    )
                }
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
                            Text("Photo", style = MaterialTheme.typography.labelMedium)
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
                            Text("File", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    if (uiState.pendingAttachments.isNotEmpty()) {
                        Text(
                            text = "${uiState.pendingAttachments.size}/${SignalStore.MAX_PENDING_ATTACHMENTS} attached",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                ChatComposerBar(
                    value = uiState.composerText,
                    placeholder = if (uiState.pendingAttachments.isEmpty()) SIGNAL_MESSAGE_FIELD_LABEL else "Add a caption (optional)",
                    onValueChange = onComposerChange,
                    onSend = onSendMessage,
                    onRequestAiDraft = onRequestAiDraft,
                    isDraftLoading = uiState.draftingReply,
                    isSending = uiState.sendingMessage,
                    sendEnabled = uiState.canSendMessage && !chat.isSafetyChanged && !chat.blocked,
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
                            Text("Message request from ${chat.title}", style = MaterialTheme.typography.titleSmall)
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
                                text = "Safety number with ${chat.title} changed.",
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
                        recipientLabel = proposal.chatTitle,
                        messageText = proposal.text,
                        busy = uiState.proposalBusy,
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
                        Box(modifier = Modifier.clickable { onInChatSearchToggle(false) }) {
                            ChatMessageBubble(
                                body = hit.text,
                                fromMe = isMe,
                                senderName = if (isMe) null else hit.senderName,
                                timeLabel = ChatTimeFormatter.formatBubbleTime(hit.timestamp),
                            )
                        }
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

                    val bodyText = when {
                        msg.deletedForEveryone -> if (msg.isOutbound) "You deleted this message." else "This message was deleted."
                        msg.attachments.isNotEmpty() -> msg.text
                        else -> msg.text.ifBlank { msg.previewLabel }
                    }
                    val metaSuffix = listOfNotNull(
                        "Edited".takeIf { msg.isEdited && !msg.isDeleted },
                        msg.receiptIndicator,
                    ).joinToString(" · ").takeIf { it.isNotBlank() }

                    val hasFooter = !msg.isDeleted && (
                        msg.attachments.isNotEmpty() ||
                            !msg.quoteText.isNullOrBlank() ||
                            msg.reactions.isNotEmpty()
                        )

                    Box(modifier = Modifier.clickable(enabled = !msg.isDeleted) { selectedMessage = msg }) {
                        ChatMessageBubble(
                            body = bodyText,
                            fromMe = msg.isOutbound,
                            senderName = if (!msg.isOutbound && chat.isGroup) msg.senderName else null,
                            timeLabel = ChatTimeFormatter.formatBubbleTime(msg.timestamp),
                            metaSuffix = metaSuffix,
                            groupedWithPrev = groupedPrev,
                            groupedWithNext = groupedNext,
                            showMeta = !groupedNext,
                            footerContent = if (!hasFooter) {
                                null
                            } else {
                                {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        if (!msg.quoteText.isNullOrBlank()) {
                                            Surface(
                                                shape = RoundedCornerShape(8.dp),
                                                color = if (msg.isOutbound) Color.White.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerLow,
                                            ) {
                                                Text(
                                                    text = msg.quoteText,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                                )
                                            }
                                        }
                                        if (msg.attachments.isNotEmpty()) {
                                            SignalMessageAttachmentsFooter(
                                                attachments = msg.attachments,
                                                fromMe = msg.isOutbound,
                                                payloads = uiState.attachmentPayloads,
                                                loadingIds = uiState.loadingAttachmentIds,
                                                errors = uiState.attachmentErrors,
                                                onLoadAttachment = onLoadAttachment,
                                                onPreviewImage = { att, bytes -> fullscreenImage = att to bytes },
                                                onSaveAttachment = onSaveAttachment,
                                            )
                                        }
                                        if (msg.reactions.isNotEmpty()) {
                                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                msg.reactions.groupBy { it.emoji }.forEach { (emoji, list) ->
                                                    Surface(
                                                        shape = RoundedCornerShape(999.dp),
                                                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                                                    ) {
                                                        Text(
                                                            text = if (list.size > 1) "$emoji ${list.size}" else emoji,
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.onSurface,
                                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    selectedMessage?.let { target ->
        SignalMessageActionsDialog(
            message = target,
            onDismiss = { selectedMessage = null },
            onReact = { emoji ->
                selectedMessage = null
                onReactMessage(target, emoji)
            },
            onReply = {
                selectedMessage = null
                onStartReply(target)
            },
            onEdit = {
                selectedMessage = null
                onStartEdit(target)
            },
            onDeleteForMe = {
                selectedMessage = null
                onDeleteMessage(target, false)
            },
            onDeleteForEveryone = {
                selectedMessage = null
                onDeleteMessage(target, true)
            },
        )
    }

    if (disappearingDialogOpen) {
        SignalDisappearingTimerDialog(
            currentSeconds = chat.disappearingSeconds,
            onSelect = { sec ->
                disappearingDialogOpen = false
                onSetDisappearing(sec)
            },
            onDismiss = { disappearingDialogOpen = false },
        )
    }

    fullscreenImage?.let { (att, bytes) ->
        SignalFullscreenImageDialog(
            attachment = att,
            bytes = bytes,
            onSave = { onSaveAttachment(att, bytes) },
            onDismiss = { fullscreenImage = null },
        )
    }
}

@Composable
private fun SignalComposerContextBar(
    label: String,
    preview: String,
    onCancel: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = AlphaBrandBlue)
            if (preview.isNotBlank()) {
                Text(
                    preview,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(onClick = onCancel, modifier = Modifier.size(28.dp)) {
            Icon(Icons.Outlined.Close, contentDescription = "Cancel", modifier = Modifier.size(16.dp))
        }
    }
}

@Composable
private fun SignalMessageActionsDialog(
    message: SignalMessage,
    onDismiss: () -> Unit,
    onReact: (String) -> Unit,
    onReply: () -> Unit,
    onEdit: () -> Unit,
    onDeleteForMe: () -> Unit,
    onDeleteForEveryone: () -> Unit,
) {
    val quickEmojis = listOf("👍", "❤️", "😂", "😮", "😢", "🙏")
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                for (emoji in quickEmojis) {
                    Text(
                        text = emoji,
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onReact(emoji) }
                            .padding(6.dp),
                    )
                }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onReply, modifier = Modifier.fillMaxWidth()) {
                    Text("Reply", modifier = Modifier.fillMaxWidth())
                }
                if (message.isOutbound && message.text.isNotBlank()) {
                    TextButton(onClick = onEdit, modifier = Modifier.fillMaxWidth()) {
                        Text("Edit", modifier = Modifier.fillMaxWidth())
                    }
                }
                TextButton(onClick = onDeleteForMe, modifier = Modifier.fillMaxWidth()) {
                    Text("Delete for me", modifier = Modifier.fillMaxWidth())
                }
                if (message.isOutbound) {
                    TextButton(onClick = onDeleteForEveryone, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            "Delete for everyone",
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun SignalDisappearingTimerDialog(
    currentSeconds: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val options = listOf(0 to "Off", 30 to "30 seconds", 300 to "5 minutes", 3600 to "1 hour", 86400 to "1 day", 604800 to "1 week")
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
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        title = { Text("Signal settings") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                uiState.status?.number?.let { phone ->
                    Text(phone, style = MaterialTheme.typography.bodyMedium)
                }
                HorizontalDivider()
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
                                TextButton(onClick = { onUnlinkCompanionDevice(dev.id) }) {
                                    Text("Unlink", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
                HorizontalDivider()
                TextButton(onClick = onUnlinkThisDevice, modifier = Modifier.fillMaxWidth()) {
                    Text("Unlink this device", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

@Composable
private fun SignalFullscreenImageDialog(
    attachment: SignalAttachment,
    bytes: ByteArray,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, attachment.id, bytes.size) {
        value = withContext(Dispatchers.Default) { decodeScaledPreviewBitmap(bytes, maxDim = 2048) }
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color.Black,
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                val fullImg = bitmap
                if (fullImg != null) {
                    Image(
                        bitmap = fullImg,
                        contentDescription = attachment.displayName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    CircularProgressIndicator(
                        color = Color.White,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Outlined.Close, contentDescription = "Close", tint = Color.White)
                    }
                    IconButton(onClick = onSave) {
                        Icon(Icons.Outlined.Download, contentDescription = "Save", tint = Color.White)
                    }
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
            val preview by produceState<ImageBitmap?>(initialValue = null, item.localId, item.bytes.size) {
                value = if (item.isImage) {
                    withContext(Dispatchers.Default) { decodeScaledPreviewBitmap(item.bytes, maxDim = 256) }
                } else {
                    null
                }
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
                val bitmap by produceState<ImageBitmap?>(initialValue = null, att.id, payload?.bytes?.size) {
                    value = payload?.bytes?.let { bytes ->
                        withContext(Dispatchers.Default) { decodeScaledPreviewBitmap(bytes, maxDim = 960) }
                    }
                }
                val decoded = bitmap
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
                    text = att.displayName,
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

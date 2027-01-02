package ai.alphacompute.nativeapp.telegram

import ai.alphacompute.nativeapp.chatkit.ChatClipboardHelper
import ai.alphacompute.nativeapp.chatkit.ChatComposerBar
import ai.alphacompute.nativeapp.chatkit.ChatListRow
import ai.alphacompute.nativeapp.chatkit.ChatTimeFormatter
import ai.alphacompute.nativeapp.chatkit.CircularAvatarImage
import ai.alphacompute.nativeapp.chatkit.CountBadgePill
import ai.alphacompute.nativeapp.chatkit.EmptyCenterMessage
import ai.alphacompute.nativeapp.chatkit.HairlineCard
import ai.alphacompute.nativeapp.chatkit.OtpRedactionGuard
import ai.alphacompute.nativeapp.chatkit.PendingProposalCard
import ai.alphacompute.nativeapp.chatkit.QrProvisioningCard
import ai.alphacompute.nativeapp.chatkit.StatusInfoBanner
import ai.alphacompute.nativeapp.chatkit.chatMessageActions
import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import ai.alphacompute.nativeapp.common.screen.screenPlacement
import ai.alphacompute.nativeapp.common.screen.showsItem
import ai.alphacompute.nativeapp.common.ui.AlphaBrandBlue
import ai.alphacompute.nativeapp.common.ui.AlphaEditorialTitle
import ai.alphacompute.nativeapp.common.ui.AlphaEntryAction
import ai.alphacompute.nativeapp.common.ui.AlphaEntryField
import ai.alphacompute.nativeapp.common.ui.AlphaEntryHeader
import ai.alphacompute.nativeapp.common.ui.AlphaEntrySheet
import ai.alphacompute.nativeapp.common.ui.AlphaSegmentedFilterRail
import ai.alphacompute.nativeapp.common.ui.ContactMonogramAvatar
import ai.alphacompute.nativeapp.common.ui.MaterialPillSearchBar
import ai.alphacompute.nativeapp.common.ui.alphaSheetInsets
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Forward
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.launch

@Composable
internal fun TelegramScreen(
    uiState: TelegramUiState,
    chatVisit: Long,
    mounts: TelegramMounts,
    mediaLoader: TelegramMediaLoader<ImageBitmap>? = null,
    onRetryStatus: () -> Unit,
    onSelectCountry: (TelegramCountry) -> Unit,
    onPhoneChange: (String) -> Unit,
    onSubmitPhone: () -> Unit,
    onCodeChange: (String) -> Unit,
    onSubmitCode: () -> Unit,
    onResendCode: () -> Unit,
    onPasswordChange: (String) -> Unit,
    onSubmitPassword: () -> Unit,
    onStartQr: () -> Unit,
    onBackToPhone: () -> Unit,
    onFilterChange: (TelegramChatFilter) -> Unit,
    onSearchChange: (String) -> Unit,
    onSearchPlaced: (MountedSearchPill, Boolean) -> Unit,
    onRunSearch: () -> Unit,
    onOpenChat: (String) -> Unit,
    onCloseChat: () -> Unit,
    onComposerChange: (String) -> Unit,
    onSendMessage: () -> Unit,
    onRequestAiDraft: () -> Unit,
    onPickPhoto: () -> Unit = {},
    onPickFile: () -> Unit = {},
    onClearPendingMedia: () -> Unit = {},
    onActionTarget: (TelegramMessage?) -> Unit = {},
    onPhotoViewerChange: (Boolean) -> Unit,
    onStartReply: (TelegramMessage) -> Unit = {},
    onCancelReply: () -> Unit = {},
    onStartEdit: (TelegramMessage) -> Unit = {},
    onCancelEdit: () -> Unit = {},
    onRequestDeleteMessage: (TelegramMessage) -> Unit = {},
    onDismissDeleteMessage: () -> Unit = {},
    onConfirmDeleteMessage: () -> Unit = {},
    onReactToMessage: (Long, String) -> Unit = { _, _ -> },
    onOpenForward: (TelegramMessage) -> Unit = {},
    onCloseForward: () -> Unit = {},
    onForwardTo: (String, Boolean) -> Unit = { _, _ -> },
    onPinMessage: (Long, Boolean) -> Unit = { _, _ -> },
    onOpenProfile: (String) -> Unit = {},
    onLoadMoreProfileMembers: () -> Unit = {},
    onCloseProfile: () -> Unit = {},
    onOpenEditProfile: () -> Unit = {},
    onCloseEditProfile: () -> Unit = {},
    onPickProfilePhoto: () -> Unit = {},
    onClearProfilePhoto: () -> Unit = {},
    onSaveEditProfile: (String, String, String) -> Unit = { _, _, _ -> },
    onToggleMute: () -> Unit,
    onInChatSearchToggle: (Boolean) -> Unit,
    onInChatSearchQueryChange: (String) -> Unit,
    onInChatSearchPlaced: (MountedSearchPill, Boolean) -> Unit,
    onRunInChatSearch: () -> Unit,
    onNewChatDialogChange: (Boolean) -> Unit,
    onChatsMenuChange: (Boolean) -> Unit,
    onNewChatUsernameChange: (String) -> Unit,
    onResolveNewChat: () -> Unit,
    onApproveProposal: () -> Unit,
    onDeclineProposal: () -> Unit,
    onSignOutConfirmChange: (Boolean) -> Unit,
    onSignOut: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    when {
        uiState.notOffered -> {
            TelegramUnavailableScreen(
                title = "Telegram is not set up on this phone",
                subtitle = "Try again once Telegram is enabled in your Alpha account.",
                onRetry = onRetryStatus,
            )
        }
        uiState.status == null && uiState.unreachable -> {
            TelegramUnavailableScreen(
                title = "Telegram is not ready yet",
                subtitle = uiState.errorBanner ?: "Could not reach Alpha. Try again in a moment.",
                onRetry = onRetryStatus,
            )
        }
        uiState.status == null -> {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(color = AlphaBrandBlue)
            }
        }
        !uiState.isSignedIn -> {
            TelegramAuthScreen(
                uiState = uiState,
                onSelectCountry = onSelectCountry,
                onPhoneChange = onPhoneChange,
                onSubmitPhone = onSubmitPhone,
                onCodeChange = onCodeChange,
                onSubmitCode = onSubmitCode,
                onResendCode = onResendCode,
                onPasswordChange = onPasswordChange,
                onSubmitPassword = onSubmitPassword,
                onStartQr = onStartQr,
                onBackToPhone = onBackToPhone,
                onDismissBanner = onDismissBanner,
            )
        }
        uiState.activeChat != null -> {
            TelegramConversationScreen(
                chat = uiState.activeChat!!,
                uiState = uiState,
                chatVisit = chatVisit,
                messageFields = mounts.messageFields,
                mediaLoader = mediaLoader,
                onBack = onCloseChat,
                onComposerChange = onComposerChange,
                onSendMessage = onSendMessage,
                onRequestAiDraft = onRequestAiDraft,
                onPickPhoto = onPickPhoto,
                onPickFile = onPickFile,
                onClearPendingMedia = onClearPendingMedia,
                onActionTarget = onActionTarget,
                onPhotoViewerChange = onPhotoViewerChange,
                onStartReply = onStartReply,
                onCancelReply = onCancelReply,
                onStartEdit = onStartEdit,
                onCancelEdit = onCancelEdit,
                onRequestDeleteMessage = onRequestDeleteMessage,
                onReactToMessage = onReactToMessage,
                onOpenForward = onOpenForward,
                onPinMessage = onPinMessage,
                onOpenProfile = onOpenProfile,
                onToggleMute = onToggleMute,
                onInChatSearchToggle = onInChatSearchToggle,
                onInChatSearchQueryChange = onInChatSearchQueryChange,
                onInChatSearchPlaced = onInChatSearchPlaced,
                onRunInChatSearch = onRunInChatSearch,
                onApproveProposal = onApproveProposal,
                onDeclineProposal = onDeclineProposal,
                onDismissBanner = onDismissBanner,
            )
        }
        else -> {
            TelegramChatsListScreen(
                uiState = uiState,
                mediaLoader = mediaLoader,
                onFilterChange = onFilterChange,
                mounts = mounts,
                onSearchChange = onSearchChange,
                onSearchPlaced = onSearchPlaced,
                onRunSearch = onRunSearch,
                onOpenChat = onOpenChat,
                onRefresh = onRetryStatus,
                onChatsMenuChange = onChatsMenuChange,
                onNewChatClick = { onNewChatDialogChange(true) },
                onEditProfileClick = onOpenEditProfile,
                onSignOutClick = { onSignOutConfirmChange(true) },
                onApproveProposal = onApproveProposal,
                onDeclineProposal = onDeclineProposal,
                onDismissBanner = onDismissBanner,
            )
        }
    }

    TelegramPeerProfileSheet(
        uiState = uiState,
        mediaLoader = mediaLoader,
        onOpenChat = onOpenChat,
        onToggleMute = onToggleMute,
        onLoadMoreMembers = onLoadMoreProfileMembers,
        onRetry = onOpenProfile,
        onDismiss = onCloseProfile,
    )

    TelegramEditProfileSheet(
        uiState = uiState,
        mediaLoader = mediaLoader,
        onPickProfilePhoto = onPickProfilePhoto,
        onClearProfilePhoto = onClearProfilePhoto,
        onSave = onSaveEditProfile,
        onDismiss = onCloseEditProfile,
    )

    TelegramForwardSheet(
        uiState = uiState,
        mediaLoader = mediaLoader,
        onForwardTo = onForwardTo,
        onDismiss = onCloseForward,
    )

    if (uiState.pendingDeleteMessage != null) {
        AlertDialog(
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            onDismissRequest = onDismissDeleteMessage,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            title = { Text("Delete message?") },
            text = { Text("Delete this message from the Telegram conversation?") },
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

    if (uiState.newChatDialogOpen) {
        val close = { onNewChatDialogChange(false) }
        val sheet = TelegramNewChatMount.Sheet(uiState.newChatEdit)
        AlphaEntrySheet(onDismiss = close, secure = true) {
            val scroll = rememberScrollState()
            Column(
                Modifier.fillMaxWidth().verticalScroll(scroll)
                    .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AlphaEntryHeader(
                    title = "New Telegram chat",
                    onCancel = close,
                    cancelLabel = TELEGRAM_NEW_CHAT_CANCEL_LABEL,
                    cancelModifier = Modifier.screenPlacement(mounts.newChat, sheet, TELEGRAM_NEW_CHAT_CANCEL_LABEL) {
                        !scroll.isScrollInProgress
                    },
                )
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    AlphaEntryField(
                        value = uiState.newChatUsername,
                        onValueChange = onNewChatUsernameChange,
                        label = TELEGRAM_USERNAME_LABEL,
                        modifier = Modifier.screenPlacement(mounts.newChat, sheet, TELEGRAM_USERNAME_LABEL) {
                            !scroll.isScrollInProgress
                        },
                    )
                }
                AlphaEntryAction(
                    label = "Open",
                    enabled = uiState.newChatUsername.isNotBlank(),
                    onClick = onResolveNewChat,
                )
            }
        }
    }

    if (uiState.signOutConfirmOpen) {
        AlertDialog(
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            onDismissRequest = { onSignOutConfirmChange(false) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            title = { Text("Disconnect Telegram?") },
            text = { Text("Sign out of your Telegram account on this phone?") },
            confirmButton = {
                Button(
                    onClick = onSignOut,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text("Disconnect")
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
private fun TelegramUnavailableScreen(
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
                AlphaEditorialTitle(text = "Telegram")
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

@Composable
private fun TelegramAuthScreen(
    uiState: TelegramUiState,
    onSelectCountry: (TelegramCountry) -> Unit,
    onPhoneChange: (String) -> Unit,
    onSubmitPhone: () -> Unit,
    onCodeChange: (String) -> Unit,
    onSubmitCode: () -> Unit,
    onResendCode: () -> Unit,
    onPasswordChange: (String) -> Unit,
    onSubmitPassword: () -> Unit,
    onStartQr: () -> Unit,
    onBackToPhone: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    val context = LocalContext.current
    val status = uiState.status ?: return
    var countryMenuExpanded by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(bottom = 112.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 16.dp, top = 8.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AlphaEditorialTitle(text = "Telegram")
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                when (status.stage) {
                    TelegramAuthStage.CODE_PENDING -> {
                        HairlineCard(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(22.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                Text(
                                    text = "Enter verification code",
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = status.codeHint?.phone?.takeIf { it.isNotBlank() }?.let {
                                        "Sent to $it via ${status.codeHint.delivery}."
                                    } ?: "Check Telegram or SMS for the sign-in code.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (!uiState.errorBanner.isNullOrBlank()) {
                                    TelegramInlineNotice(message = uiState.errorBanner)
                                }
                                TelegramPillInput(
                                    value = uiState.codeInput,
                                    onValueChange = onCodeChange,
                                    placeholder = "12345",
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    TextButton(onClick = onBackToPhone, enabled = !uiState.authBusy) {
                                        Text("Change number")
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TextButton(onClick = onResendCode, enabled = !uiState.authBusy) {
                                            Text("Resend")
                                        }
                                        Button(
                                            onClick = onSubmitCode,
                                            enabled = !uiState.authBusy && uiState.codeInput.filter(Char::isDigit).length >= 4,
                                            shape = CircleShape,
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = AlphaBrandBlue,
                                                contentColor = Color.White,
                                            ),
                                        ) {
                                            if (uiState.authBusy) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(16.dp),
                                                    strokeWidth = 2.dp,
                                                    color = Color.White,
                                                )
                                            } else {
                                                Text("Verify")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    TelegramAuthStage.TWO_FACTOR_REQUIRED -> {
                        HairlineCard(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(22.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                Text(
                                    text = "Two-step password",
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = status.passwordHint?.let { "Hint: $it" }
                                        ?: "Enter your Telegram cloud password.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (!uiState.errorBanner.isNullOrBlank()) {
                                    TelegramInlineNotice(message = uiState.errorBanner)
                                }
                                OutlinedTextField(
                                    value = uiState.passwordInput,
                                    onValueChange = onPasswordChange,
                                    label = { Text("Password") },
                                    singleLine = true,
                                    visualTransformation = PasswordVisualTransformation(),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    TextButton(onClick = onBackToPhone, enabled = !uiState.authBusy) {
                                        Text("Back")
                                    }
                                    Button(
                                        onClick = onSubmitPassword,
                                        enabled = !uiState.authBusy && uiState.passwordInput.isNotBlank(),
                                        shape = CircleShape,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = AlphaBrandBlue,
                                            contentColor = Color.White,
                                        ),
                                    ) {
                                        Text(if (uiState.authBusy) "Unlocking…" else "Unlock")
                                    }
                                }
                            }
                        }
                    }
                    TelegramAuthStage.QR_PENDING -> {
                        if (!uiState.errorBanner.isNullOrBlank()) {
                            TelegramInlineNotice(
                                message = uiState.errorBanner,
                                onClick = onDismissBanner,
                            )
                        }
                        val qrUrl = status.qrUrl
                        if (!qrUrl.isNullOrBlank()) {
                            QrProvisioningCard(
                                title = "Scan with Telegram",
                                subtitle = "Link your Telegram account to this phone.",
                                uri = qrUrl,
                                steps = listOf(
                                    "1. Open Telegram on another signed-in device",
                                    "2. Go to Settings > Devices > Link Desktop Device",
                                    "3. Point your camera at this QR code",
                                ),
                                statusLabel = if (status.isQrExpired) {
                                    "QR code expired. Tap refresh for a new code."
                                } else {
                                    "Waiting for confirmation…"
                                },
                                isRefreshing = uiState.authBusy,
                                onCopyLink = { ChatClipboardHelper.copyText(context, "Telegram Login URI", qrUrl) },
                                onRefresh = onStartQr,
                            )
                        } else {
                            HairlineCard(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.padding(24.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    CircularProgressIndicator(color = AlphaBrandBlue)
                                    Text("Preparing QR code…")
                                    OutlinedButton(onClick = onStartQr, enabled = !uiState.authBusy, shape = CircleShape) {
                                        Text("Try again")
                                    }
                                }
                            }
                        }
                        TextButton(onClick = onBackToPhone, enabled = !uiState.authBusy) {
                            Text("Sign in with phone number instead")
                        }
                    }
                    else -> {
                        val floodWaitSec = status.floodWaitSeconds
                        val authNotice = when {
                            !status.configured -> "Telegram sign-in is not set up on this phone."
                            !uiState.errorBanner.isNullOrBlank() -> uiState.errorBanner
                            floodWaitSec > 0L -> "Too many attempts. Wait ${floodWaitSec}s and try again."
                            else -> null
                        }
                        HairlineCard(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(22.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.Send,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(15.dp),
                                    )
                                    Text(
                                        text = "Telegram",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    text = if (status.stage == TelegramAuthStage.SESSION_EXPIRED) {
                                        "Sign in again"
                                    } else {
                                        "Sign in to Telegram"
                                    },
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                if (!authNotice.isNullOrBlank()) {
                                    TelegramInlineNotice(
                                        message = authNotice,
                                        onClick = if (status.configured) onDismissBanner else null,
                                    )
                                }
                                Text(
                                    text = "Phone number",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box {
                                        Surface(
                                            onClick = { countryMenuExpanded = true },
                                            shape = RoundedCornerShape(14.dp),
                                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                            modifier = Modifier.height(48.dp),
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 14.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                Text(
                                                    text = "${uiState.selectedCountry.code} ${uiState.selectedCountry.dial}",
                                                    style = MaterialTheme.typography.bodyLarge,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                )
                                                Icon(
                                                    imageVector = Icons.Rounded.KeyboardArrowDown,
                                                    contentDescription = "Select country",
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                        }
                                        DropdownMenu(
                                            expanded = countryMenuExpanded,
                                            onDismissRequest = { countryMenuExpanded = false },
                                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        ) {
                                            TelegramPhoneNormalizer.countries.forEach { country ->
                                                DropdownMenuItem(
                                                    text = { Text("${country.code} ${country.dial} ${country.name}") },
                                                    onClick = {
                                                        onSelectCountry(country)
                                                        countryMenuExpanded = false
                                                    },
                                                )
                                            }
                                        }
                                    }
                                    TelegramPillInput(
                                        value = uiState.phoneInput,
                                        onValueChange = onPhoneChange,
                                        placeholder = "555 010 1234",
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    FilledTonalButton(
                                        onClick = onStartQr,
                                        enabled = !uiState.authBusy && status.configured,
                                        shape = CircleShape,
                                        colors = ButtonDefaults.filledTonalButtonColors(
                                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        ),
                                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
                                    ) {
                                        Text("Sign in with QR")
                                    }
                                    val canSend = !uiState.authBusy && status.configured && TelegramPhoneNormalizer.normalize(
                                        uiState.selectedCountry.dial,
                                        uiState.phoneInput,
                                    ) != null
                                    Button(
                                        onClick = onSubmitPhone,
                                        enabled = canSend,
                                        shape = CircleShape,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = AlphaBrandBlue,
                                            contentColor = Color.White,
                                            disabledContainerColor = AlphaBrandBlue.copy(alpha = 0.48f),
                                            disabledContentColor = Color.White,
                                        ),
                                        contentPadding = PaddingValues(horizontal = 22.dp, vertical = 12.dp),
                                    ) {
                                        Text(
                                            text = if (uiState.authBusy) "Sending…" else "Send code",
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
}

@Composable
private fun TelegramInlineNotice(
    message: String,
    onClick: (() -> Unit)? = null,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(19.dp),
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun TelegramPillInput(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.height(48.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                keyboardOptions = keyboardOptions,
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.onSurface),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
internal fun TelegramChatsListScreen(
    uiState: TelegramUiState,
    mediaLoader: TelegramMediaLoader<ImageBitmap>?,
    onFilterChange: (TelegramChatFilter) -> Unit,
    mounts: TelegramMounts,
    onSearchChange: (String) -> Unit,
    onSearchPlaced: (MountedSearchPill, Boolean) -> Unit,
    onRunSearch: () -> Unit,
    onOpenChat: (String) -> Unit,
    onRefresh: () -> Unit,
    onChatsMenuChange: (Boolean) -> Unit,
    onNewChatClick: () -> Unit,
    onEditProfileClick: () -> Unit,
    onSignOutClick: () -> Unit,
    onApproveProposal: () -> Unit,
    onDeclineProposal: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    val unreadChats = remember(uiState.chats) { TelegramReceiptResolver.unreadChatCount(uiState.chats) }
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
                        text = "Telegram",
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = onNewChatClick,
                        modifier = Modifier.screenPlacement(mounts.newChat, TelegramNewChatMount.Chats, TELEGRAM_NEW_CHAT_LABEL),
                    ) {
                        Icon(
                            Icons.Outlined.Edit,
                            contentDescription = TELEGRAM_NEW_CHAT_LABEL,
                            tint = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                    Box {
                        IconButton(onClick = { onChatsMenuChange(true) }) {
                            Icon(
                                Icons.Rounded.MoreHoriz,
                                contentDescription = TELEGRAM_MENU_LABEL,
                                tint = MaterialTheme.colorScheme.onBackground,
                            )
                        }
                        DropdownMenu(
                            expanded = uiState.chatsMenuOpen,
                            onDismissRequest = { onChatsMenuChange(false) },
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            DropdownMenuItem(
                                text = { Text("Edit profile") },
                                onClick = {
                                    onChatsMenuChange(false)
                                    onEditProfileClick()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(TELEGRAM_REFRESH_LABEL) },
                                onClick = {
                                    onChatsMenuChange(false)
                                    onRefresh()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Disconnect Telegram") },
                                onClick = {
                                    onChatsMenuChange(false)
                                    onSignOutClick()
                                },
                            )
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
                        onPlaced = onSearchPlaced,
                        placeholder = TELEGRAM_SEARCH_LABEL,
                    )
                }
                AlphaSegmentedFilterRail(
                    items = TelegramChatFilter.entries,
                    selected = uiState.filter,
                    labelOf = { it.label },
                    badgeOf = { f -> if (f == TelegramChatFilter.UNREAD) unreadChats else 0 },
                    onSelect = onFilterChange,
                    itemModifier = { Modifier.screenPlacement(mounts.filterTabs, uiState.filter, it.label) },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
        },
    ) { innerPadding ->
        val list = rememberLazyListState()
        LazyColumn(
            state = list,
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(innerPadding),
            contentPadding = PaddingValues(top = 4.dp, bottom = 112.dp),
        ) {
            if (!uiState.errorBanner.isNullOrBlank()) {
                item(key = "tg-error") {
                    StatusInfoBanner(
                        message = uiState.errorBanner,
                        isError = true,
                        onDismiss = onDismissBanner,
                    )
                }
            }

            uiState.pendingProposal?.let { proposal ->
                item(key = "tg-proposal-${proposal.id}") {
                    PendingProposalCard(
                        heading = "Draft waiting for approval",
                        recipientLabel = proposal.title,
                        messageText = proposal.text,
                        busy = uiState.proposalBusy,
                        onApprove = onApproveProposal,
                        onDecline = onDeclineProposal,
                    )
                }
            }

            val searchResults = uiState.searchResults
            if (searchResults != null && uiState.searchQuery.isNotBlank()) {
                if (searchResults.messages.isNotEmpty()) {
                    item(key = "search-msg-hdr") {
                        Text(
                            text = "MATCHING MESSAGES",
                            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                        )
                    }
                    items(searchResults.messages, key = { "hit-${it.chat}-${it.id}" }) { hit ->
                        val matchedChat = uiState.chats.firstOrNull { it.chat == hit.chat }
                            ?: searchResults.chats.firstOrNull { it.chat == hit.chat }
                        val title = matchedChat?.title ?: hit.fromName ?: hit.chat
                        val hitAvatar = rememberTelegramAvatar(
                            mediaLoader = mediaLoader,
                            peer = hit.chat,
                            photoVersion = uiState.chatPhotoVersion(hit.chat, matchedChat, hit),
                        )
                        ChatListRow(
                            title = title.telegramListLabel(),
                            preview = hit.telegramListPreview(),
                            timeLabel = ChatTimeFormatter.formatListTimestamp(hit.epochMs),
                            unreadCount = 0,
                            avatarBitmap = hitAvatar,
                            onClick = { onOpenChat(hit.chat) },
                        )
                    }
                }
            }

            val displayedChats = uiState.displayedChats
            val hasMessageHits = uiState.searchQuery.isNotBlank() && !searchResults?.messages.isNullOrEmpty()
            if (displayedChats.isEmpty() && !hasMessageHits && !uiState.loadingChats) {
                item(key = "tg-empty") {
                    EmptyCenterMessage(
                        title = if (uiState.searchQuery.isBlank()) "No Telegram chats" else "No matching chats",
                        subtitle = if (uiState.searchQuery.isBlank()) {
                            "Start a new chat by username or refresh."
                        } else {
                            "Try another name or keyword."
                        },
                        icon = Icons.AutoMirrored.Rounded.Send,
                    )
                }
            }

            items(displayedChats, key = { it.chat }) { chat ->
                TelegramChatRow(
                    chat = chat,
                    photoVersion = uiState.chatPhotoVersion(chat.chat, chat),
                    isSavedMessages = uiState.isSavedMessages(chat),
                    current = { list.showsItem(chat.chat) },
                    savedRows = mounts.savedRows,
                    mediaLoader = mediaLoader,
                    onClick = { onOpenChat(chat.chat) },
                )
            }
        }
    }
}

internal fun String.telegramListLabel(): String =
    if (OtpRedactionGuard.containsCredential(this)) "Private" else this

internal fun TelegramMessage.telegramListPreview(rowChat: String = chat): String {
    val body = previewText
    return if (chat != rowChat || OtpRedactionGuard.looksLikeSensitiveThread(chat, listOf(body))) {
        "Private message"
    } else body
}

@Composable
private fun TelegramChatRow(
    chat: TelegramChat,
    photoVersion: String?,
    isSavedMessages: Boolean,
    current: () -> Boolean,
    savedRows: ScreenPlacements<String>,
    mediaLoader: TelegramMediaLoader<ImageBitmap>?,
    onClick: () -> Unit,
) {
    val last = chat.lastMessage
    val title = if (isSavedMessages) TELEGRAM_SAVED_LABEL else chat.title.telegramListLabel()
    val isUnread = chat.unread > 0
    val avatarBitmap = if (isSavedMessages) null else rememberTelegramAvatar(mediaLoader, chat.chat, photoVersion)
    val receipt = TelegramReceiptResolver.resolveForChatList(chat)
    val timeLabel = ChatTimeFormatter.formatListTimestamp(last?.epochMs)
    val senderPrefix = when {
        last == null -> null
        last.out -> "You"
        chat.isGroupChat && !last.fromName.isNullOrBlank() -> last.fromName.telegramListLabel()
        else -> null
    }
    val previewBody = last?.telegramListPreview(chat.chat)?.takeIf { it.isNotBlank() } ?: "No messages yet"

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = (if (isSavedMessages) Modifier.screenPlacement(savedRows, chat.chat, TELEGRAM_SAVED_LABEL, current) else Modifier)
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 20.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isSavedMessages) {
                TelegramSavedMessagesBadge(size = 46.dp, iconSize = 21.dp)
            } else {
                CircularAvatarImage(
                    name = title,
                    avatarBitmap = avatarBitmap,
                    size = 46.dp,
                )
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (chat.isBroadcastChannel) {
                            Icon(
                                imageVector = Icons.Outlined.Campaign,
                                contentDescription = "Channel",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .padding(end = 5.dp)
                                    .size(14.dp),
                            )
                        } else if (chat.isGroupChat) {
                            Icon(
                                imageVector = Icons.Outlined.Group,
                                contentDescription = "Group",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .padding(end = 5.dp)
                                    .size(14.dp),
                            )
                        }
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    if (chat.pinned) {
                        Icon(
                            imageVector = Icons.Outlined.PushPin,
                            contentDescription = "Pinned",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .padding(end = 5.dp)
                                .size(13.dp),
                        )
                    } else if (chat.isMuted) {
                        Icon(
                            imageVector = Icons.Outlined.NotificationsOff,
                            contentDescription = "Muted",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .padding(end = 5.dp)
                                .size(13.dp),
                        )
                    }
                    if (receipt != TelegramReceiptState.NONE) {
                        TelegramReceiptIcon(
                            state = receipt,
                            modifier = Modifier.padding(end = 4.dp),
                        )
                    }
                    if (timeLabel.isNotBlank()) {
                        Text(
                            text = timeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (!senderPrefix.isNullOrBlank()) {
                            Text(
                                text = "$senderPrefix: ",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                            )
                        }
                        Text(
                            text = previewBody,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (chat.mentions > 0) {
                        Spacer(modifier = Modifier.width(6.dp))
                        CountBadgePill(text = "@")
                    }
                    if (isUnread) {
                        Spacer(modifier = Modifier.width(6.dp))
                        CountBadgePill(
                            text = if (chat.unread > 99) "99+" else chat.unread.toString(),
                            muted = chat.isMuted,
                        )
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

@Composable
private fun TelegramReceiptIcon(
    state: TelegramReceiptState,
    modifier: Modifier = Modifier,
    onBlueBubble: Boolean = false,
) {
    val tint = if (onBlueBubble) Color.White.copy(alpha = 0.9f) else MaterialTheme.colorScheme.onSurfaceVariant
    when (state) {
        TelegramReceiptState.READ -> Icon(
            imageVector = Icons.Rounded.DoneAll,
            contentDescription = "Read",
            tint = if (onBlueBubble) Color.White else MaterialTheme.colorScheme.onSurface,
            modifier = modifier.size(15.dp),
        )
        TelegramReceiptState.SENT -> Icon(
            imageVector = Icons.Rounded.Done,
            contentDescription = "Sent",
            tint = tint,
            modifier = modifier.size(15.dp),
        )
        TelegramReceiptState.NONE -> Unit
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TelegramConversationScreen(
    chat: TelegramChat,
    uiState: TelegramUiState,
    chatVisit: Long,
    messageFields: ScreenPlacements<Long>,
    mediaLoader: TelegramMediaLoader<ImageBitmap>?,
    onBack: () -> Unit,
    onComposerChange: (String) -> Unit,
    onSendMessage: () -> Unit,
    onRequestAiDraft: () -> Unit,
    onPickPhoto: () -> Unit,
    onPickFile: () -> Unit,
    onClearPendingMedia: () -> Unit,
    onActionTarget: (TelegramMessage?) -> Unit,
    onPhotoViewerChange: (Boolean) -> Unit,
    onStartReply: (TelegramMessage) -> Unit,
    onCancelReply: () -> Unit,
    onStartEdit: (TelegramMessage) -> Unit,
    onCancelEdit: () -> Unit,
    onRequestDeleteMessage: (TelegramMessage) -> Unit,
    onReactToMessage: (Long, String) -> Unit,
    onOpenForward: (TelegramMessage) -> Unit,
    onPinMessage: (Long, Boolean) -> Unit,
    onOpenProfile: (String) -> Unit,
    onToggleMute: () -> Unit,
    onInChatSearchToggle: (Boolean) -> Unit,
    onInChatSearchQueryChange: (String) -> Unit,
    onInChatSearchPlaced: (MountedSearchPill, Boolean) -> Unit,
    onRunInChatSearch: () -> Unit,
    onApproveProposal: () -> Unit,
    onDeclineProposal: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var fullscreenPhoto by remember(mediaLoader, chat.chat, uiState.status?.user?.peerKey) { mutableStateOf<Pair<ImageBitmap, String>?>(null) }
    val listState = rememberLazyListState()
    val isSavedMessages = uiState.isSavedMessages(chat)
    val headerAvatar = if (isSavedMessages) null else rememberTelegramAvatar(mediaLoader, chat.chat, uiState.chatPhotoVersion(chat.chat, chat))
    val pinnedMessage = uiState.activePinnedMessage
    LaunchedEffect(uiState.messages.size) {
        if (uiState.messages.isNotEmpty()) {
            listState.animateScrollToItem(uiState.messages.lastIndex)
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
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                    ),
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = TELEGRAM_BACK_LABEL,
                                tint = MaterialTheme.colorScheme.onBackground,
                            )
                        }
                    },
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onOpenProfile(chat.chat) }
                                .padding(horizontal = 4.dp, vertical = 4.dp),
                        ) {
                            if (isSavedMessages) {
                                TelegramSavedMessagesBadge(size = 36.dp, iconSize = 17.dp)
                            } else {
                                CircularAvatarImage(
                                    name = chat.title,
                                    avatarBitmap = headerAvatar,
                                    size = 36.dp,
                                )
                            }
                            Column {
                                Text(
                                    text = if (isSavedMessages) TELEGRAM_SAVED_LABEL else chat.title.telegramListLabel(),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val subtitle = when {
                                    isSavedMessages -> "Personal cloud storage"
                                    !chat.username.isNullOrBlank() -> "@${chat.username}"
                                    chat.isBroadcastChannel -> "Channel"
                                    chat.isGroupChat -> "Group"
                                    else -> "Telegram"
                                }
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = { onInChatSearchToggle(!uiState.inChatSearchOpen) }) {
                            Icon(
                                Icons.Outlined.Search,
                                contentDescription = TELEGRAM_CHAT_SEARCH_LABEL,
                                tint = MaterialTheme.colorScheme.onBackground,
                            )
                        }
                        IconButton(onClick = onToggleMute) {
                            Icon(
                                imageVector = if (chat.isMuted) {
                                    Icons.Outlined.NotificationsOff
                                } else {
                                    Icons.Outlined.NotificationsActive
                                },
                                contentDescription = if (chat.isMuted) "Unmute chat" else "Mute chat",
                                tint = if (chat.isMuted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onBackground,
                            )
                        }
                    },
                )
                if (uiState.inChatSearchOpen) {
                    Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                        MaterialPillSearchBar(
                            query = uiState.inChatSearchQuery,
                            onQueryChange = { next ->
                                onInChatSearchQueryChange(next)
                                onRunInChatSearch()
                            },
                            onPlaced = onInChatSearchPlaced,
                            placeholder = TELEGRAM_CHAT_QUERY_LABEL,
                        )
                    }
                }
                if (pinnedMessage != null) {
                    TelegramPinnedMessageBanner(
                        excerpt = pinnedMessage.previewText,
                        busy = uiState.pinningMessage,
                        onJump = {
                            val idx = uiState.messages.indexOfFirst { it.id == pinnedMessage.id }
                            if (idx >= 0) {
                                scope.launch { listState.animateScrollToItem(idx) }
                            }
                        },
                        onUnpin = { onPinMessage(pinnedMessage.id, true) },
                    )
                }
                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
            }
        },
        bottomBar = {
            if (chat.canPost) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.background),
                ) {
                    uiState.editingMessage?.let { editing ->
                        TelegramComposerContextBanner(
                            title = "Editing message",
                            detail = editing.text,
                            busy = uiState.sendingMessage,
                            onClear = onCancelEdit,
                        )
                    } ?: uiState.replyingToMessage?.let { replying ->
                        val replySender = if (replying.out) "You" else replying.fromName ?: chat.title
                        TelegramComposerContextBanner(
                            title = "Replying to $replySender",
                            detail = replying.text,
                            busy = false,
                            onClear = onCancelReply,
                        )
                    }
                    uiState.pendingMedia?.let { media ->
                        val sizeLabel = TelegramMediaPolicy.formatSize(media.sizeBytes)
                        val detail = listOfNotNull(
                            media.kind.label,
                            sizeLabel.takeIf { it.isNotBlank() },
                            if (uiState.sendingMedia) "Uploading…" else null,
                        ).joinToString(" | ")
                        TelegramComposerContextBanner(
                            title = media.fileName,
                            detail = detail,
                            busy = uiState.sendingMedia,
                            onClear = onClearPendingMedia,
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
                                        enabled = !uiState.sendingMedia && !uiState.sendingMessage,
                                        onClick = onPickPhoto,
                                    ),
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
                                    Text(
                                        text = "Photo",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable(
                                        enabled = !uiState.sendingMedia && !uiState.sendingMessage,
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
                                        text = "File",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.weight(1f))
                            Text(
                                text = if (uiState.sendingMedia) {
                                    "Sending media…"
                                } else if (uiState.pendingMedia != null) {
                                    "Ready to send"
                                } else {
                                    "Max 4 MB"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    ChatComposerBar(
                        visit = chatVisit,
                        fieldModifier = Modifier.screenPlacement(messageFields, chatVisit, TELEGRAM_MESSAGE_FIELD_LABEL),
                        value = uiState.composerText,
                        placeholder = when {
                            uiState.editingMessage != null -> "Edit message"
                            uiState.pendingMedia != null -> "Add a caption (optional)"
                            uiState.replyingToMessage != null -> "Reply"
                            else -> TELEGRAM_MESSAGE_FIELD_LABEL
                        },
                        onValueChange = onComposerChange,
                        onSend = onSendMessage,
                        onRequestAiDraft = if (uiState.editingMessage == null) onRequestAiDraft else null,
                        isDraftLoading = uiState.draftingReply,
                        isSending = uiState.sendingMessage || uiState.sendingMedia,
                        sendEnabled = uiState.canSendMessage,
                        aiDraftLabel = TELEGRAM_AI_DRAFT_LABEL,
                    )
                }
            } else {
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(bottom = 96.dp),
                ) {
                    Column {
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                        Text(
                            text = "Broadcast channel is read-only.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        val displayMessages = uiState.visibleSearchHits ?: uiState.messages
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        ) {
            if (!uiState.errorBanner.isNullOrBlank()) {
                item(key = "conv-err") {
                    StatusInfoBanner(
                        message = uiState.errorBanner,
                        isError = true,
                        onDismiss = onDismissBanner,
                    )
                }
            }
            if (!uiState.statusMessage.isNullOrBlank()) {
                item(key = "conv-status") {
                    StatusInfoBanner(
                        message = uiState.statusMessage,
                        isError = false,
                        onDismiss = onDismissBanner,
                    )
                }
            }
            uiState.pendingProposal?.takeIf { it.chat == chat.chat }?.let { proposal ->
                item(key = "conv-proposal-${proposal.id}") {
                    PendingProposalCard(
                        heading = "Draft for ${chat.title}",
                        recipientLabel = proposal.title,
                        messageText = proposal.text,
                        busy = uiState.proposalBusy,
                        onApprove = onApproveProposal,
                        onDecline = onDeclineProposal,
                    )
                }
            }
            if (uiState.loadingMessages && displayMessages.isEmpty()) {
                item(key = "conv-loading") {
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
            itemsIndexed(displayMessages, key = { _, msg -> msg.id }) { index, msg ->
                val prev = displayMessages.getOrNull(index - 1)
                val next = displayMessages.getOrNull(index + 1)
                val dateLabel = ChatTimeFormatter.formatDateGroup(msg.epochMs)
                val prevDateLabel = prev?.let { ChatTimeFormatter.formatDateGroup(it.epochMs) }
                val showDate = prev == null || prevDateLabel != dateLabel
                val groupedPrev = prev != null && !showDate && prev.out == msg.out && prev.fromName == msg.fromName
                val groupedNext = next != null && next.out == msg.out && next.fromName == msg.fromName &&
                    ChatTimeFormatter.formatDateGroup(next.epochMs) == dateLabel
                val receipt = TelegramReceiptResolver.resolveForMessage(
                    message = msg,
                    chat = chat,
                    conversationMessages = uiState.messages,
                )
                val replyTarget = TelegramReceiptResolver.findReplyTarget(uiState.messages, msg.replyTo)

                if (showDate) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = dateLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.height(if (groupedPrev) 3.dp else 8.dp))
                }

                val senderAvatar = if (!msg.out && chat.isGroupChat && !groupedPrev) {
                    rememberTelegramAvatar(mediaLoader, msg.from, msg.fromPhotoVersion)
                } else {
                    null
                }
                TelegramMessageBubble(
                    message = msg,
                    mediaLoader = mediaLoader,
                    senderName = if (!msg.out && chat.kind != "DirectMessage" && !groupedPrev) msg.fromName else null,
                    showGroupAvatarSlot = !msg.out && chat.isGroupChat,
                    showGroupAvatar = !msg.out && chat.isGroupChat && !groupedPrev,
                    senderAvatar = senderAvatar,
                    replyTarget = replyTarget,
                    replyFallbackTitle = chat.title,
                    timeLabel = ChatTimeFormatter.formatBubbleTime(msg.epochMs),
                    receipt = receipt,
                    groupedWithPrev = groupedPrev,
                    groupedWithNext = groupedNext,
                    canPost = chat.canPost,
                    onLongPress = { onActionTarget(msg) },
                    onTapReaction = { emoji -> onReactToMessage(msg.id, emoji) },
                    onTapPhoto = { img, caption ->
                        onPhotoViewerChange(true)
                        fullscreenPhoto = img to caption
                    },
                )
            }
        }
    }

    fullscreenPhoto?.let { (bitmap, caption) ->
        DisposableEffect(Unit) { onDispose { onPhotoViewerChange(false) } }
        TelegramFullscreenImageDialog(
            image = bitmap,
            caption = caption,
            onDismiss = { fullscreenPhoto = null },
        )
    }

    uiState.actionTarget?.let { target ->
        val isPinnedTarget = uiState.activePinnedMessageId == target.id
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
                if (chat.canPost) {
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
                }
                ListItem(
                    leadingContent = { Icon(Icons.AutoMirrored.Outlined.Forward, contentDescription = null) },
                    headlineContent = { Text("Forward") },
                    modifier = Modifier.clickable {
                        onActionTarget(null)
                        onOpenForward(target)
                    },
                )
                if (chat.canPost) {
                    ListItem(
                        leadingContent = { Icon(Icons.Outlined.PushPin, contentDescription = null) },
                        headlineContent = { Text(if (isPinnedTarget) "Unpin message" else "Pin message") },
                        modifier = Modifier.clickable {
                            onActionTarget(null)
                            onPinMessage(target.id, isPinnedTarget)
                        },
                    )
                }
                if (target.text.isNotBlank()) {
                    ListItem(
                        leadingContent = { Icon(Icons.Outlined.ContentCopy, contentDescription = null) },
                        headlineContent = { Text("Copy text") },
                        modifier = Modifier.clickable {
                            ChatClipboardHelper.copyText(context, "Telegram message", target.text)
                            onActionTarget(null)
                        },
                    )
                }
                if (chat.canPost && target.out) {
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
}

@Composable
private fun TelegramComposerContextBanner(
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TelegramMessageBubble(
    message: TelegramMessage,
    mediaLoader: TelegramMediaLoader<ImageBitmap>?,
    senderName: String?,
    showGroupAvatarSlot: Boolean,
    showGroupAvatar: Boolean,
    senderAvatar: ImageBitmap?,
    replyTarget: TelegramMessage?,
    replyFallbackTitle: String,
    timeLabel: String,
    receipt: TelegramReceiptState,
    groupedWithPrev: Boolean,
    groupedWithNext: Boolean,
    canPost: Boolean,
    onLongPress: () -> Unit,
    onTapReaction: (String) -> Unit,
    onTapPhoto: (ImageBitmap, String) -> Unit,
) {
    val hasInlineImage = message.media?.isInlineImage == true
    val (inlineBitmap, inlineLoading) = rememberTelegramInlineImage(
        mediaLoader = mediaLoader,
        chat = message.chat,
        messageId = message.id,
        media = message.media,
    )
    val shape = if (message.out) {
        RoundedCornerShape(
            topStart = 18.dp,
            topEnd = if (groupedWithPrev) 6.dp else 18.dp,
            bottomStart = 18.dp,
            bottomEnd = if (groupedWithNext) 6.dp else 4.dp,
        )
    } else {
        RoundedCornerShape(
            topStart = if (groupedWithPrev) 6.dp else 18.dp,
            topEnd = 18.dp,
            bottomStart = if (groupedWithNext) 6.dp else 4.dp,
            bottomEnd = 18.dp,
        )
    }
    val bubbleColor = if (message.out) AlphaBrandBlue else MaterialTheme.colorScheme.surfaceContainerHigh
    val contentColor = if (message.out) Color.White else MaterialTheme.colorScheme.onSurface
    val mutedColor = if (message.out) Color.White.copy(alpha = 0.78f) else MaterialTheme.colorScheme.onSurfaceVariant
    val inlineCompact = !hasInlineImage &&
        !message.text.contains('\n') &&
        message.text.length <= 22 &&
        senderName.isNullOrBlank() &&
        replyTarget == null &&
        message.reactions.isEmpty()

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (message.out) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Bottom,
    ) {
        if (showGroupAvatarSlot) {
            if (showGroupAvatar) {
                CircularAvatarImage(
                    name = message.fromName ?: replyFallbackTitle,
                    avatarBitmap = senderAvatar,
                    size = 28.dp,
                )
            } else {
                Spacer(modifier = Modifier.width(28.dp))
            }
            Spacer(modifier = Modifier.width(8.dp))
        }
        Surface(
            shape = shape,
            color = bubbleColor,
            contentColor = contentColor,
            modifier = Modifier
                .widthIn(max = 304.dp)
                .clip(shape)
                .chatMessageActions(onLongPress),
        ) {
            if (inlineCompact) {
                Row(
                    modifier = Modifier.padding(start = 13.dp, end = 10.dp, top = 8.dp, bottom = 7.dp),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = message.text,
                        style = MaterialTheme.typography.bodyLarge,
                        color = contentColor,
                    )
                    TelegramInlineMeta(
                        edited = message.editDateSec != null,
                        timeLabel = timeLabel,
                        receipt = receipt,
                        color = mutedColor,
                        onBlueBubble = message.out,
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .width(IntrinsicSize.Max)
                        .padding(start = 13.dp, end = 11.dp, top = 8.dp, bottom = 7.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (!senderName.isNullOrBlank()) {
                        Text(
                            text = senderName,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = contentColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (replyTarget != null) {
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
                                    text = if (replyTarget.out) "You" else replyTarget.fromName ?: replyFallbackTitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = contentColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = replyTarget.previewText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = mutedColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    if (hasInlineImage) {
                        if (inlineBitmap != null) {
                            Image(
                                bitmap = inlineBitmap,
                                contentDescription = message.text.ifBlank { message.media?.displayLabel ?: "Photo" },
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .widthIn(min = 180.dp, max = 276.dp)
                                    .heightIn(min = 120.dp, max = 260.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { onTapPhoto(inlineBitmap, message.text) },
                            )
                        } else if (inlineLoading) {
                            Box(
                                modifier = Modifier
                                    .width(200.dp)
                                    .height(140.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(contentColor.copy(alpha = 0.08f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(22.dp),
                                    strokeWidth = 2.dp,
                                    color = contentColor,
                                )
                            }
                        } else {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(contentColor.copy(alpha = 0.1f))
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Image,
                                    contentDescription = null,
                                    tint = contentColor,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = message.media?.displayLabel ?: "Photo",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = contentColor,
                                )
                            }
                        }
                    }
                    if (message.text.isNotBlank()) {
                        Text(
                            text = message.text,
                            style = MaterialTheme.typography.bodyLarge,
                            color = contentColor,
                            lineHeight = 21.sp,
                        )
                    }
                    if (message.reactions.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(top = 2.dp),
                        ) {
                            message.reactions.forEach { reaction ->
                                Surface(
                                    shape = CircleShape,
                                    color = if (reaction.chosen) contentColor.copy(alpha = 0.22f) else contentColor.copy(alpha = 0.1f),
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .then(if (canPost) Modifier.clickable { onTapReaction(reaction.emoji) } else Modifier),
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TelegramInlineMeta(
                            edited = message.editDateSec != null,
                            timeLabel = timeLabel,
                            receipt = receipt,
                            color = mutedColor,
                            onBlueBubble = message.out,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TelegramInlineMeta(
    edited: Boolean,
    timeLabel: String,
    receipt: TelegramReceiptState,
    color: Color,
    onBlueBubble: Boolean,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        if (edited) {
            Text(
                text = "edited",
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                fontStyle = FontStyle.Italic,
                color = color,
            )
        }
        if (timeLabel.isNotBlank()) {
            Text(
                text = timeLabel,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 11.sp,
                color = color,
            )
        }
        TelegramReceiptIcon(state = receipt, onBlueBubble = onBlueBubble)
    }
}

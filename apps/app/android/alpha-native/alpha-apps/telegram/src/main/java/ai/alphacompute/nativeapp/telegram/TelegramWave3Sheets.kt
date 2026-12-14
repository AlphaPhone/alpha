package ai.alphacompute.nativeapp.telegram

import ai.alphacompute.nativeapp.chatkit.ChatClipboardHelper
import ai.alphacompute.nativeapp.chatkit.CircularAvatarImage
import ai.alphacompute.nativeapp.chatkit.StatusInfoBanner
import ai.alphacompute.nativeapp.chatkit.decodeBoundedImageBitmap
import ai.alphacompute.nativeapp.common.ui.AlphaBrandBlue
import ai.alphacompute.nativeapp.common.ui.MaterialPillSearchBar
import ai.alphacompute.nativeapp.common.ui.alphaSheetInsets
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Forward
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun TelegramSavedMessagesBadge(
    size: Dp,
    iconSize: Dp,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(AlphaBrandBlue),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Outlined.Bookmark,
            contentDescription = "Saved Messages",
            tint = Color.White,
            modifier = Modifier.size(iconSize),
        )
    }
}

@Composable
internal fun TelegramPinnedMessageBanner(
    excerpt: String,
    busy: Boolean,
    onJump: () -> Unit,
    onUnpin: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onJump)
                .padding(start = 16.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(28.dp)
                    .background(AlphaBrandBlue, RoundedCornerShape(2.dp)),
            )
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PushPin,
                        contentDescription = null,
                        tint = AlphaBrandBlue,
                        modifier = Modifier.size(12.dp),
                    )
                    Text(
                        text = "Pinned message",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = AlphaBrandBlue,
                    )
                }
                Text(
                    text = excerpt.ifBlank { "Message" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .padding(end = 8.dp)
                        .size(16.dp),
                    strokeWidth = 2.dp,
                    color = AlphaBrandBlue,
                )
            } else {
                IconButton(onClick = onUnpin, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = "Unpin message",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TelegramPeerProfileSheet(
    uiState: TelegramUiState,
    mediaLoader: TelegramMediaLoader<ImageBitmap>?,
    onOpenChat: (String) -> Unit,
    onToggleMute: () -> Unit,
    onLoadMoreMembers: () -> Unit,
    onRetry: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val targetChatId = uiState.profileTargetChat ?: return
    val context = LocalContext.current
    val loaded = uiState.loadedProfile?.takeIf { it.chat == targetChatId }
    val knownChat = uiState.chats.firstOrNull { it.chat == targetChatId }
        ?: uiState.openedFromChat?.takeIf { it.chat == targetChatId }
    val ownerPeer = uiState.status?.user?.peerKey
    val isSaved = ownerPeer != null && ownerPeer == targetChatId
    val displayTitle = if (isSaved) "Saved Messages" else loaded?.title ?: knownChat?.title ?: targetChatId
    val rawHandle = if (isSaved) null else loaded?.username ?: knownChat?.username
    val handle = rawHandle?.trim()?.removePrefix("@")?.takeIf { it.isNotEmpty() }?.let { "@$it" }
    val photoVersion = loaded?.photoVersion ?: knownChat?.photoVersion
    val avatarBitmap = if (isSaved) null else rememberTelegramAvatar(mediaLoader, targetChatId, photoVersion)
    val subtitle = listOfNotNull(
        loaded?.memberCountLabel,
        when {
            loaded?.kind.equals("BroadcastChannel", ignoreCase = true) -> "Channel"
            loaded?.kind.equals("GroupChat", ignoreCase = true) || loaded?.kind.equals("Supergroup", ignoreCase = true) -> "Group"
            else -> null
        },
    ).distinct().joinToString(" | ")

    ModalBottomSheet(
        contentWindowInsets = { alphaSheetInsets() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (isSaved) {
                TelegramSavedMessagesBadge(size = 68.dp, iconSize = 30.dp)
            } else {
                CircularAvatarImage(name = displayTitle, avatarBitmap = avatarBitmap, size = 68.dp)
            }
            Text(
                text = displayTitle,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (handle != null) {
                Text(
                    text = handle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = AlphaBrandBlue,
                    fontWeight = FontWeight.Medium,
                )
            }
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (handle != null) {
                    OutlinedButton(
                        onClick = { ChatClipboardHelper.copyText(context, "Telegram handle", handle) },
                        shape = CircleShape,
                    ) {
                        Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Copy handle")
                    }
                }
                if (knownChat != null && knownChat.chat == uiState.activeChatId && !isSaved) {
                    OutlinedButton(
                        onClick = onToggleMute,
                        shape = CircleShape,
                    ) {
                        Icon(
                            imageVector = if (knownChat.isMuted) Icons.Outlined.NotificationsActive else Icons.Outlined.NotificationsOff,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (knownChat.isMuted) "Unmute" else "Mute")
                    }
                }
            }

            if (uiState.profileLoading && loaded == null) {
                CircularProgressIndicator(
                    modifier = Modifier.padding(vertical = 12.dp),
                    color = AlphaBrandBlue,
                )
            }

            if (!uiState.profileError.isNullOrBlank()) {
                StatusInfoBanner(
                    message = uiState.profileError,
                    isError = true,
                    actionLabel = "Retry",
                    onAction = { onRetry(targetChatId) },
                )
            }

            if (loaded != null && (!loaded.about.isNullOrBlank() || !loaded.phone.isNullOrBlank() || (loaded.commonChatsCount ?: 0) > 0)) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        loaded.about?.takeIf { it.isNotBlank() }?.let { bio ->
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "Bio",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = bio,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                        loaded.phone?.takeIf { it.isNotBlank() }?.let { phone ->
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "Phone",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = phone,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                        val commonCount = loaded.commonChatsCount ?: 0
                        if (commonCount > 0) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Group,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = if (commonCount == 1) "1 group in common" else "$commonCount groups in common",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            val isGroup = loaded?.kind.equals("GroupChat", ignoreCase = true) ||
                loaded?.kind.equals("Supergroup", ignoreCase = true)
            if (loaded != null && (isGroup || loaded.members.isNotEmpty() || !loaded.canViewMembers)) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = loaded.memberCount?.let { "MEMBERS ($it)" } ?: "MEMBERS",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!loaded.canViewMembers) {
                        Text(
                            text = "Member list is not visible for this chat.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else if (loaded.members.isEmpty() && !uiState.profileLoading) {
                        Text(
                            text = "No members listed.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        loaded.members.forEach { member ->
                            val isSelf = ownerPeer != null && member.id == ownerPeer
                            val canOpenDm = !isSelf && member.id.startsWith("user:")
                            val memberAvatar = rememberTelegramAvatar(mediaLoader, member.id, member.photoVersion)
                            ListItem(
                                leadingContent = {
                                    CircularAvatarImage(name = member.name, avatarBitmap = memberAvatar, size = 36.dp)
                                },
                                headlineContent = {
                                    Text(if (isSelf) "${member.name} (you)" else member.name)
                                },
                                supportingContent = member.username?.takeIf { it.isNotBlank() }?.let { uname ->
                                    { Text("@${uname.removePrefix("@")}") }
                                },
                                trailingContent = member.roleBadge?.let { badge ->
                                    {
                                        Surface(
                                            shape = CircleShape,
                                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        ) {
                                            Text(
                                                text = badge,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                            )
                                        }
                                    }
                                },
                                modifier = if (canOpenDm) {
                                    Modifier.clickable {
                                        onDismiss()
                                        onOpenChat(member.id)
                                    }
                                } else {
                                    Modifier
                                },
                            )
                        }
                        if (loaded.nextMembersOffset != null) {
                            TextButton(
                                onClick = onLoadMoreMembers,
                                enabled = !uiState.profileLoading,
                                modifier = Modifier.align(Alignment.CenterHorizontally),
                            ) {
                                Text("Load more members")
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TelegramEditProfileSheet(
    uiState: TelegramUiState,
    mediaLoader: TelegramMediaLoader<ImageBitmap>?,
    onPickProfilePhoto: () -> Unit,
    onClearProfilePhoto: () -> Unit,
    onSave: (firstName: String, lastName: String, about: String) -> Unit,
    onDismiss: () -> Unit,
) {
    if (!uiState.editProfileOpen) return
    val owner = uiState.status?.user
    var firstName by remember(uiState.editProfileOpen, owner?.firstName) {
        mutableStateOf(owner?.firstName.orEmpty())
    }
    var lastName by remember(uiState.editProfileOpen, owner?.lastName) {
        mutableStateOf(owner?.lastName.orEmpty())
    }
    var about by remember(uiState.editProfileOpen, uiState.meAbout) {
        mutableStateOf(uiState.meAbout.orEmpty())
    }
    val existingAvatar = rememberTelegramAvatar(mediaLoader, owner?.peerKey, owner?.photoVersion)
    val stagedBitmap = remember(uiState.stagedProfilePhoto) {
        uiState.stagedProfilePhoto?.bytes?.let { decodeBoundedImageBitmap(it, maxDimensionPx = 256) }
    }
    val shownAvatar = when {
        stagedBitmap != null -> stagedBitmap
        uiState.clearProfilePhoto -> null
        else -> existingAvatar
    }
    val hasPhotoToClear = !uiState.clearProfilePhoto &&
        (uiState.stagedProfilePhoto != null || existingAvatar != null || !owner?.photoVersion.isNullOrBlank())

    ModalBottomSheet(
        contentWindowInsets = { alphaSheetInsets() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Edit profile",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                CircularAvatarImage(
                    name = firstName.ifBlank { owner?.displayName ?: "You" },
                    avatarBitmap = shownAvatar,
                    size = 64.dp,
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = onPickProfilePhoto,
                        enabled = !uiState.savingProfile,
                        shape = CircleShape,
                    ) {
                        Icon(Icons.Outlined.Image, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Change photo")
                    }
                    if (hasPhotoToClear) {
                        TextButton(
                            onClick = onClearProfilePhoto,
                            enabled = !uiState.savingProfile,
                        ) {
                            Icon(
                                Icons.Outlined.Delete,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Remove photo", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }

            if (!uiState.editProfileError.isNullOrBlank()) {
                StatusInfoBanner(
                    message = uiState.editProfileError,
                    isError = true,
                    modifier = Modifier.padding(horizontal = 0.dp),
                )
            }

            OutlinedTextField(
                value = firstName,
                onValueChange = { firstName = it.take(64) },
                label = { Text("First name") },
                singleLine = true,
                enabled = !uiState.savingProfile,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = lastName,
                onValueChange = { lastName = it.take(64) },
                label = { Text("Last name (optional)") },
                singleLine = true,
                enabled = !uiState.savingProfile,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = about,
                onValueChange = { about = it.take(140) },
                label = { Text("Bio (${about.length}/140)") },
                minLines = 2,
                maxLines = 4,
                enabled = !uiState.savingProfile,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onDismiss,
                    enabled = !uiState.savingProfile,
                ) {
                    Text("Cancel")
                }
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = { onSave(firstName, lastName, about) },
                    enabled = !uiState.savingProfile && firstName.isNotBlank(),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AlphaBrandBlue,
                        contentColor = Color.White,
                    ),
                ) {
                    if (uiState.savingProfile) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = Color.White,
                        )
                    } else {
                        Text("Save profile")
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TelegramForwardSheet(
    uiState: TelegramUiState,
    mediaLoader: TelegramMediaLoader<ImageBitmap>?,
    onForwardTo: (targetChatId: String, dropAuthor: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val msg = uiState.forwardingMessage ?: return
    var query by remember(msg.id) { mutableStateOf("") }
    var dropAuthor by remember(msg.id) { mutableStateOf(false) }
    val needle = query.trim().lowercase()
    val destinations = remember(uiState.chats, needle, uiState.status?.user?.id) {
        uiState.chats.filter { chat ->
            if (!chat.canPost) return@filter false
            if (needle.isEmpty()) return@filter true
            val title = if (uiState.isSavedMessages(chat)) "Saved Messages" else chat.title
            title.lowercase().contains(needle) || chat.username?.lowercase()?.contains(needle) == true
        }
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
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Forward message",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = msg.previewText.ifBlank { "Message" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = uiState.forwardingToChatId == null) { dropAuthor = !dropAuthor },
            ) {
                Checkbox(
                    checked = dropAuthor,
                    onCheckedChange = { dropAuthor = it },
                    enabled = uiState.forwardingToChatId == null,
                )
                Text(
                    text = "Hide sender name",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            MaterialPillSearchBar(
                query = query,
                onQueryChange = { query = it },
                placeholder = "Search chats",
            )
            if (!uiState.forwardError.isNullOrBlank()) {
                StatusInfoBanner(
                    message = uiState.forwardError,
                    isError = true,
                    modifier = Modifier.padding(horizontal = 0.dp),
                )
            }
            if (destinations.isEmpty()) {
                Text(
                    text = "No chats available",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(vertical = 16.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp),
                    contentPadding = PaddingValues(bottom = 12.dp),
                ) {
                    items(destinations, key = { it.chat }) { dest ->
                        val saved = uiState.isSavedMessages(dest)
                        val label = if (saved) "Saved Messages" else dest.title
                        val avatar = if (saved) null else rememberTelegramAvatar(mediaLoader, dest.chat, dest.photoVersion)
                        val sendingHere = uiState.forwardingToChatId == dest.chat
                        ListItem(
                            leadingContent = {
                                if (saved) {
                                    TelegramSavedMessagesBadge(size = 38.dp, iconSize = 18.dp)
                                } else {
                                    CircularAvatarImage(name = label, avatarBitmap = avatar, size = 38.dp)
                                }
                            },
                            headlineContent = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            supportingContent = dest.username?.takeIf { !saved && it.isNotBlank() }?.let { uname ->
                                { Text("@${uname.removePrefix("@")}") }
                            },
                            trailingContent = {
                                if (sendingHere) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = AlphaBrandBlue,
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Outlined.Forward,
                                        contentDescription = "Forward",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            },
                            modifier = Modifier.clickable(enabled = uiState.forwardingToChatId == null) {
                                onForwardTo(dest.chat, dropAuthor)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun TelegramFullscreenImageDialog(
    image: ImageBitmap,
    caption: String,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .clickable(onClick = onDismiss),
        ) {
            Image(
                bitmap = image,
                contentDescription = caption.ifBlank { "Photo preview" },
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(vertical = 56.dp),
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(12.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.6f)),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "Close photo",
                    tint = Color.White,
                )
            }
            if (caption.isNotBlank()) {
                Surface(
                    color = Color.Black.copy(alpha = 0.72f),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .navigationBarsPadding(),
                ) {
                    Text(
                        text = caption,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                    )
                }
            }
        }
    }
}

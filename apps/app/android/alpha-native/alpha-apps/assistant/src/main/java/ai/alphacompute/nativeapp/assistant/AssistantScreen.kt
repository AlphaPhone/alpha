package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.ipc.AgentConnectionState
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.ToolCallReceipt
import ai.alphacompute.nativeapp.common.ipc.ToolReceiptCategory
import ai.alphacompute.nativeapp.common.ipc.TransportMode
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Message
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AssistantScreen(
    uiState: AssistantUiState,
    connectionState: AgentConnectionState,
    navigation: AssistantScreenNavigation,
    onSelectThread: (String) -> Unit,
    onNewThread: () -> Unit,
    onComposerChange: (String) -> Unit,
    onSendPrompt: () -> Unit,
    onOpenVoice: () -> Unit,
    onCloseVoice: (Long, AssistantUiState?) -> Boolean,
    onVoiceTranscriptChange: (Long, String) -> Unit,
    onSubmitVoiceTranscript: (Long, String) -> Unit,
    onRuntimeSheetOpenChange: (Boolean) -> Unit,
    onRemoveScreenshot: (String) -> Unit = {},
    onRetryLastPrompt: () -> Unit,
) {
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val runtimeSheetState = if (uiState.isRuntimeSheetOpen) rememberModalBottomSheetState(skipPartiallyExpanded = true) else null
    val voice = uiState.voiceInput
    val voiceSheetState = if (voice == null) null else key(uiState.voiceVisit) {
        rememberModalBottomSheetState(skipPartiallyExpanded = true)
    }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val activeTurns = uiState.activeThread?.turns.orEmpty()
    val effectiveModelLabel = connectionState.modelLabel.ifBlank { AlphaBinderContract.DEFAULT_LOCAL_MODEL }
    val navigate: suspend (AssistantNavigationControl) -> Boolean = navigate@{ control ->
        when (control) {
            AssistantNavigationControl.OPEN_THREADS -> drawerState.open()
            AssistantNavigationControl.CLOSE_THREADS -> drawerState.close()
            AssistantNavigationControl.OPEN_RUNTIME -> onRuntimeSheetOpenChange(true)
            AssistantNavigationControl.CLOSE_RUNTIME -> onRuntimeSheetOpenChange(false)
            AssistantNavigationControl.CLOSE_VOICE_INPUT ->
                return@navigate onCloseVoice(uiState.voiceVisit, uiState)
        }
        true
    }
    val drawerSettled = !drawerState.isAnimationRunning && drawerState.targetValue == drawerState.currentValue
    val drawerPosition = drawerState.currentOffset
    val runtimeExpanded = runtimeSheetState != null && runtimeSheetState.currentValue == SheetValue.Expanded &&
        runtimeSheetState.targetValue == SheetValue.Expanded
    val voiceExpanded = voiceSheetState != null && voiceSheetState.currentValue == SheetValue.Expanded &&
        voiceSheetState.targetValue == SheetValue.Expanded
    SideEffect {
        navigation.committed(uiState, {
            val chatDrawn = drawerState.isClosed && navigation.drawerWidth > 0 &&
                drawerPosition == -navigation.drawerWidth.toFloat()
            when {
                !drawerSettled -> null
                voiceSheetState != null -> AssistantPanel.VOICE_FALLBACK.takeIf {
                    voiceExpanded && chatDrawn && runtimeSheetState == null && uiState.canFillVoicePrompt
                }
                runtimeSheetState != null -> AssistantPanel.RUNTIME.takeIf { runtimeExpanded }
                drawerState.isOpen && drawerPosition == 0f -> AssistantPanel.THREADS
                chatDrawn -> AssistantPanel.CHAT
                else -> null
            }
        }) { control ->
            withContext(scope.coroutineContext.minusKey(Job)) { navigate(control) }
        }
    }

    LaunchedEffect(activeTurns.size, uiState.isSending, uiState.lastError, uiState.activeThreadId) {
        val extraCount = (if (uiState.isSending) 1 else 0) + (if (uiState.lastError != null && !uiState.isSending) 1 else 0)
        val totalItems = activeTurns.size + extraCount
        if (totalItems > 0) {
            listState.animateScrollToItem(totalItems - 1)
        }
    }

    BackHandler(enabled = drawerState.isOpen) {
        scope.launch { navigate(AssistantNavigationControl.CLOSE_THREADS) }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(
                drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.onSizeChanged { navigation.drawerMeasured(it.width) },
            ) {
                Spacer(modifier = Modifier.height(16.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Alpha",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FilledTonalButton(
                            onClick = {
                                onNewThread()
                                scope.launch { navigate(AssistantNavigationControl.CLOSE_THREADS) }
                            },
                            modifier = Modifier.assistantControl(navigation, AssistantNewThreadControl),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Edit,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(AssistantNewThreadControl.label, style = MaterialTheme.typography.labelLarge)
                        }
                        val close = AssistantNavigationControl.CLOSE_THREADS
                        IconButton(
                            onClick = { scope.launch { navigate(close) } },
                            modifier = Modifier.assistantControl(navigation, close),
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = close.label)
                        }
                    }
                }
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                Text(
                    text = "Recent",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
                if (uiState.threads.isEmpty()) {
                    Text(
                        text = "No conversations yet",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                    )
                } else {
                    uiState.threads.forEach { thread ->
                        NavigationDrawerItem(
                            label = {
                                Column {
                                    Text(
                                        text = thread.title,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodyLarge,
                                    )
                                    Text(
                                        text = thread.updatedLabel,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            },
                            selected = thread.id == uiState.activeThreadId,
                            onClick = {
                                onSelectThread(thread.id)
                                scope.launch { navigate(AssistantNavigationControl.CLOSE_THREADS) }
                            },
                            modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding),
                        )
                    }
                }
            }
        },
    ) {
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
                        val threads = AssistantNavigationControl.OPEN_THREADS
                        IconButton(
                            onClick = { scope.launch { navigate(threads) } },
                            modifier = Modifier.assistantControl(navigation, threads),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Menu,
                                contentDescription = threads.label,
                            )
                        }
                    },
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "Alpha",
                                style = MaterialTheme.typography.titleLarge,
                                maxLines = 1,
                            )
                            val runtime = AssistantNavigationControl.OPEN_RUNTIME
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable { scope.launch { navigate(runtime) } }
                                    .semantics { contentDescription = runtime.label }
                                    .assistantControl(navigation, runtime),
                            ) {
                                Text(
                                    text = effectiveModelLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = onNewThread) {
                            Icon(
                                imageVector = Icons.Outlined.Edit,
                                contentDescription = "New thread",
                            )
                        }
                    },
                )
            },
            bottomBar = {
                // Single-line Material 3 composer docked cleanly at bottom: ZERO suggestion chips, ZERO helper text.
                AssistantBottomComposer(
                    navigation = navigation,
                    value = uiState.composerText,
                    attachedScreenshots = uiState.attachedScreenshots,
                    onValueChange = onComposerChange,
                    onRemoveScreenshot = onRemoveScreenshot,
                    onSend = onSendPrompt,
                    sendEnabled = uiState.canSendPrompt,
                )
            },
            floatingActionButton = {
                FloatingActionButton(
                    onClick = onOpenVoice,
                    shape = RoundedCornerShape(16.dp),
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 2.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = "Voice",
                    )
                }
            },
        ) { innerPadding ->
            if (activeTurns.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(horizontal = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "Alpha",
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                        )
                        Text(
                            text = "Ask anything or share from any app.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 12.dp,
                        bottom = 88.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    items(activeTurns, key = { it.id }) { turn ->
                        when (turn.author) {
                            TurnAuthor.USER -> UserTurnBubble(turn = turn)
                            TurnAuthor.ASSISTANT -> AssistantTurnBlock(turn = turn)
                        }
                    }
                    if (uiState.isSending) {
                        item(key = "assistant-thinking") {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                )
                                Text(
                                    text = "Alpha is thinking...",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    val sendError = uiState.lastError
                    if (sendError != null && !uiState.isSending) {
                        item(key = "assistant-error") {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.ErrorOutline,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Text(
                                        text = sendError,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f),
                                    )
                                    val retryPrompt = uiState.retryablePrompt
                                    if (!retryPrompt.isNullOrBlank()) {
                                        TextButton(onClick = onRetryLastPrompt) {
                                            Icon(
                                                imageVector = Icons.Outlined.Refresh,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("Retry")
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

    if (voice != null && voiceSheetState != null) {
        key(uiState.voiceVisit) {
            VoiceCaptureBottomSheet(
                transcript = voice.transcript,
                voiceMode = voice.mode,
                sheetState = voiceSheetState,
                navigation = navigation,
                canFillPrompt = uiState.canFillVoicePrompt,
                canCloseEmptyInput = uiState.canCloseEmptyVoiceInput,
                modelLabel = effectiveModelLabel,
                onTranscriptChange = { onVoiceTranscriptChange(uiState.voiceVisit, it) },
                onSend = { text ->
                    if (text.isNotBlank()) onSubmitVoiceTranscript(uiState.voiceVisit, text)
                },
                onDismiss = { onCloseVoice(uiState.voiceVisit, null) },
            )
        }
    }

    if (runtimeSheetState != null) {
        RuntimeInfoBottomSheet(
            connectionState = connectionState,
            modelLabel = effectiveModelLabel,
            sheetState = runtimeSheetState,
            navigation = navigation,
            onDismiss = { scope.launch { navigate(AssistantNavigationControl.CLOSE_RUNTIME) } },
        )
    }
}

@Composable
private fun UserTurnBubble(turn: AssistantTurn) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shape = RoundedCornerShape(
                topStart = 20.dp,
                topEnd = 20.dp,
                bottomStart = 20.dp,
                bottomEnd = 6.dp,
            ),
            modifier = Modifier.widthIn(max = 304.dp),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 11.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (turn.attachments.isNotEmpty()) {
                    AssistantScreenshotStrip(
                        attachments = turn.attachments,
                        onRemove = null,
                        thumbnailSize = 54.dp,
                    )
                }
                Text(
                    text = turn.text,
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
    }
}

@Composable
private fun AssistantTurnBlock(turn: AssistantTurn) {
    val context = LocalContext.current
    var copied by remember(turn.id) { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1800L)
            copied = false
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (turn.receipts.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                turn.receipts.forEach { receipt ->
                    ToolCallReceiptCard(receipt = receipt)
                }
            }
        }

        SelectionContainer {
            Text(
                text = turn.text,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }

        if (turn.text.isNotBlank()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = {
                        copyAssistantText(context, turn.text)
                        copied = true
                    },
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        imageVector = if (copied) Icons.Rounded.Check else Icons.Outlined.ContentCopy,
                        contentDescription = if (copied) "Copied" else "Copy reply",
                        tint = if (copied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
                IconButton(
                    onClick = { shareAssistantText(context, turn.text) },
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Share,
                        contentDescription = "Share reply",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

private fun copyAssistantText(context: Context, text: String) {
    val manager = context.getSystemService(ClipboardManager::class.java) ?: return
    runCatching { manager.setPrimaryClip(ClipData.newPlainText("Alpha reply", text)) }
}

private fun shareAssistantText(context: Context, text: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    runCatching { context.startActivity(Intent.createChooser(intent, "Share reply")) }
}

@Composable
private fun ToolCallReceiptCard(receipt: ToolCallReceipt) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = receiptIcon(receipt.category),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(18.dp),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = receipt.title,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (receipt.verified) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = "Verified",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
                Text(
                    text = receipt.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
            ) {
                Text(
                    text = receipt.executionTier,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
    }
}

private fun receiptIcon(category: ToolReceiptCategory): ImageVector = when (category) {
    ToolReceiptCategory.CALENDAR -> Icons.Outlined.CalendarToday
    ToolReceiptCategory.MESSAGES -> Icons.AutoMirrored.Rounded.Message
    ToolReceiptCategory.PHONE_USE -> Icons.Outlined.PhoneAndroid
    ToolReceiptCategory.CONTACTS -> Icons.Rounded.Call
    ToolReceiptCategory.NOTES -> Icons.Outlined.Description
}

@Composable
private fun AssistantBottomComposer(
    navigation: AssistantScreenNavigation,
    value: String,
    attachedScreenshots: List<AssistantScreenshotAttachment>,
    onValueChange: (String) -> Unit,
    onRemoveScreenshot: (String) -> Unit,
    onSend: () -> Unit,
    sendEnabled: Boolean,
) {
    DisposableEffect(navigation) {
        onDispose { navigation.removed(AssistantComposerControl) }
    }
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (attachedScreenshots.isNotEmpty()) {
                AssistantScreenshotStrip(
                    attachments = attachedScreenshots,
                    onRemove = onRemoveScreenshot,
                )
            }
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp, max = 120.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (value.isEmpty()) {
                            Text(
                                text = if (attachedScreenshots.isNotEmpty()) {
                                    "Add a note or send screenshot"
                                } else {
                                    AssistantComposerControl.label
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
                            maxLines = 4,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(
                                onSend = { if (sendEnabled) onSend() },
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .assistantControl(navigation, AssistantComposerControl)
                                .semantics { contentDescription = AssistantComposerControl.label },
                        )
                    }

                    FilledIconButton(
                        onClick = onSend,
                        enabled = sendEnabled,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                        ),
                        modifier = Modifier.size(40.dp),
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VoiceCaptureBottomSheet(
    transcript: String,
    voiceMode: VoiceCaptureMode,
    sheetState: SheetState,
    navigation: AssistantScreenNavigation,
    canFillPrompt: Boolean,
    canCloseEmptyInput: Boolean,
    modelLabel: String,
    onTranscriptChange: (String) -> Unit,
    onSend: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val close = AssistantNavigationControl.CLOSE_VOICE_INPUT
    val prompt = AssistantVoicePromptControl
    DisposableEffect(navigation) {
        onDispose {
            navigation.removed(close)
            navigation.removed(prompt)
        }
    }
    val isListening = voiceMode == VoiceCaptureMode.LISTENING_SPEECH_API
    val transition = rememberInfiniteTransition(label = "voiceBars")
    val barA by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(420), RepeatMode.Reverse),
        label = "barA",
    )
    val barB by transition.animateFloat(
        initialValue = 0.85f,
        targetValue = 0.30f,
        animationSpec = infiniteRepeatable(tween(510), RepeatMode.Reverse),
        label = "barB",
    )
    val barC by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 0.95f,
        animationSpec = infiniteRepeatable(tween(370), RepeatMode.Reverse),
        label = "barC",
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Text(
                text = if (isListening) "Listening - $modelLabel" else "Voice input unavailable - $modelLabel",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )

            if (isListening) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.height(44.dp),
                ) {
                    listOf(barA, barB, barC, barB, barA).forEach { fraction ->
                        Box(
                            modifier = Modifier
                                .width(5.dp)
                                .height((12 + (fraction * 28)).dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary),
                        )
                    }
                }
            } else {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.MicOff,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Speech recognition is unavailable. Type your prompt below.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                    if (transcript.isEmpty()) {
                        Text(
                            text = when {
                                isListening -> "Speak naturally..."
                                voiceMode == VoiceCaptureMode.MANUAL_INPUT_ONLY -> prompt.label
                                else -> "Type your message..."
                            },
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    BasicTextField(
                        value = transcript,
                        onValueChange = onTranscriptChange,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier.fillMaxWidth().then(
                            if (canFillPrompt) Modifier.assistantControl(navigation, prompt)
                                .semantics { contentDescription = prompt.label } else Modifier,
                        ),
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledIconButton(
                    onClick = onDismiss,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                    modifier = Modifier.size(52.dp).then(
                        if (canCloseEmptyInput) Modifier.assistantControl(navigation, close) else Modifier,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Stop,
                        contentDescription = if (isListening) "Stop listening" else close.label,
                    )
                }

                FilledTonalButton(
                    onClick = { onSend(transcript) },
                    enabled = transcript.isNotBlank(),
                    modifier = Modifier.height(52.dp),
                ) {
                    Icon(
                        imageVector = if (isListening) Icons.Rounded.Mic else Icons.AutoMirrored.Rounded.Send,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(if (isListening) "Send voice turn" else "Send message")
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RuntimeInfoBottomSheet(
    connectionState: AgentConnectionState,
    modelLabel: String,
    sheetState: SheetState,
    navigation: AssistantScreenNavigation,
    onDismiss: () -> Unit,
) {
    val close = AssistantNavigationControl.CLOSE_RUNTIME
    DisposableEffect(navigation) {
        onDispose { navigation.removed(close) }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Memory,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = modelLabel,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = if (connectionState.mode == TransportMode.BINDER_LIVE) {
                            "Connected over Android Binder IPC"
                        } else {
                            connectionState.detail
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.assistantControl(navigation, close),
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = close.label)
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text(
                text = "Control bridge: ${connectionState.controlBridgeStatus}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "Notifications: ${connectionState.notificationsStatus}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

private fun Modifier.assistantControl(navigation: AssistantScreenNavigation, control: AssistantScreenControl): Modifier =
    onGloballyPositioned { coordinates ->
        navigation.placed(control) {
            coordinates.isAttached && coordinates.boundsInRoot().let {
                it.width >= coordinates.size.width && it.height >= coordinates.size.height
            }
        }
    }

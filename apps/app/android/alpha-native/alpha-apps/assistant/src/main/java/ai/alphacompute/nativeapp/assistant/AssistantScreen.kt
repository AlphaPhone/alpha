package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.screen.showsGroup
import ai.alphacompute.nativeapp.common.ui.MessageCopyAction
import ai.alphacompute.nativeapp.common.ui.ownerTextField
import ai.alphacompute.nativeapp.common.ui.ExpandedComposerMinHeight
import ai.alphacompute.nativeapp.common.ui.rememberComposerInput
import ai.alphacompute.ipc.HostedInference
import ai.alphacompute.nativeapp.common.ipc.AgentConnectionState
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.ToolCallReceipt
import ai.alphacompute.nativeapp.common.ipc.ToolReceiptCategory
import ai.alphacompute.nativeapp.common.ipc.TransportMode
import ai.alphacompute.nativeapp.common.ui.alphaSheetInsets
import ai.alphacompute.nativeui.theme.LocalAlphaDarkTheme
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Message
import androidx.compose.material.icons.automirrored.rounded.Reply
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Screenshot
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val AlphaCobalt = Color(0xFF0000FF)
private val AlphaVoicePausedDark = Color(0xFF4F4FC1)
private val AlphaVoicePausedLight = Color(0xFF3B3BAE)
private val AlphaVoiceProcessingDark = Color(0xFF4747FF)
private val AlphaVoiceProcessingLight = Color(0xFF0000B8)
private val AlphaVoiceSpeaking = Color(0xFF0719FF)
private val VoiceWaveformMotif = floatArrayOf(8f, 13f, 18f, 13f, 8f)
private const val VOICE_WAVEFORM_BAR_COUNT = 35

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AssistantScreen(
    uiState: AssistantUiState,
    connectionState: AgentConnectionState,
    inferenceProvider: HostedInference?,
    navigation: AssistantScreenNavigation,
    keyboardViewportBottom: () -> Int,
    onSelectThread: (String) -> Unit,
    onPage: (String) -> Unit = {},
    onNewThread: () -> Unit,
    onComposerChange: (String) -> Unit,
    onSendPrompt: () -> Unit,
    onStopSending: () -> Unit = {},
    onOpenVoice: () -> Unit,
    onCloseVoice: (Long, AssistantUiState?) -> Boolean,
    onStopVoice: () -> Unit,
    onInterruptVoice: () -> Unit,
    onToggleVoiceMicMuted: () -> Unit = {},
    onToggleSpeakerMuted: () -> Unit = {},
    onVoiceTranscriptChange: (Long, String) -> Unit,
    onSubmitVoiceTranscript: (Long, String) -> Unit,
    onAttachSheetOpenChange: (Boolean) -> Unit = {},
    onPickPhotoLibrary: () -> Unit = {},
    onTakePhoto: () -> Unit = {},
    onPickFiles: () -> Unit = {},
    onCaptureScreenshot: () -> Unit = {},
    onDismissAttachmentNotice: () -> Unit = {},
    onToggleTurnSelection: (String) -> Unit = {},
    onClearTurnSelection: () -> Unit = {},
    onCopyMessage: (String) -> Boolean,
    onReplyToTurn: (String) -> Unit = {},
    onClearReplyQuote: () -> Unit = {},
    onEditTurn: (String) -> Unit = {},
    onCancelEditing: () -> Unit = {},
    onForkFromTurn: (String) -> Unit = {},
    onToggleReadAloud: (String) -> Unit = {},
    questionAvailable: (String) -> Boolean = { false },
    onSelectChoice: (AssistantTurn, String, Int) -> Unit = { _, _, _ -> },
    onRuntimeSheetOpenChange: (Boolean) -> Unit,
    onRemoveScreenshot: (String) -> Unit = {},
    onOpenThreadsHandled: (Long) -> Unit = {},
    onRetryLastPrompt: () -> Unit,
) {
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val attachSheetState = if (uiState.isAttachSheetOpen) rememberModalBottomSheetState(skipPartiallyExpanded = true) else null
    val runtimeSheetState = if (uiState.isRuntimeSheetOpen) rememberModalBottomSheetState(skipPartiallyExpanded = true) else null
    val voice = uiState.voiceInput
    val voiceSheetState = if (voice == null) null else key(uiState.voiceVisit) {
        rememberModalBottomSheetState(skipPartiallyExpanded = true)
    }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val activeTurns = uiState.visibleTurns
    val page = uiState.noticePage
    val effectiveModelLabel = inferenceProvider?.label ?: connectionState.modelLabel.ifBlank { AlphaBinderContract.DEFAULT_LOCAL_MODEL }
    var search by remember(uiState.editorVisit, uiState.activeThreadId, page) { mutableStateOf<AssistantSearch?>(null) }
    val drawnSearch = search
    val searchOpen = drawnSearch != null
    val searchQuery = drawnSearch?.query.orEmpty()
    val searchMatchTurnIndices = remember(activeTurns, searchQuery) { assistantSearchMatches(activeTurns, searchQuery) }
    val searchMatchIndex = drawnSearch?.indexIn(searchMatchTurnIndices) ?: 0
    fun changeSearch(next: AssistantSearch?) {
        search = next
    }
    fun moveSearch(step: AssistantSearchStep) {
        if (search === drawnSearch) drawnSearch?.move(step, searchMatchTurnIndices)?.let(::changeSearch)
    }
    fun openSearch() {
        if (!searchOpen) changeSearch(AssistantSearch(""))
        onAttachSheetOpenChange(false)
    }
    fun drawerClosed() = drawerState.isClosed && !drawerState.isAnimationRunning && drawerState.targetValue == DrawerValue.Closed &&
        navigation.drawerWidth > 0 && drawerState.currentOffset == -navigation.drawerWidth.toFloat()
    val navigate: suspend (AssistantNavigationControl) -> Boolean = navigate@{ control ->
        when (control) {
            AssistantNavigationControl.OPEN_ATTACH -> onAttachSheetOpenChange(true)
            AssistantNavigationControl.OPEN_SEARCH -> openSearch()
            AssistantNavigationControl.CLOSE_SEARCH -> changeSearch(null)
            AssistantNavigationControl.OPEN_THREADS -> drawerState.open()
            AssistantNavigationControl.CLOSE_THREADS -> drawerState.close()
            AssistantNavigationControl.OPEN_RUNTIME -> onRuntimeSheetOpenChange(true)
            AssistantNavigationControl.OPEN_RUNTIME_FROM_THREADS -> return@navigate navigation.openRuntimeFromThreads(
                uiState,
                closeDrawer = {
                    drawerState.close()
                    drawerClosed() && search === drawnSearch
                },
                openRuntime = { onRuntimeSheetOpenChange(true) },
            )
            AssistantNavigationControl.CLOSE_RUNTIME -> onRuntimeSheetOpenChange(false)
            AssistantNavigationControl.CLOSE_VOICE_INPUT ->
                return@navigate onCloseVoice(uiState.voiceVisit, uiState)
        }
        true
    }
    val drawerSettled = !drawerState.isAnimationRunning && drawerState.targetValue == drawerState.currentValue
    val drawerPosition = drawerState.currentOffset
    val attachExpanded = attachSheetState != null && attachSheetState.currentValue == SheetValue.Expanded &&
        attachSheetState.targetValue == SheetValue.Expanded
    val runtimeExpanded = runtimeSheetState != null && runtimeSheetState.currentValue == SheetValue.Expanded &&
        runtimeSheetState.targetValue == SheetValue.Expanded
    val voiceExpanded = voiceSheetState != null && voiceSheetState.currentValue == SheetValue.Expanded &&
        voiceSheetState.targetValue == SheetValue.Expanded
    SideEffect {
        navigation.committed(uiState, {
            val chatDrawn = drawerClosed()
            when {
                !drawerSettled || search !== drawnSearch -> null
                attachSheetState != null -> AssistantPanel.ATTACH.takeIf {
                    attachExpanded && chatDrawn && voiceSheetState == null && runtimeSheetState == null
                }
                voiceSheetState != null && uiState.canFillVoicePrompt -> AssistantPanel.VOICE_FALLBACK.takeIf {
                    voiceExpanded && chatDrawn && runtimeSheetState == null
                }
                runtimeSheetState != null -> AssistantPanel.RUNTIME.takeIf { runtimeExpanded && chatDrawn }
                drawerState.isOpen && drawerPosition == 0f -> AssistantPanel.THREADS
                chatDrawn && searchOpen -> AssistantPanel.SEARCH
                chatDrawn -> AssistantPanel.CHAT
                else -> null
            }
        }, drawnSearch, ::changeSearch, searchMatchTurnIndices) { control ->
            withContext(scope.coroutineContext.minusKey(Job)) { navigate(control) }
        }
    }
    val showVoiceInterim = uiState.isVoiceSheetOpen &&
        uiState.voiceTranscript.isNotBlank() &&
        !uiState.isVoiceMicMuted
    val hasTranscriptItems = activeTurns.isNotEmpty() ||
        showVoiceInterim ||
        uiState.isSending ||
        (uiState.lastError != null && !uiState.isSending)

    val activeSearchTurnIndex = searchMatchTurnIndices.getOrNull(searchMatchIndex)
    var matchSettled by remember(drawnSearch, activeSearchTurnIndex) { mutableStateOf(false) }
    LaunchedEffect(drawnSearch, activeSearchTurnIndex) {
        if (drawnSearch != null && activeSearchTurnIndex != null) {
            listState.animateScrollToItem(activeSearchTurnIndex)
            matchSettled = true
        }
    }

    LaunchedEffect(page) {
        if (page != null) {
            if (uiState.openThreadsRequestNonce == 0L) drawerState.close()
            if (page.anchor >= 0) listState.scrollToItem(page.anchor)
        }
    }

    LaunchedEffect(uiState.openThreadsRequestNonce) {
        val nonce = uiState.openThreadsRequestNonce
        if (nonce > 0L) {
            changeSearch(null)
            try {
                drawerState.open()
            } finally {
                if (coroutineContext.isActive) {
                    onOpenThreadsHandled(nonce)
                }
            }
        }
    }

    LaunchedEffect(
        searchOpen,
        page,
        activeTurns.lastOrNull()?.id,
        uiState.isSending,
        uiState.lastError,
        uiState.activeThreadId,
        showVoiceInterim,
        uiState.voiceTranscript,
    ) {
        if (searchOpen || page?.later != null || (page != null && activeTurns.size == page.turns.size)) return@LaunchedEffect
        val extraCount = (if (showVoiceInterim) 1 else 0) +
            (if (uiState.isSending) 1 else 0) +
            (if (uiState.lastError != null && !uiState.isSending) 1 else 0)
        val totalItems = activeTurns.size + extraCount
        if (totalItems > 0) {
            listState.animateScrollToItem(totalItems - 1)
        }
    }

    BackHandler(enabled = drawerState.isOpen) {
        scope.launch { navigate(AssistantNavigationControl.CLOSE_THREADS) }
    }

    BackHandler(enabled = !drawerState.isOpen && searchOpen) {
        changeSearch(null)
    }

    BackHandler(enabled = !drawerState.isOpen && !searchOpen && uiState.selectedTurnId != null) {
        onClearTurnSelection()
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
                    AlphaStarburstMark(size = 30.dp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FilledTonalButton(
                            onClick = {
                                onNewThread()
                                scope.launch { navigate(AssistantNavigationControl.CLOSE_THREADS) }
                            },
                            enabled = uiState.canChangeThread,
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
                Column(modifier = Modifier.weight(1f)) {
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
                                    if (uiState.canChangeThread) {
                                        onSelectThread(thread.id)
                                        scope.launch { drawerState.close() }
                                    }
                                },
                                modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
                                    .semantics { if (!uiState.canChangeThread) disabled() },
                            )
                        }
                    }
                }
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                val runtime = AssistantNavigationControl.OPEN_RUNTIME_FROM_THREADS
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .assistantControl(navigation, runtime, keyboardViewportBottom)
                        .clickable(role = Role.Button, onClickLabel = runtime.label) { scope.launch { navigate(runtime) } }
                        .padding(horizontal = 24.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Memory,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = effectiveModelLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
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
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val runtime = AssistantNavigationControl.OPEN_RUNTIME
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .semantics { contentDescription = runtime.label }
                                    .clickable(role = Role.Button) { scope.launch { navigate(runtime) } }
                                    .assistantControl(navigation, runtime),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                AlphaStarburstMark(size = 34.dp)
                            }
                            if (uiState.voiceInput?.mode != VoiceCaptureMode.MANUAL_INPUT_ONLY) {
                                InferenceDisclosure(inferenceProvider)
                            }
                        }
                    },
                    actions = {
                        uiState.originalThreadId?.let { original ->
                            TextButton(enabled = uiState.canChangeThread, onClick = { onSelectThread(original) }) {
                                Text("Back to original")
                            }
                        }
                        IconButton(enabled = uiState.canChangeThread, onClick = onNewThread) {
                            Icon(
                                imageVector = Icons.Outlined.Edit,
                                contentDescription = "New thread",
                            )
                        }
                    },
                )
            },
            bottomBar = {
                AssistantBottomDock(
                    navigation = navigation,
                    uiState = uiState,
                    onComposerChange = onComposerChange,
                    onRemoveScreenshot = onRemoveScreenshot,
                    onDismissAttachmentNotice = onDismissAttachmentNotice,
                    onClearReplyQuote = onClearReplyQuote,
                    onCancelEditing = onCancelEditing,
                    onOpenAttachSheet = { onAttachSheetOpenChange(true) },
                    onSend = onSendPrompt,
                    onStopSending = onStopSending,
                    onStartVoice = onOpenVoice,
                    onToggleSpeakerMuted = onToggleSpeakerMuted,
                    onToggleVoiceMicMuted = onToggleVoiceMicMuted,
                    onStopVoice = onStopVoice,
                    onInterruptVoice = onInterruptVoice,
                )
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (searchOpen) {
                    AssistantInlineSearchBar(
                        navigation = navigation,
                        query = searchQuery,
                        matchCount = searchMatchTurnIndices.size,
                        activeIndex = searchMatchIndex,
                        onQueryChange = { changeSearch(AssistantSearch(it)) },
                        onPrevious = { moveSearch(AssistantSearchStep.PREVIOUS) },
                        onNext = { moveSearch(AssistantSearchStep.NEXT) },
                        onClose = { changeSearch(null) },
                    )
                }
            if (!hasTranscriptItems) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    AlphaStarburstMark(size = 48.dp)
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .then(
                            if (uiState.selectedTurnId == null) Modifier else Modifier.pointerInput(onClearTurnSelection) {
                                detectTapGestures { onClearTurnSelection() }
                            },
                        ),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 12.dp,
                        bottom = 24.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    items(activeTurns.size, key = { idx -> activeTurns[idx].id }) { idx ->
                        if (idx == 0 && page?.earlier != null) {
                            TextButton(
                                enabled = uiState.canOpenNotice(uiState.activeThread?.conversationId.orEmpty()),
                                onClick = { onPage(page.earlier) },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text("Earlier") }
                        }
                        val turn = activeTurns[idx]
                        val isSelected = uiState.selectedTurnId == turn.id
                        val isSearchMatch = searchOpen && searchMatchTurnIndices.binarySearch(idx) >= 0
                        val isActiveSearchMatch = searchOpen && activeSearchTurnIndex == idx
                        val highlightModifier = when {
                            isActiveSearchMatch -> Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(AlphaCobalt.copy(alpha = 0.14f))
                                .padding(6.dp)
                            isSearchMatch -> Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.7f))
                                .padding(6.dp)
                            else -> Modifier.fillMaxWidth()
                        }
                        val result = if (isActiveSearchMatch && drawnSearch != null && matchSettled) {
                            highlightModifier.drawWithContent {
                                drawContent()
                                if (listState.showsGroup(turn.id, idx)) navigation.matchDrawn(drawnSearch, idx)
                            }
                        } else highlightModifier
                        Box(modifier = result) {
                            when (turn.author) {
                                TurnAuthor.USER -> UserTurnBubble(
                                    turn = turn,
                                    isSelected = isSelected,
                                    onToggleSelection = { onToggleTurnSelection(turn.id) },
                                    onReply = { onReplyToTurn(turn.id) },
                                    onEdit = if (uiState.canStartEmptyThread) ({ onEditTurn(turn.id) }) else null,
                                    onFork = if (uiState.canChangeThread) ({ onForkFromTurn(turn.id) }) else null,
                                    onCopy = onCopyMessage,
                                    onActionComplete = onClearTurnSelection,
                                )
                                TurnAuthor.ASSISTANT -> AssistantTurnBlock(
                                    turn = turn,
                                    isSelected = isSelected,
                                    isReadingAloud = uiState.readingAloudTurnId == turn.id,
                                    onToggleSelection = { onToggleTurnSelection(turn.id) },
                                    onReply = { onReplyToTurn(turn.id) },
                                    onToggleReadAloud = { onToggleReadAloud(turn.id) },
                                    onFork = if (uiState.canChangeThread) ({ onForkFromTurn(turn.id) }) else null,
                                    questionAvailable = questionAvailable.takeIf {
                                        idx == activeTurns.lastIndex && connectionState.mode == TransportMode.BINDER_LIVE &&
                                            uiState.canAnswer(turn)
                                    },
                                    onSelectChoice = { name, index -> onSelectChoice(turn, name, index) },
                                    onCopy = onCopyMessage,
                                    onActionComplete = onClearTurnSelection,
                                )
                            }
                        }
                        if (page?.later != null && idx == page.turns.lastIndex) {
                            TextButton(
                                enabled = uiState.canOpenNotice(uiState.activeThread?.conversationId.orEmpty()),
                                onClick = { onPage(page.later) },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text("Later") }
                        }
                    }

                    if (showVoiceInterim) {
                        item(key = "voice-interim") {
                            VoiceInterimBubble(text = uiState.voiceTranscript)
                        }
                    }

                    if (uiState.isSending) {
                        item(key = "assistant-thinking") {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                            ) {
                                AlphaStarburstMark(size = 20.dp)
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = AlphaCobalt,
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
                                    if (!retryPrompt.isNullOrBlank() && uiState.canChangeThread) {
                                        TextButton(onClick = onRetryLastPrompt) {
                                            Icon(
                                                imageVector = Icons.Outlined.Refresh,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("Try again")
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
    }

    if (voice != null && voiceSheetState != null && voice.mode == VoiceCaptureMode.MANUAL_INPUT_ONLY) {
        key(uiState.voiceVisit) {
            VoiceCaptureBottomSheet(
                inferenceProvider = inferenceProvider,
                transcript = voice.transcript,
                voiceMode = voice.mode,
                sheetState = voiceSheetState,
                navigation = navigation,
                canFillPrompt = uiState.canFillVoicePrompt,
                canCloseEmptyInput = uiState.canCloseEmptyVoiceInput,
                onTranscriptChange = { onVoiceTranscriptChange(uiState.voiceVisit, it) },
                onSend = { text ->
                    if (text.isNotBlank()) onSubmitVoiceTranscript(uiState.voiceVisit, text)
                },
                onDismiss = { onCloseVoice(uiState.voiceVisit, null) },
            )
        }
    }

    if (attachSheetState != null) {
        ModalBottomSheet(
            contentWindowInsets = { alphaSheetInsets() },
            onDismissRequest = { onAttachSheetOpenChange(false) },
            sheetState = attachSheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            AssistantAttachmentActions(
                navigation = navigation,
                onPhotoLibrary = onPickPhotoLibrary,
                onTakePhoto = onTakePhoto,
                onFiles = onPickFiles,
                onCaptureScreenshot = onCaptureScreenshot,
                onSearchChat = ::openSearch,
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
private fun AlphaStarburstMark(
    size: Dp,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(AlphaCobalt),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(id = R.drawable.ic_alpha_starburst_mark),
            contentDescription = null,
            colorFilter = ColorFilter.tint(Color.White),
            modifier = Modifier
                .fillMaxSize()
                .scale(1.16f),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun UserTurnBubble(
    turn: AssistantTurn,
    isSelected: Boolean,
    onToggleSelection: () -> Unit,
    onReply: () -> Unit,
    onEdit: (() -> Unit)?,
    onFork: (() -> Unit)?,
    onCopy: (String) -> Boolean,
    onActionComplete: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (!turn.quotedText.isNullOrBlank()) {
            QuotedTurnPreview(
                text = turn.quotedText,
                modifier = Modifier.widthIn(max = 288.dp),
            )
        }
        Surface(
            color = AlphaCobalt,
            contentColor = Color.White,
            shape = RoundedCornerShape(
                topStart = 20.dp,
                topEnd = 20.dp,
                bottomStart = 20.dp,
                bottomEnd = 6.dp,
            ),
            modifier = Modifier
                .widthIn(max = 304.dp)
                .clip(
                    RoundedCornerShape(
                        topStart = 20.dp,
                        topEnd = 20.dp,
                        bottomStart = 20.dp,
                        bottomEnd = 6.dp,
                    ),
                )
                .combinedClickable(
                    onClickLabel = if (isSelected) "Hide message actions" else "Show message actions",
                    onClick = onToggleSelection,
                    onLongClick = onToggleSelection,
                ),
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
                    color = Color.White,
                )
            }
        }

        if (isSelected) {
            MessageActionsPillRow(
                onFork = onFork,
                isOwner = true,
                isReadingAloud = false,
                onReply = onReply,
                copyText = turn.text,
                onCopy = onCopy,
                onCopied = onActionComplete,
                onEdit = onEdit,
                onToggleReadAloud = null,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AssistantTurnBlock(
    turn: AssistantTurn,
    isSelected: Boolean,
    isReadingAloud: Boolean,
    onToggleSelection: () -> Unit,
    onReply: () -> Unit,
    onToggleReadAloud: () -> Unit,
    onFork: (() -> Unit)?,
    questionAvailable: ((String) -> Boolean)?,
    onSelectChoice: (String, Int) -> Unit,
    onCopy: (String) -> Boolean,
    onActionComplete: () -> Unit,
) {
    val context = LocalContext.current
    val parsed = remember(turn.text, turn.calendarText) { turn.replyContent() }
    val codeBg = MaterialTheme.colorScheme.surfaceContainerHigh
    val codeFg = MaterialTheme.colorScheme.onSurface
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    val linkColor = MaterialTheme.colorScheme.primary
    val formattedText = remember(parsed.displayMarkdown, turn.calendarText, codeBg, codeFg, mutedColor, linkColor) {
        if (turn.calendarText) androidx.compose.ui.text.AnnotatedString(turn.text)
        else AssistantRichTextParser.buildMarkdownAnnotatedString(
            markdown = parsed.displayMarkdown,
            codeBgColor = codeBg,
            codeTextColor = codeFg,
            mutedTextColor = mutedColor,
            linkColor = linkColor,
        )
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (turn.receipts.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                turn.receipts.forEach { receipt ->
                    ToolCallReceiptCard(receipt = receipt)
                }
            }
        }

        if (formattedText.text.isNotEmpty() || parsed.cards.isEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .combinedClickable(
                        onClickLabel = if (isSelected) "Hide message actions" else "Show message actions",
                        onClick = onToggleSelection,
                        onLongClick = onToggleSelection,
                    )
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AlphaStarburstMark(
                    size = 20.dp,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Text(
                    text = formattedText,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        if (parsed.cards.isNotEmpty()) {
            if (formattedText.text.isEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .combinedClickable(
                            onClickLabel = if (isSelected) "Hide message actions" else "Show message actions",
                            onClick = onToggleSelection,
                            onLongClick = onToggleSelection,
                        ),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    AlphaStarburstMark(
                        size = 20.dp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        parsed.cards.forEach { card ->
                            AssistantStructuredCardView(
                                card = card,
                                onAction = { AssistantRichTextParser.launchCardAction(context, card) },
                            )
                        }
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 30.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    parsed.cards.forEach { card ->
                        AssistantStructuredCardView(
                            card = card,
                            onAction = { AssistantRichTextParser.launchCardAction(context, card) },
                        )
                    }
                }
            }
        }

        val choices = parsed.choices.filter { questionAvailable?.invoke(it.name) == true }
        if (choices.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 30.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                choices.forEach { choice ->
                    AssistantShareChoiceRow(
                        choice = choice,
                        onSelect = { index -> onSelectChoice(choice.name, index) },
                    )
                }
            }
        }

        if (isSelected && (parsed.plainText.isNotBlank() || parsed.spokenText.isNotBlank())) {
            MessageActionsPillRow(
                onFork = onFork,
                isOwner = false,
                isReadingAloud = isReadingAloud,
                onReply = onReply,
                copyText = parsed.plainText.ifBlank { parsed.spokenText },
                onCopy = onCopy,
                onCopied = onActionComplete,
                onEdit = null,
                onToggleReadAloud = onToggleReadAloud,
            )
        }
    }
}

@Composable
private fun VoiceInterimBubble(text: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = "Heard so far, not sent" },
        horizontalArrangement = Arrangement.End,
    ) {
        Surface(
            color = AlphaCobalt,
            contentColor = Color.White,
            shape = RoundedCornerShape(
                topStart = 20.dp,
                topEnd = 20.dp,
                bottomStart = 20.dp,
                bottomEnd = 6.dp,
            ),
            modifier = Modifier.widthIn(max = 304.dp),
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 11.dp),
            )
        }
    }
}

@Composable
private fun QuotedTurnPreview(
    text: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(2.dp)
                .height(28.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.outlineVariant),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MessageActionsPillRow(
    onFork: (() -> Unit)?,
    isOwner: Boolean,
    isReadingAloud: Boolean,
    onReply: () -> Unit,
    copyText: String,
    onCopy: (String) -> Boolean,
    onCopied: () -> Unit,
    onEdit: (() -> Unit)?,
    onToggleReadAloud: (() -> Unit)?,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
    ) {
        FlowRow(
            modifier = Modifier.padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp, if (isOwner) Alignment.End else Alignment.Start),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            ActionPillItem(
                icon = Icons.AutoMirrored.Rounded.Reply,
                label = "Reply",
                onClick = onReply,
            )
            MessageCopyAction(copyText, onCopy, onCopied) { label, modifier, copy ->
                ActionPillItem(
                    icon = Icons.Outlined.ContentCopy, label = label,
                    modifier = modifier, onClick = copy,
                )
            }
            if (onEdit != null) {
                ActionPillItem(
                    icon = Icons.Outlined.Edit,
                    label = "Edit",
                    onClick = onEdit,
                )
            }
            if (onFork != null) {
                ActionPillItem(icon = Icons.Outlined.AccountTree, label = "Fork", onClick = onFork)
            }
            if (onToggleReadAloud != null) {
                ActionPillItem(
                    icon = if (isReadingAloud) Icons.Rounded.Stop else Icons.Rounded.GraphicEq,
                    label = if (isReadingAloud) "Stop reading" else "Read aloud",
                    tint = MaterialTheme.colorScheme.primary,
                    onClick = onToggleReadAloud,
                )
            }
        }
    }
}

@Composable
private fun ActionPillItem(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurface,
) {
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = tint,
            maxLines = 1,
        )
    }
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

// spec/app/assistant/context.md, "Story: Know when my words leave the phone"
@Composable
private fun InferenceDisclosure(provider: HostedInference?) {
    if (provider != null) {
        Text(
            text = provider.label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun AssistantBottomDock(
    navigation: AssistantScreenNavigation,
    uiState: AssistantUiState,
    onComposerChange: (String) -> Unit,
    onRemoveScreenshot: (String) -> Unit,
    onDismissAttachmentNotice: () -> Unit,
    onClearReplyQuote: () -> Unit,
    onCancelEditing: () -> Unit,
    onOpenAttachSheet: () -> Unit,
    onSend: () -> Unit,
    onStopSending: () -> Unit,
    onStartVoice: () -> Unit,
    onToggleSpeakerMuted: () -> Unit,
    onToggleVoiceMicMuted: () -> Unit,
    onStopVoice: () -> Unit,
    onInterruptVoice: () -> Unit,
) {
    DisposableEffect(navigation) {
        onDispose {
            navigation.removed(AssistantComposerControl)
            navigation.removed(AssistantNavigationControl.OPEN_ATTACH)
        }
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
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!uiState.isVoiceSheetOpen) {
                val notice = uiState.attachmentNotice
                val quote = uiState.replyingToTurn?.let { turn ->
                    if (turn.author == TurnAuthor.ASSISTANT) {
                        AssistantRichTextParser.toPlainText(turn.text)
                            .ifBlank { AssistantRichTextParser.toSpokenText(turn.text) }
                    } else {
                        turn.text
                    }
                }
                if (!notice.isNullOrBlank() || uiState.attachedScreenshots.isNotEmpty() ||
                    !quote.isNullOrBlank() || uiState.editingTurn != null
                ) {
                    Column(
                        modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (!notice.isNullOrBlank()) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = notice,
                                        modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    IconButton(
                                        onClick = onDismissAttachmentNotice,
                                        modifier = Modifier.size(48.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = "Dismiss notice",
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            }
                        }

                        if (uiState.attachedScreenshots.isNotEmpty()) {
                            AssistantScreenshotStrip(
                                attachments = uiState.attachedScreenshots,
                                onRemove = onRemoveScreenshot,
                            )
                        }

                        if (!quote.isNullOrBlank()) {
                            AssistantComposerContextBar(
                                label = quote,
                                removeContentDescription = "Remove quote",
                                showAccentStripe = true,
                                onRemove = onClearReplyQuote,
                            )
                        } else if (uiState.editingTurn != null) {
                            AssistantComposerContextBar(
                                label = "Editing to send again",
                                removeContentDescription = "Stop editing",
                                showAccentStripe = false,
                                onRemove = onCancelEditing,
                            )
                        }
                    }
                }

                BoxWithConstraints {
                    AssistantBottomComposer(
                        compact = maxHeight < ExpandedComposerMinHeight,
                        navigation = navigation,
                        editorVisit = uiState.editorVisit,
                        value = uiState.composerText,
                        hasAttachments = uiState.attachedScreenshots.isNotEmpty(),
                        attachEnabled = uiState.canOpenAttachments,
                        rightAction = uiState.composerRightAction,
                        onValueChange = onComposerChange,
                        onOpenAttachSheet = onOpenAttachSheet,
                        onSend = onSend,
                        onStopSending = onStopSending,
                        onStartVoice = onStartVoice,
                    )
                }
            } else {
                InlineVoiceStrip(
                    voicePhase = uiState.voicePhase,
                    rmsLevel = uiState.voiceRmsLevel,
                    isSpeakerMuted = uiState.isSpeakerMuted,
                    isMicMuted = uiState.isVoiceMicMuted,
                    onToggleSpeakerMuted = onToggleSpeakerMuted,
                    onToggleMicMuted = onToggleVoiceMicMuted,
                    onStopVoice = onStopVoice,
                    onInterruptVoice = onInterruptVoice,
                )
            }
        }
    }
}

@Composable
private fun AssistantComposerContextBar(
    label: String,
    removeContentDescription: String,
    showAccentStripe: Boolean,
    onRemove: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (showAccentStripe) {
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .height(24.dp)
                        .clip(CircleShape)
                        .background(AlphaCobalt),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onRemove,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = removeContentDescription,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
internal fun AssistantBottomComposer(
    compact: Boolean,
    navigation: AssistantScreenNavigation,
    value: String,
    hasAttachments: Boolean,
    attachEnabled: Boolean,
    rightAction: ComposerRightAction,
    onValueChange: (String) -> Unit,
    onOpenAttachSheet: () -> Unit,
    onSend: () -> Unit,
    onStopSending: () -> Unit,
    onStartVoice: () -> Unit,
    editorVisit: Long = 0L,
) {
    val input = rememberComposerInput(value, onValueChange, editorVisit)
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp, max = 132.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton(
                onClick = onOpenAttachSheet,
                enabled = attachEnabled,
                modifier = Modifier.size(48.dp).assistantControl(navigation, AssistantNavigationControl.OPEN_ATTACH),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = AssistantNavigationControl.OPEN_ATTACH.label,
                    tint = if (attachEnabled) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                    },
                    modifier = Modifier.size(22.dp),
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) {
                    Text(
                        text = if (hasAttachments) "Add a note" else AssistantComposerControl.label,
                        modifier = Modifier.clearAndSetSemantics {},
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = input.value,
                    onValueChange = input.change,
                    decorationBox = { field -> AssistantFieldTarget(field) },
                    singleLine = compact,
                    maxLines = if (compact) 1 else 4,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(AlphaCobalt),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            if (rightAction == ComposerRightAction.SEND) {
                                onSend()
                            }
                        },
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .assistantControl(navigation, AssistantComposerControl)
                        .ownerTextField(AssistantComposerControl.label),
                )
            }

            when (rightAction) {
                ComposerRightAction.CANCEL_ATTACHMENT, ComposerRightAction.STOP -> {
                    FilledIconButton(
                        onClick = onStopSending,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.onSurface,
                            contentColor = MaterialTheme.colorScheme.surface,
                        ),
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Stop,
                            contentDescription = if (rightAction == ComposerRightAction.CANCEL_ATTACHMENT) {
                                "Cancel loading attachment"
                            } else {
                                "Stop reply"
                            },
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                ComposerRightAction.SEND -> {
                    FilledIconButton(
                        onClick = onSend,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = AlphaCobalt,
                            contentColor = Color.White,
                        ),
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ArrowUpward,
                            contentDescription = "Send",
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                ComposerRightAction.MIC -> {
                    FilledIconButton(
                        onClick = onStartVoice,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.onSurface,
                            contentColor = MaterialTheme.colorScheme.surface,
                        ),
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Mic,
                            contentDescription = "Talk",
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}

// spec/app/voice/index.md, "Interrupt stops Alpha speaking and listens for the next turn"
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun InlineVoiceStrip(
    voicePhase: VoiceUiPhase,
    rmsLevel: Float,
    isSpeakerMuted: Boolean,
    isMicMuted: Boolean,
    onToggleSpeakerMuted: () -> Unit,
    onToggleMicMuted: () -> Unit,
    onStopVoice: () -> Unit,
    onInterruptVoice: () -> Unit,
) {
    val micHeld = voicePhase.microphoneHeld
    val effectivePhase = if (isMicMuted && !micHeld) {
        VoiceUiPhase.MUTED
    } else {
        voicePhase
    }
    val accessibilityStatus = when (effectivePhase) {
        VoiceUiPhase.STARTING -> "Connecting to voice"
        VoiceUiPhase.LISTENING -> "Listening"
        VoiceUiPhase.TRANSCRIBING -> "Transcribing"
        VoiceUiPhase.THINKING -> "Thinking"
        VoiceUiPhase.SPEAKING -> "Speaking"
        VoiceUiPhase.MUTED -> "Microphone muted"
        VoiceUiPhase.IDLE -> "Voice active"
    }

    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .semantics {
                contentDescription = "Voice conversation"
                stateDescription = accessibilityStatus
                liveRegion = LiveRegionMode.Polite
            },
    ) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val interrupt = if (effectivePhase == VoiceUiPhase.SPEAKING) {
                Modifier
                    .semantics { contentDescription = "Interrupt and listen" }
                    .clickable(role = Role.Button, onClick = onInterruptVoice)
            } else Modifier
            Column(
                modifier = Modifier.weight(1f).widthIn(min = 48.dp).heightIn(min = 48.dp)
                    .then(interrupt).padding(end = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = when (effectivePhase) {
                        VoiceUiPhase.STARTING -> "Connecting"
                        VoiceUiPhase.MUTED -> "Muted"
                        else -> accessibilityStatus
                    },
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clearAndSetSemantics {},
                )
                OgVoiceWaveform(
                    phase = effectivePhase,
                    rmsLevel = rmsLevel,
                    modifier = Modifier.fillMaxWidth().height(22.dp),
                )
            }

            IconButton(
                onClick = onToggleSpeakerMuted,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = if (isSpeakerMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                    contentDescription = if (isSpeakerMuted) "Unmute speaker" else "Mute speaker",
                    tint = if (isSpeakerMuted) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    modifier = Modifier.size(20.dp),
                )
            }

            IconButton(
                onClick = onToggleMicMuted,
                enabled = !micHeld,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = if (isMicMuted || micHeld) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                    contentDescription = when {
                        micHeld -> "Microphone paused while Alpha responds"
                        isMicMuted -> "Unmute microphone"
                        else -> "Mute microphone"
                    },
                    tint = if (isMicMuted || micHeld) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    modifier = Modifier.size(20.dp),
                )
            }

            FilledIconButton(
                onClick = onStopVoice,
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = AlphaCobalt,
                    contentColor = Color.White,
                ),
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Stop,
                    contentDescription = "Stop voice conversation",
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun OgVoiceWaveform(
    phase: VoiceUiPhase,
    rmsLevel: Float,
    modifier: Modifier = Modifier,
) {
    val isDark = LocalAlphaDarkTheme.current ?: isSystemInDarkTheme()
    val barColor = when (phase) {
        VoiceUiPhase.MUTED -> if (isDark) AlphaVoicePausedDark else AlphaVoicePausedLight
        VoiceUiPhase.TRANSCRIBING, VoiceUiPhase.THINKING -> if (isDark) AlphaVoiceProcessingDark else AlphaVoiceProcessingLight
        VoiceUiPhase.SPEAKING -> AlphaVoiceSpeaking
        VoiceUiPhase.LISTENING, VoiceUiPhase.STARTING, VoiceUiPhase.IDLE -> AlphaCobalt
    }
    val cycleMs = when (phase) {
        VoiceUiPhase.SPEAKING -> 640
        VoiceUiPhase.TRANSCRIBING -> 720
        VoiceUiPhase.LISTENING -> 920
        VoiceUiPhase.STARTING -> 1050
        VoiceUiPhase.THINKING -> 1600
        VoiceUiPhase.MUTED, VoiceUiPhase.IDLE -> 1200
    }
    val infiniteTransition = rememberInfiniteTransition(label = "ogVoiceWave")
    val phaseProgress by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = cycleMs, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "ogVoicePhase",
    )

    Canvas(modifier = modifier) {
        val barWidthPx = 2.dp.toPx()
        val minGapPx = 1.dp.toPx()
        val fit = ((size.width + minGapPx) / (barWidthPx + minGapPx)).toInt()
        val barCount = minOf(VOICE_WAVEFORM_BAR_COUNT, fit)
        val totalBarWidth = barWidthPx * barCount
        val gapPx = if (barCount > 1) ((size.width - totalBarWidth) / (barCount - 1)).coerceAtLeast(1f) else 0f
        val maxHeightPx = size.height
        val centerY = maxHeightPx / 2f
        val clampedRms = rmsLevel.coerceIn(0f, 1f)

        for (index in 0 until barCount) {
            val baseDp = VoiceWaveformMotif[index % VoiceWaveformMotif.size]
            val baseHeightPx = (baseDp / 18f) * maxHeightPx
            val (scale, alpha) = when (phase) {
                VoiceUiPhase.MUTED, VoiceUiPhase.IDLE -> 0.24f to 0.36f
                VoiceUiPhase.THINKING, VoiceUiPhase.TRANSCRIBING -> {
                    val wave = 0.5f + 0.5f * sin(((phaseProgress * 2.0 * PI) - (index * 0.24))).toFloat()
                    (0.24f + wave * 0.42f) to (0.38f + wave * 0.54f)
                }
                VoiceUiPhase.SPEAKING -> {
                    val stagger = (index % VoiceWaveformMotif.size) * 0.42
                    val wave = 0.5f + 0.5f * sin((phaseProgress * 2.0 * PI) + stagger).toFloat()
                    (0.42f + wave * 0.58f) to (0.68f + wave * 0.28f)
                }
                VoiceUiPhase.STARTING -> {
                    val stagger = (index % VoiceWaveformMotif.size) * 0.35
                    val wave = 0.5f + 0.5f * sin((phaseProgress * 2.0 * PI) + stagger).toFloat()
                    (0.26f + wave * 0.22f) to (0.35f + wave * 0.53f)
                }
                VoiceUiPhase.LISTENING -> {
                    val stagger = (index % VoiceWaveformMotif.size) * 0.48 + (index * 0.11)
                    val wave = 0.5f + 0.5f * sin((phaseProgress * 2.0 * PI) + stagger).toFloat()
                    val energy = (0.35f + clampedRms * 0.65f).coerceIn(0.35f, 1f)
                    val s = (0.32f + wave * 0.68f * energy).coerceIn(0.26f, 1f)
                    val a = (0.58f + wave * 0.42f).coerceIn(0.55f, 1f)
                    s to a
                }
            }
            val barHeight = (baseHeightPx * scale).coerceAtLeast(3.dp.toPx()).coerceAtMost(maxHeightPx)
            val x = index * (barWidthPx + gapPx)
            val top = centerY - (barHeight / 2f)
            drawRoundRect(
                color = barColor.copy(alpha = alpha),
                topLeft = Offset(x, top),
                size = Size(barWidthPx, barHeight),
                cornerRadius = CornerRadius(barWidthPx / 2f, barWidthPx / 2f),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VoiceCaptureBottomSheet(
    inferenceProvider: HostedInference?,
    transcript: String,
    voiceMode: VoiceCaptureMode,
    sheetState: SheetState,
    navigation: AssistantScreenNavigation,
    canFillPrompt: Boolean,
    canCloseEmptyInput: Boolean,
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
    ModalBottomSheet(
        contentWindowInsets = { alphaSheetInsets() },
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            InferenceDisclosure(inferenceProvider)
            Box(
                modifier = Modifier.padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (transcript.isEmpty()) {
                    Text(
                        modifier = Modifier.clearAndSetSemantics {},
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
                    decorationBox = { field -> AssistantFieldTarget(field) },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    modifier = Modifier
                        .fillMaxWidth()
                        .ownerTextField(prompt.label)
                        .then(if (canFillPrompt) Modifier.assistantControl(navigation, prompt) else Modifier),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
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
                        imageVector = if (isListening) Icons.Rounded.Mic else Icons.Rounded.ArrowUpward,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(if (isListening) "Send voice turn" else "Send message")
                }
            }
        }
    }
}

@Composable
private fun AssistantFieldTarget(field: @Composable () -> Unit) {
    Box(modifier = Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) { field() }
}

@Composable
internal fun AssistantInlineSearchBar(
    navigation: AssistantScreenNavigation,
    query: String,
    matchCount: Int,
    activeIndex: Int,
    onQueryChange: (String) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
) {
    val close = AssistantNavigationControl.CLOSE_SEARCH
    DisposableEffect(navigation) {
        onDispose {
            navigation.removed(AssistantSearchControl)
            navigation.removed(close)
            AssistantSearchStep.entries.forEach(navigation::removed)
        }
    }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Box(contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) {
                        Text(
                            text = "Search messages...",
                            modifier = Modifier.clearAndSetSemantics {},
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(AlphaCobalt),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { if (matchCount > 0) onNext() }),
                        decorationBox = { field -> AssistantFieldTarget(field) },
                        modifier = Modifier.assistantControl(navigation, AssistantSearchControl).fillMaxWidth().ownerTextField(AssistantSearchControl.label),
                    )
                }
                if (query.isNotBlank()) {
                    Text(
                        text = if (matchCount == 0) "0 of 0" else "${activeIndex + 1} of $matchCount",
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            IconButton(
                onClick = onPrevious,
                enabled = matchCount > 0,
                modifier = Modifier.size(48.dp).assistantControl(navigation, AssistantSearchStep.PREVIOUS),
            ) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowUp,
                    contentDescription = AssistantSearchStep.PREVIOUS.label,
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(
                onClick = onNext,
                enabled = matchCount > 0,
                modifier = Modifier.size(48.dp).assistantControl(navigation, AssistantSearchStep.NEXT),
            ) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = AssistantSearchStep.NEXT.label,
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(
                onClick = onClose,
                modifier = Modifier.assistantControl(navigation, close).size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = AssistantNavigationControl.CLOSE_SEARCH.label,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
internal fun AssistantAttachmentActions(
    navigation: AssistantScreenNavigation,
    onPhotoLibrary: () -> Unit,
    onTakePhoto: () -> Unit,
    onFiles: () -> Unit,
    onCaptureScreenshot: () -> Unit,
    onSearchChat: () -> Unit,
) {
    val search = AssistantNavigationControl.OPEN_SEARCH
    DisposableEffect(navigation) {
        onDispose { navigation.removed(search) }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Actions",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AttachSheetTile(
                    icon = Icons.Outlined.PhotoLibrary,
                    label = "Photo library",
                    onClick = onPhotoLibrary,
                    modifier = Modifier.weight(1f),
                )
                AttachSheetTile(
                    icon = Icons.Outlined.PhotoCamera,
                    label = "Take photo",
                    onClick = onTakePhoto,
                    modifier = Modifier.weight(1f),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AttachSheetTile(
                    icon = Icons.Outlined.Description,
                    label = "Files",
                    onClick = onFiles,
                    modifier = Modifier.weight(1f),
                )
                AttachSheetTile(
                    icon = Icons.Outlined.Screenshot,
                    label = "Capture screenshot",
                    onClick = onCaptureScreenshot,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        AttachSheetTile(
            icon = Icons.Outlined.Search,
            label = search.label,
            onClick = onSearchChat,
            modifier = Modifier.fillMaxWidth().assistantControl(navigation, search),
        )
    }
}

@Composable
private fun AttachSheetTile(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        modifier = modifier
            .heightIn(min = 84.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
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
        contentWindowInsets = { alphaSheetInsets() },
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

private fun Modifier.assistantControl(
    navigation: AssistantScreenNavigation,
    control: AssistantScreenControl,
    visibleBottom: (() -> Int)? = null,
): Modifier =
    onGloballyPositioned { coordinates ->
        navigation.placed(control) {
            coordinates.isAttached && coordinates.size.width > 0 && coordinates.size.height > 0 && run {
                val bounds = if (visibleBottom == null) coordinates.boundsInRoot() else coordinates.boundsInWindow()
                bounds.width >= coordinates.size.width && bounds.height >= coordinates.size.height &&
                    (visibleBottom == null || bounds.bottom <= visibleBottom())
            }
        }
    }

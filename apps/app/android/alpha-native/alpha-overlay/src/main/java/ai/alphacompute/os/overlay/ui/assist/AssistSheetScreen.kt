package ai.alphacompute.os.overlay.ui.assist

import ai.alphacompute.nativeapp.common.ui.ComposerInput
import ai.alphacompute.nativeapp.common.ui.MessageCopyAction
import ai.alphacompute.nativeapp.common.ui.ownerTextField
import ai.alphacompute.nativeapp.common.ui.ExpandedComposerMinHeight
import ai.alphacompute.nativeapp.common.ui.rememberComposerInput
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.alphacompute.os.overlay.ipc.AlphaOverlayBrokerProtocol
import ai.alphacompute.os.overlay.model.AssistSheetState
import ai.alphacompute.os.overlay.model.AssistToolReceipt
import ai.alphacompute.os.overlay.model.AssistTurn
import ai.alphacompute.os.overlay.model.ControlLadderTier
import ai.alphacompute.os.overlay.model.InlineApprovalRequest
import ai.alphacompute.os.overlay.model.OverlayCardSpec
import ai.alphacompute.os.overlay.model.OverlayRichTextParser
import ai.alphacompute.os.overlay.canAnswerQuestion
import ai.alphacompute.nativeapp.common.ipc.ReplyChoice
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import ai.alphacompute.os.overlay.model.OverlayVoiceUiPhase
import ai.alphacompute.os.overlay.model.ScreenshotAttachmentCodec
import ai.alphacompute.os.overlay.ui.components.AlphaLucideIcons
import ai.alphacompute.os.overlay.ui.components.AlphaOverlayMotion
import ai.alphacompute.os.overlay.ui.components.AlphaShimmerText
import ai.alphacompute.os.overlay.ui.components.AlphaStarburstBadge
import ai.alphacompute.os.overlay.ui.components.AlphaThinkingDots
import ai.alphacompute.os.overlay.ui.components.AlphaVoiceWaveform
import ai.alphacompute.os.overlay.ui.components.ChatDragSample
import ai.alphacompute.os.overlay.ui.components.ChatSheetDragPhysics
import ai.alphacompute.os.overlay.ui.components.ChatSheetPosition
import ai.alphacompute.os.overlay.ui.components.ChatSheetRelease
import ai.alphacompute.os.overlay.ui.components.ScreenshotAttachmentStrip
import ai.alphacompute.os.overlay.ui.components.rememberReducedMotion
import ai.alphacompute.os.overlay.ui.theme.LocalAlphaOverlayDockTokens
import ai.alphacompute.os.overlay.ui.theme.LocalAlphaOverlayStatusColors
import kotlinx.coroutines.launch

/**
 * Native Ask Alpha System Bottom Sheet.
 *
 * Implements continuous finger-tracked drag detents (Half/Full/Dismiss with 420ms settle curve
 * and 30dp -> 0dp radius morph), clean starburst-only header, leading `+` AttachMediaSheet,
 * single dynamic right composer slot, inline 28dp 35-bar Voice Strip with live VoiceInterim
 * transcript bubble, and tap/long-press inline pill ActionsRow on user and assistant messages.
 */
@Composable
fun AssistSheetScreen(
    state: AssistSheetState,
    onComposerChanged: (String) -> Unit,
    onSubmitPrompt: () -> Unit,
    onToggleVoice: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onCycleContext: () -> Unit = {},
    onOpenPhoneUseHud: () -> Unit = {},
    onClearPageContext: () -> Unit = {},
    onRemoveScreenshot: (String) -> Unit = {},
    onPauseVoice: () -> Unit = {},
    onResumeVoice: () -> Unit = {},
    onStopVoice: () -> Unit = onToggleVoice,
    onInterruptSpeaking: () -> Unit = onToggleVoice,
    onToggleSpeakerMuted: () -> Unit = {},
    onStopSending: () -> Unit = {},
    onApproveInline: () -> Unit = {},
    onDeclineInline: () -> Unit = {},
    onAttachSheetOpenChange: (Boolean) -> Unit = {},
    onPickPhotoLibrary: () -> Unit = {},
    onTakePhoto: () -> Unit = {},
    onPickFiles: () -> Unit = {},
    onCaptureScreenshot: () -> Unit = {},
    onToggleMessageActions: (String) -> Unit = {},
    onDismissMessageActions: () -> Unit = {},
    onQuoteMessage: (String) -> Unit = {},
    onClearReplyQuote: () -> Unit = {},
    onCopyMessage: (String) -> Boolean = { false },
    onEditMessage: (Int) -> Unit = {},
    onCancelEditing: () -> Unit = {},
    onReadAloudTurn: ((Int) -> Unit)? = null,
    onForkFromTurn: (turnId: Int, includeAssistantReply: Boolean) -> Unit = { _, _ -> },
    onReturnToOriginal: () -> Unit = {},
    onOpenCard: (OverlayCardSpec) -> Unit = {},
    questionAvailable: (String) -> Boolean = { false },
    onSelectChoice: (AssistTurn, String, Int) -> Unit = { _, _, _ -> },
    onRetryTurn: (Int) -> Unit = {},
    onOpenSettings: (AlphaOverlayBrokerProtocol.ChatFailureAction) -> Unit = {},
    editorVisit: Any? = null,
    onReconnect: (() -> Unit)? = null,
    onMinimizeCapture: (() -> Unit)? = null,
) {
    val statusColors = LocalAlphaOverlayStatusColors.current
    val tokens = LocalAlphaOverlayDockTokens.current
    val reducedMotion = rememberReducedMotion()
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val coroutineScope = rememberCoroutineScope()
    fun dismissKeyboard() {
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
    }
    val risePx = with(density) { 28.dp.toPx() }
    val riseProgress = remember { Animatable(if (reducedMotion) 1f else 0f) }
    val listState = rememberLazyListState()

    val showVoiceStrip = state.voicePhase == OverlayVoiceUiPhase.LISTENING ||
        state.voicePhase == OverlayVoiceUiPhase.PAUSED ||
        state.voicePhase == OverlayVoiceUiPhase.TRANSCRIBING ||
        state.voicePhase == OverlayVoiceUiPhase.SPEAKING
    val showVoiceInterim = showVoiceStrip && state.voicePartialTranscript.isNotBlank()

    LaunchedEffect(reducedMotion) {
        if (reducedMotion) {
            riseProgress.snapTo(1f)
        } else {
            launch {
                riseProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(
                        durationMillis = AlphaOverlayMotion.DURATION_RISE_MS,
                        easing = AlphaOverlayMotion.EaseStandard,
                    ),
                )
            }
        }
    }

    val voiceActive = showVoiceStrip || state.isVoiceListening
    var search by remember(editorVisit, state.conversationVisit, voiceActive) { mutableStateOf<String?>(null) }
    val searchOpen = search != null && !voiceActive
    val searchQuery = search.orEmpty()
    var searchMatchIndex by remember(search) { mutableIntStateOf(0) }
    val lastTurnAnswer = state.turns.lastOrNull()?.answer
    val lastTurnPending = state.turns.lastOrNull()?.isPending == true
    LaunchedEffect(searchOpen, state.turns.size, lastTurnAnswer, lastTurnPending, showVoiceInterim) {
        if (searchOpen) return@LaunchedEffect
        val totalItems = state.turns.size + if (showVoiceInterim) 1 else 0
        if (totalItems > 0) {
            listState.animateScrollToItem(index = totalItems - 1, scrollOffset = 10_000)
        }
    }

    BackHandler(enabled = state.attachSheetOpen) {
        onAttachSheetOpenChange(false)
    }
    BackHandler(enabled = !state.attachSheetOpen && state.selectedActionMessageKey != null) {
        onDismissMessageActions()
    }

    val input = rememberComposerInput(state.composerText, onComposerChanged, editorVisit)
    val keyboard = WindowInsets.ime.getBottom(density) > 0
    BoxWithConstraints(modifier = modifier.fillMaxSize().imePadding()) {
        val viewportDp = maxHeight.value
        val bounds = remember(viewportDp) { ChatSheetDragPhysics.sheetBounds(viewportDp) }
        var position by remember { mutableStateOf(ChatSheetPosition()) }
        val sheetHeightAnim = remember(constraints, bounds, keyboard, voiceActive) {
            Animatable(position.height(bounds, keyboard))
        }
        var dismissed by remember { mutableStateOf(false) }
        val statusBarTopDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val currentHeightDp = sheetHeightAnim.value
        val compact = currentHeightDp.dp < ExpandedComposerMinHeight
        val connectNotice = if (!state.brokerConnected && state.turns.isEmpty() && !showVoiceInterim) {
            "Open Alpha Phone to connect."
        } else null
        val reconnect = onReconnect.takeIf { connectNotice != null }
        val topRadiusDp = ChatSheetDragPhysics.sheetTopRadiusDp(
            heightDp = currentHeightDp,
            fullDp = bounds.fullDp,
            baseRadiusDp = tokens.chatSheetRadius.value,
        )
        val collapse = ChatSheetDragPhysics.collapseShare(
            heightDp = currentHeightDp,
            fullDp = bounds.fullDp,
        )
        val sheetAlpha = (riseProgress.value * (1f - collapse * 0.85f)).coerceIn(0f, 1f)
        val scrimAlpha = (statusColors.scrim.alpha * riseProgress.value * (1f - collapse)).coerceIn(0f, 1f)
        val fullProgress = ChatSheetDragPhysics.clamp01(1f - topRadiusDp / tokens.chatSheetRadius.value.coerceAtLeast(1f))

        fun settle(next: ChatSheetPosition) {
            position = next
            val targetHeightDp = next.height(bounds, keyboard)
            coroutineScope.launch {
                val duration = AlphaOverlayMotion.resolveDurationMs(
                    AlphaOverlayMotion.DURATION_SHEET_SETTLE_MS,
                    reducedMotion,
                )
                if (duration <= 0) {
                    sheetHeightAnim.snapTo(targetHeightDp)
                } else {
                    sheetHeightAnim.animateTo(
                        targetValue = targetHeightDp,
                        animationSpec = tween(
                            durationMillis = duration,
                            easing = AlphaOverlayMotion.EaseSheetSettle,
                        ),
                    )
                }
            }
        }

        val currentOnDismiss by rememberUpdatedState(onDismiss)
        val currentOnDismissMessageActions by rememberUpdatedState(onDismissMessageActions)
        val currentOnAttachSheetOpenChange by rememberUpdatedState(onAttachSheetOpenChange)

        val searchMatchTurnIndices = remember(state.turns, searchQuery) {
            val needle = searchQuery.trim()
            if (needle.isEmpty()) {
                emptyList()
            } else {
                state.turns.mapIndexedNotNull { idx, turn ->
                    val matchesPrompt = turn.userPrompt.contains(needle, ignoreCase = true)
                    val matchesReply = turn.answer.contains(needle, ignoreCase = true)
                    if (matchesPrompt || matchesReply) idx else null
                }
            }
        }
        LaunchedEffect(searchMatchTurnIndices) {
            if (searchMatchTurnIndices.isEmpty()) {
                searchMatchIndex = 0
            } else if (searchMatchIndex >= searchMatchTurnIndices.size) {
                searchMatchIndex = 0
            }
        }
        val activeSearchTurnIndex = searchMatchTurnIndices.getOrNull(searchMatchIndex)
        LaunchedEffect(searchOpen, activeSearchTurnIndex) {
            if (searchOpen && activeSearchTurnIndex != null) {
                listState.animateScrollToItem(activeSearchTurnIndex)
            }
        }
        BackHandler(enabled = searchOpen) { search = null }

        fun dismissSmoothly() {
            if (dismissed) return
            dismissed = true
            currentOnDismissMessageActions()
            currentOnAttachSheetOpenChange(false)
            dismissKeyboard()
            coroutineScope.launch {
                val duration = AlphaOverlayMotion.resolveDurationMs(220, reducedMotion)
                if (duration > 0) {
                    sheetHeightAnim.animateTo(
                        targetValue = 0f,
                        animationSpec = tween(
                            durationMillis = duration,
                            easing = AlphaOverlayMotion.EaseSheetSettle,
                        ),
                    )
                }
                currentOnDismiss()
            }
        }

        val dragZoneModifier = if (voiceActive) Modifier else Modifier.pointerInput(sheetHeightAnim, reducedMotion) {
            val dragSamples = ArrayDeque<ChatDragSample>(ChatSheetDragPhysics.KEPT_SAMPLES)
            var startHeightDp = bounds.halfDp
            var dragHeightDp = bounds.halfDp
            detectVerticalDragGestures(
                onDragStart = {
                    startHeightDp = sheetHeightAnim.value
                    dragHeightDp = startHeightDp
                    dragSamples.clear()
                    dragSamples.addLast(
                        ChatDragSample(
                            yDp = -startHeightDp,
                            timeMs = SystemClock.uptimeMillis(),
                        ),
                    )
                    currentOnDismissMessageActions()
                    dismissKeyboard()
                },
                onVerticalDrag = { change, dragAmountPx ->
                    change.consume()
                    val dragDp = dragAmountPx / density.density
                    dragHeightDp = (dragHeightDp - dragDp).coerceIn(0f, bounds.fullDp)
                    val snappedHeight = dragHeightDp
                    val nowMs = SystemClock.uptimeMillis()
                    if (dragSamples.size >= ChatSheetDragPhysics.KEPT_SAMPLES) {
                        dragSamples.removeFirst()
                    }
                    dragSamples.addLast(ChatDragSample(yDp = -snappedHeight, timeMs = nowMs))
                    coroutineScope.launch {
                        sheetHeightAnim.snapTo(snappedHeight)
                    }
                },
                onDragEnd = {
                    val decision = ChatSheetDragPhysics.resolveRelease(
                        currentHeightDp = dragHeightDp,
                        startHeightDp = startHeightDp,
                        bounds = bounds,
                        samples = dragSamples.toList(),
                        releaseTimeMs = SystemClock.uptimeMillis(),
                    )
                    when (decision) {
                        ChatSheetRelease.ExpandFull -> settle(position.copy(expanded = true))
                        is ChatSheetRelease.SettleSheet -> settle(ChatSheetPosition(share = decision.keptShare))
                        ChatSheetRelease.Dismiss -> dismissSmoothly()
                    }
                },
                onDragCancel = {
                    coroutineScope.launch { sheetHeightAnim.snapTo(position.height(bounds, keyboard)) }
                },
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(statusColors.scrim.copy(alpha = scrimAlpha))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { dismissSmoothly() },
                ),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
                    .height(currentHeightDp.coerceAtLeast(1f).dp)
                    .graphicsLayer {
                        translationY = (1f - riseProgress.value) * risePx
                        alpha = sheetAlpha
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {
                            onDismissMessageActions()
                            dismissKeyboard()
                        },
                    ),
                shape = RoundedCornerShape(
                    topStart = topRadiusDp.dp,
                    topEnd = topRadiusDp.dp,
                ),
                color = tokens.sheetSurface,
                border = if (topRadiusDp > 0.5f) BorderStroke(width = 1.dp, color = tokens.border) else null,
                shadowElevation = if (topRadiusDp > 0.5f) 20.dp else 0.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = statusBarTopDp * fullProgress)
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp),
                ) {
                    ChatHeader(
                        isExpanded = position.expanded,
                        compact = compact,
                        notice = if (compact || reconnect != null) connectNotice else null,
                        onReconnect = reconnect,
                        isSensitiveScreen = state.activeContext?.isSensitive == true,
                        onReturnToOriginal = onReturnToOriginal.takeIf { state.hasOriginal && state.canSwitchChat },
                        onToggleExpand = { settle(position.copy(expanded = !position.expanded)) },
                        onMinimize = {
                            val recording = state.voicePhase == OverlayVoiceUiPhase.LISTENING ||
                                state.voicePhase == OverlayVoiceUiPhase.TRANSCRIBING
                            if (recording && onMinimizeCapture != null) onMinimizeCapture() else dismissSmoothly()
                        },
                        modifier = dragZoneModifier,
                    )

                    if (searchOpen) {
                        AssistSheetInlineSearchBar(
                            query = searchQuery,
                            matchCount = searchMatchTurnIndices.size,
                            activeIndex = searchMatchIndex,
                            onQueryChange = { search = it },
                            onPrevious = {
                                if (searchMatchTurnIndices.isNotEmpty()) {
                                    searchMatchIndex = (searchMatchIndex - 1 + searchMatchTurnIndices.size) % searchMatchTurnIndices.size
                                }
                            },
                            onNext = {
                                if (searchMatchTurnIndices.isNotEmpty()) {
                                    searchMatchIndex = (searchMatchIndex + 1) % searchMatchTurnIndices.size
                                }
                            },
                            onClose = { search = null },
                        )
                    }

                    Column(Modifier.weight(1f)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        ) {
                            if (state.turns.isEmpty() && !showVoiceInterim) {
                                Box(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (!compact && connectNotice != null && reconnect == null) {
                                        Text(
                                            text = connectNotice,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = tokens.muted,
                                        )
                                    }
                                }
                            } else {
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier.fillMaxSize(),
                                    verticalArrangement = Arrangement.spacedBy(16.dp),
                                    contentPadding = PaddingValues(top = 6.dp, bottom = 10.dp),
                                ) {
                                    items(state.turns.size, key = { idx -> state.turns[idx].id }) { idx ->
                                        val turn = state.turns[idx]
                                        val isSearchMatch = searchOpen && searchMatchTurnIndices.binarySearch(idx) >= 0
                                        val isActiveSearchMatch = searchOpen && activeSearchTurnIndex == idx
                                        val matchMod = when {
                                            isActiveSearchMatch -> Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(16.dp))
                                                .background(tokens.alphaBlue.copy(alpha = 0.14f))
                                                .padding(6.dp)
                                            isSearchMatch -> Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(16.dp))
                                                .background(tokens.composerSurface.copy(alpha = 0.7f))
                                                .padding(6.dp)
                                            else -> Modifier.fillMaxWidth()
                                        }
                                        Box(modifier = matchMod) {
                                            AssistTurnSection(
                                                turn = turn,
                                                reducedMotion = reducedMotion,
                                                selectedActionKey = state.selectedActionMessageKey,
                                                readingAloudTurnId = state.readingAloudTurnId,
                                                onToggleActions = onToggleMessageActions,
                                                onQuote = onQuoteMessage,
                                                onCopy = onCopyMessage,
                                                onCopied = onDismissMessageActions,
                                                onEdit = onEditMessage,
                                                onReadAloud = onReadAloudTurn.takeIf { state.canReadAloud },
                                                onFork = onForkFromTurn.takeIf { state.canSwitchChat && !turn.isError && !turn.isLocal && !turn.isPending },
                                                onOpenCard = onOpenCard,
                                                questionAvailable = { name ->
                                                    !searchOpen && state.turns.lastOrNull() === turn &&
                                                        state.canAnswerQuestion && !turn.isError && !turn.isLocal &&
                                                        !turn.pendingEmail && questionAvailable(name)
                                                },
                                                onSelectChoice = { name, index ->
                                                    if (search == null) onSelectChoice(turn, name, index)
                                                },
                                                onRetryTurn = onRetryTurn.takeIf {
                                                    state.canSwitchChat && !state.attachSheetOpen && state.voicePartialTranscript.isEmpty()
                                                },
                                                onOpenSettings = onOpenSettings,
                                            )
                                        }
                                    }
                                    if (showVoiceInterim) {
                                        item(key = "voice-interim") {
                                            VoiceInterimBubble(transcript = state.voicePartialTranscript)
                                        }
                                    }
                                }
                            }
                        }

                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            val approval = state.pendingApproval
                            if (approval != null) {
                                Spacer(modifier = Modifier.height(8.dp))
                                InlineApprovalCard(
                                    approval = approval,
                                    onApprove = onApproveInline,
                                    onDecline = onDeclineInline,
                                )
                            }

                            if (!compact) Spacer(modifier = Modifier.height(10.dp))

                            state.composerNotice?.let { notice ->
                                Text(
                                    text = notice,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.muted,
                                    modifier = Modifier.padding(bottom = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                                )
                            }

                            val explicitPageContext = state.activeContext?.takeIf {
                                !it.webUri.isNullOrBlank() && !it.isSensitive
                            }
                            if (explicitPageContext != null) {
                                AttachedPageChip(
                                    label = explicitPageContext.appName,
                                    onDismiss = onClearPageContext,
                                    modifier = Modifier.padding(bottom = 8.dp),
                                )
                            }

                            if (state.attachedScreenshots.isNotEmpty()) {
                                ScreenshotAttachmentStrip(
                                    attachments = state.attachedScreenshots,
                                    onRemove = onRemoveScreenshot,
                                    modifier = Modifier.padding(bottom = 8.dp),
                                )
                            }

                            val activeQuote = state.replyQuoteText
                            val isEditing = state.editingTurnId != null
                            if (!activeQuote.isNullOrBlank()) {
                                ComposerContextBar(
                                    label = "Replying",
                                    excerpt = activeQuote,
                                    onClear = onClearReplyQuote,
                                    modifier = Modifier.padding(bottom = 8.dp),
                                )
                            } else if (isEditing) {
                                ComposerContextBar(
                                    label = "Editing",
                                    excerpt = state.turns.firstOrNull { it.id == state.editingTurnId }?.userPrompt.orEmpty(),
                                    onClear = onCancelEditing,
                                    modifier = Modifier.padding(bottom = 8.dp),
                                )
                            }
                        }
                    }

                    if (!searchOpen || currentHeightDp >= 300f) Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = if (compact) 2.dp else 12.dp)
                            .then(
                                if (reducedMotion) {
                                    Modifier
                                } else {
                                    Modifier.animateContentSize(
                                        animationSpec = spring(dampingRatio = 0.84f, stiffness = 420f),
                                    )
                                },
                            ),
                    ) {
                        if (showVoiceStrip) {
                            VoiceDockRow(
                                phase = state.voicePhase,
                                voiceLevel = state.voiceLevel,
                                isSpeakerMuted = state.isSpeakerMuted,
                                reducedMotion = reducedMotion,
                                onPause = onPauseVoice,
                                onResume = onResumeVoice,
                                onStop = onStopVoice,
                                onInterrupt = onInterruptSpeaking,
                                onToggleMute = onToggleSpeakerMuted,
                            )
                        } else {
                            ComposerRow(
                                input = input,
                                compact = compact,
                                hasAttachments = state.attachedScreenshots.isNotEmpty(),
                                addingScreenshot = state.screenshotRead != null,
                                waitingForOwner = state.waitingForScreenshotOwner,
                                canAttachMore = state.canAttachMore,
                                isSending = state.isSending,
                                onSubmit = {
                                    dismissKeyboard()
                                    onSubmitPrompt()
                                },
                                onStopSending = onStopSending,
                                onToggleVoice = {
                                    dismissKeyboard()
                                    onToggleVoice()
                                },
                                onOpenAttach = {
                                    dismissKeyboard()
                                    onAttachSheetOpenChange(true)
                                },
                            )
                        }
                    }
                }
            }

            if (state.attachSheetOpen) {
                AttachMediaOverlaySheet(
                    canCaptureScreenshot = state.seeScreenEnabled && state.activeContext?.isSensitive != true,
                    screenshotDisabledReason = when {
                        state.activeContext?.isSensitive == true -> "Private screen"
                        !state.seeScreenEnabled -> "See screen off in Settings"
                        else -> null
                    },
                    onDismiss = { onAttachSheetOpenChange(false) },
                    onPhotoLibrary = {
                        onAttachSheetOpenChange(false)
                        onPickPhotoLibrary()
                    },
                    onTakePhoto = {
                        onAttachSheetOpenChange(false)
                        onTakePhoto()
                    },
                    onFiles = {
                        onAttachSheetOpenChange(false)
                        onPickFiles()
                    },
                    onCaptureScreenshot = {
                        onAttachSheetOpenChange(false)
                        onCaptureScreenshot()
                    },
                    onSearchChat = {
                        onAttachSheetOpenChange(false)
                        if (!voiceActive) search = ""
                    },
                )
            }
        }
    }
}

@Composable
private fun ChatHeader(
    isExpanded: Boolean,
    compact: Boolean,
    notice: String?,
    onReconnect: (() -> Unit)?,
    isSensitiveScreen: Boolean,
    onReturnToOriginal: (() -> Unit)?,
    onToggleExpand: () -> Unit,
    onMinimize: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAlphaOverlayDockTokens.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = if (compact) 0.dp else 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (onReturnToOriginal != null) {
                IconButton(onClick = onReturnToOriginal) {
                    Icon(AlphaLucideIcons.ArrowLeft, contentDescription = "Back to original", tint = tokens.ink)
                }
            }
            AlphaStarburstBadge(size = 34.dp)
            if (onReconnect != null) {
                TextButton(
                    onClick = onReconnect,
                    modifier = Modifier.heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    Text("Reconnect", color = tokens.accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else if (notice != null) {
                Text(
                    text = notice,
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            if (isSensitiveScreen) {
                Surface(
                    shape = CircleShape,
                    color = tokens.composerSurface,
                    border = BorderStroke(1.dp, tokens.border),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = AlphaLucideIcons.Lock,
                            contentDescription = null,
                            tint = tokens.muted,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = "Private",
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.muted,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        if (notice == null) Box(
            modifier = Modifier
                .width(44.dp)
                .height(36.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(width = 40.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(tokens.border),
            )
        }

        Row(
            modifier = if (notice == null) Modifier.weight(1f) else Modifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.End),
        ) {
            IconButton(
                onClick = onToggleExpand,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = if (isExpanded) AlphaLucideIcons.Minimize2 else AlphaLucideIcons.Maximize2,
                    contentDescription = if (isExpanded) "Shrink chat" else "Expand chat",
                    tint = tokens.muted,
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(
                onClick = onMinimize,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = AlphaLucideIcons.ChevronDown,
                    contentDescription = "Minimize chat",
                    tint = tokens.muted,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun AttachedPageChip(
    label: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAlphaOverlayDockTokens.current
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = tokens.composerSurface,
        border = BorderStroke(width = 1.dp, color = tokens.border),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = AlphaLucideIcons.Globe,
                contentDescription = null,
                tint = tokens.ink,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = tokens.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 220.dp),
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(24.dp),
            ) {
                Icon(
                    imageVector = AlphaLucideIcons.Close,
                    contentDescription = "Remove attached page",
                    tint = tokens.muted,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

@Composable
private fun VoiceInterimBubble(
    transcript: String,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAlphaOverlayDockTokens.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .semantics { contentDescription = "Heard so far: $transcript" },
        horizontalArrangement = Arrangement.End,
    ) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 20.dp,
                topEnd = 20.dp,
                bottomStart = 20.dp,
                bottomEnd = 6.dp,
            ),
            color = tokens.alphaBlue.copy(alpha = 0.88f),
            modifier = Modifier.widthIn(max = 310.dp),
        ) {
            Text(
                text = transcript,
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.onAlphaBlue,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
    }
}

@Composable
private fun ComposerContextBar(
    label: String,
    excerpt: String,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAlphaOverlayDockTokens.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = tokens.composerSurface,
        border = BorderStroke(1.dp, tokens.border),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(2.5.dp)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(tokens.accent),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.accent,
                    maxLines = 1,
                )
                if (excerpt.isNotBlank()) {
                    Text(
                        text = excerpt,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            IconButton(
                onClick = onClear,
                modifier = Modifier.size(30.dp),
            ) {
                Icon(
                    imageVector = AlphaLucideIcons.Close,
                    contentDescription = "Clear $label",
                    tint = tokens.muted,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun InlineApprovalCard(
    approval: InlineApprovalRequest,
    onApprove: () -> Unit,
    onDecline: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAlphaOverlayDockTokens.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = tokens.composerSurface,
        border = BorderStroke(1.dp, tokens.border),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = AlphaLucideIcons.ShieldAlert,
                    contentDescription = null,
                    tint = tokens.accent,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = approval.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = tokens.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (approval.detail.isNotBlank()) {
                Text(
                    text = approval.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.muted,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                Surface(
                    onClick = onDecline,
                    shape = RoundedCornerShape(18.dp),
                    color = tokens.dockSurface,
                    border = BorderStroke(1.dp, tokens.border),
                ) {
                    Text(
                        text = approval.declineLabel,
                        style = MaterialTheme.typography.labelLarge,
                        color = tokens.muted,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
                Surface(
                    onClick = onApprove,
                    shape = RoundedCornerShape(18.dp),
                    color = tokens.alphaBlue,
                ) {
                    Text(
                        text = approval.approveLabel,
                        style = MaterialTheme.typography.labelLarge,
                        color = tokens.onAlphaBlue,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AssistTurnSection(
    turn: AssistTurn,
    reducedMotion: Boolean,
    selectedActionKey: String?,
    readingAloudTurnId: Int?,
    onToggleActions: (String) -> Unit,
    onQuote: (String) -> Unit,
    onCopy: (String) -> Boolean,
    onCopied: () -> Unit,
    onEdit: (Int) -> Unit,
    onReadAloud: ((Int) -> Unit)?,
    onFork: ((turnId: Int, includeAssistantReply: Boolean) -> Unit)?,
    onOpenCard: (OverlayCardSpec) -> Unit,
    questionAvailable: (String) -> Boolean,
    onSelectChoice: (String, Int) -> Unit,
    onRetryTurn: ((Int) -> Unit)?,
    onOpenSettings: (AlphaOverlayBrokerProtocol.ChatFailureAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAlphaOverlayDockTokens.current
    val haptic = LocalHapticFeedback.current
    val userKey = "u:${turn.id}"
    val assistantKey = "a:${turn.id}"
    val userActionsOpen = selectedActionKey == userKey
    val assistantActionsOpen = selectedActionKey == assistantKey
    val userBubbleShape = RoundedCornerShape(
        topStart = 20.dp,
        topEnd = 20.dp,
        bottomStart = 20.dp,
        bottomEnd = 6.dp,
    )

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (!turn.quotedText.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .widthIn(max = 290.dp)
                        .height(IntrinsicSize.Min)
                        .padding(end = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .width(2.dp)
                            .fillMaxHeight()
                            .background(tokens.border),
                    )
                    Text(
                        text = turn.quotedText,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.muted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Surface(
                shape = userBubbleShape,
                color = tokens.alphaBlue,
                modifier = Modifier
                    .widthIn(max = 310.dp)
                    .clip(userBubbleShape)
                    .combinedClickable(
                        onClick = { onToggleActions(userKey) },
                        onLongClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onToggleActions(userKey)
                        },
                    ),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (turn.attachments.isNotEmpty()) {
                        ScreenshotAttachmentStrip(
                            attachments = turn.attachments,
                            onRemove = null,
                            thumbnailSize = 54.dp,
                        )
                    }
                    Text(
                        text = turn.userPrompt,
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.onAlphaBlue,
                    )
                }
            }

            if (userActionsOpen) {
                MessageActionsRow(
                    isOwner = true,
                    readAloudActive = false,
                    onReply = { onQuote(turn.userPrompt) },
                    copyText = turn.userPrompt,
                    onCopy = onCopy,
                    onCopied = onCopied,
                    onEdit = { onEdit(turn.id) },
                    onFork = onFork?.let { fork -> { fork(turn.id, false) } },
                    onReadAloud = null,
                )
            }
        }

        if (turn.receipts.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = tokens.composerSurface,
                border = BorderStroke(width = 1.dp, color = tokens.border),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    turn.receipts.forEachIndexed { index, receipt ->
                        ReceiptRow(receipt = receipt)
                        if (index < turn.receipts.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 14.dp),
                                color = tokens.border,
                            )
                        }
                    }
                }
            }
        }

        if (turn.isPending) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(horizontal = 2.dp),
            ) {
                AlphaStarburstBadge(size = 20.dp)
                AlphaShimmerText(
                    text = "Thinking",
                    baseColor = tokens.muted,
                    highlightColor = tokens.ink,
                    style = MaterialTheme.typography.bodyMedium,
                    reducedMotion = reducedMotion,
                )
                AlphaThinkingDots(
                    color = tokens.voiceProcessing,
                    reducedMotion = reducedMotion,
                )
            }
        } else if (turn.answer.isNotEmpty()) {
            val parsedReply = remember(turn.answer) {
                OverlayRichTextParser.parse(turn.answer, streaming = false)
            }
            val formattedAnswer = remember(parsedReply.displayMarkdown, tokens) {
                OverlayRichTextParser.buildMarkdownAnnotatedString(
                    markdown = parsedReply.displayMarkdown,
                    codeBgColor = tokens.composerSurface,
                    codeTextColor = tokens.ink,
                    mutedTextColor = tokens.muted,
                    linkColor = tokens.alphaBlue,
                )
            }
            val cleanAssistantText = parsedReply.plainText.ifBlank { parsedReply.spokenText }
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.Start,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (formattedAnswer.text.isNotEmpty() || parsedReply.cards.isEmpty()) {
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .combinedClickable(
                                onClick = { onToggleActions(assistantKey) },
                                onLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onToggleActions(assistantKey)
                                },
                            )
                            .padding(horizontal = 2.dp, vertical = 2.dp),
                    ) {
                        AlphaStarburstBadge(
                            size = 20.dp,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                        Text(
                            text = formattedAnswer,
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (turn.isError) tokens.muted else tokens.ink,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                if (turn.isError && turn.showErrorRecovery) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 30.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (turn.canRetry && onRetryTurn != null) Surface(
                            onClick = { onRetryTurn(turn.id) },
                            shape = RoundedCornerShape(18.dp),
                            color = tokens.composerSurface,
                            border = BorderStroke(1.dp, tokens.border),
                        ) {
                            Text(
                                text = "Try again",
                                style = MaterialTheme.typography.labelLarge,
                                color = tokens.ink,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            )
                        }
                        if (turn.errorAction != AlphaOverlayBrokerProtocol.ChatFailureAction.NONE) {
                            Surface(
                                onClick = { onOpenSettings(turn.errorAction) },
                                shape = RoundedCornerShape(18.dp),
                                color = tokens.alphaBlue,
                            ) {
                                Text(
                                    text = "Open Settings",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = tokens.onAlphaBlue,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                )
                            }
                        }
                    }
                }

                if (parsedReply.cards.isNotEmpty()) {
                    if (formattedAnswer.text.isEmpty()) {
                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .combinedClickable(
                                    onClick = { onToggleActions(assistantKey) },
                                    onLongClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onToggleActions(assistantKey)
                                    },
                                ),
                        ) {
                            AlphaStarburstBadge(
                                size = 20.dp,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                parsedReply.cards.forEach { card ->
                                    OverlayStructuredCardView(
                                        card = card,
                                        onAction = { onOpenCard(card) },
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
                            parsedReply.cards.forEach { card ->
                                OverlayStructuredCardView(
                                    card = card,
                                    onAction = { onOpenCard(card) },
                                )
                            }
                        }
                    }
                }

                val choices = parsedReply.choices.filter { questionAvailable(it.name) }
                if (choices.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 30.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        choices.forEach { choice ->
                            OverlayShareChoiceRow(
                                choice = choice,
                                onSelect = { index -> onSelectChoice(choice.name, index) },
                            )
                        }
                    }
                }

                if (assistantActionsOpen) {
                    MessageActionsRow(
                        isOwner = false,
                        readAloudActive = readingAloudTurnId == turn.id,
                        onReply = { onQuote(cleanAssistantText) },
                        copyText = cleanAssistantText,
                        onCopy = onCopy,
                        onCopied = onCopied,
                        onEdit = null,
                        onFork = onFork?.let { fork -> { fork(turn.id, true) } },
                        onReadAloud = if (turn.isError) null else onReadAloud?.let { read -> { read(turn.id) } },
                    )
                }
            }
        }

        turn.calendar?.result?.let { result ->
            Text(
                text = result.text,
                style = MaterialTheme.typography.bodyLarge,
                color = tokens.ink,
                modifier = Modifier.padding(start = 30.dp),
            )
        }
    }
}

@Composable
private fun OverlayStructuredCardView(
    card: OverlayCardSpec,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAlphaOverlayDockTokens.current
    val actionLabel = card.actionLabel.ifBlank { if (card.isMapsCard) "Open in Maps" else "" }
    val icon = if (card.isMapsCard) AlphaLucideIcons.Waypoints else AlphaLucideIcons.FileText
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = tokens.composerSurface,
        border = BorderStroke(width = 1.dp, color = tokens.border),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tokens.alphaBlue,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = card.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.ink,
                )
            }
            card.lines.forEach { line ->
                if (line.isNotBlank()) {
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.muted,
                    )
                }
            }
            if (card.attribution.isNotBlank()) {
                Text(
                    text = card.attribution,
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.muted.copy(alpha = 0.85f),
                )
            }
            if (actionLabel.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = tokens.alphaBlue,
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .clickable(role = Role.Button, onClick = onAction),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = tokens.onAlphaBlue,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = actionLabel,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = tokens.onAlphaBlue,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OverlayShareChoiceRow(
    choice: ReplyChoice,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAlphaOverlayDockTokens.current
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        choice.options.forEachIndexed { index, option ->
            var position by remember(choice, index) { mutableStateOf<LayoutCoordinates?>(null) }
            val primary = index == 0
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = if (primary) tokens.alphaBlue else tokens.composerSurface,
                border = if (primary) null else BorderStroke(width = 1.dp, color = tokens.border),
                modifier = Modifier
                    .clip(RoundedCornerShape(18.dp))
                    .heightIn(min = 48.dp)
                    .onGloballyPositioned { position = it }
                    .clickable(role = Role.Button) {
                        val here = position?.takeIf { it.isAttached } ?: return@clickable
                        val bounds = here.boundsInWindow()
                        if (!bounds.isEmpty && bounds.width + 1f >= here.size.width && bounds.height + 1f >= here.size.height) {
                            onSelect(index)
                        }
                    },
            ) {
                Text(
                    text = option.label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = if (primary) tokens.onAlphaBlue else tokens.ink,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MessageActionsRow(
    isOwner: Boolean,
    readAloudActive: Boolean,
    onReply: () -> Unit,
    copyText: String,
    onCopy: (String) -> Boolean,
    onCopied: () -> Unit,
    onEdit: (() -> Unit)?,
    onFork: (() -> Unit)?,
    onReadAloud: (() -> Unit)?,
) {
    val tokens = LocalAlphaOverlayDockTokens.current

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = tokens.composerSurface,
        border = BorderStroke(1.dp, tokens.border),
    ) {
        FlowRow(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp, if (isOwner) Alignment.End else Alignment.Start),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            ActionPillItem(
                icon = AlphaLucideIcons.CornerUpLeft,
                label = "Reply",
                tint = tokens.ink,
                onClick = onReply,
            )
            MessageCopyAction(copyText, onCopy, onCopied) { label, modifier, copy ->
                ActionPillItem(
                    icon = AlphaLucideIcons.Copy, label = label,
                    tint = tokens.ink, modifier = modifier, onClick = copy,
                )
            }
            if (onEdit != null) {
                ActionPillItem(
                    icon = AlphaLucideIcons.Pencil,
                    label = "Edit",
                    tint = tokens.ink,
                    onClick = onEdit,
                )
            }
            if (onFork != null) {
                ActionPillItem(AlphaLucideIcons.GitBranch, "Fork", tokens.ink, onFork)
            }
            if (onReadAloud != null) {
                ActionPillItem(
                    icon = if (readAloudActive) AlphaLucideIcons.SquareFilled else AlphaLucideIcons.AudioLines,
                    label = if (readAloudActive) "Stop reading" else "Read aloud",
                    tint = tokens.accent,
                    onClick = onReadAloud,
                )
            }
        }
    }
}

@Composable
private fun ActionPillItem(
    icon: ImageVector,
    label: String,
    tint: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(15.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = tint,
            maxLines = 1,
        )
    }
}

@Composable
internal fun AssistSheetInlineSearchBar(
    query: String,
    matchCount: Int,
    activeIndex: Int,
    onQueryChange: (String) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
) {
    val tokens = LocalAlphaOverlayDockTokens.current
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = tokens.composerSurface,
        border = BorderStroke(1.dp, tokens.border),
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = AlphaLucideIcons.Search,
                contentDescription = null,
                tint = tokens.muted,
                modifier = Modifier.size(16.dp),
            )
            Column(Modifier.weight(1f)) {
                Box(contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) {
                        Text(
                            text = "Search messages…",
                            modifier = Modifier.clearAndSetSemantics {},
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = tokens.ink),
                        cursorBrush = SolidColor(tokens.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { if (matchCount > 0) onNext() }),
                        decorationBox = { field ->
                            Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) { field() }
                        },
                        modifier = Modifier.fillMaxWidth().ownerTextField("Search messages"),
                    )
                }
                if (query.isNotBlank()) {
                    Text(
                        text = if (matchCount == 0) "0 of 0" else "${activeIndex + 1} of $matchCount",
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.muted,
                    )
                }
            }
            IconButton(
                onClick = onPrevious,
                enabled = matchCount > 0,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = AlphaLucideIcons.ChevronUp,
                    contentDescription = "Previous match",
                    tint = if (matchCount > 0) tokens.ink else tokens.muted.copy(alpha = 0.4f),
                    modifier = Modifier.size(16.dp),
                )
            }
            IconButton(
                onClick = onNext,
                enabled = matchCount > 0,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = AlphaLucideIcons.ChevronDown,
                    contentDescription = "Next match",
                    tint = if (matchCount > 0) tokens.ink else tokens.muted.copy(alpha = 0.4f),
                    modifier = Modifier.size(16.dp),
                )
            }
            IconButton(
                onClick = onClose,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = AlphaLucideIcons.Close,
                    contentDescription = "Close search",
                    tint = tokens.muted,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
internal fun AttachMediaOverlaySheet(
    canCaptureScreenshot: Boolean,
    screenshotDisabledReason: String?,
    onDismiss: () -> Unit,
    onPhotoLibrary: () -> Unit,
    onTakePhoto: () -> Unit,
    onFiles: () -> Unit,
    onCaptureScreenshot: () -> Unit,
    onSearchChat: () -> Unit,
) {
    val tokens = LocalAlphaOverlayDockTokens.current
    val statusColors = LocalAlphaOverlayStatusColors.current

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(statusColors.scrim.copy(alpha = statusColors.scrim.alpha * 0.55f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
        contentAlignment = Alignment.BottomStart,
    ) {
        Surface(
            modifier = Modifier
                .navigationBarsPadding()
                .imePadding()
                .padding(start = 16.dp, bottom = 78.dp)
                .widthIn(min = 216.dp, max = 264.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
            shape = RoundedCornerShape(22.dp),
            color = tokens.sheetSurface,
            border = BorderStroke(1.dp, tokens.border),
            shadowElevation = 16.dp,
        ) {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()).padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                AttachMediaActionRow(
                    icon = AlphaLucideIcons.Camera,
                    title = "Camera",
                    enabled = true,
                    onClick = onTakePhoto,
                )
                AttachMediaActionRow(
                    icon = AlphaLucideIcons.Image,
                    title = "Photos",
                    enabled = true,
                    onClick = onPhotoLibrary,
                )
                AttachMediaActionRow(
                    icon = AlphaLucideIcons.Scan,
                    title = "Screenshot",
                    subtitle = if (canCaptureScreenshot) null else screenshotDisabledReason,
                    enabled = canCaptureScreenshot,
                    onClick = onCaptureScreenshot,
                )
                AttachMediaActionRow(
                    icon = AlphaLucideIcons.FileText,
                    title = "Files",
                    enabled = true,
                    onClick = onFiles,
                )
                HorizontalDivider(
                    color = tokens.border,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
                AttachMediaActionRow(
                    icon = AlphaLucideIcons.Search,
                    title = "Search chat",
                    enabled = true,
                    onClick = onSearchChat,
                )
            }
        }
    }
}

@Composable
private fun AttachMediaActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val tokens = LocalAlphaOverlayDockTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .alpha(if (enabled) 1f else 0.45f)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (enabled) tokens.ink else tokens.muted,
            modifier = Modifier.size(19.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = tokens.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ReceiptRow(
    receipt: AssistToolReceipt,
    modifier: Modifier = Modifier,
) {
    val statusColors = LocalAlphaOverlayStatusColors.current
    val tokens = LocalAlphaOverlayDockTokens.current

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(tokens.dockSurface),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = tierIcon(receipt.tier),
                contentDescription = null,
                tint = tokens.accent,
                modifier = Modifier.size(16.dp),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = receipt.toolLabel,
                style = MaterialTheme.typography.labelMedium,
                color = tokens.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = receipt.detail,
                style = MaterialTheme.typography.bodySmall,
                color = tokens.muted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (receipt.verified) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = AlphaLucideIcons.CircleCheck,
                    contentDescription = "Readback verified",
                    tint = statusColors.verified,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "#${receipt.readbackSnapId}",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.muted,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VoiceDockRow(
    phase: OverlayVoiceUiPhase,
    voiceLevel: Float,
    isSpeakerMuted: Boolean,
    reducedMotion: Boolean,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onInterrupt: () -> Unit,
    onToggleMute: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAlphaOverlayDockTokens.current
    val shape = RoundedCornerShape(tokens.composerRadius)
    val phaseAnnouncement = when (phase) {
        OverlayVoiceUiPhase.LISTENING -> "Listening"
        OverlayVoiceUiPhase.PAUSED -> "Microphone muted"
        OverlayVoiceUiPhase.TRANSCRIBING -> "Transcribing"
        OverlayVoiceUiPhase.THINKING -> "Thinking"
        OverlayVoiceUiPhase.SPEAKING -> "Speaking"
        OverlayVoiceUiPhase.IDLE -> "Idle"
    }
    val micMuted = phase == OverlayVoiceUiPhase.PAUSED
    val canToggleMic = phase == OverlayVoiceUiPhase.LISTENING || phase == OverlayVoiceUiPhase.PAUSED

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = "Voice conversation"
                stateDescription = phaseAnnouncement
                liveRegion = LiveRegionMode.Polite
            },
        shape = shape,
        color = tokens.composerSurface,
        border = BorderStroke(
            width = if (phase == OverlayVoiceUiPhase.LISTENING) 1.5.dp else 1.dp,
            color = if (phase == OverlayVoiceUiPhase.LISTENING) tokens.alphaBlue else tokens.border,
        ),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            val interrupt = if (phase == OverlayVoiceUiPhase.SPEAKING) {
                Modifier
                    .semantics { contentDescription = "Interrupt and listen" }
                    .clickable(role = Role.Button, onClick = onInterrupt)
            } else Modifier
            Box(
                modifier = Modifier
                    .weight(1f)
                    .widthIn(min = 48.dp)
                    .height(48.dp)
                    .then(interrupt)
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                AlphaVoiceWaveform(
                    phase = phase,
                    voiceLevel = voiceLevel,
                    barCount = 35,
                    reducedMotion = reducedMotion,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            IconButton(
                onClick = onToggleMute,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = if (isSpeakerMuted) AlphaLucideIcons.VolumeX else AlphaLucideIcons.Volume2,
                    contentDescription = if (isSpeakerMuted) "Unmute speaker" else "Mute speaker",
                    tint = if (isSpeakerMuted) tokens.muted else tokens.ink,
                    modifier = Modifier.size(19.dp),
                )
            }

            IconButton(
                onClick = { if (micMuted) onResume() else onPause() },
                enabled = canToggleMic,
                modifier = Modifier
                    .size(48.dp)
                    .alpha(if (canToggleMic) 1f else 0.35f),
            ) {
                Icon(
                    imageVector = if (micMuted || !canToggleMic) AlphaLucideIcons.MicOff else AlphaLucideIcons.Mic,
                    contentDescription = when {
                        !canToggleMic -> "Microphone paused while Alpha responds"
                        micMuted -> "Unmute microphone"
                        else -> "Mute microphone"
                    },
                    tint = if (micMuted) tokens.muted else tokens.ink,
                    modifier = Modifier.size(19.dp),
                )
            }

            Surface(
                onClick = onStop,
                shape = CircleShape,
                color = tokens.alphaBlue,
                modifier = Modifier.size(48.dp).semantics { role = Role.Button },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = AlphaLucideIcons.SquareFilled,
                        contentDescription = "Stop voice",
                        tint = tokens.onAlphaBlue,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ComposerRow(
    input: ComposerInput,
    compact: Boolean,
    hasAttachments: Boolean,
    addingScreenshot: Boolean,
    waitingForOwner: Boolean,
    canAttachMore: Boolean,
    isSending: Boolean,
    onSubmit: () -> Unit,
    onStopSending: () -> Unit,
    onToggleVoice: () -> Unit,
    onOpenAttach: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val value = input.value.text
    val tokens = LocalAlphaOverlayDockTokens.current
    val canSend = (value.isNotBlank() || hasAttachments) && !isSending && !addingScreenshot

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp),
        shape = RoundedCornerShape(tokens.composerRadius),
        color = tokens.composerSurface,
        border = BorderStroke(width = 1.dp, color = tokens.border),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onOpenAttach,
                enabled = canAttachMore && !isSending,
                modifier = Modifier
                    .size(48.dp)
                    .alpha(if (canAttachMore && !isSending) 1f else 0.35f),
            ) {
                Icon(
                    imageVector = AlphaLucideIcons.Plus,
                    contentDescription = "Attach media",
                    tint = tokens.ink,
                    modifier = Modifier.size(20.dp),
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 6.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) {
                    Text(
                        text = when {
                            waitingForOwner -> "Adding screenshot…"
                            hasAttachments -> "Add a note or send"
                            else -> "Message Alpha"
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        color = tokens.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = input.value,
                    onValueChange = input.change,
                    enabled = !waitingForOwner,
                    singleLine = compact,
                    maxLines = if (compact) 1 else 4,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = tokens.ink),
                    cursorBrush = SolidColor(tokens.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { if (canSend) onSubmit() }),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Message Alpha" },
                    decorationBox = { field ->
                        Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) { field() }
                    },
                )
            }

            Spacer(modifier = Modifier.width(4.dp))

            when {
                addingScreenshot -> {
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp).semantics { contentDescription = "Adding screenshot" },
                            color = tokens.alphaBlue,
                        )
                    }
                }
                isSending -> {
                    Surface(
                        onClick = onStopSending,
                        shape = CircleShape,
                        color = tokens.alphaBlue,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = AlphaLucideIcons.SquareFilled,
                                contentDescription = "Stop reply",
                                tint = tokens.onAlphaBlue,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
                canSend -> {
                    Surface(
                        onClick = onSubmit,
                        shape = CircleShape,
                        color = tokens.alphaBlue,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = AlphaLucideIcons.ArrowUp,
                                contentDescription = "Send",
                                tint = tokens.onAlphaBlue,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                }
                else -> {
                    Surface(
                        onClick = onToggleVoice,
                        shape = CircleShape,
                        color = tokens.dockSurface,
                        border = BorderStroke(1.dp, tokens.border),
                        modifier = Modifier.size(48.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = AlphaLucideIcons.Mic,
                                contentDescription = "Voice input",
                                tint = tokens.ink,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun tierIcon(tier: ControlLadderTier): ImageVector = when (tier) {
    ControlLadderTier.DIRECT_OS -> AlphaLucideIcons.SlidersHorizontal
    ControlLadderTier.APP_FUNCTIONS -> AlphaLucideIcons.Puzzle
    ControlLadderTier.ACCESSIBILITY -> AlphaLucideIcons.Pointer
    ControlLadderTier.CONTROL_BRIDGE_V2 -> AlphaLucideIcons.Layers
}

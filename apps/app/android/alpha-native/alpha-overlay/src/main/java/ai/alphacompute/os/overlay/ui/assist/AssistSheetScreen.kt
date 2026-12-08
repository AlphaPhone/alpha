package ai.alphacompute.os.overlay.ui.assist

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.alphacompute.os.overlay.model.ActiveAppContext
import ai.alphacompute.os.overlay.model.AssistSheetState
import ai.alphacompute.os.overlay.model.AssistToolReceipt
import ai.alphacompute.os.overlay.model.AssistTurn
import ai.alphacompute.os.overlay.model.ControlLadderTier
import ai.alphacompute.os.overlay.model.InlineApprovalRequest
import ai.alphacompute.os.overlay.model.OverlayVoiceUiPhase
import ai.alphacompute.os.overlay.ui.components.AlphaLucideIcons
import ai.alphacompute.os.overlay.ui.components.AlphaOverlayMotion
import ai.alphacompute.os.overlay.ui.components.AlphaShimmerText
import ai.alphacompute.os.overlay.ui.components.AlphaStarburstBadge
import ai.alphacompute.os.overlay.ui.components.AlphaThinkingDots
import ai.alphacompute.os.overlay.ui.components.AlphaVoiceWaveform
import ai.alphacompute.os.overlay.ui.components.ScreenshotAttachmentStrip
import ai.alphacompute.os.overlay.ui.components.rememberReducedMotion
import ai.alphacompute.os.overlay.ui.theme.LocalAlphaOverlayDockTokens
import ai.alphacompute.os.overlay.ui.theme.LocalAlphaOverlayStatusColors
import kotlinx.coroutines.launch

/**
 * Pure native OG-faithful Ask Alpha System Bottom Sheet.
 *
 * Strictly enforces Alpha OS anti-slop UX rules:
 * - Zero suggestion chips
 * - Zero canned acknowledgements
 * - Zero status/error text clutter near the composer
 */
@Composable
fun AssistSheetScreen(
    state: AssistSheetState,
    onComposerChanged: (String) -> Unit,
    onSubmitPrompt: () -> Unit,
    onToggleVoice: () -> Unit,
    onCycleContext: () -> Unit,
    onOpenPhoneUseHud: () -> Unit,
    onDismiss: () -> Unit,
    onRemoveScreenshot: (String) -> Unit = {},
    onPauseVoice: () -> Unit = {},
    onResumeVoice: () -> Unit = {},
    onStopVoice: () -> Unit = onToggleVoice,
    onInterruptSpeaking: () -> Unit = onToggleVoice,
    onToggleSpeakerMuted: () -> Unit = {},
    onStopSending: () -> Unit = {},
    onApproveInline: () -> Unit = {},
    onDeclineInline: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val statusColors = LocalAlphaOverlayStatusColors.current
    val tokens = LocalAlphaOverlayDockTokens.current
    val reducedMotion = rememberReducedMotion()
    val density = LocalDensity.current
    val risePx = with(density) { 28.dp.toPx() }
    val riseProgress = remember { Animatable(if (reducedMotion) 1f else 0f) }
    val listState = rememberLazyListState()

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

    LaunchedEffect(state.turns.size) {
        if (state.turns.isNotEmpty()) {
            listState.animateScrollToItem(state.turns.lastIndex)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(statusColors.scrim.copy(alpha = statusColors.scrim.alpha * riseProgress.value))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 600.dp)
                .graphicsLayer {
                    translationY = (1f - riseProgress.value) * risePx
                    alpha = riseProgress.value
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
            shape = RoundedCornerShape(
                topStart = tokens.chatSheetRadius,
                topEnd = tokens.chatSheetRadius,
            ),
            color = tokens.sheetSurface,
            border = BorderStroke(width = 1.dp, color = tokens.border),
            shadowElevation = 20.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 18.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp, bottom = 10.dp),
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
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    val activeContext = state.activeContext
                    if (activeContext != null) {
                        ActiveContextPill(
                            context = activeContext,
                            onClick = onCycleContext,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    } else {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f, fill = false),
                        ) {
                            AlphaStarburstBadge(size = 28.dp)
                            Text(
                                text = "Ask Alpha",
                                style = MaterialTheme.typography.titleMedium,
                                color = tokens.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (!state.brokerConnected) {
                                Surface(
                                    shape = CircleShape,
                                    color = tokens.composerSurface,
                                    border = BorderStroke(1.dp, tokens.border),
                                ) {
                                    Text(
                                        text = "Disconnected",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = tokens.muted,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    )
                                }
                            }
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        IconButton(
                            onClick = onOpenPhoneUseHud,
                            modifier = Modifier.size(38.dp),
                        ) {
                            Icon(
                                imageVector = AlphaLucideIcons.PictureInPicture2,
                                contentDescription = "Open Phone Use HUD",
                                tint = tokens.muted,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.size(38.dp),
                        ) {
                            Icon(
                                imageVector = AlphaLucideIcons.Close,
                                contentDescription = "Dismiss Ask Alpha",
                                tint = tokens.muted,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                if (state.turns.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 132.dp, max = 210.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (state.brokerConnected) {
                                "Ask Alpha anything about your screen or device."
                            } else {
                                "Alpha Core is not connected. Open Alpha Phone to chat."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.muted,
                        )
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 160.dp, max = 330.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        contentPadding = PaddingValues(vertical = 4.dp),
                    ) {
                        items(state.turns, key = { it.id }) { turn ->
                            AssistTurnSection(turn = turn, reducedMotion = reducedMotion)
                        }
                    }
                }

                val approval = state.pendingApproval
                if (approval != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    InlineApprovalCard(
                        approval = approval,
                        onApprove = onApproveInline,
                        onDecline = onDeclineInline,
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                if (state.attachedScreenshots.isNotEmpty()) {
                    ScreenshotAttachmentStrip(
                        attachments = state.attachedScreenshots,
                        onRemove = onRemoveScreenshot,
                        modifier = Modifier.padding(bottom = 10.dp),
                    )
                }

                val showVoiceStrip = state.voicePhase == OverlayVoiceUiPhase.LISTENING ||
                    state.voicePhase == OverlayVoiceUiPhase.PAUSED ||
                    state.voicePhase == OverlayVoiceUiPhase.TRANSCRIBING ||
                    state.voicePhase == OverlayVoiceUiPhase.SPEAKING

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 14.dp)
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
                        OgVoiceDockRow(
                            phase = state.voicePhase,
                            voiceLevel = state.voiceLevel,
                            partialTranscript = state.voicePartialTranscript,
                            isSpeakerMuted = state.isSpeakerMuted,
                            reducedMotion = reducedMotion,
                            onPause = onPauseVoice,
                            onResume = onResumeVoice,
                            onStop = onStopVoice,
                            onInterrupt = onInterruptSpeaking,
                            onToggleMute = onToggleSpeakerMuted,
                        )
                    } else {
                        OgComposerRow(
                            value = state.composerText,
                            hasAttachments = state.attachedScreenshots.isNotEmpty(),
                            isSending = state.isSending,
                            onValueChange = onComposerChanged,
                            onSubmit = onSubmitPrompt,
                            onStopSending = onStopSending,
                            onToggleVoice = onToggleVoice,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ActiveContextPill(
    context: ActiveAppContext,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAlphaOverlayDockTokens.current
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = CircleShape,
        color = tokens.composerSurface,
        border = BorderStroke(width = 1.dp, color = tokens.border),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Icon(
                imageVector = if (context.usesAppFunctions) {
                    AlphaLucideIcons.Waypoints
                } else {
                    AlphaLucideIcons.Eye
                },
                contentDescription = null,
                tint = tokens.accent,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = context.pillLabel,
                style = MaterialTheme.typography.labelMedium,
                color = tokens.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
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

@Composable
private fun AssistTurnSection(
    turn: AssistTurn,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAlphaOverlayDockTokens.current
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            Surface(
                shape = RoundedCornerShape(
                    topStart = 20.dp,
                    topEnd = 20.dp,
                    bottomStart = 20.dp,
                    bottomEnd = 6.dp,
                ),
                color = tokens.alphaBlue,
                modifier = Modifier.widthIn(max = 310.dp),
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
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(horizontal = 2.dp),
            ) {
                AlphaStarburstBadge(
                    size = 20.dp,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Text(
                    text = turn.answer,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (turn.isError) MaterialTheme.colorScheme.error else tokens.ink,
                    modifier = Modifier.weight(1f),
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

@Composable
private fun OgVoiceDockRow(
    phase: OverlayVoiceUiPhase,
    voiceLevel: Float,
    partialTranscript: String,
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
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp),
        shape = shape,
        color = tokens.composerSurface,
        border = BorderStroke(
            width = if (phase == OverlayVoiceUiPhase.LISTENING) 1.5.dp else 1.dp,
            color = if (phase == OverlayVoiceUiPhase.LISTENING) tokens.alphaBlue else tokens.border,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AlphaVoiceWaveform(
                phase = phase,
                voiceLevel = voiceLevel,
                barCount = 15,
                reducedMotion = reducedMotion,
                modifier = Modifier
                    .width(74.dp)
                    .clickable(
                        enabled = phase == OverlayVoiceUiPhase.SPEAKING,
                        onClick = onInterrupt,
                    ),
            )

            Box(modifier = Modifier.weight(1f)) {
                when (phase) {
                    OverlayVoiceUiPhase.TRANSCRIBING -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            AlphaShimmerText(
                                text = "Transcribing",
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
                    }
                    OverlayVoiceUiPhase.PAUSED -> {
                        Text(
                            text = "Paused",
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.voicePaused,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    OverlayVoiceUiPhase.SPEAKING -> {
                        Text(
                            text = "Speaking - tap to interrupt",
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable(onClick = onInterrupt),
                        )
                    }
                    else -> {
                        Text(
                            text = partialTranscript.ifBlank { "Listening" },
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            when (phase) {
                OverlayVoiceUiPhase.LISTENING -> {
                    IconButton(onClick = onPause, modifier = Modifier.size(40.dp)) {
                        Icon(
                            imageVector = AlphaLucideIcons.Pause,
                            contentDescription = "Pause listening",
                            tint = tokens.ink,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                OverlayVoiceUiPhase.PAUSED -> {
                    IconButton(onClick = onResume, modifier = Modifier.size(40.dp)) {
                        Icon(
                            imageVector = AlphaLucideIcons.Play,
                            contentDescription = "Resume listening",
                            tint = tokens.ink,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                OverlayVoiceUiPhase.SPEAKING -> {
                    IconButton(onClick = onToggleMute, modifier = Modifier.size(40.dp)) {
                        Icon(
                            imageVector = if (isSpeakerMuted) AlphaLucideIcons.VolumeX else AlphaLucideIcons.Volume2,
                            contentDescription = if (isSpeakerMuted) "Unmute speaker" else "Mute speaker",
                            tint = tokens.ink,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                else -> Unit
            }

            Surface(
                onClick = onStop,
                shape = CircleShape,
                color = if (phase == OverlayVoiceUiPhase.PAUSED) tokens.dockSurface else tokens.alphaBlue,
                border = if (phase == OverlayVoiceUiPhase.PAUSED) BorderStroke(1.dp, tokens.border) else null,
                modifier = Modifier.size(42.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (phase == OverlayVoiceUiPhase.PAUSED) {
                            AlphaLucideIcons.Close
                        } else {
                            AlphaLucideIcons.SquareFilled
                        },
                        contentDescription = if (phase == OverlayVoiceUiPhase.PAUSED) "Dismiss voice" else "Stop voice",
                        tint = if (phase == OverlayVoiceUiPhase.PAUSED) tokens.ink else tokens.onAlphaBlue,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun OgComposerRow(
    value: String,
    hasAttachments: Boolean,
    isSending: Boolean,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onStopSending: () -> Unit,
    onToggleVoice: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAlphaOverlayDockTokens.current
    val canSend = (value.isNotBlank() || hasAttachments) && !isSending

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
                .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) {
                    Text(
                        text = if (hasAttachments) "Add a note or send screenshot" else "Ask Alpha",
                        style = MaterialTheme.typography.bodyLarge,
                        color = tokens.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = tokens.ink),
                    cursorBrush = SolidColor(tokens.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { if (canSend) onSubmit() }),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Message Alpha" },
                )
            }

            Spacer(modifier = Modifier.width(6.dp))

            when {
                isSending -> {
                    Surface(
                        onClick = onStopSending,
                        shape = CircleShape,
                        color = tokens.alphaBlue,
                        modifier = Modifier.size(42.dp),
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
                        modifier = Modifier.size(42.dp),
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
                        modifier = Modifier.size(42.dp),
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

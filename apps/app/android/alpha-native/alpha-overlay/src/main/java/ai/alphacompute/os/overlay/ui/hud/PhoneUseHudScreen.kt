package ai.alphacompute.os.overlay.ui.hud

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.alphacompute.os.overlay.HudPane
import ai.alphacompute.os.overlay.hudResizeLabel
import ai.alphacompute.os.overlay.model.ExecutionSurface
import ai.alphacompute.os.overlay.model.HudLifecycleState
import ai.alphacompute.os.overlay.model.HudSheetTab
import ai.alphacompute.os.overlay.model.PhoneUseHudState
import ai.alphacompute.os.overlay.model.PhoneUseStep
import ai.alphacompute.os.overlay.model.StepReadbackStatus
import ai.alphacompute.os.overlay.model.TakeoverTrigger
import ai.alphacompute.os.overlay.navigationPane
import ai.alphacompute.os.overlay.ui.assist.tierIcon
import ai.alphacompute.os.overlay.ui.components.AlphaLucideIcons
import ai.alphacompute.os.overlay.ui.components.AlphaOverlayMotion
import ai.alphacompute.os.overlay.ui.components.AlphaShimmerText
import ai.alphacompute.os.overlay.ui.components.rememberReducedMotion
import ai.alphacompute.os.overlay.ui.theme.LocalAlphaOverlayDockTokens
import ai.alphacompute.os.overlay.ui.theme.LocalAlphaOverlayStatusColors

private fun LayoutCoordinates.isPlacedInWindow(): Boolean =
    isAttached && boundsInWindow().let { it.width > 0f && it.height > 0f }

/**
 * Pure native Android 16 Phone Use Live HUD, Human Takeover Overlay, and Notification Digest Sheet.
 *
 * Renders only live state polled from Alpha Core over `IAlphaAgentBroker` with honest idle,
 * disconnected, error, takeover, and stop states and zero local demo or simulation controls.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PhoneUseHudScreen(
    state: PhoneUseHudState,
    onInstantStop: () -> Unit,
    onToggleSheetExpanded: () -> Unit,
    onSelectTab: (HudSheetTab) -> Unit,
    onHudRendered: (HudPane?) -> Unit,
    onOwnerTakeOver: () -> Unit,
    onReconcileAndResume: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val statusColors = LocalAlphaOverlayStatusColors.current
    val tokens = LocalAlphaOverlayDockTokens.current
    val reducedMotion = rememberReducedMotion()
    val riseMs = AlphaOverlayMotion.resolveDurationMs(AlphaOverlayMotion.DURATION_RISE_MS, reducedMotion)
    val sheet = remember { MutableTransitionState(state.sheetExpanded) }
    var resizePlaced by remember { mutableStateOf(false) }
    var tabsPlaced by remember { mutableStateOf(false) }
    val rendered = state.navigationPane()?.takeIf { pane ->
        resizePlaced && sheet.isIdle && sheet.currentState == pane.expanded &&
            (!pane.expanded || tabsPlaced)
    }
    DisposableEffect(onHudRendered) {
        onDispose { onHudRendered(null) }
    }
    SideEffect {
        sheet.targetState = state.sheetExpanded
        onHudRendered(rendered)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(statusColors.scrim)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
    ) {
        FloatingStatusPill(
            state = state,
            reducedMotion = reducedMotion,
            onToggleExpand = onToggleSheetExpanded,
            onTogglePlaced = { resizePlaced = it },
            onStop = onInstantStop,
            onDismiss = onDismiss,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 12.dp, start = 16.dp, end = 16.dp)
                .widthIn(max = 560.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
        )

        AnimatedVisibility(
            visibleState = sheet,
            enter = fadeIn(tween(riseMs, easing = AlphaOverlayMotion.EaseStandard)) +
                expandVertically(
                    animationSpec = tween(riseMs, easing = AlphaOverlayMotion.EaseStandard),
                    expandFrom = Alignment.Bottom,
                ),
            exit = fadeOut(tween(AlphaOverlayMotion.resolveDurationMs(AlphaOverlayMotion.DURATION_BASE_MS, reducedMotion))) +
                shrinkVertically(shrinkTowards = Alignment.Bottom),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .widthIn(max = 600.dp),
        ) {
            DisposableEffect(Unit) {
                onDispose { tabsPlaced = false }
            }
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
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
                border = BorderStroke(1.dp, tokens.border),
                shadowElevation = 20.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 18.dp)
                        .padding(bottom = 8.dp),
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

                    SingleChoiceSegmentedButtonRow(
                        modifier = Modifier.fillMaxWidth().onGloballyPositioned { tabsPlaced = it.isPlacedInWindow() },
                    ) {
                        HudSheetTab.entries.forEachIndexed { index, tab ->
                            SegmentedButton(
                                selected = state.activeTab == tab,
                                onClick = { onSelectTab(tab) },
                                shape = SegmentedButtonDefaults.itemShape(
                                    index = index,
                                    count = HudSheetTab.entries.size,
                                ),
                                label = {
                                    Text(
                                        text = tab.label,
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 1,
                                    )
                                },
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 520.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(bottom = 28.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        when (state.activeTab) {
                            HudSheetTab.PHONE_USE -> {
                                PhoneUseSheetBody(
                                    state = state,
                                    onOwnerTakeOver = onOwnerTakeOver,
                                    onReconcileAndResume = onReconcileAndResume,
                                    onInstantStop = onInstantStop,
                                )
                            }
                            HudSheetTab.NOTIFICATION_DIGEST -> {
                                NotificationDigestSection(
                                    entries = state.digestEntries,
                                    brokerConnected = state.brokerConnected,
                                    digestLoaded = state.digestLoaded,
                                    partial = state.digestPartial,
                                    errorMessage = state.digestError,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FloatingStatusPill(
    state: PhoneUseHudState,
    reducedMotion: Boolean,
    onToggleExpand: () -> Unit,
    onTogglePlaced: (Boolean) -> Unit,
    onStop: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val statusColors = LocalAlphaOverlayStatusColors.current
    val tokens = LocalAlphaOverlayDockTokens.current
    val activePulse = state.lifecycle == HudLifecycleState.RUNNING ||
        state.lifecycle == HudLifecycleState.PAUSED_FOR_TAKEOVER

    val dotAlpha = if (activePulse && !reducedMotion) {
        val pulseTransition = rememberInfiniteTransition(label = "hud_status_dot")
        val pulse by pulseTransition.animateFloat(
            initialValue = 0.4f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1000, easing = AlphaOverlayMotion.EaseEmphasized),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "hud_dot_alpha",
        )
        pulse
    } else if (activePulse) {
        1.0f
    } else {
        0.55f
    }

    val dotColor: Color = when (state.lifecycle) {
        HudLifecycleState.RUNNING -> statusColors.liveDot
        HudLifecycleState.PAUSED_FOR_TAKEOVER -> statusColors.caution
        HudLifecycleState.IDLE, HudLifecycleState.STOPPED -> tokens.muted
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(tokens.dockRadius),
        color = tokens.dockSurface,
        shadowElevation = 10.dp,
        border = BorderStroke(width = 1.dp, color = tokens.border),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .alpha(dotAlpha)
                    .clip(CircleShape)
                    .background(dotColor),
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClick = onToggleExpand),
            ) {
                if (state.lifecycle == HudLifecycleState.RUNNING) {
                    AlphaShimmerText(
                        text = state.statusPillTitle,
                        baseColor = tokens.ink,
                        highlightColor = tokens.accent,
                        style = MaterialTheme.typography.labelLarge,
                        reducedMotion = reducedMotion,
                    )
                } else {
                    Text(
                        text = state.statusPillTitle,
                        style = MaterialTheme.typography.labelLarge,
                        color = tokens.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = state.statusPillSubtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            IconButton(
                onClick = onToggleExpand,
                modifier = Modifier.size(36.dp).onGloballyPositioned { onTogglePlaced(it.isPlacedInWindow()) },
            ) {
                Icon(
                    imageVector = if (state.sheetExpanded) {
                        AlphaLucideIcons.ChevronUp
                    } else {
                        AlphaLucideIcons.ChevronDown
                    },
                    contentDescription = hudResizeLabel(state.sheetExpanded),
                    tint = tokens.muted,
                    modifier = Modifier.size(19.dp),
                )
            }

            if (state.canStop) {
                Surface(
                    onClick = onStop,
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.error,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = AlphaLucideIcons.SquareFilled,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onError,
                            modifier = Modifier.size(12.dp),
                        )
                        Text(
                            text = "Stop",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onError,
                        )
                    }
                }
            } else {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = AlphaLucideIcons.Close,
                        contentDescription = "Close HUD",
                        tint = tokens.muted,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun PhoneUseSheetBody(
    state: PhoneUseHudState,
    onOwnerTakeOver: () -> Unit,
    onReconcileAndResume: () -> Unit,
    onInstantStop: () -> Unit,
) {
    val tokens = LocalAlphaOverlayDockTokens.current

    if (state.actionError != null) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.errorContainer,
        ) {
            Text(
                text = state.actionError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
    }

    if (state.lifecycle == HudLifecycleState.IDLE) {
        val (title, detail) = if (state.brokerConnected) {
            "No active Phone Use session" to
                "When Alpha operates an app on your behalf, live steps, readback verification, and an instant Stop control appear here."
        } else {
            "Alpha Core is not connected" to
                "Open Alpha Phone to inspect live Phone Use sessions and control leases."
        }
        HudStatusCard(title = title, detail = detail)
        return
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = tokens.composerSurface,
        border = BorderStroke(width = 1.dp, color = tokens.border),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Surface(
                shape = CircleShape,
                color = tokens.dockSurface,
                border = BorderStroke(1.dp, tokens.border),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = tierIcon(state.activeTier),
                        contentDescription = null,
                        tint = tokens.accent,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = state.activeTier.displayName,
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.ink,
                        maxLines = 1,
                    )
                }
            }

            Surface(
                shape = CircleShape,
                color = tokens.dockSurface,
                border = BorderStroke(1.dp, tokens.border),
            ) {
                Text(
                    text = if (state.surface == ExecutionSurface.VIRTUAL_DISPLAY) {
                        "VirtualDisplay #${state.displayId}"
                    } else {
                        "Foreground"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = tokens.ink,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }
    }

    if (state.steps.isNotEmpty()) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = tokens.composerSurface,
            border = BorderStroke(width = 1.dp, color = tokens.border),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                state.steps.forEachIndexed { index, step ->
                    PhoneUseStepRow(step = step)
                    if (index < state.steps.lastIndex) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 14.dp),
                            color = tokens.border,
                        )
                    }
                }
            }
        }
    } else if (state.lifecycle == HudLifecycleState.RUNNING) {
        val targetLabel = state.targetAppName.ifBlank { state.targetPackage.ifBlank { "active app" } }
        HudStatusCard(
            title = "Lease active for $targetLabel",
            detail = "Waiting for the next verified Phone Use action.",
        )
    }

    if (state.lifecycle == HudLifecycleState.PAUSED_FOR_TAKEOVER && state.takeoverCardExpanded) {
        HumanTakeoverCard(
            trigger = state.takeoverTrigger,
            targetAppName = state.targetAppName.ifBlank { state.targetPackage.ifBlank { "Active app" } },
            ownerInControl = state.ownerInControl,
            canTakeOver = state.canTakeOver,
            canResume = state.canResume,
            onTakeOver = onOwnerTakeOver,
            onReconcileAndResume = onReconcileAndResume,
            onStop = onInstantStop,
        )
    } else if (state.lifecycle == HudLifecycleState.RUNNING) {
        Text(
            text = if (state.latestSnapId > 0) {
                "Readback snap #${state.latestSnapId} - Lease active"
            } else {
                "Lease active"
            },
            style = MaterialTheme.typography.bodySmall,
            color = tokens.muted,
        )
    } else if (state.lifecycle == HudLifecycleState.STOPPED) {
        HudStatusCard(
            title = "Session halted",
            detail = "Lease revoked and VirtualDisplay released.",
        )
    }
}

@Composable
private fun HudStatusCard(
    title: String,
    detail: String,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAlphaOverlayDockTokens.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = tokens.composerSurface,
        border = BorderStroke(1.dp, tokens.border),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = tokens.ink,
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = tokens.muted,
            )
        }
    }
}

@Composable
private fun PhoneUseStepRow(
    step: PhoneUseStep,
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
                .size(28.dp)
                .clip(CircleShape)
                .background(tokens.dockSurface),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = tierIcon(step.tier),
                contentDescription = null,
                tint = tokens.accent,
                modifier = Modifier.size(15.dp),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = step.summary,
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = step.tier.displayName,
                style = MaterialTheme.typography.labelSmall,
                color = tokens.muted,
            )
        }

        when {
            step.isReadbackVerified -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = AlphaLucideIcons.CircleCheck,
                        contentDescription = "Observed readback verified",
                        tint = statusColors.verified,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = if (step.readbackSnapId != null) "Snap #${step.readbackSnapId}" else "Verified",
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColors.verified,
                    )
                }
            }
            step.status == StepReadbackStatus.PAUSED_FOR_TAKEOVER -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = AlphaLucideIcons.CirclePause,
                        contentDescription = "Paused for human takeover",
                        tint = statusColors.caution,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Paused",
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColors.caution,
                    )
                }
            }
            step.status == StepReadbackStatus.BLOCKED_STALE_READBACK -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = AlphaLucideIcons.CircleAlert,
                        contentDescription = "Blocked stale readback",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Stale",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            else -> {
                Text(
                    text = "Active",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.accent,
                )
            }
        }
    }
}

@Composable
private fun HumanTakeoverCard(
    trigger: TakeoverTrigger,
    targetAppName: String,
    ownerInControl: Boolean,
    canTakeOver: Boolean,
    canResume: Boolean,
    onTakeOver: () -> Unit,
    onReconcileAndResume: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val statusColors = LocalAlphaOverlayStatusColors.current
    val tokens = LocalAlphaOverlayDockTokens.current
    val resolvedTrigger = if (trigger == TakeoverTrigger.NONE) TakeoverTrigger.PROTECTED_SCREEN else trigger

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = tokens.composerSurface,
        border = BorderStroke(
            width = 1.dp,
            color = statusColors.caution.copy(alpha = 0.55f),
        ),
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
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(statusColors.cautionContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = takeoverIcon(resolvedTrigger),
                        contentDescription = null,
                        tint = statusColors.onCautionContainer,
                        modifier = Modifier.size(19.dp),
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (ownerInControl) {
                            "You have foreground control"
                        } else {
                            resolvedTrigger.title
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = tokens.ink,
                    )
                    Text(
                        text = "$targetAppName paused for owner control",
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.muted,
                    )
                }

                Surface(
                    shape = CircleShape,
                    color = statusColors.cautionContainer,
                ) {
                    Text(
                        text = resolvedTrigger.badgeLabel.ifBlank { "Takeover" },
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColors.onCautionContainer,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                }
            }

            Text(
                text = when {
                    !canTakeOver -> "Waiting for confirmation from Alpha Core. You can still stop Phone Use."
                    canResume -> "The screen has been checked. Resume when you’re ready."
                    ownerInControl -> "Waiting for a fresh screen check before you can resume."
                    else -> resolvedTrigger.defaultGuidance
                },
                style = MaterialTheme.typography.bodySmall,
                color = tokens.muted,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (ownerInControl) {
                    Button(
                        onClick = onReconcileAndResume,
                        enabled = canResume,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = tokens.alphaBlue,
                            contentColor = tokens.onAlphaBlue,
                        ),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = AlphaLucideIcons.ShieldCheck,
                            contentDescription = null,
                            modifier = Modifier.size(17.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Resume")
                    }
                } else {
                    Button(
                        onClick = onTakeOver,
                        enabled = canTakeOver,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = tokens.alphaBlue,
                            contentColor = tokens.onAlphaBlue,
                        ),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Take Over")
                    }
                }

                FilledTonalButton(
                    onClick = onStop,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = AlphaLucideIcons.SquareFilled,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Stop")
                }
            }
        }
    }
}

private fun takeoverIcon(trigger: TakeoverTrigger): ImageVector = when (trigger) {
    TakeoverTrigger.NONE, TakeoverTrigger.SIGN_IN -> AlphaLucideIcons.Lock
    TakeoverTrigger.PAYMENT -> AlphaLucideIcons.CreditCard
    TakeoverTrigger.PERMISSION -> AlphaLucideIcons.ShieldAlert
    TakeoverTrigger.PROTECTED_SCREEN -> AlphaLucideIcons.Shield
}

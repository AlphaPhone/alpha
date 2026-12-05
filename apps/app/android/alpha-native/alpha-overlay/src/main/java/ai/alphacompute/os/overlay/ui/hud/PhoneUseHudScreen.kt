package ai.alphacompute.os.overlay.ui.hud

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CreditCard
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PauseCircle
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.VerifiedUser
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.alphacompute.os.overlay.model.ExecutionSurface
import ai.alphacompute.os.overlay.model.HudLifecycleState
import ai.alphacompute.os.overlay.model.HudSheetTab
import ai.alphacompute.os.overlay.model.PhoneUseHudState
import ai.alphacompute.os.overlay.model.PhoneUseStep
import ai.alphacompute.os.overlay.model.StepReadbackStatus
import ai.alphacompute.os.overlay.model.TakeoverTrigger
import ai.alphacompute.os.overlay.ui.assist.tierIcon
import ai.alphacompute.os.overlay.ui.theme.LocalAlphaOverlayStatusColors

/**
 * Pure native Android 16 Phone Use Live HUD, Human Takeover Overlay, and Notification Digest Sheet.
 *
 * Components:
 * 1. Top-aligned elevated floating status pill with pulsing status dot, surface indicator
 *    ("Phone Use · VirtualDisplay" / "Phone Use · Foreground"), and instant red "Stop" pill button.
 * 2. Expandable compact Material 3 sheet featuring:
 *    - 4-tier control ladder badge & dual-mode VirtualDisplay/Foreground switcher
 *    - Verified step list with observed post-action readback checkmarks (invariant #2)
 *    - Toggleable Human Takeover Card (Sign-in / Payment / Permission) with "Take Over" & "Stop"
 *    - Compact Native Notification Digest tab with fail-closed privacy-redacted 2FA badge
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhoneUseHudScreen(
    state: PhoneUseHudState,
    onInstantStop: () -> Unit,
    onRestartLease: () -> Unit,
    onToggleSheetExpanded: () -> Unit,
    onSelectTab: (HudSheetTab) -> Unit,
    onSwitchSurface: (ExecutionSurface) -> Unit,
    onOwnerTakeOver: () -> Unit,
    onReconcileAndResume: () -> Unit,
    onTriggerTakeover: (TakeoverTrigger) -> Unit,
    onToggleTakeoverCard: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val statusColors = LocalAlphaOverlayStatusColors.current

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
        // 1. Top-aligned authentic Android floating status pill
        FloatingStatusPill(
            state = state,
            onToggleExpand = onToggleSheetExpanded,
            onStop = onInstantStop,
            onRestart = onRestartLease,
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

        // 2. Expandable compact step, takeover & notification digest sheet
        AnimatedVisibility(
            visible = state.sheetExpanded,
            enter = fadeIn() + expandVertically(expandFrom = Alignment.Bottom),
            exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Bottom),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .widthIn(max = 600.dp),
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                tonalElevation = 3.dp,
                shadowElevation = 18.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 18.dp),
                ) {
                    // Drag handle
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp, bottom = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(width = 36.dp, height = 4.dp)
                                .clip(CircleShape)
                                .background(
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.36f),
                                ),
                        )
                    }

                    // Material 3 segmented tab switcher: Phone Use vs Native Notification Digest
                    SingleChoiceSegmentedButtonRow(
                        modifier = Modifier.fillMaxWidth(),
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
                            .padding(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        when (state.activeTab) {
                            HudSheetTab.PHONE_USE -> {
                                PhoneUseSheetBody(
                                    state = state,
                                    onSwitchSurface = onSwitchSurface,
                                    onOwnerTakeOver = onOwnerTakeOver,
                                    onReconcileAndResume = onReconcileAndResume,
                                    onInstantStop = onInstantStop,
                                    onRestartLease = onRestartLease,
                                    onTriggerTakeover = onTriggerTakeover,
                                    onToggleTakeoverCard = onToggleTakeoverCard,
                                )
                            }
                            HudSheetTab.NOTIFICATION_DIGEST -> {
                                NotificationDigestSection(entries = state.digestEntries)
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
    onToggleExpand: () -> Unit,
    onStop: () -> Unit,
    onRestart: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val statusColors = LocalAlphaOverlayStatusColors.current
    val pulseTransition = rememberInfiniteTransition(label = "hud_status_dot")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.4f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "hud_dot_alpha",
    )

    val dotColor: Color = when (state.lifecycle) {
        HudLifecycleState.RUNNING -> statusColors.liveDot
        HudLifecycleState.PAUSED_FOR_TAKEOVER -> statusColors.caution
        HudLifecycleState.IDLE, HudLifecycleState.STOPPED -> MaterialTheme.colorScheme.outline
    }
    val dotAlpha = if (state.lifecycle == HudLifecycleState.RUNNING ||
        state.lifecycle == HudLifecycleState.PAUSED_FOR_TAKEOVER
    ) {
        pulseAlpha
    } else {
        0.6f
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 6.dp,
        shadowElevation = 10.dp,
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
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
                Text(
                    text = state.statusPillTitle,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${state.targetAppName} · ${state.usedOps}/${state.maxOps} steps · ${state.activeTier.displayName}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            IconButton(
                onClick = onToggleExpand,
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    imageVector = if (state.sheetExpanded) {
                        Icons.Rounded.ExpandLess
                    } else {
                        Icons.Rounded.ExpandMore
                    },
                    contentDescription = if (state.sheetExpanded) "Collapse HUD sheet" else "Expand HUD sheet",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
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
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Stop,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onError,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = "Stop",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onError,
                        )
                    }
                }
            } else {
                Surface(
                    onClick = onRestart,
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = "Resume",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PhoneUseSheetBody(
    state: PhoneUseHudState,
    onSwitchSurface: (ExecutionSurface) -> Unit,
    onOwnerTakeOver: () -> Unit,
    onReconcileAndResume: () -> Unit,
    onInstantStop: () -> Unit,
    onRestartLease: () -> Unit,
    onTriggerTakeover: (TakeoverTrigger) -> Unit,
    onToggleTakeoverCard: () -> Unit,
) {
    // Active 4-tier ladder badge + dual-mode execution surface bar
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
        ),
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
                color = MaterialTheme.colorScheme.primaryContainer,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = tierIcon(state.activeTier),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = state.activeTier.displayName,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1,
                    )
                }
            }

            val nextSurface = if (state.surface == ExecutionSurface.VIRTUAL_DISPLAY) {
                ExecutionSurface.FOREGROUND
            } else {
                ExecutionSurface.VIRTUAL_DISPLAY
            }
            val canToggleSurface = state.lifecycle == HudLifecycleState.RUNNING

            Surface(
                onClick = { if (canToggleSurface) onSwitchSurface(nextSurface) },
                enabled = canToggleSurface,
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SwapHoriz,
                        contentDescription = null,
                        tint = if (canToggleSurface) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = if (state.surface == ExecutionSurface.VIRTUAL_DISPLAY) {
                            "VirtualDisplay #${state.displayId}"
                        } else {
                            "Foreground"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                    )
                }
            }
        }
    }

    // Verified execution steps with observed readback checkmarks (invariant #2)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
        ),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            state.steps.forEachIndexed { index, step ->
                PhoneUseStepRow(step = step)
                if (index < state.steps.lastIndex) {
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 14.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                    )
                }
            }
        }
    }

    // Toggleable Human Takeover Card (Sign-in / Payment / Permission)
    if (state.lifecycle == HudLifecycleState.PAUSED_FOR_TAKEOVER && state.takeoverCardExpanded) {
        HumanTakeoverCard(
            trigger = state.takeoverTrigger,
            targetAppName = state.targetAppName,
            ownerInControl = state.ownerInControl,
            onSelectTrigger = onTriggerTakeover,
            onTakeOver = onOwnerTakeOver,
            onReconcileAndResume = onReconcileAndResume,
            onStop = onInstantStop,
        )
    } else if (state.lifecycle == HudLifecycleState.RUNNING) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Readback snap #${state.latestSnapId} · Lease active",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(
                onClick = onToggleTakeoverCard,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    text = "Preview takeover",
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    } else if (state.lifecycle == HudLifecycleState.STOPPED) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Session halted",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Lease revoked and VirtualDisplay released.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                FilledTonalButton(onClick = onRestartLease) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Restart")
                }
            }
        }
    }
}

@Composable
private fun PhoneUseStepRow(
    step: PhoneUseStep,
    modifier: Modifier = Modifier,
) {
    val statusColors = LocalAlphaOverlayStatusColors.current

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
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = tierIcon(step.tier),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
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
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = step.tier.displayName,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        when {
            step.isReadbackVerified -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "Observed readback verified",
                        tint = statusColors.verified,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Snap #${step.readbackSnapId}",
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
                        imageVector = Icons.Rounded.PauseCircle,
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
                        imageVector = Icons.Rounded.ErrorOutline,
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
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HumanTakeoverCard(
    trigger: TakeoverTrigger,
    targetAppName: String,
    ownerInControl: Boolean,
    onSelectTrigger: (TakeoverTrigger) -> Unit,
    onTakeOver: () -> Unit,
    onReconcileAndResume: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val statusColors = LocalAlphaOverlayStatusColors.current
    val resolvedTrigger = if (trigger == TakeoverTrigger.NONE) TakeoverTrigger.SIGN_IN else trigger
    val scenarioOptions = listOf(
        TakeoverTrigger.SIGN_IN,
        TakeoverTrigger.PAYMENT,
        TakeoverTrigger.PERMISSION,
    )

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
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
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "$targetAppName surfaced from VirtualDisplay",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Surface(
                    shape = CircleShape,
                    color = statusColors.cautionContainer,
                ) {
                    Text(
                        text = "Takeover",
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColors.onCautionContainer,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                }
            }

            Text(
                text = if (ownerInControl) {
                    "Automation stays paused until you confirm a fresh screen readback."
                } else {
                    resolvedTrigger.defaultGuidance
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (!ownerInControl) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    scenarioOptions.forEachIndexed { index, option ->
                        SegmentedButton(
                            selected = resolvedTrigger == option,
                            onClick = { onSelectTrigger(option) },
                            shape = SegmentedButtonDefaults.itemShape(
                                index = index,
                                count = scenarioOptions.size,
                            ),
                            label = {
                                Text(
                                    text = option.badgeLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                )
                            },
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (ownerInControl) {
                    Button(
                        onClick = onReconcileAndResume,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.VerifiedUser,
                            contentDescription = null,
                            modifier = Modifier.size(17.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Resume")
                    }
                } else {
                    Button(
                        onClick = onTakeOver,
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
                        imageVector = Icons.Rounded.Stop,
                        contentDescription = null,
                        modifier = Modifier.size(17.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Stop")
                }
            }
        }
    }
}

private fun takeoverIcon(trigger: TakeoverTrigger): ImageVector = when (trigger) {
    TakeoverTrigger.SIGN_IN -> Icons.Rounded.Lock
    TakeoverTrigger.PAYMENT -> Icons.Rounded.CreditCard
    TakeoverTrigger.PERMISSION -> Icons.Rounded.Security
    TakeoverTrigger.PROTECTED_SCREEN, TakeoverTrigger.NONE -> Icons.Rounded.Shield
}

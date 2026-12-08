package ai.alphacompute.os.overlay.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ai.alphacompute.os.overlay.model.OverlayDockMode
import ai.alphacompute.os.overlay.model.OverlayVoiceUiPhase
import ai.alphacompute.os.overlay.ui.theme.LocalAlphaOverlayDockTokens
import kotlin.math.PI
import kotlin.math.sin

object AlphaWaveformGeometry {
    val MOTIF_WEIGHTS: FloatArray = floatArrayOf(8f / 18f, 13f / 18f, 1.0f, 13f / 18f, 8f / 18f)

    fun cycleDurationMs(phase: OverlayVoiceUiPhase): Int = when (phase) {
        OverlayVoiceUiPhase.IDLE, OverlayVoiceUiPhase.PAUSED -> 0
        OverlayVoiceUiPhase.LISTENING -> 920
        OverlayVoiceUiPhase.TRANSCRIBING -> 720
        OverlayVoiceUiPhase.THINKING -> 1_600
        OverlayVoiceUiPhase.SPEAKING -> 640
    }

    fun computeBarScale(
        phase: OverlayVoiceUiPhase,
        barIndex: Int,
        progress: Float,
        voiceLevel: Float,
        reducedMotion: Boolean,
    ): Float {
        val cycleMs = cycleDurationMs(phase)
        if (cycleMs <= 0 || reducedMotion) {
            return when (phase) {
                OverlayVoiceUiPhase.PAUSED, OverlayVoiceUiPhase.IDLE -> 0.24f
                OverlayVoiceUiPhase.THINKING -> 0.34f
                else -> 0.45f
            }
        }
        val (minScale, maxScale, staggerMs) = when (phase) {
            OverlayVoiceUiPhase.LISTENING -> Triple(0.32f, 1.00f, 70)
            OverlayVoiceUiPhase.TRANSCRIBING -> Triple(0.38f, 0.70f, 32)
            OverlayVoiceUiPhase.THINKING -> Triple(0.24f, 0.52f, 32)
            OverlayVoiceUiPhase.SPEAKING -> Triple(0.42f, 1.00f, 38)
            else -> Triple(0.24f, 0.24f, 0)
        }
        val motifIdx = Math.floorMod(barIndex, MOTIF_WEIGHTS.size)
        val stagger = ((motifIdx * staggerMs) % cycleMs).toFloat() / cycleMs.toFloat()
        val shifted = (progress + stagger) % 1f
        val rad = shifted * 2.0 * PI
        val primary = ((sin(rad) + 1.0) * 0.5).toFloat()
        val secondary = ((sin(rad * 2.0 + barIndex * 0.6) + 1.0) * 0.5).toFloat()
        val blend = if (phase == OverlayVoiceUiPhase.LISTENING || phase == OverlayVoiceUiPhase.SPEAKING) {
            0.68f * primary + 0.32f * secondary
        } else {
            primary
        }
        val clampedLevel = voiceLevel.coerceIn(0f, 1f)
        val boost = if (phase == OverlayVoiceUiPhase.LISTENING) 0.45f + 0.55f * clampedLevel else 1f
        return minScale + (maxScale - minScale) * blend * boost
    }
}

/**
 * Pure-native OG Alpha 5-bar motif waveform matching apps/app/src/voice/VoiceWaveform.tsx.
 * Animates at 120Hz with live RMS modulation and freezes cleanly under ANIMATOR_DURATION_SCALE == 0.
 */
@Composable
fun AlphaVoiceWaveform(
    phase: OverlayVoiceUiPhase,
    voiceLevel: Float = 0.5f,
    barCount: Int = 15,
    reducedMotion: Boolean = rememberReducedMotion(),
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAlphaOverlayDockTokens.current
    val cycleMs = AlphaWaveformGeometry.cycleDurationMs(phase)
    val progress = if (cycleMs <= 0 || reducedMotion) {
        0f
    } else {
        val transition = rememberInfiniteTransition(label = "alpha_og_waveform_${phase.name}")
        val anim by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = cycleMs, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "waveform_progress",
        )
        anim
    }

    val barColor = when (phase) {
        OverlayVoiceUiPhase.LISTENING -> tokens.alphaBlue
        OverlayVoiceUiPhase.PAUSED -> tokens.voicePaused.copy(alpha = 0.48f)
        OverlayVoiceUiPhase.TRANSCRIBING, OverlayVoiceUiPhase.THINKING -> tokens.voiceProcessing
        OverlayVoiceUiPhase.SPEAKING -> tokens.voiceSpeaking
        OverlayVoiceUiPhase.IDLE -> tokens.muted.copy(alpha = 0.55f)
    }

    Canvas(modifier = modifier.height(28.dp)) {
        val count = barCount.coerceIn(5, 35)
        val barWidth = 2.2.dp.toPx()
        val gap = 3.dp.toPx()
        val maxFit = ((size.width + gap) / (barWidth + gap)).toInt().coerceAtLeast(5)
        val rendered = minOf(count, maxFit)
        val totalWidth = rendered * barWidth + (rendered - 1) * gap
        val startX = (size.width - totalWidth) / 2f
        val maxBarHeight = size.height * 0.90f
        val corner = CornerRadius(barWidth / 2f, barWidth / 2f)

        for (i in 0 until rendered) {
            val weight = AlphaWaveformGeometry.MOTIF_WEIGHTS[i % AlphaWaveformGeometry.MOTIF_WEIGHTS.size]
            val scale = AlphaWaveformGeometry.computeBarScale(phase, i, progress, voiceLevel, reducedMotion)
            val barHeight = (maxBarHeight * weight * scale).coerceAtLeast(barWidth * 1.4f)
            val x = startX + i * (barWidth + gap)
            val y = (size.height - barHeight) / 2f
            drawRoundRect(
                color = barColor,
                topLeft = Offset(x, y),
                size = Size(barWidth, barHeight),
                cornerRadius = corner,
            )
        }
    }
}

/**
 * OG Alpha circular starburst / voice waveform orb supporting listening ring & reduced motion.
 */
@Composable
fun VoiceWaveformOrb(
    listening: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    phase: OverlayVoiceUiPhase = if (listening) OverlayVoiceUiPhase.LISTENING else OverlayVoiceUiPhase.IDLE,
    voiceLevel: Float = 0.5f,
) {
    val tokens = LocalAlphaOverlayDockTokens.current
    val reducedMotion = rememberReducedMotion()
    val ringAlpha = if (phase == OverlayVoiceUiPhase.LISTENING && !reducedMotion) {
        val transition = rememberInfiniteTransition(label = "alpha_listening_ring")
        val pulse by transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 0.95f,
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = AlphaOverlayMotion.BREATHING_RING_MS,
                    easing = AlphaOverlayMotion.EaseEmphasized,
                ),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "ring_alpha",
        )
        pulse
    } else if (phase == OverlayVoiceUiPhase.LISTENING) {
        0.85f
    } else {
        0f
    }

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .then(
                if (ringAlpha > 0f) {
                    Modifier.border(2.dp, tokens.voiceListeningRing.copy(alpha = ringAlpha), CircleShape)
                } else {
                    Modifier
                },
            )
            .background(if (phase == OverlayVoiceUiPhase.IDLE) tokens.alphaBlue else tokens.composerSurface)
            .semantics {
                contentDescription = if (listening || phase == OverlayVoiceUiPhase.LISTENING) {
                    "Listening for voice"
                } else {
                    "Start voice input"
                }
            }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (phase == OverlayVoiceUiPhase.IDLE) {
            AlphaStarburstBadge(size = size)
        } else {
            AlphaVoiceWaveform(
                phase = phase,
                voiceLevel = voiceLevel,
                barCount = 5,
                reducedMotion = reducedMotion,
                modifier = Modifier.size(size * 0.62f),
            )
        }
    }
}

/**
 * Full OG Alpha floating dock bar composable covering Idle, Compact, Camera Bubble,
 * Listening, Paused, Transcribing/Thinking, Speaking (with tap-to-interrupt), and Acting.
 */
@Composable
fun AlphaOgDockBar(
    dockMode: OverlayDockMode,
    voicePhase: OverlayVoiceUiPhase,
    voiceLevel: Float,
    partialTranscript: String,
    actingLabel: String,
    isSpeakerMuted: Boolean,
    onOpenSheet: () -> Unit,
    onTapType: () -> Unit,
    onStartVoice: () -> Unit,
    onPauseVoice: () -> Unit,
    onResumeVoice: () -> Unit,
    onStopVoice: () -> Unit,
    onInterruptSpeaking: () -> Unit,
    onToggleMute: () -> Unit,
    onStopActing: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAlphaOverlayDockTokens.current
    val reducedMotion = rememberReducedMotion()
    val isVoiceActive = voicePhase != OverlayVoiceUiPhase.IDLE
    val isActing = dockMode == OverlayDockMode.ACTING_STRIP
    val isCameraBubble = dockMode == OverlayDockMode.CAMERA_BUBBLE && !isVoiceActive && !isActing
    val isCompact = dockMode == OverlayDockMode.COMPACT_PILL && !isVoiceActive && !isActing
    val cornerRadius = if (isCameraBubble || isCompact) tokens.dockCompactRadius else tokens.dockRadius
    val dockShape = RoundedCornerShape(cornerRadius)

    val ringAlpha = if (voicePhase == OverlayVoiceUiPhase.LISTENING && !reducedMotion) {
        val transition = rememberInfiniteTransition(label = "og_dock_ring")
        val pulse by transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 0.95f,
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = AlphaOverlayMotion.BREATHING_RING_MS,
                    easing = AlphaOverlayMotion.EaseEmphasized,
                ),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "og_dock_ring_alpha",
        )
        pulse
    } else if (voicePhase == OverlayVoiceUiPhase.LISTENING) {
        0.9f
    } else {
        0f
    }

    val swipeModifier = Modifier.pointerInput(onOpenSheet) {
        var accumulatedY = 0f
        detectVerticalDragGestures(
            onDragStart = { accumulatedY = 0f },
            onDragEnd = {
                if (accumulatedY <= -36.dp.toPx()) {
                    onOpenSheet()
                }
                accumulatedY = 0f
            },
            onVerticalDrag = { _, dragAmount ->
                accumulatedY += dragAmount
            },
        )
    }

    val morphModifier = if (reducedMotion) {
        Modifier
    } else {
        Modifier.animateContentSize(
            animationSpec = spring(dampingRatio = 0.84f, stiffness = 420f),
        )
    }

    Surface(
        modifier = modifier
            .then(swipeModifier)
            .then(
                if (ringAlpha > 0f) {
                    Modifier.border(2.dp, tokens.voiceListeningRing.copy(alpha = ringAlpha), dockShape)
                } else {
                    Modifier
                },
            )
            .then(morphModifier),
        shape = dockShape,
        color = tokens.dockSurface,
        border = BorderStroke(1.dp, tokens.border),
        shadowElevation = 10.dp,
    ) {
        when {
            isCameraBubble -> {
                Box(
                    modifier = Modifier
                        .padding(3.dp)
                        .clickable(role = Role.Button, onClick = onOpenSheet),
                    contentAlignment = Alignment.Center,
                ) {
                    AlphaStarburstBadge(size = 44.dp)
                }
            }
            isCompact -> {
                Row(
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    AlphaStarburstBadge(
                        size = 42.dp,
                        modifier = Modifier.clickable(role = Role.Button, onClick = onOpenSheet),
                    )
                    IconButton(onClick = onTapType, modifier = Modifier.size(42.dp)) {
                        Icon(
                            imageVector = AlphaLucideIcons.Keyboard,
                            contentDescription = "Type to Alpha",
                            tint = tokens.ink,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    IconButton(onClick = onStartVoice, modifier = Modifier.size(42.dp)) {
                        Icon(
                            imageVector = AlphaLucideIcons.Mic,
                            contentDescription = "Talk to Alpha",
                            tint = tokens.ink,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
            isActing -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 58.dp)
                        .padding(start = 10.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    AlphaStarburstBadge(size = 40.dp)
                    AlphaShimmerText(
                        text = actingLabel.ifBlank { "Acting..." },
                        baseColor = tokens.ink,
                        highlightColor = tokens.accent,
                        style = MaterialTheme.typography.bodyMedium,
                        reducedMotion = reducedMotion,
                        modifier = Modifier.weight(1f),
                    )
                    Surface(
                        onClick = onStopActing,
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.errorContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                imageVector = AlphaLucideIcons.SquareFilled,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(12.dp),
                            )
                            Text(
                                text = "Stop",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
            isVoiceActive -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 58.dp)
                        .padding(start = 10.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AlphaStarburstBadge(
                        size = 40.dp,
                        modifier = Modifier.clickable(role = Role.Button, onClick = onOpenSheet),
                    )
                    AlphaVoiceWaveform(
                        phase = voicePhase,
                        voiceLevel = voiceLevel,
                        barCount = 15,
                        reducedMotion = reducedMotion,
                        modifier = Modifier
                            .width(74.dp)
                            .clickable(
                                enabled = voicePhase == OverlayVoiceUiPhase.SPEAKING,
                                role = Role.Button,
                                onClick = onInterruptSpeaking,
                            ),
                    )
                    Box(modifier = Modifier.weight(1f)) {
                        when (voicePhase) {
                            OverlayVoiceUiPhase.TRANSCRIBING, OverlayVoiceUiPhase.THINKING -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    AlphaShimmerText(
                                        text = if (voicePhase == OverlayVoiceUiPhase.TRANSCRIBING) {
                                            "Transcribing"
                                        } else {
                                            "Thinking"
                                        },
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
                                    text = "Tap to interrupt",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = tokens.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.clickable(onClick = onInterruptSpeaking),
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

                    when (voicePhase) {
                        OverlayVoiceUiPhase.LISTENING -> {
                            IconButton(onClick = onPauseVoice, modifier = Modifier.size(40.dp)) {
                                Icon(
                                    imageVector = AlphaLucideIcons.Pause,
                                    contentDescription = "Pause listening",
                                    tint = tokens.ink,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        OverlayVoiceUiPhase.PAUSED -> {
                            IconButton(onClick = onResumeVoice, modifier = Modifier.size(40.dp)) {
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
                        onClick = onStopVoice,
                        shape = CircleShape,
                        color = if (voicePhase == OverlayVoiceUiPhase.PAUSED) tokens.composerSurface else tokens.alphaBlue,
                        border = if (voicePhase == OverlayVoiceUiPhase.PAUSED) BorderStroke(1.dp, tokens.border) else null,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (voicePhase == OverlayVoiceUiPhase.PAUSED) {
                                    AlphaLucideIcons.Close
                                } else {
                                    AlphaLucideIcons.SquareFilled
                                },
                                contentDescription = if (voicePhase == OverlayVoiceUiPhase.PAUSED) "Dismiss voice" else "Stop voice",
                                tint = if (voicePhase == OverlayVoiceUiPhase.PAUSED) tokens.ink else tokens.onAlphaBlue,
                                modifier = Modifier.size(15.dp),
                            )
                        }
                    }
                }
            }
            else -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 58.dp)
                        .clickable(role = Role.Button, onClick = onTapType)
                        .padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    AlphaStarburstBadge(
                        size = 42.dp,
                        modifier = Modifier.clickable(role = Role.Button, onClick = onOpenSheet),
                    )
                    Text(
                        text = "Ask Alpha",
                        style = MaterialTheme.typography.bodyLarge,
                        color = tokens.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(2.dp))
                    Surface(
                        onClick = onStartVoice,
                        shape = CircleShape,
                        color = tokens.composerSurface,
                        border = BorderStroke(1.dp, tokens.border),
                        modifier = Modifier.size(42.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = AlphaLucideIcons.Mic,
                                contentDescription = "Talk to Alpha",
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

package ai.alphacompute.os.overlay.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

/**
 * Minimal Material 3 Expressive voice waveform orb for the Ask Alpha system sheet.
 * Gently breathes when idle and animates fluidly across five symmetric bars while listening.
 */
@Composable
fun VoiceWaveformOrb(
    listening: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
) {
    val transition = rememberInfiniteTransition(label = "alpha_voice_waveform")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (listening) 950 else 2400,
                easing = FastOutSlowInEasing,
            ),
            repeatMode = RepeatMode.Restart,
        ),
        label = "waveform_phase",
    )

    val containerColor = if (listening) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val barPrimary = MaterialTheme.colorScheme.primary
    val barSecondary = MaterialTheme.colorScheme.tertiary

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(containerColor)
            .semantics {
                contentDescription = if (listening) "Listening for voice" else "Start voice input"
            }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(size * 0.56f)) {
            val barCount = 5
            val gap = this.size.width * 0.10f
            val barWidth = (this.size.width - gap * (barCount - 1)) / barCount
            val maxHeight = this.size.height * if (listening) 0.92f else 0.56f
            val minHeight = this.size.height * 0.22f
            val weights = floatArrayOf(0.55f, 0.85f, 1.0f, 0.85f, 0.55f)

            for (i in 0 until barCount) {
                val offset = i * 0.95f
                val wave = ((sin(phase + offset) + 1f) * 0.5f)
                val targetHeight = minHeight + (maxHeight - minHeight) * weights[i] *
                    (if (listening) (0.35f + 0.65f * wave) else (0.45f + 0.35f * wave))
                val x = i * (barWidth + gap)
                val y = (this.size.height - targetHeight) / 2f
                val tint = if (i == 2) barPrimary else if (i == 1 || i == 3) barPrimary.copy(alpha = 0.86f) else barSecondary.copy(alpha = 0.78f)
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(x, y),
                    size = Size(barWidth, targetHeight),
                    cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
                )
            }
        }
    }
}

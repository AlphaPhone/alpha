package ai.alphacompute.os.overlay.ui.components

import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

/** Canonical OG Alpha motion tokens matching packages/design-system/tokens.json. */
object AlphaOverlayMotion {
    const val DURATION_FAST_MS: Int = 120
    const val DURATION_BASE_MS: Int = 250
    const val DURATION_RISE_MS: Int = 460
    const val SWEEP_DURATION_MS: Int = 1_000
    const val BLINK_DURATION_MS: Int = 1_200
    const val BREATHING_RING_MS: Int = 1_400

    val EaseStandard: CubicBezierEasing = CubicBezierEasing(0.19f, 1f, 0.22f, 1f)
    val EaseEmphasized: CubicBezierEasing = CubicBezierEasing(0.83f, 0f, 0.17f, 1f)

    fun isReducedMotionScale(scale: Float): Boolean = !scale.isFinite() || scale <= 0f

    fun resolveDurationMs(normalMs: Int, reducedMotion: Boolean): Int =
        if (reducedMotion) 0 else normalMs.coerceAtLeast(0)

    fun computeBlinkAlpha(dotIndex: Int, progress: Float, reducedMotion: Boolean): Float {
        if (reducedMotion) return 0.65f
        val stagger = (dotIndex * 200f) / BLINK_DURATION_MS.toFloat()
        val shifted = (progress + stagger) % 1f
        val pulse = ((sin(shifted * 2.0 * PI - PI / 2.0) + 1.0) * 0.5).toFloat()
        return 0.2f + 0.8f * pulse
    }
}

@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        val scale = runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            )
        }.getOrDefault(1f)
        AlphaOverlayMotion.isReducedMotionScale(scale)
    }
}

/** OG animate-sweep horizontal shimmer highlight across Thinking / Processing labels. */
@Composable
fun AlphaShimmerText(
    text: String,
    baseColor: Color,
    highlightColor: Color,
    style: TextStyle,
    reducedMotion: Boolean = rememberReducedMotion(),
    modifier: Modifier = Modifier,
) {
    if (reducedMotion) {
        Text(
            text = text,
            style = style,
            color = baseColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier,
        )
        return
    }
    val transition = rememberInfiniteTransition(label = "alpha_sweep_text")
    val progress by transition.animateFloat(
        initialValue = -0.4f,
        targetValue = 1.4f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = AlphaOverlayMotion.SWEEP_DURATION_MS,
                easing = LinearEasing,
            ),
            repeatMode = RepeatMode.Restart,
        ),
        label = "sweep_progress",
    )
    val startX = (progress - 0.35f) * 320f
    val endX = (progress + 0.35f) * 320f
    val brush = Brush.linearGradient(
        colors = listOf(baseColor, highlightColor, baseColor),
        start = Offset(startX, 0f),
        end = Offset(endX, 0f),
    )
    Text(
        text = text,
        style = style.copy(brush = brush),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/** OG animate-blink 3 staggered dots (1200ms cycle, 0ms / 200ms / 400ms stagger). */
@Composable
fun AlphaThinkingDots(
    color: Color,
    reducedMotion: Boolean = rememberReducedMotion(),
    modifier: Modifier = Modifier,
) {
    val progress = if (reducedMotion) {
        0f
    } else {
        val transition = rememberInfiniteTransition(label = "alpha_blink_dots")
        val anim by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = AlphaOverlayMotion.BLINK_DURATION_MS,
                    easing = LinearEasing,
                ),
                repeatMode = RepeatMode.Restart,
            ),
            label = "blink_progress",
        )
        anim
    }
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (i in 0 until 3) {
            val dotAlpha = AlphaOverlayMotion.computeBlinkAlpha(i, progress, reducedMotion)
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .alpha(dotAlpha)
                    .clip(CircleShape)
                    .background(color),
            )
        }
    }
}

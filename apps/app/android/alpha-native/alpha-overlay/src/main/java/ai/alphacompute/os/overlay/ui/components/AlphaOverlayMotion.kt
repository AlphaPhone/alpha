package ai.alphacompute.os.overlay.ui.components

import android.content.ContentResolver
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Canonical OG Alpha motion tokens matching packages/design-system/tokens.json. */
object AlphaOverlayMotion {
    const val DURATION_FAST_MS: Int = 120
    const val DURATION_BASE_MS: Int = 250
    const val DURATION_SHEET_SETTLE_MS: Int = 420
    const val DURATION_RISE_MS: Int = 460
    const val SWEEP_DURATION_MS: Int = 1_800
    const val BLINK_DURATION_MS: Int = 1_200
    const val BREATHING_RING_MS: Int = 1_400

    val EaseStandard: CubicBezierEasing = CubicBezierEasing(0.19f, 1f, 0.22f, 1f)
    val EaseSheetSettle: CubicBezierEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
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

    /**
     * OG web AssistantTurnNote shimmer geometry: 4x-width period with a 0.6x highlight band
     * so the label rests calmly dimmed for most of each cycle instead of strobing back-to-back.
     */
    fun computeShimmerSweepSpan(measuredWidthPx: Float, progress: Float): Pair<Float, Float> {
        val width = max(measuredWidthPx, 120f)
        val bandHalf = width * 0.30f
        val period = width * 4.0f
        val center = -bandHalf - width * 0.8f + progress * period
        return (center - bandHalf) to (center + bandHalf)
    }

    /** Softens the resting veil (~46% dim toward baseColor, matching OG popover/46 over foreground). */
    fun computeShimmerBaseColor(baseColor: Color, highlightColor: Color): Color =
        lerp(highlightColor, baseColor, 0.46f)
}

enum class ChatSheetDetent {
    HALF,
    FULL,
}

data class ChatSheetBounds(
    val fullDp: Float,
    val halfDp: Float,
)

// spec/app/assistant/dock.md, "While the keyboard covers the composer, a sheet rests at least 300 points tall, and never taller than the full screen"
internal data class ChatSheetPosition(val expanded: Boolean = false, val share: Float? = null) {
    fun height(bounds: ChatSheetBounds, keyboard: Boolean): Float {
        if (expanded) return bounds.fullDp
        val resting = ChatSheetDragPhysics.restingHeight(share, bounds)
        return if (keyboard) resting.coerceAtLeast(300f).coerceAtMost(bounds.fullDp) else resting
    }
}

data class ChatDragSample(
    val yDp: Float,
    val timeMs: Long,
)

sealed interface ChatSheetRelease {
    data object ExpandFull : ChatSheetRelease
    data class SettleSheet(val heightDp: Float, val keptShare: Float?) : ChatSheetRelease
    data object Dismiss : ChatSheetRelease
}

/**
 * Pure-Kotlin 1:1 port of OG `chat-overlay-motion.ts` drag physics:
 * continuous finger-tracked sheet height, 100ms release velocity window with 80ms hold gate,
 * 1dp/ms flick threshold, 120dp snap zone, collapseShare opacity fade, and 30dp -> 0dp radius morph.
 */
object ChatSheetDragPhysics {
    const val TAP_SLOP_DP: Float = 8f
    const val SHEET_MIN_HEIGHT_DP: Float = 200f
    const val SHEET_TOP_MARGIN_DP: Float = 72f
    const val CHAT_SNAP_ZONE_DP: Float = 120f
    const val CHAT_FLICK_VELOCITY_DP_PER_MS: Float = 1.0f
    const val FLICK_WINDOW_MS: Long = 100L
    const val FLICK_HOLD_MS: Long = 80L
    const val FLOOR_HEIGHT_DP: Float = 90f
    const val KEPT_SAMPLES: Int = 32
    const val BASE_TOP_RADIUS_DP: Float = 30f

    fun clamp01(value: Float): Float = min(1f, max(0f, value))

    fun sheetBounds(viewportHeightDp: Float): ChatSheetBounds {
        val safeViewport = max(1f, viewportHeightDp)
        val upperHalf = max(SHEET_MIN_HEIGHT_DP, safeViewport - SHEET_TOP_MARGIN_DP)
        val sixtyPercent = max(SHEET_MIN_HEIGHT_DP, (safeViewport * 0.6f).roundToInt().toFloat())
        val half = min(safeViewport, min(upperHalf, sixtyPercent))
        return ChatSheetBounds(fullDp = safeViewport, halfDp = half)
    }

    fun clampSheetHeight(heightDp: Float, bounds: ChatSheetBounds): Float =
        min(bounds.fullDp, max(heightDp, min(SHEET_MIN_HEIGHT_DP, bounds.halfDp)))

    fun restingHeight(keptShare: Float?, bounds: ChatSheetBounds): Float {
        if (keptShare == null || !keptShare.isFinite() || keptShare <= 0f) {
            return bounds.halfDp
        }
        return clampSheetHeight((keptShare * bounds.fullDp).roundToInt().toFloat(), bounds)
    }

    fun releaseVelocityDpPerMs(samples: List<ChatDragSample>, releaseTimeMs: Long): Float {
        val last = samples.lastOrNull() ?: return 0f
        if (releaseTimeMs - last.timeMs > FLICK_HOLD_MS) return 0f
        val end = last.timeMs
        val first = samples.firstOrNull { end - it.timeMs <= FLICK_WINDOW_MS } ?: return 0f
        val runMs = end - first.timeMs
        if (runMs <= 0L) return 0f
        return (first.yDp - last.yDp) / runMs.toFloat()
    }

    fun collapseShare(
        heightDp: Float,
        floorDp: Float = FLOOR_HEIGHT_DP,
        fullDp: Float,
    ): Float {
        val zone = min(CHAT_SNAP_ZONE_DP, max(1f, (fullDp - floorDp) / 3f))
        return clamp01((floorDp + zone - heightDp) / max(1f, zone))
    }

    fun sheetTopRadiusDp(
        heightDp: Float,
        fullDp: Float,
        baseRadiusDp: Float = BASE_TOP_RADIUS_DP,
    ): Float {
        val remaining = fullDp - heightDp
        if (remaining <= 0.5f) return 0f
        val morphSpan = 36f
        if (remaining >= morphSpan) return baseRadiusDp
        return baseRadiusDp * clamp01(remaining / morphSpan)
    }

    fun resolveRelease(
        currentHeightDp: Float,
        startHeightDp: Float,
        bounds: ChatSheetBounds,
        samples: List<ChatDragSample>,
        releaseTimeMs: Long,
        floorDp: Float = FLOOR_HEIGHT_DP,
    ): ChatSheetRelease {
        val velocity = releaseVelocityDpPerMs(samples, releaseTimeMs)
        if (velocity >= CHAT_FLICK_VELOCITY_DP_PER_MS) {
            return ChatSheetRelease.ExpandFull
        }
        if (velocity <= -CHAT_FLICK_VELOCITY_DP_PER_MS) {
            val startedFull = startHeightDp >= bounds.fullDp - 16f
            val stillInUpperHalf = currentHeightDp >= bounds.halfDp * 0.85f
            return if (startedFull && stillInUpperHalf) {
                ChatSheetRelease.SettleSheet(bounds.halfDp, keptShare = null)
            } else {
                ChatSheetRelease.Dismiss
            }
        }
        val dismissThreshold = floorDp + min(CHAT_SNAP_ZONE_DP, max(1f, (bounds.fullDp - floorDp) / 3f))
        if (currentHeightDp <= dismissThreshold) {
            return ChatSheetRelease.Dismiss
        }
        if (currentHeightDp >= bounds.fullDp - CHAT_SNAP_ZONE_DP) {
            return ChatSheetRelease.ExpandFull
        }
        val clamped = clampSheetHeight(currentHeightDp, bounds)
        val share = if (abs(clamped - bounds.halfDp) <= 12f) null else clamped / max(1f, bounds.fullDp)
        return ChatSheetRelease.SettleSheet(clamped, keptShare = share)
    }
}

private fun ContentResolver.reducedMotion() = AlphaOverlayMotion.isReducedMotionScale(
    runCatching { Settings.Global.getFloat(this, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }.getOrDefault(0f),
)

@Composable
fun rememberReducedMotion(): Boolean {
    val resolver = LocalContext.current.contentResolver
    var reduced by remember(resolver) { mutableStateOf(resolver.reducedMotion()) }
    LifecycleStartEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduced = resolver.reducedMotion()
            }
        }
        val registered = runCatching {
            resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
        }.isSuccess
        reduced = resolver.reducedMotion()
        onStopOrDispose {
            if (registered) resolver.unregisterContentObserver(observer)
        }
    }
    return reduced
}

/** OG animate-sweep horizontal shimmer highlight across Thinking / Processing labels. */
@Composable
fun AlphaShimmerText(
    text: String,
    baseColor: Color,
    highlightColor: Color,
    style: TextStyle,
    modifier: Modifier = Modifier,
    reducedMotion: Boolean = rememberReducedMotion(),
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
    var measuredWidthPx by remember { mutableFloatStateOf(0f) }
    val transition = rememberInfiniteTransition(label = "alpha_sweep_text")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = AlphaOverlayMotion.SWEEP_DURATION_MS,
                easing = LinearEasing,
            ),
            repeatMode = RepeatMode.Restart,
        ),
        label = "sweep_progress",
    )
    val (startX, endX) = AlphaOverlayMotion.computeShimmerSweepSpan(measuredWidthPx, progress)
    val dimmedBase = AlphaOverlayMotion.computeShimmerBaseColor(baseColor, highlightColor)
    val brush = Brush.linearGradient(
        colors = listOf(dimmedBase, highlightColor, dimmedBase),
        start = Offset(startX, 0f),
        end = Offset(endX, 0f),
    )
    Text(
        text = text,
        style = style.copy(brush = brush),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { layout ->
            measuredWidthPx = if (layout.lineCount > 0) {
                (layout.getLineRight(0) - layout.getLineLeft(0)).coerceAtLeast(0f)
            } else {
                layout.size.width.toFloat()
            }
        },
        modifier = modifier,
    )
}

/** OG animate-blink 3 staggered dots (1200ms cycle, 0ms / 200ms / 400ms stagger). */
@Composable
fun AlphaThinkingDots(
    color: Color,
    modifier: Modifier = Modifier,
    reducedMotion: Boolean = rememberReducedMotion(),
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

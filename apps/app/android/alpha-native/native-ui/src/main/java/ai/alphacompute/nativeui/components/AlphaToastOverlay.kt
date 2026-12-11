package ai.alphacompute.nativeui.components

import ai.alphacompute.nativeui.theme.LocalAlphaDarkTheme
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

object AlphaToastTokens {
    const val DEFAULT_AUTO_DISMISS_MS: Long = 2_800L
    const val UNDO_BUTTON_ALPHA: Float = 0.14f
    const val MAX_MESSAGE_CHARS: Int = 140

    val TopMargin: Dp = 12.dp
    val HorizontalMargin: Dp = 16.dp
    val CornerRadius: Dp = 16.dp
    val UndoCornerRadius: Dp = 12.dp
    val MinHeight: Dp = 48.dp
    val MaxWidth: Dp = 412.dp
    val ShadowElevation: Dp = 8.dp
}

@Immutable
data class AlphaToastPalette(
    val containerColor: Color,
    val contentColor: Color,
    val undoContainerColor: Color,
)

object AlphaToastColors {
    val Dark: AlphaToastPalette = AlphaToastPalette(
        containerColor = Color(0xFFFFFFFF),
        contentColor = Color(0xFF000000),
        undoContainerColor = Color(0xFF000000).copy(alpha = AlphaToastTokens.UNDO_BUTTON_ALPHA),
    )

    val Light: AlphaToastPalette = AlphaToastPalette(
        containerColor = Color(0xFF000000),
        contentColor = Color(0xFFFFFFFF),
        undoContainerColor = Color(0xFFFFFFFF).copy(alpha = AlphaToastTokens.UNDO_BUTTON_ALPHA),
    )

    fun resolve(isDark: Boolean): AlphaToastPalette = if (isDark) Dark else Light
}

object AlphaToastSanitizer {
    private val screamingCodeRegex = Regex("^[A-Z][A-Z0-9_]{2,}$")
    private val httpCodePrefixRegex = Regex("^(?:HTTP|STATUS)\\s+[45]\\d{2}\\b.*", RegexOption.IGNORE_CASE)
    private val exceptionTokenRegex = Regex(
        "(?:^|\\s)(?:java|javax|kotlin|android|androidx|okhttp3|retrofit2|org\\.json)\\.[A-Za-z0-9_.$]+",
    )
    private val exceptionNameRegex = Regex("\\b[A-Za-z0-9_]+(?:Exception|Error)\\s*:")
    private val stackFrameRegex = Regex("\\bat\\s+[A-Za-z0-9_.$]+\\([^)]*\\)")
    private val errnoCodeRegex = Regex("\\b(?:ERR_[A-Z0-9_]+|E[A-Z]{4,}|SQLITE_[A-Z0-9_]+|NOT_READY|INTERNAL_ERROR|UNKNOWN_ERROR)\\b")

    fun sanitize(raw: String?): String? {
        if (raw == null) return null
        val collapsed = raw.replace(Regex("\\s+"), " ").trim()
        if (collapsed.isEmpty()) return null
        if (screamingCodeRegex.matches(collapsed)) return null
        if (httpCodePrefixRegex.matches(collapsed)) return null
        if (exceptionTokenRegex.containsMatchIn(collapsed)) return null
        if (exceptionNameRegex.containsMatchIn(collapsed)) return null
        if (stackFrameRegex.containsMatchIn(collapsed)) return null
        if (errnoCodeRegex.containsMatchIn(collapsed)) return null
        if ((collapsed.startsWith("{") && collapsed.endsWith("}")) ||
            (collapsed.startsWith("[") && collapsed.endsWith("]"))
        ) {
            return null
        }
        return if (collapsed.length <= AlphaToastTokens.MAX_MESSAGE_CHARS) {
            collapsed
        } else {
            collapsed.take(AlphaToastTokens.MAX_MESSAGE_CHARS - 3).trimEnd { it.isHighSurrogate() || it.isWhitespace() } + "..."
        }
    }
}

@Immutable
data class AlphaToastSpec(
    val message: String,
    val undoLabel: String = "Undo",
    val onUndo: (() -> Unit)? = null,
    val key: Any = message,
    val autoDismissMs: Long = AlphaToastTokens.DEFAULT_AUTO_DISMISS_MS,
)

@Stable
class AlphaToastState {
    private var nextId by mutableLongStateOf(1L)
    var current by mutableStateOf<AlphaToastSpec?>(null)
        private set

    fun show(
        message: String,
        undoLabel: String = "Undo",
        onUndo: (() -> Unit)? = null,
        autoDismissMs: Long = AlphaToastTokens.DEFAULT_AUTO_DISMISS_MS,
    ): Boolean {
        val clean = AlphaToastSanitizer.sanitize(message) ?: return false
        val id = nextId++
        current = AlphaToastSpec(
            message = clean,
            undoLabel = AlphaToastSanitizer.sanitize(undoLabel) ?: "Undo",
            onUndo = onUndo,
            key = id,
            autoDismissMs = autoDismissMs,
        )
        return true
    }

    fun dismiss() {
        current = null
    }
}

@Composable
fun rememberAlphaToastState(): AlphaToastState = remember { AlphaToastState() }

@Composable
fun AlphaToastOverlay(
    toast: AlphaToastSpec?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AlphaToastOverlay(
        message = toast?.message,
        onDismiss = onDismiss,
        modifier = modifier,
        undoLabel = toast?.undoLabel ?: "Undo",
        onUndo = toast?.onUndo,
        autoDismissMs = toast?.autoDismissMs ?: AlphaToastTokens.DEFAULT_AUTO_DISMISS_MS,
        toastKey = toast?.key,
    )
}

@Composable
fun AlphaToastOverlay(
    message: String?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    undoLabel: String = "Undo",
    onUndo: (() -> Unit)? = null,
    autoDismissMs: Long = AlphaToastTokens.DEFAULT_AUTO_DISMISS_MS,
    toastKey: Any? = null,
) {
    val sanitized = remember(message) { AlphaToastSanitizer.sanitize(message) }
    val isDark = LocalAlphaDarkTheme.current ?: isSystemInDarkTheme()
    val palette = AlphaToastColors.resolve(isDark)

    val accessibility = LocalAccessibilityManager.current
    val duration = if (autoDismissMs > 0L) {
        accessibility?.calculateRecommendedTimeoutMillis(
            originalTimeoutMillis = autoDismissMs,
            containsText = true,
            containsControls = true,
        ) ?: autoDismissMs
    } else {
        0L
    }
    val latestDismiss by rememberUpdatedState(onDismiss)
    val latestUndo by rememberUpdatedState(onUndo)
    val latestKey by rememberUpdatedState(toastKey)
    val latestMessage by rememberUpdatedState(sanitized)
    var consumed by remember(sanitized, toastKey) { mutableStateOf(false) }
    var renderedMessage by remember { mutableStateOf<String?>(null) }
    if (sanitized != null) renderedMessage = sanitized
    val active = sanitized != null && !consumed
    fun finish(undo: Boolean) {
        if (consumed || sanitized == null || latestKey != toastKey || latestMessage != sanitized) return
        consumed = true
        val action = if (undo) latestUndo else null
        latestDismiss()
        action?.invoke()
    }
    LaunchedEffect(sanitized, toastKey, duration) {
        if (active && duration > 0L) {
            delay(duration)
            finish(false)
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(
                start = AlphaToastTokens.HorizontalMargin,
                end = AlphaToastTokens.HorizontalMargin,
                top = AlphaToastTokens.TopMargin,
            )
            .semantics { liveRegion = LiveRegionMode.Polite },
        contentAlignment = Alignment.TopCenter,
    ) {
        AnimatedVisibility(
            visible = active,
            enter = fadeIn(animationSpec = tween(durationMillis = 150)) +
                slideInVertically(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                    initialOffsetY = { fullHeight -> -(fullHeight / 2) - 16 },
                ),
            exit = fadeOut(animationSpec = tween(durationMillis = 140)) +
                slideOutVertically(
                    animationSpec = tween(durationMillis = 160),
                    targetOffsetY = { fullHeight -> -(fullHeight / 2) - 16 },
                ),
        ) {
            val activeMessage = renderedMessage ?: return@AnimatedVisibility
            val canUndo = active && onUndo != null
            val pillShape = RoundedCornerShape(AlphaToastTokens.CornerRadius)

            Row(
                modifier = Modifier
                    .wrapContentWidth()
                    .widthIn(max = AlphaToastTokens.MaxWidth)
                    .defaultMinSize(minHeight = AlphaToastTokens.MinHeight)
                    .shadow(
                        elevation = AlphaToastTokens.ShadowElevation,
                        shape = pillShape,
                        clip = false,
                    )
                    .clip(pillShape)
                    .background(palette.containerColor)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        enabled = active,
                        onClickLabel = "Dismiss",
                        onClick = { finish(false) },
                    )
                    .padding(
                        start = 18.dp,
                        end = if (canUndo) 5.dp else 18.dp,
                        top = if (canUndo) 4.dp else 10.dp,
                        bottom = if (canUndo) 4.dp else 10.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = activeMessage,
                    color = palette.contentColor,
                    fontSize = 14.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .padding(vertical = 4.dp),
                )

                if (canUndo) {
                    val undoShape = RoundedCornerShape(AlphaToastTokens.UndoCornerRadius)
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = AlphaToastTokens.MinHeight, minHeight = AlphaToastTokens.MinHeight)
                            .clip(undoShape)
                            .background(palette.undoContainerColor)
                            .clickable(role = Role.Button) { finish(true) }
                            .padding(horizontal = 14.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = AlphaToastSanitizer.sanitize(undoLabel) ?: "Undo",
                            color = palette.contentColor,
                            fontSize = 14.sp,
                            lineHeight = 18.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

package ai.alphacompute.nativeapp.common.ui

import ai.alphacompute.nativeapp.common.screen.CLEAR_SEARCH_LABEL
import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.screen.SearchPillDrawing
import ai.alphacompute.nativeui.theme.LocalAlphaDarkTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs

private data class AvatarTone(
    val containerLight: Color,
    val contentLight: Color,
    val containerDark: Color,
    val contentDark: Color,
)

/**
 * Restrained Android 16 Material You pastel avatar tones matching stock Pixel Contacts/Phone/Messages.
 */
private val StockAvatarTones = listOf(
    AvatarTone(Color(0xFFD3E3FD), Color(0xFF041E49), Color(0xFF1F3A60), Color(0xFFD3E3FD)),
    AvatarTone(Color(0xFFC4EED0), Color(0xFF072711), Color(0xFF1B452A), Color(0xFFC4EED0)),
    AvatarTone(Color(0xFFFFE0B2), Color(0xFF3E2200), Color(0xFF543514), Color(0xFFFFE0B2)),
    AvatarTone(Color(0xFFEADDFF), Color(0xFF21005D), Color(0xFF423163), Color(0xFFEADDFF)),
    AvatarTone(Color(0xFFFFD8E4), Color(0xFF370B1E), Color(0xFF5A293C), Color(0xFFFFD8E4)),
    AvatarTone(Color(0xFFC2E7FF), Color(0xFF001D35), Color(0xFF1B3E54), Color(0xFFC2E7FF)),
)

/**
 * Computes 1-2 clean uppercase initials from a display name or fallback digit.
 */
fun computeMonogramInitials(name: String): String {
    val parts = name.trim()
        .split(Regex("\\s+"))
        .map { part -> part.filter { it.isLetterOrDigit() } }
        .filter { it.isNotEmpty() }
    return when {
        parts.isEmpty() -> "#"
        parts.size == 1 -> parts[0].take(1).uppercase()
        else -> "${parts.first().first().uppercaseChar()}${parts.last().first().uppercaseChar()}"
    }
}

/**
 * Authentic Material You circular contact monogram avatar.
 */
@Composable
fun ContactMonogramAvatar(
    name: String,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    darkTheme: Boolean = LocalAlphaDarkTheme.current ?: isSystemInDarkTheme(),
) {
    val initials = computeMonogramInitials(name)
    val tone = StockAvatarTones[abs(name.hashCode()) % StockAvatarTones.size]
    val bg = if (darkTheme) tone.containerDark else tone.containerLight
    val fg = if (darkTheme) tone.contentDark else tone.contentLight
    val fontSize = when {
        size >= 56.dp -> 20.sp
        size >= 44.dp -> 15.sp
        else -> 13.sp
    }

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(bg),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = initials,
            color = fg,
            fontSize = fontSize,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

/**
 * Stock Android 16 Material 3 pill search bar (`52.dp` height, `surfaceContainerHigh`, zero clutter).
 */
@Composable
fun MaterialPillSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    onPlaced: (MountedSearchPill, Boolean) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable RowScope.() -> Unit)? = null,
) {
    val currentQuery by rememberUpdatedState(query)
    val clearQuery by rememberUpdatedState(newValue = { onQueryChange("") })
    val placement = remember { SearchPillPlacement() }
    val mount = remember { MountedSearchPill { placement.drawn(currentQuery) } }
    val reportPlacement by rememberUpdatedState(onPlaced)
    DisposableEffect(mount) { onDispose { reportPlacement(mount, false) } }
    SideEffect { reportPlacement(mount, true) }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leadingContent != null) {
                leadingContent()
            } else {
                Spacer(modifier = Modifier.width(8.dp))
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = "Search",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(modifier = Modifier.width(12.dp))
            }

            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = placeholder,
                        modifier = Modifier.onGloballyPositioned {
                            placement.placeholder = it
                            reportPlacement(mount, true)
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    onTextLayout = {
                        placement.laidOutText = it.layoutInput.text.text
                        reportPlacement(mount, true)
                    },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {}),
                    modifier = Modifier.fillMaxWidth().onGloballyPositioned {
                        placement.field = it
                        reportPlacement(mount, true)
                    },
                )
            }

            if (query.isNotEmpty()) {
                IconButton(onClick = clearQuery, modifier = Modifier.onGloballyPositioned {
                    placement.clear = it
                    reportPlacement(mount, true)
                }) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = CLEAR_SEARCH_LABEL,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            if (trailingContent != null) {
                trailingContent()
            }
        }
    }
}

private class SearchPillPlacement {
    var field: LayoutCoordinates? = null
    var clear: LayoutCoordinates? = null
    var placeholder: LayoutCoordinates? = null
    var laidOutText: String? = null

    fun drawn(query: String): SearchPillDrawing? {
        if (field?.fullyDrawn() != true || laidOutText != query) return null
        return SearchPillDrawing(
            text = query,
            clearVisible = query.isNotEmpty() && clear?.fullyDrawn() == true,
            emptyHintVisible = query.isEmpty() && clear?.isAttached != true && placeholder?.fullyDrawn() == true,
        )
    }

    private fun LayoutCoordinates.fullyDrawn(): Boolean {
        if (!isAttached) return false
        val bounds = boundsInWindow()
        return !bounds.isEmpty && bounds.width + 1 >= size.width && bounds.height + 1 >= size.height
    }
}

/**
 * Restrained Android 16 section header label used across Recents, Contacts, and Notes.
 */
@Composable
fun AlphaSectionLabel(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(horizontal = 20.dp, vertical = 8.dp),
    )
}

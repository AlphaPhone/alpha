package ai.alphacompute.nativeapp.common.ui

import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.ResidentConnection
import ai.alphacompute.nativeapp.common.ipc.TransportMode
import ai.alphacompute.nativeapp.common.ipc.awaitConnectionAttempt
import ai.alphacompute.nativeapp.common.ipc.retryWhileWaiting
import ai.alphacompute.nativeapp.common.screen.CLEAR_SEARCH_LABEL
import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.screen.ScreenDock
import ai.alphacompute.nativeapp.common.screen.SearchPillDrawing
import ai.alphacompute.nativeapp.common.screen.dockInsetPx
import ai.alphacompute.nativeui.theme.LocalAlphaDarkTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle

val AlphaBrandBlue: Color = Color(0xFF0000FF)

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
@Composable
fun Modifier.ownerTextField(label: String): Modifier {
    val window = LocalWindowInfo.current
    var focused by remember { mutableStateOf(false) }
    return focusProperties { canFocus = focused || window.isWindowFocused }
        .onFocusChanged { focused = it.isFocused }
        .semantics { contentDescription = label }
}

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
@Composable
fun rememberOwnerIme(visit: Any): WindowInsets {
    val lastBottom = remember(visit) { mutableIntStateOf(0) }
    if (!LocalWindowInfo.current.isWindowFocused) {
        return WindowInsets(bottom = lastBottom.intValue)
    }
    val ime = WindowInsets.ime
    val bottom = ime.getBottom(LocalDensity.current)
    SideEffect { lastBottom.intValue = bottom }
    return ime
}

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
@Composable
fun Modifier.ownerComposerPadding(visit: Any, clearance: Dp): Modifier {
    val ime = rememberOwnerIme(visit)
    val density = LocalDensity.current
    val keyboardVisible = ime.getBottom(density) > WindowInsets.navigationBars.getBottom(density)
    return navigationBarsPadding()
        .windowInsetsPadding(ime)
        .padding(bottom = if (keyboardVisible) 0.dp else clearance)
}

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun rememberAppBarOwnerInsets(visit: Any, dock: ScreenDock = ScreenDock.STOWED_ABOVE_BAR): WindowInsets {
    val density = LocalDensity.current
    val nav = WindowInsets.navigationBarsIgnoringVisibility.union(WindowInsets.displayCutout).getBottom(density)
    val bottom = dockInsetPx(nav, density.density, dock)
    return rememberOwnerIme(visit).union(WindowInsets(bottom = bottom))
}

// spec/app/account/session.md, "Story: Hold the account signed in"
// spec/app/platform/index.md, "Story: Talk to the resident agent"
@Composable
fun AlphaCoreWaitingScreen(connection: ResidentConnection) {
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by connection.connectionState.collectAsStateWithLifecycle()
    val bound = state.mode == TransportMode.BINDER_LIVE
    val signInRequired by connection.signInRequired.collectAsStateWithLifecycle()
    val signIn = bound && signInRequired && AlphaCrossAppIntents.isUnlocked(view.context)
    var attempt by remember(connection) { mutableIntStateOf(0) }
    var timedOut by remember(connection, attempt) { mutableStateOf(false) }
    fun current() = lifecycle.currentState == Lifecycle.State.RESUMED && view.isShown && view.hasWindowFocus() &&
        AlphaCrossAppIntents.isUnlocked(view.context) && connection.ownerSession.value == null

    LaunchedEffect(connection, lifecycle, attempt) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            timedOut = false
            connection.awaitConnectionAttempt(::current)
            timedOut = true
        }
    }
    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        ) {
            Text(
                text = when {
                    signIn -> "Sign in to Alpha"
                    bound && timedOut -> "Alpha isn’t ready"
                    timedOut -> "Can’t reach Alpha"
                    else -> "Connecting to Alpha…"
                },
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            if (bound && (signIn || timedOut)) {
                Button(onClick = {
                    if (current() && connection.connectionState.value.mode == TransportMode.BINDER_LIVE &&
                        signIn == connection.signInRequired.value &&
                        !AlphaCrossAppIntents.openAlphaSettings(view.context, account = signIn)
                    ) {
                        android.widget.Toast.makeText(view.context, "Alpha Settings unavailable", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Open Alpha Settings") }
            }
            TextButton(onClick = {
                if (current() && connection.retryWhileWaiting()) attempt++
            }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Retry") }
        }
    }
}

@Composable
fun AlphaEditorialTitle(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 19.sp,
        lineHeight = 24.sp,
        letterSpacing = (-0.2).sp,
        color = MaterialTheme.colorScheme.onBackground,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.semantics { heading() },
    )
}

@Composable
fun AlphaSearchTriggerPill(
    placeholder: String,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accessibilityLabel: String = placeholder,
) {
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(CircleShape)
            .background(containerColor)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp)
            .semantics { contentDescription = accessibilityLabel },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = placeholder,
            modifier = Modifier.clearAndSetSemantics {},
            fontSize = 15.sp,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun alphaSheetInsets(): WindowInsets {
    val density = LocalDensity.current
    val system = WindowInsets.navigationBarsIgnoringVisibility.union(WindowInsets.displayCutout)
    val dock = dockInsetPx(system.getBottom(density), density.density, ScreenDock.WIDE)
    return system.union(rememberOwnerIme(Unit)).union(WindowInsets(bottom = dock))
}

internal fun filterSegmentWidths(available: Int, required: List<Int>): IntArray {
    val widths = required.toIntArray()
    if (widths.sum() >= available) return widths
    var left = available
    var count = required.size
    for (i in required.indices.sortedByDescending { required[it] }) {
        widths[i] = maxOf(required[i], left / count)
        left -= widths[i]
        count--
    }
    return widths
}

@Composable
fun <T> AlphaSegmentedFilterRail(
    items: List<T>,
    selected: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    badgeOf: (T) -> Int = { 0 },
    itemModifier: @Composable (T) -> Modifier = { Modifier },
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 0.dp,
    ) {
        Layout(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .selectableGroup()
                .padding(3.dp),
            content = {
                items.forEach { item ->
                    val isSelected = item == selected
                    val badge = badgeOf(item)
                    Surface(
                        selected = isSelected,
                        onClick = { onSelect(item) },
                        modifier = itemModifier(item).semantics { role = Role.RadioButton },
                        shape = CircleShape,
                        color = if (isSelected) MaterialTheme.colorScheme.onBackground else Color.Transparent,
                        tonalElevation = 0.dp,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                        ) {
                            Text(
                                text = labelOf(item),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.background
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                            )
                            if (badge > 0) {
                                Text(
                                    text = badge.toString(),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.background.copy(alpha = 0.85f)
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            },
        ) { tabs, constraints ->
            val gap = 2.dp.roundToPx()
            val gaps = gap * (tabs.size - 1).coerceAtLeast(0)
            val minimum = 48.dp.roundToPx()
            val widths = filterSegmentWidths(
                (constraints.minWidth - gaps).coerceAtLeast(0),
                tabs.map { maxOf(minimum, it.maxIntrinsicWidth(Constraints.Infinity)) },
            )
            val buttons = tabs.mapIndexed { index, tab ->
                tab.measure(constraints.copy(minWidth = widths[index], maxWidth = widths[index]))
            }
            val height = maxOf(constraints.minHeight, buttons.maxOfOrNull { it.height } ?: 0)
            layout(maxOf(constraints.minWidth, widths.sum() + gaps), height) {
                var left = 0
                for (button in buttons) {
                    button.placeRelative(left, (height - button.height) / 2)
                    left += button.width + gap
                }
            }
        }
    }
}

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
    val bg = MaterialTheme.colorScheme.surfaceContainerHigh
    val fg = MaterialTheme.colorScheme.onSurface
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
            modifier = Modifier.clearAndSetSemantics {},
            color = fg,
            fontSize = fontSize,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
fun MaterialPillSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    onPlaced: (MountedSearchPill, Boolean) -> Unit = { _, _ -> },
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable RowScope.() -> Unit)? = null,
) {
    val focus = LocalFocusManager.current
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
            .heightIn(min = 48.dp),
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
                    contentDescription = null,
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
                        modifier = Modifier.clearAndSetSemantics {}.onGloballyPositioned {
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
                    keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                    decorationBox = { field ->
                        Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) { field() }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = placeholder }
                        .onGloballyPositioned {
                            placement.field = it
                            reportPlacement(mount, true)
                        },
                )
            }

            if (query.isNotEmpty()) {
                IconButton(
                    onClick = clearQuery,
                    modifier = Modifier.onGloballyPositioned {
                        placement.clear = it
                        reportPlacement(mount, true)
                    }.wrapContentHeight(),
                ) {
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
        modifier = modifier.semantics { heading() }.padding(horizontal = 20.dp, vertical = 8.dp),
    )
}

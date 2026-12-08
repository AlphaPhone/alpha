package ai.alphacompute.nativeapp.browser

import android.widget.FrameLayout
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FindInPage
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(
    uiState: BrowserUiState,
    webViewPool: BrowserWebViewPool,
    onOmniboxChange: (String) -> Unit,
    onOmniboxFocusChange: (Boolean) -> Unit,
    onSubmitOmnibox: () -> Unit,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onReloadOrStop: () -> Unit,
    onToggleBookmark: () -> Unit,
    onAskAlphaPage: () -> Unit,
    onSharePage: () -> Unit,
    onOpenSheet: (BrowserSheet) -> Unit,
    onDismissSheet: () -> Unit,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onNewTab: (Boolean) -> Unit,
    onCloseAllPrivate: () -> Unit,
    onTabSwitcherFilterChange: (Boolean) -> Unit,
    onOpenUrl: (String) -> Unit,
    onDeleteBookmark: (String) -> Unit,
    onDeleteHistory: (String) -> Unit,
    onClearAllData: () -> Unit,
    onLibrarySearchChange: (String) -> Unit,
    onToggleDesktopMode: () -> Unit,
    onSetSearchEngine: (BrowserSearchEngine) -> Unit,
    onOpenFindInPage: () -> Unit,
    onUpdateFindQuery: (String) -> Unit,
    onFindNext: (Boolean) -> Unit,
    onCloseFindInPage: () -> Unit,
    onDismissBanner: () -> Unit,
    onDismissAskAlphaFallback: () -> Unit,
    onCoverChanged: (Any, Boolean) -> Unit,
) {
    val activeTab = uiState.activeTab
    val colors = MaterialTheme.colorScheme

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        if (activeTab?.isLoading == true && activeTab.progress in 1..99) {
            LinearProgressIndicator(
                progress = { activeTab.progress / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
                color = colors.primary,
                trackColor = colors.surfaceContainerLow,
            )
        } else {
            Spacer(modifier = Modifier.height(2.dp))
        }

        if (uiState.findState.active) {
            FindInPageBar(
                findState = uiState.findState,
                onQueryChange = onUpdateFindQuery,
                onPrev = { onFindNext(false) },
                onNext = { onFindNext(true) },
                onClose = onCloseFindInPage,
            )
        }

        if (uiState.statusBanner != null) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                shape = RoundedCornerShape(12.dp),
                color = colors.surfaceContainerLow,
                border = BorderStroke(1.dp, colors.outlineVariant),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = uiState.statusBanner,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = onDismissBanner,
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Dismiss notice",
                            tint = colors.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(colors.background),
        ) {
            if (activeTab == null || activeTab.isBlank) {
                BrowserNewTabPage(
                    isPrivate = activeTab?.isPrivate == true,
                    bookmarks = uiState.bookmarks,
                    history = uiState.history,
                    onOpenUrl = onOpenUrl,
                    onNewPrivateTab = { onNewTab(true) },
                    onOpenBookmarks = { onOpenSheet(BrowserSheet.BOOKMARKS) },
                    onOpenHistory = { onOpenSheet(BrowserSheet.HISTORY) },
                )
            } else {
                AndroidView(
                    factory = { ctx -> FrameLayout(ctx) },
                    update = { container -> webViewPool.attachTabToContainer(container, activeTab) },
                    modifier = Modifier.fillMaxSize(),
                )

                if (activeTab.errorMessage != null) {
                    PageErrorOverlay(
                        url = activeTab.url,
                        message = activeTab.errorMessage,
                        onRetry = onReloadOrStop,
                    )
                }
            }
        }

        BrowserBottomChrome(
            uiState = uiState,
            activeTab = activeTab,
            onOmniboxChange = onOmniboxChange,
            onOmniboxFocusChange = onOmniboxFocusChange,
            onSubmitOmnibox = onSubmitOmnibox,
            onBack = onBack,
            onForward = onForward,
            onReloadOrStop = onReloadOrStop,
            onAskAlphaPage = onAskAlphaPage,
            onOpenTabs = { onOpenSheet(BrowserSheet.TABS) },
            onOpenMenu = { onOpenSheet(BrowserSheet.MENU) },
        )
    }

    if (uiState.activeSheet != BrowserSheet.NONE) {
        val coverToken = remember { Any() }
        DisposableEffect(coverToken) {
            onCoverChanged(coverToken, true)
            onDispose { onCoverChanged(coverToken, false) }
        }
    }

    when (uiState.activeSheet) {
        BrowserSheet.NONE -> Unit
        BrowserSheet.TABS -> {
            ModalBottomSheet(
                onDismissRequest = onDismissSheet,
                containerColor = colors.surfaceContainerLow,
                contentColor = colors.onSurface,
            ) {
                TabSwitcherSheetContent(
                    uiState = uiState,
                    onFilterChange = onTabSwitcherFilterChange,
                    onSelectTab = onSelectTab,
                    onCloseTab = onCloseTab,
                    onNewTab = onNewTab,
                    onCloseAllPrivate = onCloseAllPrivate,
                )
            }
        }
        BrowserSheet.BOOKMARKS -> {
            ModalBottomSheet(
                onDismissRequest = onDismissSheet,
                containerColor = colors.surfaceContainerLow,
                contentColor = colors.onSurface,
            ) {
                BookmarksSheetContent(
                    bookmarks = uiState.bookmarks,
                    searchQuery = uiState.librarySearchQuery,
                    onSearchChange = onLibrarySearchChange,
                    onOpenUrl = onOpenUrl,
                    onDeleteBookmark = onDeleteBookmark,
                )
            }
        }
        BrowserSheet.HISTORY -> {
            ModalBottomSheet(
                onDismissRequest = onDismissSheet,
                containerColor = colors.surfaceContainerLow,
                contentColor = colors.onSurface,
            ) {
                HistorySheetContent(
                    history = uiState.history,
                    searchQuery = uiState.librarySearchQuery,
                    onSearchChange = onLibrarySearchChange,
                    onOpenUrl = onOpenUrl,
                    onDeleteEntry = onDeleteHistory,
                    onClearAll = onClearAllData,
                )
            }
        }
        BrowserSheet.MENU -> {
            ModalBottomSheet(
                onDismissRequest = onDismissSheet,
                containerColor = colors.surfaceContainerLow,
                contentColor = colors.onSurface,
            ) {
                BrowserMenuSheetContent(
                    uiState = uiState,
                    activeTab = activeTab,
                    onNewTab = { onNewTab(false) },
                    onNewPrivateTab = { onNewTab(true) },
                    onToggleBookmark = {
                        onToggleBookmark()
                        onDismissSheet()
                    },
                    onOpenBookmarks = { onOpenSheet(BrowserSheet.BOOKMARKS) },
                    onOpenHistory = { onOpenSheet(BrowserSheet.HISTORY) },
                    onToggleDesktopMode = onToggleDesktopMode,
                    onOpenFindInPage = onOpenFindInPage,
                    onSharePage = {
                        onDismissSheet()
                        onSharePage()
                    },
                    onAskAlphaPage = {
                        onDismissSheet()
                        onAskAlphaPage()
                    },
                    onSetSearchEngine = onSetSearchEngine,
                    onClearAllData = onClearAllData,
                )
            }
        }
        BrowserSheet.ASK_ALPHA_FALLBACK -> {
            ModalBottomSheet(
                onDismissRequest = onDismissAskAlphaFallback,
                containerColor = colors.surfaceContainerLow,
                contentColor = colors.onSurface,
            ) {
                AskAlphaFallbackSheetContent(
                    title = uiState.askAlphaPageTitle,
                    url = uiState.askAlphaPageUrl,
                    isLoading = uiState.askAlphaLoading,
                    replyText = uiState.askAlphaReply?.text,
                    modelLabel = uiState.askAlphaReply?.modelLabel,
                    onDismiss = onDismissAskAlphaFallback,
                )
            }
        }
    }
}

@Composable
private fun BrowserBottomChrome(
    uiState: BrowserUiState,
    activeTab: BrowserTab?,
    onOmniboxChange: (String) -> Unit,
    onOmniboxFocusChange: (Boolean) -> Unit,
    onSubmitOmnibox: () -> Unit,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onReloadOrStop: () -> Unit,
    onAskAlphaPage: () -> Unit,
    onOpenTabs: () -> Unit,
    onOpenMenu: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val focusManager = LocalFocusManager.current
    val isPrivate = activeTab?.isPrivate == true
    val displayValue = if (uiState.isEditingOmnibox) {
        uiState.omniboxText
    } else {
        activeTab?.displayHost?.takeIf { it.isNotBlank() } ?: uiState.omniboxText
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = colors.background,
        tonalElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HorizontalDivider(thickness = 1.dp, color = colors.outlineVariant)

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = CircleShape,
                color = if (isPrivate) colors.surfaceContainerHigh else colors.surfaceContainerLow,
                border = BorderStroke(
                    width = 1.dp,
                    color = if (uiState.isEditingOmnibox || isPrivate) colors.primary else colors.outlineVariant,
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val leadingIcon = when {
                        isPrivate -> Icons.Rounded.Shield
                        activeTab == null || activeTab.isBlank -> Icons.Rounded.Search
                        activeTab.isSecure -> Icons.Rounded.Lock
                        else -> Icons.Rounded.LockOpen
                    }
                    Icon(
                        imageVector = leadingIcon,
                        contentDescription = if (isPrivate) "Private tab" else "Site security",
                        tint = if (isPrivate || activeTab?.isSecure == true) colors.primary else colors.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )

                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (displayValue.isEmpty()) {
                            Text(
                                text = if (isPrivate) "Private search or URL" else BROWSER_OMNIBOX_LABEL,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = displayValue,
                            onValueChange = onOmniboxChange,
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
                            cursorBrush = SolidColor(colors.primary),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Uri,
                                imeAction = ImeAction.Go,
                            ),
                            keyboardActions = KeyboardActions(
                                onGo = {
                                    focusManager.clearFocus()
                                    onSubmitOmnibox()
                                },
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged { focusState ->
                                    onOmniboxFocusChange(focusState.isFocused)
                                },
                        )
                    }

                    if (uiState.isEditingOmnibox && uiState.omniboxText.isNotEmpty()) {
                        IconButton(
                            onClick = { onOmniboxChange("") },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Clear address",
                                tint = colors.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    } else if (activeTab != null && !activeTab.isBlank) {
                        IconButton(
                            onClick = onReloadOrStop,
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = if (activeTab.isLoading) Icons.Rounded.Close else Icons.Rounded.Refresh,
                                contentDescription = if (activeTab.isLoading) "Stop loading" else "Reload page",
                                tint = colors.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onBack,
                    enabled = activeTab?.canGoBack == true,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        tint = if (activeTab?.canGoBack == true) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.4f),
                    )
                }

                IconButton(
                    onClick = onForward,
                    enabled = activeTab?.canGoForward == true,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                        contentDescription = "Forward",
                        tint = if (activeTab?.canGoForward == true) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.4f),
                    )
                }

                Surface(
                    onClick = onAskAlphaPage,
                    enabled = activeTab != null && !activeTab.isBlank,
                    shape = CircleShape,
                    color = if (activeTab != null && !activeTab.isBlank) colors.surfaceContainerLow else colors.background,
                    border = BorderStroke(
                        1.dp,
                        if (activeTab != null && !activeTab.isBlank) colors.primary.copy(alpha = 0.7f) else colors.outlineVariant,
                    ),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = "Ask Alpha about this page",
                            tint = if (activeTab != null && !activeTab.isBlank) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "Ask Alpha",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (activeTab != null && !activeTab.isBlank) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.45f),
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onOpenTabs),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .border(
                                width = 1.6.dp,
                                color = if (isPrivate) colors.primary else colors.onSurface,
                                shape = RoundedCornerShape(6.dp),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = uiState.tabs.size.coerceAtMost(99).toString(),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isPrivate) colors.primary else colors.onSurface,
                        )
                    }
                }

                IconButton(onClick = onOpenMenu) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "Browser menu",
                        tint = colors.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun BrowserNewTabPage(
    isPrivate: Boolean,
    bookmarks: List<BookmarkEntry>,
    history: List<HistoryEntry>,
    onOpenUrl: (String) -> Unit,
    onNewPrivateTab: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenHistory: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = if (isPrivate) Icons.Rounded.Shield else Icons.Rounded.Language,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(24.dp),
                    )
                    Text(
                        text = if (isPrivate) "Private Tab" else "Alpha Browser",
                        style = MaterialTheme.typography.headlineSmall,
                        color = colors.onBackground,
                    )
                }
                Text(
                    text = if (isPrivate) {
                        "Pages opened here are excluded from history and session restore, and private cookies clear when you close your private tabs."
                    } else {
                        "Enter a web address or search below to start browsing."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            }
        }

        if (!isPrivate) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    QuickSurfaceButton(
                        icon = Icons.Rounded.Bookmark,
                        label = "Bookmarks (${bookmarks.size})",
                        onClick = onOpenBookmarks,
                        modifier = Modifier.weight(1f),
                    )
                    QuickSurfaceButton(
                        icon = Icons.Rounded.History,
                        label = "History (${history.size})",
                        onClick = onOpenHistory,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            item {
                QuickSurfaceButton(
                    icon = Icons.Rounded.Shield,
                    label = "Open Private Tab",
                    onClick = onNewPrivateTab,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (bookmarks.isNotEmpty()) {
                item {
                    Text(
                        text = "Bookmarks",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.onSurfaceVariant,
                    )
                }
                items(bookmarks.take(6), key = { it.id }) { bm ->
                    LibraryLinkCard(
                        title = bm.title,
                        subtitle = bm.url,
                        onClick = { onOpenUrl(bm.url) },
                    )
                }
            }

            if (history.isNotEmpty()) {
                item {
                    Text(
                        text = "Recent",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.onSurfaceVariant,
                    )
                }
                items(history.take(5), key = { it.id }) { entry ->
                    LibraryLinkCard(
                        title = entry.title,
                        subtitle = entry.url,
                        onClick = { onOpenUrl(entry.url) },
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickSurfaceButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun LibraryLinkCard(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title.ifBlank { subtitle },
                style = MaterialTheme.typography.titleSmall,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PageErrorOverlay(
    url: String,
    message: String,
    onRetry: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = colors.surfaceContainerLow,
            border = BorderStroke(1.dp, colors.outlineVariant),
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Page unavailable",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.onSurface,
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
                Text(
                    text = url,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Button(
                    onClick = onRetry,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.primary,
                        contentColor = colors.onPrimary,
                    ),
                ) {
                    Text("Reload")
                }
            }
        }
    }
}

@Composable
private fun FindInPageBar(
    findState: FindInPageState,
    onQueryChange: (String) -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(14.dp),
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(modifier = Modifier.weight(1f)) {
                if (findState.query.isEmpty()) {
                    Text(
                        text = "Find in page",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
                BasicTextField(
                    value = findState.query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
                    cursorBrush = SolidColor(colors.primary),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (findState.query.isNotEmpty()) {
                Text(
                    text = "${findState.activeMatchOrdinal}/${findState.numberOfMatches}",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                )
            }
            IconButton(onClick = onPrev, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = "Previous match", tint = colors.onSurface)
            }
            IconButton(onClick = onNext, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Next match", tint = colors.onSurface)
            }
            IconButton(onClick = onClose, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = "Close find", tint = colors.onSurface)
            }
        }
    }
}

@Composable
private fun TabSwitcherSheetContent(
    uiState: BrowserUiState,
    onFilterChange: (Boolean) -> Unit,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onNewTab: (Boolean) -> Unit,
    onCloseAllPrivate: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val visibleTabs = if (uiState.tabSwitcherPrivateFilter) uiState.privateTabs else uiState.normalTabs

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterPill(
                    label = "Tabs (${uiState.normalTabs.size})",
                    selected = !uiState.tabSwitcherPrivateFilter,
                    onClick = { onFilterChange(false) },
                )
                FilterPill(
                    label = "Private (${uiState.privateTabs.size})",
                    selected = uiState.tabSwitcherPrivateFilter,
                    onClick = { onFilterChange(true) },
                )
            }
            Button(
                onClick = { onNewTab(uiState.tabSwitcherPrivateFilter) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.primary,
                    contentColor = colors.onPrimary,
                ),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(if (uiState.tabSwitcherPrivateFilter) "Private" else "New Tab")
            }
        }

        if (uiState.tabSwitcherPrivateFilter && uiState.privateTabs.isNotEmpty()) {
            OutlinedButton(
                onClick = onCloseAllPrivate,
                modifier = Modifier.fillMaxWidth(),
                border = BorderStroke(1.dp, colors.outlineVariant),
            ) {
                Text("Close all private tabs & clear cookies", color = colors.onSurface)
            }
        }

        if (visibleTabs.isEmpty()) {
            Text(
                text = if (uiState.tabSwitcherPrivateFilter) {
                    "No private tabs open."
                } else {
                    "No open tabs."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 20.dp),
            )
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(340.dp),
            ) {
                items(visibleTabs, key = { it.id }) { tab ->
                    val isSelected = tab.id == uiState.activeTabId
                    Surface(
                        onClick = { onSelectTab(tab.id) },
                        shape = RoundedCornerShape(16.dp),
                        color = colors.surfaceContainer,
                        border = BorderStroke(
                            width = if (isSelected) 1.5.dp else 1.dp,
                            color = if (isSelected) colors.primary else colors.outlineVariant,
                        ),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(126.dp)
                                .padding(12.dp),
                            verticalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = if (tab.isPrivate) Icons.Rounded.Shield else Icons.Rounded.Language,
                                    contentDescription = null,
                                    tint = if (tab.isPrivate || isSelected) colors.primary else colors.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = tab.title.ifBlank { "New Tab" },
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(
                                    onClick = { onCloseTab(tab.id) },
                                    modifier = Modifier.size(26.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Close tab",
                                        tint = colors.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                            Text(
                                text = tab.displayHost.ifBlank { if (tab.isPrivate) "Private start" else "Start page" },
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (selected) colors.primary else colors.surfaceContainer,
        border = BorderStroke(1.dp, if (selected) colors.primary else colors.outlineVariant),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) colors.onPrimary else colors.onSurface,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun BookmarksSheetContent(
    bookmarks: List<BookmarkEntry>,
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onDeleteBookmark: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val filtered = remember(bookmarks, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) bookmarks else bookmarks.filter {
            it.title.lowercase().contains(q) || it.url.lowercase().contains(q)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Bookmarks", style = MaterialTheme.typography.titleLarge, color = colors.onSurface)
        LibrarySearchField(query = searchQuery, placeholder = "Filter bookmarks", onQueryChange = onSearchChange)
        if (filtered.isEmpty()) {
            Text(
                text = if (bookmarks.isEmpty()) "No bookmarks saved yet." else "No matching bookmarks.",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 20.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(340.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(filtered, key = { it.id }) { item ->
                    DeletableLinkRow(
                        title = item.title,
                        url = item.url,
                        onOpen = { onOpenUrl(item.url) },
                        onDelete = { onDeleteBookmark(item.url) },
                    )
                }
            }
        }
    }
}

@Composable
private fun HistorySheetContent(
    history: List<HistoryEntry>,
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onDeleteEntry: (String) -> Unit,
    onClearAll: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val filtered = remember(history, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) history else history.filter {
            it.title.lowercase().contains(q) || it.url.lowercase().contains(q)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("History", style = MaterialTheme.typography.titleLarge, color = colors.onSurface)
            if (history.isNotEmpty()) {
                TextButton(onClick = onClearAll) {
                    Text("Clear all", color = colors.error)
                }
            }
        }
        LibrarySearchField(query = searchQuery, placeholder = "Filter history", onQueryChange = onSearchChange)
        if (filtered.isEmpty()) {
            Text(
                text = if (history.isEmpty()) "No browsing history recorded yet." else "No matching visits.",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 20.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(340.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(filtered, key = { it.id }) { item ->
                    DeletableLinkRow(
                        title = item.title,
                        url = item.url,
                        onOpen = { onOpenUrl(item.url) },
                        onDelete = { onDeleteEntry(item.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun LibrarySearchField(
    query: String,
    placeholder: String,
    onQueryChange: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp),
        shape = CircleShape,
        color = colors.surfaceContainer,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Rounded.Search, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(18.dp))
            Box(modifier = Modifier.weight(1f)) {
                if (query.isEmpty()) {
                    Text(placeholder, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
                    cursorBrush = SolidColor(colors.primary),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun DeletableLinkRow(
    title: String,
    url: String,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onOpen,
        shape = RoundedCornerShape(14.dp),
        color = colors.surfaceContainer,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title.ifBlank { url },
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = url,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(34.dp)) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "Delete item",
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun BrowserMenuSheetContent(
    uiState: BrowserUiState,
    activeTab: BrowserTab?,
    onNewTab: () -> Unit,
    onNewPrivateTab: () -> Unit,
    onToggleBookmark: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenHistory: () -> Unit,
    onToggleDesktopMode: () -> Unit,
    onOpenFindInPage: () -> Unit,
    onSharePage: () -> Unit,
    onAskAlphaPage: () -> Unit,
    onSetSearchEngine: (BrowserSearchEngine) -> Unit,
    onClearAllData: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val hasPage = activeTab != null && !activeTab.isBlank

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        MenuActionRow(Icons.Rounded.Add, "New tab", onClick = onNewTab)
        MenuActionRow(Icons.Rounded.Shield, "New private tab", onClick = onNewPrivateTab)
        if (hasPage) {
            MenuActionRow(
                icon = if (uiState.isCurrentPageBookmarked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                label = if (uiState.isCurrentPageBookmarked) "Remove bookmark" else "Bookmark page",
                onClick = onToggleBookmark,
            )
            MenuActionRow(Icons.Rounded.AutoAwesome, "Ask Alpha about this page", onClick = onAskAlphaPage)
            MenuActionRow(Icons.Rounded.FindInPage, "Find in page", onClick = onOpenFindInPage)
            MenuActionRow(Icons.Rounded.Share, "Share page", onClick = onSharePage)
        }
        MenuActionRow(Icons.Rounded.Bookmark, "Bookmarks (${uiState.bookmarks.size})", onClick = onOpenBookmarks)
        MenuActionRow(Icons.Rounded.History, "History (${uiState.history.size})", onClick = onOpenHistory)

        HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp), color = colors.outlineVariant)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onToggleDesktopMode)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Computer, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
            Spacer(modifier = Modifier.width(12.dp))
            Text("Desktop site", style = MaterialTheme.typography.bodyLarge, color = colors.onSurface, modifier = Modifier.weight(1f))
            Switch(checked = activeTab?.isDesktopMode == true, onCheckedChange = { onToggleDesktopMode() })
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Search engine", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BrowserSearchEngine.entries.forEach { engine ->
                    FilterPill(
                        label = engine.label,
                        selected = uiState.searchEngine == engine,
                        onClick = { onSetSearchEngine(engine) },
                    )
                }
            }
        }

        MenuActionRow(Icons.Rounded.DeleteOutline, "Clear browsing data", onClick = onClearAllData, destructive = true)
    }
}

@Composable
private fun MenuActionRow(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    destructive: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (destructive) colors.error else colors.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (destructive) colors.error else colors.onSurface,
        )
    }
}

@Composable
private fun AskAlphaFallbackSheetContent(
    title: String,
    url: String,
    isLoading: Boolean,
    replyText: String?,
    modelLabel: String?,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = colors.primary)
            Text("Ask Alpha", style = MaterialTheme.typography.titleLarge, color = colors.onSurface)
        }
        Text(
            text = title.ifBlank { url },
            style = MaterialTheme.typography.titleSmall,
            color = colors.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = url,
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        HorizontalDivider(color = colors.outlineVariant)
        if (isLoading) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(vertical = 12.dp),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = colors.primary)
                Text("Analyzing page context...", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
        } else if (!replyText.isNullOrBlank()) {
            Text(text = replyText, style = MaterialTheme.typography.bodyMedium, color = colors.onSurface)
            if (!modelLabel.isNullOrBlank()) {
                Text(text = modelLabel, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            }
        }
        Button(
            onClick = onDismiss,
            modifier = Modifier.align(Alignment.End),
            colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = colors.onPrimary),
        ) {
            Text("Done")
        }
    }
}
